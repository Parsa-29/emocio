import {execFileSync} from 'node:child_process';
import {existsSync, mkdirSync, writeFileSync} from 'node:fs';

import {pathToFileURL} from 'node:url';
import {createGateway} from './remote-gateway.mjs';

// Test certificate only. The key never leaves the test process tree.
export function labTls() {
  const brew = '/opt/homebrew/opt/openssl@3/bin/openssl';
  const openssl = existsSync(brew) ? brew : 'openssl';
  const key = execFileSync(openssl,['genrsa','2048']);
  const cert = execFileSync(openssl,['req','-new','-x509','-key','/dev/stdin','-days','1',
    '-subj','/CN=Emocio emulator test','-addext','subjectAltName=IP:10.0.2.2,IP:127.0.0.1',
    '-addext','basicConstraints=critical,CA:TRUE'],{input:key});
  return {key,cert};
}

export function prepareResources(cert) {
  const res = 'build/remote-lab/res';
  for (const dir of ['raw','xml']) mkdirSync(res+'/'+dir,{recursive:true});
  writeFileSync(res+'/raw/lab_relay.pem',cert);
  writeFileSync(res+'/xml/remote_lab.xml',`<network-security-config>
  <base-config cleartextTrafficPermitted="false"/>
  <domain-config cleartextTrafficPermitted="false">
    <domain includeSubdomains="false">10.0.2.2</domain>
    <trust-anchors><certificates src="@raw/lab_relay"/></trust-anchors>
  </domain-config>
</network-security-config>`);
}

if (process.argv[1] && import.meta.url === pathToFileURL(process.argv[1]).href) {
  if (!process.stdout.isTTY) throw Error('Use an interactive lab terminal');
  const tls = labTls();
  prepareResources(tls.cert);
  const origin = 'https://127.0.0.1:18443';
  const deviceOrigin = 'https://10.0.2.2:18443';
  console.log('Build and install with -PremoteLab now. Press Enter when the Android dialog is ready.');
  process.stdin.once('data',()=>{
    process.stdin.pause();
    const {server,enrollment,revoke} = createGateway({...tls,origin,deviceOrigin});
    server.once('revoked',()=>server.close());
    process.once('SIGINT',()=>revoke());
    server.listen(18443,'127.0.0.1',()=>{
      console.log('Android %s   Browser %s   Setup code %s',deviceOrigin,origin,enrollment);
    });
  });
}
