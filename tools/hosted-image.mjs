import {createHash,createPublicKey} from 'node:crypto';
import {readFileSync} from 'node:fs';
import {gzipSync} from 'node:zlib';
import {pathToFileURL} from 'node:url';

const term='app/src/main/assets/term/';
const image='node:24-alpine@sha256:deb5d6677935319519001805859a80efb24b45a7e9e291f574809f3b938eba6f';
const archive='908e66e04af6c8dc6b00dd3b54de088e2e81e5ed866284fd6c2fb3c2d1c7a3f6';
const source=file=>readFileSync(new URL('../'+file,import.meta.url));

export function filesFor(role) {
  if (role==='relay') return ['tools/sealed-relay.mjs'];
  if (role!=='ui') throw Error('Expected ui or relay');
  return ['tools/sealed-ui.mjs','tools/web/style.css',
    ...['index.html','client.js','workspace.js','crypto.js','sealed.css'].map(f=>'tools/sealed/'+f),
    ...['xterm.js','xterm.css','addon-fit.js','xterm-6.0.0.LICENSE','addon-fit-0.11.0.LICENSE'].map(f=>term+f)];
}

function pack(path,bytes) {
  return 'RUN echo '+gzipSync(bytes).toString('base64')+' | base64 -d | gzip -d > '+path;
}

// Coolify Dockerfile builds have no repository context. Only these inputs leave the workstation.
export function dockerfile(role,deviceId,spki) {
  const files=filesFor(role);
  const ui=role==='ui';
  const config={hosted:true};
  if (!ui) {
    if (Buffer.from(deviceId,'base64url').length!==16 ||
        Buffer.from(deviceId,'base64url').toString('base64url')!==deviceId) throw Error('Invalid device ID');
    const key=createPublicKey({type:'spki',format:'der',key:spki});
    if (key.asymmetricKeyType!=='ec'||key.asymmetricKeyDetails.namedCurve!=='prime256v1'||
        !key.export({format:'der',type:'spki'}).equals(spki)) throw Error('Expected public P-256 SPKI');
    config.deviceId=deviceId;
    config.publicKey=spki.toString('base64');
  }
  const start=[
    ui?"import {createSealedUI} from './tools/sealed-ui.mjs';":"import {createSealedRelay} from './tools/sealed-relay.mjs';",
    'const config='+JSON.stringify(config)+';',
    ui?'const server=createSealedUI(config); const close=()=>server.close();':'const {server,close}=createSealedRelay(config);',
    "process.once('SIGTERM',close);",
    "server.listen(3000,'0.0.0.0');"
  ].join('\n');
  const lines=['FROM '+image, 'WORKDIR /srv', 'RUN mkdir -p tools'];
  if (ui) {
    // Keep the build definition small. Verify both the npm archive and the exact vendored JS bytes.
    const jsHash=createHash('sha256').update(source(term+'xterm.js')).digest('hex');
    lines.push('RUN mkdir -p tools/web tools/sealed '+term,
      'ADD https://registry.npmjs.org/@xterm/xterm/-/xterm-6.0.0.tgz /tmp/xterm.tgz',
      'RUN echo "'+archive+'  /tmp/xterm.tgz" | sha256sum -c - && tar -xOz -f /tmp/xterm.tgz package/lib/xterm.js > '+term+'xterm.js && echo "'+jsHash+'  '+term+'xterm.js" | sha256sum -c -');
  }
  for(const file of files) if(file!==term+'xterm.js') lines.push(pack(file,source(file)));
  lines.push(pack('start.mjs',Buffer.from(start)),'USER node','EXPOSE 3000','CMD ["node","start.mjs"]');
  return lines.join('\n')+'\n';
}

if(process.argv[1] && import.meta.url===pathToFileURL(process.argv[1]).href) {
  const [role,idFile,keyFile]=process.argv.slice(2);
  process.stdout.write(role==='relay'?
    dockerfile(role,readFileSync(idFile).toString('base64url'),readFileSync(keyFile)):dockerfile(role));
}
