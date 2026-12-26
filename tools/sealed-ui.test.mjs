import {test} from 'node:test';
import assert from 'node:assert/strict';
import {get} from 'node:https';
import {request, Server} from 'node:http';
import {once} from 'node:events';
import {labTls} from './remote-lab.mjs';
import {createSealedUI} from './sealed-ui.mjs';

test('hosted UI serves only the exact HTTPS proxy host with an independent health check', async t=>{
  const server=createSealedUI({hosted:true});
  assert.ok(server instanceof Server);
  server.listen(0,'127.0.0.1');
  await once(server,'listening');
  t.after(()=>{server.close();server.closeAllConnections()});
  const host='emocio.example.invalid';
  const trusted={host,'x-forwarded-proto':'https'};
  async function read(path,headers=trusted,method='GET') {
    const req=request({hostname:'127.0.0.1',port:server.address().port,path,method,headers});
    const received=once(req,'response');
    req.end();
    const [res]=await received;
    const chunks=[];
    for await(const chunk of res)chunks.push(chunk);
    return {status:res.statusCode,headers:res.headers,text:Buffer.concat(chunks).toString()};
  }
  const health=await read('/healthz',{host:'localhost:3000'});
  assert.equal(health.status,200);
  assert.match(health.headers['content-type'],/^text\/plain/);
  assert.equal(health.text,'ok\n');
  assert.equal((await read('/healthz',{},'POST')).status,403);
  for(const headers of [
    {host}, {...trusted,host:host+':443'}, {...trusted,host:'emocio-relay.example.invalid'},
    {...trusted,host:'127.0.0.1:19444','x-forwarded-host':host},
    {...trusted,'x-forwarded-proto':'http'}, {...trusted,'x-forwarded-proto':'https, http'},
    {...trusted,'x-forwarded-proto':['https','https']}, {...trusted,origin:'https://other.invalid'},
  ]) assert.equal((await read('/',headers)).status,403);
  const page=await read('/d/'+'A'.repeat(22),{...trusted,origin:'https://'+host});
  assert.equal(page.status,200);
  assert.equal(page.headers['cache-control'],'no-store');
  assert.equal(page.headers['referrer-policy'],'no-referrer');
  assert.equal(page.headers['access-control-allow-origin'],undefined);
  assert.match(page.headers['content-security-policy'],/script-src 'self'; connect-src https:\/\/emocio-relay\.example\.invalid;/);
  assert.doesNotMatch(page.headers['content-security-policy'],/127\.0\.0\.1/);
  for(const [,path] of page.text.matchAll(/(?:src|href)="(\/[^"]+)"/g))assert.equal((await read(path)).status,200);
  for(const path of ['/xterm-6.0.0.LICENSE','/addon-fit-0.11.0.LICENSE']) {
    const license=await read(path);
    assert.equal(license.status,200);
    assert.match(license.text,/Copyright/i);
  }
  for(const path of ['/healthz?x','/client.js?x','/web-terminal.mjs','/../sealed-ui.mjs','/terminal.js'])
    assert.equal((await read(path)).status,404);
});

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
