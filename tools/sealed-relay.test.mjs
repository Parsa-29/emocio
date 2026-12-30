import test from 'node:test';
import assert from 'node:assert/strict';
import {createHash,generateKeyPairSync,randomBytes,sign} from 'node:crypto';
import {request} from 'node:https';
import {request as proxyRequest} from 'node:http';
import {once} from 'node:events';
import {labTls} from './remote-lab.mjs';
import {createChannel,createSealedRelay} from './sealed-relay.mjs';

const tls = labTls();
const token = n=>randomBytes(n).toString('base64url');
const origin = 'https://127.0.0.1:19444';
const url = '127.0.0.1:19443';
const ticket = randomBytes(32);
const proof = createHash('sha256').update(ticket).digest();
async function lab(t) {
  let time=0;
  const {server,close}=createSealedRelay({...tls,now:()=>time});
  server.listen(0,'127.0.0.1');
  await once(server,'listening');
  t.after(()=>{close();server.closeAllConnections()});
  const id=token(16), client=token(16);
  let device, browser;
  async function post(path,body='',headers={},route=id) {
    const android=['open','auto','pulse','output','close'].includes(path);
    const auth=android?device:path==='nonce'?null:(path==='claim'?ticket.toString('base64url'):browser);
    const req=request({hostname:'127.0.0.1',port:server.address().port,ca:tls.cert,
      method:'POST',path:'/d/'+route+'/'+path,headers:{
        host:android?'10.0.2.2:19443':url,...android?{}:{origin,'x-client-id':client},
        ...auth?{authorization:'Bearer '+auth}:{},...headers}});
    const receive=once(req,'response');
    req.end(body);
    const [res]=await receive;
    if (res.statusCode===200 && ['auto','open'].includes(path)) {
      device=res.headers['x-device-token'];
      return res;
    }
    if(res.statusCode===200 && path==='stream')return res;
    const chunks=[];
    for await (const chunk of res)chunks.push(chunk);
    if (res.statusCode===200 && path==='nonce') return Buffer.concat(chunks).toString();
    if (res.statusCode===200 && path==='claim') browser=Buffer.concat(chunks).toString();
    return res.statusCode;
  }
  return {post,client,advance:n=>time+=n,server};
}
async function read(stream,size) {
  let chunk;
  while(!(chunk=stream.read(size))) {
    if(stream.readableEnded) throw Error('ended');
    await once(stream,'readable');
  }
  return chunk;
}
async function packet(stream,kind,expected) {
  const header=await read(stream,5);
  assert.equal(header[0],kind);
  assert.equal(header.readUInt32BE(1),expected.length);
  assert.deepEqual(await read(stream,expected.length),expected);
}

test('one-time claim, origin, device and tab isolation, opaque forwarding and revocation',async t=>{
  const {post,client}=await lab(t);
  const android=await post('open',proof);
  assert.equal(android.statusCode,200);
  assert.equal(await post('open',proof),409);
  assert.equal(await post('claim','',{origin:'https://elsewhere.test'}),403);
  assert.equal(await post('claim','',{authorization:'Bearer '+token(32)}),403);
  assert.equal(await post('claim','',{},token(16)),410);
  assert.equal(await post('claim'),200);
  assert.equal(await post('claim'),409);
  assert.equal(await post('stream','',{authorization:'Bearer '+token(32)}),403);
  const stream=await post('stream');
  const cid=Buffer.from(client,'base64url');
  await packet(android,4,cid);
  assert.equal(await post('stream'),409);
  const opaque=randomBytes(128);
  assert.equal(await post('send',opaque,{'x-client-id':token(16)}),409);
  assert.equal(await post('send','plaintext'),400);
  assert.equal(await post('send',Buffer.alloc(16414)),413);
  assert.equal(await post('send',opaque),204);
  await packet(android,8,opaque);
  const output=Buffer.concat([cid,opaque]);
  assert.equal(await post('output',output,{authorization:'Bearer '+token(32)}),403);
  assert.equal(await post('output',output),204);
  await packet(stream,8,opaque);
  stream.destroy();
  await packet(android,4,Buffer.of(0));
  const changed=token(16);
  const next=await post('stream','',{'x-client-id':changed});
  await packet(android,4,Buffer.from(changed,'base64url'));
  assert.equal(await post('output',output),204);
  const fresh=randomBytes(32);
  assert.equal(await post('output',Buffer.concat([Buffer.from(changed,'base64url'),fresh])),204);
  await packet(next,8,fresh);
  assert.equal(await post('stop'),409);
  assert.equal(await post('stop','',{'x-client-id':changed}),204);
  await packet(android,6,Buffer.of(0));
  assert.equal(await post('stream'),410);
  assert.equal((await post('open',createHash('sha256').update(randomBytes(32)).digest())).statusCode,200);
  assert.equal(await post('claim'),403);
  assert.equal(await post('stream'),403);
});
test('pair expiry, tab lease and detached deadline',async t=>{
  const {post,advance,server}=await lab(t);
  // Lab browser streams have no relay heartbeat. Rely on the authenticated lease.
  assert.equal(server.timeout,0);
  await post('open',proof);
  advance(120000);
  assert.equal(await post('claim'),410);
  await post('open',proof);
  assert.equal(await post('claim'),200);
  const s=await post('stream');
  s.on('error',()=>{});
  advance(80000);
  assert.equal(await post('alive'),204);
  advance(91000);
  assert.equal(await post('alive'),409);
  advance(900000);
  assert.equal(await post('stream'),410);
});
test('Android close and hard deadline invalidate active browser',async t=>{
  const {post,advance}=await lab(t);
  for(const stop of [true,false]) {
    await post('open',proof);
    await post('claim');
    const web=await post('stream');
    const ended=once(web,'end');
    web.resume();
    if(stop) assert.equal(await post('close'),204);
    else advance(8*3600000);
    assert.equal(await post('alive'),410);
    await ended;
  }
});

