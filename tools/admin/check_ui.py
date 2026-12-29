"""Local browser smoke test. Run python3 -B tools/admin/check_ui.py with Playwright and Chromium installed."""
from playwright.sync_api import sync_playwright, expect
from pathlib import Path
import time

files = Path(__file__).resolve().parent
url = 'https://emocio.test/admin'
now = lambda: int(time.time() * 1000)
devices = [
    dict(id='phone1', label='Pixel 9 Pro', active=True, online=True, primary=True, registeredAt=now(), fingerprint='af:de:10:58:aa:ef'),
    dict(id='phone2', label='Test Android', active=True, online=False, primary=False, registeredAt=now(), fingerprint='fe:11:41:52:cd:67'),
    dict(id='phone3', label='Studio', active=False, online=False, primary=False, registeredAt=None, fingerprint=''),
]
invites = [dict(id='test', deviceId='phone2', createdAt=now() - 600000, expires=now(), status='used')]
session = False
conflict = True
self_service = False
errors = []

def handle(route):
    global session, conflict
    req = route.request
    assert req.url.startswith(url)
    path = req.url[len(url):]
    if not path:
        return route.fulfill(path=files / 'index.html', content_type='text/html', headers={'Content-Security-Policy': "default-src 'none'; script-src 'self'; style-src 'self'; connect-src 'self'"})
    if path in ['/client.js', '/style.css']:
        return route.fulfill(path=files / path[1:])
    if path == '/api/state':
        assert req.method == 'GET'
        return route.fulfill(json=dict(devices=devices, invites=invites, selfService=self_service), status=200 if session else 401)
    assert req.method == 'POST' and req.headers['x-emocio-admin'] == '1' and (req.headers['content-type'] == 'application/json')
    data = req.post_data_json
    if path == '/api/login':
        assert data == {'ticket': 'dummy.1.testing'}
        session = True
    elif path == '/api/logout':
        session = False
    elif path == '/api/revoke':
        assert data == {'deviceId': 'phone4' if self_service else 'phone1'}
        next(d for d in devices if d['id'] == data['deviceId']).update(active=False, online=False)
    elif path == '/api/invite':
        if self_service:
            assert data == {'minutes': 10}
            entry = dict(id='open' + str(len(invites)), deviceId=None, createdAt=now(), expires=now() + 600000, status='pending')
            invites.insert(0, entry)
            return route.fulfill(json=dict(id=entry['id'], code='synthetic-test', expires=entry['expires']))
        assert data == {'deviceId': 'phone3', 'minutes': 10}
        if conflict:
            conflict = False
            return route.fulfill(json={}, status=409)
        invite = dict(id='new', deviceId='phone3', createdAt=now(), expires=now() + (600000 if len(invites) < 2 else 1000), status='pending')
        invites.insert(0, invite)
        return route.fulfill(json=dict(code='synthetic-test', expires=invite['expires']))
    elif path == '/api/cancel':
        assert data == {'id': 'open0' if self_service else 'new'}
        invites[0]['status'] = 'revoked'
    else:
        raise AssertionError('Unexpected route')
    route.fulfill(json={'ok': True})


