import test from 'node:test';
import assert from 'node:assert/strict';
import { createCipheriv, createDecipheriv, createHash, createHmac, hkdfSync, webcrypto } from 'node:crypto';
import { existsSync, readFileSync } from 'node:fs';
import { runInNewContext } from 'node:vm';
import { setTimeout as wait } from 'node:timers/promises';
import xterm from '../../app/src/main/assets/term/xterm.js';

const id = Buffer.alloc(16, 1).toString('base64url');
const secret = Buffer.alloc(32, 2);
const challenge = Buffer.alloc(32, 4);
const ticket = Buffer.alloc(32, 5).toString('base64url');
const token = Buffer.alloc(32, 6).toString('base64url');
const origin = 'https://127.0.0.1:19444';
const relay = 'https://127.0.0.1:19443/d/' + id;
const hostedUI = 'https://emocio.example.invalid';
const hostedRelay = 'https://emocio-relay.example.invalid/d/' + id;
// Only the mock fetch in page() sees these URLs.
const production = 'https://app.emocio.dev';
const managedRelay = 'https://relay.emocio.dev/d/' + id;
const url = origin + '/d/' + id;
const link = url + '#' + ticket + '.' + secret.toString('base64url');

function load(name, context) {
  const file = new URL(name, import.meta.url);
  assert.ok(existsSync(file), 'Missing ' + name);
  runInNewContext(readFileSync(file, 'utf8'), context);
}

const primitives = { TextEncoder, TextDecoder, Uint8Array, DataView, atob, btoa, crypto: webcrypto };

test('trusted page masks the link and uses only local scripts and styles', () => {
  const file = new URL('./index.html', import.meta.url);
  assert.ok(existsSync(file));
  const html = readFileSync(file, 'utf8');
  assert.match(html, /<input id="pin" type="password"[^>]*autocomplete="off"/);
  assert.match(html, /<meta name="referrer" content="no-referrer">/);
  assert.deepEqual([...html.matchAll(/(?:src|href)="([^"]+)"/g)].map(m => m[1]),
    ['/client.js', '/xterm.css', '/style.css', '/sealed.css', '/xterm.js', '/addon-fit.js', '/crypto.js','/workspace.js']);
  assert.match(html, /<script src="\/client.js"><\/script>/);
});

test('Web Crypto matches both fixed Android packets and rejects repeated counters', async () => {
  const context = { ...primitives };
  load('crypto.js', context);
  const box = await context.SealedCrypto.derive(id, secret, Buffer.alloc(16, 3), challenge);
  const proof = await box.seal(0, new Uint8Array());
  assert.equal(Buffer.from(proof).toString('hex'), '000000000000000000000000c7e24032d5b8fd9758485159c85c3d8c05');
  const ready = Buffer.from('0000000000000000000000002cc512ba9c767ed8f67c3f832ed76138fb', 'hex');
  assert.deepEqual([...await box.open(ready)], [0]);
  await assert.rejects(box.open(ready));
  await assert.rejects(box.seal(1, Buffer.alloc(16385)));
});

function packet(client, direction, seq, data, master = secret) {
  const aad = Buffer.from('Emocio/v1/' + id + '/' + direction);
  const salt = Buffer.concat([Buffer.from(client, 'base64url'), challenge]);
  const key = hkdfSync('sha256', master, salt, aad, 32);
  const iv = Buffer.alloc(12);
  iv.writeUInt32BE(seq, 8);
  if (direction === 'input') {
    data = Buffer.from(data);
    assert.deepEqual(data.subarray(0, 12), iv);
    const d = createDecipheriv('aes-256-gcm', key, iv);
    d.setAAD(aad);
    d.setAuthTag(data.subarray(-16));
    return Buffer.concat([d.update(data.subarray(12, -16)), d.final()]);
  }
  const c = createCipheriv('aes-256-gcm', key, iv);
  c.setAAD(aad);
  return Buffer.concat([iv, c.update(data), c.final(), c.getAuthTag()]);
}

function frame(data) {
  const head = Buffer.alloc(5);
  head[0] = 8;
  head.writeUInt32BE(data.length, 1);
  return Buffer.concat([head, data]);
}

async function until(predicate) {
  for (let i = 0; i < 200 && !predicate(); i++) await wait(5);
  assert.ok(predicate(), 'expected browser state');
}

function page({ href = link, storage = new Map(), streamStatus = [], sendStatus = [], claim = token,
                target = relay, loading = false, indexedDB, master, nonce, nonceStatus = [], claimStatus = 200 } = {}) {
  const r = [], elements = {}, intervals = new Map(), timeouts = new Map();
  const el = name => elements[name] ??= { dataset: {}, addEventListener() {}, focus() {}, click() { this.clicked = true; },
    close() { this.open = false; }, showModal() { this.open = true; } };
  const p = { storage, r, el, intervals, timeouts, href, sends: () => r.filter(x => x.url === target + '/send'),
    client: () => r.at(-1).headers['X-Client-Id'],
    output(seq, kind, text = '') {
      const plain = Buffer.concat([Buffer.from([kind]), Buffer.from(text)]);
      return frame(packet(p.client(), 'output', seq, plain, master));
    },
    async prove() {
      await until(() => p.stream);
      const bytes = frame(challenge);
      for (const b of bytes) p.stream.enqueue(Buffer.of(b));
      await until(() => p.sends().length);
    },
  };
  const context = {
    ...primitives, URL, Blob, AbortController, AbortSignal, indexedDB,
    confirm(message) { p.confirmation = message; return !!p.accept; },
    setTimeout(fn, ms) {
      if (ms === 900) return setTimeout(fn, 1);
      timeouts.set(fn, ms);
      return fn;
    },
    clearTimeout(fn) { timeouts.delete(fn); },
    setInterval(fn, ms) { intervals.set(fn, ms); return fn; },
    clearInterval(fn) { intervals.delete(fn); },
    location: new URL(href),
    history: { replaceState(_, __, path) { context.location.href = p.href = new URL(path, href).href; } },
    addEventListener(event, fn) {
      if (event === 'online') p.online = fn;
      if (event === 'pagehide') p.hide = fn;
      if (event === 'hashchange') p.navigate = url => { context.location.href = p.href = url; fn(); };
    },
    document: { getElementById: el,
      createElement(tag) {
        assert.equal(tag, 'a');
        return { click() { p.download = { href: this.href, name: this.download }; } };
      },
      readyState: loading ? 'loading' : 'complete',
      addEventListener(event, fn) { if (event === 'DOMContentLoaded') p.loaded = fn; } },
    sessionStorage: { getItem: k => storage.get(k), setItem: (k, v) => storage.set(k, v),
      removeItem: k => storage.delete(k) },
    ResizeObserver: class { observe() {} },
    Terminal: class extends xterm.Terminal {
      open() { p.term = this; this._core.textarea = { addEventListener() {} }; }
      focus() {}
    },
    FitAddon: { FitAddon: class { activate() {} fit() { p.term.resize(90, 26); } } },
    async fetch(url, options) {
      r.push({ url, ...options, address: p.href });
      if (url === target + '/nonce') return new Response(nonce, { status: nonceStatus.shift() ?? 200 });
      if (url === target + '/claim') return new Response(claim, { status: Array.isArray(claimStatus) ? claimStatus.shift() : claimStatus });
      if (url === target + '/stream') {
        const status = streamStatus.shift() ?? 200;
        if (status !== 200) return new Response(null, { status });
        return new Response(new ReadableStream({ start(controller) { p.stream = controller; } }));
      }
      return new Response(null, { status: url === target + '/send' ? sendStatus.shift() ?? 204 : 204 });
    },
  };
  load('crypto.js', context);
  load('workspace.js', context);
  load('client.js', context);
  return p;
}

// Separate pages share only this store. Clone keys and buffers as IndexedDB does.
function database() {
  const records = new Map();
  return { records, open() {
    const open = {};
    queueMicrotask(() => {
      open.result = { close() {}, transaction() {
        const tx = { objectStore: () => ({
          get(id) {
            const req = {};
            queueMicrotask(() => {
              req.result = structuredClone(records.get(id));
              req.onsuccess();
              tx.oncomplete();
            });
            return req;
          },
          put(value, id) { records.set(id, structuredClone(value)); },
          delete(id) { records.delete(id); },
        }) };
        return tx;
      } };
      open.onsuccess();
    });
    return open;
  } };
}

async function remembered(indexedDB = database()) {
  const p = page({ indexedDB });
  await p.prove();
  assert.equal(p.el('remember').disabled, true);
  p.stream.enqueue(p.output(0, 0));
  await until(() => p.sends().length === 2);
  assert.equal(indexedDB.records.size, 0);
  await p.el('remember').onclick();
  assert.equal(p.el('remember').textContent, 'Forget browser');
  return { p, indexedDB };
}

test('remember is opt-in and a fresh browser page waits for Reconnect, then verifies Android', async () => {
  const { p, indexedDB } = await remembered();
  const record = indexedDB.records.get(id);
  assert.equal(record.key.extractable, false);
  await assert.rejects(webcrypto.subtle.exportKey('raw', record.key));
  const saved = JSON.stringify([record, ...p.storage.values()]);
  for (const credential of [ticket, token, secret.toString('base64url')]) assert.ok(!saved.includes(credential));
  p.hide();
  const q = page({ href: url, indexedDB });
  await until(() => q.el('status').textContent === 'Saved session');
  assert.equal(q.r.length, 0);
  q.el('reconnect').onclick();
  await q.prove();
  assert.notEqual(q.client(), p.client());
  assert.equal(q.r[0].url, relay + '/stream');
  assert.equal(q.r[0].headers.Authorization, 'Bearer ' + token);
  assert.equal(q.el('keys').disabled, true);
  q.stream.enqueue(q.output(0, 0));
  await until(() => q.sends().length === 2);
  await q.el('stop').onclick();
  await until(() => !indexedDB.records.size);
  assert.equal(q.storage.size, 0);
  assert.equal(q.el('remember').disabled, true);
  assert.equal(q.el('remember').textContent, 'Remember browser');
});

