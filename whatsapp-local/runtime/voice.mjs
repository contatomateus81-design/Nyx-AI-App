import fs from 'node:fs/promises';
import path from 'node:path';
import {normalizeVoice} from './ogg-voice.mjs';
const issue=voiceMessage=>Object.assign(new Error(voiceMessage),{voiceMessage});
export async function uploadVoice(socket,dir,id,token,isCurrent){
 if(typeof token!=='string'||!(/^[0-9a-f]{32}\.ogg$/).test(token))throw issue('Rascunho inválido.');
 const file=path.join(dir,token);
 const stat=await fs.stat(file).catch(()=>null);
 if(!stat?.isFile()||stat.size<64||stat.size>8*1024*1024)throw issue('Gravação indisponível ou grande demais.');
 const raw=await fs.readFile(file);
 let normalized;
 try{normalized=normalizeVoice(raw);}catch{throw issue('Gravação Ogg/Opus inválida ou incompleta. Grave um novo áudio.');}
 const {audio,seconds}=normalized;
 if(typeof id==='string'&&/^[1-9]\d{7,14}$/.test(id)){
  const [entry]=await socket.onWhatsApp(id)??[];
  if(!entry?.exists)throw issue('Número não encontrado no WhatsApp.');
  id=entry.jid;
 }
 if(typeof id!=='string'||!(/^[\d-]+@(s\.whatsapp\.net|g\.us|lid)$/).test(id))throw issue('Conversa inválida.');
 if(!isCurrent())throw issue('A conexão mudou. Tente novamente.');
 const result=await socket.sendMessage(id,{audio,mimetype:'audio/ogg; codecs=opus',ptt:true,seconds});
 if(!result)throw issue('Envio não confirmado. Confira a conversa antes de reenviar.');
 await fs.unlink(file).catch(()=>{});
 return result;
}
