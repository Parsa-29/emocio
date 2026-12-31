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


def runtime_running(report):
    return any('ServiceRecord{' in row and APP + '/dev.emocio.RuntimeService' in row
               for row in report.splitlines())


def attach(page, bookmark, after_boot=False):
    start = time.monotonic()
    page.goto(bookmark)
    page.wait_for_selector('#trust[data-state=trusted]')
    def attempt():
        if online(page):
            return True
        if page.locator('#reconnect').is_enabled():
            page.locator('#reconnect').click(timeout=3000)
            page.wait_for_timeout(1200)
        return online(page)
    # BOOT_COMPLETED delivery can lag sys.boot_completed. Start the guest
    # budget only once Android actually starts our foreground service.
    if after_boot:
        wait_for(lambda: runtime_running(shell('dumpsys','activity','services',APP)), 200)
        print('RuntimeService visible after', round(time.monotonic()-start,1), 's', flush=True)
    wait_for(attempt, 480 if after_boot else 180)
    print('Browser connected after', round(time.monotonic()-start,1), 's', flush=True)
    page.wait_for_selector('#status[data-always-on=true]')
    page.wait_for_selector('#dashboard[data-report=fresh]', timeout=60000)
    page.click('#dashboard')
    page.wait_for_function("() => /^\\d+%$/.test(document.querySelector('#server-cpu').textContent)", timeout=65000)
    for name in ('uptime', 'disk', 'memory', 'agents'):
        assert page.inner_text('#server-' + name) not in ('', '—')
    assert page.is_visible('#upload')
    for name in ('preview-open', 'lab-tools'):
        assert not page.is_visible('#' + name)
    page.click('#overview-close')
    print('Trusted reconnect, managed dashboard, fresh guest CPU, RAM, disk and agent status passed', flush=True)


