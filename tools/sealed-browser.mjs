import {spawn} from 'node:child_process';
import {createHash,createPublicKey} from 'node:crypto';
import {once} from 'node:events';
import {readFileSync, mkdtempSync, rmSync} from 'node:fs';
import {tmpdir} from 'node:os';
import {join} from 'node:path';
import {connect} from 'node:tls';
import {pathToFileURL} from 'node:url';

export function browserArgs(pins,profile) {
  if (pins.length!==2 || new Set(pins).size!==2 ||
      pins.some(p=>Buffer.from(p,'base64').length!==32 || Buffer.from(p,'base64').toString('base64')!==p)) {
    throw Error('Expected two different SHA-256 SPKI pins');
  }
  return ['--user-data-dir='+profile,'--no-first-run','--no-default-browser-check','--incognito',
    '--ignore-certificate-errors-spki-list='+pins.join(','),'https://127.0.0.1:19444/'];
}

async function pin(port,filename) {
  const ca=readFileSync(new URL('../build/remote-lab/'+filename,import.meta.url));
  const socket=connect({host:'127.0.0.1',port,ca,rejectUnauthorized:true});
  socket.setTimeout(4000,()=>socket.destroy(new Error('Lab connection timeout')));
  try {
    await once(socket,'secureConnect');
    const spki=createPublicKey(ca).export({format:'der',type:'spki'});
    return createHash('sha256').update(spki).digest('base64');
  } finally { socket.destroy(); }
}

if (process.argv[1] && import.meta.url===pathToFileURL(process.argv[1]).href) {
  const pins=await Promise.all([pin(19443,'res/raw/lab_relay.pem'),pin(19444,'ui.pem')]);
  const profile=mkdtempSync(join(tmpdir(),'emocio-lab-'));
  try {
    const args=browserArgs(pins,profile);
    if (process.argv[2]==='--check') console.log('Both local TLS identities verified');
    else {
      const chrome=spawn('/Applications/Google Chrome.app/Contents/MacOS/Google Chrome',args,{stdio:'ignore'});
      const [code]=await once(chrome,'close');
      process.exitCode=code??1;
    }
  } finally {
    rmSync(profile,{recursive:true,force:true,maxRetries:3});
  }
}
