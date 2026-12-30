import test from 'node:test';
import assert from 'node:assert/strict';
import {generateKeyPairSync,randomBytes,sign,createHash} from 'node:crypto';
import {request} from 'node:http';
import {tmpdir} from 'node:os';
import {join} from 'node:path';
import {DatabaseSync} from 'node:sqlite';
import {mkdtempSync,rmSync,existsSync,writeFileSync,readFileSync,statSync} from 'node:fs';
import {managedRelay,identityHash} from './managed.mjs';
const token=n=>randomBytes(n).toString('base64url');
const host='relay.emocio.dev',origin='https://'+host;
function keys(){
 const {privateKey,publicKey}=generateKeyPairSync('ec',{namedCurve:'prime256v1'});
 return {privateKey,publicKey:publicKey.export({format:'der',type:'spki'}).toString('base64'),deviceId:token(16)};
}
async function fixture(t,selfService=false){
 const directory=mkdtempSync(join(tmpdir(),'emocio-admin-'));
 const owner=keys(),pilot=keys(),lab=keys(),other=keys();
 const config={directory,admin:owner.publicKey,devices:selfService?[]:[pilot,lab],selfService};
 let svc,cookie='',now=Date.now();
 async function start(){
   svc?.close();
   svc=managedRelay({...config,now:()=>now,channelClock:()=>now});
   await new Promise(ok=>svc.server.listen(0,'127.0.0.1',ok));
 }
 t.after(()=>{svc?.close();rmSync(directory,{recursive:true,force:true})});
 await start();
 function call(path,data,headers={},method='POST'){
   return new Promise((ok,fail)=>{
     const req=request({host:'127.0.0.1',port:svc.server.address().port,path,method,headers:{host,'x-forwarded-proto':'https',...headers}},res=>{
       if(/\/(open|auto|stream)$/.test(path) && res.statusCode===200)return ok(res);
       const chunks=[];
       res.on('data',b=>chunks.push(b));
       res.on('end',()=>ok({status:res.statusCode,headers:res.headers,text:Buffer.concat(chunks).toString()}));
     });
     req.on('error',fail);req.end(data);
   });
 }
 const api=(path,obj,extra={})=>call('/admin/api/'+path,JSON.stringify(obj),{cookie,origin,'x-emocio-admin':'1','content-type':'application/json',...extra},obj?'POST':'GET');
 const ticket=()=>{
   const raw=now+'.'+token(24);
   return raw+'.'+sign('sha256',Buffer.from('Emocio/admin/v1\n'+origin+'\n'+raw),owner.privateKey).toString('base64url');
 };
 async function login(){
   const ticketValue=ticket();
   const res=await api('login',{ticket:ticketValue});
   assert.equal(res.status,200);
   assert.match(res.headers['set-cookie'][0],/HttpOnly/);
   cookie=res.headers['set-cookie'][0].split(';')[0];
   return ticketValue;
 }
 const access=d=>call('/access','',{'x-emocio-identity':identityHash(d)});
 const enroll=(code,d)=>call('/enroll',d.deviceId+'\n'+d.publicKey,{authorization:'Bearer '+code});
 return {config,api,ticket,access,login,start,call,enroll,pilot,lab,other,advance:ms=>now+=ms,lookup:id=>svc.lookupDevice(id)};
}
async function enrolled(t){
 const f=await fixture(t,true);
 await f.login();
 const {lab:d,call,api}=f;
 const invite=async options=>JSON.parse((await api('invite',{minutes:10,...options})).text).code;
 assert.equal((await f.enroll(await invite(),d)).status,204);
 const post=(op,...args)=>call('/d/'+d.deviceId+'/'+op,...args);
 const revoke=async()=>assert.equal((await api('revoke',{deviceId:d.deviceId})).status,200);
 async function signed(op,body,key=d.privateKey){
   const challenge=await post('challenge');
   assert.equal(challenge.status,200);
   const digest=createHash('sha256').update(body).digest('base64url');
   const msg=['Emocio/open/v2',host,d.deviceId,challenge.text,op,digest].join('\n');
   return {'x-device-protocol':'2','x-device-challenge':challenge.text,
     'x-device-signature':sign('sha256',Buffer.from(msg),key).toString('base64url')};
 }
 function offer(){
   const nonce=randomBytes(32),ticket=randomBytes(32);
   const body=Buffer.concat([nonce,createHash('sha256').update(ticket).digest()]);
   const web={origin:'https://app.emocio.dev','x-client-id':token(16)};
   const claim=()=>post('claim','',{...web,authorization:'Bearer '+ticket.toString('base64url')});
   return {body,web,nonce:nonce.toString('base64url'),claim};
 }
 async function attach(o,previous){
   const phone=await post('auto',o.body,await signed('auto',o.body));
   assert.equal(phone.statusCode,200);
   assert.equal((await post('pulse','',bearer(phone))).status,204);
   assert.equal((await post('nonce','',{...o.web,origin:'https://127.0.0.1:19444'})).status,403);
   assert.equal((await post('nonce','',o.web)).text,o.nonce);
   assert.equal((await post('claim','',{...o.web,authorization:'Bearer '+token(32)})).status,403);
   if(previous)assert.equal((await previous.claim()).status,403);
   const claim=await o.claim();
   assert.equal(claim.status,200);
   o.web.authorization='Bearer '+claim.text;
   const browser=await post('stream','',o.web);
   assert.equal(browser.statusCode,200);
   return {phone,browser};
 }
 return {...f,revoke,invite,post,signed,offer,attach};
}
const bearer=stream=>({authorization:'Bearer '+stream.headers['x-device-token']});
const attached=o=>Buffer.concat([Buffer.of(4,0,0,0,17),Buffer.from(o.web['x-client-id'],'base64url'),Buffer.of(1)]);
const stop=Buffer.of(6,0,0,0,1,0);
async function drain(stream){
 const chunks=[];
 for await(const chunk of stream)chunks.push(chunk);
 return Buffer.concat(chunks);
}
test('managed openings bind the enrolled key, mode and complete offer to a one-use challenge', {timeout:5000},async t=>{
 const {post,signed,offer,other,advance}=await enrolled(t);
 const {body,web,nonce}=offer();
 const both=Buffer.concat([randomBytes(32),body]);
 assert.equal((await post('auto',body)).status,403);
 assert.equal((await post('auto',body,{'x-device-protocol':'2'})).status,403);
 assert.equal((await post('auto',body.subarray(0,32),{'x-device-protocol':'2'})).status,400);
 assert.equal((await post('open',both)).status,413);
 const downgraded=await signed('open',both.subarray(0,32));
 delete downgraded['x-device-protocol'];
 assert.equal((await post('open',both.subarray(0,32),downgraded)).status,403);
 assert.equal((await post('auto',body,await signed('auto',body,other.privateKey))).status,403);
 assert.equal((await post('auto',both,await signed('open',both))).status,403);
 assert.equal((await post('open',both,await signed('open',randomBytes(both.length)))).status,403);
 assert.equal((await post('auto',body,{...await signed('auto',body),origin:web.origin})).status,403);
 const expired=await signed('auto',body);
 advance(60000);
 assert.equal((await post('auto',body,expired)).status,403);
 for(const payload of [randomBytes(32),both]){
   const headers=await signed('open',payload);
   const phone=await post('open',payload,headers);
   assert.equal(phone.statusCode,200);
   const response=await post('nonce','',web);
   if(payload===both)assert.equal(response.text,nonce);
   else assert.equal(response.status,410);
   assert.equal((await post('close','',bearer(phone))).status,204);
   await drain(phone);
   assert.equal((await post('open',payload,headers)).status,403);
 }
});

