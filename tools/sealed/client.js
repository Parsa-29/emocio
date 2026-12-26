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
  const remember = byId('remember');
  const stop = byId('stop');
  const status = byId('status');
  const encoder = new TextEncoder();
  let active, access, saving = false, expiryTimer;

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

  const windowMs = 15 * 60000;
  const context = id => encoder.encode('Emocio/browser/v1/' + ui + '/d/' + id);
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
      return { id, saved, expires };
    });
  }

  // A bookmark holds only a reference. Re-read on click in case a different
  // tab has forgotten this browser or paired a different session since load.
  async function unlock({ id, saved }) {
    const record = await withRecord(id, (_, value) => value);
    if (record?.saved !== saved || record.expires <= Date.now() || record.key?.extractable !== false)
      throw new ProtocolError();
    const bytes = await crypto.subtle.decrypt({
      name: 'AES-GCM', iv: decode(saved, 12), additionalData: context(id),
    }, record.key, record.ciphertext);
    if (bytes.byteLength !== 64) throw new ProtocolError();
    return { token: encode(new Uint8Array(bytes, 0, 32)), key: encode(new Uint8Array(bytes, 32)) };
  }

  function forget(expiredOnly = false) {
    clearTimeout(expiryTimer);
    if (access?.saved) erase(access, expiredOnly).catch(() => {});
    try { sessionStorage.removeItem(storageKey(access.id)); } catch { /* Storage unavailable. */ }
    access = null;
  }

  let bookmark = false;
  try {
    if (!initialLink) {
      const tab = restoreTab();
      access = tab.token ? tab : globalThis.indexedDB && await restoreSaved(tab.id).catch(() => null);
      bookmark = access?.saved && tab.marker !== access.saved;
    }
    // A new QR can arrive while IndexedDB opens. It always takes priority.
    if (initialLink) {
      access = null;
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
    byId('hint').textContent = message;
    screen.inert = keys.disabled = !live;
    reconnect.disabled = !(access?.token || access?.saved) || !!active || label === 'Stopping';
    stop.disabled = !live;
    const saved = !!access?.saved;
    remember.disabled = saving || (!live && (!saved || reconnect.disabled));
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

  remember.onclick = async () => {
    if (remember.disabled || !access) return;
    const current = access;
    const { id, token, key, saved } = current;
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
        const wrappingKey = await crypto.subtle.generateKey({ name: 'AES-GCM', length: 256 }, false, ['encrypt', 'decrypt']);
        const iv = crypto.getRandomValues(new Uint8Array(12));
        const bytes = new Uint8Array(64);
        bytes.set(decode(token, 32));
        bytes.set(decode(key, 32), 32);
        const ciphertext = await crypto.subtle.encrypt({ name: 'AES-GCM', iv, additionalData: context(id) }, wrappingKey, bytes);
        const record = { key: wrappingKey, saved: encode(iv), ciphertext, expires: Date.now() + windowMs };
        if (current !== access || !active) return;
        await withRecord(id, store => store.put(record, id));
        if (current !== access || !active) return await erase({ id, saved: record.saved });
        current.saved = record.saved;
        current.expires = record.expires;
        writeTab();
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
    show('Offline', 'Pair this tab with Android.');
    byId('pair-error').textContent = message;
    pairing.showModal();
  }

  function disconnect(session, error) {
    if (active !== session) return;
    active = null;
    session.abort();
    term.reset();
    if (error instanceof ProtocolError) {
      forget();
      prompt('Could not verify the encrypted session. Stop access on Android and get a new link.');
    } else if (!error || [401, 403, 410].includes(error.status)) {
      forget();
      prompt('Access ended or the link expired. Start a new session on Android.');
    } else if (!access.token) {
      forget();
      prompt('Could not claim this link. Check the relay and request a new link on Android.');
    } else if (error.status === 409) {
      show('In use', 'Close the other tab and reconnect.');
    } else {
      show('Offline', 'Reconnect within 15 minutes. Check the last command before typing again.');
    }
  }

  async function post(session, path, body = null) {
    const { id, token, ticket } = access;
    const stream = path === '/stream';
    const keepalive = path === '/detach';
    const signal = keepalive ? undefined : stream ? session.signal :
      AbortSignal.any([session.signal, AbortSignal.timeout(10000)]);
    const response = await fetch(relay + '/d/' + id + path, {
      method: 'POST', credentials: 'omit', cache: 'no-store', redirect: 'error',
      referrerPolicy: 'no-referrer', body, signal, keepalive,
      headers: { Authorization: 'Bearer ' + (path === '/claim' ? ticket : token),
        'X-Client-Id': encode(session.client) },
    });
    if (response.status !== (stream || path === '/claim' ? 200 : 204)) throw response;
    return response;
  }

  async function claim(session) {
    const response = await post(session, '/claim');
    const reader = response.body.getReader();
    let token = '';
    while (true) {
      const { value, done } = await reader.read();
      if (done) break;
      if (token.length + value.length > 43) throw new ProtocolError();
      token += String.fromCharCode(...value);
    }
    decode(token, 32);
    access = { id: access.id, key: access.key, token };
    writeTab();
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
          if (header[0] === 5) {
            if (size !== 1) throw new ProtocolError();
          } else if (header[0] !== 8 || size < 29 || size > maxPacket) throw new ProtocolError();
          part = new Uint8Array(size);
        } else {
          // Proxy keepalives are outside the encrypted stream and never reach the terminal.
          if (header[0] === 5) {
            if (part[0] !== 0) throw new ProtocolError();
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
    show('Connected', 'End-to-end encrypted. Check the prompt before pressing Enter.');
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
    if (!active || !access?.token) return;
    if (!keys.disabled) refreshSaved();
    post(active, '/detach').catch(() => {});
    disconnect(active, new Error());
  });
  addEventListener('pageshow', event => {
    if (event.persisted && access?.token) connect();
  });

  async function connect() {
    if (active || !access) return;
    if (access.saved && access.expires <= Date.now()) {
      forget(true);
      return prompt('Reconnect window expired. Start a new session on Android.');
    }
    const session = active = new AbortController();
    session.client = crypto.getRandomValues(new Uint8Array(16));
    session.queue = Promise.resolve();
    show('Connecting', 'Verifying Android…');
    term.reset();
    try {
      if (access.saved) {
        let credentials;
        try { credentials = await unlock(access); }
        catch { throw new ProtocolError(); }
        if (active !== session) return;
        Object.assign(access, credentials);
      }
      if (access.ticket) await claim(session);
      const deadline = setTimeout(() => disconnect(session, new Error()), 30000);
      session.signal.addEventListener('abort', () => clearTimeout(deadline), { once: true });
      let stream;
      for (let retry = 0; ; retry++) {
        try {
          stream = await post(session, '/stream');
          break;
        } catch (error) {
          // Allow one hosted proxy heartbeat for the old connection to drain.
          if (error.status !== 409 || retry >= 19) throw error;
          show('Connecting', 'Waiting for the previous tab to disconnect…');
          await new Promise(resolve => setTimeout(resolve, 900));
          if (active !== session) return;
        }
      }
      let live = false;
      for await (const packet of records(stream.body)) {
        if (active !== session) return;
        if (!session.box) {
          session.box = await derive(access.id, decode(access.key, 32), session.client, packet);
          await post(session, '/send', await session.box.seal(0, new Uint8Array()));
          continue;
        }
        const plain = await session.box.open(packet);
        if (active !== session) return;
        if (!live && plain[0] === 0 && plain.length === 1) {
          clearTimeout(deadline);
          live = true;
          ready(session);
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

  reconnect.onclick = connect;
  stop.onclick = async () => {
    const session = active;
    if (!session || stop.disabled) return;
    active = null;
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
      if (stopped) show('Stopped', 'Confirm access has ended on Android. Reload to pair this device again.');
      else show('Offline', 'Could not confirm shutdown. Stop access on Android.');
    }
  };
  pairing.oncancel = event => event.preventDefault();
  byId('pair').onsubmit = event => {
    event.preventDefault();
    if (active) return;
    try {
      const link = parseLink(pin.value);
      const path = '/d/' + link.id;
      if (location.pathname !== '/' && location.pathname !== path) {
        byId('pair-error').textContent = 'This link is for a different device. Open it in a new tab or paste the link for this device.';
        return;
      }
      history.replaceState(null, '', path);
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
    if (active || (!pairing.open && status.textContent !== 'Saved session')) return;
    try {
      access = parseLink(text);
      pin.value = '';
      pairing.close();
      connect();
    } catch {
      byId('pair-error').textContent = 'Invalid pairing link.';
    }
  };
  if (bookmark) show('Saved session', 'Select Reconnect to verify Android and resume this session.');
  else if (access) connect();
  else prompt();
})();
