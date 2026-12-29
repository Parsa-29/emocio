(() => {
  'use strict'

  function takeTicket() {
    const hash = location.hash
    if (hash) history.replaceState(null, '', location.pathname)
    return new URLSearchParams(hash.slice(1)).get('login')
  }

  let ticket = takeTicket()
  const $ = id => document.getElementById(id)
  const labels = {
    signin: ['Admin sign-in', 'ადმინისტრატორის შესვლა'],
    directions: ['On your admin Mac, open this file to sign in.', 'შესასვლელად ადმინისტრატორის Mac-ზე გახსენით ეს ფაილი.'],
    retry: ['Check session', 'სესიის შემოწმება'],
    logout: ['Sign out', 'გასვლა'],
    refresh: ['Refresh', 'განახლება'],
    access: ['Device access', 'წვდომის მართვა'],
    devices: ['Approved devices', 'დაშვებული მოწყობილობები'],
    invites: ['Invitations', 'მოწვევები'],
    noDevices: ['No approved devices.', 'დაშვებული მოწყობილობები არ არის.'],
    inviteNew: ['Invite new device', 'ახალი მოწყობილობის მოწვევა'],
    newDevice: ['New device', 'ახალი მოწყობილობა'],
    noCodes: ['No invitations yet. Create a code to set up Emocio on a new device.', 'მოწვევები ჯერ არ არის. ახალ მოწყობილობაზე Emocio-ს დასაყენებლად შექმენით კოდი.'],
    firstUse: ['Only the first device to enter this code can register. Share it privately. You can’t view the code again after closing this window.', 'კოდით დარეგისტრირდება მხოლოდ ის მოწყობილობა, რომელზეც მას პირველად შეიყვანენ. კოდი პირადად გააზიარეთ. ფანჯრის დახურვის შემდეგ მას ვეღარ ნახავთ.'],
    noInvites: ['No invitations yet. Choose an available device to create a code.', 'მოწვევები ჯერ არ არის. კოდის შესაქმნელად აირჩიეთ თავისუფალი მოწყობილობა.'],
    online: ['Online', 'ონლაინ'],
    offline: ['Offline', 'ოფლაინ'],
    available: ['Available', 'თავისუფალი'],
    pending: ['Pending', 'მოლოდინში'],
    expired: ['Expired', 'ვადაგასული'],
    used: ['Used', 'გამოყენებული'],
    revoked: ['Revoked', 'გაუქმებული'],
    primary: ['Primary', 'მთავარი'],
    active: ['Registered', 'რეგისტრირებული'],
    created: ['Created', 'შექმნის დრო'],
    expiry: ['Expires', 'ვადის გასვლა'],
    invite: ['Create invite', 'მოწვევა'],
    cancel: ['Cancel invite', 'გაუქმება'],
    codeTitle: ['One-time code', 'ერთჯერადი კოდი'],
    share: ['Share privately with the device owner. Once you close this window, you can’t view the code again.', 'კოდი პირადად გაუზიარეთ მოწყობილობის მფლობელს. ფანჯრის დახურვის შემდეგ კოდს ვეღარ ნახავთ.'],
    expires: ['Time left', 'დარჩენილი დრო'],
    dismiss: ['Close', 'დახურვა'],
    copy: ['Copy code', 'კოპირება'],
    copied: ['Copied to clipboard.', 'კოდი დაკოპირდა.'],
    manual: ['Select the code and copy it manually.', 'მონიშნეთ კოდი და ხელით დააკოპირეთ.'],
    revoke: ['Revoke access', 'წვდომის გაუქმება'],
    revokeTitle: ['Revoke access?', 'გავაუქმოთ წვდომა?'],
    warning: ['This is your primary device.', 'ეს თქვენი მთავარი მოწყობილობაა.'],
    consequence: ['This device will lose access and need a new invitation to reconnect.', 'მოწყობილობას წვდომა გაუუქმდება. ხელახლა დასაკავშირებლად ახალი მოწვევა დასჭირდება.'],
    keep: ['Keep access', 'დატოვება'],
    conflict: ['Access changed. Review the latest device status before trying again.', 'წვდომა შეიცვალა. ხელახლა ცდამდე შეამოწმეთ მოწყობილობის სტატუსი.'],
    failure: ['Couldn’t verify the latest status. Refresh before retrying.', 'სტატუსი ვერ შემოწმდა. ხელახლა ცდამდე განაახლეთ გვერდი.'],
    invalid: ['This sign-in link is invalid or expired.', 'შესვლის ბმული არასწორია ან ვადაგასულია.'],
    ended: ['Your session expired. Sign in again.', 'სესიის ვადა ამოიწურა. ხელახლა შედით.'],
    signedOut: ['Signed out.', 'სესია დასრულდა.'],
    canceled: ['Invitation canceled.', 'მოწვევა გაუქმდა.'],
    removed: ['Device access revoked.', 'მოწყობილობის წვდომა გაუქმდა.'],
    elapsed: ['The invitation expired.', 'მოწვევის ვადა ამოიწურა.'],
    checking: ['Checking session…', 'სესია მოწმდება…']
  }
  let georgian = false
  let state, notice, busy = false, pendingTimer, codeTimer, codeExpires, recipientId, grantId

  const t = key => labels[key][georgian ? 1 : 0]
  const date = ms => new Date(ms).toLocaleString(document.documentElement.lang, {
    dateStyle: 'medium', timeStyle: 'short'
  })

  function message(key) {
    notice = key
    $('notice').textContent = key ? t(key) : ''
  }

  function translate() {
    document.documentElement.lang = georgian ? 'ka' : 'en'
    $('language').textContent = georgian ? 'English' : 'ქართული'
    $('language').lang = georgian ? 'en' : 'ka'
    for (const node of document.querySelectorAll('[data-text]')) node.textContent = t(node.dataset.text)
    message(notice)
    if (state) render()
  }

  function element(tag, text, className = '') {
    const node = document.createElement(tag)
    node.textContent = text
    node.className = className
    return node
  }

  function action(key, className, onClick) {
    const button = element('button', t(key), className)
    button.dataset.action = key
    button.onclick = onClick
    return button
  }

  function row(id, label, status, primary = false) {
    const li = element('li', '')
    if (id) li.dataset.device = id
    const title = element('div', '')
    title.append(element('strong', label || id))
    if (primary) title.append(element('span', t('primary'), 'primary'))
    if (id && label && label !== id) title.append(element('small', id, 'mono'))
    li.append(title, element('span', t(status), 'state ' + status))
    return li
  }

  function render() {
    const { devices, invites } = state
    const selfService = state.selfService === true
    $('invite-new').hidden = !selfService
    const pending = invites.filter(i => i.status === 'pending')
    const count = key => devices.filter(d => d[key]).length
    $('summary').textContent = [t('online') + ' ' + count('online'), t('active') + ' ' + count('active'),
      t('pending') + ' ' + pending.length].join('   ·   ')
    $('devices').replaceChildren()
    $('invites').replaceChildren()
    if (!devices.length) $('devices').append(element('li', t('noDevices'), 'empty'))
    if (!invites.length) $('invites').append(element('li', t(selfService ? 'noCodes' : 'noInvites'), 'empty'))

    for (const device of devices) {
      const { id, label, active, online, primary, fingerprint, registeredAt } = device
      const invited = pending.some(i => i.deviceId === id)
      const status = active ? (online ? 'online' : 'offline') : (invited ? 'pending' : 'available')
      const li = row(id, label, status, primary)
      const detail = element('div', fingerprint || '—', 'mono')
      if (registeredAt) detail.append(element('small', t('active') + ' · ' + date(registeredAt)))
      li.append(detail)
      if (active) li.append(action('revoke', 'danger', () => confirmDevice(device)))
      else if (active === false && !invited) li.append(action('invite', 'accent', () => run('invite', {deviceId: id, minutes: 10})))
      $('devices').append(li)
    }

    for (const { id, deviceId, status, createdAt, expires } of [...invites].sort((a,b) => b.createdAt - a.createdAt)) {
      const li = row(deviceId, deviceId ? devices.find(d => d.id === deviceId)?.label : t('newDevice'), status)
      const detail = element('div', date(createdAt))
      detail.prepend(element('small', t('created')))
      if (status === 'pending') detail.append(element('small', t('expiry') + ' · ' + date(expires)))
      li.append(detail)
      if (status === 'pending') li.append(action('cancel', '', () => run('cancel', {id})))
      $('invites').append(li)
    }

    clearTimeout(pendingTimer)
    if (pending.length) {
      const next = Math.min(...pending.map(i => i.expires))
      pendingTimer = setTimeout(checkStatus, Math.max(5000, next - Date.now() + 200))
    }
  }

  function confirmDevice(device) {
    $('target').textContent = [device.label, device.id].join(' · ')
    $('warning').hidden = !device.primary
    $('confirm-revoke').onclick = () => {
      $('confirmation').close()
      run('revoke', {deviceId: device.id})
    }
    $('confirmation').showModal()
  }

  function clearCode() {
    clearInterval(codeTimer)
    $('code').textContent = ''
    recipientId = grantId = null
    $('recipient').textContent = ''
    $('copy-result').textContent = ''
    $('invitation').close()
  }

  function tick() {
    const seconds = Math.ceil((codeExpires - Date.now()) / 1000)
    if (seconds <= 0) {
      clearCode()
      message('elapsed')
      return false
    }
    $('countdown').textContent = Math.floor(seconds / 60) + ':' + String(seconds % 60).padStart(2, '0')
    return true
  }

  function showCode(deviceId, {id, code, expires}) {
    grantId = id
    recipientId = deviceId
    codeExpires = expires
    if (!tick()) return
    $('recipient').textContent = deviceId ? state.devices.find(d => d.id === deviceId)?.label || deviceId : t('newDevice')
    $('share').textContent = t(deviceId ? 'share' : 'firstUse')
    $('code').textContent = code
    $('invitation').showModal()
    codeTimer = setInterval(tick, 500)
  }

  async function copyCode() {
    if (!tick()) return
    let result = 'copied'
    try {
      await navigator.clipboard.writeText($('code').textContent)
    } catch {
      result = 'manual'
    }
    if ($('invitation').open) $('copy-result').textContent = t(result)
  }

  function signOut(reason) {
    state = null
    clearTimeout(pendingTimer)
    clearCode()
    $('confirmation').close()
    $('confirm-revoke').onclick = null
    for (const id of ['devices','invites','target','summary']) $(id).replaceChildren()
    $('dashboard').hidden = $('logout').hidden = true
    $('signin').hidden = false
    message(reason)
  }

  async function request(path, body) {
    const options = {cache: 'no-store', redirect: 'error', mode: 'same-origin', signal: AbortSignal.timeout(15000)}
    if (body) {
      options.method = 'POST'
      options.headers = {'Content-Type': 'application/json', 'X-Emocio-Admin': '1'}
      options.body = JSON.stringify(body)
    }
    const response = await fetch('/admin/api/' + path, options)
    if (!response.ok) throw response.status
    return response.json()
  }

  // Let a manual action supersede a slower status check.
  async function checkStatus() {
    if (document.hidden || !state || busy) return
    const previous = state
    try {
      const updated = await request('state')
      if (busy || state !== previous) return
      if ($('invitation').open && !updated.invites.some(i =>
        i.status === 'pending' && (grantId ? i.id === grantId :
          i.deviceId === recipientId && i.expires === codeExpires))) clearCode()
      if (JSON.stringify(updated) !== JSON.stringify(previous)) {
        $('confirmation').close()
        state = updated
        render()
      }
    } catch (status) {
      if (busy || state !== previous) return
      if (status === 401) signOut('ended')
      else message('failure')
    }
  }

  async function run(path, body) {
    if (busy) return
    busy = true
    $('dashboard').inert = $('logout').disabled = $('retry').disabled = true
    message(state ? null : 'checking')
    try {
      if (path) {
        try {
          const result = await request(path, body)
          if (path === 'logout') return signOut('signedOut')
          if (path === 'invite') showCode(body.deviceId ?? null, result)
          if (path === 'cancel') message('canceled')
          if (path === 'revoke') message('removed')
        } catch (status) {
          if (status !== 409) throw status
          message('conflict')
        }
      }
      state = await request('state')
      render()
      $('signin').hidden = true
      $('dashboard').hidden = $('logout').hidden = false
      if (notice === 'checking') message()
    } catch (status) {
      if (status === 401) signOut(path === 'login' ? 'invalid' : state ? 'ended' : null)
      else if (!state) signOut('failure')
      else message('failure')
    } finally {
      $('dashboard').inert = $('logout').disabled = $('retry').disabled = busy = false
    }
  }

  function start() {
    if (ticket) {
      run('login', {ticket})
      ticket = null
    } else run()
  }

  document.addEventListener('DOMContentLoaded', () => {
    $('language').onclick = () => { georgian = !georgian; translate() }
    $('retry').onclick = $('refresh').onclick = () => run()
    $('invite-new').onclick = () => {
      if (state?.selfService === true) run('invite', {minutes: 10})
    }
    $('logout').onclick = () => run('logout', {})
    $('keep').onclick = () => $('confirmation').close()
    $('dismiss').onclick = $('invitation').onclose = clearCode
    $('copy').onclick = copyCode
    window.addEventListener('hashchange', () => {
      ticket = takeTicket()
      if (ticket) start()
    })
    window.addEventListener('pagehide', () => signOut())
    window.addEventListener('pageshow', event => { if (event.persisted) location.reload() })
    setInterval(checkStatus, 30000)
    document.addEventListener('visibilitychange', () => {
      checkStatus()
      if ($('invitation').open) tick()
    })
    translate()
    start()
  })
})()
