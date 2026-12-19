from pathlib import Path
import concurrent.futures as cf,hashlib,re,shutil,subprocess,sys,zipfile
root,w,tools=map(lambda s:Path(s).resolve(),sys.argv[1:4]); w.mkdir(exist_ok=True); a=root/'whatsapp-local/android'; prev=root/'Nyx-WA-0.1.17-ARM64.apk'; platform=tools/'android.jar'; signer=['java','-jar',next((tools/'signer').rglob('apksigner-35.0.2.jar'))]; patch=w/'patchtool/usr/bin/patchelf'
def run(*x):
 q=subprocess.run([str(a) for a in x],capture_output=True,text=True,timeout=24)
 if q.returncode: raise RuntimeError((x,q.stdout,q.stderr))
 return q.stdout
cls=w/'classes';cls.mkdir(exist_ok=True)
with zipfile.ZipFile(prev) as z: payload=z.read('assets/engine.zip')
v=w/'BuildVersion.java';v.write_text('package com.nyxwa.app; final class BuildVersion { static final String PAYLOAD="'+hashlib.sha256(payload).hexdigest()[:16]+'"; }')
run('javac','--release','8','-classpath',platform,'-d',cls,*a.glob('*.java'),v)
run('java','-cp',tools/'d8.jar','com.android.tools.r8.D8','--lib',platform,'--min-api',24,'--output',w,*cls.rglob('*.class'))
run('aapt2','compile','--dir',a/'res','-o',w/'res.zip');run('aapt2','link','-I',platform,'--manifest',a/'AndroidManifest.xml','-o',w/'base.apk',w/'res.zip')
html=(a/'index.html').read_text(); match=re.search(r'<script>(.*?)</script>',html,re.S); raw=w/'ui.js';raw.write_text(match[1]); js=run(w/'esbuild',raw,'--target=chrome52','--charset=utf8'); html=html[:match.start(1)]+(a/'webview-compat.js').read_text()+'\n'+js+html[match.end(1):]; (w/'index.html').write_text(html)
mapping={n:n for n in ['libc++_shared.so','libcares.so','libsqlite3.so']};mapping.update({'libcrypto.so.3':'libcrypto3.so','libssl.so.3':'libssl3.so','libz.so.1':'libz_local.so',**{f'libicu{k}.so.79':f'libicu{k}79.so' for k in ('data','uc','i18n')}})
old=run(*signer,'verify','--print-certs',prev)
key=root/'.nyx-signing'; system={'libc.so','libm.so','libdl.so','libandroid.so','liblog.so'}
def build(spec):
 abi,pkg,tag,machine=spec; stage=w/abi;stage.mkdir(exist_ok=True); raw=stage/'raw.apk';aligned=stage/'aligned.apk';out=root/f'Nyx-WA-0.1.18-{tag}.apk'; shutil.copyfile(w/'base.apk',raw)
 with zipfile.ZipFile(prev) as src,zipfile.ZipFile(raw,'a',zipfile.ZIP_DEFLATED,compresslevel=3) as dst:
  if not pkg:
   for n in src.namelist():
    if n.startswith(('lib/','assets/licencas/')): dst.writestr(n,src.read(n))
  else:
   prefix=w/pkg/'pkg/data/data/com.termux/files/usr'
   for srcname,dstname in [('node','libnode_exec.so'),*mapping.items()]:
    f=stage/dstname;shutil.copyfile(prefix/('bin' if srcname=='node' else 'lib')/srcname,f)
    args=[]
    for dep in run(patch,'--print-needed',f).splitlines():
     if dep in mapping and dep!=mapping[dep]:args.extend(['--replace-needed',dep,mapping[dep]])
     elif dep not in mapping and dep not in system:raise RuntimeError((abi,srcname,dep))
    if srcname!='node' and srcname!=dstname:args.extend(['--set-soname',dstname])
    run(patch,'--page-size','16384',*args,'--remove-rpath',f)
    elf=run('readelf','-hlW',f);assert machine in elf and all(int(line.split()[-1],16)>=(16384 if abi=='x86_64' else 4096) and (int(line.split()[1],16)-int(line.split()[2],16))%(16384 if abi=='x86_64' else 4096)==0 for line in elf.splitlines() if line.strip().startswith('LOAD ')),(abi,dstname)
    dst.write(f,'lib/'+abi+'/'+dstname)
   for lic in sorted((prefix/'share/doc').glob('*/copyright')):
    f=lic
    if not f.is_file() and f.is_symlink():
     dest=str(f.readlink()); start='/data/data/com.termux/files/usr/'
     if dest.startswith(start):f=prefix/dest[len(start):]
    if f.is_file():dst.write(f,'assets/licencas/'+lic.parent.name+'.txt')
  dst.writestr('assets/engine.zip',payload,zipfile.ZIP_STORED);dst.writestr('assets/index.html',html);dst.write(w/'classes.dex','classes.dex')
 run('zipalign','-f','4',raw,aligned);run(*signer,'sign','--ks',key/'nyx-wa-2026.p12','--ks-pass','file:'+str(key/'password'),'--v4-signing-enabled','false','--out',out,aligned)
 new=run(*signer,'verify','--print-certs',out);assert [x for x in new.splitlines() if 'certificate SHA-256 digest' in x]==[x for x in old.splitlines() if 'certificate SHA-256 digest' in x]
 b=run('aapt2','dump','badging',out); print(tag,out.stat().st_size,[x for x in b.splitlines() if x.startswith(('package:','sdkVersion:','native-code:'))],flush=True)
 assert "sdkVersion:'24'" in b and f"native-code: '{abi}'" in b
 with zipfile.ZipFile(out) as z: assert z.testzip() is None and f'lib/{abi}/libnode_exec.so' in z.namelist() and z.read('assets/engine.zip')==payload
specs=[('arm64-v8a',None,'ARM64','AArch64'),('armeabi-v7a','arm','ARM32','ARM'),('x86_64','x86_64','x86_64','X86-64'),('x86','i686','x86','80386')]; specs=[s for s in specs if len(sys.argv)==4 or s[2] in sys.argv[4:]]
with cf.ThreadPoolExecutor(max_workers=4) as ex:
 for f in cf.as_completed([ex.submit(build,s) for s in specs]):
  try:f.result()
  except Exception as e:print('FAILED',repr(e),flush=True)
