// Disposable single-AVD fixture. No hosted domains, production identities or production feed.
import {createHash,randomBytes} from 'node:crypto';
import {mkdtempSync,readFileSync,rmSync} from 'node:fs';
import {join} from 'node:path';
import {tmpdir} from 'node:os';
import {once} from 'node:events';
import {enrolledServices} from './enrollment.mjs';

const root='build/runtime-feed';
const pin=readFileSync(join(root,'public.txt'),'utf8').trim();
const directory=mkdtempSync(join(tmpdir(),'emocio-enrollment-'));
let code=randomBytes(32).toString('base64url');
const grant={sha256:createHash('sha256').update(code).digest('hex'),expires:Date.now()+600000};
const services=await enrolledServices({directory,grants:[grant],roots:[root],pin});
process.once('SIGTERM',()=>{
  services.close();
  rmSync(directory,{recursive:true,force:true});
});
async function local(server,port,host){
  const [route]=server.listeners('request');
  server.removeListener('request',route);
  server.on('request',(req,res)=>{
    res.setHeader('Cache-Control','no-store');
    if(req.headers.host!=='127.0.0.1:'+port || req.headers.origin!==undefined) return res.writeHead(403).end();
    if(port===19446 && req.url==='/fixture' && req.method==='GET'){
      if(!code || Date.now()>=grant.expires)return res.writeHead(410).end();
      res.end(code);
      code=null;
      return;
    }
    req.headers.host=host;
    req.headers['x-forwarded-proto']='https';
    route(req,res);
  });
  server.listen(port,'127.0.0.1');
  await once(server,'listening');
}
await local(services.relay,19446,'relay.emocio.dev');
await local(services.download,18791,'download.emocio.dev');
console.log('Both AVD listeners ready');
