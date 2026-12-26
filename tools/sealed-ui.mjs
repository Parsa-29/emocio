import {readFileSync} from 'node:fs';
import {createServer} from 'node:https';
import {assets} from './web-terminal.mjs';

// Run separately from the untrusted relay, with an independent TLS identity.
export function createSealedUI({cert,key}) {
  const files=new Map();
  const routes=new Map(assets);
  routes.set('/', ['sealed/index.html','text/html; charset=utf-8']);
  routes.set('/client.js',['sealed/client.js','text/javascript']);
  routes.set('/crypto.js',['sealed/crypto.js','text/javascript']);
  routes.set('/sealed.css',['sealed/sealed.css','text/css']);
  for (const [path,[file,type]] of routes) {
    files.set(path,{type,data:readFileSync(new URL(file,import.meta.url))});
  }
  return createServer({cert,key,minVersion:'TLSv1.2',requestTimeout:10000,headersTimeout:8000},(req,res)=>{
    res.setHeader('Cache-Control','no-store');
    res.setHeader('Referrer-Policy','no-referrer');
    res.setHeader('X-Content-Type-Options','nosniff');
    res.setHeader('Cross-Origin-Opener-Policy','same-origin');
    res.setHeader('Cross-Origin-Resource-Policy','same-origin');
    res.setHeader('Permissions-Policy','camera=(), microphone=(), geolocation=()');
    res.setHeader('Content-Security-Policy',"default-src 'none'; script-src 'self'; connect-src https://127.0.0.1:19443; style-src 'self' 'unsafe-inline'; frame-ancestors 'none'; form-action 'none'; base-uri 'none'");
    if (req.headers.host!=='127.0.0.1:19444' || req.method!=='GET') return res.writeHead(403).end();
    const path=/^\/d\/[A-Za-z0-9_-]{22}$/.test(req.url)?'/':req.url;
    const file=files.get(path);
    if (!file) return res.writeHead(404).end();
    res.writeHead(200,{'Content-Type':file.type});
    res.end(file.data);
  });
}