test('managed automatic link recovers from a silent phone without replaying input or accepting stale sessions',
 {timeout:5000},async t=>{
 const {post,offer,attach,advance,revoke,start}=await enrolled(t);
 const first=offer(),next=offer();
 const old=await attach(first);
 const command=randomBytes(29);
 assert.equal((await post('send',command,first.web)).status,204);
 advance(50000);
 assert.equal((await post('alive','',first.web)).status,410);
 assert.equal((await drain(old.browser)).length,0);
 assert.deepEqual(await drain(old.phone),Buffer.concat([attached(first),Buffer.of(8,0,0,0,29),command,Buffer.of(6,0,0,0,1,1)]));
 const fresh=await attach(next,first);
 assert.equal((await post('send',command,first.web)).status,403);
 assert.equal((await post('pulse','',bearer(old.phone))).status,403);
 await revoke();
 assert.deepEqual(await drain(fresh.phone),Buffer.concat([attached(next),stop]));
 assert.deepEqual(await drain(fresh.browser),stop);
 await start();
 assert.equal((await post('challenge')).status,403);
 const cors=await post('nonce','',next.web,'OPTIONS');
 assert.equal(cors.status,204);
 assert.equal(cors.headers['access-control-allow-origin'],next.web.origin);
 const refused=await post('stream','',next.web);
 assert.equal(refused.status,403);
 assert.equal(refused.headers['access-control-allow-origin'],next.web.origin);
});

