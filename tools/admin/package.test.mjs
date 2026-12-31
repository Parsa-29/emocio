import test from 'node:test';
import assert from 'node:assert/strict';
import {createHash,generateKeyPairSync,randomBytes,sign} from 'node:crypto';
import {join,basename} from 'node:path';
import {request} from 'node:http';
import {managedRelay} from './managed.mjs';
import {productionInstaller} from './installer.mjs';
import {tmpdir} from 'node:os';
import {mkdirSync,mkdtempSync,readFileSync,rmSync,symlinkSync,writeFileSync} from 'node:fs';
import {spawnSync} from 'node:child_process';
import {gzipSync,gunzipSync} from 'node:zlib';

function key(){
  const {publicKey,privateKey}=generateKeyPairSync('ec',{namedCurve:'prime256v1'});
  return {privateKey,publicKey:publicKey.export({type:'spki',format:'der'}).toString('base64')};
}
function feed(dir,version,privateKey,guest){
  const lines=['emocio-1 '+version];
  let file;
  for(const name of ['Image','initrd','linux.ext4','workspace.ext4','terminal.ext4']){
    const raw=name==='initrd'?guest:null;
    const payload=raw?gzipSync(raw):randomBytes(8);
    const digest=createHash('sha256').update(payload).digest('hex');
    const plain=raw||payload;
    lines.push([name,plain.length,createHash('sha256').update(plain).digest('hex'),
      payload.length,digest,plain.length].join(' '));
    file=join(dir,digest+'.'+name+'.acimg');
    writeFileSync(file,payload);
  }
  const body=lines.join('\n')+'\n';
  writeFileSync(join(dir,'catalog.txt'),body);
  writeFileSync(join(dir,'catalog.sig'),sign('sha256',Buffer.from(body),privateKey).toString('base64'));
  return file;
}
test('packaging emits production entrypoints only after checking all seven signed feeds',t=>{
  const root=mkdtempSync(join(tmpdir(),'emocio-pack-'));
  t.after(()=>rmSync(root,{recursive:true,force:true}));
  const home='Library/Application Support/Emocio/';
  for(const path of ['build/admin-check','build/emocio-pilot',home+'Admin',home+'Signing/v1','v1','v2','v3','v4','v5','v6','v7'])
    mkdirSync(join(root,path),{recursive:true});
  symlinkSync(new URL('../',import.meta.url),join(root,'tools'),'dir');
  const pin=key();
  writeFileSync(join(root,home+'Admin/public.spki'),key().publicKey);
  writeFileSync(join(root,home+'Signing/v1/catalog.spki'),pin.publicKey);
  for(const path of ['build/emocio-pilot/identity.json','build/admin-check/device.json'])
    writeFileSync(join(root,path),JSON.stringify({deviceId:randomBytes(16).toString('base64url'),publicKey:key().publicKey}));
  const v1=join(root,'v1'),v2=join(root,'v2'),v3=join(root,'v3'),v4=join(root,'v4'),v5=join(root,'v5'),v6=join(root,'v6'),v7=join(root,'v7');
  const files=[feed(v1,1,pin.privateKey),feed(v2,2,pin.privateKey),feed(v3,3,pin.privateKey),feed(v4,4,pin.privateKey),feed(v5,5,pin.privateKey),feed(v6,6,pin.privateKey),feed(v7,7,pin.privateKey)];
  const run=()=>spawnSync(process.execPath,['tools/admin/package.mjs'],{
    cwd:root,env:{HOME:root,RUNTIME_FEED:v1,RUNTIME_FEED_V2:v2,RUNTIME_FEED_V3:v3,RUNTIME_FEED_V4:v4,RUNTIME_FEED_V5:v5,RUNTIME_FEED_V6:v6,RUNTIME_FEED_V7:v7},encoding:'utf8'
  });
  const relay=join(root,'build/admin-check/relay.Dockerfile');
  const download=join(root,'build/admin-check/download.Dockerfile');
  for(const file of files){
    const bytes=readFileSync(file);
    writeFileSync(file,Buffer.alloc(bytes.length));
    writeFileSync(relay,'original');
    assert.notEqual(run().status,0);
    assert(readFileSync(relay,'utf8')==='original');
    writeFileSync(file,bytes);
  }
  const result=run();
  assert.equal(result.status,0,result.stderr);
  const entry=file=>gunzipSync(Buffer.from(readFileSync(file,'utf8').match(/RUN echo (\S+) .* > start.mjs/)[1],'base64')).toString();
  assert.match(readFileSync(relay,'utf8'),/> tools\/admin\/registry.mjs/);
  assert.match(entry(relay),/"selfService":true/);
  assert.match(entry(relay),/"production":true/);
  assert.match(entry(download),/productionInstaller/);
  assert.match(entry(download),/"roots":\["\/srv\/data\/v1","\/srv\/data\/v2","\/srv\/data\/v3","\/srv\/data\/v4","\/srv\/data\/v5","\/srv\/data\/v6","\/srv\/data\/v7"\]/);
  assert(!entry(download).includes('publicKey'));
  // Exercise the emitted imports from the container's working directory.
  const image=join(root,'image');
  for(const [,payload,name] of readFileSync(download,'utf8').matchAll(/^RUN echo (\S+) .* > (\S+)$/gm)){
    const file=join(image,name);
    mkdirSync(join(file,'..'),{recursive:true});
    const bytes=gunzipSync(Buffer.from(payload,'base64'));
    if(name==='start.mjs'){
      writeFileSync(file,bytes.toString().replaceAll('/srv/data',root)
        .replace('.listen(3000);',".listen(0,'127.0.0.1',function(){this.close()});"));
    }else writeFileSync(file,bytes);
  }
  const boot=spawnSync(process.execPath,['start.mjs'],{cwd:image,encoding:'utf8',timeout:10000});
  assert.equal(boot.status,0,boot.stderr);

});

