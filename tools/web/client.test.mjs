import test from 'node:test';
import assert from 'node:assert/strict';
import { existsSync, readFileSync } from 'node:fs';
import { runInNewContext } from 'node:vm';
import { setImmediate as tick } from 'node:timers/promises';
import xterm from '../../app/src/main/assets/term/xterm.js';

async function page({ hash = '#local-test', status = 200, replay = '', input,
                      direct = false, stored, pairStatus = 200 } = {}) {
  const source = new URL('./client.js', import.meta.url);
  assert.ok(existsSync(source), 'missing web terminal client');
  const requests = [], elements = {}, storage = new Map();
  if (stored) storage.set('emocio.web', stored);
  const byId = id => elements[id] ??= { dataset: {}, addEventListener() {}, focus() {},
    showModal() { this.open = true; }, close() { this.open = false; } };
  let term, stream, url;
  runInNewContext(readFileSync(source, 'utf8'), {
    location: { hash, pathname: '/' },
    history: { replaceState: (_, __, path) => url = path },
    sessionStorage: {
      getItem: key => storage.get(key), setItem: (key, value) => storage.set(key, value),
      removeItem: key => storage.delete(key),
    },
    crypto: { randomUUID: () => 'one-tab' },
    document: { getElementById: byId, documentElement: { dataset: { direct: String(direct) } } },
    TextEncoder, Uint8Array, AbortController, AbortSignal,
    ResizeObserver: class { observe() {} },
    Terminal: class extends xterm.Terminal {
      open() { term = this; this._core.textarea = { addEventListener() {} }; }
      focus() {}
    },
    FitAddon: { FitAddon: class { activate() {} fit() { term.resize(90, 26); } } },
    async fetch(path, options) {
      requests.push({ path, ...options });
      if (path === '/pair') return new Response('test_token-123', { status: pairStatus });
      if (path === '/input' && input) return input();
      if (path !== '/stream') return new Response(null, { status: 204 });
      if (status !== 200) return new Response(null, { status });
      return new Response(new ReadableStream({ start(controller) {
        stream = controller;
        if (replay) controller.enqueue(Buffer.from(replay));
      }}), { headers: { 'X-Replay-Bytes': String(Buffer.byteLength(replay)) } });
    },
  });
  await tick();
  return { requests, term, stream, storage, url, elements,
    async pair(value = '0123456789') {
      elements.pin.value = value;
      await elements.pair.onsubmit({ preventDefault() {} });
      await tick();
    },
    inputs: () => requests.filter(r => r.path === '/input').map(r => r.body) };
}

test('Android ignores launch fragments and pairs with ten digits before opening a stream', async () => {
  const p = await page({ direct: true });
  assert.equal(p.requests.length, 0);
  assert.equal(p.elements.pairing.open, true);
  assert.equal(p.elements.keys.disabled, true);
  assert.equal(p.storage.size, 0);
  await p.pair('123');
  await p.pair('012345678x');
  assert.equal(p.requests.length, 0);
  await p.pair();
  assert.deepEqual(p.requests.map(r => r.path), ['/pair', '/stream', '/resize']);
  assert.equal(p.requests[0].body, '0123456789');
  assert.equal(p.requests[0].headers.Authorization, undefined);
  assert.equal(p.requests[1].body, null);
  assert.equal(p.elements.pin.value, '');
  assert.equal(p.elements.pairing.open, false);
  assert.deepEqual([...p.storage.values()], ['test_token-123']);
  p.term.input('a');
  await tick();
  await p.elements.stop.onclick();
  assert.deepEqual(p.requests.slice(-2).map(r => r.path), ['/input', '/stop']);
  for (const r of p.requests) {
    assert.equal(r.method, 'POST');
    assert.equal(r.headers['X-Client-Id'], 'one-tab');
    if (r.path !== '/pair') assert.equal(r.headers.Authorization, 'Bearer test_token-123');
  }
  assert.equal(p.storage.size, 0);
  assert.doesNotMatch(p.elements.hint.textContent, /relay|launcher/i);
});

