// Synthetic, loopback-only onboarding. The forwarded ports never serve the admin API.
import {generateKeyPairSync,randomBytes,sign} from 'node:crypto';
import {once} from 'node:events';
import {createReadStream,fstatSync,mkdtempSync,readFileSync,rmSync} from 'node:fs';
import {createServer,request,ServerResponse} from 'node:http';
import {createServer as httpsServer} from 'node:https';
import {tmpdir} from 'node:os';
import {join} from 'node:path';
import {pipeline} from 'node:stream';
import {pathToFileURL} from 'node:url';
import {managedRelay} from '../admin/managed.mjs';
import {selfServiceGate} from '../admin/installer.mjs';
import {origin} from './origin.mjs';
import {labTls,prepareResources} from '../remote-lab.mjs';

const loopback='127.0.0.1',host='relay.emocio.dev';
const cut=4194304;
async function listen(server,port){
  server.listen(port,loopback);
  await once(server,'listening');
}

function ticket(privateKey){
  const claims=Date.now()+'.'+randomBytes(24).toString('base64url');
  const message=Buffer.from('Emocio/admin/v1\nhttps://'+host+'\n'+claims);
  return claims+'.'+sign('sha256',message,privateKey).toString('base64url');
}

// The operator never shares the forwarded device ports. Accept only our local origin.
function operator(server){
  const [route]=server.listeners('request');
  const panel=createServer((req,res)=>{
    const h=req.headers, authority=loopback+':'+panel.address().port;
    if(h.host!==authority || req.headersDistinct.host?.length!==1 ||
       !(req.url==='/admin' || req.url.startsWith('/admin/')) ||
       (req.method==='POST' && h.origin!=='http://'+authority) ||
       (h.origin!==undefined && h.origin!=='http://'+authority))return res.writeHead(403).end();
    h.host=host;
    h['x-forwarded-proto']='https';
    if(h.origin)h.origin='https://'+host;
    route(req,res);
  });
  return panel;
}

async function issue(server,privateKey){
  // Use the real signed operator flow before attaching any emulator-facing routes.
  await listen(server,0);
  let cookie='';
  function post(action,value){
    const headers={host,'x-forwarded-proto':'https',origin:'https://'+host,cookie,
      'x-emocio-admin':'1','content-type':'application/json'};
    return new Promise((resolve,reject)=>{
      const req=request({host:loopback,port:server.address().port,agent:false,
        path:'/admin/api/'+action,method:'POST',headers},res=>{
        let text='';
        res.on('data',b=>{text+=b});
        res.on('error',reject);
        res.on('end',()=>{
          if(res.statusCode!==200)return reject(Error('Local '+action+' failed'));
          if(action==='login')cookie=res.headers['set-cookie']?.[0].split(';')[0]??'';
          resolve(text);
        });
      });
      req.on('error',reject);
      req.end(JSON.stringify(value));
    });
  }
  await post('login',{ticket:ticket(privateKey)});
  const invitation=JSON.parse(await post('invite',{minutes:10}));
  await post('logout',{});
  const closed=once(server,'close');
  server.close();
  server.closeAllConnections();
  await closed;
  return invitation;
}

function local(server,domain,invitation){
  const [route]=server.listeners('request');
  server.removeListener('request',route);
  server.on('request',(req,res)=>{
    res.setHeader('Cache-Control','no-store');
    const h=req.headers;
    if(h.host!==loopback+':'+server.address().port || h.origin!==undefined ||
       req.headersDistinct.host?.length!==1 || h['sec-fetch-site']!==undefined)
      return res.writeHead(403).end();
    if(invitation){
      if(req.method==='GET' && req.url==='/fixture'){
        if(!invitation.code || Date.now()>=invitation.expires)return res.writeHead(410).end();
        res.end(invitation.code);
        invitation.code=null;
        return;
      }
      if(req.url!=='/healthz' && req.url!=='/enroll' && !req.url.startsWith('/d/'))
        return res.writeHead(403).end();
    }
    h.host=domain;
    h['x-forwarded-proto']='https';
    route(req,res);
  });
}

// Confine the origin translation to the AVD harness. The managed relay still
// checks its normal browser origin and only the Android port can enroll.
function browserProxy(server,tls){
  const [route]=server.listeners('request');
  const ui='https://127.0.0.1:19444', production='https://app.emocio.dev';
  class LabResponse extends ServerResponse {
    setHeader(name,value){
      return super.setHeader(name,name.toLowerCase()==='access-control-allow-origin' && value===production?ui:value);
    }
  }
  const proxy=httpsServer({...tls,ServerResponse:LabResponse,requestTimeout:10000,headersTimeout:8000},(req,res)=>{
    const h=req.headers;
    if(h.host!==loopback+':'+proxy.address().port || req.headersDistinct.host?.length!==1 ||
       h.origin!==ui || !['POST','OPTIONS'].includes(req.method) ||
       !/^\/d\/[\w-]{22}\/(nonce|claim|stream|send|alive|detach|stop)$/.test(req.url))
      return res.writeHead(403).end();
    h.host=host;
    h.origin=production;
    h['x-forwarded-proto']='https';
    route(req,res);
  });
  return proxy;
}

