"""Beta release rehearsal on an empty checkout-local AVD. Never use a hosted APK."""
import os
from pathlib import Path
import re
import subprocess
import sys
from contextlib import ExitStack

ROOT = Path(__file__).resolve().parents[2]
HOME = ROOT / 'build/beta3-qa/avd'
SERIAL = 'emulator-5582'
PROFILE = 'Emocio_API_36'
APP = 'dev.emocio.enrollmentlab'
TEST = 'dev.emocio.uitest'


def verify_device(serial, profile, qemu, booted, image, home):
    if (serial, profile, qemu, booted) != (SERIAL, PROFILE, '1', '1') or (
            Path(image) != Path(home) / (PROFILE + '.avd') / 'userdata-qemu.img'):
        raise ValueError('Refusing to run outside the disposable Emocio AVD')


def ready_for_suite(packages):
    return not any(line.startswith('package:dev.emocio') for line in packages.splitlines())


def require_android_success(output):
    if not re.search(r'^OK \([1-9]\d* tests?\)\s*$', output, re.M) or 'FAIL' in output:
        raise RuntimeError('Instrumentation did not pass')


def capture(*args, timeout=45):
    return subprocess.check_output(args, timeout=timeout, text=True).strip()


def adb(*args, timeout=45):
    return capture('adb', '-s', SERIAL, *args, timeout=timeout)


def guard():
    if Path.cwd() != ROOT or HOME.resolve() != HOME or os.environ.get('ANDROID_SERIAL') != SERIAL:
        raise RuntimeError('Use checkout root and ANDROID_SERIAL=emulator-5582')
    processes = capture('ps', '-Ao', 'pid,command').splitlines()
    [pid] = [line.split()[0] for line in processes
             if re.search(r'qemu-system-aarch64-headless -avd Emocio_API_36 -port 5582\b', line)]
    image = HOME / (PROFILE + '.avd') / 'userdata-qemu.img'
    files = capture('lsof', '-p', pid, '-Fn').splitlines()
    if 'n' + str(image) not in files and 'n' + str(image) + '.qcow2' not in files:
        raise ValueError('Unexpected Android data image')
    verify_device(SERIAL, adb('emu','avd','name').splitlines()[0], adb('shell','getprop','ro.kernel.qemu'),
                  adb('shell','getprop','sys.boot_completed'), image.resolve(), HOME)


def install(variant, package):
    folder = ROOT / 'app/build/outputs/apk'
    aapt = Path(os.environ['ANDROID_HOME']) / 'build-tools/36.0.0/aapt'
    for extra, suffix, expected in [('', '', package), ('androidTest', '-androidTest', package + '.test')]:
        path = folder / extra / variant / f'app-{variant}{suffix}.apk'
        if not capture(aapt, 'dump', 'badging', path).startswith(f"package: name='{expected}' "):
            raise RuntimeError('Unexpected build variant')
        guard()
        if 'Success' not in adb('install', '--streaming', path, timeout=420):
            raise RuntimeError('Install failed')


def exercise(package, *options):
    guard()
    output = adb('shell','am','instrument','-w', *options,
                 package+'.test/androidx.test.runner.AndroidJUnitRunner', timeout=1500)
    for line in output.splitlines():
        if re.fullmatch(r'OK \(\d+ tests?\)|Time: [0-9.,]+|FAILURES!!!|Tests run: [0-9, :A-Za-z]+', line):
            print(line, flush=True)
        elif re.match(r'\s*at dev\.emocio\.\w+Test\.', line):
            print(line.split('(')[0][:110], flush=True)
    require_android_success(output)


def require_one_test(output):
    statuses = re.findall(r'^INSTRUMENTATION_STATUS_CODE: (-?\d+)\s*$', output, re.M)
    if statuses != ['1','0']:
        raise RuntimeError('Explicit Android scenario failed or was skipped')