test('Android pairing errors clear the field and leave the terminal locked', async () => {
  for (const [pairStatus, hint] of [[403, /incorrect/i], [410, /new code/i], [409, /already paired/i]]) {
    const p = await page({ direct: true, hash: '', pairStatus });
    assert.equal(p.elements.pairing?.open, true);
    await p.pair();
    assert.equal(p.elements.pairing.open, true);
    assert.equal(p.elements.pin.value, '');
    assert.match(p.elements['pair-error'].textContent, hint);
    assert.equal(p.elements.keys.disabled, true);
    assert.equal(p.storage.size, 0);
    assert.deepEqual(p.requests.map(r => r.path), ['/pair']);
  }
});

test('Android resumes from tab storage and prompts again if access expires', async () => {
  const p = await page({ direct: true, hash: '', stored: 'old', status: 401 });
  assert.equal(p.requests[0].headers.Authorization, 'Bearer old');
  assert.equal(p.storage.size, 0);
  assert.equal(p.elements.keys.disabled, true);
  assert.equal(p.elements.pairing?.open, true);
  assert.match(p.elements['pair-error'].textContent, /expired/i);
});

test('launch removes the fragment and uses one authenticated tab for all requests', async () => {
  const p = await page();
  assert.equal(p.url, '/');
  assert.deepEqual([...p.storage.values()], ['local-test']);
  assert.deepEqual(p.requests.map(r => r.path), ['/stream', '/resize']);
  assert.equal(p.requests[1].body, '90,26');
  p.term.input('ქ');
  await tick();
  await p.elements.stop.onclick();
  assert.equal(p.requests.at(-1).path, '/stop');
  assert.equal(p.storage.size, 0);
  for (const r of p.requests) {
    assert.equal(r.method, 'POST');
    assert.equal(r.headers.Authorization, 'Bearer local-test');
    assert.equal(r.headers['X-Client-Id'], 'one-tab');
  }
});

test('bounded UTF-8 input is serialized, including control keys', async () => {
  const gate = Promise.withResolvers();
  const p = await page({ input: () => gate.promise });
  const text = 'გამარჯობა'.repeat(1000);
  p.term.input(text);
  p.elements.keys.onclick({ target: { dataset: { key: 'interrupt' } } });
  await tick();
  assert.equal(p.inputs().length, 1);
  gate.resolve(new Response(null, { status: 204 }));
  await tick();
  assert.ok(p.inputs().every(body => body.length && body.length <= 16384));
  assert.equal(Buffer.concat(p.inputs()).toString(), text + '\x03');
});

test('failed input cancels queued keystrokes and reconnect does not repeat them', async () => {
  const p = await page({ input: () => new Response(null, { status: 409 }) });
  p.term.input('x');
  p.term.input('\r');
  await tick();
  assert.equal(p.elements.keys.disabled, true);
  assert.equal(p.elements.stop.disabled, true);
  p.elements.reconnect.onclick();
  await tick();
  assert.equal(p.elements.keys.disabled, false);
  assert.equal(p.inputs().length, 1);
});

test('missing or rejected launch token leaves the terminal locked', async () => {
  for (const options of [{ hash: '' }, { status: 401 }, { status: 403 }]) {
    const p = await page(options);
    assert.equal(p.elements.keys.disabled, true);
    assert.equal(p.elements.stop.disabled, true);
    assert.equal(p.storage.size, 0);
    assert.equal(p.requests.length, options.hash === '' ? 0 : 1);
  }
});

test('history is silent and split Georgian UTF-8 reaches the real parser', async () => {
  const p = await page({ replay: '\x1b[6n' });
  const bytes = Buffer.from('ა');
  p.stream.enqueue(bytes.subarray(0, 1));
  p.stream.enqueue(bytes.subarray(1));
  for (let i = 0; i < 20 && !p.term.buffer.active.getLine(0).translateToString(true); i++) {
    await new Promise(resolve => p.term.write('', resolve));
    await tick();
  }
  assert.equal(p.term.buffer.active.getLine(0).translateToString(true), 'ა');
  assert.deepEqual(p.inputs(), []);
});

test('stream closure requires reconnect before further terminal actions', async () => {
  const p = await page();
  p.stream.close();
  await tick();
  assert.equal(p.elements.keys.disabled, true);
  assert.equal(p.elements.stop.disabled, true);
  assert.equal(p.elements.reconnect.disabled, false);
});
