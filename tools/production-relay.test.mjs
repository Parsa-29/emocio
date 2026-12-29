import test from 'node:test';
import assert from 'node:assert/strict';
import {createHash,generateKeyPairSync,randomBytes,sign} from 'node:crypto';
import {once} from 'node:events';
import {request} from 'node:http';
import {mkdtempSync,rmSync} from 'node:fs';
import {tmpdir} from 'node:os';
import {join} from 'node:path';
import {createProductionRelay} from './production-relay.mjs';
import {createSealedUI} from './sealed-ui.mjs';

const host='relay.emocio.dev';
const origin='https://app.emocio.dev';
const headers={host,'x-forwarded-proto':'https'};
const token=n=>randomBytes(n).toString('base64url');
function device(){
  const id=token(16),code=token(32);
  const {publicKey,privateKey}=generateKeyPairSync('ec',{namedCurve:'prime256v1'});
  const key=publicKey.export({format:'der',type:'spki'}).toString('base64');
  const grant={sha256:createHash('sha256').update(code).digest('hex'),expires:Date.now()+60000};
  return {id,key,privateKey,grant,code};
}
async function listen(server){
  server.listen(0,'127.0.0.1');
  await once(server,'listening');
  return async (path,body='',extra={},method='POST')=>{
    const req=request({hostname:'127.0.0.1',port:server.address().port,path,method,headers:{...headers,...extra}});
    const received=once(req,'response');
    req.end(body);
    const [res]=await received;
    if(res.statusCode===200 && path.endsWith('/open'))return res;
    const chunks=[];
    for await (const part of res) chunks.push(part);
    res.text=Buffer.concat(chunks).toString();
    return res;
  };
}
test('production UI restricts browser requests to the production pair',async t=>{
  const s=createSealedUI({hosted:true,production:true});
  t.after(()=>{s.close();s.closeAllConnections()});
  const call=await listen(s);
  const r=await call('/client.js','',{host:'app.emocio.dev'},'GET');
  assert.equal(r.statusCode,200);
  assert.match(r.headers['content-security-policy'],/connect-src https:\/\/relay\.emocio\.dev;/);
  assert.match(r.text,/https:\/\/app\.emocio\.dev/);
  assert.equal((await call('/','',{host:'emocio.example.invalid'},'GET')).statusCode,403);
});
test('one-use enrollment, isolated simultaneous channels, restart and revocation',async t=>{
  const dir=mkdtempSync(join(tmpdir(),'emocio-devices-'));
  const a=device(),b=device(),c=device();
  const factories=[];
  t.after(()=>{for(const s of factories)s.close();rmSync(dir,{recursive:true,force:true})});
  async function start(grants){
    const s=createProductionRelay({directory:dir,grants});
    factories.push(s);
    return listen(s.server);
  }
  let post=await start([a.grant,b.grant,{...c.grant,expires:1}]);
  const enroll=(d,extra={})=>post('/enroll',d.id+'\n'+d.key,{authorization:'Bearer '+d.code,...extra});
  const route=(d,op)=>'/d/'+d.id+'/'+op;
  assert.equal((await enroll(a,{origin})).statusCode,403);
  assert.equal((await enroll(a,{'x-forwarded-proto':'http'})).statusCode,403);
  assert.equal((await enroll(c)).statusCode,403);
  assert.equal((await enroll({...a,key:'bad'})).statusCode,400);
  assert.equal((await enroll(a)).statusCode,204);
  assert.equal((await enroll(a)).statusCode,204); // lost response
  assert.equal((await enroll({...b,code:a.code})).statusCode,403);
  assert.equal((await enroll({...b,id:a.id})).statusCode,403);
  assert.equal((await enroll(b)).statusCode,204);
  async function open(d,signer=d){
    const challenge=(await post(route(d,'challenge'))).text;
    const proof=randomBytes(32);
    const msg=['Emocio/open/v1',host,d.id,challenge,proof.toString('base64url')].join('\n');
    return post(route(d,'open'),proof,{'x-device-challenge':challenge,
      'x-device-signature':sign('sha256',Buffer.from(msg),signer.privateKey).toString('base64url')});
  }
  assert.equal((await open(a,b)).statusCode,403);
  const first=await open(a), second=await open(b);
  assert.equal(first.statusCode,200);
  assert.equal(second.statusCode,200);
  const auth=r=>({authorization:'Bearer '+r.headers['x-device-token']});
  assert.equal((await post(route(b,'close'),'',auth(first))).statusCode,403);
  assert.equal((await post(route(a,'close'),'',auth(first))).statusCode,204);
  assert.equal((await post(route(b,'challenge'))).statusCode,409);
  assert.equal((await post(route(b,'close'),'',auth(second))).statusCode,204);
  first.destroy();second.destroy();
  factories.pop().close();
  post=await start([{...a.grant,expires:1}]);
  assert.equal((await post(route(b,'challenge'))).statusCode,403);
  assert.equal((await post(route(a,'challenge'))).statusCode,200);
  assert.equal((await post(route(a,'claim'),'',{origin:'https://emocio.example.invalid'})).statusCode,403);
});

test('one registration authorizes signed installer reads and relay access across restart and revocation', async t=>{
  const {enrollmentGate}=await import('./runtime/enrollment.mjs');
  const dir=mkdtempSync(join(tmpdir(),'emocio-joint-'));
  const a=device(),other=device();
  let relay;
  t.after(()=>{relay?.close();rmSync(dir,{recursive:true,force:true})});
  function start(grants){
    relay?.close();
    relay=createProductionRelay({directory:dir,grants});
    const gate=enrollmentGate(relay.publicKeyFor);
    return (method,url,extra={})=>{
      const res={setHeader(){},writeHead(code){this.code=code;return this},end(data){this.data=data}};
      const h={host:'download.emocio.dev','x-forwarded-proto':'https','x-device-id':a.id,...extra};
      if(gate({method,url,headers:h},res))return 204;
      return res.data||res.code;
    };
  }
  let get=start([a.grant]);
  const post=await listen(relay.server);
  const joinDevice=d=>post('/enroll',d.id+'\n'+d.key,{authorization:'Bearer '+a.code});
  const challenge=()=>get('POST','/challenge');
  assert.equal(challenge(),403);
  assert.equal((await joinDevice(a)).statusCode,204);
  assert.equal((await joinDevice(a)).statusCode,204);
  assert.equal((await joinDevice(other)).statusCode,403);
  assert.equal(get('POST','/challenge',{'x-device-id':other.id}),403);
  function read(d){
    const nonce=challenge();
    assert.equal(nonce.length,43);
    const proof=createHash('sha256').update('GET\n/catalog.txt\n').digest('base64url');
    const body=['Emocio/open/v1','download.emocio.dev',a.id,nonce,proof].join('\n');
    const headers={'x-device-challenge':nonce,'x-device-signature':sign('sha256',Buffer.from(body),d.privateKey).toString('base64url')};
    const status=get('GET','/catalog.txt',headers);
    assert.equal(get('GET','/catalog.txt',headers),403);
    return status;
  }
  assert.equal(read(other),403);
  assert.equal(read(a),204);
  assert.equal((await post('/d/'+a.id+'/challenge')).statusCode,200);
  get=start([{...a.grant,expires:1}]);
  assert.equal(read(a),204);
  get=start([]);
  assert.equal(challenge(),403);
  assert.equal((await (await listen(relay.server))('/d/'+a.id+'/challenge')).statusCode,403);
});