function offer(count=1) {
  const nonce=randomBytes(32);
  const tickets=Array.from({length:count},()=>randomBytes(32));
  const proofs=tickets.map(value=>createHash('sha256').update(value).digest());
  return {
    body:Buffer.concat([proof,nonce,...proofs]),
    auto:Buffer.concat([nonce,...proofs]),
    nonce:nonce.toString('base64url'),
    claim:index=>({authorization:'Bearer '+tickets[index-1].toString('base64url')}),
  };
}

test('lab validates offer, origin and client before releasing a live nonce',async t=>{
  const {post,advance}=await lab(t);
  for (const length of [0,31,33,64,95,97,223]) assert.equal(await post('open',randomBytes(length)),400);
  assert.equal(await post('open',offer(6).body),413);
  assert.equal(await post('open',Buffer.concat([proof,randomBytes(32),proof])),400);
  assert.equal(await post('nonce'),410);
  const first=offer();
  assert.equal((await post('open',first.body)).statusCode,200);
  assert.equal(await post('nonce','',{origin:'https://elsewhere.test'}),403);
  assert.equal(await post('nonce','',{'x-client-id':'invalid'}),403);
  assert.equal(await post('nonce','',{},token(16)),410);
  assert.equal(await post('nonce','x'),413);
  assert.equal(await post('nonce'),first.nonce);
  advance(120000);
  assert.equal(await post('nonce'),410);
  assert.equal(await post('claim','',first.claim(1)),410);
  const next=offer();
  await post('open',next.body);
  assert.equal(await post('nonce'),next.nonce);
  assert.equal(await post('claim','',first.claim(1)),403);
  assert.equal(await post('claim','',next.claim(1)),200);
});

test('trusted claim consumes the full offer, pins the slot across reconnects and ends on Android close',async t=>{
  const {post,client}=await lab(t);
  const trusted=offer(5);
  const android=await post('open',trusted.body);
  assert.equal(android.statusCode,200);
  assert.equal(await post('claim','',trusted.claim(5)),200);
  assert.equal(await post('nonce'),410);
  assert.equal(await post('claim','',trusted.claim(1)),409);
  assert.equal(await post('claim'),409);
  const stream=await post('stream');
  const cid=Buffer.from(client,'base64url');
  await packet(android,4,Buffer.concat([cid,Buffer.of(5)]));
  const opaque=randomBytes(32);
  assert.equal(await post('output',Buffer.concat([cid,opaque])),204);
  await packet(stream,8,opaque);
  assert.equal(await post('detach'),204);
  await packet(android,4,Buffer.of(0));
  const changed=token(16);
  const next=await post('stream','',{'x-client-id':changed});
  await packet(android,4,Buffer.concat([Buffer.from(changed,'base64url'),Buffer.of(5)]));
  const ended=once(next,'end');
  next.resume();
  assert.equal(await post('close'),204);
  await ended;
  assert.equal(await post('stream'),410);
  await post('open',offer().body);
  assert.equal(await post('stream'),403);
  assert.equal(await post('claim','',trusted.claim(5)),403);
});

