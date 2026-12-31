'use strict';

(async () => {
  // Run before styles, xterm and crypto load. Keep the link in this scope only until parsed.
  function takeLink() {
    if (!location.hash) return null;
    const link = location.href;
    history.replaceState(null, '', location.pathname);
    return link;
  }
  let initialLink = takeLink();
  let onLink = link => { initialLink = link; };
  addEventListener('hashchange', () => {
    const link = takeLink();
    if (link) onLink(link);
  });
  if (document.readyState === 'loading') {
    await new Promise(resolve => document.addEventListener('DOMContentLoaded', resolve, { once: true }));
  }
  const ui = location.origin;
  const relay = new Map([
    ['https://app.emocio.dev', 'https://relay.emocio.dev'],
    ['https://127.0.0.1:19444', 'https://127.0.0.1:19443'],
    ['https://emocio.example.invalid', 'https://emocio-relay.example.invalid'],
  ]).get(ui);
  const byId = id => document.getElementById(id);
  if (!relay || !crypto.subtle) {
    byId('hint').textContent = 'Open the trusted HTTPS address shown in Emocio.';
    return;
  }
  const { derive, encode, decode, ProtocolError, maxPacket, maxPayload } = SealedCrypto;
  const pairing = byId('pairing');
  const pin = byId('pin');
  const screen = byId('screen');
  const keys = byId('keys');
  const reconnect = byId('reconnect');
  const cancelRetry = byId('cancel-retry');
  const remember = byId('remember');
  const trust = byId('trust');
  const pairAgain = byId('pair-again');
  const lab = ui === 'https://127.0.0.1:19444';
  const managedSite = lab || ui === 'https://app.emocio.dev';
  const stop = byId('stop');
  const upload = byId('upload');
  const picker = byId('upload-folder');
  const review = byId('upload-review');
  const nextStage = byId('workspace-next');
  let picking, handoff, queuedStage;
  const status = byId('status');
  const encoder = new TextEncoder();
  let active, access, recovery, saving = false, expiryTimer;

  function parseLink(text) {
    if (!text.startsWith(ui)) throw new ProtocolError();
    const match = /^\/d\/([\w-]{22})#([\w-]{43})\.([\w-]{43})$/.exec(text.slice(ui.length));
    if (!match) throw new ProtocolError();
    const [, id, ticket, key] = match;
    decode(id, 16);
    decode(ticket, 32);
    decode(key, 32);
    return { id, ticket, key };
  }

  const storageKey = id => 'emocio.sealed.' + id;

  // Compare the saved session inside the transaction. An old tab must never
  // refresh or delete credentials saved by a later pairing of the same device.
  function withRecord(id, operation) {
    return new Promise((resolve, reject) => {
      const open = indexedDB.open('emocio.sealed', 1);
      open.onupgradeneeded = () => open.result.createObjectStore('sessions');
      let blocked = false;
      open.onerror = open.onblocked = () => { blocked = true; reject(new Error()); };
      open.onsuccess = () => {
        const db = open.result;
        if (blocked) return db.close();
        try {
          const tx = db.transaction('sessions', 'readwrite');
          const store = tx.objectStore('sessions');
          const req = store.get(id);
          let result;
          req.onsuccess = () => { result = operation(store, req.result); };
          tx.oncomplete = () => resolve(result);
          tx.onabort = () => reject(new Error());
        } catch (error) { reject(error); }
        finally { db.close(); }
      };
    });
  }

  // Separate from the expiring session. Only a matching encrypted Android
  // acknowledgement promotes a pending key. Keep just a reference in the UI.
  const trustKey = id => 'trust:' + id;
  let trusted, pending;
  function fingerprint(digest) {
    return Array.from(decode(digest, 32).subarray(0, 6), b => b.toString(16).padStart(2, '0')).join('').toUpperCase();
  }

  function approved(id, record) {
    if (record?.approved !== true || record.key?.extractable !== false ||
        record.key.algorithm?.name !== 'HMAC' || record.key.algorithm.hash?.name !== 'SHA-256') return;
    const managed = record.managed === true;
    if (managed ? !managedSite || record.origin !== ui : !lab) return;
    decode(record.digest, 32);
    return { id, digest: record.digest, managed };
  }

  function discardRequest({ id, digest }) {
    const name = trustKey(id);
    return withRecord(name, (store, record) => {
      if (record?.candidate?.digest === digest) {
        delete record.candidate;
        store.put(record, name);
      } else if (record?.digest === digest && !record.approved) store.delete(name);
    });
  }

  function removeTrust({ id, digest }) {
    const name = trustKey(id);
    return withRecord(name, (store, record) => {
      if (record?.digest === digest) store.delete(name);
    });
  }

  function cancelRequest() {
    if (!pending) return '';
    const code = fingerprint(pending.digest);
    clearTimeout(pending.timer);
    discardRequest(pending).catch(() => {});
    pending = null;
    return ' If listed, remove ' + code + ' from Trusted Devices on Android.';
  }

  async function requestTrust(session) {
    const id = access.id;
    const name = trustKey(id);
    const seed = crypto.getRandomValues(new Uint8Array(32));
    try {
      const key = await crypto.subtle.importKey('raw', seed, { name: 'HMAC', hash: 'SHA-256' }, false, ['sign']);
      const hash = new Uint8Array(await crypto.subtle.digest('SHA-256', seed));
      const digest = encode(hash);
      const code = fingerprint(digest);
      const stored = await withRecord(name, (store, record) => {
        if (active !== session) return false;
        // A fresh QR can renew a revoked pairing. Keep the previous key until approval.
        const candidate = { key, digest, approved: false, managed: session.managed, origin: ui };
        store.put(record?.approved ? { ...record, candidate } : candidate, name);
        return true;
      });
      if (!stored) throw new Error();
      if (active !== session) return await discardRequest({ id, digest });
      const timer = setTimeout(() => {
        show('Connected', 'Approval expired.' + cancelRequest());
      }, 120000);
      pending = { id, digest, timer };
      session.requested = true;
      show('Connected', 'Compare ' + code + ' with Android. Only trust a private profile. If interrupted, remove this code from Trusted Devices on Android.');
      await send(5, seed);
    } finally { seed.fill(0); }
  }

  async function acceptTrust(session, digest) {
    const request = pending;
    if (!request || request.digest !== digest) throw new ProtocolError();
    clearTimeout(request.timer);
    const name = trustKey(request.id);
    const stored = await withRecord(name, (store, record) => {
      const candidate = record?.approved ? record.candidate : record;
      if (pending !== request || candidate?.digest !== digest) return false;
      store.put({ ...candidate, approved: true }, name);
      return true;
    });
    if (session !== active) return;
    if (!stored) throw new ProtocolError();
    trusted = { id: request.id, digest, managed: session.managed };
    pending = null;
    await saveTrustedSession(session);
  }

  const windowMs = 15 * 60000;
  const context = (id, digest) => encoder.encode('Emocio/browser/v1/' + ui + '/d/' + id +
    (digest ? '/trust/' + digest : ''));
  function erase({ id, saved }, expiredOnly = false) {
    return withRecord(id, (store, record) => {
      if (record && record.saved === saved && (!expiredOnly || record.expires <= Date.now())) store.delete(id);
    });
  }

  function refreshSaved() {
    if (!access?.saved) return;
    const { id, saved } = access;
    const expires = access.expires = Date.now() + windowMs;
    withRecord(id, (store, record) => {
      if (record?.saved === saved) store.put({ ...record, expires }, id);
    }).catch(() => {});
  }

  function writeTab() {
    try {
      const value = access.saved ? { saved: access.saved } : access;
      sessionStorage.setItem(storageKey(access.id), JSON.stringify(value));
    } catch { /* Memory only. */ }
  }

  function restoreTab() {
    const id = location.pathname.slice(3);
    decode(id, 16);
    if (location.pathname !== '/d/' + id || location.search) throw new ProtocolError();
    let tab;
    try { tab = JSON.parse(sessionStorage.getItem(storageKey(id))); } catch { /* Storage unavailable. */ }
    if (!tab?.token) return { id, marker: tab?.saved };
    const { token, key } = tab;
    decode(token, 32);
    decode(key, 32);
    return { id, token, key };
  }

  function restoreSaved(id) {
    return withRecord(id, (store, record) => {
      if (!record) return;
      const { saved, expires } = record;
      if (typeof saved !== 'string' || !Number.isSafeInteger(expires) ||
          expires <= Date.now() || expires > Date.now() + windowMs) {
        store.delete(id);
        return;
      }
      return { id, saved, expires, trustedDigest: record.trustedDigest };
    });
  }

  // A bookmark holds only a reference. Re-read on click in case a different
  // tab has forgotten this browser or paired a different session since load.
  async function unlock({ id, saved, trustedDigest }) {
    const record = await withRecord(id, (_, value) => value);
    if (record?.saved !== saved || record.trustedDigest !== trustedDigest ||
        record.expires <= Date.now() || record.key?.extractable !== false)
      throw new ProtocolError();
    const bytes = await crypto.subtle.decrypt({
      name: 'AES-GCM', iv: decode(saved, 12), additionalData: context(id, trustedDigest),
    }, record.key, record.ciphertext);
    if (bytes.byteLength !== 64) throw new ProtocolError();
    return { token: encode(new Uint8Array(bytes, 0, 32)), key: encode(new Uint8Array(bytes, 32)) };
  }

  function forget(expiredOnly = false) {
    clearTimeout(expiryTimer);
    if (access?.saved) erase(access, expiredOnly).catch(() => {});
    try { if (access) sessionStorage.removeItem(storageKey(access.id)); } catch { /* Storage unavailable. */ }
    access = null;
  }

  let bookmark = false;
  try {
    if (!initialLink) {
      const tab = restoreTab();
      access = tab.token ? tab : globalThis.indexedDB && await restoreSaved(tab.id).catch(() => null);
      // A QR tab or a manually remembered session is independent of any old
      // trust record, including one that Android has since revoked.
      if (managedSite && globalThis.indexedDB && (!access || access.trustedDigest))
        trusted = await withRecord(trustKey(tab.id), (_, record) => approved(tab.id, record)).catch(() => null);
      if (access?.trustedDigest && trusted?.digest !== access.trustedDigest) forget();
      bookmark = access?.saved && tab.marker !== access.saved;
    }
    // A new QR can arrive while IndexedDB opens. It always takes priority.
    if (initialLink) {
      access = trusted = null;
      bookmark = false;
      access = parseLink(initialLink);
    }
  } catch { /* Prompt for a fresh link. */ }
  initialLink = null;

  const term = new Terminal({
    fontFamily: 'Menlo, Consolas, monospace', fontSize: 14, lineHeight: 1.2,
    cursorBlink: true, scrollback: 3000, logLevel: 'off',
    linkHandler: { activate() {} },
    theme: {
      background: '#0b1018', foreground: '#f1f7fc', cursor: '#65f3ca',
      cursorAccent: '#0b1018', selectionBackground: '#32465a',
      black: '#26374b', red: '#ff887e', green: '#65f3ca', yellow: '#f2cf83',
      blue: '#7bb8ff', magenta: '#d4a5ff', cyan: '#79deef', white: '#e6eef6',
    },
  });
  const fit = new FitAddon.FitAddon();
  term.loadAddon(fit);
  term.open(screen);

  function show(label, message) {
    const live = label === 'Connected';
    status.textContent = label;
    status.dataset.live = String(live);
    status.dataset.alwaysOn = String(live && !!active?.alwaysOn);
    cancelRetry.hidden = !recovery;
    reconnect.hidden = !!recovery;
    const prefix = trusted ? fingerprint(trusted.digest) + ' · ' : '';
    byId('hint').textContent = message.startsWith(prefix) ? message : prefix + message;
    screen.inert = keys.disabled = !live;
    reconnect.disabled = !(access?.token || access?.saved || trusted) || !!active || !!recovery || label === 'Stopping' || saving;
    pairAgain.hidden = !trusted || !!active || !!recovery || label === 'Stopping';
    trust.hidden = !trusted && !(active?.qr && (lab || active.managed));
    trust.disabled = trust.hidden || saving || !!pending || label === 'Stopping' ||
      (trusted ? !!active && !live && !recovery : !live || !!active.requested);
    trust.dataset.state = pending ? 'pending' : trusted ? 'trusted' : 'new';
    trust.textContent = pending ? 'Awaiting approval' : trusted ? 'Forget device' : 'Trust device';
    trust.title = trusted ? 'Forget this profile locally. Revoke access on Android to remove the device.' :
      'Allow this private profile to reconnect after Linux restarts. Approve on Android.';
    stop.disabled = !live;
    const managed = live && active.managed;
    const labTools = lab && live && !managed;
    const transfer = labTools || (managed && active.workspace);
    dashboard.hidden = !labTools && !managed;
    dashboard.onclick = dashboard.hidden ? undefined : openDashboard;
    byId('lab-tools').hidden = !labTools;
    byId('server-status').hidden = !managed;
    byId('dashboard-actions').hidden = !(managed && active.workspace);
    if (!dashboard.hidden) {
      byId('dashboard-mode').textContent = labTools ? 'Emocio / Local lab' : 'Emocio / Server status';
      byId('session-kind').textContent = 'Encrypted session · ' +
        (trusted ? 'Trusted device' : 'Paired browser') + (active.alwaysOn ? ' · Always-on' : '');
    }
    if (!live) { resetDashboard(); clearUpload(); clearSnapshot(); }
    desk.bind(managed && active.workspace ? active : null);
    upload.hidden = !transfer;
    upload.disabled = !transfer || !!handoff;
    const saved = !!access?.saved;
    remember.hidden = !!(trusted || pending);
    remember.disabled = remember.hidden || saving || (!live && (!saved || reconnect.disabled));
    remember.dataset.saved = String(saved);
    remember.textContent = saved ? 'Forget browser' : 'Remember browser';
    clearTimeout(expiryTimer);
    if (saved && !reconnect.disabled) {
      expiryTimer = setTimeout(() => {
        forget(true);
        prompt('Reconnect window expired. Start a new session on Android.');
      }, Math.max(0, access.expires - Date.now()));
    }
  }

  trust.onclick = async () => {
    if (trust.disabled) return;
    if (recovery) cancelRecovery();
    if (active) active.alwaysOn = false;
    const session = active;
    saving = trust.disabled = remember.disabled = reconnect.disabled = true;
    try {
      if (trusted) {
        await removeTrust(trusted);
        trusted = null;
        if (access?.saved) {
          await erase(access);
          if (access) {
            delete access.trustedDigest;
            delete access.saved;
            delete access.expires;
          }
        }
        if (!active) {
          forget();
          return prompt('Forgotten here. Revoke the device on Android to remove its access.');
        }
        writeTab();
        byId('hint').textContent = 'Forgotten here. Stop ends this session. Revoke the device on Android to remove its access.';
      } else await requestTrust(session);
    } catch {
      byId('hint').textContent = 'Could not update this browser. Check storage permissions and manage trusted devices on Android.';
    } finally {
      saving = false;
      show(status.textContent, byId('hint').textContent);
    }
  };

  async function saveSession(current, trustedDigest) {
    const { id, token, key } = current;
    const wrappingKey = await crypto.subtle.generateKey({ name: 'AES-GCM', length: 256 }, false, ['encrypt', 'decrypt']);
    const iv = crypto.getRandomValues(new Uint8Array(12));
    const bytes = new Uint8Array(64);
    bytes.set(decode(token, 32));
    bytes.set(decode(key, 32), 32);
    const ciphertext = await crypto.subtle.encrypt({ name: 'AES-GCM', iv, additionalData: context(id, trustedDigest) }, wrappingKey, bytes);
    const record = { key: wrappingKey, saved: encode(iv), ciphertext, expires: Date.now() + windowMs, trustedDigest };
    if (current !== access || !active) return;
    await withRecord(id, store => store.put(record, id));
    if (current !== access || !active) return await erase({ id, saved: record.saved });
    current.trustedDigest = trustedDigest;
    current.saved = record.saved;
    current.expires = record.expires;
    writeTab();
  }

  async function saveTrustedSession(session) {
    let message = 'Bookmark this address. After restarting Linux, enable encrypted access on Android and reconnect.';
    try {
      await saveSession(access, trusted.digest);
    } catch { message = 'Device trusted. Could not save the current session. Keep this tab open.'; }
    if (session === active) {
      session.trustHint = message;
      show('Connected', message);
    }
  }

  remember.onclick = async () => {
    if (remember.disabled || !access) return;
    const current = access;
    const { saved } = current;
    saving = remember.disabled = true;
    try {
      if (saved) {
        await erase(current);
        if (current !== access) return;
        delete current.saved;
        delete current.expires;
        if (!active) {
          forget();
          return prompt();
        }
        writeTab();
        byId('hint').textContent = 'Browser forgotten. Only this tab can reconnect.';
      } else {
        trust.disabled = true;
        await saveSession(current);
        if (current !== access || !active) return;
        byId('hint').textContent = 'Bookmark this address. Anyone using this browser profile can reconnect within 15 minutes of disconnecting.';
      }
    } catch {
      if (current === access) byId('hint').textContent = saved ?
        'Could not forget this browser. Stop access on Android.' : 'Could not save this session. Keep this tab open.';
    } finally {
      saving = false;
      show(status.textContent, byId('hint').textContent);
    }
  };

  function prompt(message = '') {
    if (trusted) return show('Trusted device', message || 'Enable encrypted access on Android, then select Reconnect.');
    show('Offline', 'Pair this tab with Android.');
    byId('pair-error').textContent = message;
    pairing.showModal();
  }

  // Only a live tab that received Android's encrypted Always-on acknowledgement
  // can retry. Each attempt gets its own attachment, input queue and counters.
  function clearRecovery() {
    if (!recovery) return;
    clearTimeout(recovery.timer);
    clearTimeout(recovery.limit);
    recovery = null;
  }

  function cancelRecovery(message = 'Automatic reconnect cancelled. Select Reconnect to try again.') {
    if (!recovery) return;
    clearRecovery();
    active?.abort();
    active = null;
    if (!access?.token) forget();
    show('Offline', message);
  }

  function retryNow() {
    if (!recovery || active) return;
    if (Date.now() >= recovery.until) return cancelRecovery('Automatic reconnect expired. Select Reconnect to try again.');
    clearTimeout(recovery.timer);
    connect();
  }
  cancelRetry.onclick = () => cancelRecovery();
  addEventListener('online', retryNow);

  function scheduleRetry() {
    if (!recovery) {
      recovery = { delay: 1000, until: Date.now() + windowMs,
        limit: setTimeout(() => cancelRecovery('Automatic reconnect expired. Select Reconnect to try again.'), windowMs) };
    }
    // A lost claim response must never cause the one-time ticket to be resent.
    if (!access?.token) forget();
    show('Reconnecting', 'Always-on · Retrying in ' + recovery.delay / 1000 + 's. Check the last command after reconnecting.');
    recovery.timer = setTimeout(retryNow, recovery.delay);
    recovery.delay = Math.min(30000, recovery.delay * 2);
  }

  function disconnect(session, error, ended = false) {
    if (active !== session) return;
    active = null;
    const interrupted = cancelRequest();
    session.abort();
    term.reset();
    // A live token can go stale during /alive or /send before the stream closes.
    // Only an already authenticated session can take this path, never a rejected claim.
    const staleToken = session.alwaysOn && error?.status === 403;
    const transient = !(error instanceof ProtocolError) && (staleToken || !error?.status ||
      [408, 409, 410, 429].includes(error.status) || error.status >= 500);
    if (trusted && (session.alwaysOn || recovery) && transient && !ended) return scheduleRetry();
    clearRecovery();
    if (trusted && !access?.token) {
      forget();
      show('Access unavailable', 'Could not reconnect. Enable encrypted access on Android and retry, or use a new QR if revoked.');
    } else if (error instanceof ProtocolError) {
      forget();
      prompt('Could not verify the encrypted session. Stop access on Android and get a new link.' + interrupted);
    } else if (!error || [401, 403, 410].includes(error.status)) {
      forget();
      prompt('Access ended or the link expired. Start a new session on Android.' + interrupted);
    } else if (!access.token) {
      forget();
      prompt('Could not claim this link. Check the relay and request a new link on Android.');
    } else if (error.status === 409) {
      show('In use', 'Close the other tab and reconnect.' + interrupted);
    } else {
      show('Offline', 'Reconnect within 15 minutes. Check the last command before typing again.' + interrupted);
    }
  }

  async function post(session, path, body = null) {
    const { id, token, ticket } = access;
    const stream = path === '/stream';
    const nonce = path === '/nonce';
    const keepalive = path === '/detach';
    const signal = keepalive ? undefined : stream ? session.signal :
      AbortSignal.any([session.signal, AbortSignal.timeout(10000)]);
    const response = await fetch(relay + '/d/' + id + path, {
      method: 'POST', credentials: 'omit', cache: 'no-store', redirect: 'error',
      referrerPolicy: 'no-referrer', body, signal, keepalive,
      headers: { ...(nonce ? {} : { Authorization: 'Bearer ' + (path === '/claim' ? ticket : token) }),
        'X-Client-Id': encode(session.client) },
    });
    if (response.status !== (stream || nonce || path === '/claim' ? 200 : 204)) throw response;
    return response;
  }

  async function responseToken(response) {
    const reader = response.body.getReader();
    let token = '';
    while (true) {
      const { value, done } = await reader.read();
      if (done) break;
      if (token.length + value.length > 43) throw new ProtocolError();
      token += String.fromCharCode(...value);
    }
    decode(token, 32);
    return token;
  }

  async function freshTrust(session) {
    const { id, digest } = trusted;
    const nonce = await responseToken(await post(session, '/nonce'));
    const key = await withRecord(trustKey(id), (_, record) =>
      approved(id, record)?.digest === digest ? record.key : null);
    if (!key) throw new ProtocolError();
    const sign = async purpose => encode(new Uint8Array(await crypto.subtle.sign('HMAC', key,
      encoder.encode('Emocio/trust/v1/' + id + '/' + nonce + '/' + purpose))));
    const next = { id, ticket: await sign('ticket'), key: await sign('key') };
    if (active !== session) return;
    access = next;
    await claim(session);
    session.trustClaim = true;
  }

  async function claim(session) {
    const token = await responseToken(await post(session, '/claim'));
    if (session !== active) return;
    access = { id: access.id, key: access.key, token };
    if (!trusted) writeTab();
    // A successful one-time claim means any earlier session has ended.
    // Never carry its opt-in forward to this new pairing.
    const { id } = access;
    withRecord(id, (store, record) => {
      if (record && active === session) store.delete(id);
    }).catch(() => {});
  }

  // Read only the declared, bounded record even if a transport chunk contains several frames.
  async function* records(body) {
    const reader = body.getReader();
    const header = new Uint8Array(5);
    let part = header, used = 0;
    while (true) {
      const { value, done } = await reader.read();
      if (done) {
        if (part !== header || used) throw new ProtocolError();
        return;
      }
      for (let i = 0; i < value.length;) {
        const n = Math.min(part.length - used, value.length - i);
        part.set(value.subarray(i, i + n), used);
        used += n;
        i += n;
        if (used !== part.length) continue;
        used = 0;
        if (part === header) {
          const size = new DataView(header.buffer).getUint32(1);
          if (header[0] === 5 || (managedSite && header[0] === 6)) {
            if (size !== 1) throw new ProtocolError();
          } else if (header[0] !== 8 || size < 29 || size > maxPacket) throw new ProtocolError();
          part = new Uint8Array(size);
        } else {
          // Proxy keepalives are outside the encrypted stream and never reach the terminal.
          if (header[0] === 5 || (managedSite && header[0] === 6)) {
            if (part[0] !== 0) throw new ProtocolError();
            // This untrusted relay hint can only stop recovery.
            if (header[0] === 6) yield null;
          } else yield part;
          part = header;
        }
      }
    }
  }

  // The shell may already have received a dropped request. Never resend input.
  function send(kind, bytes) {
    const session = active;
    if (!session || keys.disabled) return;
    session.queue = session.queue.then(async () => {
      if (session !== active) return;
      const packet = await session.box.seal(kind, bytes);
      if (session === active) await post(session, '/send', packet);
    }).catch(error => disconnect(session, error));
    return session.queue;
  }

  // A folder picker does not expose link metadata. Only select a freshly reviewed --plain export.
  const excluded = new Set(('node_modules venv vendor __pycache__ target build dist cache caches ' +
    'coverage deriveddata pods env auth auth.json cookies cookies.sqlite logins.json chrome chromium ' +
    'firefox profiles browser default sessions').split(' '));
  const sensitive = /(^|[._-])(dotenv|env|auth|cookies?|credentials?|secrets?|passwords?|tokens?|id_(rsa|dsa|ecdsa|ed25519)|google-services|service[-_]?account|api[-_]?keys?)([._-]|$)/i;
  const skipped = /\.(pem|key|pfx|p12|p8|keystore|jks|kdbx|der|o|a|dylib|so|dll|exe|node|pyc|class|jar|apk|wasm|app|bin|zip|gz)$/i;
  const credential = /-----BEGIN [^\n]*PRIVATE KEY|\bBearer\s+\S+|\b(?:sk-|gh[pousr]_|github_pat_)\S{8,}|AKIA[A-Z0-9]{16}|(?:token|secret|password|cookie|authorization|api[_-]?key)['"]?\s*[:=]\s*\S|:\/\/[^/\s]+@|[?&](?:key|signature|token)=/i;

  const desk = workspacePanel({byId, encode, decode, credential, send: bytes => send(8,bytes)});
  const MiB = 1024 * 1024;
  const uploadLimits = { count: 2048, total: 8 * MiB, each: MiB };
  const snapshotLimits = { count: 64, total: 262144, each: 262144 };

  function selection(files, limits = uploadLimits) {
    if (!files.length || files.length > limits.count) throw new Error();
    const seen = new Map();
    let folder, size = 0;
    const entries = files.map(file => {
      const [root, ...parts] = file.webkitRelativePath.split('/');
      const path = parts.join('/');
      folder ??= root;
      size += file.size;
      if (!root || root !== folder || root.startsWith('.') || !path || path.length > 180 ||
          credential.test(path) || file.size > limits.each || size > limits.total) throw new Error();
      let prefix = '';
      for (const [index, part] of parts.entries()) {
        if (!/^[a-zA-Z0-9_][a-zA-Z0-9_.-]*$/.test(part) || part.endsWith('.') ||
            excluded.has(part.toLowerCase()) || sensitive.test(part) || skipped.test(part)) throw new Error();
        prefix += '/' + part;
        const key = prefix.toLowerCase();
        const leaf = index === parts.length - 1;
        if (seen.has(key) && (leaf || seen.get(key) !== prefix)) throw new Error();
        seen.set(key, leaf ? null : prefix);
      }
      return { path, file };
    });
    entries.sort((a, b) => a.path < b.path ? -1 : a.path > b.path ? 1 : 0);
    return { entries, size };
  }

  async function bundle(files, current) {
    const { entries, size } = selection(files);
    const pairs = [];
    const decoder = new TextDecoder('utf-8', { fatal: true });
    for (const { path, file } of entries) {
      const data = new Uint8Array(await file.arrayBuffer());
      if (current !== handoff || data.length !== file.size) throw new Error();
      const text = decoder.decode(data);
      if (text.includes('\0') || text.startsWith('MZ') || text.startsWith('\x7fELF') ||
          credential.test(text)) throw new Error();
      let raw = '';
      for (let i = 0; i < data.length; i += 8192)
        raw += String.fromCharCode(...data.subarray(i, i + 8192));
      pairs.push([path, btoa(raw)]);
    }
    const bytes = encoder.encode(JSON.stringify(pairs));
    if (bytes.length > 12 * MiB) throw new Error();
    const hash = new Uint8Array(await crypto.subtle.digest('SHA-256', bytes));
    return { bytes, hash, size, names: entries.map(row => row.path) };
  }

  const hex = bytes => Array.from(bytes, byte => byte.toString(16).padStart(2, '0')).join('');

  // Never trust terminal output to choose a command, enable input or indicate trust.
  const dashboard = byId('dashboard');
  const overview = byId('overview');
  const preview = byId('preview');
  const previewOpen = byId('preview-open');
  const previewFrame = byId('preview-frame');
  let offer, watching;
  function closePreview() {
    watching = null;
    if (preview.open) preview.close();
    if (previewFrame.srcdoc) previewFrame.removeAttribute('srcdoc');
    byId('preview-source').textContent = '';
  }
  function openDashboard() {
    if (!active || keys.disabled || dashboard.hidden) return;
    byId('dashboard-import').disabled = upload.disabled;
    overview.showModal();
  }
  byId('overview-close').onclick = () => overview.close();

  function useDashboard(action) {
    return () => {
      if (!overview.open || !active?.workspace || keys.disabled) return;
      overview.close();
      action();
    };
  }
  byId('dashboard-files').onclick = useDashboard(() => desk.showPanel());
  byId('dashboard-history').onclick = useDashboard(() => desk.showPanel(true));

  const reportLifetime = 90000;
  const reportMetrics = ['uptime', 'cpu', 'agents', 'memory', 'disk', 'battery', 'temperature', 'thermal'];
  let reportTimer;
  function heatAlert(level) {
    const label = level ? 'Dashboard · Heat alert' : 'Dashboard';
    if (dashboard.textContent !== label) dashboard.textContent = label;
    dashboard.dataset.heat = level >= 3 ? 'high' : level ? 'warm' : '';
  }

  function clearReport(state) {
    heatAlert(0);
    clearTimeout(reportTimer);
    byId('dashboard-tip').textContent = '';
    dashboard.dataset.report = byId('report-time').dataset.report = state;
    for (const name of reportMetrics) byId('server-' + name).textContent = '—';
    byId('report-time').textContent = state === 'waiting' ? 'Waiting for Android to report…' :
      'Stale or unavailable report. Check the connection and both device clocks.';
  }

  // Status uses a dedicated encrypted frame. Never parse a PTY report on a managed session.
  function serverReport(bytes) {
    let row;
    try {
      if (bytes.length <= 512) row = JSON.parse(new TextDecoder('utf-8', { fatal: true }).decode(bytes));
    } catch { /* A malformed report cannot affect terminal access. */ }
    if (!Number.isSafeInteger(row?.time)) return clearReport('stale');
    const age = Date.now() - row.time;
    if (age < -5000 || age >= reportLifetime) return clearReport('stale');
    clearTimeout(reportTimer);
    dashboard.dataset.report = byId('report-time').dataset.report = 'fresh';
    byId('report-time').textContent = 'Android report · ' + new Date(row.time).toLocaleTimeString();
    // Expire from sampling time, including on repeated or delayed delivery.
    reportTimer = setTimeout(() => clearReport('stale'), reportLifetime - Math.max(0, age));
    function metric(name, value, max, format, min = 0) {
      byId('server-' + name).textContent =
        Number.isSafeInteger(value) && value >= min && value <= max ? format(value) : '—';
    }
    metric('uptime', row.uptimeSec, 2147483647, n => Math.floor(n / 3600) + 'h ' + Math.floor(n / 60) % 60 + 'm');
    metric('cpu', row.cpu, 100, n => n + '%');
    metric('agents', row.agents, 3, n => ['None detected', 'Claude', 'Codex', 'Claude · Codex'][n]);
    metric('memory', row.availableMiB, 2147483647, n => n + ' MiB');
    metric('disk', row.diskMiB, 2147483647, n => n + ' MiB');
    metric('battery', row.level, 100, n => n + '%' + (row.charging === true ? ' · Charging' : ''));
    metric('temperature', row.temperature, 1500, n => (n / 10).toFixed(1) + ' °C', -1000);
    metric('thermal', row.thermal, 6, n => ['Normal', 'Light', 'Moderate', 'Severe', 'Critical', 'Emergency', 'Shutdown'][n]);
    const tips = [];
    const valid = name => byId('server-' + name).textContent !== '—';
    // Older Android clients only report sensors. Never infer an automatic stop from a reading.
    const protection = Number.isSafeInteger(row.protection) && row.protection >= 0 && row.protection <= 4
      ? row.protection : 0;
    const batteryHeat = valid('temperature') ? [380, 400, 430, 450].filter(t => row.temperature >= t).length : 0;
    const heat = Math.max(protection, batteryHeat, valid('thermal') ? row.thermal : 0);
    heatAlert(heat);
    if (heat >= 4) tips.push('Critical heat alert. Stop work and check the phone before restarting.');
    else if (heat === 3) tips.push('High heat alert. Pause demanding tasks and let the phone cool down.');
    else if (heat === 2) tips.push(protection === 2 ? 'Thermal protection is active. New work is restricted.' :
      'The phone is hot. Wait before starting more work.');
    else if (heat === 1) tips.push(protection === 1 ? 'Thermal protection is active. Performance is reduced.' :
      'The phone is warm. Keep tasks light.');
    else if (valid('battery') && row.level <= 20 && row.charging === false) tips.push('Connect a charger before a long task.');
    if (valid('disk') && row.diskMiB < 1024) tips.push('Free up Android storage before moving files.');
    const tip = byId('dashboard-tip');
    const message = tips.join(' ');
    if (tip.textContent !== message) tip.textContent = message;
  }

  function resetDashboard() {
    if (overview.open) overview.close();
    clearReport('waiting');
    byId('session-kind').textContent = '';
    closePreview();
    for (const name of ['project', 'uptime', 'memory', 'disk']) byId('metric-' + name).textContent = '—';
    byId('last-sample').textContent = 'Check that the shell is idle before requesting a report.';
  }

  // Rebuild a small set of presentational elements from an inert template.
  // No active attributes, forms, URLs, nested contexts, SVG, scripts or redirects.
  // The empty iframe sandbox and restrictive CSP also apply on every update.
  function staticPage(html, css) {
    const tags = new Set(('article aside header footer main section nav h1 h2 h3 h4 h5 h6 ' +
      'div p pre span b strong i em small sup sub code a button br hr ul ol li dl dt dd ' +
      'table thead tbody tfoot tr th td caption blockquote time mark figure figcaption style').split(' '));
    const source = document.createElement('template');
    source.innerHTML = html;
    const result = document.createElement('template');
    let budget = 12000;
    function copy(nodes, dest, depth) {
      for (const node of nodes) {
        if (--budget < 0 || depth > 80) throw new Error();
        if (node.nodeType === 3) { dest.append(node.data); continue; }
        if (node.namespaceURI !== 'http://www.w3.org/1999/xhtml' || !tags.has(node.localName)) continue;
        const safe = result.ownerDocument.createElement(node.localName);
        for (const name of ['class', 'id', 'style', 'lang', 'dir', 'colspan', 'rowspan']) {
          if (node.hasAttribute(name)) safe.setAttribute(name, node.getAttribute(name));
        }
        if (node.localName === 'style') safe.textContent = node.textContent.replaceAll('<', '\\3c ');
        else copy(node.childNodes, safe, depth + 1);
        dest.append(safe);
      }
    }
    copy(source.content.childNodes, result.content, 0);
    return '<!doctype html><meta charset="utf-8">' +
      '<meta http-equiv="Content-Security-Policy" content="default-src \'none\'; ' +
      'style-src \'unsafe-inline\'; form-action \'none\'; base-uri \'none\'">' +
      '<style>' + css.replaceAll('<', '\\3c ') + '</style>' + result.innerHTML;
  }

  function renderPreview() {
    if (!offer || !active || keys.disabled) return closePreview();
    try {
      previewFrame.srcdoc = staticPage(offer.html, offer.css);
      watching = offer.files;
      byId('preview-source').textContent = watching + ' · Received ' + new Date().toLocaleTimeString();
      if (!preview.open) preview.showModal();
    } catch {
      closePreview();
      byId('hint').textContent = 'Cannot preview this page. Try simpler HTML.';
    }
  }

  if (lab) {
    for (const [id, action] of Object.entries({
      'refresh-guest': 'overview', 'guest-list': 'list', 'guest-diff': 'diff',
      'guest-tools': 'tools', 'guest-agents': 'health',
    })) {
      byId(id).onclick = () => {
        const session = active;
        const command = 'emocio ' + action;
        if (!session || session.managed || keys.disabled || !overview.open ||
            !confirm('Only run at an empty Linux shell prompt. Run ' + command + ' now?')) return;
        if (active !== session || keys.disabled) return;
        input(encoder.encode(command + '\r'));
        if (action !== 'overview') { overview.close(); term.focus(); }
      };
    }
    term.parser.registerOscHandler(7719, value => {
      if (!active || active.managed || keys.disabled || value.length > 512) return true;
      try {
        const { project, freeMiB, diskMiB, uptime } = JSON.parse(value);
        if (typeof project !== 'string' || !/^[a-zA-Z0-9_][a-zA-Z0-9_.-]{0,63}$/.test(project) ||
            ![freeMiB, diskMiB, uptime].every(n => Number.isSafeInteger(n) && n >= 0)) return true;
        byId('metric-project').textContent = project;
        byId('metric-memory').textContent = freeMiB + ' MiB';
        byId('metric-disk').textContent = diskMiB + ' MiB';
        byId('metric-uptime').textContent = Math.floor(uptime / 3600) + 'h ' + Math.floor(uptime / 60) % 60 + 'm';
        byId('last-sample').textContent = 'Unverified terminal report · Received ' + new Date().toLocaleTimeString();
      } catch { /* Ignore unrelated terminal sequences. */ }
      return true;
    });
    previewOpen.onclick = renderPreview;
    byId('preview-close').onclick = closePreview;
    preview.oncancel = closePreview;
  }

  // OSC records are untrusted terminal output. Only live lab sessions may offer
  // a bounded JSON download. Never execute a record, paste it or save automatically.
  const saveSnapshot = byId('snapshot-save');
  let snapshot;
  function clearSnapshot(updating = false) {
    if (!updating) closePreview();
    previewOpen.hidden = true;
    offer = null;
    snapshot = undefined;
    saveSnapshot.hidden = true;
  }

  async function receiveSnapshot(value, session) {
    if (session !== active || !canTransfer()) return;
    clearSnapshot(true);
    try {
      if (value.length > 393216 + 65 || !/^[a-f0-9]{64};/.test(value)) return;
      const wire = value.slice(65);
      const hash = hex(new Uint8Array(await crypto.subtle.digest('SHA-256', encoder.encode(wire))));
      if (hash !== value.slice(0, 64) || session !== active || keys.disabled) return;
      const rows = JSON.parse(wire);
      if (!Array.isArray(rows) || rows.length > 64 || JSON.stringify(rows) !== wire) return;
      const decoder = new TextDecoder('utf-8', { fatal: true });
      const candidates = [];
      selection(rows.map(row => {
        if (!Array.isArray(row) || row.length !== 2 || typeof row[0] !== 'string' ||
            (row[1] !== null && typeof row[1] !== 'string')) throw new Error();
        const data = Uint8Array.from(atob(row[1] ?? ''), c => c.charCodeAt(0));
        const text = decoder.decode(data);
        if (text.includes('\0') || credential.test(text)) throw new Error();
        if (row[1] !== null) candidates.push({ name: row[0], text });
        return { webkitRelativePath: 'snapshot/' + row[0], size: data.length };
      }), snapshotLimits);
      const pages = candidates.filter(entry => entry.name.endsWith('.html'));
      const styles = candidates.filter(entry => entry.name.endsWith('.css'));
      if (lab && !session.managed && pages.length === 1 && styles.length <= 1 && rows.length === 1 + styles.length) {
        offer = { files: candidates.map(entry => entry.name).sort().join(' + '),
          html: pages[0].text, css: styles[0]?.text || '' };
        previewOpen.hidden = false;
        if (watching === offer.files && preview.open) renderPreview();
      }
      if (watching && watching !== offer?.files) closePreview();
      snapshot = wire;
      saveSnapshot.hidden = false;
      byId('hint').textContent = 'Review the snapshot hash before saving · SHA-256 ' + hash;
    } catch { /* Unrecognized terminal data never enables a download. */ }
    finally { if (session === active && !offer) closePreview(); }
  }

  async function resumeOffset(current) {
    const { bytes, hash } = current;
    // Match Inbox.chunk. Group hashes for large folders to keep a single probe.
    const group = bytes.length <= 375 * 12000 ? 12000 : 48000;
    const probe = new Uint8Array(40 + 32 * Math.ceil(bytes.length / group));
    const view = new DataView(probe.buffer);
    probe.set(hash);
    view.setUint32(32, bytes.length);
    view.setUint32(36, 0xffffffff);
    for (let pos = 0; pos < bytes.length; pos += group) {
      const block = bytes.subarray(pos, pos + group);
      probe.set(new Uint8Array(await crypto.subtle.digest('SHA-256', block)), 40 + (pos / group) * 32);
    }
    if (handoff !== current || current.session !== active) return null;
    const result = new Promise(resolve => {
      const timeout = setTimeout(() => resolve(null), 10000);
      current.resume = offset => { clearTimeout(timeout); resolve(offset); };
    });
    await send(6, probe);
    return result;
  }

  // A Mac export contains two independent inbox payloads and a local-only receipt.
  // Never upload the wrapper, trust its labels as commands or select the next task from PTY output.
  async function macWorkspace(files, current) {
    const groups = { project: [], assistant: [] };
    let root, receipt;
    for (const file of files) {
      const [folder, group, ...tail] = file.webkitRelativePath.split('/');
      root ??= folder;
      if (!root || root.startsWith('.') || root !== folder) throw Error();
      if (group === 'workspace.json' && !tail.length && !receipt && file.size <= 512) {
        receipt = file;
      } else {
        if (group !== 'project' && group !== 'assistant') throw Error();
        const path = tail.join('/');
        if (group === 'assistant' && !/^(harness\.json|payload\/[0-9a-f]{64}\.txt)$/.test(path)) throw Error();
        groups[group].push({webkitRelativePath: group + '/' + path, size: file.size,
          arrayBuffer: () => file.arrayBuffer()});
      }
    }
    if (!receipt) throw Error();
    const reader = new TextDecoder('utf-8',{fatal:true});
    const pins = JSON.parse(reader.decode(await receipt.arrayBuffer()));
    if (pins.version !== 1 || current !== handoff) throw Error();
    const project = await bundle(groups.project, current);
    if (hex(project.hash) !== pins.project) throw Error();
    if (!groups.assistant.length) {
      if (pins.assistant !== null) throw Error();
      return {...project, stage:'project'};
    }
    const assistant = await bundle(groups.assistant, current);
    if (hex(assistant.hash) !== pins.assistant) throw Error();
    const rows = JSON.parse(reader.decode(assistant.bytes));
    if (rows[0][0] !== 'harness.json') throw Error();
    const manifest = JSON.parse(reader.decode(Uint8Array.from(atob(rows[0][1]), c => c.charCodeAt(0))));
    const names = Object.keys(manifest.files);
    const payloads = new Set(Object.values(manifest.files).map(hash => 'payload/' + hash + '.txt'));
    if (manifest.version !== 1 || !names.length || names.length > 255 || payloads.size !== rows.length - 1 ||
        rows.slice(1).some(([path]) => !payloads.has(path)) ||
        names.some(name => !name || name.length > 180 || credential.test(name) || /[\u0000-\u001f\u007f\u202a-\u202e\u2066-\u2069]/.test(name)))
      throw Error();
    assistant.destinations = names.sort();
    return {...project, stage:'project', next:{...assistant,stage:'assistant',session:current.session}};
  }

  function reviewFiles(current) {
    const {names, size, hash, stage, destinations} = current;
    byId('upload-files').textContent = destinations ? 'Destinations\n' + destinations.join('\n') +
      '\n\nTransfer files\n' + names.join('\n') : names.join('\n');
    byId('upload-summary').textContent = names.length + ' selected · ' + size + ' bytes · SHA-256 ' + hex(hash);
    byId('upload-title').textContent = stage === 'assistant' ? 'Send skills and setup?' :
      stage === 'project' ? 'Send the project files?' : 'Send these files to Linux?';
    byId('upload-note').textContent = stage === 'assistant' ?
      'Finish importing your project first. Check emocio where. Skip emocio receive for skills, even if the terminal suggests it. Compare this digest with your Mac. Linux will ask you to review changes separately. MCP connections stay disabled.' :
      'Compare the digest with your Mac report. After sending, check Ready and confirm the import in Linux.' +
      (current.next ? ' Then choose Continue with skills.' : '');
    review.showModal();
  }

  function clearUpload() {
    nextStage.hidden = true;
    queuedStage = null;
    handoff?.resume?.(null);
    byId('upload-repair').checked = false;
    picking = handoff = null;
    picker.value = '';
    if (review.open) review.close();
    byId('upload-files').textContent = byId('upload-summary').textContent = '';
    upload.disabled = !canTransfer();
  }

  function canTransfer() {
    return !!active && !keys.disabled && (active.workspace || (lab && !active.managed));
  }

  if (managedSite) {
    term.parser.registerOscHandler(7717, async value => {
      await receiveSnapshot(value, active);
      return true;
    });
    term.parser.registerOscHandler(7718, value => {
      const current = handoff;
      const match = /^([0-9a-f]{64});([0-9]{1,8})$/.exec(value);
      if (match && current?.resume && current.session === active && match[1] === hex(current.hash)) {
        const offset = Number(match[2]);
        if (offset % 12000 === 0 && offset < current.bytes.length) current.resume(offset);
      }
      return true;
    });
    saveSnapshot.onclick = () => {
      if (!snapshot || !active || keys.disabled) return;
      const link = document.createElement('a');
      link.download = 'emocio-snapshot.json';
      link.href = URL.createObjectURL(new Blob([snapshot], { type: 'application/json' }));
      link.click();
      setTimeout(() => URL.revokeObjectURL(link.href), 10000);
      clearSnapshot();
    };
    function pick(mac) {
      if (!canTransfer() || upload.disabled) return;
      picking = {session:active, mac};
      picker.click();
    }
    upload.onclick = () => pick(false);
    byId('dashboard-import').onclick = useDashboard(() => pick(true));
    nextStage.onclick = () => {
      if (!canTransfer() || !queuedStage || queuedStage.session !== active || handoff) return;
      handoff = queuedStage;
      queuedStage = null;
      nextStage.hidden = upload.disabled = true;
      reviewFiles(handoff);
    };
    picker.onchange = async () => {
      const {session, mac} = picking || {};
      const files = Array.from(picker.files);
      picker.value = '';
      picking = null;
      if (!session || session !== active || upload.disabled || !files.length) return;
      clearUpload();
      upload.disabled = true;
      const current = handoff = { session };
      try {
        const result = await (mac ? macWorkspace(files, current) : bundle(files, current));
        if (current !== handoff || session !== active) return;
        Object.assign(current, result);
        reviewFiles(current);
      } catch {
        if (current !== handoff) return;
        clearUpload();
        byId('hint').textContent = mac ?
          'Choose the complete, unchanged folder created by Move workspace.command. Review and export it again if files changed.' :
          'Select a reviewed --plain folder with up to 2,048 safe text files, 1 MiB each and 8 MiB total.';
      }
    };
    review.oncancel = byId('upload-cancel').onclick = clearUpload;
    byId('upload-send').onclick = async () => {
      const current = handoff;
      if (!review.open || !current?.bytes || current.session !== active || keys.disabled) return;
      review.close();
      const { hash, bytes, session } = current;
      const hint = byId('hint');
      const repair = byId('upload-repair').checked;
      if (repair) hint.textContent = 'Checking saved chunks…';
      const start = repair ? await resumeOffset(current) : 0;
      if (current !== handoff || session !== active || keys.disabled) return;
      if (start === null) {
        clearUpload();
        hint.textContent = 'No repair response. Check emocio inbox before uploading again.';
        return;
      }
      for (let offset = start; offset < bytes.length; offset += 12000) {
        const data = bytes.subarray(offset, offset + 12000);
        const chunk = new Uint8Array(40 + data.length);
        const header = new DataView(chunk.buffer);
        chunk.set(hash);
        header.setUint32(32, bytes.length);
        header.setUint32(36, offset);
        chunk.set(data, 40);
        hint.textContent = 'Sending folder · ' + Math.floor(100 * offset / bytes.length) + '%';
        await send(6, chunk);
        if (current !== handoff || session !== active || keys.disabled) return;
      }
      clearUpload();
      queuedStage = current.next;
      nextStage.hidden = !queuedStage;
      hint.textContent = current.stage === 'assistant' ?
        'Compare Ready with your Mac. Skip emocio receive for skills. Check emocio where, review emocio portable harness and repeat with --approve APPROVAL. After verification, use emocio discard --confirm.' :
        'Look for Ready in the terminal. Review with emocio inbox. Import with emocio receive NAME.' +
        (queuedStage ? ' Then choose Continue with skills.' : ' To resume, reselect the folder.');
    };
  }

  function input(bytes) {
    for (let i = 0; i < bytes.length; i += maxPayload) send(1, bytes.subarray(i, i + maxPayload));
  }
  term.onData(text => input(encoder.encode(text)));
  term.onBinary(text => input(Uint8Array.from(text, c => c.charCodeAt(0))));
  const arrows = { up: 'A', down: 'B', right: 'C', left: 'D' };
  const codes = { interrupt: '\x03', esc: '\x1b', tab: '\t', enter: '\r' };
  keys.onclick = event => {
    const key = event.target.dataset.key;
    if (arrows[key]) term.input((term.modes.applicationCursorKeysMode ? '\x1bO' : '\x1b[') + arrows[key]);
    else if (codes[key]) term.input(codes[key]);
    term.focus();
  };
  screen.addEventListener('click', () => term.focus());
  screen.addEventListener('paste', event => {
    if (/[\x00-\x1f\x7f]/.test(event.clipboardData.getData('text/plain')) &&
        !confirm('This paste contains control characters and may run commands. Paste anyway?')) {
      event.preventDefault();
      event.stopPropagation();
    }
  }, true);

  function resize() {
    byId('size').textContent = term.cols + ' × ' + term.rows;
    if (term.cols < 1 || term.cols > 1000 || term.rows < 1 || term.rows > 1000) return;
    const size = new DataView(new ArrayBuffer(4));
    size.setUint16(0, term.cols);
    size.setUint16(2, term.rows);
    send(2, new Uint8Array(size.buffer));
  }
  term.onResize(resize);
  fit.fit();
  new ResizeObserver(() => fit.fit()).observe(screen);

  function ready(session) {
    if (access.saved) {
      refreshSaved();
      writeTab();
    }
    const hint = (lab || session.managed) && session.qr ?
      'Remember browser for 15 minutes, or choose Trust device to reconnect after Linux restarts.' :
      'End-to-end encrypted. Check the prompt before pressing Enter.';
    show('Connected', session.alwaysOn ?
      'Always-on · This tab retries for 15 minutes. Check the last command before typing.' : session.trustHint || hint);
    if (session.managed) reportTimer = setTimeout(() => clearReport('stale'), reportLifetime);
    const timer = setInterval(() => {
      if (active === session) post(session, '/alive').then(() => {
        if (active === session) refreshSaved();
      }).catch(error => disconnect(session, error));
    }, 30000);
    session.signal.addEventListener('abort', () => clearInterval(timer), { once: true });
    resize();
    term.focus();
  }

  // A reverse proxy can keep the old response open after the tab reloads.
  // Release only our own attachment. Preserve the tab's session for the next page.
  addEventListener('pagehide', () => {
    if (recovery) return cancelRecovery();
    if (!active || !access?.token) return;
    if (!keys.disabled) refreshSaved();
    post(active, '/detach').catch(() => {});
    disconnect(active, new Error(), true);
  });
  addEventListener('pageshow', event => {
    if (event.persisted && access?.token) connect();
  });

  // Only an authenticated Android ready packet can advertise managed access.
  // Legacy lab auto is 1. Managed offers set both trust (2) and status (4).
  function acceptReady(session, plain) {
    const flags = plain[1];
    session.workspace = managedSite && (flags === 22 || flags === 23);
    session.managed = managedSite && (flags === 6 || flags === 7 || session.workspace);
    session.alwaysOn = flags === 1 || flags === 7 || flags === 23;
    if (plain.length > 2 || (plain.length === 2 && !session.managed && !(lab && flags === 1)))
      throw new ProtocolError();
    if (session.alwaysOn && (!trusted || session.qr)) throw new ProtocolError();
    if (trusted && trusted.managed !== session.managed) throw new ProtocolError();
  }

  async function connect() {
    if (active || (!access && !trusted)) return;
    if (access?.saved && access.expires <= Date.now()) {
      forget(true);
      if (!trusted) return prompt('Reconnect window expired. Start a new session on Android.');
    }
    if (!access) access = { id: trusted.id };
    const session = active = new AbortController();
    session.qr = !!access.ticket;
    session.client = crypto.getRandomValues(new Uint8Array(16));
    session.queue = Promise.resolve();
    show(recovery ? 'Reconnecting' : 'Connecting', 'Verifying Android…');
    term.reset();
    try {
      if (recovery) {
        const { id, digest } = trusted;
        const current = await withRecord(trustKey(id), (_, record) => approved(id, record));
        if (session !== active) return;
        if (current?.digest !== digest) throw new ProtocolError();
      }
      if (access.saved) {
        let credentials;
        try { credentials = await unlock(access); }
        catch { throw new ProtocolError(); }
        if (active !== session) return;
        Object.assign(access, credentials);
      }
      let canRenew = trusted && !!access.token;
      if (access.ticket) await claim(session);
      else if (!access.token && trusted) await freshTrust(session);
      if (active !== session) return;
      const deadline = setTimeout(() => disconnect(session, new Error()), 30000);
      session.signal.addEventListener('abort', () => clearTimeout(deadline), { once: true });
      let stream;
      for (let retry = 0; ; retry++) {
        try {
          stream = await post(session, '/stream');
          break;
        } catch (error) {
          if (active !== session) return;
          if (canRenew && [401, 403, 410].includes(error.status)) {
            canRenew = false;
            forget();
            access = { id: trusted.id };
            await freshTrust(session);
            if (active !== session) return;
            continue;
          }
          // Allow one hosted proxy heartbeat for the old connection to drain.
          if (recovery || error.status !== 409 || retry >= 19) throw error;
          show('Connecting', 'Waiting for the previous tab to disconnect…');
          await new Promise(resolve => setTimeout(resolve, 900));
          if (active !== session) return;
        }
      }
      let live = false;
      for await (const packet of records(stream.body)) {
        if (active !== session) return;
        if (packet === null) {
          if (!session.alwaysOn && !recovery) throw new ProtocolError();
          return disconnect(session, undefined, true);
        }
        if (!session.box) {
          session.box = await derive(access.id, decode(access.key, 32), session.client, packet);
          await post(session, '/send', await session.box.seal(0, new Uint8Array()));
          continue;
        }
        const plain = await session.box.open(packet);
        if (active !== session) return;
        if (!live && plain[0] === 0) {
          acceptReady(session, plain);
          clearRecovery();
          clearTimeout(deadline);
          live = true;
          if (session.trustClaim) await saveTrustedSession(session);
          if (active !== session) return;
          ready(session);
        } else if (live && session.workspace && plain[0] === 8) {
          desk.receive(session, plain.subarray(1));
        } else if (live && session.managed && plain[0] === 7) {
          serverReport(plain.subarray(1));
        } else if (live && plain[0] === 5 && plain.length === 33) {
          await acceptTrust(session, encode(plain.subarray(1)));
        } else if (plain[0] === (live ? 3 : 4) && plain.length > 1) {
          // Finish processing replay, including any cursor queries, while input is locked.
          await new Promise(resolve => term.write(plain.subarray(1), resolve));
        } else throw new ProtocolError();
      }
      disconnect(session);
    } catch (error) {
      disconnect(session, error);
    }
  }

  reconnect.onclick = () => { if (!reconnect.disabled) connect(); };
  stop.onclick = async () => {
    const session = active;
    if (!session || stop.disabled) return;
    active = null;
    const interrupted = cancelRequest();
    show('Stopping', 'Closing remote access…');
    let stopped = false;
    try {
      await post(session, '/stop');
      stopped = true;
    } catch { /* Still clear this browser's credentials. */ }
    finally {
      session.abort();
      forget();
      term.reset();
      if (stopped && trusted) show('Stopped', 'Session ended. Trust remains until revoked on Android.');
      else if (stopped) show('Stopped', 'Confirm access has ended on Android. Reload to pair this device again.' + interrupted);
      else show('Offline', 'Could not confirm shutdown. Stop access on Android.' + interrupted);
    }
  };
  pairAgain.onclick = () => {
    if (!trusted || active || recovery || saving) return;
    byId('pair-error').textContent = '';
    pairing.showModal();
  };
  pairing.oncancel = event => { if (!trusted) event.preventDefault(); };
  byId('pair').onsubmit = event => {
    event.preventDefault();
    if (active || recovery) return;
    try {
      const link = parseLink(pin.value);
      const path = '/d/' + link.id;
      if (location.pathname !== '/' && location.pathname !== path) {
        byId('pair-error').textContent = 'This link is for a different device. Open it in a new tab or paste the link for this device.';
        return;
      }
      history.replaceState(null, '', path);
      trusted = null;
      access = link;
      pairing.close();
      connect();
    } catch {
      byId('pair-error').textContent = 'Paste the complete pairing link shown on Android.';
    } finally {
      pin.value = '';
    }
  };
  onLink = text => {
    if (active || recovery || saving || status.textContent === 'Stopping' ||
        (!pairing.open && !trusted && status.textContent !== 'Saved session')) return;
    try {
      access = parseLink(text);
      trusted = null;
      pin.value = '';
      pairing.close();
      connect();
    } catch {
      byId('pair-error').textContent = 'Invalid pairing link.';
    }
  };
  if (trusted) prompt();
  else if (bookmark) show('Saved session', 'Select Reconnect to verify Android and resume this session.');
  else if (access) connect();
  else prompt();
})();
