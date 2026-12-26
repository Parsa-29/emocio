import test from 'node:test';
import assert from 'node:assert/strict';
import {request} from 'node:https';
import {once} from 'node:events';
import {randomUUID} from 'node:crypto';
import {createGateway} from './remote-gateway.mjs';
import {labTls} from './remote-lab.mjs';

const tls = labTls();
async function fixture(t) {
  let clock = 0;
  const origin = 'https://127.0.0.1';
  const {server,enrollment,revoke} = createGateway({...tls,origin,now:()=>clock});
  server.listen(0,'127.0.0.1');
  await once(server,'listening');
  t.after(()=>{revoke(); server.close();server.closeAllConnections()});
  const id = randomUUID();
  let browser = '', device = '';
  async function send(path,body='',headers={}) {
    const admin=path.startsWith('/device/');
    const req=request({
      hostname:'127.0.0.1',port:server.address().port,ca:tls.cert,method:path==='/'?'GET':'POST',
      path,headers:{host:'127.0.0.1',...admin?{}:{origin,'x-client-id':id},
        authorization:'Bearer '+(admin?device:browser), ...headers}
    });
    const receive=once(req,'response');
    req.end(body);
    const [res]=await receive;
    if (res.statusCode === 200 && ['/device/open','/stream'].includes(path)) {
      if (admin) device=res.headers['x-device-token'];
      return res;
    }
    const parts=[];
    for await (const part of res) parts.push(part);
    res.text=Buffer.concat(parts).toString();
    if (path==='/pair' && res.statusCode===200) browser=res.text;
    return res;
  }
  return {send,open:()=>send('/device/open','1234567890',{authorization:'Bearer '+enrollment}),
    pair:()=>send('/pair','1234567890'),advance:n=>clock+=n};
}
async function take(stream,n) {
  let bytes;
  while(!(bytes=stream.read(n))) {
    if(stream.readableEnded) throw Error('unexpected disconnect');
    await once(stream,'readable');
  }
  return bytes;
}
test('restrict enrollment, origin, tab ownership, commands and teardown',{timeout:7000},async t=>{
  const {send,open,pair}=await fixture(t);
  assert.equal((await send('/', '',{host:'127.0.0.1:9999'})).statusCode,403);
  assert.match((await send('/')).text,/data-remote="true"/);
  assert.equal((await pair()).statusCode,503);
  assert.equal((await send('/device/open','1234567890')).statusCode,403);
  const android=await open();
  assert.equal(android.statusCode,200);
  assert.notEqual((await open()).statusCode,200);
  assert.equal((await send('/device/output','private')).statusCode,409);
  assert.equal((await send('/pair','1234567890',{origin:'https://example.org'})).statusCode,403);
  assert.equal((await send('/pair','0000000000')).statusCode,403);
  assert.equal((await pair()).statusCode,200);
  assert.equal((await take(android,6)).toString('hex'),'070000000101');
  assert.equal((await pair()).statusCode,409);
  assert.equal((await send('/input','ls')).statusCode,409);
  const stream=await send('/stream');
  assert.equal(stream.statusCode,200);
  assert.equal((await take(android,6)).toString('hex'),'040000000101');
  assert.equal((await send('/stream')).statusCode,409);
  assert.equal((await send('/input','abc',{'x-client-id':randomUUID()})).statusCode,409);
  assert.equal((await send('/resize','0,10')).statusCode,400);
  assert.equal((await send('/input','x'.repeat(16385))).statusCode,413);
  assert.equal((await send('/resize','80,24')).statusCode,204);
  assert.equal((await take(android,9)).toString('hex'),'020000000400500018');
  assert.equal((await send('/input',Buffer.from([3]))).statusCode,204);
  assert.equal((await take(android,6)).toString('hex'),'010000000103');
  await take(stream,+stream.headers['x-replay-bytes']);
  assert.equal((await send('/device/output','abc')).statusCode,204);
  assert.equal((await take(stream,3)).toString(),'abc');
  stream.destroy();
  assert.equal((await take(android,6)).toString('hex'),'040000000100');
  const resumed=await send('/stream');
  assert.ok((await take(resumed,+resumed.headers['x-replay-bytes'])).toString().endsWith('abc'));
  await take(android,6);
  assert.equal((await send('/stop')).statusCode,204);
  assert.equal((await take(android,6)).toString('hex'),'060000000100');
  assert.equal((await send('/input','x')).statusCode,410);
});
test('five bad attempts close enrollment and browser pairing',async t=>{
  const {open,send,pair}=await fixture(t);
  await open();
  for(let i=0;i<4;i++) assert.equal((await send('/pair','1234567899')).statusCode,403);
  assert.equal((await send('/pair','1234567899')).statusCode,410);
  assert.equal((await pair()).statusCode,410);
});
for (const [name,elapsed] of [['pair',120000],['detach',900000],['absolute',28800000]]) {
  test(name+' deadline enforced on request',async t=>{
    const {open,send,pair,advance}=await fixture(t);
    await open();
    if(name!=='pair') await pair();
    if(name==='absolute') await send('/stream');
    advance(elapsed);
    assert.equal((await send('/stream')).statusCode,410);
  });
}
test('device stop invalidates existing browser',async t=>{
  const {open,send,pair}=await fixture(t);
  await open(); await pair(); await send('/stream');
  assert.equal((await send('/device/close')).statusCode,204);
  assert.equal((await send('/stream')).statusCode,410);
});

test('a vanished tab loses control without ending the Linux session',async t=>{
  const {open,send,pair,advance}=await fixture(t);
  await open();
  await pair();
  const first=await send('/stream');
  first.on('error',()=>{});
  advance(80000);
  assert.equal((await send('/alive')).statusCode,204);
  advance(80000);
  assert.equal((await send('/stream')).statusCode,409);
  assert.equal((await send('/stop','',{'x-client-id':randomUUID()})).statusCode,409);
  advance(11000);
  assert.equal((await send('/input','abc')).statusCode,409);
  assert.equal((await send('/stream')).statusCode,200);
  assert.equal((await send('/input','x'.repeat(16384))).statusCode,204);
});
test('enrollment is limited and expires',async t=>{
  const {open,send}=await fixture(t);
  for (let i=0;i<5;i++) await send('/device/open','1111111111');
  assert.equal((await open()).statusCode,410);
  const other=await fixture(t);
  other.advance(300000);
  assert.equal((await other.open()).statusCode,410);
});
test('device and browser credentials cannot be omitted and a lost Android connection ends access',async t=>{
  const {send,open,pair}=await fixture(t);
  const android=await open();
  await pair();
  const browser=await send('/stream');
  const invalid={authorization:'Bearer invalid'};
  assert.equal((await send('/device/output','x',invalid)).statusCode,403);
  assert.equal((await send('/device/close','',invalid)).statusCode,403);
  assert.equal((await send('/input','x',invalid)).statusCode,403);
  assert.equal((await send('/stop','',invalid)).statusCode,403);
  assert.equal((await send('/input','x',{origin:'https://example.org'})).statusCode,403);
  const closed=once(browser,'end');
  browser.resume();
  android.destroy();
  await closed;
  assert.equal((await send('/stream')).statusCode,410);
});