test('QR claim still uses a 16-byte client frame and invalidates trusted claims',async t=>{
  const {post,client}=await lab(t);
  await post('open',proof);
  assert.equal(await post('nonce'),410);
  await post('close');
  const trusted=offer();
  const android=await post('open',trusted.body);
  assert.equal(await post('claim'),200);
  assert.equal(await post('claim','',trusted.claim(1)),409);
  assert.equal(await post('nonce'),410);
  await post('stream');
  await packet(android,4,Buffer.from(client,'base64url'));
});

test('lab auto accepts only trusted slots and requires Android pulses',async t=>{
  const {post,advance}=await lab(t);
  for (const length of [0,31,32,63,65,191]) assert.equal(await post('auto',randomBytes(length)),400);
  assert.equal(await post('auto',offer(6).auto),413);
  assert.equal(await post('auto',Buffer.concat([randomBytes(32),proof,proof])),400);
  const trusted=offer();
  assert.equal(await post('auto',trusted.auto,{origin}),403);
  assert.equal(await post('auto',trusted.auto,{host:url}),403);
  await post('open',proof);
  assert.equal(await post('pulse'),404);
  await post('close');
  const android=await post('auto',trusted.auto);
  assert.equal(android.statusCode,200);
  assert.equal(await post('open',proof),409);
  assert.equal(await post('pulse','',{origin}),403);
  assert.equal(await post('pulse','x'),413);
  assert.equal(await post('pulse','',{authorization:'Bearer '+token(32)}),403);
  for (let i=0;i<4;i++) {
    advance(40000);
    assert.equal(await post('pulse'),204);
  }
  assert.equal(await post('nonce'),trusted.nonce);
  assert.equal(await post('claim'),403);
  advance(50000);
  assert.equal(await post('pulse'),410);
  await packet(android,6,Buffer.of(1));
  assert.equal(await post('nonce'),410);
  assert.equal((await post('auto',offer().auto)).statusCode,200);
  assert.equal(await post('pulse','',{authorization:'Bearer '+android.headers['x-device-token']}),403);
  assert.equal(await post('claim','',trusted.claim(1)),403);
});

test('auto pulses never extend the 8-hour lifetime or 15-minute detached window',async t=>{
  const {post,advance}=await lab(t);
  for (const detached of [false,true]) {
    const trusted=offer();
    const android=await post('auto',trusted.auto);
    assert.equal(android.statusCode,200);
    if (detached) {
      assert.equal(await post('claim','',trusted.claim(1)),200);
      await post('stream');
      assert.equal(await post('detach'),204);
    }
    const deadline=detached?900000:8*3600000;
    for (let elapsed=45000; elapsed<deadline; elapsed+=45000) {
      advance(45000);
      assert.equal(await post('pulse'),204);
    }
    advance(44999);
    assert.equal(await post('pulse'),204);
    if (!detached) assert.equal(await post('nonce'),trusted.nonce);
    advance(1);
    assert.equal(await post('pulse'),410);
    assert.equal(await post('stream'),410);
    android.resume();
  }
});

test('auto retires a claim lost before the first stream',async t=>{
  const {post,advance}=await lab(t);
  const trusted=offer();
  const android=await post('auto',trusted.auto);
  assert.equal(await post('claim','',trusted.claim(1)),200);
  advance(30000);
  assert.equal(await post('pulse'),204);
  advance(30000);
  assert.equal(await post('stream'),410);
  await packet(android,6,Buffer.of(1));
  assert.equal((await post('auto',offer().auto)).statusCode,200);
});

test('auto pins trusted slots 1 and 5 and forwards explicit stop to both streams',async t=>{
  const {post,client}=await lab(t);
  for (const [slot,op] of [[1,'close'],[5,'stop']]) {
    const trusted=offer(slot);
    const android=await post('auto',trusted.auto);
    assert.equal(android.statusCode,200);
    assert.equal(await post('claim','',trusted.claim(slot)),200);
    const web=await post('stream');
    await packet(android,4,Buffer.concat([Buffer.from(client,'base64url'),Buffer.of(slot)]));
    const status=post(op);
    await packet(android,6,Buffer.of(0));
    if(op==='stop') {
      assert.equal(await post('pulse'),204);
      assert.equal(await post('output',Buffer.concat([Buffer.from(client,'base64url'),randomBytes(29)])),204);
      assert.equal(await post('send',randomBytes(29)),410);
      assert.equal(await post('close'),204);
    }
    assert.equal(await status,204);
    await packet(web,6,Buffer.of(0));
    assert.equal(await post('stream'),410);
  }
});

