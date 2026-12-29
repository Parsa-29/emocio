import {createHash} from 'node:crypto';
import {origin} from '../runtime/origin.mjs';
import {pilotGate} from '../runtime/pilot.mjs';

async function lookup(d){
  const subject=createHash('sha256').update(d.deviceId+'\n'+d.publicKey).digest('hex');
  const response=await fetch('https://relay.emocio.dev/access',{
    method:'POST',headers:{'X-Emocio-Identity':subject},redirect:'error',
    cache:'no-store',signal:AbortSignal.timeout(5000)
  });
  await response.body?.cancel();
  if(response.status===403)return null;
  const value=response.headers.get('X-Emocio-Generation');
  if(response.status!==204 || !value || !/^(pilot|[\w-]{43})$/.test(value))throw Error('Registry unavailable');
  return value;
}
export function managedGate(devices,query=lookup){
  return downloadGate(async id=>{
    const d=devices.find(d=>d.deviceId===id);
    if(!d)return null;
    const generation=await query(d);
    return generation?{...d,generation}:null;
  },devices[0]?.deviceId);
}
export function selfServiceGate(lookupDevice){
  if(typeof lookupDevice!=='function')throw Error('Device registry required');
  return downloadGate(id=>typeof id==='string'?lookupDevice(id):null);
}
function downloadGate(resolveDevice,defaultId){
  const gates=new Map();
  return requestGate(defaultId,async(req,res,id,challenge,stop)=>{
    let d;
    try { d=await resolveDevice(id); } catch {return stop(503)}
    if(!d?.generation || (id!==undefined && id!==d.deviceId)){gates.delete(id);return stop(403)}
    const {generation}=d;
    if(gates.get(d.deviceId)?.generation!==generation)gates.set(d.deviceId,{generation,check:pilotGate(d)});
    return gates.get(d.deviceId).check(req,res);
  });
}
function requestGate(defaultId,authorize){
  return async(req,res)=>{
    res.setHeader('Cache-Control','private, no-store, no-transform');
    function stop(code,data=''){res.writeHead(code).end(data);return false}
    if(req.url==='/healthz' && req.method==='GET')return stop(200,'ok');
    const h=req.headers;
    if(h.host!=='download.emocio.dev'||h['x-forwarded-proto']!=='https'||h.origin!==undefined||
       (req.headersDistinct?.['x-device-id']?.length??0)>1)return stop(403);
    const id=h['x-device-id']??defaultId;
    const challenge=req.method==='POST' && req.url==='/challenge';
    if(!challenge && (req.method!=='GET'||!h['x-device-signature']||!h['x-device-challenge']))return stop(403);
    return authorize(req,res,id,challenge,stop);
  };
}

// The registry owns the public keys and single-use nonces. No device record,
// invitation, URL or file bytes need to cross this service boundary.
export function productionGate(pilotId,send=fetch){
  const canonical=(s,n)=>typeof s==='string' && Buffer.from(s,'base64url').length===n &&
    Buffer.from(s,'base64url').toString('base64url')===s;
  if(!canonical(pilotId,16))throw Error('Expected pilot ID');
  return requestGate(pilotId,async(req,res,id,challenge,stop)=>{
    if(!canonical(id,16))return stop(403);
    const h=req.headers;
    const digest=challenge?'challenge':createHash('sha256').update(['GET',req.url,h.range??''].join('\n')).digest('base64url');
    const headers={'X-Emocio-Route':createHash('sha256').update(id).digest('hex'),'X-Emocio-Download':digest};
    if(!challenge){
      if(!canonical(h['x-device-challenge'],32) || !/^[\w-]{1,96}$/.test(h['x-device-signature']))return stop(403);
      headers['X-Device-Challenge']=h['x-device-challenge'];
      headers['X-Device-Signature']=h['x-device-signature'];
    }
    try {
      const response=await send('https://relay.emocio.dev/download-access',{
        method:'POST',headers,redirect:'error',cache:'no-store',signal:AbortSignal.timeout(5000)
      });
      await response.body?.cancel();
      if([403,429].includes(response.status))return stop(response.status);
      if(response.status!==204)return stop(503);
      if(challenge){
        const nonce=response.headers.get('X-Emocio-Challenge');
        return canonical(nonce,32)?stop(200,nonce):stop(503);
      }
      return response.headers.get('X-Emocio-Authorized')===digest || stop(503);
    } catch {return stop(503)}
  });
}
export async function productionInstaller({roots,pin,pilotId},send){
  if(roots.length!==2)throw Error('Expected previous and current feed');
  return origin(roots,pin,productionGate(pilotId,send));
}
export async function managedInstaller({devices,root,pin},query){
  if(devices.length!==2)throw Error('Unexpected pilot');
  for(const d of devices)pilotGate(d);
  return origin([root],pin,managedGate(devices,query));
}
