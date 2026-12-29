"""Disposable local operator UI. The private browser and registry close together."""
from pathlib import Path
from playwright.sync_api import sync_playwright
import json
import subprocess
import sys

def run(check):
    command = ['node', 'tools/runtime/onboarding-avd.mjs', '--check-panel' if check else '--panel']
    with subprocess.Popen(command, stdin=subprocess.PIPE, stdout=subprocess.PIPE, text=True,
                          cwd=Path(__file__).resolve().parents[2]) as server:
        try:
            with sync_playwright() as playwright:
                browser = playwright.chromium.launch(headless=check)
                page = browser.new_page()
                page.set_default_timeout(10000)
                config = json.loads(server.stdout.readline())
                url = 'http://127.0.0.1:' + str(config['port']) + '/admin'
                page.goto(url + '#login=' + config['ticket'])
                page.locator('#invite-new').wait_for()
                assert page.url == url
                if check:
                    page.locator('#invite-new').click()
                    page.locator('#code').wait_for()
                    assert len(page.locator('#code').text_content()) == 43
                    page.locator('#dismiss').click()
                    page.locator('[data-action=cancel]').click()
                    page.locator('[data-action=cancel]').wait_for(state='hidden')
                    page.locator('#logout').click()
                    page.locator('#signin').wait_for()
                    assert page.evaluate("async()=> (await fetch('/admin/api/state')).status") == 401
                    print('PASS local panel signed login, invite, cancel, logout')
                else:
                    print('Close the private admin window to stop the disposable lab.', flush=True)
                    page.wait_for_event('close', timeout=0)
                browser.close()
        finally:
            server.stdin.close()
            try:
                server.wait(timeout=5)
            except subprocess.TimeoutExpired:
                server.kill()
                server.wait()
                raise

if __name__ == '__main__':
    if sys.argv[1:] not in ([], ['--check']):
        raise SystemExit('Usage: python3 tools/runtime/onboarding-panel.py [--check]')
    try:
        run('--check' in sys.argv)
    except Exception as error:
        raise SystemExit('Local onboarding panel failed: ' + type(error).__name__) from None
