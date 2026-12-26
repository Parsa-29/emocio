import test from 'node:test';
import assert from 'node:assert/strict';
import {chmodSync, existsSync, lstatSync, mkdirSync, mkdtempSync, readFileSync, realpathSync, rmSync, symlinkSync, writeFileSync} from 'node:fs';
import {tmpdir} from 'node:os';
import {join} from 'node:path';
import {browserArgs, parseArgs, trustedProfile} from './sealed-browser.mjs';

const pins=[Buffer.alloc(32,1).toString('base64'),Buffer.alloc(32,2).toString('base64')];
const path='/d/'+Buffer.alloc(16,42).toString('base64url');

test('browser pins exactly two lab keys, using a dedicated temporary profile and only a local URL',()=>{
  const args=browserArgs(pins,'/tmp/lab');
  assert(args.includes('--incognito'));
  assert.equal(args.at(-1),'https://127.0.0.1:19444/');
  assert(args.includes('--ignore-certificate-errors-spki-list='+pins.join(',')));
  assert(args.includes('--user-data-dir=/tmp/lab'));
  assert(!args.includes('--ignore-certificate-errors'));
  assert.throws(()=>browserArgs([pins[0],pins[0]],'/tmp/lab'));
  assert.throws(()=>browserArgs([pins[0],'invalid'], '/tmp/lab'));
});

test('trusted profile requires an explicit flag, keeps both pins and accepts a public path',()=>{
  assert.deepEqual(parseArgs(['--check']),{check:true});
  assert.deepEqual(parseArgs([]),{trusted:false,path:'/'});
  assert.deepEqual(parseArgs(['--trusted-profile']),{trusted:true,path:'/'});
  const options=parseArgs(['--trusted-profile',path]);
  const args=browserArgs(pins,'/tmp/lab',options);
  assert.equal(args.at(-1),'https://127.0.0.1:19444'+path);
  assert(args.includes('--user-data-dir=/tmp/lab'));
  assert(args.includes('--ignore-certificate-errors-spki-list='+pins.join(',')));
  assert(!args.includes('--incognito'));
  assert(browserArgs(pins,'/tmp/lab',parseArgs([path])).includes('--incognito'));
});

test('launcher rejects unknown flags, URLs, noncanonical paths and fragments without echoing them',()=>{
  for(const args of [['--check',path],['--trusted-profile','--check'],['--trusted-profile','--trusted-profile'],
    ['--user-data-dir=/tmp/other'],['--ignore-certificate-errors'],[path,path],['/'],[''],
    ['https://127.0.0.1:19444'+path],['https://example.org'],[path+'?key'],[path+'\n'],
    [path.slice(0,-1)+'B'],[path+'/..'],['--trusted-profile',path+'#sensitive']]) {
    assert.throws(()=>parseArgs(args),error=>error.message.startsWith('Usage:') && !error.message.includes('sensitive'));
  }
});

function fixture(t) {
  const root=realpathSync(mkdtempSync(join(tmpdir(),'emocio-profile-test-')));
  t.after(()=>rmSync(root,{recursive:true,force:true}));
  const lab=join(root,'build','remote-lab');
  return {root,lab,profile:join(lab,'trusted-chrome-profile')};
}

test('trusted profile is private, persistent, and rejects changed permissions',t=>{
  const {root,lab,profile}=fixture(t);
  mkdirSync(lab,{recursive:true});
  assert.equal(trustedProfile(root),profile);
  assert.equal(lstatSync(profile).mode & 0o777,0o700);
  const state=join(profile,'state');
  writeFileSync(state,'preserved');
  assert.equal(trustedProfile(root),profile);
  assert.equal(readFileSync(state,'utf8'),'preserved');
  chmodSync(profile,0o755);
  assert.throws(()=>trustedProfile(root));
  assert.equal(lstatSync(profile).mode & 0o777,0o755);
});

test('trusted profile rejects symlinked locations and existing unrelated profiles',t=>{
  for (const part of ['build','lab','profile','unmarked']) {
    const {root,lab,profile}=fixture(t);
    const unrelated=join(root,'user');
    mkdirSync(unrelated,{mode:0o700});
    if(part==='unmarked') {
      mkdirSync(profile,{recursive:true,mode:0o700});
      writeFileSync(join(profile,'Local State'),'original');
      assert.throws(()=>trustedProfile(root));
      assert.equal(readFileSync(join(profile,'Local State'),'utf8'),'original');
      continue;
    }
    const target={build:join(root,'build'),lab,profile}[part];
    if(part!=='build') mkdirSync(join(root,'build'));
    if(part==='profile') mkdirSync(lab);
    symlinkSync(unrelated,target);
    if(part==='build') mkdirSync(join(unrelated,'remote-lab'));
    assert.throws(()=>trustedProfile(root));
    assert.equal(existsSync(join(lab,'trusted-chrome-profile','.emocio-lab')),false);
  }
});