test('managed transport loss permits a fresh signed connection, browser Stop waits for Android', {timeout:5000},async t=>{
 const {post,offer,attach}=await enrolled(t);
 const first=offer(),next=offer();
 const old=await attach(first);
 old.phone.destroy();
 assert.equal((await drain(old.browser)).length,0);
 const {phone,browser}=await attach(next,first);
 const stopping=post('stop','',next.web);
 const frames=[];
 for await(const chunk of phone.iterator({destroyOnReturn:false})){
   frames.push(chunk);
   if(Buffer.concat(frames).length>=attached(next).length+stop.length)break;
 }
 assert.deepEqual(Buffer.concat(frames),Buffer.concat([attached(next),stop]));
 assert.equal((await post('send',randomBytes(29),next.web)).status,410);
 assert.equal((await post('close','',bearer(phone))).status,204);
 assert.equal((await stopping).status,204);
 assert.deepEqual(await drain(browser),stop);
 assert.equal((await post('stream','',next.web)).status,410);
});

test('offline revocation invalidates a pending signed opening even after targeted re-enrollment',async t=>{
 const {post,signed,offer,revoke,enroll,invite,lab}=await enrolled(t);
 const {body}=offer();
 const pending=await signed('auto',body);
 await revoke();
 assert.equal((await post('auto',body,pending)).status,403);
 assert.equal((await enroll(await invite({deviceId:lab.deviceId}),lab)).status,204);
 assert.equal((await post('auto',body,pending)).status,403);
});

