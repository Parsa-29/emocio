import {randomBytes, randomInt, timingSafeEqual} from 'node:crypto';
import {readFileSync} from 'node:fs';
import {createServer} from 'node:https';
import {pathToFileURL} from 'node:url';
import {assets, frame, resize} from './web-terminal.mjs';

const minute = 60_000;
const secret = () => randomBytes(32).toString('base64url');
function equal(a,b) {
  const x = Buffer.from(a ?? ''), y = Buffer.from(b);
  return x.length === y.length && timingSafeEqual(x,y);
}
function address(origin) {
  const url = new URL(origin);
  if (url.protocol !== 'https:' || url.origin !== origin) throw Error('Use a canonical HTTPS origin');
  return url;
}

// One operator, one Android connection, one paired browser. This server is a trusted endpoint.
export function createGateway({cert,key,origin,deviceOrigin=origin,now=()=>performance.now()}) {
  const webHost = address(origin).host, androidHost = address(deviceOrigin).host;
  const files = new Map();
  for (const [path,[file,type]] of assets) {
    let data = readFileSync(new URL(file,import.meta.url));
    if (path === '/') data = data.toString().replace('<html lang="en">',
      '<html lang="en" data-direct="true" data-remote="true">');
    files.set(path,{type,data});
  }
  const server = createServer({cert,key,minVersion:'TLSv1.2',requestTimeout:10000,headersTimeout:8000},
    (req,res)=>handle(req,res).catch(()=>res.destroy()));
  let enrollment = String(randomInt(1e12)).padStart(12,'0');
  let device, deviceKey, pin, browserKey, browser, client;
  let closed = false, attached = false, failures = 0;
  let lease = 0;
  let deadline = now()+5*minute, absolute = Infinity;
  let history = Buffer.from('Web terminal ready\r\n');
  const timer = setInterval(check,1000).unref();
  const heartbeat = setInterval(()=>{
    if (device && check()) send(frame(5,Buffer.of(0)));
  },8000).unref();
  server.once('close',()=>revoke());

  function revoke(expired=false) {
    if (closed) return;
    closed = true;
    clearInterval(timer);
    clearInterval(heartbeat);
    enrollment = deviceKey = pin = browserKey = client = undefined;
    history = Buffer.alloc(0);
    browser?.end();
    device?.end(frame(6,Buffer.of(expired ? 1 : 0)));
    device = browser = undefined;
    server.emit('revoked');
  }
  function check() {
    if (now() >= Math.min(deadline,absolute)) revoke(true);
    if (!closed && browser && now() >= lease) {
      const stale = browser;
      detach(stale);
      stale.destroy();
    }
    return !closed;
  }
  function detach(stream) {
    if (closed || browser !== stream) return;
    browser = client = undefined;
    deadline = now()+15*minute;
    send(frame(4,Buffer.of(0)));
  }
  function send(data) {
    if (!device || device.destroyed || device.writableLength > 262144) {
      revoke();
      return false;
    }
    device.write(data);
    return true;
  }
  // write(false) still accepts the packet. Delay the HTTP acknowledgement until drain.
  function acknowledge(stream,reply) {
    if (!stream.writableNeedDrain) return reply(204);
    const timeout = setTimeout(()=>{ finish(410); revoke(); },10000).unref();
    const drained = ()=>finish(204);
    const gone = ()=>finish(410);
    function finish(status) {
      clearTimeout(timeout);
      stream.off('close',gone);
      stream.off('drain',drained);
      reply(status);
    }
    stream.once('close',gone);
    stream.once('drain',drained);
  }
  function failed(reply) {
    if (++failures < 5) return reply(403);
    revoke(true);
    reply(410);
  }
  async function handle(req,res) {
    const {headers:h,url:path,method} = req;
    const admin = path.startsWith('/device/');
    function reply(status,body='',type='text/plain') {
      res.writeHead(status,{'Content-Type':type});
      res.end(body);
    }
    res.setHeader('Cache-Control','no-store');
    res.setHeader('Referrer-Policy','no-referrer');
    res.setHeader('X-Content-Type-Options','nosniff');
    res.setHeader('Cross-Origin-Resource-Policy','same-origin');
    res.setHeader('Content-Security-Policy',"default-src 'none'; script-src 'self'; connect-src 'self'; style-src 'self' 'unsafe-inline'; frame-ancestors 'none'; form-action 'none'; base-uri 'none'");
    if (h.host !== (admin ? androidHost : webHost)) return reply(403);
    if (method === 'GET' && files.has(path)) {
      const {type,data} = files.get(path);
      return reply(200,data,type);
    }
    if (method !== 'POST') return reply(404);
    const id = h['x-client-id'];
    if (admin ? h.origin !== undefined :
        h.origin !== origin || !/^[a-f0-9-]{36}$/.test(id)) return reply(403);
    if (!check()) return reply(410);
    if (h['transfer-encoding'] || Number(h['content-length']) > 16384) return reply(413);
    const chunks = [];
    for await (const chunk of req) chunks.push(chunk);
    const body = Buffer.concat(chunks);
    if (res.destroyed) return;
    if (!check()) return reply(410);
    const allowed = value => value && equal(h.authorization,'Bearer '+value);
    if (path === '/device/open') {
      if (device) return reply(409);
      if (!allowed(enrollment)) return failed(reply);
      if (!/^\d{10}$/.test(body.toString())) return reply(400);
      enrollment = undefined;
      failures = 0;
      pin = body.toString();
      deviceKey = secret();
      deadline = now()+2*minute;
      absolute = now()+8*60*minute;
      device = res;
      res.once('close',()=>revoke());
      res.writeHead(200,{'Content-Type':'application/octet-stream','X-Device-Token':deviceKey});
      return res.flushHeaders();
    }
    if (admin) {
      if (!allowed(deviceKey)) return reply(403);
      if (path === '/device/close') {
        reply(204);
        return revoke();
      }
      if (path !== '/device/output') return reply(404);
      if (!attached) return reply(409);
      history = Buffer.concat([history,body]).subarray(-131072);
      if (!browser) return reply(204);
      if (browser.writableLength > 262144) {
        revoke();
        return reply(410);
      }
      browser.write(body);
      return acknowledge(browser,reply);
    }
    if (path === '/pair') {
      if (!device) return reply(503);
      if (browserKey) return reply(409);
      if (!equal(body,pin)) return failed(reply);
      pin = undefined;
      if (!send(frame(7,Buffer.of(1)))) return reply(410);
      browserKey = secret();
      deadline = now()+15*minute;
      return reply(200,browserKey);
    }
    if (!allowed(browserKey)) return reply(403);
    if (path === '/stream') {
      if (browser) return reply(409);
      if (!send(frame(4,Buffer.of(1)))) return reply(410);
      attached = true;
      deadline = Infinity;
      browser = res;
      client = id;
      lease = now()+90000;
      res.once('close',()=>detach(res));
      res.writeHead(200,{'Content-Type':'application/octet-stream','X-Replay-Bytes':history.length});
      res.write(history);
      return;
    }
    if (browser && client !== id) return reply(409);
    if (path === '/stop') {
      reply(204);
      return revoke();
    }
    if (!browser || browser.destroyed) return reply(409);
    lease = now()+90000;
    if (path === '/alive') return reply(204);
    const packet = path === '/resize' ? resize(body) :
      path === '/input' && body.length ? frame(1,body) : null;
    if (!packet) return reply(400);
    if (!send(packet)) return reply(410);
    acknowledge(device,reply);
  }
  return {server,enrollment,revoke};
}

if (process.argv[1] && import.meta.url === pathToFileURL(process.argv[1]).href) {
  const [origin,chain,privateKey,bind='127.0.0.1'] = process.argv.slice(2);
  if (!process.stdout.isTTY || !privateKey) throw Error(
    'Interactive use only. Supply HTTPS origin, fullchain PEM, private key PEM and optional listen IP.');
  const {server,enrollment,revoke} = createGateway({
    origin,cert:readFileSync(chain),key:readFileSync(privateKey)
  });
  server.once('revoked',()=>server.close());
  process.once('SIGINT',()=>revoke());
  server.listen(Number(address(origin).port || 443),bind,()=>{
    console.log('Trusted gateway at %s. Enter on Android within 5 minutes: %s',origin,enrollment);
  });
}
