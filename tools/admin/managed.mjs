import {createServer} from 'node:http';
import {createHash,createPublicKey,randomBytes,verify} from 'node:crypto';
import {readFileSync} from 'node:fs';
import {openRegistry} from './registry.mjs';
import {browserCors,createChannel,registration} from '../sealed-relay.mjs';

const HOST='relay.emocio.dev', ORIGIN='https://'+HOST;
const token=()=>randomBytes(32).toString('base64url');
const hash=v=>createHash('sha256').update(v).digest('hex');
export const identityHash=d=>hash(d.deviceId+'\n'+d.publicKey);
const files=new Map([['/admin',['index.html','text/html']],['/admin/',['index.html','text/html']],
  ['/admin/client.js',['client.js','text/javascript']],['/admin/style.css',['style.css','text/css']]]);
const ttl=15*60*1000;
const cookie='__Host-emocio_admin';
const failure=status=>{throw Object.assign(Error('Request refused'),{status})};

async function body(req,max){
  const parts=[];
  let n=0;
  for await(const chunk of req.iterator({destroyOnReturn:false})){
    if((n+=chunk.length)>max) failure(413);
    parts.push(chunk);
  }
  return Buffer.concat(parts).toString();
}

// An empty subject denotes an invitation issued before the device key is known.
const unbound='';
const maxDevices=32, maxPending=16;
export function managedRelay({directory,admin,devices=[],selfService=false,production=false,now=Date.now,channelClock}){
  const key=createPublicKey({key:Buffer.from(admin,'base64'),type:'spki',format:'der'});
  if(typeof production!=='boolean'||production && (!selfService || devices.length!==2) ||
      typeof selfService!=='boolean' || key.asymmetricKeyDetails?.namedCurve!=='prime256v1' ||
      !(selfService && devices.length===0) && (devices.length!==2 ||
        devices[0].deviceId===devices[1].deviceId || devices[0].publicKey===devices[1].publicKey))
    throw Error('Expected two distinct emulator identities and an operator public key');
  for(const d of devices)registration(d.deviceId,d.publicKey,now,HOST);
  const db=openRegistry(directory,selfService,production,devices.map(identityHash));
  const sql=s=>db.prepare(s);
  function identities(){
    if(!selfService)return devices;
    return devices.concat(sql('SELECT deviceId,publicKey FROM identities ORDER BY rowid').all());
  }
  const active=d=>sql("SELECT id,registeredAt FROM grants WHERE subject=? AND status='used'").get(identityHash(d));
  const channels=new Map(),sessions=new Map(),downloads=new Map();
  function drop(id,reason){channels.get(id)?.close(reason);channels.delete(id);downloads.delete(id)}
  function expire(){
    const time=now();
    for(const [id,until] of sessions)if(until<=time)sessions.delete(id);
    sql("UPDATE grants SET status='expired',digest=NULL WHERE status='pending' AND expires<=?").run(time);
    // Only the enrollment retry expires. The bound device grant remains active.
    sql("UPDATE grants SET digest=NULL WHERE status='used' AND digest IS NOT NULL AND expires<=?").run(time);
  }
  function lookupDevice(id){
    if(typeof id!=='string')return null;
    const d=identities().find(item=>item.deviceId===id);
    const grant=d && active(d);
    return grant?{deviceId:d.deviceId,publicKey:d.publicKey,generation:grant.id}:null;
  }
  function state(){
    expire();
    const invites=sql("SELECT id,subject,createdAt,expires,status FROM grants WHERE id!='pilot' ORDER BY createdAt DESC LIMIT 100").all();
    const all=identities();
    return {...(selfService?{selfService:true}:{}),devices:all.map((d,i)=>{
      const record=active(d);
      const label=i<devices.length?(i?'Emocio · Test':'Emocio · Pilot'):'Emocio · '+(i+1);
      return {id:d.deviceId,label,primary:devices.length>0 && i===0,active:!!record,
        online:!!channels.get(d.deviceId)?.online,registeredAt:record?.registeredAt||null,
        fingerprint:hash(Buffer.from(d.publicKey,'base64')).slice(0,16)};
    }),invites:invites.flatMap(({subject,...g})=>{
      if(selfService && subject===unbound)return [{...g,deviceId:null}];
      const d=all.find(d=>identityHash(d)===subject);
      return d?[{...g,deviceId:d.deviceId}]:[];
    })};
  }
  function redeem(code,record){
    // Keep the first binding and grant consumption in one SQLite transaction.
    db.exec('BEGIN IMMEDIATE');
    try {
      const row=sql('SELECT id,status,expires,subject FROM grants WHERE digest=?').get(hash(code));
      const time=now();
      if(!row || row.expires<=time)failure(403);
      const [deviceId,publicKey,...extra]=record.split('\n');
      if(!deviceId || !publicKey || extra.length)failure(403);
      const subject=hash(record);
      if(selfService && row.subject===unbound){
        if(row.status!=='pending')failure(403);
        const all=identities();
        // An existing installation needs an explicitly targeted invitation after revocation.
        // A retry of the original claim already has a bound subject and takes the branch below.
        if(all.length>=maxDevices || all.some(d=>d.deviceId===deviceId || d.publicKey===publicKey))failure(403);
        try {registration(deviceId,publicKey,now,HOST)} catch {failure(403)}
        sql('INSERT INTO identities VALUES(?,?)').run(deviceId,publicKey);
      } else if(row.subject!==subject || !identities().some(d=>d.deviceId===deviceId && d.publicKey===publicKey)){
        failure(403);
      }
      // A lost enrollment response can only be retried by the original identity until expiry.
      if(row.status!=='used' && !sql("UPDATE grants SET subject=?,status='used',registeredAt=? WHERE id=? AND status='pending'")
        .run(subject,time,row.id).changes)failure(403);
      db.exec('COMMIT');
    } catch(err){
      db.exec('ROLLBACK');
      throw err;
    }
  }
  function login(ticket){
    const m=typeof ticket==='string' && /^(\d{13})\.([\w-]{32})\.([\w-]{90,98})$/.exec(ticket);
    if(!m || Math.abs(now()-Number(m[1]))>60_000)failure(401);
    const msg='Emocio/admin/v1\n'+ORIGIN+'\n'+m[1]+'.'+m[2];
    if(!verify('sha256',Buffer.from(msg),key,Buffer.from(m[3],'base64url')))failure(401);
    expire();
    sql('DELETE FROM logins WHERE until<?').run(now());
    if(!sql('INSERT OR IGNORE INTO logins VALUES(?,?)').run(m[2],Number(m[1])+61000).changes)failure(401);
    const session=token();
    if(sessions.size>=32)sessions.delete(sessions.keys().next().value);
    sessions.set(hash(session),now()+ttl);
    return session;
  }
  async function route(req,res){
    const h=req.headers,url=req.url,post=req.method==='POST',get=req.method==='GET';
    res.setHeader('Cache-Control','private, no-store, no-transform');
    res.setHeader('X-Content-Type-Options','nosniff');
    const reply=(status,value)=>{
      if(value!==undefined)res.setHeader('Content-Type','application/json');
      res.writeHead(status).end(value===undefined?undefined:JSON.stringify(value));
    };
    if(get && url==='/healthz')return res.writeHead(200).end('ok');
    if(h.host!==HOST || req.headersDistinct.host?.length!==1 || h['x-forwarded-proto']!=='https')failure(403);
    if(url.startsWith('/admin')){
      res.setHeader('Content-Security-Policy',"default-src 'none'; style-src 'self'; script-src 'self'; img-src 'self' data:; connect-src 'self'; base-uri 'none'; form-action 'none'; frame-ancestors 'none'");
      res.setHeader('Referrer-Policy','no-referrer');
      res.setHeader('X-Frame-Options','DENY');
      if(get && files.has(url)){
        const [file,mime]=files.get(url);
        return res.writeHead(200,{'Content-Type':mime+'; charset=utf-8'}).end(readFileSync(new URL(file,import.meta.url)));
      }
      const sid=hash(/(?:^|; *)__Host-emocio_admin=([\w-]{43})(?:;|$)/.exec(h.cookie||'')?.[1]||'');
      const valid=()=>sessions.get(sid)>now();
      if(get && url==='/admin/api/state')return valid()?reply(200,state()):reply(401);
      if(!post || h.origin!==ORIGIN || h['x-emocio-admin']!=='1' ||
         h['content-type']?.split(';')[0]!=='application/json') failure(403);
      let input;
      try{input=JSON.parse(await body(req,512))}catch{failure(400)}
      if(!input || typeof input!=='object' || Array.isArray(input))failure(400);
      const setCookie=(v,age)=>res.setHeader('Set-Cookie',cookie+'='+v+'; Path=/; Secure; HttpOnly; SameSite=Strict; Max-Age='+age);
      if(url==='/admin/api/login'){
        setCookie(login(input.ticket),ttl/1000);sessions.delete(sid);
        return reply(200,{ok:true});
      }
      if(!valid())failure(401);
      if(url==='/admin/api/logout'){
        sessions.delete(sid);setCookie('',0);
        return reply(200,{ok:true});
      }
      expire();
      if(url==='/admin/api/cancel'){
        if(typeof input.id!=='string'||!sql("UPDATE grants SET status='revoked',digest=NULL WHERE id=? AND status='pending'").run(input.id).changes)failure(409);
        return reply(200,{ok:true});
      }
      const open=selfService && url==='/admin/api/invite' && !Object.hasOwn(input,'deviceId');
      const d=identities().find(d=>d.deviceId===input.deviceId);
      if(!d && !open)failure(403);
      const subject=open?unbound:identityHash(d);
      if(url==='/admin/api/revoke'){
        if(!sql("UPDATE grants SET status='revoked',digest=NULL WHERE subject=? AND status='used'").run(subject).changes)failure(409);
        drop(d.deviceId,'revoked');
        return reply(200,{ok:true});
      }
      if(url!=='/admin/api/invite' || input.minutes!==10)failure(400);
      if(!open && sql("SELECT 1 FROM grants WHERE subject=? AND status IN ('used','pending')").get(subject))failure(409);
      if(selfService && sql("SELECT count(*) AS n FROM grants WHERE status='pending'").get().n>=maxPending)failure(409);
      if(open){
        const reserved=sql("SELECT count(*) AS n FROM grants WHERE status='pending' AND subject=?").get(unbound).n;
        if(identities().length+reserved>=maxDevices)failure(409);
      }
      const code=token(),id=token(),expires=now()+600000;
      sql("INSERT INTO grants VALUES(?,?,?,?,?,'pending',NULL)").run(id,subject,hash(code),now(),expires);
      return reply(200,selfService?{id,code,expires}:{code,expires});
    }
    if(production && url==='/download-access'){
      if(!post || h.origin!==undefined)failure(403);
      const d=identities().find(d=>hash(d.deviceId)===h['x-emocio-route']);
      const grant=d && active(d);
      if(!grant)failure(403);
      if(downloads.get(d.deviceId)?.generation!==grant.id){
        const auth=registration(d.deviceId,d.publicKey,now,'download.emocio.dev');
        downloads.set(d.deviceId,{generation:grant.id,auth});
      }
      const {auth}=downloads.get(d.deviceId);
      const digest=h['x-emocio-download'];
      if(digest==='challenge'){
        const nonce=auth.issue();
        if(!nonce)failure(429);
        res.setHeader('X-Emocio-Challenge',nonce);
      } else {
        if(!/^[\w-]{43}$/.test(digest) || !auth.authorize(h,Buffer.from(digest,'base64url')))failure(403);
        res.setHeader('X-Emocio-Authorized',digest);
      }
      return reply(204);
    }
    if(url==='/access'){
      if(!post || h.origin!==undefined)failure(403);
      const d=identities().find(d=>identityHash(d)===h['x-emocio-identity']);
      const grant=d && active(d);
      if(!grant)failure(403);
      res.setHeader('X-Emocio-Generation',grant.id);
      return reply(204);
    }
    if(url==='/enroll'){
      if(!post || h.origin!==undefined || req.headersDistinct.authorization?.length!==1)failure(403);
      const code=/^Bearer ([\w-]{43})$/.exec(h.authorization)?.[1];
      if(!code)failure(403);
      const record=await body(req,256);
      redeem(code,record);
      return reply(204);
    }
    const d=identities().find(d=>url.startsWith('/d/'+d.deviceId+'/'));
    if(!d || !active(d)){
      if(/^\/d\/[\w-]{22}\/(nonce|claim|stream|send|alive|detach|stop)$/.test(url) &&
          browserCors(req,res) && req.method==='OPTIONS')return reply(204);
      failure(403);
    }
    if(!channels.has(d.deviceId))channels.set(d.deviceId,createChannel({...d,production:true,managed:true,now:channelClock}));
    return channels.get(d.deviceId).handle(req,res);
  }
  const server=createServer({requestTimeout:10000,headersTimeout:8000,maxHeaderSize:8192},(req,res)=>{
    route(req,res).catch(err=>{
      if(res.headersSent)return res.destroy();
      res.writeHead(err.status||503).end();
    });
  });
  server.maxConnections=128;
  server.setTimeout(45000);
  return {server,lookupDevice,close(){
    for(const id of channels.keys())drop(id);
    sessions.clear();downloads.clear();server.close();server.closeAllConnections();db.close();
  }};
}
