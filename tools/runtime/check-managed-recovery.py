"""Local integration check. Requires the disposable Emocio AVD and a pre-enrolled test app."""
import base64
import hashlib
import os
from pathlib import Path
import re
import socket
import subprocess
import sys
import tempfile
import time
import xml.etree.ElementTree as ET

from playwright.sync_api import sync_playwright

ROOT = Path(__file__).resolve().parents[2]
APP = 'dev.emocio.enrollmentlab'
UI = 'https://127.0.0.1:19444'
ADB = ['adb', '-s', 'emulator-5582']


def device(*args, timeout=20):
    return subprocess.check_output(ADB + list(args), text=True, timeout=timeout).strip()


def shell(*args):
    return device('shell', *args)


def guard():
    assert __debug__
    assert device('emu', 'avd', 'name').splitlines()[0] in ('AgentCheck_API_36', 'Emocio_API_36')
    assert shell('getprop', 'ro.kernel.qemu') == '1'
    assert shell('getprop', 'sys.boot_completed') == '1'
    assert 'package:' + APP in shell('pm', 'list', 'packages', APP).splitlines()
    # Only the disposable AVD in this checkout. A serial alone is insufficient.
    processes = subprocess.check_output(['ps', '-Ao', 'pid,command'], text=True)
    [pid] = [line.split()[0] for line in processes.splitlines()
             if re.search(r'qemu-system-aarch64-headless -avd (?:AgentCheck|Emocio)_API_36 -port 5582\b', line)]
    paths = subprocess.check_output(['lsof', '-p', pid, '-Fn'], text=True)
    assert str(ROOT / 'build/beta3-qa/avd') + '/' in paths


def pin(path):
    public = subprocess.check_output(['openssl', 'x509', '-in', str(path), '-pubkey', '-noout'])
    der = subprocess.check_output(['openssl', 'pkey', '-pubin', '-outform', 'DER'], input=public)
    return base64.b64encode(hashlib.sha256(der).digest()).decode()


def wait_for(predicate, seconds=120):
    end = time.monotonic() + seconds
    while time.monotonic() < end:
        if predicate():
            return
        time.sleep(1)
    raise TimeoutError('condition')


def online(page):
    return page.locator('#status').get_attribute('data-live') == 'true'


def attach(page, bookmark):
    page.goto(bookmark)
    page.wait_for_selector('#trust[data-state=trusted]')
    def attempt():
        if online(page):
            return True
        if page.locator('#reconnect').is_enabled():
            page.locator('#reconnect').click(timeout=3000)
            page.wait_for_timeout(1200)
        return online(page)
    wait_for(attempt, 180)
    page.wait_for_selector('#status[data-always-on=true]')
    page.wait_for_selector('#dashboard[data-report=fresh]', timeout=60000)
    page.click('#dashboard')
    page.wait_for_function("() => /^\\d+%$/.test(document.querySelector('#server-cpu').textContent)", timeout=65000)
    for name in ('uptime', 'disk', 'memory', 'agents'):
        assert page.inner_text('#server-' + name) not in ('', '—')
    for name in ('upload', 'preview-open', 'lab-tools'):
        assert not page.is_visible('#' + name)
    page.click('#overview-close')
    print('Trusted reconnect, managed dashboard, fresh guest CPU, RAM, disk and agent status passed', flush=True)