test('single AVD, one-time admin session, invite, restart, disconnect, invalidation',async t=>{
 const {api,ticket,access,login,start,call,enroll,pilot,lab,other,advance}=await fixture(t);
 assert.equal((await api('state')).status,401);
 assert.equal((await api('login',{ticket:ticket()},{origin:'https://untrusted.invalid'})).status,403);
 assert.equal((await access(pilot)).status,204);
 assert.equal((await access(lab)).status,403);
 const used=await login();
 assert.equal((await api('invite',{minutes:10})).status,403);
 assert.equal((await api('login',{ticket:used})).status,401);
 const issue=(d=lab)=>api('invite',{deviceId:d.deviceId,minutes:10});
 assert.equal((await issue(other)).status,403);
 assert.equal((await issue(pilot)).status,409);
 const invite=async()=>{const r=await issue();assert.equal(r.status,200);return JSON.parse(r.text).code};

 const stale=await invite();
 assert.equal((await issue()).status,409);
 const pending=await api('state');
 assert(!pending.text.includes(stale));
 assert.equal((await api('cancel',{id:JSON.parse(pending.text).invites[0].id})).status,200);
 assert.equal((await enroll(stale,lab)).status,403);
 const expired=await invite();
 advance(601000);
 assert.equal((await enroll(expired,lab)).status,403);
 const code=await invite();
 assert.equal((await enroll(code,other)).status,403);
 assert.equal((await enroll(code,{...lab,publicKey:other.publicKey})).status,403);
 assert.equal((await enroll(code,lab)).status,204);
 assert.equal((await enroll(code,lab)).status,204);
 assert.equal((await access(lab)).status,204);
 const replay=await login();
 await start();
 assert.equal((await api('login',{ticket:replay})).status,401);
 assert.equal((await api('state')).status,401);
 await login();
 assert.equal((await access(lab)).status,204);
 const path='/d/'+lab.deviceId;
 const nonce=(await call(path+'/challenge')).text;
 const proof=randomBytes(32);
 const msg=['Emocio/open/v1',host,lab.deviceId,nonce,proof.toString('base64url')].join('\n');
 const stream=await call(path+'/open',proof,{'x-device-challenge':nonce,'x-device-signature':sign('sha256',Buffer.from(msg),lab.privateKey).toString('base64url')});
 assert.equal(stream.statusCode,200);
 const end=new Promise(ok=>stream.on('end',ok));stream.resume();
 assert.equal((await api('revoke',{deviceId:lab.deviceId})).status,200);
 await end;
 assert.equal((await access(lab)).status,403);
 assert.equal((await enroll(code,lab)).status,403);
 assert.equal((await call(path+'/challenge')).status,403);
 assert.equal((await access(pilot)).status,204);
 assert.equal((await api('logout',{})).status,200);
 assert.equal((await api('state')).status,401);
 await start();
 assert.equal((await access(lab)).status,403);
});
test('self-service invitation binds once, survives restart, and cannot revive revoked access',async t=>{
 const {api,login,start,call,enroll,pilot,lab,other,advance,lookup}=await fixture(t,true);
 const state=async()=>JSON.parse((await api('state')).text);
 const issue=async()=>{
   const result=await api('invite',{minutes:10});
   assert.equal(result.status,200);
   const {code}=JSON.parse(result.text);
   assert.equal(code.length,43);
   assert(!JSON.stringify(await state()).includes(code));
   return code;
 };
 await login();
 assert.equal((await state()).selfService,true);
 assert.deepEqual((await state()).devices,[]);
 assert.equal((await api('invite',{deviceId:null,minutes:10})).status,403);
 const stale=await issue();
 const pending=(await state()).invites[0];
 assert.equal(pending.deviceId,null);
 assert.equal((await api('cancel',{id:pending.id})).status,200);
 assert.equal((await enroll(stale,lab)).status,403);
 const expired=await issue();
 advance(600000);
 assert.equal((await enroll(expired,lab)).status,403);
 const code=await issue();
 assert.equal((await enroll(token(32),lab)).status,403);
 assert.equal((await enroll(code,{...lab,deviceId:'bad'})).status,403);
 assert.equal((await enroll(code,{...lab,publicKey:'bad'})).status,403);
 const results=await Promise.all([lab,other].map(d=>enroll(code,d)));
 assert.deepEqual(results.map(r=>r.status).sort(),[204,403]);
 const d=results[0].status===204?lab:other;
 const first=lookup(d.deviceId);
 assert.equal(first.publicKey,d.publicKey);
 const current=await state();
 assert.equal(current.devices.length,1);
 assert.equal(current.devices[0].primary,false);
 assert.equal(current.invites.find(i=>i.status==='used').deviceId,d.deviceId);
 await start();
 assert.equal((await enroll(code,d)).status,204);
 assert.deepEqual(lookup(d.deviceId),first);
 const path='/d/'+d.deviceId+'/challenge';
 assert.equal((await call(path)).status,200);
 await login();
 const next=await issue();
 assert.equal((await enroll(next,d)).status,403);
 assert.equal((await api('revoke',{deviceId:d.deviceId})).status,200);
 assert.equal((await call(path)).status,403);
 assert.equal(lookup(d.deviceId),null);
 assert.equal((await enroll(code,d)).status,403);
 assert.equal((await enroll(next,{...d,publicKey:pilot.publicKey})).status,403);
 assert.equal((await enroll(next,{...d,deviceId:pilot.deviceId})).status,403);
 assert.equal((await enroll(next,d)).status,403);
 await start();
 await login();
 assert.equal((await enroll(next,d)).status,403);
 assert.equal((await enroll(await issue(),d)).status,403);
 assert.equal((await call(path)).status,403);
 assert.equal(lookup(d.deviceId),null);
 // A refused claim must leave the generic invitation available for a new device.
 assert.equal((await enroll(next,pilot)).status,204);
 const targeted=JSON.parse((await api('invite',{minutes:10,deviceId:d.deviceId})).text);
 assert.equal((await enroll(targeted.code,d)).status,204);
 const restored=lookup(d.deviceId);
 assert.notEqual(restored.generation,first.generation);
 await start();
 // Recover a lost enrollment response without issuing another grant.
 assert.equal((await enroll(targeted.code,d)).status,204);
 assert.deepEqual(lookup(d.deviceId),restored);
 assert.equal((await enroll(code,d)).status,403);
 assert.equal((await call(path)).status,200);
});
test('self-service bounds outstanding codes and supports a targeted re-invite after revocation',async t=>{
 const {api,login,enroll,lab,other,advance}=await fixture(t,true);
 await login();
 const issue=options=>api('invite',{minutes:10,...options});
 for(let i=0;i<16;i++){
   const result=await issue();
   assert.equal(result.status,200);
   assert.equal(JSON.parse(result.text).id.length,43);
 }
 assert.equal((await issue()).status,409);
 advance(600000);
 const invite=JSON.parse((await issue()).text);
 assert.equal((await enroll(invite.code,lab)).status,204);
 assert.equal((await api('revoke',{deviceId:lab.deviceId})).status,200);
 const fresh=JSON.parse((await issue({deviceId:lab.deviceId})).text);
 assert.equal((await enroll(fresh.code,other)).status,403);
 assert.equal((await enroll(fresh.code,lab)).status,204);
 assert.equal((await enroll(invite.code,lab)).status,403);
});

