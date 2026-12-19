import fs from 'node:fs';
import path from 'node:path';
import readline from 'node:readline';
import makeWASocket,{initAuthCreds,proto,BufferJSON,Browsers,DisconnectReason,normalizeMessageContent,jidNormalizedUser,fetchLatestBaileysVersion} from '@whiskeysockets/baileys';
import pino from 'pino';
import {describe,loadMedia,clearMedia} from './media.mjs';
import {uploadVoice} from './voice.mjs';
const dir=process.argv[2], mediaDir=process.argv[3]||path.join(dir,'media-cache');
let mediaGeneration=0;
const mediaLabels={image:'Imagem',sticker:'Figurinha',audio:'Áudio',video:'Vídeo'};
const read=(n,f)=>{try{return JSON.parse(fs.readFileSync(path.join(dir,n),'utf8'),BufferJSON.reviver)}catch(e){if(e.code==='ENOENT')return f;throw e}};
function write(n,v){const f=path.join(dir,n);fs.writeFileSync(f+'.tmp',JSON.stringify(v,BufferJSON.replacer),{mode:0o600});fs.renameSync(f+'.tmp',f)}
let auth, store;
const send=(type,value)=>process.stdout.write(JSON.stringify({type,value})+'\n');
let ws, phase='idle', detail='', code='', backoff=0, waiting='', pairing, pairingStep=0, retry, deadline, dirty, connecting=false, logout=false;
// Convert fatal runtime failures into fixed labels, without exposing stack traces or secrets.
function fatal(label){try{fs.writeSync(1,JSON.stringify({type:'fatal',value:label})+'\n')}catch{}process.exit(70)}
process.on('uncaughtException',()=>fatal('NYX-MOTOR-EXCECAO'));
process.on('unhandledRejection',()=>fatal('NYX-MOTOR-PROMESSA'));
const log=pino({level:'silent'});
fs.mkdirSync(dir,{recursive:true,mode:0o700});
auth=read('session.json',{creds:initAuthCreds(),keys:{}});store=read('messages.json',{names:{},threads:{}});
function snapshot(){send('status',{phase,detail,code,linked:!!auth.creds.registered})}
function status(p,d=''){phase=p;detail=d;snapshot()}
function cancelTimers(){clearTimeout(retry);clearTimeout(deadline)}
function stop(detail){cancelTimers();const s=ws;ws=undefined;waiting='';pairing=undefined;pairingStep=0;code='';status('error',detail);if(s)void s.end(undefined)}
function linkDeadline(ms,message){clearTimeout(deadline);deadline=setTimeout(()=>stop(message),ms)}
function closeLabel(error){const n=error?.output?.statusCode;return Number.isInteger(n)&&n>=100&&n<=599?` (${n})`:''}
// Only fixed labels leave the runtime. Never expose raw errors, stanzas or credentials.
function connectionDiagnostic(error){
 const message=typeof error?.message==='string'?error.message:'';
 if(error?.output?.statusCode===DisconnectReason.connectionClosed){
  if(message==='Connection Terminated by Server')return 'NYX-428-SERVIDOR';
  if(message==='Connection Terminated')return 'NYX-428-SOCKET';
  return 'NYX-428';
 }
 if(message==='Connection Failure')return 'NYX-REG';
 if(message.startsWith('Stream Errored ('))return 'NYX-FLUXO';
 if(message.startsWith('WebSocket Error (')){
  const cause=error.data?.code;
  if(typeof cause==='string'){
   if(['CERT_HAS_EXPIRED','CERT_NOT_YET_VALID'].includes(cause))return 'NYX-TLS-DATA';
   if(cause==='ERR_TLS_CERT_ALTNAME_INVALID')return 'NYX-TLS-NOME';
   if(['UNABLE_TO_GET_ISSUER_CERT','UNABLE_TO_GET_ISSUER_CERT_LOCALLY','UNABLE_TO_VERIFY_LEAF_SIGNATURE','DEPTH_ZERO_SELF_SIGNED_CERT','SELF_SIGNED_CERT_IN_CHAIN','CERT_UNTRUSTED'].includes(cause))return 'NYX-TLS-CA';
   if(/^(ERR_TLS_|ERR_SSL_|CERT_|UNABLE_TO_|DEPTH_ZERO_|SELF_SIGNED_)/.test(cause))return 'NYX-TLS';
   if(['ENOTFOUND','EAI_AGAIN'].includes(cause))return 'NYX-DNS';
   if(['ETIMEDOUT','ECONNREFUSED','ECONNRESET','ENETUNREACH','EHOSTUNREACH'].includes(cause))return 'NYX-REDE';
  }
  return 'NYX-WS';
 }
 if(/^(invalid noise |noise certificate |noise intermediate certificate |certification match failed)/.test(message))return 'NYX-HANDSHAKE';
 if(typeof error?.code==='string'&&/^ERR_(OSSL|CRYPTO)_/.test(error.code))return 'NYX-CRIPTO';
 return 'NYX-INDEFINIDO';
}
function diagnosticSuffix(error){return ` Diagnóstico: ${connectionDiagnostic(error)}.`}

