import {readFileSync as read,writeFileSync as write} from 'node:fs';
import {gzipSync} from 'node:zlib';
import {join,resolve} from 'node:path';

import {pilotRelay,pilotDownload} from './pilot.mjs';
const dir=resolve('build/emocio-pilot');
const id=JSON.parse(read(join(dir,'identity.json')));
const pin=process.env.RUNTIME_PUBLIC_KEY;
const from='FROM node:24-alpine@sha256:deb5d6677935319519001805859a80efb24b45a7e9e291f574809f3b938eba6f';
if(!/^FROM node:24-alpine@sha256:[a-f0-9]{64}$/.test(from))throw Error('base');
const pack=(path,data)=>'RUN echo '+gzipSync(data).toString('base64')+' | base64 -d | gzip -d > '+path;
for(const name of ['relay','download']){
 const start="import {pilotRelay,pilotDownload} from './tools/runtime/pilot.mjs';\nconst identity="+JSON.stringify(id)+";\n"+
 (name==='relay'?'pilotRelay(identity)':"(await pilotDownload(identity,'"+pin+"','/srv/data/v1'))")+".listen(3000);";
 const server=name==='relay'?pilotRelay(id):await pilotDownload(id,pin,process.env.RUNTIME_FEED);
 await new Promise(ok=>server.listen(0,'127.0.0.1',ok));
 for(const [path,expected] of [['healthz',200],['catalog.txt',403],['enroll',403]]){
  const res=await fetch('http://127.0.0.1:'+server.address().port+'/'+path,{headers:{connection:'close'}});
  if(res.status!==expected) throw Error(path);
 }
 server.close();
 const files=['tools/sealed-relay.mjs','tools/runtime/pilot.mjs','tools/runtime/origin.mjs'];
 const df=[from,'WORKDIR /srv','RUN mkdir -p tools/runtime',...files.map(path=>pack(path,read(path))),pack('start.mjs',start),'USER node','EXPOSE 3000','CMD ["node","start.mjs"]',''].join('\n');
 write(join(dir,name+'.Dockerfile'),df);
 console.log(name,'gate preflight passed');
}