test('a fresh QR replaces an idle bookmark without remembering a new session by default', async () => {
  const { p, indexedDB } = await remembered();
  p.hide();
  const q = page({ href: url, indexedDB });
  await until(() => q.el('status').textContent === 'Saved session');
  q.navigate(link);
  assert.equal(q.href, url);
  await q.prove();
  q.stream.enqueue(q.output(0, 0));
  await until(() => q.sends().length === 2);
  assert.equal(q.r[0].url, relay + '/claim');
  assert.equal(indexedDB.records.size, 0);
  assert.equal(q.el('remember').textContent, 'Remember browser');
});

test('remembered reload, local forget, rejected token and expiry clear the right credentials', async () => {
  for (const mode of ['forget', 'expired', 'revoked', 'tampered']) {
    const { p, indexedDB } = await remembered();
    p.hide();
    await wait(1);
    if (mode === 'expired') indexedDB.records.get(id).expires = Date.now() - 1;
    if (mode === 'tampered') indexedDB.records.get(id).ciphertext = new ArrayBuffer(4);
    const q = page({ href: url, indexedDB, storage: mode === 'revoked' ? p.storage : new Map(), streamStatus: [410] });
    if (mode === 'forget' || mode === 'tampered') {
      await until(() => q.el('status').textContent === 'Saved session');
      if (mode === 'forget') await q.el('remember').onclick();
      else q.el('reconnect').onclick();
    }
    await until(() => q.el('pairing').open && !indexedDB.records.size);
    assert.equal(q.r.length, mode === 'revoked' ? 1 : 0);
    assert.equal(q.storage.size, 0);
  }
});

test('forget in a connected tab prevents a waiting bookmark from using a stale copy', async () => {
  const { p, indexedDB } = await remembered();
  const other = page({ href: url, indexedDB });
  await until(() => other.el('status').textContent === 'Saved session');
  await p.el('remember').onclick();
  assert.equal(p.el('status').textContent, 'Connected');
  assert.equal(indexedDB.records.size, 0);
  other.el('reconnect').onclick();
  await until(() => other.el('pairing').open);
  assert.equal(other.r.length, 0);
});

test('a waiting bookmark cannot expire a refreshed record or open it on another origin', async () => {
  const { p, indexedDB } = await remembered();
  const other = page({ href: url, indexedDB });
  await until(() => other.el('status').textContent === 'Saved session');
  const original = indexedDB.records.get(id).expires;
  const [beat] = p.intervals.keys();
  beat();
  await until(() => indexedDB.records.get(id).expires > original);
  const [expire] = other.timeouts.keys();
  expire();
  await wait(1);
  assert.equal(indexedDB.records.size, 1);
  const wrong = page({ href: url.replace(origin, hostedUI), indexedDB, target: hostedRelay });
  await until(() => wrong.el('status').textContent === 'Saved session');
  wrong.el('reconnect').onclick();
  await until(() => wrong.el('pairing').open);
  assert.equal(wrong.r.length, 0);
});

test('blocked storage keeps the current tab usable without retrying a persistent write', async () => {
  const indexedDB = { open() { throw new Error(); } };
  const p = page({ indexedDB });
  await p.prove();
  p.stream.enqueue(p.output(0, 0));
  await until(() => p.sends().length === 2);
  await p.el('remember').onclick();
  assert.equal(p.el('status').textContent, 'Connected');
  assert.match(p.el('hint').textContent, /could not save/i);
  const reload = page({ href: url, storage: p.storage, indexedDB });
  await reload.prove();
  assert.equal(reload.r[0].url, relay + '/stream');
});

test('hosted client strips credentials before assets are ready and uses only the hosted relay', async () => {
  const p = page({ href: link.replace(origin, hostedUI), target: hostedRelay, loading: true });
  assert.equal(p.href, hostedUI + '/d/' + id);
  assert.equal(p.r.length, 0);
  assert.equal(typeof p.loaded, 'function');
  p.loaded();
  await p.prove();
  assert.deepEqual(p.r.map(req => req.url), ['/claim', '/stream', '/send'].map(path => hostedRelay + path));
  for (const req of p.r) {
    assert.equal(req.credentials, 'omit');
    assert.equal(req.redirect, 'error');
    assert.equal(req.referrerPolicy, 'no-referrer');
    assert.ok(!JSON.stringify(req.headers).includes(secret.toString('base64url')));
  }
});

test('same-tab pairing scrubs every fragment and does not replace an active session', async () => {
  const pub = hostedUI + '/d/' + id;
  const url = link.replace(origin, hostedUI);
  const p = page({ href: pub, target: hostedRelay });
  p.navigate(pub + '#invalid');
  assert.equal(p.href, pub);
  assert.equal(p.r.length, 0);
  p.navigate(url);
  assert.equal(p.href, pub);
  await p.prove();
  p.navigate(url);
  assert.equal(p.href, pub);
  assert.equal(p.r.filter(req => req.url.endsWith('/claim')).length, 1);
});

test('hosted and lab links never cross origins', () => {
  for (const [href, foreign] of [[hostedUI, origin], [origin, hostedUI]]) {
    const p = page({ href });
    assert.equal(p.el('pairing').open, true);
    p.el('pin').value = link.replace(origin, foreign);
    p.el('pair').onsubmit({ preventDefault() {} });
    assert.equal(p.r.length, 0);
    assert.equal(p.el('pin').value, '');
  }
  for (const wrong of ['http://emocio.example.invalid', hostedUI + '.example.org', 'https://emocio-relay.example.invalid']) {
    const p = page({ href: link.replace(origin, wrong) });
    assert.equal(p.r.length, 0);
    assert.ok(!p.href.includes('#'));
  }
});

test('split heartbeats are ignored before and after the challenge without consuming sealed counters', async () => {
  const p = page();
  await until(() => p.stream);
  const beat = Buffer.of(5, 0, 0, 0, 1, 0);
  for (const byte of beat) p.stream.enqueue(Buffer.of(byte));
  await p.prove();
  p.stream.enqueue(Buffer.concat([beat, p.output(0, 0), beat, p.output(1, 3, 'ready')]));
  await until(() => p.term.buffer.active.getLine(0).translateToString(true) === 'ready');
  assert.equal(p.sends().length, 2);
  assert.equal(p.el('status').textContent, 'Connected');
  p.stream.enqueue(Buffer.of(5, 0, 0, 0, 1, 1));
  await until(() => p.r[1].signal.aborted);
  assert.equal(p.el('keys').disabled, true);
});

