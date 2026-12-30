import test from 'node:test';
import assert from 'node:assert/strict';
import {generateKeyPairSync, randomBytes, sign, createHash} from 'node:crypto';
import {request} from 'node:https';
import {once} from 'node:events';
import {mkdtemp, writeFile, rm} from 'node:fs/promises';
import {tmpdir} from 'node:os';
import {join} from 'node:path';
import {origin} from './origin.mjs';
import {startOnboarding} from './onboarding-avd.mjs';

async function feed(t){
  const dir=await mkdtemp(join(tmpdir(),'emocio-'));
  t.after(()=>rm(dir,{recursive:true,force:true}));
  const {publicKey,privateKey}=generateKeyPairSync('ec',{namedCurve:'prime256v1'});
  const pin=publicKey.export({format:'der',type:'spki'}).toString('base64');
  const hash=createHash('sha256').update('abc').digest('hex');
  const names=['Image','initrd','linux.ext4','workspace.ext4','terminal.ext4'];
  const body='emocio-1 1\n'+names.map(n=>[n,3,hash,3,hash,3].join(' ')+'\n').join('');
  const object=hash+'.Image.acimg';
  for (const n of names) await writeFile(join(dir,hash+'.'+n+'.acimg'),'abc');
  await writeFile(join(dir,'catalog.txt'),body);
  const signature=sign('sha256',Buffer.from(body),privateKey).toString('base64');
  await writeFile(join(dir,'catalog.sig'),signature);
  await writeFile(join(dir,'public.txt'),pin);
  return {dir,pin,object,signature,body};
}

test('enrollment lab accepts only browser routes from the isolated TLS origin on its browser port',async t=>{
  const {dir}=await feed(t);
  const service=await startOnboarding({feed:dir,relayPort:0,downloadPort:0,browserPort:0});
  t.after(service.close);
  assert.ok(service.browser?.listening);
  const {publicKey}=generateKeyPairSync('ec',{namedCurve:'prime256v1'});
  const id=randomBytes(16).toString('base64url');
  const path='/d/'+id+'/';
  const phone='http://127.0.0.1:'+service.relay.address().port;
  const invitation=await fetch(phone+'/fixture');
  const enrolled=await fetch(phone+'/enroll',{method:'POST',
    headers:{authorization:'Bearer '+await invitation.text()},
    body:id+'\n'+publicKey.export({format:'der',type:'spki'}).toString('base64')});
  assert.equal(enrolled.status,204);
  const ui='https://127.0.0.1:19444';
  async function browser(path,origin=ui,method='POST'){
    const req=request({hostname:'127.0.0.1',port:service.browser.address().port,ca:service.cert,
      method,path,headers:{origin,'x-client-id':id}});
    const response=once(req,'response');
    req.end();
    const [res]=await response;
    res.resume();
    return res;
  }
  for(const url of ['/admin/api/state','/fixture','/enroll',path+'challenge',path+'open',path+'auto'])
    assert.equal((await browser(url)).statusCode,403);
  assert.equal((await browser(path+'nonce','https://app.emocio.dev')).statusCode,403);
  assert.equal((await browser(path+'nonce',ui,'OPTIONS')).statusCode,204);
  const reply=await browser(path+'nonce');
  assert.equal(reply.statusCode,410);
  assert.equal(reply.headers['access-control-allow-origin'],ui);
  assert.equal((await fetch(phone+path+'challenge',{method:'POST'})).status,200);
});

test('serve only verified objects, support resume and reject corrupt releases', async t=>{
  const {dir,pin,object,signature,body}=await feed(t);
  const s=await origin([dir],pin);
  await new Promise(r=>s.listen(0,'127.0.0.1',r));
  t.after(()=>s.close());
  const get=(p,headers={})=>fetch('http://127.0.0.1:'+s.address().port+'/'+p,{headers});
  const response=await get(object,{Range:'bytes=1-'});
  assert.equal(response.status,206);
  assert.equal(response.headers.get('content-range'),'bytes 1-2/3');
  assert.equal(await response.text(),'bc');
  assert.equal((await get(object,{Range:'bytes=3-'})).status,416);
  assert.equal((await get('public.txt')).status,404);
  assert.equal((await get('catalog.txt')).headers.get('cache-control'),'no-store');
  await writeFile(join(dir,'catalog.sig'),signature.slice(0,64)+'\n'+signature.slice(64));
  await assert.rejects(origin([dir],pin),/signature/);
  await writeFile(join(dir,'catalog.sig'),signature+'\n');
  await assert.rejects(origin([dir,dir],pin),/version/);
  await writeFile(join(dir,object),'bad');
  await assert.rejects(origin([dir],pin),/digest/);
  await writeFile(join(dir,'catalog.txt'),body.replace('1 1','1 2'));
  await assert.rejects(origin([dir],pin),/signature/);
});
