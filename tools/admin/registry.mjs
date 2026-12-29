import {DatabaseSync} from 'node:sqlite';
import {chmodSync,closeSync,existsSync,fsyncSync,lstatSync,openSync} from 'node:fs';
import {join} from 'node:path';
import {isDeepStrictEqual} from 'node:util';

const identitiesTable='CREATE TABLE identities(deviceId TEXT PRIMARY KEY, publicKey TEXT UNIQUE NOT NULL)';
function sync(path){
  const fd=openSync(path,'r');
  try {fsyncSync(fd)} finally {closeSync(fd)}
}
function check(db){
  if(db.prepare('PRAGMA integrity_check').get().integrity_check!=='ok')throw Error('Invalid registry');
}

// VACUUM INTO includes committed WAL pages. Recheck both tables under the
// write lock so even a concurrent login between snapshot and lock aborts migration.
function migrate(db,directory){
  const backup=join(directory,'registry.before-self-service.sqlite');
  if(!existsSync(backup)){
    db.prepare('VACUUM INTO ?').run(backup);
    chmodSync(backup,0o600);
  }
  const file=lstatSync(backup);
  if(!file.isFile() || file.mode&0o077)throw Error('Expected a private backup');
  db.exec('BEGIN IMMEDIATE');
  const copy=new DatabaseSync(backup,{readOnly:true});
  try {
    check(copy);
    for(const table of ['grants','logins']){
      const read=source=>source.prepare('SELECT * FROM '+table+' ORDER BY 1').all();
      if(!isDeepStrictEqual(read(db),read(copy)))throw Error('Registry backup mismatch');
    }
  } finally {copy.close()}
  sync(backup);
  sync(directory);
  db.exec(identitiesTable+'; COMMIT');
}

export function openRegistry(directory,selfService,production,subjects){
  const path=join(directory,selfService&&!production?'self-service.sqlite':'registry.sqlite');
  if(production && (!lstatSync(path).isFile() || !lstatSync(path).size))throw Error('Expected existing registry');
  const db=new DatabaseSync(path);
  try {
    db.exec('PRAGMA busy_timeout=3000; PRAGMA synchronous=FULL;');
    if(production){
      check(db);
      const pilot=db.prepare("SELECT subject,status FROM grants WHERE id='pilot'").get();
      if(pilot?.subject!==subjects[0] || !['used','revoked'].includes(pilot.status) ||
          !db.prepare("SELECT 1 FROM sqlite_schema WHERE type='index' AND name='one_active'").get())
        throw Error('Unexpected pilot registry');
      db.prepare('SELECT nonce,until FROM logins');
      if(!db.prepare("SELECT 1 FROM sqlite_schema WHERE type='table' AND name='identities'").get()){
        if(db.prepare('SELECT 1 FROM grants WHERE subject NOT IN (?,?)').get(...subjects))
          throw Error('Unexpected legacy device');
        migrate(db,directory);
      }
      db.prepare('SELECT deviceId,publicKey FROM identities');
    } else {
      db.exec("CREATE TABLE IF NOT EXISTS grants(id TEXT PRIMARY KEY, subject TEXT NOT NULL, digest TEXT UNIQUE,"+
        "createdAt INTEGER NOT NULL, expires INTEGER NOT NULL, status TEXT NOT NULL, registeredAt INTEGER);"+
        "CREATE UNIQUE INDEX IF NOT EXISTS one_active ON grants(subject) WHERE status='used';"+
        "CREATE TABLE IF NOT EXISTS logins(nonce TEXT PRIMARY KEY, until INTEGER NOT NULL);");
      if(selfService)db.exec(identitiesTable.replace('CREATE TABLE','CREATE TABLE IF NOT EXISTS'));
      if(subjects.length)db.prepare("INSERT OR IGNORE INTO grants VALUES('pilot',?,NULL,0,0,'used',0)").run(subjects[0]);
    }
    return db;
  } catch(error){
    db.close();
    throw error;
  }
}