if __name__ == '__main__':
    with sync_playwright() as p:
        browser = p.chromium.launch()
        page = browser.new_page(viewport={'width': 1280, 'height': 850})
        page.set_default_timeout(3200)
        page.route('**/*', handle)
        page.on('pageerror', lambda e: errors.append(e.name))
        page.on('console', lambda m: errors.append(m.type) if m.type == 'error' and (not m.text.startswith('Failed to load resource')) else None)
        page.add_init_script("Object.defineProperty(navigator,'clipboard',{value:{writeText: async text=>{window.testDidCopy=text==='synthetic-test'}}})")
        locate = page.locator
        page.clock.install()
        page.goto(url)
        expect(locate('#signin')).to_be_visible(timeout=1600)
        expect(locate('#signin')).to_contain_text('Emocio Admin.command')

        page.goto(url + '#login=dummy.1.testing')
        expect(locate('#dashboard')).to_be_visible()
        assert page.url == url

        new_device = locate('#invite-new')
        expect(new_device).to_be_hidden()
        invite = locate('[data-action="invite"]')
        expect(invite).to_have_count(1)
        invite.click()
        expect(locate('#notice')).to_be_visible()
        invite.click()
        expect(locate('#code')).to_have_text('synthetic-test')
        locate('#copy').click()
        assert page.evaluate('window.testDidCopy')
        locate('#dismiss').click()
        expect(locate('#code')).to_be_empty()
        expect(invite).to_have_count(0)

        page.set_viewport_size(dict(width=375, height=815))
        locate('#language').click()
        assert page.evaluate('document.documentElement.scrollWidth <= innerWidth')
        locate('#language').click()
        locate('[data-action="cancel"]').click()
        invite.click()
        expect(locate('#code')).to_be_visible()
        expect(locate('#code')).to_be_empty(timeout=3600)

        revoke = locate('[data-device="phone1"] [data-action="revoke"]')
        revoke.click()
        expect(locate('dialog:visible')).to_contain_text('primary')
        locate('#keep').click()
        assert devices[0]['active']
        revoke.click()
        locate('#confirm-revoke').click()
        expect(revoke).to_have_count(0)
        locate('#logout').click()
        expect(locate('#signin')).to_be_visible()
        assert not session

        page.goto(url + '#login=dummy.1.testing')
        expect(locate('#dashboard')).to_be_visible()
        session = False
        page.clock.fast_forward(31000)
        expect(locate('#signin')).to_be_visible(timeout=1600)
        expect(locate('#devices')).to_be_empty()

        page.goto(url + '#login=dummy.1.testing')
        expect(locate('#dashboard')).to_be_visible()
        invites.clear()
        locate('#refresh').click()
        only = locate('[data-device="phone3"] [data-action="invite"]')
        only.click()
        expect(locate('#code')).to_be_visible()
        expect(locate('#dashboard')).not_to_have_attribute('inert', '')
        invites[0]['status'] = 'used'
        page.clock.fast_forward(31000)
        expect(locate('#code')).to_be_empty(timeout=1600)
        # New-device invitations don't require a known device or key.
        self_service = True
        invites.clear()
        devices.clear()
        locate('#refresh').click()
        expect(new_device).to_have_text('Invite new device')
        expect(locate('#invites')).not_to_contain_text('Choose an available device')
        locate('#language').click()
        expect(new_device).to_have_text('ახალი მოწყობილობის მოწვევა')
        new_device.click()
        expect(locate('#recipient')).to_have_text('ახალი მოწყობილობა')
        expect(locate('#code')).to_have_text('synthetic-test')
        page.evaluate('window.testDidCopy = false')
        locate('#copy').click()
        assert page.evaluate('window.testDidCopy')
        locate('#dismiss').click()
        expect(locate('#code')).to_be_empty()
        expect(locate('#invites')).to_contain_text('ახალი მოწყობილობა')
        assert page.evaluate('document.documentElement.scrollWidth <= innerWidth')
        locate('[data-action="cancel"]').click()
        expect(locate('#invites .revoked')).to_have_count(1)
        locate('#language').click()
        new_device.click()
        expect(locate('#recipient')).to_have_text('New device')
        expect(locate('#share')).to_contain_text('first device')
        expect(locate('#dashboard')).not_to_have_attribute('inert', '')
        first_countdown = locate('#countdown').inner_text()
        page.clock.fast_forward(31000)
        expect(locate('#countdown')).not_to_have_text(first_countdown)
        expect(locate('#code')).to_be_visible()
        # Another invite with the same deadline must not keep a consumed code visible.
        invites.append(dict(invites[0], id='sameDeadline'))
        invites[0].update(deviceId='phone4', status='used')
        devices.append(dict(id='phone4', label='New Android', active=True, online=True, primary=False, registeredAt=now(), fingerprint='synthetic'))
        page.clock.fast_forward(31000)
        expect(locate('#code')).to_be_empty(timeout=1600)
        expect(locate('#invites')).to_contain_text('New Android')
        locate('#devices [data-device="phone4"] [data-action="revoke"]').click()
        expect(locate('#target')).to_contain_text('New Android')
        locate('#confirm-revoke').click()
        expect(locate('#devices [data-action="revoke"]')).to_have_count(0)
        assert not devices[0]['active']
        self_service = False
        locate('#refresh').click()
        expect(new_device).to_be_hidden()
        assert not errors, errors
        browser.close()
    print('PASS self-service and pilot invites, dynamic enrollment, mock sign-in, ticket scrub, conflict, invite, copy, dismiss, cancellation, expiry, revoke, logout, 401 and responsive layout')
