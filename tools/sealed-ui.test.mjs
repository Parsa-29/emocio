import {test} from 'node:test';
import assert from 'node:assert/strict';
import {get} from 'node:https';
import {once} from 'node:events';
import {labTls} from './remote-lab.mjs';
import {createSealedUI} from './sealed-ui.mjs';

test('trusted site only serves browser code and public device routes',async t=>{
  const tls=labTls();
  const server=createSealedUI(tls);
  server.listen(0,'127.0.0.1');
  await once(server,'listening');
  t.after(()=>{server.close();server.closeAllConnections()});
  async function read(path,host='127.0.0.1:19444'){
    const req=get({hostname:'127.0.0.1',port:server.address().port,path,ca:tls.cert,headers:{host}});
    const [res]=await once(req,'response');
    const chunks=[];
    for await(const c of res)chunks.push(c);
    return {statusCode:res.statusCode,headers:res.headers,text:Buffer.concat(chunks).toString()};
  }
  const html=await read('/d/'+'A'.repeat(22));
  assert.equal(html.statusCode,200);
  assert.match(html.headers['content-security-policy'],/script-src 'self'; connect-src https:\/\/127.0.0.1:19443;/);
  assert.equal(html.headers['cache-control'],'no-store');
  assert.equal(html.headers['referrer-policy'],'no-referrer');
  assert.match(html.text,/Encrypted Terminal/);
  for(const [,path] of html.text.matchAll(/(?:src|href)="(\/[^"]+)"/g))assert.equal((await read(path)).statusCode,200);
  assert.equal((await read('/client.js','127.0.0.1:19443')).statusCode,403);
  for(const path of ['/d/bad','/?key=oops','/sealed-relay.mjs','/../sealed-ui.mjs'])assert.equal((await read(path)).statusCode,404);
});