def focused(package, name, *options):
    guard()
    output = adb('shell','am','instrument','-w','-r', *options,
                 '-e','class','dev.emocio.'+name,
                 package+'.test/androidx.test.runner.AndroidJUnitRunner', timeout=1200)
    require_one_test(output)
    print(name, 'passed', flush=True)


def isolated_extras():
    guard()
    adb('shell','input','keyevent','KEYCODE_SLEEP')
    try:
        focused(TEST,'SleepingTunnelTest','-e','sleepingTunnel','yes')
    finally:
        adb('shell','input','keyevent','KEYCODE_WAKEUP')
        adb('shell','wm','dismiss-keyguard')
    focused(TEST,'TerminalRecoveryAndroidTest','-e','terminalRecovery','yes')


def ui_checks():
    guard()
    if not ready_for_suite(adb('shell','pm','list','packages')):
        raise RuntimeError('Use a fresh AVD. Existing apps preserved.')
    install('debug', TEST)
    adb('shell','input','keyevent','KEYCODE_WAKEUP')
    adb('shell','wm','dismiss-keyguard')
    exercise(TEST, '-e','saveSample','true')
    subprocess.run(['bash','tools/check-sample.sh',SERIAL,TEST],check=True)


def stop(process):
    if process.poll() is None:
        process.terminate()
        try:
            process.wait(10)
        except subprocess.TimeoutExpired:
            process.kill()
            process.wait()


def cleanup(ports):
    guard()
    for port in ports:
        if port in adb('reverse','--list'):
            adb('reverse','--remove',port)


def onboarding():
    guard()
    package = 'dev.emocio.onboardinglab'
    if adb('shell','pm','list','packages',package):
        raise RuntimeError('Use an empty onboarding test profile')
    install('installerLab',package)
    adb('shell','input','keyevent','KEYCODE_WAKEUP')
    adb('shell','wm','dismiss-keyguard')
    exercise(package,'-e','class','dev.emocio.ControlCenterAndroidTest')


def managed(workspace=True, registration_only=False):
    guard()
    if any(line.startswith('package:dev.emocio') and line[8:] not in (TEST, TEST+'.test', 'dev.emocio.onboardinglab', 'dev.emocio.onboardinglab.test')
           for line in adb('shell','pm','list','packages').splitlines()):
        raise RuntimeError('Use an empty enrollment target')
    if adb('reverse','--list'):
        raise RuntimeError('Unexpected port mappings')
    subprocess.run([sys.executable,'-I','-B','tools/runtime/check_guest.py','build/runtime-feed'],check=True)
    with ExitStack() as stack:
        # Each process must own its listener. Never reuse another process or its registry.
        for script, mode in [('tools/sealed-lab.mjs', 'ui'), ('tools/runtime/onboarding-avd.mjs','--browser')]:
            process = subprocess.Popen(['node',script,mode],stdout=subprocess.PIPE,text=True)
            stack.callback(stop, process)
            if not process.stdout.readline().startswith(('Trusted UI on loopback', 'AVD listeners')):
                raise RuntimeError('Local lab could not start')
        subprocess.run(['tools/sealed-browser.command','--check'], check=True)
        install('installerLab', APP)
        ports = []
        stack.callback(cleanup, ports)
        for port in ('tcp:19446','tcp:18791'):
            adb('reverse','--no-rebind',port,port)
            ports.append(port)
        adb('shell','input','keyevent','KEYCODE_WAKEUP')
        adb('shell','wm','dismiss-keyguard')
        exercise(APP,'-e','installCase','resume','-e','class','dev.emocio.InstallerBootTest')
        focused(APP,'HostedRelayAndroidTest')
        focused(APP,'EnrollmentAndroidTest#localRelayAcceptsKeystoreIdentity','-e','relayCheck','joint')
        if registration_only:
            return
        for mode in ((['--workspace'], []) if workspace else ([],)):
            guard()
            subprocess.run([sys.executable,'-B','tools/runtime/check-managed-recovery.py',
                            '--disposable-avd',*mode],check=True, timeout=1500)



