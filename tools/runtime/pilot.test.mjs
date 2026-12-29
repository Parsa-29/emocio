import test from 'node:test';
import assert from 'node:assert/strict';
import {randomBytes,createHash,generateKeyPairSync,sign} from 'node:crypto';
import {pilotGate} from './pilot.mjs';

test('download proof is bound to the enrolled key, host, file, range and one fresh challenge',()=>{
  const id=randomBytes(16).toString('base64url');
  const keys=()=>generateKeyPairSync('ec',{namedCurve:'prime256v1'});
  const pair=keys();
  let time=0;
  const host='download.emocio.dev';
  const gate=pilotGate({deviceId:id,publicKey:pair.publicKey.export({format:'der',type:'spki'}).toString('base64')},()=>time);
  const headers={host,'x-forwarded-proto':'https'};
  function run(method,url,extra={}){
    const res={setHeader(){},writeHead(code){this.code=code;return this},end(body){this.body=body}};
    if(gate({url,method,headers:{...headers,...extra}},res)) return true;
    return res.code===200?res.body:res.code;
  }
  function proof(key=pair.privateKey,domain=host){
    const challenge=run('POST','/challenge');
    const digest=createHash('sha256').update('GET\n/file\nbytes=4-').digest('base64url');
    const msg=['Emocio/open/v1',domain,id,challenge,digest].join('\n');
    return {range:'bytes=4-','x-device-challenge':challenge,'x-device-signature':sign('sha256',Buffer.from(msg),key).toString('base64url')};
  }
  assert.equal(run('GET','/file'),403);
  assert.equal(run('GET','/file',proof(keys().privateKey)),403);
  assert.equal(run('GET','/file',proof(undefined,'relay.emocio.dev')),403);
  assert.equal(run('GET','/file',{...proof(),range:''}),403);
  assert.equal(run('GET','/other',proof()),403);
  const good=proof();
  assert.equal(run('GET','/file',good),true);
  assert.equal(run('GET','/file',good),403);
  const stale=proof();
  time+=61000;
  assert.equal(run('GET','/file',stale),403);
  assert.equal(run('POST','/challenge',{origin:'https://other.invalid'}),403);
});