export async function startOnboarding({feed='build/onboarding-feed',relayPort=19446,downloadPort=18791,browserPort,interrupt=false,interactive=false}={}){
  const pin=readFileSync(join(feed,'public.txt'),'utf8').trim();
  const {publicKey,privateKey}=generateKeyPairSync('ec',{namedCurve:'prime256v1'});
  const admin=publicKey.export({format:'der',type:'spki'}).toString('base64');
  const directory=mkdtempSync(join(tmpdir(),'emocio-onboarding-'));
  let service,download,panel,browser,cert,closed=false;
  function close(){
    if(closed)return;
    closed=true;
    panel?.close();
    panel?.closeAllConnections();
    browser?.close();
    browser?.closeAllConnections();
    download?.close();
    download?.closeAllConnections();
    service?.close();
    rmSync(directory,{recursive:true,force:true});
  }
  try {
    service=managedRelay({directory,admin,selfService:true});
    const gate=selfServiceGate(service.lookupDevice);
    let linux,size;
    download=await origin([feed],pin,async(req,res)=>{
      if(!await gate(req,res))return false;
      if(req.url===linux && req.method==='GET'){
        if(interrupt && !req.headers.range){
          interrupt=false;
          // Advertise the real size, then close cleanly after the prefix has flushed.
          res.writeHead(200,{'Content-Length':size,Connection:'close','Content-Type':'application/octet-stream'});
          pipeline(createReadStream(join(feed,linux.slice(1)),{end:cut-1}),res,err=>{
            if(!err)console.log('Linux interrupted at '+cut);
          });
          return false;
        }
        if(req.headers.range==='bytes='+cut+'-')res.once('finish',()=>{
          if(res.statusCode===206)console.log('Linux resumed at '+cut);
        });
      }
      return true;
    });
    if(interrupt){
      const row=readFileSync(join(feed,'catalog.txt'),'utf8').split('\n').find(r=>r.startsWith('linux.ext4 '));
      const [,,,length,digest]=row.split(' ');
      if(!/^[a-f0-9]{64}$/.test(digest) || !(Number(length)>cut))throw Error('Invalid interruption fixture');
      linux='/'+digest+'.linux.ext4.acimg';
      size=Number(length);
    }
    const relay=service.server;
    if(interactive){
      panel=operator(relay);
      await listen(panel,0);
    }
    const invitation=interactive?{}:await issue(relay,privateKey);
    if(browserPort!==undefined){
      const tls=labTls();
      cert=tls.cert;
      browser=browserProxy(relay,tls);
      await listen(browser,browserPort);
    }
    local(relay,host,invitation);
    local(download,'download.emocio.dev');
    await listen(download,downloadPort);
    await listen(relay,relayPort);
    return {relay,download,browser,cert,close,login:panel?{port:panel.address().port,ticket:ticket(privateKey)}:undefined};
  } catch(err){
    close();
    throw err;
  }
}

if(process.argv[1] && import.meta.url===pathToFileURL(process.argv[1]).href){
  const mode=process.argv[2], check=mode==='--check-panel';
  const interactive=mode==='--panel'||check;
  const browser=mode==='--browser';
  if(process.argv.length>3 || mode && !interactive && !browser && mode!=='--interrupt-once')throw Error('Unexpected argument');
  if(interactive && ![0,1].every(fd=>fstatSync(fd).isFIFO() || fstatSync(fd).isSocket()))
    throw Error('Use the private launcher');
  const services=await startOnboarding({interactive,interrupt:mode==='--interrupt-once',
    ...(browser?{feed:'build/runtime-feed',browserPort:19443}:{}),
    ...(check?{relayPort:0,downloadPort:0}:{})});
  if(browser)prepareResources(services.cert);
  process.once('SIGTERM',services.close);
  process.once('SIGINT',services.close);
  if(interactive){
    process.stdin.on('end',services.close).resume();
    process.once('SIGTERM',()=>process.stdin.destroy());
    process.stdout.write(JSON.stringify(services.login)+'\n');
  } else console.log(browser?'AVD listeners and browser relay ready':'Both AVD listeners ready');
}
