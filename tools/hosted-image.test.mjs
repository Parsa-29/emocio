import test from 'node:test';
import assert from 'node:assert/strict';
import {generateKeyPairSync} from 'node:crypto';
import {dockerfile,filesFor} from './hosted-image.mjs';
const publicKey=generateKeyPairSync('ec',{namedCurve:'prime256v1'}).publicKey.export({type:'spki',format:'der'});
const id=Buffer.alloc(16,1).toString('base64url');
test('only public identity and relay code are packaged for the device service',()=>{
  const image=dockerfile('relay',id,publicKey);
  assert.deepEqual(filesFor('relay'),['tools/sealed-relay.mjs']);
  assert.match(image,/USER node/);
  assert.doesNotMatch(image,/xterm|PRIVATE KEY|COPY \.|\.apk|\.env/);
  assert.throws(()=>dockerfile('relay',id,Buffer.from('not a public key')));
  assert.throws(()=>dockerfile('relay','',publicKey));
  assert.throws(()=>dockerfile('other',id,publicKey));
});
test('site assets are fixed without credentials, server files or tests',()=>{
  const image=dockerfile('ui');
  assert.match(image,/USER node/);
  assert.match(image,/sha256sum -c/);
  assert(!filesFor('ui').some(f=>/\.test|sealed-relay|build\/|keystore/.test(f)));
  assert.equal(filesFor('ui').filter(f=>f.endsWith('.LICENSE')).length,2);
  assert(image.length<60000);
});
