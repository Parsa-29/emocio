// One private registry in one process. No separate enrollment or bearer token at the installer.
import {createProductionRelay} from '../production-relay.mjs';
import {pilotGate} from './pilot.mjs';
import {origin} from './origin.mjs';

export function enrollmentGate(publicKeyFor){
  if(typeof publicKeyFor!=='function') throw Error('Device registry required');
  const gates=new Map();
  return (req,res)=>{
    res.setHeader('Cache-Control','private, no-store, no-transform');
    if(req.method==='GET' && req.url==='/healthz'){
      res.writeHead(200).end('ok');
      return false;
    }
    const deviceId=req.headers['x-device-id'];
    const publicKey=publicKeyFor(deviceId);
    if(!publicKey || (req.headersDistinct && req.headersDistinct['x-device-id']?.length!==1)){
      res.writeHead(403).end();
      return false;
    }
    if(gates.get(deviceId)?.publicKey!==publicKey){
      gates.set(deviceId,{publicKey,gate:pilotGate({deviceId,publicKey})});
    }
    return gates.get(deviceId).gate(req,res);
  };
}

export async function enrolledServices({directory,grants,roots,pin}){
  const relay=createProductionRelay({directory,grants});
  try {
    const download=await origin(roots,pin,enrollmentGate(relay.publicKeyFor));
    return {relay:relay.server,download,close(){
      relay.close();
      download.close();
      download.closeAllConnections();
    }};
  } catch(err){relay.close(); throw err}
}
