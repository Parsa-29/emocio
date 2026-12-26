import {spawn,execFileSync} from 'node:child_process';
import {randomBytes} from 'node:crypto';
import {once} from 'node:events';
import {mkdirSync,readFileSync,unlinkSync,writeFileSync} from 'node:fs';
import {createServer} from 'node:http';
import {fileURLToPath,pathToFileURL} from 'node:url';

const loopback = '127.0.0.1';
const limit = 16384;
export const assets = new Map([
  ['/', ['web/index.html','text/html; charset=utf-8']],
  ['/style.css',['web/style.css','text/css']],
  ['/client.js',['web/client.js','text/javascript']],
  ...['xterm.js','xterm.css','addon-fit.js'].map(name =>
    ['/'+name,['../app/src/main/assets/term/'+name,name.endsWith('.css')?'text/css':'text/javascript']])
]);

export function checkTarget(reply) {
  if (reply.trim().split(/\r?\n/)[0] !== 'Emocio_API_36') throw Error('Wrong emulator');
}

export function frame(kind, bytes) {
  const header = Buffer.alloc(5);
  header[0] = kind;
  header.writeUInt32BE(bytes.length,1);
  return Buffer.concat([header,bytes]);
}

export function decodeOutput(emit) {
  let pending = Buffer.alloc(0);
  return chunk => {
    pending = Buffer.concat([pending,chunk]);
    while (pending.length >= 5) {
      const count = pending.readUInt32BE(1);
      if (pending[0] !== 3 || !count || count > limit) throw Error('Invalid Android frame');
      if (pending.length < count+5) break;
      emit(pending.subarray(5,count+5));
      pending = pending.subarray(5+count);
    }
  };
}

export function resize(bytes) {
  if (!/^\d{1,4},\d{1,4}$/.test(bytes.toString())) return null;
  const [cols,rows] = bytes.toString().split(',').map(Number);
  if (Math.min(cols,rows)<1 || Math.max(cols,rows)>1000) return null;
  const size = Buffer.alloc(4);
  size.writeUInt16BE(cols);
  size.writeUInt16BE(rows,2);
  return frame(2,size);
}

// One authenticated tab controls the PTY. Never replay input on a failed POST.
export function createRelay({stdout,stdin}, secret) {
  let current, revoked = false;
  const history = [];
  let length = 0;
  const server = createServer({requestTimeout:10000,headersTimeout:8000},(req,res) => {
    handle(req,res).catch(() => res.destroy());
  });
  function revoke() {
    if (revoked) return;
    revoked = true;
    history.length = 0;
    current?.res.end();
    server.emit('revoke');
  }
  const receive = decodeOutput(bytes => {
    history.push(bytes);
    length += bytes.length;
    while (length > 128*1024) length -= history.shift().length;
    if (current) {
      current.res.write(bytes);
      if (current.res.writableLength > 256*1024) current.res.destroy();
    }
  });
  stdout.on('data',chunk => {
    if (revoked) return;
    try { receive(chunk); } catch { revoke(); }
  });
  stdout.once('end',revoke);
  stdout.once('error',revoke);
  stdin.once('error',revoke);

  async function handle(req,res) {
    const end = code => {res.writeHead(code); res.end()};
    const host = loopback+':'+server.address().port;
    res.setHeader('Cache-Control','no-store');
    res.setHeader('Referrer-Policy','no-referrer');
    res.setHeader('X-Content-Type-Options','nosniff');
    res.setHeader('Cross-Origin-Resource-Policy','same-origin');
    res.setHeader('Content-Security-Policy',"default-src 'none'; script-src 'self'; connect-src 'self'; style-src 'self' 'unsafe-inline'; frame-ancestors 'none'; base-uri 'none'; form-action 'none'");
    if (req.headers.host !== host) return end(403);
    if (req.method === 'GET' && assets.has(req.url)) {
      const [path,type] = assets.get(req.url);
      const contents = readFileSync(new URL(path,import.meta.url));
      res.writeHead(200,{'Content-Type':type});
      return res.end(contents);
    }
    if (req.method !== 'POST' || !['/stream','/input','/resize','/stop'].includes(req.url)) return end(404);
    const id = req.headers['x-client-id'];
    if (revoked || req.headers.origin !== 'http://'+host ||
        req.headers.authorization !== 'Bearer '+secret || !/^[a-f0-9-]{36}$/i.test(id)) return end(403);
    if (+req.headers['content-length']>limit) return end(413);
    let count = 0;
    const chunks = [];
    for await (const chunk of req) {
      count += chunk.length;
      if (count > limit) return end(413);
      chunks.push(chunk);
    }
    if (revoked) return end(403);
    if (req.url === '/stream') {
      if (current) return end(409);
      current = {res,id};
      res.on('close',() => {
        if (current?.res === res) {
          current = null;
          server.emit('detached');
        }
      });
      res.writeHead(200,{'Content-Type':'application/octet-stream','X-Replay-Bytes':length});
      res.flushHeaders();
      if (length) res.write(Buffer.concat(history,length));
      server.emit('attached');
      return;
    }
    if (current?.id !== id) return end(409);
    if (req.url === '/stop') {end(204); revoke(); return;}
    const bytes = Buffer.concat(chunks);
    const data = req.url === '/resize' ? resize(bytes) : count && frame(1,bytes);
    if (!data) return end(400);
    if (stdin.writableNeedDrain || stdin.destroyed) return end(503);
    stdin.write(data,error => end(error ? 503 : 204));
  }
  return server;
}