test('auto never confirms browser Stop if the device fails to acknowledge',async t=>{
  const {post,advance,client}=await lab(t);
  const trusted=offer();
  const android=await post('auto',trusted.auto);
  assert.equal(await post('claim','',trusted.claim(1)),200);
  const web=await post('stream');
  await packet(android,4,Buffer.concat([Buffer.from(client,'base64url'),Buffer.of(1)]));
  const result=post('stop');
  await packet(android,6,Buffer.of(0));
  advance(6000);
  assert.equal(await post('pulse'),410);
  assert.equal(await result,504);
  web.resume();
});

test('auto disconnect and pulse expiry allow browser retry without a stop frame',async t=>{
  const {post,advance}=await lab(t);
  for (const disconnect of [true,false]) {
    const trusted=offer();
    const android=await post('auto',trusted.auto);
    assert.equal(android.statusCode,200);
    assert.equal(await post('claim','',trusted.claim(1)),200);
    const web=await post('stream');
    if (disconnect) android.destroy();
    else {
      advance(50000);
      assert.equal(await post('alive'),410);
    }
    for await (const chunk of web) assert.fail('unexpected frame '+chunk[0]);
    assert.equal(await post('stream'),410);
  }
});

const relayHost='emocio-relay.example.invalid';
const webOrigin='https://emocio.example.invalid';
const keys=generateKeyPairSync('ec',{namedCurve:'prime256v1'});
const spki=key=>key.export({format:'der',type:'spki'}).toString('base64');
const publicKey=spki(keys.publicKey);

async function hostedRelay(t) {
  let time=0;
  const deviceId=token(16),client=token(16);
  const {server,close}=createSealedRelay({hosted:true,deviceId,publicKey,now:()=>time});
  server.listen(0,'127.0.0.1');
  await once(server,'listening');
  t.after(()=>{close();server.closeAllConnections()});
  async function send(op,body='',headers={},method='POST',id=deviceId) {
    const req=proxyRequest({hostname:'127.0.0.1',port:server.address().port,method,
      path:op==='healthz'?'/healthz':'/d/'+id+'/'+op,
      headers:{host:relayHost,'x-forwarded-proto':'https',...headers}});
    const receive=once(req,'response');
    if (Array.isArray(body)) {
      for(const part of body) req.write(part);
      req.end();
    } else req.end(body);
    const [res]=await receive;
    if (res.statusCode===200 && ['open','stream'].includes(op)) return res;
    const parts=[];
    for await (const chunk of res) parts.push(chunk);
    res.text=Buffer.concat(parts).toString();
    return res;
  }
  function signed(challenge,body=proof,key=keys.privateKey) {
    const message=['Emocio/open/v1',relayHost,deviceId,challenge,body.toString('base64url')].join('\n');
    return {'x-device-challenge':challenge,
      'x-device-signature':sign('sha256',Buffer.from(message),key).toString('base64url')};
  }
  return {send,signed,advance:delta=>time+=delta,client};
}

test('hosted mode requires one canonical device ID and one P-256 SPKI',()=>{
  const options={hosted:true,deviceId:token(16),publicKey};
  for(const invalid of [{deviceId:undefined},{deviceId:'bad'},{publicKey:undefined},
      {publicKey:publicKey+' '},{publicKey:spki(generateKeyPairSync('ec',{namedCurve:'secp384r1'}).publicKey)}]) {
    assert.throws(()=>createSealedRelay({...options,...invalid}));
  }
});

test('production channels reject the unsigned lab transport, and managed openings require a production channel',()=>{
  const options={deviceId:token(16),publicKey};
  for(const flags of [{hosted:false,production:true},{managed:true,hosted:false},{managed:true,production:false}])
    assert.throws(()=>createChannel({...options,...flags}));
});

test('hosted relay permits only the pinned route, HTTPS proxy and trusted UI',async t=>{
  const {send}=await hostedRelay(t);
  assert.equal((await send('nonce','',{origin:webOrigin})).statusCode,404);
  for(const op of ['auto','pulse']) assert.equal((await send(op)).statusCode,404);
  assert.equal((await send('open',offer().body)).statusCode,413);
  assert.equal((await send('healthz','',{host:'localhost','x-forwarded-proto':'http'},'GET')).statusCode,200);
  for(const headers of [{host:'localhost'}, {'x-forwarded-proto':'http'}, {'x-forwarded-proto':'https,http'},
      {origin:webOrigin}]) assert.equal((await send('challenge','',headers)).statusCode,403);
  assert.equal((await send('challenge','',{},'POST',token(16))).statusCode,403);
  assert.equal((await send('challenge','x')).statusCode,413);
  assert.equal((await send('claim','',{origin},'OPTIONS')).statusCode,403);
  const stale=token(16);
  assert.equal((await send('stream','',{origin:webOrigin},'OPTIONS',stale)).statusCode,204);
  const denied=await send('stream','',{origin:webOrigin},'POST',stale);
  assert.equal(denied.statusCode,403);
  assert.equal(denied.headers['access-control-allow-origin'],webOrigin);
  const preflight=await send('stream','',{origin:webOrigin},'OPTIONS');
  assert.equal(preflight.statusCode,204);
  assert.equal(preflight.headers['access-control-allow-origin'],webOrigin);
  assert.equal((await send('open',proof)).statusCode,403);
  assert.equal((await send('open',proof,{origin:webOrigin})).statusCode,403);
});

