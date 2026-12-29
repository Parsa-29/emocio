import {createHash} from 'node:crypto';
import {createServer} from 'node:http';
import {registration,createChannel} from '../sealed-relay.mjs';
import {origin} from './origin.mjs';

export function pilotGate({deviceId,publicKey},now=()=>performance.now()){
  const host='download.emocio.dev';
  const auth=registration(deviceId,publicKey,now,host);
  return (req,res)=>{
    const {method,url,headers:h}=req;
    res.setHeader('Cache-Control','private, no-store, no-transform');
    function stop(code,body=''){res.writeHead(code).end(body);return false;}
    if(method==='GET' && url==='/healthz') return stop(200,'ok');
    if(h.host!==host || h['x-forwarded-proto']!=='https' || h.origin!==undefined) return stop(403);
    if(method==='POST' && url==='/challenge'){
      const nonce=auth.issue();
      return nonce?stop(200,nonce):stop(429);
    }
    const digest=createHash('sha256').update(['GET',url,h.range??''].join('\n')).digest();
    return (method==='GET' && auth.authorize(h,digest)) || stop(403);
  };
}

export function pilotDownload(identity,pin,root){
  return origin([root],pin,pilotGate(identity));
}

export function pilotRelay({deviceId,publicKey}){
  const channel=createChannel({deviceId,publicKey,production:true});
  const server=createServer({requestTimeout:10000,headersTimeout:8000,maxHeaderSize:8192},(req,res)=>{
    if(req.url!=='/healthz' && !req.url.startsWith('/d/'+deviceId+'/')){
      res.writeHead(403,{'Cache-Control':'no-store'}).end();
      return;
    }
    channel.handle(req,res).catch(()=>res.destroy());
  });
  server.on('close',()=>channel.close());
  server.maxConnections=32;
  server.setTimeout(45000);
  return server;
}