def prepare_onboarding_pin(build):
    public = (build/'runtime-feed/public.txt').read_bytes()
    folder = build/'onboarding-feed'
    if folder.is_symlink() or not public:
        raise ValueError('Invalid onboarding feed')
    folder.mkdir(exist_ok=True)
    target = folder/'public.txt'
    try:
        with target.open('xb') as out:
            out.write(public)
    except FileExistsError:
        if target.is_symlink() or not target.is_file() or target.read_bytes() != public:
            raise ValueError('Use a fresh onboarding feed. Existing pin preserved.')



def foreground_recovery():
    """Interrupt only our fresh disposable enrollment after the reboot checks."""
    import runpy
    import time
    check = runpy.run_path(str(ROOT/'tools/runtime/check-managed-recovery.py'))
    assert check['APP'] == APP
    shell, visible, wait = check['shell'], check['visible'], check['wait_for']
    def launch():
        guard()
        check['guard']()
        shell('input','keyevent','KEYCODE_WAKEUP')
        shell('wm','dismiss-keyguard')
        shell('am','start','-W','-n',APP+'/dev.emocio.MainActivity')
    def interrupt():
        guard()
        check['guard']()
        shell('am','force-stop',APP)
        wait(lambda: not check['runtime_running'](shell('dumpsys','activity','services',APP)), 30)
    launch()
    wait(lambda: visible('Start Linux terminal',True), 45)
    wait(lambda: 'dev.emocio.TerminalActivity' in shell('dumpsys','window','windows'), 180)
    print('Disposable terminal launched, checking process loss',flush=True)
    interrupt()
    launch()
    wait(lambda: visible('Linux terminal ready'), 180)
    print('Foreground recovered Linux without a second Start',flush=True)
    check['shutdown']()
    interrupt()
    launch()
    wait(lambda: visible('Start Linux terminal'), 45)
    time.sleep(3)
    assert not check['runtime_running'](shell('dumpsys','activity','services',APP))
    print('Explicit Stop prevented foreground restart',flush=True)
    exercise(APP,'-e','installCase','offline','-e','class','dev.emocio.InstallerBootTest')
    print('Offline shell verified the original project marker',flush=True)


def full():
    guard()
    if not ready_for_suite(adb('shell','pm','list','packages')):
        raise RuntimeError('A fresh AVD is required')
    subprocess.run([sys.executable,'-I','-B','tools/runtime/check_guest.py','build/runtime-feed'],check=True)
    prepare_onboarding_pin(ROOT/'build')
    def build(variant, *args):
        subprocess.run(['./gradlew','--offline','--max-workers=2',*args,
                        f':app:assemble{variant}',f':app:assemble{variant}AndroidTest',
                        f':app:test{variant}UnitTest',f':app:lint{variant}'],check=True)
    build('Debug', '-PisolatedChecks')
    ui_checks()
    lab = ['-PinstallerLabTests', '-PenrollmentLab']
    build('InstallerLab', *lab, '-PselfServiceLab')
    onboarding()
    build('InstallerLab', *lab)
    managed()
    foreground_recovery()
    isolated_extras()


if __name__ == '__main__':
    modes = ('--full', '--ui', '--onboarding', '--managed', '--recovery', '--registration')
    if (not __debug__ or os.environ.get('DEBUG') or sys.argv[1:2] != ['--disposable-avd']
            or len(sys.argv) > 3 or (len(sys.argv) == 3 and sys.argv[2] not in modes)):
        sys.exit('Requires --disposable-avd, no debug recording and optionally one of ' + ', '.join(modes))
    mode = sys.argv[2] if len(sys.argv) == 3 else None
    if mode == '--full':
        full()
    elif mode == '--onboarding':
        onboarding()
    elif mode == '--registration':
        managed(registration_only=True)
    elif mode == '--recovery':
        managed(workspace=False)
        foreground_recovery()
    else:
        if mode != '--managed':
            ui_checks()
        if mode != '--ui':
            managed()
