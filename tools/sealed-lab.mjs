import {createHash,createPublicKey} from 'node:crypto';
import {mkdirSync,writeFileSync} from 'node:fs';
import {labTls,prepareResources} from './remote-lab.mjs';

// Launch two separate processes. Each has its own ephemeral private key.
const mode=process.argv[2];
if (!['relay','ui'].includes(mode)) throw Error('Choose relay or ui');
const tls=labTls();
const pin=createHash('sha256').update(createPublicKey(tls.cert).export({format:'der',type:'spki'})).digest('base64');
const host='127.0.0.1';
if (mode==='relay') {
  const {createSealedRelay}=await import('./sealed-relay.mjs');
  const {server,close}=createSealedRelay(tls);
  server.listen(19443,host,()=>{
    prepareResources(tls.cert);
    console.log('Relay on loopback 19443. Test-only public SPKI:',pin);
  });
  process.once('SIGINT',close);
} else {
  const {createSealedUI}=await import('./sealed-ui.mjs');
  const server=createSealedUI(tls);
  server.listen(19444,host,()=>{
    mkdirSync('build/remote-lab',{recursive:true});
    writeFileSync('build/remote-lab/ui.pem',tls.cert);
    console.log('Trusted UI on loopback 19444. Test-only public SPKI:',pin);
  });
  process.once('SIGINT',()=>server.close());
}
