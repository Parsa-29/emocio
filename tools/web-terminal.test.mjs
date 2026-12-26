import {test} from 'node:test';
import assert from 'node:assert/strict';
import {PassThrough} from 'node:stream';
import {once} from 'node:events';
import {randomUUID} from 'node:crypto';
import {createRelay, frame, decodeOutput, checkTarget} from './web-terminal.mjs';

test('dedicated AVD only', () => {
  assert.doesNotThrow(() => checkTarget('Emocio_API_36\r\nOK\r\n'));
  for (const reply of ['Pixel\nOK', 'Emocio_API_360\nOK', '']) assert.throws(() => checkTarget(reply));
});

test('partial frames are reassembled, bad types and oversized lengths fail closed', () => {
  const chunks = [];
  const read = decodeOutput(b => chunks.push(b.toString()));
  const bytes = Buffer.concat(['ქართული','xyz'].map(s => frame(3,Buffer.from(s))));
  read(bytes.subarray(0,3)); read(bytes.subarray(3,7)); read(bytes.subarray(7));
  assert.deepEqual(chunks, ['ქართული','xyz']);
  for (const header of ['0100000001','0300000000','0300004001']) {
    assert.throws(() => decodeOutput(()=>{})(Buffer.from(header,'hex')));
  }
});

async function fixture(t) {
  const stdout = new PassThrough(), stdin = new PassThrough();
  const server = createRelay({stdout,stdin},'test-secret');
  server.listen(0,'127.0.0.1');
  await once(server,'listening');
  t.after(() => {server.close(); server.closeAllConnections()});
  const origin = 'http://127.0.0.1:'+server.address().port;
  const headers = {Origin:origin, Authorization:'Bearer test-secret', 'X-Client-Id':randomUUID()};
  const post = (path,body,overrides) => fetch(origin+path,{method:'POST',headers:{...headers,...overrides},body});
  return {post,stdin,stdout,origin};
}

test('no shell writes from anonymous, cross-origin or disconnected clients', async t => {
  const {post,stdin,origin} = await fixture(t);
  for (const overrides of [{Origin:'null'},{Origin:'http://example.org'},{Authorization:''},{'X-Client-Id':''}]) {
    assert.equal((await post('/input','hi',overrides)).status,403);
  }
  assert.equal((await post('/input','test')).status,409);
  assert.equal((await fetch(origin+'/stream')).status,404);
  assert.equal((await fetch(origin+'/web-terminal.mjs')).status,404);
  assert.equal(stdin.read(),null);
});
test('exclusive control, resize, binary input, bounded replay and revoke',async t => {
  const {post,stdin,stdout} = await fixture(t);
  stdout.write(frame(3,Buffer.from('hi')));
  const response = await post('/stream');
  assert.equal(response.status,200);
  assert.equal(response.headers.get('x-replay-bytes'),'2');
  const reader = response.body.getReader();
  assert.equal(Buffer.from((await reader.read()).value).toString(),'hi');
  const other = {'X-Client-Id':randomUUID()};
  assert.equal((await post('/stream',undefined,other)).status,409);
  assert.equal((await post('/input','bad',other)).status,409);
  assert.equal((await post('/input','a'.repeat(16385))).status,413);
  assert.equal((await post('/resize','0,4')).status,400);
  assert.equal((await post('/resize','120,45')).status,204);
  assert.deepEqual(stdin.read(),frame(2,Buffer.from([0,120,0,45])));
  assert.equal((await post('/input',Buffer.from([0,3,255]))).status,204);
  assert.deepEqual(stdin.read(),frame(1,Buffer.from([0,3,255])));
  await reader.cancel();
  for(let i=0;i<10;i++) stdout.write(frame(3,Buffer.alloc(16384)));
  await new Promise(resolve => setTimeout(resolve,60));
  const resumed = await post('/stream',undefined,other);
  assert.equal(resumed.status,200);
  assert.equal(+resumed.headers.get('x-replay-bytes'),131072);
  assert.equal((await post('/input','stale')).status,409);
  assert.equal((await post('/stop',undefined,other)).status,204);
  assert.equal((await post('/input','bad',other)).status,403);
  assert.equal(stdin.read(),null);
});