test('hosted signed opening binds the proof, expires in a minute and is single use',async t=>{
  const {send,signed,advance}=await hostedRelay(t);
  const challenge=async ()=>(await send('challenge')).text;
  const first=await challenge();
  assert.match(first,/^[\w-]{43}$/);
  const second=await challenge();
  assert.ok(first!==second);
  const otherKey=generateKeyPairSync('ec',{namedCurve:'prime256v1'}).privateKey;
  assert.equal((await send('open',proof,signed(first,proof,otherKey))).statusCode,403);
  assert.equal((await send('open',randomBytes(32),signed(second))).statusCode,403);
  const invalid=signed(await challenge());
  assert.equal((await send('open',proof,{...invalid,'x-device-signature':invalid['x-device-signature']+'='})).statusCode,403);
  assert.equal((await send('open',proof,invalid)).statusCode,403);
  const expired=signed(await challenge());
  advance(60000);
  assert.equal((await send('open',proof,expired)).statusCode,403);
  const signedHeaders=signed(await challenge());
  const device=await send('open',[proof.subarray(0,4),proof.subarray(4)],signedHeaders);
  assert.equal(device.statusCode,200);
  assert.equal((await send('close','',{authorization:'Bearer '+device.headers['x-device-token']})).statusCode,204);
  await packet(device,6,Buffer.of(0));
  assert.equal((await send('open',proof,signedHeaders)).statusCode,403);
});

test('hosted proxy bounds chunked bodies and forwards opaque frames with browser keepalives',
    {timeout:5000},async t=>{
  const {send,signed,client,advance}=await hostedRelay(t);
  const signedHeaders=signed((await send('challenge')).text);
  const device=await send('open',proof,signedHeaders);
  const browser={origin:webOrigin,'x-client-id':client,authorization:'Bearer '+ticket.toString('base64url')};
  const claim=await send('claim','',browser);
  assert.equal(claim.statusCode,200);
  browser.authorization='Bearer '+claim.text;
  const stream=await send('stream','',browser);
  assert.equal(stream.statusCode,200);
  for(const response of [device,stream]) {
    assert.match(response.headers['cache-control'],/no-transform/);
    assert.equal(response.headers['x-accel-buffering'],'no');
  }
  await packet(device,4,Buffer.from(client,'base64url'));
  const bytes=randomBytes(16413);
  assert.equal((await send('send',[bytes,Buffer.of(0)],browser)).statusCode,413);
  assert.equal((await send('send',[bytes],browser)).statusCode,204);
  await packet(device,8,bytes);
  advance(15000);
  assert.equal((await send('alive','',browser)).statusCode,204);
  await packet(stream,5,Buffer.of(0));
  const newer={...browser,'x-client-id':token(16)};
  assert.equal((await send('detach','',newer)).statusCode,409);
  assert.equal((await send('detach','',browser)).statusCode,204);
  await packet(device,4,Buffer.of(0));
  const next=await send('stream','',newer);
  assert.equal(next.statusCode,200);
  await packet(device,4,Buffer.from(newer['x-client-id'],'base64url'));
  assert.equal((await send('detach','',browser)).statusCode,409);
  assert.equal((await send('alive','',newer)).statusCode,204);
  browser['x-client-id']=newer['x-client-id'];
  assert.equal((await send('stop','',browser)).statusCode,204);
  await packet(device,6,Buffer.of(0));
});

test('hosted challenges are bounded and recover on expiry',async t=>{
  const {send,advance}=await hostedRelay(t);
  for(let i=0;i<64;i++) assert.equal((await send('challenge')).statusCode,200);
  assert.equal((await send('challenge')).statusCode,429);
  advance(60000);
  assert.equal((await send('challenge')).statusCode,200);
});