test('loopback relay and installer serve v7 catalog plus signed object ranges from all seven feeds',async t=>{
  const directory=mkdtempSync(join(tmpdir(),'emocio-download-'));
  t.after(()=>rmSync(directory,{recursive:true,force:true}));
  const roots=['v1','v2','v3','v4','v5','v6','v7'].map(v=>join(directory,v));
  const pin=key();
  const files=roots.map((root,i)=>{
    mkdirSync(root);
    return feed(root,i+1,pin.privateKey);
  });
  const devices=[key(),key()].map(pair=>({...pair,deviceId:randomBytes(16).toString('base64url')}));
  const config={directory,devices,admin:key().publicKey};
  managedRelay(config).close();
  const relay=managedRelay({...config,production:true,selfService:true});
  await new Promise(resolve=>relay.server.listen(0,'127.0.0.1',resolve));
  t.after(()=>relay.close());
  const call=(server,host,method,path,headers={})=>new Promise((resolve,reject)=>{
    const req=request({host:'127.0.0.1',port:server.address().port,method,path,
      headers:{host,'x-forwarded-proto':'https',...headers}},res=>{
      const bytes=[];
      res.on('data',b=>bytes.push(b));
      res.on('end',()=>resolve({status:res.statusCode,headers:new Headers(res.headers),data:Buffer.concat(bytes)}));
    });
    req.on('error',reject);
    req.end();
  });
  const {deviceId,privateKey}=devices[0];
  const installer=await productionInstaller({roots,pin:pin.publicKey,pilotId:deviceId},(url,options)=>{
    const target=new URL(url);
    return call(relay.server,target.host,options.method,target.pathname,options.headers);
  });
  await new Promise(resolve=>installer.listen(0,'127.0.0.1',resolve));
  t.after(()=>installer.close());
  const host='download.emocio.dev';
  async function read(path,range=''){
    const nonce=await call(installer,host,'POST','/challenge');
    assert.equal(nonce.status,200);
    const digest=createHash('sha256').update(['GET',path,range].join('\n')).digest('base64url');
    const msg=['Emocio/open/v1',host,deviceId,nonce.data.toString(),digest].join('\n');
    return call(installer,host,'GET',path,{'x-device-challenge':nonce.data.toString(),
      'x-device-signature':sign('sha256',Buffer.from(msg),privateKey).toString('base64url'),...(range?{range}:{})});
  }
  assert.equal((await call(installer,host,'GET','/catalog.txt')).status,403);
  for(const name of ['catalog.txt','catalog.sig']){
    const response=await read('/'+name);
    assert.equal(response.status,200);
    assert.deepEqual(response.data,readFileSync(join(roots.at(-1),name)));
  }
  for(const file of files){
    const response=await read('/'+basename(file),'bytes=3-');
    assert.equal(response.status,206);
    assert.deepEqual(response.data,readFileSync(file).subarray(3));
  }
});

