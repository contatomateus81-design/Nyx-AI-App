from pathlib import Path
import hashlib, shutil, subprocess, sys, zipfile, os
root=Path(__file__).resolve().parent
android=root/'android'; runtime=root/'runtime'
bt, platform, prefix, work, out = [Path(x).absolute() for x in sys.argv[1:]]
work.mkdir(parents=True, exist_ok=True)
def run(*args): subprocess.run(list(map(str,args)),check=True,timeout=25)
def capture(*args): return subprocess.check_output(list(map(str,args)),text=True,timeout=4)
payload=work/'engine.zip'
with zipfile.ZipFile(payload,'w',zipfile.ZIP_DEFLATED,compresslevel=4) as z:
 for f in sorted(runtime.rglob('*')):
  if f.is_file() and not f.is_symlink():
   rel=f.relative_to(runtime)
   if len(rel.parts)>1 and rel.parts[1] in ('.bin','@img'): continue
   z.write(f,rel.as_posix())
libmap={n:n for n in ('libcares.so','libsqlite3.so','libc++_shared.so')}
libmap.update({'libcrypto.so.3':'libcrypto3.so','libssl.so.3':'libssl3.so','libz.so.1':'libz_local.so',**{f'libicu{k}.so.79':f'libicu{k}79.so' for k in ('data','uc','i18n')}})
native=work/'native'; native.mkdir(exist_ok=True)
for original,new in [('node','libnode_exec.so'),*libmap.items()]:
 src=prefix/('bin' if original=='node' else 'lib')/original; dst=native/new
 shutil.copyfile(src,dst)
 needed=capture('patchelf','--print-needed',dst).splitlines(); args=[]
 for k in needed:
  if k in libmap and k!=libmap[k]:args+=['--replace-needed',k,libmap[k]]
  elif k not in libmap and k not in ('libc.so','libm.so','libdl.so','liblog.so','libandroid.so'):raise ValueError((new,k))
 if original!='node' and original!=new: args+=['--set-soname',new]
 args+=['--remove-rpath']; run('patchelf','--page-size','16384',*args,dst)
classdir=work/'classes'; classdir.mkdir(exist_ok=True)
version=work/'BuildVersion.java'; version.write_text('package com.nyxwa.app; final class BuildVersion { static final String PAYLOAD="'+hashlib.sha256(payload.read_bytes()).hexdigest()[:16]+'"; }')
run(bt/'aapt2','compile','--dir',android/'res','-o',work/'res.zip')
run(bt/'aapt2','link','-I',platform,'--manifest',android/'AndroidManifest.xml','-o',work/'raw.apk',work/'res.zip')
run('javac','--release','8','-classpath',platform,'-d',classdir,*sorted(android.glob('*.java')),version)
run(bt/'d8','--lib',platform,'--min-api','28','--output',work,*classdir.rglob('*.class'))
with zipfile.ZipFile(work/'raw.apk','a') as z:
 z.write(work/'classes.dex','classes.dex',zipfile.ZIP_DEFLATED)
 z.write(android/'index.html','assets/index.html',zipfile.ZIP_DEFLATED)
 z.write(payload,'assets/engine.zip',zipfile.ZIP_STORED)
 for path in sorted(native.glob('*.so')):z.write(path,'lib/arm64-v8a/'+path.name,zipfile.ZIP_DEFLATED)
 for path in sorted((prefix/'share/doc').glob('*/copyright')):
  source=path
  if not source.is_file() and source.is_symlink():
   target=str(source.readlink()); base='/data/data/com.termux/files/usr/'
   if target.startswith(base): source=prefix/target[len(base):]
  if source.is_file():z.write(source,'assets/licencas/'+path.parent.name+'.txt',zipfile.ZIP_DEFLATED)
key=work/'signing.jks'
if not key.exists():run('keytool','-genkeypair','-keystore',key,'-storepass','android-local','-keypass','android-local','-alias','local','-dname','CN=Conversa Local Prototype','-keyalg','RSA','-keysize','2048','-validity','3650')
run(bt/'zipalign','-f','4',work/'raw.apk',work/'aligned.apk')
run(bt/'apksigner','sign','--ks',key,'--ks-key-alias','local','--ks-pass','pass:android-local','--key-pass','pass:android-local','--v4-signing-enabled','false','--out',out,work/'aligned.apk')
run(bt/'apksigner','verify','--verbose',out)