function snapshot(path){
 const db=new DatabaseSync(path,{readOnly:true});
 try {
   assert.equal(db.prepare('PRAGMA integrity_check').get().integrity_check,'ok');
   return ['grants','logins'].map(table=>db.prepare('SELECT * FROM '+table+' ORDER BY 1').all());
 } finally {db.close()}
}
test('production requires an intact existing registry and matching pilot before migration',t=>{
 const directory=mkdtempSync(join(tmpdir(),'emocio-test-'));
 t.after(()=>rmSync(directory,{recursive:true,force:true}));
 const config={directory,devices:[keys(),keys()],admin:keys().publicKey};
 const production={...config,production:true,selfService:true};
 const db=join(directory,'registry.sqlite');
 assert.throws(()=>managedRelay(production));
 assert(!existsSync(db));
 assert.throws(()=>managedRelay({...production,devices:[]}));
 writeFileSync(db,'');
 assert.throws(()=>managedRelay(production));
 assert.equal(statSync(db).size,0);
 managedRelay(config).close();
 const before=snapshot(db);
 assert.throws(()=>managedRelay({...production,devices:config.devices.toReversed()}));
 const backup=join(directory,'registry.before-self-service.sqlite');
 writeFileSync(backup,'unverified');
 assert.throws(()=>managedRelay(production));
 assert.equal(readFileSync(backup,'utf8'),'unverified');
 assert.deepEqual(snapshot(db),before);
 assert(!existsSync(join(directory,'self-service.sqlite')));
});
test('production backs up grants and logins once, retains revocations, pending invites and new keys',async t=>{
 const {config,api,login,start,access,enroll,pilot,lab,other,lookup}=await fixture(t);
 const ticket=await login();
 assert.equal((await api('revoke',{deviceId:pilot.deviceId})).status,200);
 const pending=JSON.parse((await api('invite',{minutes:10,deviceId:lab.deviceId})).text);
 const path=join(config.directory,'registry.sqlite');
 const before=snapshot(path);
 Object.assign(config,{production:true,selfService:true});
 await start();
 const backup=join(config.directory,'registry.before-self-service.sqlite');
 assert.deepEqual(snapshot(backup),before);
 assert.equal(statSync(backup).mode&0o077,0);
 assert.deepEqual(snapshot(path),before);
 assert.equal((await api('login',{ticket})).status,401);
 assert.equal((await access(pilot)).status,403);
 assert.equal((await enroll(pending.code,lab)).status,204);
 await login();
 const invite=JSON.parse((await api('invite',{minutes:10})).text);
 assert.equal((await enroll(invite.code,pilot)).status,403);
 assert.equal((await enroll(invite.code,other)).status,204);
 await start();
 assert.equal(lookup(pilot.deviceId),null);
 assert.equal(lookup(other.deviceId).publicKey,other.publicKey);
 assert.equal((await access(lab)).status,204);
 assert.deepEqual(snapshot(backup),before);
 assert(!existsSync(join(config.directory,'self-service.sqlite')));
});
test('split installer delegates no-ID pilot and dynamic signed reads, never returning device keys',async t=>{
 const {config,api,login,start,call,enroll,pilot,other}=await fixture(t);
 Object.assign(config,{production:true,selfService:true});
 await start();
 await login();
 const issue=async()=>JSON.parse((await api('invite',{minutes:10})).text).code;
 assert.equal((await enroll(await issue(),other)).status,204);
 const {productionGate}=await import('./installer.mjs');
 let mode='live';
 const gate=productionGate(pilot.deviceId,async(url,options)=>{
   assert.equal(url,'https://relay.emocio.dev/download-access');
   assert.equal(options.redirect,'error');
   if(mode==='down')throw Error('outage');
   if(mode==='broken')return new Response(null,{status:204});
   const result=await call('/download-access','',options.headers);
   for(const d of [pilot,other]){
     assert(!JSON.stringify(result).includes(d.publicKey));
     assert(!JSON.stringify(result).includes(d.deviceId));
   }
   return new Response(null,{status:result.status,headers:result.headers});
 });
 const run=async(method,url,headers={})=>{
   const req={method,url,headers:{host:'download.emocio.dev','x-forwarded-proto':'https',...headers}};
   const res={setHeader(){},writeHead(code){this.code=code;return this},end(value){this.value=value}};
   return await gate(req,res)?206:res.value||res.code;
 };
 const id={'x-device-id':other.deviceId};
 async function proof(d=other,h=id){
   const nonce=await run('POST','/challenge',h);
   assert.equal(nonce.length,43);
   const digest=createHash('sha256').update('GET\n/file\nbytes=3-').digest('base64url');
   const msg=['Emocio/open/v1','download.emocio.dev',d.deviceId,nonce,digest].join('\n');
   return {...h,range:'bytes=3-','x-device-challenge':nonce,'x-device-signature':sign('sha256',Buffer.from(msg),d.privateKey).toString('base64url')};
 }
 assert.equal(await run('GET','/file',await proof(pilot,{})),206);
 assert.equal(await run('GET','/file',await proof(pilot)),403);
 assert.equal(await run('GET','/file',{...await proof(),range:'bytes=4-'}),403);
 const single=await proof();
 assert.equal(await run('GET','/file',single),206);
 assert.equal(await run('GET','/file',single),403);
 const stale=await proof();
 await api('revoke',{deviceId:other.deviceId});
 assert.equal(await run('POST','/challenge',id),403);
 assert.equal(await run('GET','/file',stale),403);
 await start();
 await login();
 assert.equal((await enroll(await issue(),other)).status,403);
 assert.equal(await run('POST','/challenge',id),403);
 const recovery=JSON.parse((await api('invite',{minutes:10,deviceId:other.deviceId})).text);
 assert.equal((await enroll(recovery.code,other)).status,204);
 assert.equal(await run('GET','/file',stale),403);
 const valid=await proof();
 mode='broken';
 assert.equal(await run('GET','/file',valid),503);
 mode='down';
 assert.equal(await run('POST','/challenge',id),503);
 assert.equal(await run('GET','/file',valid),503);
 assert.equal(await run('GET','/catalog.txt'),403);
});

