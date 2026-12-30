'use strict';

// A single in-flight request per encrypted peer. Never use terminal output as an RPC response.
globalThis.workspacePanel = function ({ byId, send, encode, decode, credential }) {
  const open = byId('workspace-open'), panel = byId('workspace');
  const controls = byId('desk-controls'), message = byId('desk-message');
  const field = byId('desk-path'), editor = byId('desk-editor'), files = byId('desk-files');
  const output = byId('desk-result'), jobs = byId('desk-jobs'), picker = byId('desk-picker');
  const utf8 = new TextEncoder(), reader = new TextDecoder('utf-8',{fatal:true, ignoreBOM:true});
  const unique = () => encode(crypto.getRandomValues(new Uint8Array(16)));
  const unpack = text => text ? decode(text, Math.floor(text.length * 3 / 4)) : new Uint8Array();
  const hash = async bytes => Array.from(new Uint8Array(await crypto.subtle.digest('SHA-256', bytes)),
    n => n.toString(16).padStart(2, '0')).join('');
  let source, peer, pending, project, offset, opened, revision, busy = false;
  const fail = reason => { throw Error(reason); };
  const report = text => { message.textContent = text; };
  function clear() {
    field.value = editor.value = picker.value = '';
    source = opened = revision = null;
    project = '';
    offset = 0;
    files.textContent = output.textContent = jobs.textContent = byId('desk-project').textContent = '';
    report('');
  }
  function request(op, args = {}) {
    if (!peer || !panel.open || pending) fail('Reconnect to the workspace.');
    const id = unique();
    const bytes = utf8.encode(encode(utf8.encode(JSON.stringify({id,op,project,...args}))));
    if (bytes.length > 3072) fail('Request too large. Shorten the path or message.');
    return new Promise((resolve,reject) => {
      const timer = setTimeout(() => {
        pending = null;
        peer = null;
        open.hidden = true;
        reject(Error('Response timed out. Reload and check the result before retrying.'));
      },60000);
      pending = { id, finish(result) {
        clearTimeout(timer);
        pending = null;
        if (result?.ok === true) resolve(result.data);
        else reject(Error(result?.error || 'Check the current state before retrying.'));
      }};
      send(bytes);
    });
  }
  function receive(session, bytes) {
    if (session !== peer || !pending) return;
    try {
      const result = JSON.parse(reader.decode(unpack(reader.decode(bytes))));
      if (result.id !== pending.id) fail('Unexpected reply');
      pending.finish(result);
    } catch { pending?.finish(); }
  }
  function bind(session) {
    if (!session || peer !== session) {
      pending?.finish();
      if (panel.open) panel.close();
      clear();
      peer = session;
    }
    open.hidden = !session;
  }
  async function run(action) {
    if (busy || !peer || !panel.open) return;
    const session = peer;
    busy = controls.disabled = true;
    report('Waiting for Linux…');
    try {
      const text = await action();
      if (session === peer) report(text || 'Ready');
    } catch (error) {
      if (panel.open) report(error.message);
    } finally { busy = controls.disabled = false; }
  }
  function confirmChange(text) {
    if (!confirm(project + ' · ' + text)) fail('Cancelled');
  }
  const dirty = () => editor.value !== (opened?.original ?? '');
  function resetEditor() {
    if (dirty()) confirmChange('Discard your draft?');
    source = opened = null;
    field.value = editor.value = '';
  }
  function button(title, fn) {
    const item = document.createElement('button');
    item.textContent = title;
    item.onclick = () => run(fn);
    return item;
  }
  async function list(next = 0) {
    const result = await request('list',{offset:next});
    if (project && result.project !== project) {
      resetEditor();
      clear();
      fail('The active project changed. Refresh to continue.');
    }
    project = result.project;
    offset = next;
    byId('desk-project').textContent = project;
    byId('desk-prev').hidden = next === 0;
    byId('desk-next').hidden = !result.more;
    files.textContent = result.files.length ? '' : 'No eligible text files';
    for (const path of result.files) files.append(button(path,() => read(path)));
    return 'Choose a file or create one.';
  }
  async function read(path) {
    resetEditor();
    const bytes = new Uint8Array(262144);
    let received = 0, first;
    do {
      const row = await request('read',{path,offset:received});
      first ??= row;
      const block = unpack(row.content);
      if (first.sha !== row.sha || row.size > bytes.length || (!block.length && row.size)) fail('File changed during transfer.');
      bytes.set(block,received);
      received += block.length;
    } while (received < first.size);
    const data = bytes.subarray(0,received);
    const session = peer;
    if (received !== first.size || await hash(data) !== first.sha || session !== peer) fail('File changed. Reopen it.');
    editor.value = reader.decode(data);
    source = {bytes:data, original:editor.value};
    field.value = path;
    opened = {path,sha:first.sha,original:editor.value,bytes:data};
    return path + ' · ' + received + ' bytes';
  }
  async function save() {
    const path = field.value;
    if (!path || !project || credential.test(editor.value)) fail('Check the name and remove sensitive data.');
    let text = editor.value;
    if (source && source.original !== text) {
      const prior = reader.decode(source.bytes);
      if (/\r/.test(prior)) {
        if (!/[\r\n]/.test(prior.replaceAll('\r\n',''))) text = text.replaceAll('\n','\r\n');
        else confirmChange('Mixed line endings. Save using LF?');
      }
    }
    const bytes = source?.original === editor.value ? source.bytes : utf8.encode(text);
    if (bytes.length > 262144) fail('Maximum text size is 256 KiB.');
    const base = opened?.path === path ? opened.sha : '';
    confirmChange((base ? 'Replace ' : 'Create ') + path + ' with this text?');
    const transfer = unique();
    let result;
    for (let pos = 0; pos < Math.max(1,bytes.length); pos += 1280) {
      report('Sending ' + pos + ' of ' + bytes.length + ' bytes');
      result = await request('write',{path,base,content:encode(bytes.subarray(pos,pos+1280)),
        offset:pos,final:pos+1280>=bytes.length,transfer,confirm:true});
    }
    const session = peer;
    if (result.sha !== await hash(bytes) || session !== peer) fail('Reload to verify the file.');
    opened = {path,sha:result.sha,original:editor.value,bytes};
    source = opened;
    await list();
    return 'Saved ' + path;
  }
  async function git(op) {
    const args = {path:field.value};
    if (op === 'commit' || op === 'branch') {
      if (op === 'commit' && (dirty() || !args.path || opened?.path !== args.path)) fail('Open and save the file before committing.');
      if (op === 'commit') args.base = opened.sha;
      const key = op === 'commit' ? 'message' : 'name';
      args[key] = prompt(op === 'commit' ? 'Commit message for ' + args.path : 'New branch name');
      if (!args[key]) return 'Cancelled';
      confirmChange(op + ' ' + (op === 'commit' ? args.path + ' · ' : '') + args[key] + '?');
      args.confirm = true;
    }
    if (op === 'push') {
      if (!revision?.remote || !revision.head || !revision.branch) fail('Review Git status and configure a GitHub origin first.');
      const {remote,head,branch} = revision;
      confirmChange('Publish all commits up to ' + head + ' to ' + remote + ' on ' + branch + '?');
      Object.assign(args,{remote,head,branch,confirm:true});
    }
    revision = null;
    output.textContent = '';
    const result = await request(op,args);
    revision = result;
    output.textContent = [result.branch,result.head,result.remote,result.text || (op==='status'?'Clean working tree':'No changes')].filter(Boolean).join('\n');
    return 'Git · ' + op;
  }
  async function history() {
    const result = await request('jobs');
    jobs.textContent = result.health;
    for (const row of result.jobs) {
      const line = document.createElement('div');
      line.textContent = [row.kind,row.state,new Date(row.started*1000).toLocaleString(),row.code === null?'':'exit '+row.code].join(' · ');
      if (row.state === 'running') line.append(button('Stop',async () => {
        confirmChange('Stop ' + row.kind + '?');
        await request('stop',{job:row.id,confirm:true});
        return history();
      }));
      jobs.append(line);
    }
    return 'History refreshed';
  }
  function action(id, fn) { byId('desk-'+id).onclick = () => run(fn); }
  function showPanel(activity = false) {
    if (!peer || panel.open || busy) return;
    panel.showModal();
    run(async () => {
      const status = await list();
      if (!activity) return status;
      const result = await history();
      jobs.scrollIntoView?.({block:'nearest'});
      return result;
    });
  }
  open.onclick = () => showPanel();
  panel.oncancel = event => { event.preventDefault(); byId('desk-close').onclick(); };
  byId('desk-close').onclick = () => {
    if (busy || (dirty() && !confirm('Discard your unsaved text?'))) return;
    panel.close();
    clear();
  };
  action('refresh',()=>list());
  action('next',()=>list(offset+48));
  action('prev',()=>list(Math.max(0,offset-48)));
  action('new',resetEditor);
  action('save',save);
  action('download',() => {
    if (!opened || dirty() || field.value !== opened.path) fail('Open or save a file first.');
    const link = document.createElement('a');
    link.href = URL.createObjectURL(new Blob([opened.bytes],{type:'text/plain'}));
    link.download = opened.path.split('/').pop();
    link.click();
    setTimeout(()=>URL.revokeObjectURL(link.href),10000);
    return 'Download requested';
  });
  picker.onchange = () => run(async () => {
    const file = picker.files[0], session = peer;
    picker.value = '';
    if (!file || file.size > 262144) fail('Choose a text file up to 256 KiB.');
    const text = reader.decode(await file.arrayBuffer());
    if (session !== peer || text.includes('\0') || credential.test(text)) fail('File blocked.');
    resetEditor();
    field.value = file.name;
    editor.value = text;
    source = {bytes:utf8.encode(text),original:editor.value};
    return 'Review the text and choose Save to upload.';
  });
  for (const op of ['status','diff','branch','commit','push']) action(op,()=>git(op));
  action('history',history);
  for (const kind of ['claude','codex','check']) action(kind,async () => {
    confirmChange('Start ' + kind + (kind === 'check'?' offline check?':' remote supervisor using the account signed in on Linux?'));
    await request('start',{kind,confirm:true});
    return history();
  });
  return {bind,receive,showPanel};
};
