'use strict';

(() => {
  const byId = id => document.getElementById(id);
  const remote = document.documentElement.dataset.remote === 'true';
  if (remote && location.protocol !== 'https:') {
    byId('hint').textContent = 'Remote access requires HTTPS. Open the secure address shown on Android.';
    return;
  }
  const storageKey = remote ? 'emocio.remote' : 'emocio.web';
  const direct = remote || document.documentElement.dataset.direct === 'true';
  let token = direct ? null : location.hash.slice(1);
  if (location.hash) history.replaceState(null, '', location.pathname);
  try {
    if (token) sessionStorage.setItem(storageKey, token);
    else token = sessionStorage.getItem(storageKey);
  } catch { /* Private browsing can restrict storage. */ }
  function forget() {
    token = null;
    try { sessionStorage.removeItem(storageKey); } catch { /* No storage. */ }
  }

  const clientId = crypto.randomUUID();
  const screen = byId('screen');
  const keys = byId('keys');
  const reconnect = byId('reconnect');
  const stop = byId('stop');
  stop.textContent = direct ? 'Stop web access' : 'Stop relay';
  if (remote) {
    document.title = 'Remote Terminal · Emocio';
    byId('mode').textContent = 'Remote Terminal';
    stop.textContent = 'Stop remote access';
    byId('pair-title').textContent = 'Pair for remote access';
    byId('pair-info').textContent = 'The HTTPS relay can read and control your Linux terminal. ' +
      'Only enter the 10-digit code from Android if you trust the relay and this browser.';
    const help = byId('remote-help');
    help.textContent = 'Access lasts up to 8 hours. If disconnected, reconnect within 15 minutes in this tab. ' +
      'Select “Stop remote access” to revoke it.';
    help.hidden = false;
  }
  const status = byId('status');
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
  let active;
  let queue;

  function show(label, message) {
    const live = label === 'Connected';
    status.textContent = label;
    status.dataset.live = String(live);
    byId('hint').textContent = message;
    screen.inert = keys.disabled = !live;
    reconnect.disabled = !token || !!active || label === 'Stopping';
    stop.disabled = !live;
  }

  async function post(path, body, signal) {
    const headers = { 'X-Client-Id': clientId };
    if (path !== '/pair') headers.Authorization = 'Bearer ' + token;
    const response = await fetch(path, {
      method: 'POST', body, signal, headers, redirect: 'error', cache: 'no-store',
    });
    if (!response.ok) throw response;
    return response;
  }

  const pairing = byId('pairing');
  const pin = byId('pin');
  const pairError = byId('pair-error');
  function requestPairing(message = '') {
    show('Offline', 'Pair this browser with Android to connect.');
    pairError.textContent = message;
    pairing.showModal();
  }

  if (direct) {
    pairing.oncancel = event => event.preventDefault();
    byId('pair').onsubmit = async event => {
      event.preventDefault();
      const submit = byId('pair-submit');
      if (submit.disabled || token) return;
      if (!/^[0-9]{10}$/.test(pin.value)) {
        pairError.textContent = 'Enter all 10 digits.';
        return;
      }
      const code = pin.value;
      pin.value = '';
      pin.disabled = submit.disabled = true;
      submit.textContent = 'Connecting…';
      pairError.textContent = '';
      try {
        const response = await post('/pair', code, AbortSignal.timeout(10000));
        const bearer = (await response.text()).trim();
        if (!/^[A-Za-z0-9_-]+$/.test(bearer)) throw new Error();
        token = bearer;
        try { sessionStorage.setItem(storageKey, token); } catch { /* Keep in memory. */ }
        pairing.close();
        connect();
      } catch (error) {
        pairError.textContent = {
          403: 'Incorrect code. Check the digits on Android and try again.',
          409: 'Another browser is already paired. Restart access on Android to switch browsers.',
          410: 'Code expired or locked. Restart access on Android for a new code.',
        }[error.status] || (remote ? 'Check the relay connection and enable remote access on Android, then try again.' :
          'Could not pair. Check web access on Android and try again.');
      } finally {
        pin.disabled = submit.disabled = false;
        submit.textContent = 'Connect to terminal';
        if (pairing.open) pin.focus();
      }
    };
  }

  function accessEnded(error) {
    return error?.status === 401 || error?.status === 403 || (remote && error?.status === 410);
  }

  function expired() {
    forget();
    term.reset();
    if (remote) requestPairing('Remote access expired or was revoked. Start remote access on Android for a new code.');
    else if (direct) requestPairing('Access expired. Enter the current code from Android.');
    else show('Expired', 'Open the local launcher to start a new session.');
  }

  function disconnect(session, error) {
    if (session !== active) return;
    active = null;
    session.abort();
    // The gateway ends the stream cleanly only on revocation. Transport failures reject read().
    if (accessEnded(error) || (remote && error === undefined)) return expired();
    if (remote) term.reset();
    if (error?.status === 409) {
      show('In use', 'Close the other terminal tab, then reconnect.');
    } else if (remote) {
      show('Offline', 'Check the relay and remote access on Android. Reconnect in this tab within 15 minutes.');
    } else if (error?.status === 503) {
      show('Unavailable', 'Start the Linux terminal on Android, then reconnect.');
    } else {
      show('Offline', direct ? 'Check web access on Android, then reconnect.' :
        'Reconnect or open the local launcher. Check the prompt before typing again.');
    }
  }

  // A dropped request may already have reached the shell. Never replay input.
  function send(path, body) {
    if (!active || keys.disabled) return;
    const session = active;
    queue = queue.then(() => {
      if (active === session) return post(path, body, session.signal);
    }).catch(error => disconnect(session, error));
  }

  function input(bytes) {
    for (let i = 0; i < bytes.length; i += 16384) {
      send('/input', bytes.subarray(i, i + 16384));
    }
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
    send('/resize', term.cols + ',' + term.rows);
  }
  term.onResize(resize);
  fit.fit();
  new ResizeObserver(() => fit.fit()).observe(screen);

  async function connect() {
    if (!token) return direct ? requestPairing() : show('Offline', 'Open the local launcher to connect.');
    if (active) return;
    const session = active = new AbortController();
    queue = Promise.resolve();
    show('Connecting', 'Waiting for Android…');
    try {
      let response;
      try {
        response = await post('/stream', null, session.signal);
      } catch (error) {
        if (error.status !== 409) throw error;
        // A reload can briefly overlap the previous stream.
        await new Promise(resolve => setTimeout(resolve, 900));
        if (active !== session) return;
        response = await post('/stream', null, session.signal);
      }
      if (active !== session) return;
      term.reset();
      const reader = response.body.getReader();
      let remaining = Number(response.headers.get('X-Replay-Bytes'));
      let tail;
      // Historical cursor queries must never send responses into a live shell.
      while (remaining > 0) {
        const { value, done } = await reader.read();
        if (done || active !== session) return disconnect(session);
        await new Promise(resolve => term.write(value.subarray(0, remaining), resolve));
        tail = value.subarray(remaining);
        remaining -= value.length;
      }
      if (active !== session) return;
      show('Connected', remote ? 'Remote session via HTTPS relay. Check the prompt before pressing Enter.' :
        'Earlier input is hidden. Check the prompt before pressing Enter.');
      if (remote) {
        const heartbeat = setInterval(() => {
          if (active !== session) return;
          const signal = AbortSignal.any([session.signal, AbortSignal.timeout(10000)]);
          post('/alive', null, signal).catch(error => disconnect(session, error));
        }, 30000);
        session.signal.addEventListener('abort', () => clearInterval(heartbeat), { once: true });
      }
      resize();
      term.focus();
      const write = bytes => new Promise(resolve => term.write(bytes, resolve));
      if (tail?.length) await write(tail);
      while (active === session) {
        const { value, done } = await reader.read();
        if (done || active !== session) break;
        await write(value);
      }
      disconnect(session);
    } catch (error) {
      disconnect(session, error);
    }
  }

  reconnect.onclick = connect;
  stop.onclick = async () => {
    const session = active;
    active = null;
    show('Stopping', 'Closing browser access…');
    try {
      await post('/stop', null, AbortSignal.timeout(5000));
      forget();
      term.reset();
      if (remote) return show('Stopped', 'Remote access ended. Restart remote access on Android and reload to pair again.');
      show('Stopped', direct ? 'Web access ended. Enable Web Terminal on Android and reload to pair again.' :
        'Browser access ended. Open the local launcher to connect again.');
    } catch (error) {
      if (direct && accessEnded(error)) return expired();
      if (remote) {
        term.reset();
        return show('Offline', 'Could not confirm shutdown. Stop remote access on Android.');
      }
      show('Offline', direct ? 'Could not confirm shutdown. Check web access on Android.' :
        'Could not confirm shutdown. Check the local launcher.');
    } finally {
      session?.abort();
    }
  };
  connect();
})();