test('new invitations reserve remaining identity slots while targeted recovery remains possible',async t=>{
 const {api,enroll,login}=await fixture(t,true);
 await login();
 const first=keys();
 for(let i=0;i<31;i++){
  const grant=await api('invite',{minutes:10});
  assert.equal(grant.status,200);
  assert.equal((await enroll(JSON.parse(grant.text).code,i===0?first:keys())).status,204);
 }
 const last=await api('invite',{minutes:10});
 assert.equal(last.status,200);
 assert.equal((await api('invite',{minutes:10})).status,409);
 assert.equal((await enroll(JSON.parse(last.text).code,keys())).status,204);
 assert.equal((await api('revoke',{deviceId:first.deviceId})).status,200);
 assert.equal((await api('invite',{minutes:10})).status,409);
 assert.equal((await api('invite',{minutes:10,deviceId:first.deviceId})).status,200);
});

test('expiry forgets the retry digest while preserving active access across a restart',async t=>{
 const {config,api,login,start,enroll,access,lab,advance,lookup}=await fixture(t,true);
 await login();
 const grant=JSON.parse((await api('invite',{minutes:10})).text);
 assert.equal((await enroll(grant.code,lab)).status,204);
 const original=lookup(lab.deviceId);
 const record=()=>snapshot(join(config.directory,'self-service.sqlite'))[0].find(row=>row.id===grant.id);
 advance(599999);
 assert.equal((await api('state')).status,200);
 assert.ok(record().digest);
 assert.equal((await enroll(grant.code,lab)).status,204);
 advance(1);
 assert.equal((await api('state')).status,200);
 assert.equal(record().digest,null);
 assert.equal(record().status,'used');
 await start();
 assert.equal((await enroll(grant.code,lab)).status,403);
 assert.deepEqual(lookup(lab.deviceId),original);
 assert.equal((await access(lab)).status,204);
});
