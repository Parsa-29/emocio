'use strict';

// Only the native activity transfers a port. Guest bytes always go through
// xterm's streaming parser, never through the document or a script interpreter.
window.addEventListener('message', event => {
  if (event.data !== 'connect' || event.ports.length !== 1) return;
  const port = event.ports[0];
  const screen = document.getElementById('screen');
  const term = new Terminal({
    fontFamily: 'monospace', fontSize: 13, lineHeight: 1.15,
    cursorBlink: true, scrollback: 3000, logLevel: 'off',
    linkHandler: { activate() {} },
    theme: {
      background: '#000000', foreground: '#fafafa', cursor: '#ff820c',
      cursorAccent: '#000000', selectionBackground: '#414143',
      black: '#26374b', red: '#ff887e', green: '#65f3ca', yellow: '#f2cf83',
      blue: '#7bb8ff', magenta: '#d4a5ff', cyan: '#79deef', white: '#e6eef6',
    },
  });
  const fit = new FitAddon.FitAddon();
  term.loadAddon(fit);
  term.open(screen);
  const encoder = new TextEncoder();
  const decode = data => Uint8Array.from(atob(data), ch => ch.charCodeAt(0));
  function encode(text) {
    let binary = '';
    const bytes = encoder.encode(text);
    for (let offset = 0; offset < bytes.length; offset += 8192) {
      binary += String.fromCharCode(...bytes.subarray(offset, offset + 8192));
    }
    return btoa(binary);
  }

  let replay = false;
  const waiting = [];
  let ctrl = false;
  function setCtrl(active) {
    ctrl = active;
    port.postMessage(active ? 'C1' : 'C0');
  }
  term.onData(text => {
    if (replay) return;
    if (ctrl) {
      setCtrl(false);
      if (/^[a-z@[\]\\^_]$/i.test(text)) {
        text = String.fromCharCode(text.charCodeAt(0) & 31);
      }
    }
    port.postMessage('I' + encode(text));
  });
  term.onBinary(binary => {
    if (!replay) port.postMessage('I' + btoa(binary));
  });

  // A soft-wrapped URL must copy as a single line. Send text only on demand.
  function selectableText() {
    const buffer = term.buffer.active;
    let text = '';
    for (let i = Math.max(0, buffer.length - 500); i < buffer.length; ++i) {
      const line = buffer.getLine(i);
      if (!line.isWrapped && text) text += '\n';
      text += line.translateToString(true);
    }
    return text.trimEnd();
  }
  function key(name) {
    const arrows = { up: 'A', down: 'B', right: 'C', left: 'D' };
    const codes = { interrupt: '\x03', esc: '\x1b', tab: '\t', enter: '\r' };
    if (name === 'ctrl') setCtrl(!ctrl);
    else if (arrows[name]) term.input((term.modes.applicationCursorKeysMode ? '\x1bO' : '\x1b[') + arrows[name]);
    else if (codes[name]) term.input(codes[name]);
    term.focus();
  }
  port.onmessage = ({data}) => {
    if (replay && (data[0] === 'K' || data[0] === 'P')) {
      waiting.push(data);
      return;
    }
    const value = data.slice(1);
    switch (data[0]) {
      case 'R':
        // Never answer queries from a previous rendering of the same session.
        replay = true;
        screen.inert = true;
        term.write(decode(value), () => {
          replay = false;
          screen.inert = false;
          term.focus();
          for (const item of waiting.splice(0)) port.onmessage({data: item});
        });
        break;
      case 'O': term.write(decode(value)); break;
      case 'K': key(value); break;
      case 'P':
        if (ctrl) setCtrl(false);
        term.paste(new TextDecoder().decode(decode(value)));
        term.focus();
        break;
      case 'T': port.postMessage('T' + encode(selectableText())); break;
    }
  };

  // Android IMEs may produce editing intents without a key event.
  term.textarea.addEventListener('beforeinput', event => {
    if (event.isComposing) return;
    const keys = { insertLineBreak: '\r', insertParagraph: '\r', deleteContentBackward: '\x7f' };
    if (keys[event.inputType]) {
      event.preventDefault();
      term.input(keys[event.inputType]);
    }
  });
  let y;
  screen.addEventListener('touchstart', e => { y = e.touches[0].clientY; });
  screen.addEventListener('touchmove', e => {
    const lines = Math.trunc((y - e.touches[0].clientY) / 18);
    if (lines) {
      y -= lines * 18;
      term.scrollLines(lines);
    }
  });
  screen.addEventListener('click', () => term.focus());
  function resize() {
    fit.fit();
    port.postMessage('S' + term.cols + ',' + term.rows);
  }
  window.addEventListener('resize', resize);
  resize();
  term.focus();
}, {once: true});
