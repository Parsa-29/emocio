import {createHash, createPublicKey, randomBytes, timingSafeEqual, verify} from 'node:crypto';
import {createServer as httpServer} from 'node:http';
import {createServer as httpsServer} from 'node:https';

const exampleHost = 'emocio-relay.example.invalid';
const minute = 60_000;
const pulseTimeout = 50_000;
const token = () => randomBytes(32).toString('base64url');
const maxAutoOffer = 32 * (1 + 5); // Nonce and up to five trusted proofs.
const maxManualOffer = 32 + maxAutoOffer; // Manual pairing also includes a QR proof.
const productionOrigin='https://app.emocio.dev';

// A revoked device has no channel. Return the same preflight as a live route
// so the trusted app can see the refusal and stop trying to reconnect.
export function browserCors(req,res,origin=productionOrigin) {
  if (req.headers.origin!==origin) return false;
  res.setHeader('Access-Control-Allow-Origin',origin);
  if (req.method==='OPTIONS') {
    res.setHeader('Access-Control-Allow-Methods','POST');
    res.setHeader('Access-Control-Allow-Headers','Authorization, X-Client-Id, Content-Type, Cache-Control');
  }
  return true;
}

function frame(kind, payload) {
  const data=Buffer.allocUnsafe(5+payload.length);
  data[0]=kind;
  data.writeUInt32BE(payload.length,1);
  payload.copy(data,5);
  return data;
}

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

function parseOffer(data,auto) {
  if (!auto && data.length===32) return {proofs:[data]};
  const offset=auto?0:32; // Auto offers omit the QR proof.
  if (data.length<offset+64 || data.length>offset+maxAutoOffer || data.length%32) return null;
  const proofs=auto?[]:[data.subarray(0,32)];
  for (let i=offset+32;i<data.length;i+=32) {
    const proof=data.subarray(i,i+32);
    if (proofs.some(value=>value.equals(proof))) return null;
    proofs.push(proof);
  }
  return {proofs,nonce:data.toString('base64url',offset,offset+32)};
}

export function registration(deviceId,publicKey,now,relayHost) {
  if (!decode(deviceId,16) || typeof publicKey!=='string') throw Error('Device ID and public key required');
  const key=createPublicKey({format:'der',type:'spki',key:Buffer.from(publicKey,'base64')});
  if (key.asymmetricKeyType!=='ec' || key.asymmetricKeyDetails.namedCurve!=='prime256v1' ||
      key.export({format:'der',type:'spki'}).toString('base64')!==publicKey)
    throw Error('Expected base64 DER P-256 public key');

  const issued=new Map();
  function expire() {
    const time=now();
    for (const [value,until] of issued) if (until<=time) issued.delete(value);
  }
  function issue() {
    expire();
    if (issued.size>=64) return null;
    const value=token();
    issued.set(value,now()+minute);
    return value;
  }
  function authorize(headers,proof,operation) {
    const value=headers['x-device-challenge'];
    const signature=headers['x-device-signature'];
    const until=issued.get(value);
    if (!issued.delete(value) || until<=now() || !signature || signature.length>96) return false;
    const bytes=Buffer.from(signature,'base64url');
    if (bytes.toString('base64url')!==signature) return false;
    const fields=operation ?
      ['Emocio/open/v2',relayHost,deviceId,value,operation,createHash('sha256').update(proof).digest('base64url')] :
      ['Emocio/open/v1',relayHost,deviceId,value,proof.toString('base64url')];
    const message=fields.join('\n');
    if (!verify('sha256',Buffer.from(message),key,bytes)) return false;
    issued.clear();
    return true;
  }
  return {issue,authorize,expire};
}

// Only the trusted TLS reverse proxy may reach the hosted HTTP listener.
// The relay has routing credentials, never terminal keys, JS or scrollback.
export function createSealedRelay({cert,key,hosted=false,deviceId,publicKey,now=()=>performance.now()}) {
  const channel=createChannel({hosted,deviceId,publicKey,now});
  const options={requestTimeout:10000,headersTimeout:8000,connectionsCheckingInterval:1000,maxHeaderSize:8192};
  const handler=(req,res)=>channel.handle(req,res).catch(()=>res.destroy());
  const server=hosted ? httpServer(options,handler) :
    httpsServer({...options,cert,key,minVersion:'TLSv1.2'},handler);
  server.maxConnections=32;
  if (hosted) server.setTimeout(45000);
  return {server,close(){channel.close();server.close()}};
}

