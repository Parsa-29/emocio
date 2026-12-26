import {createHash, randomBytes, timingSafeEqual} from 'node:crypto';
import {createServer} from 'node:https';
import {frame} from './web-terminal.mjs';

const origin = 'https://127.0.0.1:19444';
const minute = 60_000;
const token = () => randomBytes(32).toString('base64url');

function decode(text, length) {
  const bytes = Buffer.from(text ?? '', 'base64url');
  return bytes.length === length && bytes.toString('base64url') === text ? bytes : null;
}
function matches(header, expected) {
  if (!expected) return false;
  const value = Buffer.from(header ?? '');
  const wanted = Buffer.from('Bearer '+expected);
  return value.length === wanted.length && timingSafeEqual(value,wanted);
}

// Single-device lab. The relay has routing credentials, never terminal keys, JS or scrollback.
export function createSealedRelay({cert,key,now=()=>performance.now()}) {
  const server = createServer({cert,key,minVersion:'TLSv1.2',requestTimeout:10000,headersTimeout:8000},
    (req,res)=>handle(req,res).catch(()=>res.destroy()));
  server.maxConnections = 32;
  let current;
  const timer=setInterval(check,1000).unref();
  const heartbeat=setInterval(()=>{
    check();
    if(current) forward(current,current.android,5,Buffer.of(0));
  },8000).unref();

  function end(s,expired=false) {
    if (!s || s!==current) return;
    current=undefined;
    s.browser?.end();
    s.android.end(frame(6,Buffer.of(expired?1:0)));
    s.proof=s.device=s.token=s.client=undefined;
  }
  function close() {
    clearInterval(timer);
    clearInterval(heartbeat);
    end(current);
    server.close();
  }
  function check() {
    const s=current;
    if (!s) return;
    if (now()>=Math.min(s.absolute,s.deadline)) return end(s,true);
    if (s.browser && now()>=s.lease) {
      const stale=s.browser;
      detach(s,stale);
      stale.destroy();
    }
  }
  function detach(s,stream) {
    if (s!==current || s.browser!==stream) return;
    s.browser=s.client=undefined;
    s.deadline=now()+15*minute;
    forward(s,s.android,4,Buffer.of(0));
  }
  function forward(s,stream,kind,payload,reply) {
    if (stream.destroyed || stream.writableLength>262144) {
      end(s);
      return reply?.(410);
    }
    const ready=stream.write(frame(kind,payload));
    if (!reply) return;
    if (ready) return reply(204);
    const timeout=setTimeout(()=>{finish(410);end(s)},10000).unref();
    const drained=()=>finish(204);
    const lost=()=>finish(stream===s.android?410:204);
    function finish(code) {
      clearTimeout(timeout);
      stream.off('close',lost);
      stream.off('drain',drained);
      reply(code);
    }
    stream.once('close',lost);
    stream.once('drain',drained);
  }
  async function handle(req,res) {
    const h=req.headers;
    res.setHeader('Cache-Control','no-store');
    res.setHeader('X-Content-Type-Options','nosniff');
    res.setHeader('Content-Security-Policy',"default-src 'none'; frame-ancestors 'none'");
    const reply=(code,data='')=>{
      res.writeHead(code,{'Content-Type':'text/plain'});
      res.end(data);
    };
    const parts=/^\/d\/([A-Za-z0-9_-]{22})\/(open|output|close|claim|stream|send|alive|stop)$/.exec(req.url);
    if (!parts || !decode(parts[1],16)) return reply(404);
    const [,id,op]=parts;
    if (['open','output','close'].includes(op)) {
      if (h.host!=='10.0.2.2:19443' || h.origin!==undefined) return reply(403);
    } else {
      if (h.host!=='127.0.0.1:19443' || h.origin!==origin) return reply(403);
      res.setHeader('Access-Control-Allow-Origin',origin);
      if (req.method==='OPTIONS') {
        res.setHeader('Access-Control-Allow-Methods','POST');
        res.setHeader('Access-Control-Allow-Headers','Authorization, X-Client-Id, Content-Type, Cache-Control');
        return reply(204);
      }
    }
    if (req.method!=='POST') return reply(405);
    const limit=op==='output'?16429:op==='send'?16413:op==='open'?32:0;
    if (h['transfer-encoding'] || Number(h['content-length'])>limit) return reply(413);
    const before=current;
    const chunks=[];
    for await(const chunk of req) chunks.push(chunk);
    if(res.destroyed) return;
    const data=Buffer.concat(chunks);
    check();
    const s=current;
    if (op==='open') {
      if (s) return reply(409);
      if (data.length!==32) return reply(400);
      const next=current={id,proof:data,android:res,device:token(),deadline:now()+2*minute,absolute:now()+480*minute};
      res.once('close',()=>end(next));
      res.writeHead(200,{'X-Device-Token':next.device,'Content-Type':'application/octet-stream'});
      return res.flushHeaders();
    }
    if (!s || s!==before || id!==s.id) return reply(410);
    if (op==='output' || op==='close') {
      if (!matches(h.authorization,s.device)) return reply(403);
      if (op==='close') {
        reply(204);
        return end(s);
      }
      if (data.length<45) return reply(400);
      if (!s.browser || !data.subarray(0,16).equals(s.client)) return reply(204);
      return forward(s,s.browser,8,data.subarray(16),reply);
    }
    const client=decode(h['x-client-id'],16);
    if (!client) return reply(403);
    if (op==='claim') {
      if (!s.proof) return reply(409);
      const ticket=decode(/^Bearer (\S+)$/.exec(h.authorization)?.[1],32);
      if (!ticket || !timingSafeEqual(createHash('sha256').update(ticket).digest(),s.proof)) return reply(403);
      s.proof=undefined;
      s.token=token();
      s.deadline=now()+15*minute;
      return reply(200,s.token);
    }
    if (!matches(h.authorization,s.token)) return reply(403);
    if (op==='stream') {
      if (s.browser) return reply(409);
      s.browser=res;
      s.client=client;
      s.lease=now()+90000;
      s.deadline=Infinity;
      res.once('close',()=>detach(s,res));
      res.writeHead(200,{'Content-Type':'application/octet-stream'});
      res.flushHeaders();
      return forward(s,s.android,4,client);
    }
    if (s.browser && !client.equals(s.client)) return reply(409);
    if (op==='stop') {
      reply(204);
      return end(s);
    }
    if (!s.browser || s.browser.destroyed) return reply(409);
    s.lease=now()+90000;
    if (op==='alive') return reply(204);
    if (data.length<29) return reply(400);
    forward(s,s.android,8,data,reply);
  }
  return {server,close};
}
