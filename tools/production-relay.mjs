// Single process per registry. Put the loopback listener behind a trusted HTTPS proxy.
import {createServer} from 'node:http';
import {createHash,randomUUID} from 'node:crypto';
import {readFileSync,writeFileSync,linkSync,unlinkSync,statSync} from 'node:fs';
import {join} from 'node:path';
import {pathToFileURL} from 'node:url';
import {createChannel} from './sealed-relay.mjs';

const host='relay.emocio.dev';
export function createProductionRelay({directory,grants}){
  if(!statSync(directory).isDirectory() || !Array.isArray(grants) || grants.length>128)
    throw Error('Expected a private directory and at most 128 invitations');
  const allowed=new Map(), devices=new Map(), keys=new Map();
  function register(record,digest,persist){
    const [deviceId,publicKey]=record.split('\n');
    if(record!==deviceId+'\n'+publicKey || !/^[A-Za-z0-9_-]{22}$/.test(deviceId) ||
        Buffer.from(deviceId,'base64url').toString('base64url')!==deviceId) return 400;
    const invitation=allowed.get(digest);
    if(!invitation) return 403;
    if(invitation.record) return invitation.record===record ? 204 : 403;
    if(devices.has(deviceId) || (persist && invitation.expires<=Date.now())) return 403;
    let channel;
    try {channel=createChannel({deviceId,publicKey,production:true})} catch {return 400}
    if(persist){
      const tmp=join(directory,randomUUID());
      try{
        writeFileSync(tmp,record,{flag:'wx',mode:0o600,flush:true});
        // Atomic no-replace commit. Only the public routing ID and public key go to disk.
        linkSync(tmp,join(directory,digest));
      } catch {
        channel.close();
        return 503;
      } finally {
        try{unlinkSync(tmp)}catch{}
      }
    }
    devices.set(deviceId,channel);
    keys.set(deviceId,publicKey);
    invitation.record=record;
    return 204;
  }
  function shutdown(){
    for(const channel of devices.values()) channel.close();
    devices.clear();
    keys.clear();
    allowed.clear();
  }
  try{
    for(const {sha256,expires} of grants){
      if(typeof sha256!=='string'||!/^[a-f0-9]{64}$/.test(sha256)||allowed.has(sha256)||!Number.isSafeInteger(expires))
        throw Error('Invalid invitation list');
      allowed.set(sha256,{expires});
      let record;
      try{record=readFileSync(join(directory,sha256),'utf8')}
      catch(e){if(e.code==='ENOENT')continue;throw e}
      if(register(record,sha256,false)!==204) throw Error('Invalid or duplicate device registration');
    }
  }catch(e){shutdown();throw e}

  async function route(req,res){
    const h=req.headers;
    res.setHeader('Cache-Control','no-store');
    const reply=status=>res.writeHead(status).end();
    if(req.url==='/healthz' && req.method==='GET') return res.writeHead(200).end('ok');
    if(h.host!==host || req.headersDistinct.host?.length!==1 || h['x-forwarded-proto']!=='https')return reply(403);
    if(req.url==='/enroll'){
      if(req.method!=='POST'||h.origin!==undefined||req.headersDistinct.authorization?.length!==1)return reply(403);
      const match=/^Bearer ([A-Za-z0-9_-]{43})$/.exec(h.authorization);
      if(!match)return reply(403);
      const digest=createHash('sha256').update(match[1]).digest('hex');
      if(!allowed.has(digest))return reply(403);
      let data='';
      for await(const chunk of req.iterator({destroyOnReturn:false})){
        if(data.length+chunk.length>256)return reply(413);
        data+=chunk.toString('latin1');
      }
      return reply(register(data,digest,true));
    }
    const id=/^\/d\/([A-Za-z0-9_-]{22})\//.exec(req.url)?.[1];
    const channel=devices.get(id);
    if(!channel)return reply(403);
    return channel.handle(req,res);
  }
  const server=createServer({requestTimeout:10000,headersTimeout:8000,connectionsCheckingInterval:1000,maxHeaderSize:8192},
    (req,res)=>route(req,res).catch(()=>res.destroy()));
  server.maxConnections=1024;
  server.setTimeout(45000);
  return {server,publicKeyFor:id=>keys.get(id),close(){shutdown();server.close();server.closeAllConnections()}};
}

if(process.argv[1] && import.meta.url===pathToFileURL(process.argv[1]).href){
  const relay=createProductionRelay({directory:process.argv[2],grants:JSON.parse(readFileSync(process.argv[3],'utf8'))});
  process.once('SIGTERM',relay.close);
  relay.server.listen(19445,'127.0.0.1');
}