test('installer requires exactly catalogs 1, 2, 3, 4, 5, 6 and 7 in that order',async t=>{
  const directory=mkdtempSync(join(tmpdir(),'emocio-versions-'));
  t.after(()=>rmSync(directory,{recursive:true,force:true}));
  const pin=key(),pilotId=randomBytes(16).toString('base64url');
  const [v1,v2,v3,v4,v5,v6,v7]=[1,2,3,4,5,6,7].map(version=>{
    const dir=join(directory,'v'+version);
    mkdirSync(dir);
    feed(dir,version,pin.privateKey);
    return dir;
  });
  for(const roots of [[v1,v2],[v1,v3],[v1,v2,v4],[v1,v3,v2],[v2,v3,v4],[v1,v2,v3],[v1,v3,v2,v4],[v1,v2,v3,v5],[v1,v2,v3,v4],[v1,v2,v3,v5,v4],[v1,v2,v3,v4,v6],[v1,v2,v3,v4,v5],[v1,v2,v3,v4,v6,v5],[v1,v2,v3,v4,v5,v6],[v1,v2,v3,v4,v5,v7,v6]]){
    await assert.rejects(productionInstaller({roots,pin:pin.publicKey,pilotId}),/catalog|version/i);
  }
});

test('release preflight accepts only catalog 7 and rejects lab inputs without a build',t=>{
  const root=mkdtempSync(join(tmpdir(),'emocio-preflight-'));
  t.after(()=>rmSync(root,{recursive:true,force:true}));
  symlinkSync(new URL('../',import.meta.url),join(root,'tools'),'dir');
  const pin=key();
  const run=dir=>spawnSync('sh',['tools/release.sh','check-feed'],{
    cwd:root,env:{HOME:root,PATH:process.env.PATH,RUNTIME_FEED:dir,RUNTIME_PUBLIC_KEY:pin.publicKey},encoding:'utf8'
  });
  for(const version of [1,2,3,4,5,6,7,8]){
    const dir=join(root,'v'+version);
    mkdirSync(dir);
    let guest;
    if(version===7){
      const archive=spawnSync('cpio',['-o','-H','newc'],{
        cwd:new URL('../../lab/linux/',import.meta.url),input:'terminal.py\n'
      });
      assert.equal(archive.status,0);
      feed(dir,version,pin.privateKey,archive.stdout);
      assert.notEqual(run(dir).status,0,'A monitor without the current workspace helpers is incomplete');
      const stage=join(root,'helpers');
      mkdirSync(stage);
      const helpers=['terminal.py','terminal.sh','desk.py','project_env.py','portable.py','emocio','project-user.py','project_sync.py','supervisor.py','harness.py','container_check.py'];
      for(const name of helpers){
        const src=name==='harness.py'?'../harness/migrate.py':'../../lab/linux/'+name;
        writeFileSync(join(stage,name),readFileSync(new URL(src,import.meta.url)));
      }
      const stale=spawnSync('cpio',['-o','-H','newc'],{cwd:stage,input:helpers.slice(0,-1).join('\n')+'\n'});
      assert.equal(stale.status,0);
      feed(dir,version,pin.privateKey,stale.stdout);
      assert.notEqual(run(dir).status,0,'Reject missing container CPU limiter');
      const complete=spawnSync('cpio',['-o','-H','newc'],{cwd:stage,input:helpers.join('\n')+'\n'});
      assert.equal(complete.status,0);
      guest=complete.stdout;
      feed(dir,version,pin.privateKey,gzipSync(Buffer.from('invalid guest')));
      assert.notEqual(run(dir).status,0,'Reject a signed catalog with a stale monitor');
    }
    const image=feed(dir,version,pin.privateKey,guest);
    const result=run(dir);
    if(version===7){
      assert.equal(result.status,0,result.stderr);
      const original=readFileSync(image);
      writeFileSync(image,Buffer.alloc(original.length));
      assert.notEqual(run(dir).status,0);
      writeFileSync(image,original);
      writeFileSync(join(dir,'public.txt'),pin.publicKey);
      assert.notEqual(run(dir).status,0);
    } else {
      assert.notEqual(result.status,0);
      assert.match(result.stderr,/catalog version/i);
      if(version===1){
        // Rehearsal deliberately allows a disposable older lab catalog.
        writeFileSync(join(dir,'public.txt'),pin.publicKey);
        const lab=spawnSync(process.execPath,['tools/runtime/origin.mjs','--check',dir],{
          cwd:root,env:{HOME:root,RUNTIME_PUBLIC_KEY:pin.publicKey},encoding:'utf8'
        });
        assert.equal(lab.status,0,lab.stderr);
      }
    }
  }
});
