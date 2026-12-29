import {readFileSync as read,writeFileSync as write,mkdtempSync,rmSync} from 'node:fs';
import {gzipSync} from 'node:zlib';
import {join,resolve} from 'node:path';
import {homedir,tmpdir} from 'node:os';
import {managedRelay} from './managed.mjs';
import {releaseCatalogs} from '../runtime/origin.mjs';
import {productionInstaller} from './installer.mjs';

const dir=resolve('build/admin-check');
const home=join(homedir(),'Library/Application Support/Emocio');
const publicValue=path=>read(join(home,path),'utf8').trim();
const admin=publicValue('Admin/public.spki');
const pin=publicValue('Signing/v1/catalog.spki');
const devices=['build/emocio-pilot/identity.json',join(dir,'device.json')].map(path=>{
  const {deviceId,publicKey}=JSON.parse(read(path));
  return {deviceId,publicKey};
});
const feeds=releaseCatalogs.map(version=>process.env[version===1?'RUNTIME_FEED':'RUNTIME_FEED_V'+version]);
const from='FROM node:24-alpine@sha256:deb5d6677935319519001805859a80efb24b45a7e9e291f574809f3b938eba6f';
const pack=(path,data)=>'RUN echo '+gzipSync(data).toString('base64')+' | base64 -d | gzip -d > '+path;
const temporary=mkdtempSync(join(tmpdir(),'emocio-'));
const artifacts=new Map();
try {
  // Exercise the actual upgrade path only against disposable pilot state.
  managedRelay({directory:temporary,devices,admin}).close();
  for(const name of ['relay','download']){
    const relay=name==='relay';
    const config=relay?{directory:'/srv/registrations',devices,admin,selfService:true,production:true}:
      {roots:releaseCatalogs.map(version=>'/srv/data/v'+version),pilotId:devices[0].deviceId,pin};
    const local=relay?managedRelay({...config,directory:temporary}):
      await productionInstaller({...config,roots:feeds},async()=>null);
    const server=relay?local.server:local;
    try {
      await new Promise(ok=>server.listen(0,'127.0.0.1',ok));
      for(const [path,expected] of [['healthz',200],['catalog.txt',403],['enroll',403],['admin/api/state',403]]){
        const res=await fetch('http://127.0.0.1:'+server.address().port+'/'+path,{headers:{connection:'close'}});
        if(res.status!==expected)throw Error(path);
      }
    } finally {local.close()}
    const files=['tools/sealed-relay.mjs',...(relay?
      ['tools/admin/registry.mjs','tools/admin/managed.mjs','tools/admin/index.html','tools/admin/client.js','tools/admin/style.css']:
      ['tools/runtime/pilot.mjs','tools/runtime/origin.mjs','tools/admin/installer.mjs'])];
    const args=JSON.stringify(config);
    const start=relay?
      `import {managedRelay} from './tools/admin/managed.mjs';
process.umask(0o077);
const service=managedRelay(${args});
service.server.listen(3000);
process.once('SIGTERM',()=>service.close());`:
      `import {productionInstaller} from './tools/admin/installer.mjs';
(await productionInstaller(${args})).listen(3000);`;
    const df=[from,'WORKDIR /srv','RUN mkdir -p tools/runtime tools/admin'+(relay?
      ' /srv/registrations && chown node:node /srv/registrations && chmod 700 /srv/registrations':''),
      ...files.map(path=>pack(path,read(path))),pack('start.mjs',start),
      'USER node','EXPOSE 3000','CMD ["node","start.mjs"]',''].join('\n');
    artifacts.set(join(dir,name+'.Dockerfile'),df);
    console.log(name,'gate preflight passed');
  }
  for(const [file,df] of artifacts)write(file,df);
} finally {rmSync(temporary,{recursive:true})}
