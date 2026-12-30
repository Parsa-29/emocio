import {readFileSync} from 'node:fs';
import {createServer as httpServer} from 'node:http';
import {createServer as httpsServer} from 'node:https';

const term='../app/src/main/assets/term/';
const routes=[
  ['/','sealed/index.html','text/html; charset=utf-8'],
  ['/client.js','sealed/client.js','text/javascript'],
  ['/workspace.js','sealed/workspace.js','text/javascript'],
  ['/crypto.js','sealed/crypto.js','text/javascript'],
  ['/sealed.css','sealed/sealed.css','text/css'],
  ['/style.css','web/style.css','text/css'],
  ['/xterm.js',term+'xterm.js','text/javascript'],
  ['/xterm.css',term+'xterm.css','text/css'],
  ['/addon-fit.js',term+'addon-fit.js','text/javascript'],
  ['/xterm-6.0.0.LICENSE',term+'xterm-6.0.0.LICENSE','text/plain; charset=utf-8'],
  ['/addon-fit-0.11.0.LICENSE',term+'addon-fit-0.11.0.LICENSE','text/plain; charset=utf-8'],
];

// Run separately from the untrusted relay, with an independent TLS identity.
export function createSealedUI({cert,key,hosted=false,production=false}) {
  if (production && !hosted) throw Error('Production UI requires a trusted proxy');
  const host=production?'app.emocio.dev':hosted?'emocio.example.invalid':'127.0.0.1:19444';
  const relay=production?'https://relay.emocio.dev':hosted?'https://emocio-relay.example.invalid':'https://127.0.0.1:19443';
  const files=new Map();
  for (const [path,file,type] of routes) {
    files.set(path,{type,data:readFileSync(new URL(file,import.meta.url))});
  }
  const options={requestTimeout:10000,headersTimeout:8000};
  const server=hosted?httpServer(options):httpsServer({...options,cert,key,minVersion:'TLSv1.2'});
  server.on('request',(req,res)=>{
    res.setHeader('Cache-Control','no-store');
    if (hosted && req.method==='GET' && req.url==='/healthz') {
      return res.writeHead(200,{'Content-Type':'text/plain; charset=utf-8'}).end('ok\n');
    }
    res.setHeader('Referrer-Policy','no-referrer');
    res.setHeader('X-Content-Type-Options','nosniff');
    res.setHeader('Cross-Origin-Opener-Policy','same-origin');
    res.setHeader('Cross-Origin-Resource-Policy','same-origin');
    res.setHeader('Permissions-Policy','camera=(), microphone=(), geolocation=()');
    res.setHeader('Content-Security-Policy',`default-src 'none'; script-src 'self'; connect-src ${relay}; style-src 'self' 'unsafe-inline'; frame-ancestors 'none'; form-action 'none'; base-uri 'none'`);
    if (req.method!=='GET' || req.headersDistinct.host?.length!==1 || req.headers.host!==host ||
        (hosted && req.headers['x-forwarded-proto']!=='https') ||
        (req.headers.origin!==undefined && req.headers.origin!=='https://'+host)) {
      return res.writeHead(403).end();
    }
    const path=/^\/d\/[A-Za-z0-9_-]{22}$/.test(req.url)?'/':req.url;
    const file=files.get(path);
    if (!file) return res.writeHead(404).end();
    res.writeHead(200,{'Content-Type':file.type});
    res.end(file.data);
  });
  return server;
}