def pair(page, workspace_only=False):
    with socket.socket() as server:
        server.bind(('127.0.0.1', 0))
        server.listen(1)
        server.settimeout(240)
        port = str(server.getsockname()[1])
        device('reverse', '--no-rebind', 'tcp:' + port, 'tcp:' + port)
        proc = subprocess.Popen(ADB + ['shell', 'am', 'instrument', '-w', '-e', 'managedFixture', port, '-e', 'workspaceOnly', str(workspace_only).lower(),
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
                if workspace_only:
                    try:
                        page.click('#remember')
                        page.wait_for_selector('#remember[data-saved=true]')
                        workspace_check(page,bookmark)
                    finally:
                        conn.sendall(b'finished\n')
                        output, _ = proc.communicate(timeout=160)
                        assert 'OK (1 test)' in output
                    return bookmark
                else:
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
    wait_for(lambda: not runtime_running(shell('dumpsys', 'activity', 'services', APP)), 120)


def workspace_check(page, bookmark):
    """Exercise the managed desk on synthetic files. No account or outbound push."""
    import secrets
    guard()
    project = 'fixture_' + secrets.token_hex(4)
    page.set_default_timeout(60000)
    def approve(dialog):
        allowed = (project + ' · Create ', project + ' · Replace ', project + ' · commit ',
                   project + ' · Start check ', project + ' · branch ')
        if dialog.type == 'confirm' and dialog.message.startswith(allowed):
            dialog.accept()
        elif dialog.type == 'prompt' and dialog.message.startswith('Commit message for '):
            dialog.accept('Local fixture')
        elif dialog.type == 'prompt' and dialog.message == 'New branch name':
            dialog.accept('qa')
        else:
            dialog.dismiss()
    page.on('dialog', approve)
    def finish():
        page.wait_for_function("() => !document.querySelector('#desk-controls').disabled", timeout=65000)
    def workspace():
        page.click('#workspace-open')
        finish()
        assert page.inner_text('#desk-project') == project
    def action(label):
        page.click('#desk-' + label)
        finish()
        # Only emit fixed diagnostic categories, never file content or relay metadata.
        status = page.inner_text('#desk-message')
        known = ('Git refused', 'Invalid request', 'Output too large', 'Git timed out', 'Sensitive output',
                 'Operation unavailable', 'Custom Git', 'Result too large', 'Review', 'Check', 'History refreshed', 'Git · ',
                 'Saved ', 'Download requested', 'Unable', 'File changed', 'Open and save', 'Cancelled')
        print(label, next((word for word in known if status.startswith(word)), 'unrecognized status'), flush=True)
    try:
        command(page,'emocio use starter && emocio with-env printenv EMOCIO_FIXTURE | grep -qx synthetic && echo ENV$((8*7))','ENV56')
        print('Private variable loaded for an explicit command',flush=True)
        with tempfile.TemporaryDirectory() as folder:
            root = Path(folder)
            (root / 'sample.py').write_text('value = 1\n')
            page.click('#upload')
            page.set_input_files('#upload-folder',root)
            page.wait_for_selector('#upload-review[open]')
            assert 'sample.py' in page.inner_text('#upload-files')
            page.click('#upload-send')
            page.wait_for_function("() => document.querySelector('.xterm-rows').textContent.includes('Ready: 1 files')")
            command(page, 'emocio receive ' + project + ' && echo IMPORT$((6*7))', 'IMPORT42')
            print('Reviewed upload and explicit Linux import passed',flush=True)
            workspace()
            page.locator('#desk-files button').filter(has_text='sample.py').click()
            finish()
            assert page.input_value('#desk-editor') == 'value = 1\n'
            changed = 'value = 2\n' + '# ტექსტი\n' * 120
            page.fill('#desk-editor',changed)
            action('save')
            assert page.inner_text('#desk-message') == 'Saved sample.py'
            with page.expect_download() as saved:
                action('download')
            assert saved.value.path().read_bytes() == changed.encode()
            action('diff')
            assert 'value = 2' in page.inner_text('#desk-result')
            action('commit')
            assert 'Committed sample.py' in page.inner_text('#desk-result')
            action('branch')
            assert 'Created branch' in page.inner_text('#desk-result')
            action('status')
            assert 'Clean working tree' in page.inner_text('#desk-result')
            print('Read, multichunk save, download, diff, local commit and branch passed',flush=True)
            action('check')
            assert 'check' in page.inner_text('#desk-jobs')
            page.click('#desk-close')
            page.reload()
            page.wait_for_selector('#status[data-live=true], #reconnect:enabled')
            if not online(page):
                page.click('#reconnect')
            page.wait_for_selector('#status[data-live=true]')
            workspace()
            action('history')
            assert 'completed' in page.inner_text('#desk-jobs')
            page.click('#desk-close')
            print('Offline job survived tab reload with its final state',flush=True)
            command(page,'emocio portable backup', '"approval"')
            # Only the known fixture is involved. Derive the expected approval locally.
            import importlib.util
            module = importlib.util.spec_from_file_location('guest_sync', ROOT / 'lab/linux/project_sync.py')
            sync = importlib.util.module_from_spec(module)
            module.loader.exec_module(sync)
            wire = sync.encode({'sample.py':changed.encode()})
            digest = hashlib.sha256(wire).hexdigest()
            review = dict(project=project,sha256=digest,excluded=1,files={'sample.py':hashlib.sha256(changed.encode()).hexdigest()})
            sys.path.insert(0,str(ROOT / 'tools/harness'))
            import migrate
            approval = hashlib.sha256(migrate.encoded(review)).hexdigest()
            command(page,'emocio portable backup --approve ' + approval + ' && echo BACK$((8*9))', 'BACK72')
            page.wait_for_selector('#snapshot-save',timeout=30000)
            with page.expect_download() as snap:
                page.click('#snapshot-save')
            assert snap.value.path().read_bytes() == wire
            restored = root / 'restored'
            subprocess.run([sys.executable, '-I', '-B', ROOT / 'tools/migration/cli.py', 'restore',
                            snap.value.path(), restored, '--sha256', digest], check=True, capture_output=True)
            assert (restored / 'sample.py').read_bytes() == changed.encode()
            print('Reviewed backup and restored bytes matched local fixture',flush=True)
            def transfer(stage):
                payload = {str(f.relative_to(stage)):f.read_bytes() for f in stage.rglob('*') if f.is_file()}
                pin = migrate.digest(sync.encode(payload,upload=True))
                page.click('#upload')
                page.set_input_files('#upload-folder',stage)
                page.wait_for_selector('#upload-review[open]')
                assert pin in page.inner_text('#upload-summary')
                page.click('#upload-send')
                page.wait_for_function("pin => document.querySelector('.xterm-rows').textContent.includes(pin)", arg=pin)

            def local(script,*args):
                import json
                return json.loads(subprocess.run([sys.executable,'-I','-B',ROOT/'tools'/script,*args],
                                                 capture_output=True, check=True).stdout)

            # Generate an approved Mac-to-device update using the actual guest backup.
            host, stage = root/'host',root/'stage'
            host.mkdir()
            new_data = b'value = 3\n'
            (host/'sample.py').write_bytes(new_data)
            args = ('migration/cli.py','sync',host,root/'merged','--base',restored,'--snapshot',
                    snap.value.path(),'--sha256',digest,'--device',stage)
            preview = local(*args)
            local(*args,'--approve',preview['approval'])
            transfer(stage)
            plan = dict(project=project, changes=['sample.py'], deleted=[], conflicts=[],
                        previous=review['files'],merged={'sample.py':migrate.digest(new_data)})
            token = migrate.digest(migrate.encoded(plan))
            command(page,'emocio portable sync && echo REVIEW$((5*7))','REVIEW35')
            command(page,'emocio portable sync --approve ' + token +
                    ' && grep -qx "value = 3" "$(emocio where)/sample.py" && emocio discard --confirm && echo SYNC$((5*6))','SYNC30')
            print('Host sync stage and reviewed guest update passed', flush=True)

            skill = '.claude/skills/demo/SKILL.md'
            (host/skill).parent.mkdir(parents=True)
            (host/skill).write_text('Review only')
            (host/'.mcp.json').write_text('{"mcpServers":{"fixture":{"command":"npx"}}}')
            # Exercise the actual Mac export and the separate controls in Dashboard.
            export = root/'MacExport'
            args = ('migration/cli.py','workspace',host,export)
            preview = local(*args)
            local(*args, '--approve',preview['approval'])
            files = migrate.verify(export/'assistant')
            assert len(files)==2 and skill in files and '.mcp.json' not in files
            assert set(preview['files']) == {'sample.py'}
            page.click('#dashboard')
            with page.expect_file_chooser() as chooser:
                page.click('#dashboard-import')
            chooser.value.set_files(export)
            def accept_stage(pin):
                page.wait_for_selector('#upload-review[open]')
                assert pin in page.inner_text('#upload-summary')
                page.click('#upload-send')
                page.wait_for_function("pin => document.querySelector('.xterm-rows').textContent.includes(pin)",arg=pin)
            accept_stage(preview['sha256'])
            project += '_mac'
            command(page,'emocio receive '+project+' && echo MAC$((4*9))','MAC36')
            command(page,'emocio where','/projects/'+project)
            page.click('#workspace-next')
            accept_stage(preview['assistant']['sha256'])
            print('Dashboard imported the reviewed Mac project and separately received skills',flush=True)
            token = migrate.digest(migrate.encoded(['import','/run/incoming','/projects/'+project,'',
                migrate.digest(migrate.manifest(files)),migrate.digest(migrate.manifest({})),None,
                {name:'write right' for name in files}]))
            command(page,'emocio portable harness && echo PLAN$((7*6))','PLAN42')
            command(page,'emocio portable harness --approve '+token+
                    ' && test ! -e "$(emocio where)/.mcp.json" && emocio discard --confirm && echo SKILL$((2*9))','SKILL18')
            print('Guest verified imported skill and disabled MCP template', flush=True)
    finally:
        page.remove_listener('dialog',approve)


def run():
    from playwright.sync_api import sync_playwright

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
        if '--workspace' in sys.argv:
            pair(page,workspace_only=True)
            browser.close()
            print('Workspace test passed and Linux unmounted',flush=True)
            return
        bookmark = pair(page)
        browser.close()
        print('Checking first unlock after reboot', flush=True)
        reboot()
        browser = launch()
        page = browser.new_page()
        attach(page, bookmark, after_boot=True)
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
    assert not runtime_running(shell('dumpsys', 'activity', 'services', APP))
    print('Stop prevented automatic startup on second reboot', flush=True)


if __name__ == '__main__':
    if not __debug__ or sys.argv[1:] not in (['--disposable-avd'],['--disposable-avd','--workspace']) or Path.cwd() != ROOT or os.environ.get('DEBUG'):
        sys.exit('Run from checkout with --disposable-avd and no debug recording')
    try:
        run()
    except Exception as error:
        # Do not emit browser values, command lines or exception messages containing a link.
        import traceback
        frames = traceback.extract_tb(error.__traceback__)
        print(type(error).__name__, [frame.lineno for frame in frames if frame.filename == __file__])
        sys.exit(1)
