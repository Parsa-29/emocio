// Private origin. Put an HTTPS reverse proxy in front. Mount version directories read-only.
import {createServer} from 'node:http';
import {createHash,createPublicKey,verify} from 'node:crypto';
import {createReadStream,existsSync,realpathSync} from 'node:fs';
import {lstat,readFile} from 'node:fs/promises';
import {join} from 'node:path';
import {pipeline} from 'node:stream';
import {pathToFileURL} from 'node:url';

// Retained signed repair objects, oldest first. Only the last catalog is advertised.
export const releaseCatalogs=Object.freeze([1,2,3,4,5,6,7]);

const names=['Image','initrd','linux.ext4','workspace.ext4','terminal.ext4'];
async function metadata(root,name){
  const path=join(root,name);
  const stat=await lstat(path);
  if(!stat.isFile() || stat.size>4096) throw Error('Invalid metadata');
  return readFile(path);
}

export async function origin(roots,pin,gate,requiredVersions){
  if(requiredVersions && (roots.length!==requiredVersions.length || roots.some(root=>!root)))
    throw Error('Expected catalog versions '+requiredVersions.join(', '));
  const key=createPublicKey({format:'der',type:'spki',key:Buffer.from(pin,'base64')});
  if(!roots.length || key.asymmetricKeyDetails?.namedCurve!=='prime256v1' ||
      key.export({format:'der',type:'spki'}).toString('base64')!==pin) throw Error('Invalid release pin or directory list');
  const objects=new Map();
  let version=0n;
  // Old catalogs stay private. Their objects must remain addressable for repairs.
  for(const [index,root] of roots.entries()){
    const body=await metadata(root,'catalog.txt');
    const sig=await metadata(root,'catalog.sig');
    const encoded=sig.toString().replace(/\n$/,'');
    const signature=Buffer.from(encoded,'base64');
    if(signature.toString('base64')!==encoded || encoded.length+1+body.length>4096 ||
        !verify('sha256',body,key,signature)) throw Error('Invalid signature');
    if(!body.toString().endsWith('\n') || body.includes(13)) throw Error('Invalid catalog line endings');
    const [head,...rows]=body.toString().slice(0,-1).split('\n');
    const v=/^emocio-1 ([1-9]\d{0,18})$/.exec(head);
    if(!v || BigInt(v[1])<=version || BigInt(v[1])>9223372036854775807n) throw Error('Invalid version order');
    version=BigInt(v[1]);
    if(requiredVersions && version!==BigInt(requiredVersions[index]))
      throw Error('Expected signed runtime catalog version '+requiredVersions[index]);
    if(rows.length!==names.length) throw Error('Invalid image count');
    for(const [i,row] of rows.entries()){
      const [name,plain,hash,size,digest,allocated]=row.split(' ');
      if(row.split(' ').length!==6 || name!==names[i] ||
          ![hash,digest].every(h=>/^[a-f0-9]{64}$/.test(h)) ||
          ![size,plain,allocated].every(n=>/^[1-9]\d*$/.test(n) && +n<=2147483648) ||
          +allocated>+plain) throw Error('Invalid catalog row');
      const file=digest+'.'+name+'.acimg';
      const path=join(root,file);
      const stat=await lstat(path);
      if(!stat.isFile() || stat.size!==+size) throw Error('Invalid image length or type');
      const sum=createHash('sha256');
      for await(const chunk of createReadStream(path)) sum.update(chunk);
      if(sum.digest('hex')!==digest) throw Error('Image digest mismatch');
      objects.set('/'+file,{path,size:+size});
    }
    objects.set('/catalog.txt',{body,size:body.length});
    objects.set('/catalog.sig',{body:sig,size:sig.length});
  }
  const server=createServer({headersTimeout:8000,requestTimeout:15000},async(req,res)=>{
    try {
      if(gate && !(await gate(req,res))) return;
    } catch {
      if(!res.headersSent) res.writeHead(503).end();
      else res.destroy();
      return;
    }
    if(res.destroyed) return;
    const item=objects.get(req.url);
    if(!item || !['GET','HEAD'].includes(req.method)){res.writeHead(404).end();return;}
    const {size,path,body}=item;
    res.setHeader('Content-Type','application/octet-stream');
    res.setHeader('X-Content-Type-Options','nosniff');
    res.setHeader('Cache-Control',gate?'private, no-store, no-transform':body?'no-store':'public, max-age=31536000, immutable, no-transform');
    let start=0,end=size-1;
    if(path) res.setHeader('Accept-Ranges','bytes');
    if(path && req.headers.range!==undefined){
      const match=/^bytes=(\d{1,10})-(\d{0,10})$/.exec(req.headers.range);
      if(match){
        start=Number(match[1]);
        if(match[2]) end=Math.min(end,Number(match[2]));
      }
      if(!match || start>end){res.writeHead(416,{'Content-Range':'bytes */'+size}).end();return;}
      res.statusCode=206;
      res.setHeader('Content-Range','bytes '+start+'-'+end+'/'+size);
    }
    res.setHeader('Content-Length',end-start+1);
    if(req.method==='HEAD') return res.end();
    if(body) return res.end(body);
    pipeline(createReadStream(path,{start,end}),res,err=>{if(err)res.destroy();});
  });
  server.maxConnections=128;
  server.setTimeout(60000);
  return server;
}

// A symlinked tools directory must still execute the verification CLI.
if(process.argv[1] && existsSync(process.argv[1]) &&
   import.meta.url===pathToFileURL(realpathSync(process.argv[1])).href){
  const release=process.argv[2]==='--check-release';
  const check=release || process.argv[2]==='--check';
  const server=await origin(process.argv.slice(check?3:2),process.env.RUNTIME_PUBLIC_KEY,undefined,
    release?releaseCatalogs.slice(-1):undefined);
  if(check) process.exit(0);
  server.listen(18792,'127.0.0.1',()=>console.log('Verified runtime origin ready on loopback'));
}
