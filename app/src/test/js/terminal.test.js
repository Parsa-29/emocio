// Run with node --test app/src/test/js/terminal.test.js
const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const { createHash } = require('node:crypto');
const vm = require('node:vm');
const asset = name => __dirname + '/../../main/assets/term/' + name;
const base64 = value => Buffer.from(value).toString('base64');

test('terminal assets are self-contained', () => {
  assert.ok(fs.existsSync(asset('index.html')), 'missing terminal page');
  const html = fs.readFileSync(asset('index.html'), 'utf8');
  assert.match(html, /default-src 'none'/);
  assert.doesNotMatch(html, /https?:|unsafe-eval|(?:src|href)=/);
  for (const name of ['xterm.js', 'addon-fit.js', 'terminal.js', 'xterm.css']) {
    assert.ok(html.includes('{{' + name + '}}'));
    assert.doesNotMatch(fs.readFileSync(asset(name), 'utf8'), /<\/(script|style)/i);
  }
});

test('vendored assets match verified npm releases', () => {
  // @xterm/xterm@6.0.0 and @xterm/addon-fit@0.11.0. Hashes of files extracted
  // after verifying the registry tarballs against dist.integrity (SHA-512).
  const hashes = {
    'xterm.js': '14903579ff54664cd72f8e8699e6961a6272c21863ec1c3b118cdc8af5d4a972',
    'xterm.css': '854a7c0fb70e8b1a083c16797ab827299fb18744f5ad34f227b48337e33293c6',
    'xterm-6.0.0.LICENSE': 'b569f629d00f2626a8100df2a1798210535621e42164dfd426a6fe5aac7b0ccd',
    'addon-fit.js': 'ba3ea256ce0620a0992a197d6c9baea64823fc93d8da07a9e366ca9943c18527',
    'addon-fit-0.11.0.LICENSE': 'e256f01188af527e4d06d21d06fbf785ae9c50d4b328bf03cbe0ba7f0aa4228f',
  };
  for (const [name, hash] of Object.entries(hashes)) {
    assert.equal(createHash('sha256').update(fs.readFileSync(asset(name))).digest('hex'), hash, name);
  }
});

function open() {
  assert.ok(fs.existsSync(asset('terminal.js')), 'missing terminal bridge');
  const { Terminal } = require(asset('xterm.js'));
  const events = {};
  const messages = [];
  let term;
  const context = {
    atob, btoa, TextDecoder, TextEncoder, Uint8Array,
    document: { getElementById: () => ({ addEventListener() {} }) },
    window: { addEventListener: (name, callback) => events[name] = callback },
    Terminal: class extends Terminal {
      open() { term = this; this._core.textarea = { addEventListener() {} }; }
      focus() {}
    },
    FitAddon: { FitAddon: class {
      activate() {}
      fit() { term.resize(48, 18); }
    }},
  };
  vm.runInNewContext(fs.readFileSync(asset('terminal.js'), 'utf8'), context);
  const port = { postMessage: message => messages.push(message) };
  events.message({ data: 'connect', ports: [port] });
  return {
    term, messages,
    send: data => port.onmessage({data}),
    flush: () => new Promise(resolve => term.write('', resolve)),
  };
}

test('terminal and page share a black canvas with an orange cursor and distinct ANSI colors', () => {
  const { theme } = open().term.options;
  assert.equal(theme.background, '#000000');
  assert.match(fs.readFileSync(asset('index.html'), 'utf8'), /background:\s*#000000;/);
  assert.equal(theme.foreground, '#fafafa');
  assert.equal(theme.cursor, '#ff820c');
  assert.equal(theme.cursorAccent, theme.background);
  assert.deepEqual(
    [theme.black, theme.red, theme.green, theme.yellow, theme.blue, theme.magenta, theme.cyan, theme.white],
    ['#26374b', '#ff887e', '#65f3ca', '#f2cf83', '#7bb8ff', '#d4a5ff', '#79deef', '#e6eef6']
  );
});

test('split UTF-8 survives, replay is silent, live cursor report is delivered', async () => {
  const { term, send, flush, messages } = open();
  const bytes = Buffer.from('ტ');
  send('R' + base64('\x1b[6n'));
  send('O' + base64(bytes.subarray(0, 1)));
  send('O' + base64(bytes.subarray(1)));
  send('O' + base64('\x1b[6n'));
  await flush();
  assert.equal(term.buffer.active.getLine(0).translateToString(true), 'ტ');
  assert.deepEqual(messages, ['S48,18', 'I' + base64('\x1b[1;2R')]);
});

test('soft keys and bracketed paste respect application mode', async () => {
  const { send, flush, messages } = open();
  send('O' + base64('\x1b[?1h\x1b[?2004h'));
  await flush();
  send('Kup');
  send('Kinterrupt');
  send('P' + base64('ხ'));
  assert.deepEqual(messages, ['S48,18', 'I' + base64('\x1bOA'), 'I' + base64('\x03'),
    'I' + base64('\x1b[200~ხ\x1b[201~')]);
});

test('Ctrl applies once and copy rejoins a soft-wrapped URL on demand', async () => {
  const { term, send, flush, messages } = open();
  const url = 'https://example.invalid/login/' + 'x'.repeat(100);
  send('O' + base64(url));
  await flush();
  assert.deepEqual(messages, ['S48,18']);
  send('T');
  send('Kctrl');
  term.input('l');
  term.input('l');
  assert.deepEqual(messages, ['S48,18', 'T' + base64(url), 'C1', 'C0',
    'I' + base64('\x0c'), 'I' + base64('l')]);
});

test('soft keys and paste during replay wait for the history', async () => {
  const { send, flush, messages } = open();
  send('R' + base64('\x1b[6n'));
  send('P' + base64('apk'));
  send('Kinterrupt');
  await flush();
  assert.deepEqual(messages, ['S48,18', 'I' + base64('apk'), 'I' + base64('\x03')]);
});