test('claim strips the fragment before networking, authenticates direction and waits for ready', async () => {
  const p = page();
  await p.prove();
  assert.equal(p.el('keys').disabled, true);
  p.term.input('blocked');
  assert.equal(p.r[0].headers.Authorization, 'Bearer ' + ticket);
  assert.equal(p.r[0].body, null);
  const client = p.client();
  assert.deepEqual([...packet(client, 'input', 0, p.sends()[0].body)], [0]);
  p.stream.enqueue(Buffer.concat([p.output(0, 4, 'past\x1b[6n'), p.output(1, 0), p.output(2, 3, 'ა')]));
  await until(() => p.term.buffer.active.getLine(0).translateToString(true) === 'pastა');
  assert.equal(p.el('status').textContent, 'Connected');
  assert.equal(p.timeouts.size, 0);
  assert.equal(p.el('keys').disabled, false);
  p.term.input('ა');
  await until(() => p.sends().length === 3);
  assert.deepEqual([...packet(client, 'input', 1, p.sends()[1].body)], [2, 0, 90, 0, 26]);
  assert.deepEqual(packet(client, 'input', 2, p.sends()[2].body), Buffer.from('\x01ა'));
  assert.deepEqual([...p.intervals.values()], [30000]);
  const [beat] = p.intervals.keys();
  beat();
  await until(() => p.r.at(-1).url === relay + '/alive');
  await p.el('stop').onclick();
  assert.equal(p.r.at(-1).url, relay + '/stop');
  assert.equal(p.el('status').textContent, 'Stopped');
  assert.match(p.el('hint').textContent, /reload/i);
  for (const req of p.r) {
    assert.equal(req.address, url);
    assert.equal(req.method, 'POST');
    assert.equal(req.credentials, 'omit');
    assert.equal(req.redirect, 'error');
    assert.equal(req.headers['X-Client-Id'], client);
    assert.ok(req.url.startsWith(relay + '/'));
    assert.doesNotMatch(req.url, /[?#]/);
    if (req !== p.r[0]) assert.equal(req.headers.Authorization, 'Bearer ' + token);
  }
  assert.equal(p.storage.size, 0);
  assert.equal(p.intervals.size, 0);
});

test('masked paste accepts only the exact trusted origin and canonical credentials', async () => {
  const p = page({ href: origin });
  assert.equal(p.el('pairing').open, true);
  for (const value of [link.replace(origin, 'https://wrong.invalid'), link + '=', link.replace('/d/', '/x/'),
    link.replace('#', '?q=1#'), link.replace(ticket, ticket.slice(0, -1) + 'B')]) {
    p.el('pin').value = value;
    p.el('pair').onsubmit({ preventDefault() {} });
    assert.equal(p.el('pin').value, '');
    assert.equal(p.r.length, 0);
  }
  p.el('pin').value = link;
  p.el('pair').onsubmit({ preventDefault() {} });
  await p.prove();
  assert.equal(p.href, url);
  assert.equal(p.el('pin').value, '');
  assert.equal(page({ href: link.replace(origin, 'https://wrong.invalid') }).r.length, 0);
});

test('a device page rejects links for other devices before claiming and accepts its own', async () => {
  const p = page({ href: url });
  p.el('pin').value = link.replace(id, Buffer.alloc(16, 7).toString('base64url'));
  p.el('pair').onsubmit({ preventDefault() {} });
  assert.equal(p.r.length, 0);
  assert.equal(p.href, url);
  assert.equal(p.el('pin').value, '');
  assert.equal(p.el('pairing').open, true);
  assert.match(p.el('pair-error').textContent, /different device/i);
  p.el('pin').value = link;
  p.el('pair').onsubmit({ preventDefault() {} });
  await p.prove();
  assert.equal(p.el('pairing').open, false);
});

test('tab reload uses fresh attachment, retries only a busy stream, and forgets on expiry', async () => {
  const p = page();
  await p.prove();
  assert.equal(p.storage.size, 1);
  assert.ok(![...p.storage.values()].join('').includes(ticket));
  const q = page({ href: url, storage: p.storage, streamStatus: [409, 409, 410] });
  await until(() => q.el('pairing').open);
  assert.deepEqual(q.r.map(req => req.url), Array(3).fill(relay + '/stream'));
  p.hide();
  assert.equal(p.r.at(-1).url, relay + '/detach');
  assert.equal(p.r.at(-1).keepalive, true);
  assert.equal(p.r.at(-1).headers['X-Client-Id'], p.r[1].headers['X-Client-Id']);
  assert.notEqual(q.client(), p.client());
  assert.equal(p.storage.size, 0);
});

test('claim rejects a noncanonical token without waiting for an oversized body to finish', async () => {
  const p = page({ claim: new ReadableStream({ start(c) { c.enqueue(Buffer.alloc(44)); } }) });
  await until(() => p.el('pairing').open);
  assert.equal(p.r.length, 1);
  assert.equal(p.r[0].signal.aborted, true);
  assert.equal(p.storage.size, 0);
});

test('a silent relay cannot leave the browser stuck while waiting for Android', async () => {
  const p = page();
  await until(() => p.stream);
  assert.equal(p.timeouts.size, 1);
  const [expire] = p.timeouts.keys();
  expire();
  assert.equal(p.r[1].signal.aborted, true);
  assert.equal(p.el('keys').disabled, true);
  assert.equal(p.el('reconnect').disabled, false);
});

test('invalid frames, altered packets and premature output fail closed', async () => {
  for (const mode of ['length', 'tag', 'order']) {
    const p = page();
    await p.prove();
    let bytes = p.output(0, 3, 'ignored');
    if (mode === 'length') bytes = Buffer.of(8, 255, 255, 255, 255);
    if (mode === 'tag') bytes[bytes.length - 1] ^= 1;
    p.stream.enqueue(bytes);
    await until(() => p.r[1].signal.aborted);
    assert.equal(p.el('keys').disabled, true);
    assert.equal(p.term.buffer.active.getLine(0).translateToString(true), '');
    assert.equal(p.sends().length, 1);
  }
});

test('lost input drops queued bytes, allows manual reconnect, and never repeats commands', async () => {
  const p = page({ sendStatus: [204, 204, 503] });
  await p.prove();
  p.stream.enqueue(p.output(0, 0));
  await until(() => p.sends().length === 2);
  const client = p.client();
  p.term.input('x');
  p.term.input('\r');
  await until(() => p.el('reconnect').disabled === false);
  assert.equal(p.intervals.size, 0);
  p.el('reconnect').onclick();
  await until(() => p.r.at(-1).url === relay + '/stream');
  assert.notEqual(p.client(), client);
  assert.equal(p.sends().length, 3);
  p.stream.close();
  await until(() => p.storage.size === 0);
});

async function requestTrust(managed = false) {
  const indexedDB = database();
  const p = page({ indexedDB, ...(managed ? { href: link.replace(origin, production), target: managedRelay } : {}) });
  await p.prove();
  assert.equal(p.el('trust').disabled, true);
  p.stream.enqueue(p.output(0, 0, managed ? [6] : []));
  await until(() => p.sends().length === 2 || p.el('pairing').open);
  assert.equal(p.el('trust').disabled, false);
  await p.el('trust').onclick();
  await until(() => p.sends().length === 3);
  const control = packet(p.client(), 'input', 2, p.sends()[2].body);
  assert.equal(control.length, 33);
  assert.equal(control[0], 5);
  const seed = control.subarray(1);
  const digest = createHash('sha256').update(seed).digest();
  assert.ok(p.el('hint').textContent.includes(digest.toString('hex').slice(0, 12).toUpperCase()));
  assert.equal(p.el('trust').dataset.state, 'pending');
  const pending = indexedDB.records.get('trust:' + id);
  assert.equal(pending.approved, false);
  assert.equal(pending.key.extractable, false);
  assert.deepEqual(pending.key.usages, ['sign']);
  await assert.rejects(webcrypto.subtle.exportKey('raw', pending.key));
  assert.ok(!JSON.stringify([pending, ...p.storage.values(), ...p.r]).includes(seed.toString('base64url')));
  return { p, indexedDB, digest, seed };
}

async function trusted(managed = false) {
  const { p, indexedDB, digest, seed } = await requestTrust(managed);
  p.stream.enqueue(p.output(1, 5, digest));
  await until(() => p.el('trust').dataset.state === 'trusted');
  assert.equal(indexedDB.records.get('trust:' + id).approved, true);
  assert.ok(indexedDB.records.get(id).ciphertext);
  assert.equal(p.term.buffer.active.getLine(0).translateToString(true), '');
  p.hide();
  await wait(1); // Let pagehide finish refreshing the old session.

  const nonce = Buffer.alloc(32, 17).toString('base64url');
  const derive = purpose => createHmac('sha256', seed).update('Emocio/trust/v1/' + id + '/' + nonce + '/' + purpose).digest();
  return { indexedDB, nonce, master: derive('key'), proof: derive('ticket').toString('base64url'),
    href: p.href, target: managed ? managedRelay : relay };
}

test('only explicit Android approval of the matching request establishes trust', async () => {
  for (const mode of ['timeout', 'mismatch', 'detach']) {
    const { p, indexedDB } = await requestTrust();
    const other = page({ href: url, indexedDB });
    await until(() => other.el('pairing').open);
    if (mode === 'mismatch') p.stream.enqueue(p.output(1, 5, Buffer.alloc(32)));
    if (mode === 'timeout') [...p.timeouts].find(([, ms]) => ms === 120000)[0]();
    if (mode === 'detach') p.hide();
    await until(() => !indexedDB.records.has('trust:' + id));
    assert.notEqual(p.el('trust').dataset.state, 'trusted');
    assert.match([p.el('hint').textContent, p.el('pair-error').textContent].join(' '), /remove [0-9A-F]{12}.*Android/i);
  }
});

test('a trusted bookmark resumes the wrapped session or requests a new session after Linux restarts', async () => {
  for (const state of [200, 403, 410, 'expired']) {
    const opts = await trusted();
    if (state === 'expired') opts.indexedDB.records.get(id).expires = Date.now() - 1;
    const q = page({ ...opts, master: state === 200 ? secret : opts.master, streamStatus: state === 'expired' ? [] : [state] });
    await until(() => q.el('status').textContent === 'Trusted device');
    assert.equal(q.r.length, 0);
    q.el('reconnect').onclick();
    await q.prove();
    const paths = q.r.map(req => req.url.slice(relay.length));
    if (state === 200) assert.deepEqual(paths, ['/stream', '/send']);
    else {
      assert.deepEqual(paths, [...(state === 'expired' ? [] : ['/stream']), '/nonce', '/claim', '/stream', '/send']);
      const request = q.r.at(-4);
      assert.equal(request.headers.Authorization, undefined);
      assert.equal(request.credentials, 'omit');
      assert.equal(request.method, 'POST');
      assert.ok(q.r.at(-3).headers.Authorization === 'Bearer ' + opts.proof);
      assert.deepEqual([...packet(q.client(), 'input', 0, q.sends()[0].body, opts.master)], [0]);
    }
    q.stream.enqueue(q.output(0, 0));
    await until(() => q.el('status').textContent === 'Connected' && opts.indexedDB.records.get(id));
    assert.equal(q.el('trust').textContent, 'Forget device');
    await q.el('stop').onclick();
    await until(() => !opts.indexedDB.records.has(id));
    assert.equal(opts.indexedDB.records.get('trust:' + id).approved, true);
  }
});

test('a revoked device never opens a stream or retries its claim, and can forget locally', async () => {
  const opts = await trusted();
  const q = page({ ...opts, claimStatus: 403, streamStatus: [403] });
  await until(() => q.el('status').textContent === 'Trusted device');
  q.el('reconnect').onclick();
  await until(() => q.r.length >= 3 && !q.el('reconnect').disabled);
  assert.deepEqual(q.r.map(req => req.url.slice(relay.length)), ['/stream', '/nonce', '/claim']);
  assert.equal(q.el('keys').disabled, true);
  assert.equal(q.el('status').textContent, 'Access unavailable');
  assert.equal(q.el('pair-again').hidden, false);
  assert.match(q.el('hint').textContent, /Could not reconnect.*Android/);
  await q.el('trust').onclick();
  await until(() => q.el('pairing').open);
  assert.equal(opts.indexedDB.records.size, 0);
});

test('the hosted site cannot initiate a trust request', async () => {
  const p = page({ href: link.replace(origin, hostedUI), target: hostedRelay, indexedDB: database() });
  await p.prove();
  p.stream.enqueue(p.output(0, 0));
  await until(() => p.sends().length === 2);
  assert.equal(p.el('trust').hidden, true);
  await p.el('trust').onclick();
  assert.equal(p.sends().length, 2);
});

test('a new QR can replace revoked trust only after another explicit Android approval', async () => {
  const { indexedDB } = await trusted();
  const old = indexedDB.records.get('trust:' + id);
  const p = page({ indexedDB });
  await p.prove();
  p.stream.enqueue(p.output(0, 0));
  await until(() => p.sends().length === 2);
  assert.equal(indexedDB.records.get('trust:' + id).digest, old.digest);
  await p.el('trust').onclick();
  await until(() => p.sends().length === 3);
  const seed = packet(p.client(), 'input', 2, p.sends()[2].body).subarray(1);
  const digest = createHash('sha256').update(seed).digest();
  assert.equal(indexedDB.records.get('trust:' + id).digest, old.digest);
  p.stream.enqueue(p.output(1, 5, digest));
  await until(() => p.el('trust').dataset.state === 'trusted');
  assert.equal(indexedDB.records.get('trust:' + id).digest, digest.toString('base64url'));
});

test('a connected trusted profile can forget both local records without ending the current tab', async () => {
  const { p, indexedDB, digest } = await requestTrust();
  p.stream.enqueue(p.output(1, 5, digest));
  await until(() => p.el('trust').dataset.state === 'trusted');
  await p.el('trust').onclick();
  assert.equal(p.el('status').textContent, 'Connected');
  assert.equal(indexedDB.records.size, 0);
  const q = page({ indexedDB, href: url });
  await until(() => q.el('pairing').open);
  assert.equal(q.r.length, 0);
});

test('the restored bookmark identifies the same device code and resists stale profile use', async () => {
  const opts = await trusted();
  const stored = opts.indexedDB.records.get('trust:' + id);
  const code = Buffer.from(stored.digest, 'base64url').toString('hex').slice(0, 12).toUpperCase();
  const first = page(opts), second = page(opts);
  await until(() => first.el('status').textContent === 'Trusted device' &&
    second.el('status').textContent === 'Trusted device');
  assert.ok(first.el('hint').textContent.includes(code));
  await first.el('trust').onclick();
  assert.equal(opts.indexedDB.records.size, 0);
  second.el('reconnect').onclick();
  await until(() => !second.el('reconnect').disabled || second.el('pairing').open);
  assert.equal(second.r.length, 0);
  assert.equal(second.el('keys').disabled, true);
});

test('a one-time QR after revocation remains a one-time session on reload, even with old approved metadata', async () => {
  for (const remember of [false, true]) {
    const opts = await trusted();
    const old = page({ ...opts, claimStatus: 403, streamStatus: [403] });
    await until(() => old.el('status').textContent === 'Trusted device');
    old.el('reconnect').onclick();
    await until(() => old.r.length >= 3 && !old.el('reconnect').disabled);
    const { indexedDB } = opts;
    const p = page({ indexedDB });
    await p.prove();
    p.stream.enqueue(p.output(0, 0));
    await until(() => p.sends().length === 2);
    if (remember) await p.el('remember').onclick();
    p.hide();
    const reload = page({ href: url, storage: p.storage, indexedDB });
    await until(() => reload.stream || reload.el('status').textContent === 'Trusted device');
    assert.notEqual(reload.el('status').textContent, 'Trusted device');
    await reload.prove();
    reload.stream.enqueue(reload.output(0, 0));
    await until(() => reload.sends().length === 2);
    assert.notEqual(reload.el('trust').dataset.state, 'trusted');
    assert.equal(indexedDB.records.has(id), remember);
    assert.equal(indexedDB.records.get(id)?.trustedDigest, undefined);
    assert.deepEqual(reload.r.map(req => req.url.slice(relay.length)), ['/stream', '/send', '/send']);
  }
});

test('trust approval upgrades a previously saved short session and scopes the wrapped record to the approved key', async () => {
  const { p, indexedDB } = await remembered();
  await p.el('trust').onclick();
  await until(() => p.sends().length === 3);
  const seed = packet(p.client(), 'input', 2, p.sends()[2].body).subarray(1);
  const digest = createHash('sha256').update(seed).digest();
  p.stream.enqueue(p.output(1, 5, digest));
  await until(() => p.el('trust').dataset.state === 'trusted');
  assert.equal(indexedDB.records.get(id).trustedDigest, digest.toString('base64url'));
  p.hide();
  indexedDB.records.delete('trust:' + id);
  const q = page({ href: url, indexedDB });
  await until(() => q.el('pairing').open);
  assert.equal(q.r.length, 0);
});

async function alwaysOn(options = {}, managed = false) {
  const opts = await trusted(managed);
  opts.indexedDB.records.delete(id); // New trusted claim after reboot.
  const p = page({ ...opts, ...options });
  await until(() => p.el('status').textContent === 'Trusted device');
  assert.equal(p.r.length, 0);
  p.el('reconnect').onclick();
  await p.prove();
  p.stream.enqueue(p.output(0, 0, [managed ? 7 : 1]));
  await until(() => p.el('status').dataset.alwaysOn === 'true');
  await until(() => p.sends().length === 2);
  assert.equal(p.el('keys').disabled, false);
  return p;
}

async function retryTimer(p, delay) {
  await until(() => [...p.timeouts.values()].includes(delay));
  assert.equal(p.el('status').textContent, 'Reconnecting');
  assert.equal(p.el('cancel-retry').hidden, false);
  assert.equal(p.el('keys').disabled, true);
  const [timer] = [...p.timeouts].find(([, ms]) => ms === delay);
  p.timeouts.delete(timer);
  timer();
}

test('Always-on resumes a dropped trusted stream without ever replaying pending input', async () => {
  const p = await alwaysOn({ sendStatus: [204, 204, 503] });
  const client = p.client();
  p.term.input('x');
  p.term.input('\r');
  await retryTimer(p, 1000);
  await until(() => p.r.at(-1).url === relay + '/stream');
  assert.notEqual(p.client(), client);
  assert.equal(p.sends().length, 3);
  p.stream.enqueue(frame(challenge));
  await until(() => p.sends().length === 4);
  p.stream.enqueue(p.output(0, 0, [1]));
  await until(() => p.sends().length === 5);
  assert.equal(p.el('cancel-retry').hidden, true);
  assert.equal(p.el('status').dataset.alwaysOn, 'true');
  assert.equal(p.r.filter(req => req.url.endsWith('/nonce')).length, 1);
  await p.el('stop').onclick();
  p.online();
  assert.equal(p.r.at(-1).url, relay + '/stop');
  assert.equal(p.timeouts.size, 0);
});

test('Always-on backs off after EOF, renews a stale attachment and reacts to online', async () => {
  const p = await alwaysOn({ streamStatus: [200, 410], nonceStatus: [200, 410, 503, 200] });
  p.stream.close();
  await retryTimer(p, 1000);
  await retryTimer(p, 2000);
  await until(() => [...p.timeouts.values()].includes(4000));
  p.online();
  await until(() => p.r.at(-1).url === relay + '/stream');
  assert.deepEqual(p.r.slice(5).map(x => x.url.slice(relay.length)),
    ['/stream', '/nonce', '/nonce', '/nonce', '/claim', '/stream']);
  p.stream.enqueue(frame(challenge));
  await until(() => p.sends().length === 3);
  p.stream.enqueue(p.output(0, 0)); // Back in manual mode.
  await until(() => p.sends().length === 4);
  assert.equal(p.el('status').dataset.alwaysOn, 'false');
  p.stream.close();
  await until(() => p.el('status').textContent === 'Trusted device');
  assert.equal(p.timeouts.size, 0);
});

test('Always-on abandons recovery on explicit end, auth failure, cancellation, forget or pagehide', async () => {
  for (const mode of ['end', '403', 'cancel', 'forget', 'hide', 'bad-packet']) {
    const p = await alwaysOn({ streamStatus: [200, 403], claimStatus: [200, 403] });
    if (mode === 'end') p.stream.enqueue(Buffer.of(6, 0, 0, 0, 1, 0));
    if (mode === 'bad-packet') p.stream.enqueue(p.output(1, 0, [1]));
    p.stream.close();
    if (mode === '403') {
      await retryTimer(p, 1000);
      await until(() => !p.el('reconnect').disabled);
      assert.equal(p.r.at(-1).url, relay + '/claim');
    } else if (['cancel', 'forget', 'hide'].includes(mode)) {
      await until(() => p.el('cancel-retry').hidden === false);
      if (mode === 'cancel') p.el('cancel-retry').onclick();
      if (mode === 'forget') await p.el('trust').onclick();
      if (mode === 'hide') p.hide();
    }
    await until(() => p.el('keys').disabled && p.el('cancel-retry').hidden);
    const n = p.r.length;
    p.online();
    await wait(5);
    assert.equal(p.r.length, n);
    assert.ok(![...p.timeouts.values()].includes(1000));
  }
});

test('Always-on ready cannot enable a one-time QR or the hosted site', async () => {
  for (const p of [page(), page({ href: link.replace(origin, hostedUI), target: hostedRelay })]) {
    await p.prove();
    p.stream.enqueue(p.output(0, 0, [1]));
    await until(() => p.el('pairing').open);
    assert.equal(p.el('keys').disabled, true);
    assert.equal(p.el('cancel-retry').hidden, true);
    assert.equal(p.timeouts.size, 0);
  }
});

test('Always-on limits retries to 30s intervals for 15 minutes and aborts a pending stream', async () => {
  const p = await alwaysOn({ streamStatus: [200, ...Array(7).fill(503)] });
  p.stream.error(new TypeError('lost connection'));
  for (const delay of [1000, 2000, 4000, 8000, 16000, 30000, 30000]) await retryTimer(p, delay);
  await until(() => [...p.timeouts.values()].includes(30000));
  p.online();
  await until(() => p.r.length === 13);
  const last = p.r.at(-1);
  assert.equal(last.url, relay + '/stream');
  assert.equal(last.signal.aborted, false);
  const [expire] = [...p.timeouts].find(([, ms]) => ms === 900000);
  expire();
  assert.equal(last.signal.aborted, true);
  assert.equal(p.el('cancel-retry').hidden, true);
  assert.equal(p.el('reconnect').disabled, false);
  p.online();
  await wait(5);
  assert.equal(p.r.at(-1), last);
});

test('Always-on handles a stale live token after Android has already reopened the relay', async () => {
  const p = await alwaysOn({ sendStatus: [204, 204, 403], streamStatus: [200, 403] });
  p.term.input('x');
  await retryTimer(p, 1000);
  await until(() => p.r.length === 10);
  assert.deepEqual(p.r.slice(6).map(x => x.url.slice(relay.length)), ['/stream', '/nonce', '/claim', '/stream']);
  p.el('cancel-retry').onclick();
  assert.equal(p.r.at(-1).signal.aborted, true);
});

function selected(path, content = 'a') {
  const blob = new Blob([content]);
  return { webkitRelativePath: path, size: blob.size, arrayBuffer: () => blob.arrayBuffer() };
}

async function uploadPage(options) {
  const p = page(options);
  await p.prove();
  assert.equal(p.el('upload').disabled, true);
  p.stream.enqueue(p.output(0, 0));
  await until(() => p.sends().length === 2);
  p.select = async files => {
    p.el('upload').onclick();
    const picker = p.el('upload-folder');
    assert.equal(picker.clicked, true);
    picker.files = files;
    await picker.onchange();
    assert.equal(picker.value, '');
  };
  return p;
}

test('folder review sends deterministic encrypted data only after consent without shell input', async () => {
  const p = await uploadPage();
  const first = selected('reviewed/src/a.js');
  const second = selected('reviewed/readme.md', 'ა'.repeat(15000));
  await p.select([first, second]);
  assert.equal(p.el('upload-review').open, true);
  assert.match(p.el('upload-files').textContent, /src\/a\.js/);
  assert.equal(p.sends().length, 2);
  p.el('upload-cancel').onclick();
  await p.el('upload-send').onclick();
  assert.equal(p.sends().length, 2);
  await p.select([first, second]);
  const expected = Buffer.from(JSON.stringify([['readme.md', Buffer.from('ა'.repeat(15000)).toString('base64')],
    ['src/a.js', 'YQ==']]));
  const hash = createHash('sha256').update(expected).digest();
  const count = Math.ceil(expected.length / 12000);
  for (const repeat of [false, true]) {
    if (repeat) await p.select([second, first]);
    const start = p.sends().length;
    await p.el('upload-send').onclick();
    assert.equal(p.sends().length - start, count);
    for (let i = 0; i < count; i++) {
      const req = p.sends()[start + i];
      assert.ok(!Buffer.from(req.body).includes('src/a.js'));
      const plain = packet(p.client(), 'input', start + i, req.body);
      assert.equal(plain[0], 6);
      assert.deepEqual(plain.subarray(1, 33), hash);
      assert.equal(plain.readUInt32BE(33), expected.length);
      assert.equal(plain.readUInt32BE(37), i * 12000);
      assert.deepEqual(plain.subarray(41), expected.subarray(i * 12000, (i + 1) * 12000));
    }
    assert.match(p.el('hint').textContent, /Ready.*emocio inbox.*emocio receive NAME/);
    assert.equal(p.el('upload-files').textContent, '');
    assert.ok(!JSON.stringify([...p.storage]).includes('src/a.js'));
  }
});

test('upload refuses unsafe paths, mismatched roots, credentials, extra files and oversized selections', async () => {
  const p = await uploadPage();
  const many = Array.from({ length: 2049 }, (_, i) => selected('dir/file' + i));
  const invalid = ['a', 'dir//x', 'dir/../x', 'dir/.env', 'dir/.git/config', 'dir/test key',
    'dir/credentials.json', 'dir/prod.env.local', 'dir/node_modules/a', 'dir/app.node', 'dir/Cookies', 'dir/id_rsa',
    'dir/HISTORY/secret.txt', 'dir/' + 'a'.repeat(181)].map(path => [selected(path)]);
  for (const files of [...invalid, many, [selected('dir/a'), selected('other/b')],
    [selected('dir/file'), selected('dir/FILE')], [selected('dir/a'), selected('dir/a/b')],
    [selected('dir/a', 'x'.repeat(1048577))], [selected('dir/a', 'key\x00')],
    [selected('dir/a','postgres://demo:synthetic@db.invalid/test')],
    [selected('dir/a', 'token=fixture-private')], [selected('dir/a', Uint8Array.of(255))]]) {
    await p.select(files);
    assert.ok(!p.el('upload-review').open);
    assert.equal(p.sends().length, 2);
    assert.match(p.el('hint').textContent, /reviewed/i);
    assert.equal(p.el('upload').disabled, false);
  }
  await p.select([selected('dir/a', 'x'.repeat(262144))]);
  assert.equal(p.el('upload-review').open, true);
});

test('upload aborts on Stop during review, file read, and interrupted network without replay', async () => {
  for (const mode of ['stop', 'reading', 'network']) {
    const p = await uploadPage({ sendStatus: [204, 204, 503] });
    const file = selected('dir/a', 'x'.repeat(25000));
    if (mode === 'reading') {
      const read = file.arrayBuffer;
      file.arrayBuffer = async () => { await p.el('stop').onclick(); return read(); };
    }
    await p.select([file]);
    if (mode === 'stop') await p.el('stop').onclick();
    await p.el('upload-send').onclick();
    assert.ok(!p.el('upload-review').open);
    assert.equal(p.el('upload').disabled, true);
    assert.equal(p.sends().length, mode === 'network' ? 3 : 2);
    assert.equal(p.el('upload-files').textContent, '');
    if (mode === 'network') {
      p.el('reconnect').onclick();
      await until(() => p.r.at(-1).url === relay + '/stream');
      assert.equal(p.sends().length, 3);
    }
  }
});

test('hosted origin never exposes an upload handler', async () => {
  const p = await uploadPage({ href: link.replace(origin, hostedUI), target: hostedRelay });
  assert.equal(p.el('upload').hidden, true);
  assert.equal(p.el('upload').disabled, true);
  assert.equal(p.el('upload').onclick, undefined);
  assert.equal(p.el('upload-folder').onchange, undefined);
  assert.equal(p.el('upload-send').onclick, undefined);
});

test('snapshot requires a live lab session, verified bytes and a manual save', async () => {
  const p = await uploadPage();
  const raw = '[["a","YQ=="]]';
  const hash = createHash('sha256').update(raw).digest('hex');
  const frame = '\x1b]7717;' + hash + ';' + raw + '\x07';
  p.stream.enqueue(p.output(1, 3, frame.replace('YQ', 'Yw')));
  await wait(30);
  assert.ok(p.el('snapshot-save').hidden);
  p.stream.enqueue(p.output(2, 3, frame.slice(0,20)));
  p.stream.enqueue(p.output(3, 3, frame.slice(20)));
  await until(() => p.el('snapshot-save').hidden === false);
  assert.equal(p.sends().length, 2);
  assert.equal(p.download, undefined);
  p.el('snapshot-save').onclick();
  assert.equal(p.download.name, 'emocio-snapshot.json');
  assert.equal(await (await fetch(p.download.href)).text(), raw);
  URL.revokeObjectURL(p.download.href);
  assert.ok(p.el('snapshot-save').hidden);
  p.stream.enqueue(p.output(4, 3, frame));
  await until(() => p.el('snapshot-save').hidden === false);
  await p.el('stop').onclick();
  assert.ok(p.el('snapshot-save').hidden);
  const q = await uploadPage({ href: link.replace(origin, hostedUI), target: hostedRelay });
  assert.equal(q.el('snapshot-save').onclick, undefined);
});

test('repair requests only the suffix after the last verified chunk', async () => {
  const p = await uploadPage();
  await p.select([selected('dir/a','x'.repeat(13000))]);
  p.el('upload-repair').checked = true;
  const sending = p.el('upload-send').onclick();
  await until(() => p.sends().length > 2);
  const probe = packet(p.client(),'input',2,p.sends()[2].body);
  assert.equal(probe.readUInt32BE(37), 0xffffffff);
  const digest = probe.subarray(1,33).toString('hex');
  p.stream.enqueue(p.output(1, 3, '\x1b]7718;' + digest + ';12000\x07'));
  await sending;
  assert.equal(p.sends().length,4);
  assert.equal(packet(p.client(),'input',3,p.sends()[3].body).readUInt32BE(37),12000);
});

test('large uploads keep repair in one frame and resume at eight-digit offsets', async () => {
  const p = await uploadPage();
  await p.select(Array.from({ length: 1024 }, (_, i) =>
    selected('dir/src/f' + i + '.js', 'x'.repeat(8192))));
  assert.equal(p.el('upload-review').open, true);
  p.el('upload-repair').checked = true;
  const sending = p.el('upload-send').onclick();
  await until(() => p.sends().length > 2);
  const probe = packet(p.client(),'input',2,p.sends()[2].body);
  const digest = probe.subarray(1,33).toString('hex');
  const total = probe.readUInt32BE(33);
  assert.ok(total > 10000000);
  assert.equal(probe.length, 41 + 32 * Math.ceil(total/48000));
  assert.ok(probe.length <= 12041);
  const offset = Math.floor((total - 1) / 48000) * 48000;
  p.stream.enqueue(p.output(1, 3, '\x1b]7718;' + digest + ';' + offset + '\x07'));
  await sending;
  assert.equal(packet(p.client(),'input',3,p.sends()[3].body).readUInt32BE(37), offset);
});

test('dashboard accepts bounded guest facts only and never sends commands on its own', async () => {
  const p = await uploadPage();
  const info = { project: 'starter', freeMiB: 132, diskMiB: 899, uptime: 3660 };
  const overview = data => '\x1b]7719;' + JSON.stringify(data) + '\x07';
  assert.equal(p.el('dashboard').hidden, false);
  p.el('dashboard').onclick();
  assert.equal(p.el('overview').open, true);
  p.stream.enqueue(p.output(1, 3, overview({ ...info, project: '<img>' })));
  p.stream.enqueue(p.output(2, 3, overview({ ...info, uptime: -1 })));
  await wait(40);
  assert.equal(p.el('metric-project').textContent, '—');
  p.stream.enqueue(p.output(3, 3, overview(info)));
  await until(() => p.el('metric-project').textContent === 'starter');
  assert.equal(p.el('metric-memory').textContent, '132 MiB');
  assert.equal(p.el('metric-disk').textContent, '899 MiB');
  assert.equal(p.el('metric-uptime').textContent, '1h 1m');
  assert.equal(p.sends().length, 2);
  await p.el('stop').onclick();
  assert.ok(!p.el('overview').open);
  assert.equal(p.el('metric-project').textContent, '—');
  const q = await uploadPage({ href: link.replace(origin, hostedUI), target: hostedRelay });
  assert.equal(q.el('dashboard').hidden, true);
  assert.equal(q.el('dashboard').onclick, undefined);
});

test('only verified static snapshot offers Preview and requires explicit opening', async () => {
  const html = readFileSync(new URL('./index.html', import.meta.url), 'utf8');
  assert.match(html, /<iframe[^>]*sandbox=""[^>]*referrerpolicy="no-referrer"/);
  const p = await uploadPage();
  const snapshot = path => {
    const raw = JSON.stringify([[path, btoa('<h1>Example</h1>')]]);
    return '\x1b]7717;' + createHash('sha256').update(raw).digest('hex') + ';' + raw + '\x07';
  };
  p.stream.enqueue(p.output(1, 3, snapshot('sample.py')));
  await until(() => !p.el('snapshot-save').hidden);
  assert.equal(p.el('preview-open').hidden, true);
  p.stream.enqueue(p.output(2, 3, snapshot('index.html')));
  await until(() => p.el('preview-open').hidden === false);
  assert.ok(!p.el('preview').open);
  assert.ok(!p.el('preview-frame').srcdoc);
  assert.equal(p.sends().length, 2);
  await p.el('stop').onclick();
  assert.equal(p.el('preview-open').hidden, true);
});

test('dashboard actions require confirmation for a specific fixed command on a live shell', async () => {
  const p = await uploadPage();
  p.el('dashboard').onclick();
  for (const [button, action] of [['refresh-guest', 'overview'], ['guest-agents', 'health'],
                                 ['guest-list', 'list'], ['guest-tools', 'tools'], ['guest-diff', 'diff']]) {
    p.el(button).onclick();
    assert.ok(p.confirmation.includes('emocio ' + action + ' now?'));
    assert.ok(p.el('overview').open);
  }
  assert.equal(p.sends().length, 2);
  p.accept = true;
  p.el('refresh-guest').onclick();
  await until(() => p.sends().length === 3);
  assert.deepEqual(packet(p.client(), 'input', 2, p.sends()[2].body), Buffer.from('\x01emocio overview\r'));
  await p.el('stop').onclick();
  p.el('guest-list').onclick();
  assert.equal(p.sends().length, 3);
});

test('managed trust requires Android approval and a new proof after expiry, revocation stops the claim', async () => {
  const opts = await trusted(true);
  opts.indexedDB.records.delete(id);
  const p = page({ ...opts, claimStatus: 403 });
  await until(() => p.el('status').textContent === 'Trusted device');
  assert.equal(p.r.length, 0);
  p.el('reconnect').onclick();
  await until(() => p.el('status').textContent === 'Access unavailable');
  assert.deepEqual(p.r.map(x => x.url.slice(managedRelay.length)), ['/nonce', '/claim']);
  assert.equal(p.r[1].headers.Authorization, 'Bearer ' + opts.proof);
  assert.equal(p.el('keys').disabled, true);
  p.online();
  assert.equal(p.r.length, 2);
  await p.el('trust').onclick();
  assert.equal(opts.indexedDB.records.size, 0);
  const other = page({ ...opts, indexedDB: database() });
  await until(() => other.el('pairing').open);
  assert.equal(other.r.length, 0);
});

test('managed Always-on reauthenticates with a new attachment after loss, never replays input and honors end', async () => {
  const p = await alwaysOn({ sendStatus: [204, 204, 503], streamStatus: [200, 410] }, true);
  const client = p.client();
  p.term.input('x');
  p.term.input('\r');
  await retryTimer(p, 1000);
  await until(() => p.r.at(-1).url === managedRelay + '/stream' && p.sends().length === 3 &&
    p.r.filter(x => x.url.endsWith('/claim')).length === 2);
  assert.notEqual(p.client(), client);
  p.stream.enqueue(frame(challenge));
  await until(() => p.sends().length === 4);
  p.stream.enqueue(p.output(0, 0, [7]));
  await until(() => p.sends().length === 5);
  assert.equal(p.el('status').dataset.alwaysOn, 'true');
  assert.equal(p.r.filter(x => x.url.endsWith('/nonce')).length, 2);
  p.stream.enqueue(Buffer.of(6, 0, 0, 0, 1, 0));
  p.stream.close();
  await until(() => p.el('keys').disabled && p.el('cancel-retry').hidden);
  assert.equal(p.timeouts.size, 0);
  assert.equal(p.sends().length, 5);
});

test('managed QR rejects automatic, unknown and legacy flags and the pilot never gains managed access', async () => {
  for (const [site, flags] of [[production, 1], [production, 7], [production, 14], [hostedUI, 6]]) {
    const p = page({ href: link.replace(origin, site), target: site === production ? managedRelay : hostedRelay });
    await p.prove();
    p.stream.enqueue(p.output(0, 0, [flags]));
    await until(() => p.el('pairing').open);
    assert.equal(p.el('keys').disabled, true);
    assert.equal(p.el('trust').disabled, true);
    assert.equal(p.el('dashboard').hidden, true);
  }
  const old = await uploadPage({ href: link.replace(origin, production), target: managedRelay });
  assert.equal(old.el('trust').hidden, true);
  assert.equal(old.el('dashboard').hidden, true);
  assert.equal(old.el('upload').hidden, true);
});

async function managedPage(site = production) {
  const p = page({ href: link.replace(origin, site), target: site === production ? managedRelay : relay });
  await p.prove();
  assert.equal(p.el('dashboard').hidden, true);
  p.stream.enqueue(p.output(0, 0, [6]));
  await until(() => p.sends().length === 2);
  assert.equal(p.el('dashboard').hidden, false);
  p.el('dashboard').onclick();
  assert.equal(p.el('overview').open, true);
  return p;
}

test('managed dashboard uses sealed status only, never terminal output or lab actions, even on loopback', async () => {
  for (const site of [production, origin]) {
    const p = await managedPage(site);
    assert.equal(p.el('lab-tools').hidden, true);
    assert.equal(p.el('server-status').hidden, false);
    assert.equal(p.el('upload').hidden, true);
    assert.equal(p.el('upload').disabled, true);
    assert.equal(p.el('dashboard').dataset.report, 'waiting');
    p.accept = true;
    p.el('guest-agents').onclick?.();
    p.el('refresh-guest').onclick?.();
    p.el('upload').onclick?.();
    assert.ok(!p.el('upload-folder').clicked);
    const raw = JSON.stringify([['index.html', btoa('<h1>Ignore</h1>')]]);
    const snapshot = '\x1b]7717;' + createHash('sha256').update(raw).digest('hex') + ';' + raw + '\x07';
    const fake = '\x1b]7719;{"project":"fake","freeMiB":1,"diskMiB":2,"uptime":3}\x07';
    p.stream.enqueue(p.output(1, 3, fake + snapshot));
    p.stream.enqueue(p.output(2, 7, JSON.stringify({ time: Date.now(), uptimeSec: 3661, cpu: 41,
      agents: 3, availableMiB: 768, diskMiB: 4096, thermal: 3, level: 58, charging: true, temperature: 322 })));
    await until(() => p.el('dashboard').dataset.report === 'fresh');
    assert.equal(p.el('server-cpu').textContent, '41%');
    assert.equal(p.el('server-agents').textContent, 'Claude · Codex');
    assert.equal(p.el('server-uptime').textContent, '1h 1m');
    assert.equal(p.el('server-memory').textContent, '768 MiB');
    assert.equal(p.el('server-disk').textContent, '4096 MiB');
    assert.equal(p.el('server-thermal').textContent, 'Severe');
    assert.equal(p.el('server-temperature').textContent, '32.2 °C');
    assert.equal(p.el('server-battery').textContent, '58% · Charging');
    assert.equal(p.el('metric-project').textContent, '—');
    assert.equal(p.el('snapshot-save').hidden, true);
    assert.equal(p.el('preview-open').hidden, true);
    assert.equal(p.sends().length, 2);
    assert.equal(p.term.buffer.active.getLine(0).translateToString(true), '');
    await p.el('stop').onclick();
    assert.equal(p.el('server-cpu').textContent, '—');
    assert.equal(p.el('overview').open, false);
    assert.equal(p.timeouts.size, 0);
  }
});

test('managed server readings expire by sample time, clear stale values and reject untrusted fields', async () => {
  const p = await managedPage();
  const report = (seq, fields) => p.stream.enqueue(p.output(seq, 7, JSON.stringify(fields)));
  report(1, { time: Date.now() - 92000, cpu: 100 });
  await until(() => p.el('dashboard').dataset.report === 'stale');
  assert.equal(p.el('server-cpu').textContent, '—');
  report(2, { time: Date.now() - 30000, cpu: 0, agents: 1, charging: 'yes', level: 101, thermal: -1,
    temperature: null, diskMiB: '<script>', availableMiB: 1.5, uptimeSec: -1 });
  await until(() => p.el('dashboard').dataset.report === 'fresh');
  assert.equal(p.el('server-cpu').textContent, '0%');
  assert.equal(p.el('server-agents').textContent, 'Claude');
  for (const metric of ['battery', 'temperature', 'thermal', 'disk', 'memory', 'uptime'])
    assert.equal(p.el('server-' + metric).textContent, '—');
  const [expire] = [...p.timeouts].find(([, ms]) => ms > 55000 && ms <= 60000);
  expire();
  assert.equal(p.el('dashboard').dataset.report, 'stale');
  assert.equal(p.el('server-cpu').textContent, '—');
  report(3, { time: Date.now(), agents: 2, cpu: 200 });
  await until(() => p.el('server-agents').textContent === 'Codex');
  assert.equal(p.el('server-cpu').textContent, '—');
  report(4, { time: Date.now() + 3600000, cpu: 100 });
  await until(() => p.el('dashboard').dataset.report === 'stale');
  assert.equal(p.el('server-cpu').textContent, '—');
  p.stream.enqueue(p.output(5, 7, '{'));
  report(6, { time: Date.now(), cpu: 23, data: 'x'.repeat(512) });
  p.stream.enqueue(p.output(7, 3, 'still connected'));
  await until(() => p.term.buffer.active.getLine(0).translateToString(true) === 'still connected');
  assert.equal(p.el('server-cpu').textContent, '—');
  assert.equal(p.sends().length, 2);
});

test('a status packet cannot introduce dashboard capability on a legacy session or before ready', async () => {
  for (const live of [true, false]) {
    const p = page({ href: link.replace(origin, production), target: managedRelay });
    await p.prove();
    if (live) p.stream.enqueue(p.output(0, 0));
    p.stream.enqueue(p.output(live ? 1 : 0, 7, JSON.stringify({ time: Date.now(), cpu: 77 })));
    await until(() => p.el('pairing').open);
    assert.equal(p.el('dashboard').hidden, true);
    assert.equal(p.el('keys').disabled, true);
  }
});

test('server monitoring markup starts hidden, presents read-only fields and separates lab controls', () => {
  const html = readFileSync(new URL('./index.html', import.meta.url), 'utf8');
  const report = /<section id="server-status" hidden[^>]*>([\s\S]+?)<\/section>/.exec(html)?.[1];
  assert.ok(report);
  for (const id of ['report-time', 'server-uptime', 'server-cpu', 'server-agents', 'server-battery',
    'server-memory', 'server-disk', 'server-temperature', 'server-thermal']) assert.ok(report.includes('id="' + id + '"'));
  assert.doesNotMatch(report, /<(?:button|input|iframe|script)\b/);
  assert.match(html, /id="lab-tools" hidden[\s\S]*id="refresh-guest"/);
  for (const [, id] of readFileSync(new URL('./client.js', import.meta.url), 'utf8').matchAll(/byId\('([\w-]+)'\)/g)) {
    assert.ok(html.includes('id="' + id + '"'), id);
  }
});

test('managed monitoring times out before a first sample and resets on disconnect', async () => {
  const p = await managedPage();
  const timer = [...p.timeouts].find(([, ms]) => ms === 90000);
  assert.ok(timer);
  timer[0]();
  assert.equal(p.el('dashboard').dataset.report, 'stale');
  p.stream.enqueue(p.output(1, 7, JSON.stringify({ time: Date.now(), cpu: 66 })));
  await until(() => p.el('server-cpu').textContent === '66%');
  p.stream.error(new TypeError('network failure'));
  await until(() => p.el('status').textContent === 'Offline');
  assert.equal(p.el('server-cpu').textContent, '—');
  assert.equal(p.el('dashboard').hidden, true);
  assert.equal(p.el('overview').open, false);
  assert.equal(p.timeouts.size, 0);
});

test('a trusted managed bookmark accepts its wrapped session but refuses a legacy ready downgrade', async () => {
  const opts = await trusted(true);
  const p = page({ ...opts, master: secret });
  await until(() => p.el('status').textContent === 'Trusted device');
  p.el('reconnect').onclick();
  await p.prove();
  p.stream.enqueue(p.output(0, 0, [6]));
  await until(() => p.sends().length === 2);
  assert.equal(p.r[0].url, managedRelay + '/stream');
  assert.equal(p.el('dashboard').hidden, false);
  assert.equal(p.el('trust').textContent, 'Forget device');
  p.hide();
  const q = page({ ...opts, master: secret });
  await until(() => q.el('status').textContent === 'Trusted device');
  q.el('reconnect').onclick();
  await q.prove();
  q.stream.enqueue(q.output(0, 0));
  await until(() => q.el('status').textContent === 'Trusted device');
  assert.equal(q.el('dashboard').hidden, true);
  assert.equal(q.el('keys').disabled, true);
  assert.equal(q.sends().length, 1);
});

test('managed auto retry ends when registration is revoked while the browser is offline', async () => {
  const p = await alwaysOn({ streamStatus: [200, 403], nonceStatus: [200, 403] }, true);
  p.stream.close();
  await retryTimer(p, 1000);
  await until(() => p.el('status').textContent === 'Access unavailable');
  assert.equal(p.r.at(-1).url, managedRelay + '/nonce');
  assert.equal(p.el('keys').disabled, true);
  assert.equal(p.timeouts.size, 0);
  assert.equal(p.el('cancel-retry').hidden, true);
  const count = p.r.length;
  p.online();
  await wait(5);
  assert.equal(p.r.length, count);
});

test('Catalog 6 permits reviewed uploads on a paired managed browser, without typing a shell command', async () => {
  const p = page({href:link.replace(origin,production),target:managedRelay});
  await p.prove();
  p.stream.enqueue(p.output(0,0,[22]));
  await until(()=>p.sends().length===2);
  assert.equal(p.el('upload').hidden,false);
  p.el('upload').onclick();
  const picker=p.el('upload-folder');
  picker.files=[selected('reviewed/sample.py','print(42)')];
  await picker.onchange();
  assert.equal(p.el('upload-review').open,true);
  assert.equal(p.sends().length,2);
  await p.el('upload-send').onclick();
  assert.equal(p.sends().length,3);
  assert.equal(p.el('preview-open').hidden,true);
});

test('workspace opens only with the new capability and requests files on a dedicated channel', async () => {
  const old = await managedPage();
  assert.equal(old.el('workspace-open').hidden,true);
  const p = page({href:link.replace(origin,production),target:managedRelay});
  await p.prove();
  p.stream.enqueue(p.output(0,0,[22]));
  await until(()=>p.sends().length===2);
  assert.equal(p.el('workspace-open').hidden,false);
  p.el('workspace-open').onclick();
  await until(()=>p.sends().length===3);
  const frame = packet(p.client(),'input',2,p.sends()[2].body);
  assert.equal(frame[0],8);
  const q = JSON.parse(Buffer.from(frame.subarray(1).toString(),'base64url').toString());
  assert.equal(q.op,'list');
  p.stream.close();
  await until(()=>p.el('workspace-open').hidden);
  assert.equal(p.el('workspace').open,false);
});

test('workspace preserves CRLF and commits only the saved path and content hash',async()=>{
  const nodes = {}, requests = [], session = {};
  const byId = key => nodes[key] ??= {value:'',showModal(){this.open=true;},close(){this.open=false;},
    append(child){this.child=child;}};
  const area=byId('desk-editor');
  Object.defineProperty(area,'value',{get(){return this.text??'';},set(s){this.text=s.replace(/\r\n/g,'\n');}});
  const context={...primitives,setTimeout,clearTimeout,confirm:()=>true,prompt:()=>'reviewed',document:{createElement:()=>({})}};
  load('workspace.js',context);
  const encode = data=>Buffer.from(data).toString('base64url');
  const decode = data=>Buffer.from(data,'base64url');
  let file=Buffer.from('abc\r\n');
  const sha=()=>createHash('sha256').update(file).digest('hex');
  const panel=context.workspacePanel({byId,encode,decode,credential:/secret/,send(bytes){
    const q=JSON.parse(decode(Buffer.from(bytes).toString()).toString());
    requests.push(q);
    if(q.op==='write')file=decode(q.content);
    const data={files:['demo.py'],project:'demo',sha:sha(),size:file.length,content:encode(file)};
    panel.receive(session,Buffer.from(encode(Buffer.from(JSON.stringify({ok:true,id:q.id,data})))));
  }});
  panel.bind(session);
  byId('workspace-open').onclick();
  await until(()=>!byId('desk-controls').disabled);
  await byId('desk-files').child.onclick();
  area.value='test\n';
  await byId('desk-save').onclick();
  assert.equal(file.toString(),'test\r\n');
  byId('desk-path').value='unseen.py';
  await byId('desk-commit').onclick();
  assert.equal(requests.filter(q=>q.op==='commit').length,0);
  byId('desk-path').value='demo.py';
  await byId('desk-commit').onclick();
  assert.equal(requests.at(-1).base,sha());
});

async function workspacePage() {
  const p = page();
  await p.prove();
  p.stream.enqueue(p.output(0, 0, [22]));
  await until(() => p.sends().length === 2);
  p.el('dashboard').onclick();
  return p;
}

test('thermal alerts follow live protection, fall back to older phones and clear on expiry and disconnect', async () => {
  const p = await managedPage();
  const button = p.el('dashboard');
  const tip = p.el('dashboard-tip');
  let seq = 0;
  async function sample(fields) {
    const row = {time: Date.now(), cpu: ++seq, ...fields};
    p.stream.enqueue(p.output(seq, 7, JSON.stringify(row)));
    await until(() => p.el('server-cpu').textContent === seq + '%');
  }
  for (const [row, text] of [
    [{protection: 1}, /reduced/i],
    [{protection: 2, temperature: 350}, /restricted/i],
    [{protection: 3, thermal: 0}, /cool/i],
    [{protection: 4}, /critical/i],
    [{temperature: 380}, /warm/i],
    [{temperature: 400}, /hot/i],
    [{temperature: 430}, /cool/i],
    [{temperature: 450}, /critical/i],
    [{thermal: 6, protection: '1'}, /critical/i],
    [{thermal: 1, temperature: 440}, /cool/i]
  ]) {
    await sample(row);
    assert.match(button.textContent, /heat/i);
    assert.match(tip.textContent, text);
  }
  await sample({thermal: 9, temperature: null, protection: 5});
  assert.equal(button.textContent, 'Dashboard');
  assert.equal(tip.textContent, '');
  await sample({thermal: 1, time: Date.now() - 30000});
  assert.match(button.textContent, /heat/i);
  const [expire] = [...p.timeouts].find(([, ms]) => ms > 55000 && ms <= 60000);
  expire();
  assert.equal(button.textContent, 'Dashboard');
  assert.equal(tip.textContent, '');
  await sample({protection: 2});
  await sample({protection: 0, thermal: 0, temperature: 330, level: 8, charging: false});
  assert.equal(button.textContent, 'Dashboard');
  assert.match(tip.textContent, /charger/i);
  await sample({protection: 4});
  await p.el('stop').onclick();
  assert.equal(button.textContent, 'Dashboard');
  assert.equal(tip.textContent, '');
});

test('dashboard shows guidance from current readings only and opens files without shell input', async () => {
  const p = await workspacePage();
  assert.equal(p.el('dashboard-actions').hidden, false);
  const report = (seq, row) => p.stream.enqueue(p.output(seq, 7, JSON.stringify({time: Date.now(), ...row})));
  report(1, {level: 9, charging: false, thermal: 3, diskMiB: 200});
  await until(() => p.el('dashboard').dataset.report === 'fresh');
  assert.match(p.el('dashboard-tip').textContent, /cool/i);
  assert.doesNotMatch(p.el('dashboard-tip').textContent, /charger/i);
  assert.match(p.el('dashboard-tip').textContent, /storage/i);
  report(2, {time: Date.now()-100000});
  await until(() => p.el('dashboard').dataset.report === 'stale');
  assert.doesNotMatch(p.el('dashboard-tip').textContent, /cool|charger|storage/i);
  assert.equal(p.sends().length, 2);
  p.el('dashboard-files').onclick();
  assert.equal(p.el('overview').open, false);
  await until(() => p.sends().length === 3);
  assert.equal(packet(p.client(), 'input', 2, p.sends()[2].body)[0], 8);
  const old = await managedPage();
  assert.equal(old.el('dashboard-actions').hidden, true);
  old.el('dashboard-import').onclick?.();
  assert.ok(!old.el('upload-folder').clicked);
});

test('dashboard history asks for the active project then jobs, never starts a job', async () => {
  const p = await workspacePage();
  assert.equal(typeof p.el('dashboard-history').onclick, 'function');
  p.el('dashboard-history').onclick();
  for (const [seq, op, data] of [[2,'list',{project:'demo',files:[]}],[3,'jobs',{health:'Idle',jobs:[]}]]) {
    await until(() => p.sends().length === seq+1);
    const bytes = packet(p.client(), 'input', seq, p.sends()[seq].body);
    assert.equal(bytes[0], 8);
    const q = JSON.parse(Buffer.from(bytes.subarray(1).toString(), 'base64url').toString());
    assert.equal(q.op, op);
    if (op === 'jobs') assert.equal(q.project, 'demo');
    p.stream.enqueue(p.output(seq-1, 8, Buffer.from(JSON.stringify({id:q.id,ok:true,data})).toString('base64url')));
  }
  await until(() => p.el('desk-jobs').textContent === 'Idle');
  assert.equal(p.sends().length, 4);
});

function macFolder() {
  const hash = data => createHash('sha256').update(data).digest('hex');
  const skill = 'Read the brief.';
  const target = '.agents/skills/read/SKILL.md';
  const manifest = JSON.stringify({version:1, files:{[target]:hash(skill)}});
  const parts = {project:[['readme.md','Hello']],assistant:[['harness.json',manifest],['payload/'+hash(skill)+'.txt',skill]]};
  const pins = {version:1};
  const files = [];
  for (const [key, rows] of Object.entries(parts)) {
    pins[key] = hash(JSON.stringify(rows.map(([path,data])=>[path,btoa(data)])));
    for (const [path,data] of rows) files.push(selected('copy/'+key+'/'+path, data));
  }
  files.push(selected('copy/workspace.json', JSON.stringify(pins)));
  return {files,pins};
}

async function selectMac(p, files) {
  assert.equal(typeof p.el('dashboard-import').onclick, 'function');
  p.el('dashboard-import').onclick();
  const picker = p.el('upload-folder');
  picker.files = files;
  await picker.onchange();
}

test('one Mac selection needs separate inbox consent for the project and the inert assistant stage', async () => {
  const p = await workspacePage();
  const {files,pins} = macFolder();
  await selectMac(p, files);
  assert.equal(p.el('upload-review').open, true);
  assert.match(p.el('upload-summary').textContent, new RegExp(pins.project));
  assert.equal(p.el('upload-files').textContent, 'readme.md');
  assert.equal(p.sends().length, 2);
  await p.el('upload-send').onclick();
  assert.equal(p.sends().length, 3);
  assert.equal(p.el('workspace-next').hidden, false);
  p.el('workspace-next').onclick();
  assert.equal(p.el('upload-review').open, true);
  assert.match(p.el('upload-summary').textContent, new RegExp(pins.assistant));
  assert.match(p.el('upload-files').textContent, /read\/SKILL.md/);
  assert.equal(p.sends().length, 3);
  await p.el('upload-send').onclick();
  assert.match(p.el('hint').textContent, /emocio portable harness/);
  assert.match(p.el('hint').textContent, /skip emocio receive/i);
  assert.match(p.el('hint').textContent, /emocio discard --confirm/);
  assert.equal(p.el('workspace-next').hidden, true);
  for (const [seq,key] of [[2,'project'],[3,'assistant']]) {
    const bytes = packet(p.client(), 'input', seq, p.sends()[seq].body);
    assert.equal(bytes[0], 6);
    assert.equal(bytes.subarray(1,33).toString('hex'), pins[key]);
  }
});

test('Mac review rejects changed stages, extra paths and stale sessions before transfer', async () => {
  const p = await workspacePage();
  const {files} = macFolder();
  for (const bad of [[...files,selected('copy/.env')], [...files,selected('copy/project/credentials.txt')],
                     [files[0], files[1], selected(files[2].webkitRelativePath,'changed'), files[3]]]) {
    p.el('dashboard').onclick();
    await selectMac(p, bad);
    assert.ok(!p.el('upload-review').open);
    assert.equal(p.sends().length, 2);
  }
  p.el('dashboard').onclick();
  await selectMac(p, files);
  await p.el('upload-send').onclick();
  await p.el('stop').onclick();
  assert.equal(p.el('workspace-next').hidden, true);
  p.el('workspace-next').onclick();
  assert.ok(!p.el('upload-review').open);
});
