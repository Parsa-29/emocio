import {spawn} from 'node:child_process';
import {createHash,createPublicKey} from 'node:crypto';
import {once} from 'node:events';
import {lstatSync, mkdirSync, mkdtempSync, readFileSync, realpathSync, rmSync, writeFileSync} from 'node:fs';
import {tmpdir} from 'node:os';
import {join} from 'node:path';
import {connect} from 'node:tls';
import {fileURLToPath, pathToFileURL} from 'node:url';

const root=fileURLToPath(new URL('../',import.meta.url));
const usage='Usage: sealed-browser.command [--trusted-profile] [/d/<device-id>] or sealed-browser.command --check';

function publicPath(path) {
  const match=/^\/d\/([\w-]{22})$/.exec(path);
  if (!match || Buffer.from(match[1],'base64url').toString('base64url')!==match[1]) throw Error(usage);
  return path;
}

export function parseArgs(argv) {
  if (argv.length===1 && argv[0]==='--check') return {check:true};
  const trusted=argv[0]==='--trusted-profile';
  const args=trusted ? argv.slice(1) : argv;
  if (args.length>1) throw Error(usage);
  return {trusted,path:args.length ? publicPath(args[0]) : '/'};
}

// No user-supplied profile paths. Refuse to adopt an existing Chrome directory
// or follow symlinks out of the lab. Never chmod or remove an existing profile.
export function trustedProfile(project=root) {
  const lab=join(realpathSync(project),'build','remote-lab');
  if (realpathSync(lab)!==lab) throw Error('Expected a local lab directory without symlinks');
  const profile=join(lab,'trusted-chrome-profile');
  const marker=join(profile,'.emocio-lab');
  const identity='Emocio lab v1\n';
  try {
    mkdirSync(profile,{mode:0o700});
    writeFileSync(marker,identity,{flag:'wx',mode:0o600});
  } catch (error) {
    if (error.code!=='EEXIST') throw error;
  }
  const dir=lstatSync(profile);
  if (!dir.isDirectory() || dir.uid!==process.getuid() || (dir.mode & 0o777)!==0o700)
    throw Error('Expected a private Emocio lab profile');
  const file=lstatSync(marker,{throwIfNoEntry:false});
  if (!file?.isFile() || file.uid!==dir.uid || file.size!==identity.length || readFileSync(marker,'utf8')!==identity)
    throw Error('Refusing to use an unrelated Chrome profile');
  return profile;
}

function validatePins(pins) {
  if (pins.length!==2 || new Set(pins).size!==2 ||
      pins.some(p=>Buffer.from(p,'base64').length!==32 || Buffer.from(p,'base64').toString('base64')!==p)) {
    throw Error('Expected two different SHA-256 SPKI pins');
  }
}

export function browserArgs(pins,profile,{trusted=false,path='/'}={}) {
  validatePins(pins);
  return ['--user-data-dir='+profile,'--no-first-run','--no-default-browser-check',...(trusted?[]:['--incognito']),
    '--ignore-certificate-errors-spki-list='+pins.join(','),'https://127.0.0.1:19444'+(path==='/'?path:publicPath(path))];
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
  const options=parseArgs(process.argv.slice(2));
  const pins=await Promise.all([pin(19443,'res/raw/lab_relay.pem'),pin(19444,'ui.pem')]);
  if (options.check) {
    validatePins(pins);
    console.log('Both local TLS identities verified');
  } else {
    const profile=options.trusted ? trustedProfile() : mkdtempSync(join(tmpdir(),'emocio-lab-'));
    try {
      const args=browserArgs(pins,profile,options);
      const chrome=spawn('/Applications/Google Chrome.app/Contents/MacOS/Google Chrome',args,{stdio:'ignore'});
      const [code]=await once(chrome,'close');
      process.exitCode=code??1;
    } finally {
      if (!options.trusted) rmSync(profile,{recursive:true,force:true,maxRetries:3});
    }
  }
}
