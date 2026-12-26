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
  const stop = byId('stop');
  const status = byId('status');
  let active, access;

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

  function restore() {
    const id = location.pathname.slice(3);
    decode(id, 16);
    if (location.pathname !== '/d/' + id || location.search) throw new ProtocolError();
    const { token, key } = JSON.parse(sessionStorage.getItem(storageKey(id)) || '{}');
    decode(token, 32);
    decode(key, 32);
    return { id, token, key };
  }

  function forget() {
    try { sessionStorage.removeItem(storageKey(access.id)); } catch { /* Storage unavailable. */ }
    access = null;
  }

  try {
    access = initialLink ? parseLink(initialLink) : restore();
  } catch { /* Prompt for a fresh link. */ }
  initialLink = null;

  const encoder = new TextEncoder();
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
    reconnect.disabled = !access?.token || !!active || label === 'Stopping';
    stop.disabled = !live;
  }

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
      show('Offline', 'Reconnect in this tab within 15 minutes. Check the last command before typing again.');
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
    try { sessionStorage.setItem(storageKey(access.id), JSON.stringify(access)); } catch { /* Memory only. */ }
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
    show('Connected', 'End-to-end encrypted. Check the prompt before pressing Enter.');
    const timer = setInterval(() => {
      if (active === session) post(session, '/alive').catch(error => disconnect(session, error));
    }, 30000);
    session.signal.addEventListener('abort', () => clearInterval(timer), { once: true });
    resize();
    term.focus();
  }

  // A reverse proxy can keep the old response open after the tab reloads.
  // Release only our own attachment. Preserve the tab's session for the next page.
  addEventListener('pagehide', () => {
    if (!active || !access?.token) return;
    post(active, '/detach').catch(() => {});
    disconnect(active, new Error());
  });
  addEventListener('pageshow', event => {
    if (event.persisted && access?.token) connect();
  });

  async function connect() {
    if (active || !access) return;
    const session = active = new AbortController();
    session.client = crypto.getRandomValues(new Uint8Array(16));
    session.queue = Promise.resolve();
    show('Connecting', 'Verifying Android…');
    term.reset();
    try {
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
    try {
      await post(session, '/stop');
      show('Stopped', 'Confirm access has ended on Android. Reload to pair this device again.');
    } catch {
      show('Offline', 'Could not confirm shutdown. Stop access on Android.');
    } finally {
      session.abort();
      forget();
      term.reset();
      reconnect.disabled = true;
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
    if (active || !pairing.open) return;
    try {
      access = parseLink(text);
      pin.value = '';
      pairing.close();
      connect();
    } catch {
      byId('pair-error').textContent = 'Invalid pairing link.';
    }
  };
  if (access) connect();
  else prompt();
})();
