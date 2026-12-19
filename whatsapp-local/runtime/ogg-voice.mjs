// Remux a single mono Opus stream without transcoding or external executables.
import {randomBytes} from 'node:crypto';
const table=Uint32Array.from({length:256},(_,i)=>{let c=i<<24;for(let j=0;j<8;j++)c=(c<<1)^((c>>>31)?0x04c11db7:0);return c;});
function crc(page){let c=0;for(let i=0;i<page.length;i++)c=(c<<8)^table[((c>>>24)^(i>=22&&i<26?0:page[i]))&255];return c>>>0;}
function require(ok){if(!ok)throw new Error('Invalid Ogg Opus stream');}
function samples(packet){
 require(packet.length>0);const toc=packet[0],mode=toc>>>3,kind=toc&3;
 const frame=mode>=16?120<<(mode&3):mode>=12?480<<(mode&1):[480,960,1920,2880][mode&3];
 const count=kind===0?1:kind<3?2:(packet[1]??0)&63;
 require(count>0&&count*frame<=5760&&(kind!==2||packet.length>=2));return frame*count;
}
export function normalizeVoice(data){
 const packets=[],partial=[];let pos=0,serial,seq=0,last=-1n,eos=false,partialBytes=0;
 while(pos<data.length){
  require(!eos&&data.length-pos>=27&&data.toString('ascii',pos,pos+4)==='OggS'&&data[pos+4]===0);
  const flags=data[pos+5],n=data[pos+26],first=pos+27+n;require(first<=data.length&&(flags&~7)===0);
  const laces=data.subarray(pos+27,first);let end=first;for(const len of laces)end+=len;
  require(end<=data.length&&crc(data.subarray(pos,end))===data.readUInt32LE(pos+22));
  const s=data.readUInt32LE(pos+14);if(seq===0)serial=s;
  require(s===serial&&data.readUInt32LE(pos+18)===seq&&!!(flags&2)===(seq===0)&&!!(flags&1)===(partial.length>0));seq++;
  let off=first,completed=false;
  for(const len of laces){partial.push(data.subarray(off,off+len));off+=len;partialBytes+=len;require(partialBytes<=1024*1024);
   if(len<255){packets.push(Buffer.concat(partial,partialBytes));partial.length=0;partialBytes=0;completed=true;}}
  if(completed&&packets.length>2)last=data.readBigInt64LE(pos+6);
  eos=!!(flags&4);pos=end;
 }
 require(partial.length===0&&packets.length>=3);
 const [head,tags,...audio]=packets;
 require(head.length===19&&head.toString('ascii',0,8)==='OpusHead'&&head[8]===1&&head[9]===1&&head[18]===0&&tags.length>=16&&tags.toString('ascii',0,8)==='OpusTags');
 const preskip=head.readUInt16LE(10),durations=audio.map(samples),total=durations.reduce((a,b)=>a+b,0);
 require(total>preskip&&total-preskip<=48000*305);
 const lower=Math.max(preskip,total-durations.at(-1));const final=eos&&last>=BigInt(lower)&&last>BigInt(preskip)&&last<=BigInt(total)?Number(last):total;
 const vendor=Buffer.from('Nyx WA','ascii'),tag=Buffer.alloc(16+vendor.length);tag.write('OpusTags');tag.writeUInt32LE(vendor.length,8);vendor.copy(tag,12);
 const out=[];serial=randomBytes(4).readUInt32LE();
 function page(parts,granule,flags){
  const laces=parts.flatMap(p=>[...Array(Math.floor(p.length/255)).fill(255),p.length%255]);require(laces.length<=255);
  const h=Buffer.alloc(27+laces.length);h.write('OggS');h[5]=flags;h.writeBigInt64LE(BigInt(granule),6);h.writeUInt32LE(serial,14);h.writeUInt32LE(out.length,18);h[26]=laces.length;Buffer.from(laces).copy(h,27);
  const b=Buffer.concat([h,...parts]);b.writeUInt32LE(crc(b),22);out.push(b);
 }
 page([head],0,2);page([tag],0,0);
 let granule=0,batch=[],segments=0;
 for(let i=0;i<audio.length;i++){
  const packet=audio[i],needed=Math.floor(packet.length/255)+1;require(needed<=255);
  if(batch.length>=25||segments+needed>255){page(batch,granule,0);batch=[];segments=0;}
  batch.push(packet);segments+=needed;granule+=durations[i];
 }
 page(batch,final,4);
 return {audio:Buffer.concat(out),seconds:Math.max(1,Math.ceil((final-preskip)/48000))};
}