async function main() {
  const args = ['-s','emulator-5580'];
  checkTarget(execFileSync('adb',[...args,'emu','avd','name'],{encoding:'utf8',timeout:6000}));
  const pipe = spawn('adb',[...args,'shell','-T','run-as','dev.emocio','toybox','nc','-U','files/web.sock'],
    {stdio:['pipe','pipe','ignore']});
  const secret = randomBytes(32).toString('base64url');
  const server = createRelay(pipe,secret);
  const folder = new URL('../build/web/',import.meta.url);
  const launch = new URL('connect-'+randomBytes(6).toString('hex')+'.html',folder);
  let idle, stopping = false;
  function stop() {
    if (stopping) return;
    stopping = true;
    clearTimeout(idle);
    pipe.kill();
    server.close();
    setTimeout(()=>server.closeAllConnections(),250).unref();
    console.log('Web Terminal disconnected.');
  }
  function expire() {
    if (stopping) return;
    clearTimeout(idle);
    idle = setTimeout(stop,120000);
  }
  server.on('attached',()=>clearTimeout(idle));
  server.on('detached',expire);
  server.once('revoke',stop);
  pipe.once('exit',stop);
  process.once('SIGINT',stop);
  process.once('SIGTERM',stop);
  expire();
  try {
    const timeout = setTimeout(stop,10000);
    const [first] = await Promise.race([once(pipe.stdout,'data'),once(pipe,'exit').then(()=>[])]);
    clearTimeout(timeout);
    if (!first || stopping) throw Error('Start Linux terminal and enable Web Terminal in Emocio.');
    server.listen(0,loopback);
    await once(server,'listening');
    const origin = 'http://'+loopback+':'+server.address().port;
    mkdirSync(folder,{recursive:true});
    writeFileSync(launch,'<!doctype html><meta name="referrer" content="no-referrer"><script>location.replace("'+
      origin+'/#'+secret+'")</script>',{mode:0o600,flag:'wx'});
    process.once('exit',()=>{try {unlinkSync(launch)} catch {}});
    console.log('Open locally:',fileURLToPath(launch));
    console.log('Ctrl+C to disconnect. Expires after two minutes without a browser.');
    if (process.platform === 'darwin' && !process.argv.includes('--no-open')) {
      execFileSync('open',[fileURLToPath(launch)]);
    }
  } catch (error) {
    stop();
    throw error;
  }
}

if (process.argv[1] && import.meta.url === pathToFileURL(process.argv[1]).href) {
  main().catch(error => {console.error(error.message); process.exitCode=1;});
}