def pair(page):
    with socket.socket() as server:
        server.bind(('127.0.0.1', 0))
        server.listen(1)
        server.settimeout(240)
        port = str(server.getsockname()[1])
        device('reverse', '--no-rebind', 'tcp:' + port, 'tcp:' + port)
        proc = subprocess.Popen(ADB + ['shell', 'am', 'instrument', '-w', '-e', 'managedFixture', port,
            '-e', 'class', 'dev.emocio.ManagedRecoveryTest', APP + '.test/androidx.test.runner.AndroidJUnitRunner'],
            stdout=subprocess.PIPE, text=True)
        try:
            with server.accept()[0] as conn:
                conn.settimeout(110)
                stream = conn.makefile('rb')
                url = stream.readline(256).decode('ascii').strip()
                assert re.fullmatch(re.escape(UI) + r'/d/[\w-]{22}#[\w-]{43}\.[\w-]{43}', url)
                bookmark = url.split('#')[0]
                page.goto(UI)
                page.wait_for_selector('#pin')
                # QR stays in memory, outside URLs, logs and browser history.
                page.evaluate("value => document.querySelector('#pin').value = value", url)
                del url
                page.click('#pair-submit')
                page.wait_for_selector('#status[data-live=true]')
                page.click('#trust')
                page.wait_for_selector('#trust[data-state=pending]')
                match = re.search(r'Compare ([A-F0-9]{12}) with Android', page.inner_text('#hint'))
                assert match
                conn.sendall(match[1].encode() + b'\n')
                page.wait_for_selector('#trust[data-state=trusted]')
                conn.sendall(b'trusted\n')
                assert stream.readline(32) == b'ready\n'
                attach(page, bookmark)
                conn.sendall(b'connected\n')
            output, _ = proc.communicate(timeout=150)
            assert 'OK (1 test)' in output
            return bookmark
        finally:
            device('reverse', '--remove', 'tcp:' + port)
            if proc.poll() is None:
                proc.terminate()


def reboot():
    guard()
    before = shell('cat', '/proc/sys/kernel/random/boot_id')
    device('reboot')
    device('wait-for-device', timeout=120)
    wait_for(lambda: shell('getprop', 'sys.boot_completed') == '1', 160)
    assert before != shell('cat', '/proc/sys/kernel/random/boot_id')
    guard()
    shell('wm', 'dismiss-keyguard')
    for port in ('19446', '18791'):
        if 'tcp:' + port not in device('reverse', '--list'):
            device('reverse', '--no-rebind', 'tcp:' + port, 'tcp:' + port)


def command(page, text, result):
    page.wait_for_selector('#status[data-live=true]')
    page.click('#screen')
    page.wait_for_function("() => document.activeElement.matches('#screen textarea')")
    page.keyboard.insert_text(text)
    page.keyboard.press('Enter')
    try:
        page.wait_for_function("value => document.querySelector('.xterm-rows').textContent.includes(value)", arg=result)
    except Exception:
        # Report only the synthetic outcome, never terminal output or connection details.
        rows = page.locator('.xterm-rows').text_content()
        print('Command check failed', result, 'online', online(page), 'shell changed', 'PIDchanged' in rows,
              'unexpected count', 'COUNTbad' in rows, flush=True)
        raise


def outage(page):
    guard()
    shell('input', 'keyevent', 'KEYCODE_SLEEP')
    asleep = lambda: 'mWakefulness=Asleep' in shell('dumpsys', 'power')
    wait_for(asleep, 20)
    command(page, 'saved=$$; f=/tmp/emocio-check-$$; echo once >> "$f" && echo EMO$((70+3))', 'EMO73')
    assert asleep()
    try:
        for radio in ('wifi', 'data'):
            shell('svc', radio, 'disable')
        page.wait_for_selector('#status[data-live=false]', timeout=85000)
        assert page.locator('#keys button').first.is_disabled()
        assert page.locator('#screen').evaluate('node => node.inert')
        assert not page.is_visible('#dashboard')
        assert asleep()
    finally:
        for radio in ('wifi', 'data'):
            shell('svc', radio, 'enable')
    page.wait_for_selector('#status[data-live=true]', timeout=125000)
    print('Relay reconnected, checking shell and marker', flush=True)
    command(page, 'test "$saved" = "$$" && echo PID$((4+3)) || echo PID"changed"', 'PID7')
    command(page, 'test "$(cat "$f")" = once && echo COUNT$((2-1))END || echo COUNT"bad"', 'COUNT1END')
    assert asleep()
    print('Screen asleep, both radios off/on, automatic reconnect, same shell and exactly one entry passed', flush=True)


