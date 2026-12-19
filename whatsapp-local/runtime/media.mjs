import fs from 'node:fs';
import path from 'node:path';
import {createHash,randomBytes} from 'node:crypto';
import {downloadMediaMessage} from '@whiskeysockets/baileys';
const MiB=1024*1024, maxCache=128*MiB;
const limits={image:20*MiB,sticker:4*MiB,audio:24*MiB,video:48*MiB};
const formats={image:{'image/jpeg':'jpg','image/png':'png','image/webp':'webp'},sticker:{'image/webp':'webp'},audio:{'audio/ogg':'ogg','audio/opus':'ogg','audio/mpeg':'mp3','audio/mp4':'m4a','audio/aac':'aac'},video:{'video/mp4':'mp4','video/webm':'webm','video/3gpp':'3gp'}};
const files=/^[a-f0-9]{64}\.(jpg|png|webp|ogg|mp3|m4a|aac|mp4|webm|3gp)$/;
const temp=/^\.part-[a-f0-9]{16}$/;
const pending=new Map();let active=0, prepared;
export function describe(content){
 if(!content||content.ephemeralMessage||content.viewOnceMessage||content.viewOnceMessageV2||content.viewOnceMessageV2Extension)return;
 for(const kind of Object.keys(limits)){
  const x=content[`${kind}Message`];if(!x)continue;
  if(x.viewOnce||Number(x.contextInfo?.expiration)>0)return;
  const ref={mimetype:typeof x.mimetype==='string'?x.mimetype.slice(0,100):'',fileLength:Number(x.fileLength)||0};
  if(typeof x.url==='string'&&x.url.length<4096&&x.url.startsWith('https://mmg.whatsapp.net/'))ref.url=x.url;
  if(typeof x.directPath==='string'&&x.directPath.length<4096&&/^\/(?!\/)[^\s\\]+$/.test(x.directPath))ref.directPath=x.directPath;
  for(const k of ['mediaKey','fileSha256'])if(x[k] instanceof Uint8Array&&x[k].length===32)ref[k]=Buffer.from(x[k]);
  return {kind,caption:typeof x.caption==='string'?x.caption:'',ref};
 }
}
export function clearMedia(dir){fs.rmSync(dir,{recursive:true,force:true});prepared=undefined;pending.clear()}
function prepare(dir){if(prepared===dir)return;fs.mkdirSync(dir,{recursive:true,mode:0o700});for(const n of fs.readdirSync(dir))if(temp.test(n))fs.rmSync(path.join(dir,n),{force:true});prepared=dir;}
function prune(dir,current){
 const xs=fs.readdirSync(dir).filter(n=>files.test(n)).map(n=>{const f=path.join(dir,n),s=fs.statSync(f);return {f,size:s.size,mtime:s.mtimeMs}});
 let sum=xs.reduce((a,x)=>a+x.size,0);
 for(const x of xs.sort((a,b)=>a.mtime-b.mtime))if(sum>maxCache&&x.f!==current){fs.rmSync(x.f,{force:true});sum-=x.size;}
}
export async function loadMedia(dir,id,item,valid,download=downloadMediaMessage){
 const {kind,ref}=item, limit=limits[kind];
 const mime=String(ref?.mimetype|| (kind==='sticker'?'image/webp':'')).split(';')[0].trim().toLowerCase();
 const ext=formats[kind]?.[mime];
 if(!limit||typeof ext!=='string')return {error:'Formato de mídia não compatível.'};
 if(ref.fileLength>limit)return {error:`Esta mídia excede o limite de ${limit/MiB} MB.`};
 if(!ref.mediaKey||!ref.fileSha256||(!ref.directPath&&!ref.url))return {error:'O WhatsApp não disponibilizou os dados desta mídia.'};
 const token=createHash('sha256').update(JSON.stringify([id,item.id,Buffer.from(ref.fileSha256).toString('hex')])).digest('hex')+'.'+ext;
 const final=path.join(dir,token);
 try{prepare(dir);if(fs.existsSync(final)){const now=new Date();fs.utimesSync(final,now,now);return {token}}}catch{return {error:'Não foi possível abrir o cache de mídia.'}}
 if(pending.has(final))return pending.get(final);
 if(active>=2)return {error:'Já há duas mídias carregando. Tente novamente em instantes.'};
 active++;
 const promise=(async()=>{
  const controller=new AbortController(), timer=setTimeout(()=>controller.abort(),55000);
  const tmp=path.join(dir,'.part-'+randomBytes(8).toString('hex'));
  let fd;
  try{
   const stream=await download({key:{id:item.id,remoteJid:id,fromMe:item.own},message:{[`${kind}Message`]:ref}},'stream',{options:{signal:controller.signal,timeout:20000,maxRedirects:0,proxy:false}});
   stream.on('error',()=>{});
   controller.signal.addEventListener('abort',()=>stream.destroy(new Error('aborted')),{once:true});
   if(controller.signal.aborted||!valid()){stream.destroy();throw Error()}
   fd=fs.openSync(tmp,'wx',0o600);
   let size=0;const hash=createHash('sha256');
   for await(const chunk of stream){
    if(!valid())throw Error();size+=chunk.length;
    if(size>limit){controller.abort();return {error:`Esta mídia excede o limite de ${limit/MiB} MB.`}}
    hash.update(chunk);let off=0;while(off<chunk.length)off+=fs.writeSync(fd,chunk,off,chunk.length-off);
   }
   if(!size||!valid()||!hash.digest().equals(Buffer.from(ref.fileSha256)))throw Error('integrity');
   fs.closeSync(fd);fd=undefined;fs.renameSync(tmp,final);prune(dir,final);
   return {token};
  }catch{return {error:'Não foi possível carregar a mídia. Ela pode ter expirado ou estar indisponível.'}}
  finally{clearTimeout(timer);controller.abort();if(fd!==undefined)try{fs.closeSync(fd)}catch{};try{fs.rmSync(tmp,{force:true})}catch{}}
 })();
 pending.set(final,promise);
 try{return await promise}finally{active--;if(pending.get(final)===promise)pending.delete(final)}
}