// Each channel owns its challenge pool, timers, browser lease and Android stream.
export function createChannel({hosted=true,deviceId,publicKey,now=()=>performance.now(),production=false,managed=false}) {
  if (production && !hosted) throw Error('Production channels require device registration');
  if (managed && !production) throw Error('Managed openings require a production channel');
  const relayHost=production?'relay.emocio.dev':exampleHost;
  const origin=production?productionOrigin:
    hosted?'https://emocio.example.invalid':'https://127.0.0.1:19444';
  const auth=hosted ? registration(deviceId,publicKey,now,relayHost) : null;
  let current;
  const timer=setInterval(()=>{auth?.expire();check()},1000).unref();
  const heartbeat=setInterval(()=>{
    check();
    if(current) forward(current,current.android,5,Buffer.of(0));
  },8000).unref();

  function end(s,reason) {
    if (!s || s!==current) return;
    current=undefined;
    // An auto client retries lost connections, but an explicit stop ends both peers.
    const stop=reason==='stop' || reason==='revoked';
    const retry=s.auto ? !stop : reason==='expired';
    const finalFrame=frame(6,Buffer.of(retry?1:0));
    if (s.stopping) {
      s.stopping(reason==='stop' ? 204 : 504);
      s.android.end();
    } else s.android.end(finalFrame);
    s.browser?.end(s.auto && stop ? finalFrame : undefined);
    s.offer=s.device=s.token=s.client=undefined;
  }
  let closed=false;
  function close(reason) {
    closed=true;
    clearInterval(timer);
    clearInterval(heartbeat);
    end(current,reason);
  }
  function check() {
    const s=current;
    if (!s) return;
    if (now()>=Math.min(s.absolute,s.deadline,s.pulseDeadline)) return end(s,'expired');
    if (s.stopping) return;
    if (s.browser && now()>=s.lease) {
      const stale=s.browser;
      detach(s,stale);
      stale.destroy();
    } else if (hosted && s.browser && now()>=s.nextPing) {
      s.nextPing=now()+15000;
      forward(s,s.browser,5,Buffer.of(0));
    }
  }
  function detach(s,stream) {
    if (s!==current || s.stopping || s.browser!==stream) return;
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
    res.setHeader('Cache-Control','no-store, no-transform');
    if (hosted) res.setHeader('X-Accel-Buffering','no');
    res.setHeader('X-Content-Type-Options','nosniff');
    res.setHeader('Content-Security-Policy',"default-src 'none'; frame-ancestors 'none'");
    const reply=(code,data='')=>{
      res.writeHead(code,{'Content-Type':'text/plain'});
      res.end(data);
    };
    if (hosted && req.method==='GET' && req.url==='/healthz') return reply(200,'ok');
    if (hosted && (h.host!==relayHost || h['x-forwarded-proto']!=='https')) return reply(403);
    const parts=/^\/d\/([A-Za-z0-9_-]{22})\/(challenge|open|auto|pulse|output|close|nonce|claim|stream|send|alive|detach|stop)$/.exec(req.url);
    if (!parts || !decode(parts[1],16)) return reply(404);
    const [,id,op]=parts;
    if (!hosted && op==='challenge') return reply(404);
    if (hosted && !managed && ['nonce','auto','pulse'].includes(op)) return reply(404);
    if (['challenge','open','auto','pulse','output','close'].includes(op)) {
      if ((!hosted && h.host!=='10.0.2.2:19443') || h.origin!==undefined) return reply(403);
    } else {
      if ((!hosted && h.host!=='127.0.0.1:19443') || !browserCors(req,res,origin)) return reply(403);
      if (req.method==='OPTIONS') return reply(204);
    }
    if (hosted && id!==deviceId) return reply(403);
    if (req.method!=='POST') return reply(405);
    // Only a managed v2 signature can authorize a trusted or automatic hosted offer.
    const protocol=h['x-device-protocol'];
    const v2=managed && protocol==='2';
    if (hosted && !v2 && (op==='auto' || (op==='open' && protocol!==undefined))) return reply(403);
    const limit=op==='output'?16429:op==='send'?16413:op==='open'?(hosted && !v2?32:maxManualOffer):
      op==='auto'?maxAutoOffer:0;
    if ((!hosted && h['transfer-encoding']) || Number(h['content-length'])>limit) return reply(413);
    const before=current;
    // A proxy can translate HTTP/2 into chunked HTTP/1.1 without a declared length.
    const buffer=Buffer.allocUnsafe(limit);
    let length=0;
    for await(const chunk of req.iterator({destroyOnReturn:false})) {
      if (chunk.length>limit-length) {
        res.setHeader('Connection','close');
        return reply(413);
      }
      chunk.copy(buffer,length);
      length+=chunk.length;
    }
    if(res.destroyed) return;
    if(closed) return reply(403);
    const data=buffer.subarray(0,length);
    check();
    const s=current;
    if (op==='challenge') {
      if (s) return reply(409);
      const value=auth.issue();
      return value ? reply(200,value) : reply(429);
    }
    if (op==='open' || op==='auto') {
      if (s) return reply(409);
      const auto=op==='auto';
      const offer=parseOffer(data,auto);
      if (!offer) return reply(400);
      if (hosted && !auth.authorize(h,data,v2?op:undefined)) return reply(403);
      const start=now(), absolute=start+480*minute;
      const next=current={id,offer,auto,android:res,device:token(),absolute,
        deadline:auto?absolute:start+2*minute,pulseDeadline:auto?start+pulseTimeout:Infinity};
      res.once('close',()=>end(next));
      res.writeHead(200,{'X-Device-Token':next.device,'Content-Type':'application/octet-stream'});
      return res.flushHeaders();
    }
    if (!s || s!==before || id!==s.id) return reply(410);
    if (op==='output' || op==='close' || op==='pulse') {
      if (!matches(h.authorization,s.device)) return reply(403);
      if (op==='pulse') {
        if (!s.auto) return reply(404);
        s.pulseDeadline=now()+pulseTimeout;
        return reply(204);
      }
      if (op==='close') {
        end(s,'stop');
        return reply(204);
      }
      if (s.stopping) return reply(204);
      if (data.length<45) return reply(400);
      if (!s.browser || !data.subarray(0,16).equals(s.client)) return reply(204);
      return forward(s,s.browser,8,data.subarray(16),reply);
    }
    if (s.stopping) return reply(410);
    const client=decode(h['x-client-id'],16);
    if (!client) return reply(403);
    if (op==='nonce') return s.offer?.nonce ? reply(200,s.offer.nonce) : reply(410);
    if (op==='claim') {
      if (!s.offer) return reply(409);
      const ticket=decode(/^Bearer (\S+)$/.exec(h.authorization)?.[1],32);
      if (!ticket) return reply(403);
      const digest=createHash('sha256').update(ticket).digest();
      let slot=-1;
      for (const [index,proof] of s.offer.proofs.entries()) {
        if (timingSafeEqual(digest,proof)) slot=index;
      }
      if (slot<0) return reply(403);
      // The first accepted claim consumes every option and fixes the peer for all reattachments.
      s.slot=slot+(s.auto?1:0);
      s.offer=undefined;
      s.token=token();
      // A lost claim response must not consume the browser's entire retry window.
      s.deadline=now()+(s.auto ? minute : 15*minute);
      return reply(200,s.token);
    }
    if (!matches(h.authorization,s.token)) return reply(403);
    if (op==='stream') {
      if (s.browser) return reply(409);
      s.browser=res;
      if (hosted) s.nextPing=now()+15000;
      s.client=client;
      s.lease=now()+90000;
      s.deadline=Infinity;
      res.once('close',()=>detach(s,res));
      res.writeHead(200,{'Content-Type':'application/octet-stream'});
      res.flushHeaders();
      const attachment=s.slot ? Buffer.concat([client,Buffer.of(s.slot)]) : client;
      return forward(s,s.android,4,attachment);
    }
    if (s.browser && !client.equals(s.client)) return reply(409);
    if (op==='detach') {
      const stream=s.browser;
      if (stream) {
        detach(s,stream);
        stream.end();
      }
      return reply(204);
    }
    if (op==='stop') {
      if (s.auto) {
        // Block browser traffic immediately. Keep the device channel open until
        // Android acknowledges via /close so concurrent output cannot win the race.
        s.stopping=reply;
        s.deadline=now()+6000;
        return forward(s,s.android,6,Buffer.of(0));
      }
      end(s,'stop');
      return reply(204);
    }
    if (!s.browser || s.browser.destroyed) return reply(409);
    s.lease=now()+90000;
    if (op==='alive') return reply(204);
    if (data.length<29) return reply(400);
    forward(s,s.android,8,data,reply);
  }
  return {handle,close,get online(){return !!current}};
}