def visible(label, tap=False):
    dump = device('exec-out', 'uiautomator', 'dump', '/dev/tty')
    if '</hierarchy>' not in dump:
        return False
    nodes = ET.fromstring(dump[:dump.index('</hierarchy>') + len('</hierarchy>')]).iter('node')
    matches = [n for n in nodes if n.get('package') == APP and (not tap or n.get('clickable') == 'true') and re.fullmatch(label, n.get('text', ''), re.I)]
    if len(matches) != 1:
        return False
    if tap:
        x, y, right, bottom = map(int, re.findall(r'\d+', matches[0].get('bounds')))
        shell('input', 'tap', str((x + right) // 2), str((y + bottom) // 2))
    return True


def stop_linux():
    guard()
    shell('input', 'keyevent', 'KEYCODE_WAKEUP')
    shell('wm', 'dismiss-keyguard')
    shell('am', 'start', '-W', '-n', APP + '/dev.emocio.MainActivity')
    wait_for(lambda: visible('Always-on · Off'), 30)
    print('Browser Stop cleared the Android opt-in', flush=True)
    wait_for(lambda: visible('Trusted devices', True), 35)
    wait_for(lambda: visible('Revoke [A-F0-9]{12}', True), 30)
    wait_for(lambda: visible('Revoke access', True), 30)
    wait_for(lambda: visible('Always-on · Off'), 30)
    print('Revoked browser from Android', flush=True)
    shutdown()


def shutdown():
    guard()
    # The dashboard and connection rows can put Stop below the first viewport.
    width, height = map(int, re.findall(r'(\d+)x(\d+)', shell('wm', 'size'))[-1])
    for _ in range(6):
        if visible('Stop', True):
            break
        x = str(width // 2)
        shell('input', 'swipe', x, str(height * 3 // 4), x, str(height // 4), '500')
        time.sleep(1)
    else:
        raise RuntimeError('Stop control not found')
    wait_for(lambda: 'ServiceRecord{' not in shell('dumpsys', 'activity', 'services', APP), 120)


def run():
    guard()
    subprocess.run(['tools/sealed-browser.command', '--check'], check=True)
    folder = ROOT / 'build/remote-lab'
    pins = ','.join(pin(folder / path) for path in ('ui.pem', 'res/raw/lab_relay.pem'))
    with tempfile.TemporaryDirectory() as profile, sync_playwright() as pw:
        def launch():
            return pw.chromium.launch_persistent_context(profile, channel='chrome', headless=True,
                args=['--disable-background-networking', '--ignore-certificate-errors-spki-list=' + pins])
        browser = launch()
        page = browser.new_page()
        print('Checking QR and browser consent', flush=True)
        bookmark = pair(page)
        browser.close()
        print('Checking first unlock after reboot', flush=True)
        reboot()
        browser = launch()
        page = browser.new_page()
        attach(page, bookmark)
        fresh = browser.browser.new_context()
        new_tab = fresh.new_page()
        new_tab.goto(bookmark)
        new_tab.wait_for_selector('#pairing[open]')
        assert not online(new_tab) and new_tab.locator('#reconnect').is_disabled()
        fresh.close()
        print('Fresh profile denied', flush=True)
        outage(page)
        page.click('#stop')
        page.wait_for_function("() => document.querySelector('#status').textContent === 'Stopped'")
        browser.close()
        stop_linux()
        disabled_boot()


def disabled_boot():
    reboot()
    def delivered():
        report = shell('dumpsys', 'activity', 'broadcasts')
        return re.search(r'DELIVERED[^\n]*\n.{0,500}?name=dev\.emocio\.RuntimeBoot\s+packageName='
                         + re.escape(APP), report, re.S) is not None
    wait_for(delivered, 200)
    time.sleep(10)
    assert 'ServiceRecord{' not in shell('dumpsys', 'activity', 'services', APP)
    print('Stop prevented automatic startup on second reboot', flush=True)


if __name__ == '__main__':
    if not __debug__ or sys.argv[1:] != ['--disposable-avd'] or Path.cwd() != ROOT or os.environ.get('DEBUG'):
        sys.exit('Run from checkout with --disposable-avd and no debug recording')
    try:
        run()
    except Exception as error:
        # Do not emit browser values, command lines or exception messages containing a link.
        import traceback
        frames = traceback.extract_tb(error.__traceback__)
        print(type(error).__name__, [frame.lineno for frame in frames if frame.filename == __file__])
        sys.exit(1)
