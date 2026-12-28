// Fixture for EnrollmentAndroidTest. Only synthetic data on ADB-reversed loopback.
import {createHash, randomBytes} from 'node:crypto';
import {mkdtempSync,rmSync} from 'node:fs';
import {join} from 'node:path';
import {tmpdir} from 'node:os';
import {createProductionRelay} from './production-relay.mjs';

const code=randomBytes(32).toString('base64url');
const directory=mkdtempSync(join(tmpdir(),'emocio-avd-'));
const grants=[{sha256:createHash('sha256').update(code).digest('hex'),expires:Date.now()+900000}];
const relay=createProductionRelay({directory,grants});
const server=relay.server;
const [route]=server.listeners('request');
server.removeListener('request',route);
server.on('request',(req,res)=>{
  if(req.headers.host!=='127.0.0.1:19446'||req.headers.origin!==undefined) return res.writeHead(403).end();
  if(req.url==='/fixture')return res.writeHead(200,{'Cache-Control':'no-store'}).end(code);
  req.headers.host='relay.emocio.dev';
  req.headers['x-forwarded-proto']='https';
  route(req,res);
});
process.once('SIGTERM',()=>{relay.close();rmSync(directory,{recursive:true,force:true})});
server.listen(19446,'127.0.0.1');
