import test from 'node:test';
import assert from 'node:assert/strict';
import { createCipheriv, createDecipheriv, hkdfSync, webcrypto } from 'node:crypto';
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
const url = origin + '/d/' + id;
const link = url + '#' + ticket + '.' + secret.toString('base64url');

function load(name, context) {
  const file = new URL(name, import.meta.url);
  assert.ok(existsSync(file), 'Missing ' + name);
  runInNewContext(readFileSync(file, 'utf8'), context);
}

const primitives = { TextEncoder, Uint8Array, DataView, atob, btoa, crypto: webcrypto };

test('trusted page masks the link and uses only local scripts and styles', () => {
  const file = new URL('./index.html', import.meta.url);
  assert.ok(existsSync(file));
  const html = readFileSync(file, 'utf8');
  assert.match(html, /<input id="pin" type="password"[^>]*autocomplete="off"/);
  assert.match(html, /<meta name="referrer" content="no-referrer">/);
  assert.deepEqual([...html.matchAll(/(?:src|href)="([^"]+)"/g)].map(m => m[1]),
    ['/client.js', '/xterm.css', '/style.css', '/sealed.css', '/xterm.js', '/addon-fit.js', '/crypto.js']);
  assert.match(html, /<script src="\/client.js"><\/script>/);
});

test('Web Crypto matches both fixed Android packets and rejects repeated counters', async () => {
  const context = { ...primitives };
  load('crypto.js', context);
  const box = await context.SealedCrypto.derive(id, secret, Buffer.alloc(16, 3), challenge);
  const proof = await box.seal(0, new Uint8Array());
  assert.equal(Buffer.from(proof).toString('hex'), '000000000000000000000000f33bf6763c31c4e16d172d8753ebeb7625');
  const ready = Buffer.from('0000000000000000000000005c170ca457b3e96e3bb7ed8b127bdee945', 'hex');
  assert.deepEqual([...await box.open(ready)], [0]);
  await assert.rejects(box.open(ready));
  await assert.rejects(box.seal(1, Buffer.alloc(16385)));
});

function packet(client, direction, seq, data) {
  const aad = Buffer.from('Emocio/v1/' + id + '/' + direction);
  const salt = Buffer.concat([Buffer.from(client, 'base64url'), challenge]);
  const key = hkdfSync('sha256', secret, salt, aad, 32);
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
                target = relay, loading = false, indexedDB } = {}) {
  const r = [], elements = {}, intervals = new Map(), timeouts = new Map();
  const el = name => elements[name] ??= { dataset: {}, addEventListener() {}, focus() {},
    close() { this.open = false; }, showModal() { this.open = true; } };
  const p = { storage, r, el, intervals, timeouts, href, sends: () => r.filter(x => x.url === target + '/send'),
    client: () => r.at(-1).headers['X-Client-Id'],
    output(seq, kind, text = '') {
      const plain = Buffer.concat([Buffer.from([kind]), Buffer.from(text)]);
      return frame(packet(p.client(), 'output', seq, plain));
    },
    async prove() {
      await until(() => p.stream);
      const bytes = frame(challenge);
      for (const b of bytes) p.stream.enqueue(Buffer.of(b));
      await until(() => p.sends().length);
    },
  };
  const context = {
    ...primitives, URL, AbortController, AbortSignal, indexedDB,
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
      if (event === 'pagehide') p.hide = fn;
      if (event === 'hashchange') p.navigate = url => { context.location.href = p.href = url; fn(); };
    },
    document: { getElementById: el, readyState: loading ? 'loading' : 'complete',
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
      if (url === target + '/claim') return new Response(claim);
      if (url === target + '/stream') {
        const status = streamStatus.shift() ?? 200;
        if (status !== 200) return new Response(null, { status });
        return new Response(new ReadableStream({ start(controller) { p.stream = controller; } }));
      }
      return new Response(null, { status: url === target + '/send' ? sendStatus.shift() ?? 204 : 204 });
    },
  };
  load('crypto.js', context);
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