const avatars=new Map(), photoQueue=new Set();
let photoWorkers=0;
const userId=/^\d+@(s\.whatsapp\.net|lid)$/;
const phoneId=/^([1-9]\d{7,14})@s\.whatsapp\.net$/;
function normalized(x){return typeof x==='string'?jidNormalizedUser(x):''}
function phoneJid(x){return typeof x==='string'&&/^[1-9]\d{7,14}$/.test(x)?`${x}@s.whatsapp.net`:normalized(x)}
function tidy(x){return typeof x==='string'?x.trim().slice(0,100):''}
store.profiles??={};
function remember(raw, fields, extra=[]){
 const id=normalized(raw);if(!/^[\d-]+@(s\.whatsapp\.net|g\.us|lid)$/.test(id))return;
 const ids=[id,...(userId.test(id)?extra.filter(x=>userId.test(x)):[])];
 const pn=ids.find(x=>phoneId.test(x));
 for(const key of new Set(ids)){
  if(!store.profiles[key]&&Object.keys(store.profiles).length>=5000)continue;
  const p=store.profiles[key]??={};
  if(pn&&(!p.pn||p.pn===pn))p.pn=pn;
  for(const k of ['saved','display','verified','subject']){const value=tidy(fields[k]);if(value)p[k]=value}
 }
}
function card(id){
 const p=store.profiles[id]||{}, peer=store.profiles[p.pn]||{};
 const number=(phoneId.exec(p.pn||id)?.[1]||'');
 const group=id.endsWith('@g.us');
 return {name:(group?p.subject||p.saved:peer.saved||p.saved||p.display||peer.display||p.verified||peer.verified)||store.names[id]||'',number,group};
}
function list(){return Object.entries(store.threads).map(([id,ms])=>({id,...card(id),last:ms.at(-1)?.kind?[mediaLabels[ms.at(-1).kind],ms.at(-1).text].filter(Boolean).join(' · '):ms.at(-1)?.text??'',time:ms.at(-1)?.time??0})).sort((a,b)=>b.time-a.time).slice(0,500)}
function imageCdn(u){return u.protocol==='https:'&&!u.port&&!u.username&&!u.password&&/(^|\.)(whatsapp\.net|fbcdn\.net)$/.test(u.hostname)}
async function smallPhoto(url){
 const u=new URL(url);if(!imageCdn(u))return '';
 const ac=new AbortController(), timer=setTimeout(()=>ac.abort(),6000);
 try{
  const r=await fetch(u,{redirect:'error',signal:ac.signal});
  const format=r.headers.get('content-type')?.split(';')[0].trim().toLowerCase();
  if(!r.ok||!['image/jpeg','image/png','image/webp'].includes(format)||Number(r.headers.get('content-length'))>32768){ac.abort();return ''}
  if(!r.body)return '';
  const reader=r.body.getReader(), chunks=[];let size=0;
  while(true){const {done,value}=await reader.read();if(done)break;size+=value.length;if(size>32768){ac.abort();return ''}chunks.push(value)}
  const b=Buffer.concat(chunks);
  if(!(format==='image/jpeg'?b.subarray(0,3).equals(Buffer.from([255,216,255])):format==='image/png'?b.subarray(0,8).equals(Buffer.from([137,80,78,71,13,10,26,10])):b.toString('ascii',0,4)==='RIFF'&&b.toString('ascii',8,12)==='WEBP'))return '';
  return `data:${format};base64,${b.toString('base64')}`;
 }finally{clearTimeout(timer)}
}
async function account(){
 const me=auth.creds.me, s=ws, id=normalized(me?.id);
 if(!auth.creds.registered||!id){send('account',{});return}
 const value={name:tidy(me.name),number:/^[1-9]\d{7,14}@s\.whatsapp\.net$/.test(id)?id.split('@')[0]:''};
 send('account',value);
 if(!s||phase!=='open')return;
 const jobs=[(async()=>smallPhoto(await s.profilePictureUrl(id,'preview')))(),(async()=>{const result=await s.fetchStatus(id);const status=Array.isArray(result)?result[0]?.status:result?.status;return typeof status==='string'?status.slice(0,300):typeof status?.status==='string'?status.status.slice(0,300):''})()];
 const [photo,bio]=await Promise.allSettled(jobs);
 if(ws===s&&phase==='open'&&normalized(auth.creds.me?.id)===id)send('account',{...value,photo:photo.value||'',bio:bio.value||''});
}
function photos(ids){
 if(phase!=='open'||!ws||!Array.isArray(ids))return;
 for(const id of ids.slice(0,16)){
  if(typeof id!=='string'||!Object.hasOwn(store.threads,id))continue;
  const cached=avatars.get(id);
  if(cached&&Date.now()<cached.until){send('avatar',{id,src:cached.src});continue}
  if(photoQueue.size<48)photoQueue.add(id);
 }
 drainPhotos();
}
function drainPhotos(){
 const s=ws;if(!s||phase!=='open'){photoQueue.clear();return}
 while(photoWorkers<2&&photoQueue.size){
  const id=photoQueue.values().next().value;photoQueue.delete(id);
  const cached=avatars.get(id);if(cached&&Date.now()<cached.until)continue;
  avatars.set(id,{until:Date.now()+25000,src:''});photoWorkers++;
  void (async()=>{
   let src='';try{const url=await s.profilePictureUrl(id,'preview',4500);if(url&&ws===s)src=await smallPhoto(url)}catch{}
   if(ws!==s)return;
   avatars.set(id,{until:Date.now()+(src?30:3)*60000,src});
   if(avatars.size>160)avatars.delete(avatars.keys().next().value);
   send('avatar',{id,src});
  })().finally(()=>{photoWorkers--;drainPhotos()});
 }
}
let viewing='';
function thread(id){send('thread',{id,items:Object.hasOwn(store.threads,id)?store.threads[id].map(({ref,...item})=>item):[]})}
function update(){if(dirty)return;dirty=setTimeout(()=>{dirty=undefined;try{write('messages.json',store)}catch{send('error','Não foi possível salvar as conversas.')}send('chats',list());if(viewing)thread(viewing)},350)}
function collect(messages,notify=false){let incoming=0;for(const m of messages){const id=m.key?.remoteJid&&jidNormalizedUser(m.key.remoteJid); if(!id||!/^[\d-]+@(s\.whatsapp\.net|g\.us|lid)$/.test(id)||!m.key.id||!m.message||m.message.ephemeralMessage)continue;
if(!m.key.fromMe&&userId.test(id)){
 const pn=phoneJid(m.key.senderPn), lid=normalized(m.key.senderLid);
 remember(id,{display:m.pushName,verified:m.verifiedBizName},id===pn||id===lid?[pn,lid]:[]);
}
const content=normalizeMessageContent(m.message); if(content?.extendedTextMessage?.contextInfo?.expiration)continue;
const media=describe(m.message), loc=content?.locationMessage;
const point=loc&&Math.abs(loc.degreesLatitude)<=90&&Math.abs(loc.degreesLongitude)<=180?{lat:loc.degreesLatitude,lon:loc.degreesLongitude}:null;
const text=point?'Localização':media?.caption??content?.conversation??content?.extendedTextMessage?.text;
if(!media&&(typeof text!=='string'||!text.trim()))continue;
const ms=store.threads[id]??=[];if(ms.some(x=>x.id===m.key.id))continue;
if(!m.key.fromMe&&notify&&Date.now()/1000-Number(m.messageTimestamp)<300)incoming++;
ms.push({id:m.key.id,text:text.slice(0,12000),...(point?{point}:{}),...(media?{kind:media.kind,ref:media.ref}:{}),own:!!m.key.fromMe,time:Number(m.messageTimestamp)||Math.floor(Date.now()/1000)});ms.sort((a,b)=>a.time-b.time);if(ms.length>150)ms.splice(0,ms.length-150);
if(!m.key.fromMe&&m.pushName&&!id.endsWith('@g.us')) store.names[id] ||= String(m.pushName).slice(0,100);
}const ids=Object.keys(store.threads);if(ids.length>500){ids.sort((a,b)=>(store.threads[b].at(-1)?.time||0)-(store.threads[a].at(-1)?.time||0));for(const id of ids.slice(500))delete store.threads[id];}if(incoming)send('incoming',{});update()}
function labels(xs, source){
 for(const x of xs||[]){
  const lid=normalized(x.lid||x.lidJid);
  const pn=phoneJid(x.jid||x.pnJid||x.phoneNumber);
  remember(x.id,{saved:x.name,subject:x.subject,display:x.notify,verified:x.verifiedName},[lid,pn]);
  if(source==='contact'&&(x.imgUrl==='changed'||x.imgUrl===null)){
   for(const id of new Set([normalized(x.id),lid,pn]))if(Object.hasOwn(store.threads,id)){
    avatars.delete(id);send('avatar',{id,src:''});photos([id]);
   }
  }
 }
 update();
}
function flushAuth(){write('session.json',auth)}
function reset(){mediaGeneration++;try{clearMedia(mediaDir)}catch{}cancelTimers();pairing=undefined;backoff=0;clearTimeout(dirty);dirty=undefined;auth={creds:initAuthCreds(),keys:{}};store={names:{},threads:{},profiles:{}};avatars.clear();photoQueue.clear();viewing='';for(const f of ['session.json','messages.json','session.json.tmp','messages.json.tmp'])fs.rmSync(path.join(dir,f),{force:true});send('chats',[]);code='';waiting='';logout=false;status('idle')}
async function pair(s){
 if(!waiting||pairing||ws!==s||auth.creds.registered)return;
 pairing=s;const number=waiting;waiting='';
 try{
  const c=await s.requestPairingCode(number);
  if(ws===s){
   if(pairingStep===0){code=c;status('code');linkDeadline(120000,'O app não recebeu a confirmação a tempo. Gere outro código. Diagnóstico: NYX-PAR-RESPOSTA-TEMPO.')}
  }
 }catch(e){if(ws===s)stop(`Não foi possível gerar o código${closeLabel(e)}.${diagnosticSuffix(e)}`)}
 finally{if(pairing===s)pairing=undefined}
}
async function connect(){if(ws||connecting||logout)return;clearTimeout(retry);connecting=true;status('connecting');
try {
const active=auth;
const {version: fetched, isLatest}=await fetchLatestBaileysVersion({timeout:4500}).catch(()=>({}));
if(active!==auth||logout||phase!=='connecting')return;
const version=isLatest&&Array.isArray(fetched)&&fetched.length===3&&fetched.every(n=>Number.isSafeInteger(n)&&n>=0&&n<=0xffffffff)?fetched:undefined;
const s=ws=makeWASocket({logger:log,...(version?{version}:{}),browser:Browsers.ubuntu('Chrome'),auth:{creds:active.creds,keys:{get:async(type,ids)=>Object.fromEntries(ids.map(id=>{let x=active.keys[type]?.[id];if(x&&type==='app-state-sync-key')x=proto.Message.AppStateSyncKeyData.fromObject(x);return [id,x]})),set:async(data)=>{if(active!==auth)return;for(const [type,entries] of Object.entries(data)){const bucket=active.keys[type]??=Object.create(null);for(const [id,x] of Object.entries(entries)){if(x==null)delete bucket[id];else Object.defineProperty(bucket,id,{value:x,writable:true,enumerable:true,configurable:true})}}flushAuth()}}},markOnlineOnConnect:false,generateHighQualityLinkPreview:false,syncFullHistory:false,getMessage:async(key)=>{const item=store.threads[jidNormalizedUser(key.remoteJid||'')]?.find(m=>m.id===key.id);return item?.ref?{[`${item.kind}Message`]:item.ref}:item?{conversation:item.text}:undefined}});
// Mirror the bot's delay, but wait for the protocol to be ready if the handshake is slow.
let pairTimer, delayElapsed=false, handshakeReady=false;
const maybePair=()=>{if(delayElapsed&&handshakeReady&&ws===s)void pair(s)};
function confirmPair(){
 if(ws!==s||phase==='open'||(!code&&pairing!==s)||pairingStep)return;
 pairingStep=1;code='';status('confirming','O WhatsApp respondeu. Finalizando a vinculação…');
 linkDeadline(45000,'O WhatsApp iniciou a confirmação, mas a vinculação não terminou a tempo. Diagnóstico: NYX-PAR-CONF-TEMPO.');
}
// Never forward notification contents or credentials to the UI or logs.
s.ws.on('CB:notification,,link_code_companion_reg',confirmPair);
s.ws.on('CB:iq,,pair-success',confirmPair);
s.ev.on('creds.update',u=>{if(active!==auth||ws!==s)return;try{Object.assign(active.creds,u);flushAuth()}catch{send('error','Falha ao salvar a sessão.')}});
s.ev.on('connection.update',({connection,lastDisconnect,qr,isNewLogin})=>{if(ws!==s)return;
if(connection==='connecting'&&waiting&&!pairTimer)pairTimer=setTimeout(()=>{delayElapsed=true;maybePair()},2500);
if(qr&&!auth.creds.registered){handshakeReady=true;maybePair();if(!waiting&&!pairing&&!code&&!pairingStep)status('waiting')}
if(isNewLogin)confirmPair();
if(connection==='open'){clearTimeout(pairTimer);cancelTimers();backoff=0;code='';waiting='';pairingStep=0;status('open');void s.groupFetchAllParticipating().then(groups=>{if(s===ws)labels(Object.values(groups))}).catch(()=>{})}
if(connection==='close'){
 clearTimeout(pairTimer);
 const error=lastDisconnect?.error, reason=error?.output?.statusCode, suffix=closeLabel(error);
 const stage=auth.creds.registered?'ao conectar a sessão':pairingStep?'ao finalizar a vinculação':code?'enquanto aguardava a confirmação do WhatsApp':pairing===s?'ao solicitar o código':'antes de gerar o código';
 ws=undefined;photoQueue.clear();avatars.clear();code='';if(pairing===s)pairing=undefined;
 if(logout)return;
 if(reason===DisconnectReason.loggedOut){reset();status('idle','A sessão foi desconectada. Vincule novamente.');return}
 if(reason===500||connectionDiagnostic(error).startsWith('NYX-TLS')){
  stop(`A conexão falhou ${stage}${suffix}.${diagnosticSuffix(error)}`);return
 }
 if([403,419,440,411].includes(reason)){stop(`Conexão recusada ou substituída${suffix}.${diagnosticSuffix(error)}`);return}
 const registered=auth.creds.registered;
 const transient=[undefined,408,428,503,515].includes(reason);
 if((registered||waiting)&&transient&&backoff<(registered?4:2)){
  clearTimeout(deadline);pairingStep=0;
  if(!registered)linkDeadline(45000,'Tempo esgotado antes de gerar o código. Confira a internet e tente novamente.');
  const delay=reason===515?1000:Math.min(15000,2000*2**backoff);backoff++;
  status('connecting',`Reconectando${suffix}… (${backoff}/${registered?4:2})`);
  retry=setTimeout(connect,delay);return
 }
 stop(`Conexão encerrada ${stage}${suffix}. ${registered?'Toque em Reconectar.':'Solicite outro código.'}${error?diagnosticSuffix(error):''}`)
} });
s.ev.on('messages.upsert',({messages,type})=>{if(s===ws)collect(messages,type==='notify')});
s.ev.on('messaging-history.set',({chats,contacts,messages})=>{if(s===ws){labels(chats);labels(contacts,'contact');collect(messages||[])}});
for(const event of ['contacts.upsert','contacts.update','chats.upsert','chats.update','groups.upsert','groups.update'])s.ev.on(event,x=>{if(s===ws)labels(x,event.startsWith('contacts.')?'contact':'other')});
}catch(e){stop(`Não foi possível iniciar a conexão.${diagnosticSuffix(e)}`)}finally{connecting=false}}
const rl=readline.createInterface({input:process.stdin,crlfDelay:Infinity});
let ops=Promise.resolve(); rl.on('line',line=>{ops=ops.then(async()=>{try{const c=JSON.parse(line);switch(c.op){
case 'boot':send('chats',list());snapshot();if(auth.creds.registered&&!ws&&['idle','connecting'].includes(phase)&&!retry)connect();break;
case 'pair':{const n=String(c.number||'').replace(/[+ ()-]/g,'');if(!/^[1-9]\d{7,14}$/.test(n))throw Error('Use o número com DDI e DDD.');if(auth.creds.registered)throw Error('Já há uma sessão vinculada.');if(pairing||phase==='connecting'||phase==='confirming'||phase==='code')break;if(ws){const s=ws;ws=undefined;void s.end(undefined)}auth={creds:initAuthCreds(),keys:{}};code='';pairingStep=0;waiting=n;backoff=0;linkDeadline(35000,'Tempo esgotado antes de gerar o código. Confira a internet e tente novamente.');void connect();break}
case 'resume':if(auth.creds.registered&&!ws&&!connecting&&['idle','connecting'].includes(phase)){backoff=0;void connect()}else{send('chats',list());if(viewing)thread(viewing)}break;
case 'deviceContactsUpdate':if(auth.creds.registered&&Array.isArray(c.rows)){let n=0;for(const row of c.rows.slice(0,1500)){if(typeof row?.number==='string'&&/^[1-9][0-9]{7,14}$/.test(row.number)&&tidy(row.name)){remember(phoneJid(row.number),{saved:row.name});n++;}}update();send('deviceNotice',n?'Agenda atualizada neste aparelho.':'Nenhum contato com número internacional encontrado na agenda.');}break;
case 'attachmentUpload':case 'locationUpload':{
 const attach=c.op==='attachmentUpload', types={jpg:'image/jpeg',webp:'image/webp',png:'image/png',mp4:'video/mp4','3gp':'video/3gpp'};
 const match=attach&&/^[a-f0-9]{32}\.(jpg|webp|png|mp4|3gp)$/.exec(c.token||'');if(attach&&!match)break;
 const file=match&&path.join(path.dirname(mediaDir),'outbound',match[0]);const socket=ws;
 void (async()=>{try{
  if(phase!=='open'||!socket)throw new Error();let id=String(c.id||'');
  if(/^[1-9]\d{7,14}$/.test(id)){const [x]=await socket.onWhatsApp(id)??[];if(!x?.exists)throw new Error();id=x.jid;}
  if(!/^[\d-]+@(s\.whatsapp\.net|g\.us|lid)$/.test(id)||ws!==socket)throw new Error();
  let payload;if(attach){const s=fs.lstatSync(file), mime=types[match[1]];if(!s.isFile()||s.size<12||s.size>48*1024*1024)throw new Error();const b=fs.readFileSync(file);const brand=b.toString('ascii',4,8);if(!(match[1]==='jpg'?b[0]===255&&b[1]===216&&b[2]===255:match[1]==='png'?b.subarray(0,8).equals(Buffer.from([137,80,78,71,13,10,26,10])):match[1]==='webp'?b.toString('ascii',0,4)==='RIFF'&&b.toString('ascii',8,12)==='WEBP':brand==='ftyp'))throw new Error();payload={[mime.split('/')[0]]:b,mimetype:mime};}
  else{if(typeof c.lat!=='number'||typeof c.lon!=='number'||!(Math.abs(c.lat)<=90&&Math.abs(c.lon)<=180))throw new Error();payload={location:{degreesLatitude:c.lat,degreesLongitude:c.lon}};}
  const m=await socket.sendMessage(id,payload);if(ws===socket&&m)collect([m]);send('deviceNotice',attach?'Mídia enviada.':'Localização enviada.');
 }catch{send('deviceNotice','Envio não confirmado. Confira a conversa e a conexão antes de tentar novamente.');}finally{if(file)try{fs.rmSync(file,{force:true})}catch{}}})();break;
}
case 'retry':if(!ws&&phase!=='connecting'){backoff=0;connect()}break;
case 'account':void account().catch(()=>{});break;
case 'photos':photos(c.ids);break;
case 'view':viewing=typeof c.id==='string'?c.id:'';thread(viewing);break;
case 'media':if(typeof c.id==='string'&&c.id===viewing&&typeof c.message==='string'&&Number.isSafeInteger(c.request)){
 const item=Object.hasOwn(store.threads,c.id)?store.threads[c.id].find(m=>m.id===c.message):undefined;
 const generation=mediaGeneration;
 const respond=result=>{if(generation===mediaGeneration)send('media',{id:c.id,message:c.message,request:c.request,...result})};
 if(item?.ref)void loadMedia(mediaDir,c.id,item,()=>generation===mediaGeneration).then(respond).catch(()=>respond({error:'Não foi possível carregar esta mídia.'}));
 else respond({error:'Os dados desta mídia ainda não estão disponíveis.'});
}break;
case 'voiceUpload':{
 const token=c.token;
 if(!/^[0-9a-f]{32}\.ogg$/.test(token||''))break;
 const socket=ws;
 const result=error=>send('voiceResult',{token,error});
 if(phase!=='open'||!socket){result('Aguarde a conexão com o WhatsApp.');break;}
 void uploadVoice(socket,path.join(path.dirname(mediaDir),'voice-drafts'),c.id,token,()=>ws===socket&&phase==='open')
  .then(m=>{result('');if(m&&ws===socket)collect([m]);}).catch(e=>result(e?.voiceMessage||'Sem confirmação do envio do áudio. Confira a conversa antes de reenviar.'));
 break;
}
case 'send':{if(phase!=='open'||!ws)throw Error('Aguarde a conexão com o WhatsApp.');let id=String(c.id||'');if(/^[1-9]\d{7,14}$/.test(id)){const [entry]=await ws.onWhatsApp(id)??[];if(!entry?.exists)throw Error('Número não encontrado no WhatsApp.');id=entry.jid;remember(id,{},[normalized(entry.lid)])}if(!/^[\d-]+@(s\.whatsapp\.net|g\.us|lid)$/.test(id))throw Error('Conversa inválida.');const text=String(c.text||'').trim();if(!text||text.length>4096)throw Error('Digite entre 1 e 4096 caracteres.');const m=await ws.sendMessage(id,{text});if(m)collect([m]);send('sent',{id});break}
case 'logout':if(!ws||phase!=='open')throw Error('Conecte ao WhatsApp antes de desvincular.');{const s=ws;logout=true;try{await s.logout('Desvinculado pelo usuário');ws=undefined;clearTimeout(retry);reset()}catch{logout=false;if(!ws)connect();throw Error('Não foi possível desvincular.')}}break;
case 'copy':break;
}}catch(e){send('error',e.message==='Connection Closed'?'Conexão perdida. Tente novamente.':(typeof e.message==='string'&&e.message.length<145?e.message:'Não foi possível concluir esta ação.'))}})});
rl.on('close',()=>{if(dirty)try{write('messages.json',store)}catch{};process.exit(0)});status('idle');
