import test from 'node:test';
import assert from 'node:assert/strict';
import {generateKeyPairSync,createHash,sign,randomBytes} from 'node:crypto';
import {managedGate} from './installer.mjs';
function device(){
 const pair=generateKeyPairSync('ec',{namedCurve:'prime256v1'});
 return {deviceId:randomBytes(16).toString('base64url'),publicKey:pair.publicKey.export({format:'der',type:'spki'}).toString('base64'),privateKey:pair.privateKey};
}
test('pilot with no ID, signed ranges, online revocation, generation change and registry outage',async()=>{
 const pilot=device(),other=device();
 let mode='first';
 const gate=managedGate([pilot,other],async device=>{
   if(mode==='down')throw Error('no registry');
   if(mode==='off')return null;
   return mode;
 });
 async function run(method,url,headers={}){
  const req={method,url,headers:{host:'download.emocio.dev','x-forwarded-proto':'https',...headers}};
  const res={setHeader(){},writeHead(code){this.code=code;return this},end(value){this.value=value}};
  if(await gate(req,res))return 206;
  return res.value||res.code;
 }
 async function proof(d=pilot,h={}){
  const nonce=await run('POST','/challenge',h);
  assert.equal(nonce.length,43);
  const digest=createHash('sha256').update('GET\n/item\nbytes=9-').digest('base64url');
  const msg=['Emocio/open/v1','download.emocio.dev',d.deviceId,nonce,digest].join('\n');
  return {...h,range:'bytes=9-','x-device-challenge':nonce,'x-device-signature':sign('sha256',Buffer.from(msg),d.privateKey).toString('base64url')};
 }
 assert.equal(await run('GET','/item',await proof()),206);
 const id={'x-device-id':other.deviceId};
 assert.equal(await run('GET','/item',await proof(other,id)),206);
 assert.equal(await run('GET','/item',await proof(pilot,id)),403);
 const pending=await proof(other,id);
 mode='off';
 assert.equal(await run('GET','/item',pending),403);
 mode='next';
 assert.equal(await run('GET','/item',pending),403);
 mode='down';
 assert.equal(await run('POST','/challenge'),503);
 assert.equal(await run('GET','/catalog.txt'),403);
});
test('self-service installer requires a registered device ID and fresh signed request',async()=>{
 const {selfServiceGate}=await import('./installer.mjs');
 const d=device();
 let generation='one';
 const gate=selfServiceGate(id=>generation && id===d.deviceId?{...d,generation}:null);
 async function run(method,url,headers={}){
   const req={method,url,headers:{host:'download.emocio.dev','x-forwarded-proto':'https',...headers}};
   const res={setHeader(){},writeHead(code){this.code=code;return this},end(value){this.value=value}};
   if(await gate(req,res))return 200;
   return res.value||res.code;
 }
 const id={'x-device-id':d.deviceId};
 async function proof(){
   const nonce=await run('POST','/challenge',id);
   assert.equal(nonce.length,43);
   const digest=createHash('sha256').update('GET\n/catalog.txt\n').digest('base64url');
   const msg=['Emocio/open/v1','download.emocio.dev',d.deviceId,nonce,digest].join('\n');
   return {...id,'x-device-challenge':nonce,'x-device-signature':sign('sha256',Buffer.from(msg),d.privateKey).toString('base64url')};
 }
 assert.equal(await run('GET','/healthz'),'ok');
 assert.equal(await run('POST','/challenge'),403);
 assert.equal(await run('POST','/challenge',{'x-device-id':device().deviceId}),403);
 assert.equal(await run('GET','/catalog.txt',id),403);
 const valid=await proof();
 assert.equal(await run('GET','/catalog.txt',valid),200);
 assert.equal(await run('GET','/catalog.txt',valid),403);
 const stale=await proof();
 generation='two';
 assert.equal(await run('GET','/catalog.txt',stale),403);
 generation=null;
 assert.equal(await run('POST','/challenge',id),403);
});
test('a missing legacy grant invalidates outstanding challenges even without ID',async()=>{
 const d=device();
 let active=true;
 const gate=managedGate([d],async()=>active?'pilot':null);
 const req={method:'POST',url:'/challenge',headers:{host:'download.emocio.dev','x-forwarded-proto':'https'}};
 const res={setHeader(){},writeHead(code){this.code=code;return this},end(value){this.value=value}};
 await gate(req,res);
 const nonce=res.value;
 active=false;
 await gate(req,res);
 assert.equal(res.code,403);
 active=true;
 const digest=createHash('sha256').update('GET\n/catalog.txt\n').digest('base64url');
 const msg=['Emocio/open/v1','download.emocio.dev',d.deviceId,nonce,digest].join('\n');
 const headers={...req.headers,'x-device-challenge':nonce,'x-device-signature':sign('sha256',Buffer.from(msg),d.privateKey).toString('base64url')};
 assert.equal(await gate({method:'GET',url:'/catalog.txt',headers},res),false);
 assert.equal(res.code,403);
});
