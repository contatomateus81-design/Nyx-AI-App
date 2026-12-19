package com.nyxwa.app;

import android.app.*;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ServiceInfo;
import android.os.Binder;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.*;
import java.util.zip.*;
import org.json.*;

/** Owns the local Node process independently of Activity and WebView instances. */
public final class EngineService extends Service {
  private static final String CHANNEL="nyx_connection";
  private final Handler main=new Handler(Looper.getMainLooper());
  // Serialize shutdown and startup even when the user closes and quickly reopens the task.
  private static final ExecutorService commands=Executors.newSingleThreadExecutor();
  private volatile boolean dead;
  private volatile Process engine;
  private BufferedWriter input;
  private SharedPreferences diagnostics;
  private JSONObject lastStatus, lastChats;
  private boolean restored, showInterruption;
  private Listener listener;
  interface Listener { void onEvent(JSONObject event); }
  final class LocalBinder extends Binder { EngineService service(){return EngineService.this;} }
  private final LocalBinder binder=new LocalBinder();
  @Override public void onCreate(){
    super.onCreate();
    diagnostics=getSharedPreferences("link_diagnostics",MODE_PRIVATE);
    restored=diagnostics.contains("stage");
  }
  @Override public IBinder onBind(Intent intent){return binder;}
  @Override public int onStartCommand(Intent intent,int flags,int id){
    NotificationManager nm=getSystemService(NotificationManager.class);
    Notification.Builder builder=notification(nm,CHANNEL,"Conexão do Nyx WA",Notification.PRIORITY_LOW);
    Intent launch=new Intent(this,MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP|Intent.FLAG_ACTIVITY_SINGLE_TOP);
    PendingIntent open=PendingIntent.getActivity(this,0,launch,PendingIntent.FLAG_UPDATE_CURRENT|PendingIntent.FLAG_IMMUTABLE);
    Notification n=builder.setSmallIcon(android.R.drawable.stat_notify_sync)
      .setContentTitle("Nyx WA ativo").setContentText("Mantém o motor local ao alternar entre aplicativos.")
      .setOngoing(true).setContentIntent(open).setVisibility(Notification.VISIBILITY_PRIVATE).build();
    if(Build.VERSION.SDK_INT>=34)startForeground(19,n,ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
    else startForeground(19,n);
    return START_NOT_STICKY;
  }
  private Notification.Builder notification(NotificationManager nm,String id,String name,int priority){
    if(Build.VERSION.SDK_INT>=26){
      nm.createNotificationChannel(new NotificationChannel(id,name,priority==Notification.PRIORITY_LOW?NotificationManager.IMPORTANCE_LOW:NotificationManager.IMPORTANCE_DEFAULT));
      return new Notification.Builder(this,id);
    }
    return new Notification.Builder(this).setPriority(priority);
  }
  private static boolean running(Process p){
    if(p==null)return false;
    try{p.exitValue();return false;}catch(IllegalThreadStateException e){return true;}
  }
  void attach(Listener receiver){listener=receiver;replay(receiver);}
  void detach(Listener receiver){if(listener==receiver)listener=null;}
  void replay(Listener receiver){
    if(listener!=receiver)return;
    if(lastStatus!=null)receiver.onEvent(lastStatus);
    if(lastChats!=null)receiver.onEvent(lastChats);
  }
  private void emit(JSONObject event){
    if("incoming".equals(event.optString("type"))){
      NotificationManager nm=getSystemService(NotificationManager.class);
      if(nm.areNotificationsEnabled()&&(Build.VERSION.SDK_INT<33||checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)==android.content.pm.PackageManager.PERMISSION_GRANTED)){
        Notification.Builder builder=notification(nm,"nyx_messages","Novas mensagens",Notification.PRIORITY_DEFAULT);
        Intent i=new Intent(this,MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP|Intent.FLAG_ACTIVITY_SINGLE_TOP);
        PendingIntent open=PendingIntent.getActivity(this,1,i,PendingIntent.FLAG_UPDATE_CURRENT|PendingIntent.FLAG_IMMUTABLE);
        nm.notify(20,builder.setSmallIcon(android.R.drawable.stat_notify_chat).setContentTitle("Nyx WA").setContentText("Você recebeu mensagens.").setContentIntent(open).setAutoCancel(true).setVisibility(Notification.VISIBILITY_PRIVATE).build());
      }return;
    }
    if(dead)return;
    if("status".equals(event.optString("type"))){
      JSONObject value=event.optJSONObject("value");if(value==null)return;
      String phase=value.optString("phase");
      if(showInterruption&&"idle".equals(phase)&&!value.optBoolean("linked"))return;
      showInterruption=false;
      if(restored){
        restored=false;
        if("idle".equals(phase)&&!value.optBoolean("linked")){
          event=statusError("O motor local anterior foi encerrado durante a vinculação. Gere outro código. Diagnóstico: NYX-MOTOR-INTERROMPIDO.");
          try{event.getJSONObject("value").put("linked",false);}catch(JSONException e){throw new IllegalStateException(e);}
          phase="error";showInterruption=true;
        }
      }
      if(!value.optBoolean("linked")&&("connecting".equals(phase)||"code".equals(phase)||"confirming".equals(phase)))diagnostics.edit().putString("stage",phase).commit();
      else if("error".equals(phase)||"open".equals(phase)||"idle".equals(phase))diagnostics.edit().remove("stage").commit();
      lastStatus=event;
    }else if("chats".equals(event.optString("type")))lastChats=event;
    if(listener!=null)listener.onEvent(event);
  }
  private JSONObject statusError(String text){
    try{return new JSONObject().put("type","status").put("value",new JSONObject().put("phase","error").put("detail",text).put("code",""));}
    catch(JSONException e){throw new IllegalStateException(e);}
  }
  private void processError(String label){emit(statusError("O motor local não iniciou ou foi encerrado. Diagnóstico: "+label+"."));}
  private File install() throws IOException{
    File root=new File(getNoBackupFilesDir(),"engine-"+BuildVersion.PAYLOAD), marker=new File(root,".ok");
    if(marker.isFile())return root;
    if(!root.isDirectory()&&!root.mkdirs())throw new IOException("runtime dir");
    try(ZipInputStream z=new ZipInputStream(new BufferedInputStream(getAssets().open("engine.zip")))){
      byte[] b=new byte[65536]; ZipEntry e;
      while((e=z.getNextEntry())!=null){File f=new File(root,e.getName()); if(!f.getCanonicalPath().startsWith(root.getCanonicalPath()+File.separator))throw new IOException("invalid runtime path");
        if(e.isDirectory())f.mkdirs();else{f.getParentFile().mkdirs();try(FileOutputStream out=new FileOutputStream(f)){int n;while((n=z.read(b))!=-1)out.write(b,0,n);}}
      }
    }
    if(!marker.createNewFile()&&!marker.isFile())throw new IOException("runtime marker");return root;
  }
  private void start() throws IOException{
    if(dead||running(engine))return;
    File runtime=install(), data=new File(getNoBackupFilesDir(),"session"), tmp=new File(getCacheDir(),"node"); tmp.mkdirs();
    String libs=getApplicationInfo().nativeLibraryDir;
    File node=new File(libs,"libnode_exec.so");
    // Use Node's bundled public roots rather than OpenSSL paths from the Node build environment.
    ProcessBuilder pb=new ProcessBuilder(node.getAbsolutePath(), "--use-bundled-ca", new File(runtime,"main.mjs").getAbsolutePath(), data.getAbsolutePath(), new File(getCacheDir(),"chat-media").getAbsolutePath()); pb.directory(runtime);
    pb.environment().remove("NODE_OPTIONS"); pb.environment().remove("NODE_TLS_REJECT_UNAUTHORIZED");
    pb.environment().remove("NODE_EXTRA_CA_CERTS");
    pb.environment().put("LD_LIBRARY_PATH",libs); pb.environment().put("HOME",getNoBackupFilesDir().getAbsolutePath()); pb.environment().put("TMPDIR",tmp.getAbsolutePath());
    Process p=pb.start(); engine=p; input=new BufferedWriter(new OutputStreamWriter(p.getOutputStream(),StandardCharsets.UTF_8));
    new Thread(()->{try(InputStream in=p.getErrorStream()){byte[] b=new byte[4096];while(in.read(b)!=-1){}}catch(IOException ignored){}},"Local-stderr").start();
    new Thread(()->{
      String fatal="";
      try(BufferedReader r=new BufferedReader(new InputStreamReader(p.getInputStream(),StandardCharsets.UTF_8))){
        String l;while((l=r.readLine())!=null){try{
          JSONObject e=new JSONObject(l);
          if("fatal".equals(e.optString("type"))){String label=e.optString("value");if(label.matches("NYX-MOTOR-(EXCECAO|PROMESSA)"))fatal=label;}
          else main.post(()->{if(!dead&&engine==p)emit(e);});
        }catch(JSONException ignored){}}
      }catch(IOException ignored){}finally{
        int exit=-1;try{exit=p.exitValue();}catch(IllegalThreadStateException ignored){}
        final String label=!fatal.isEmpty()?fatal:exit>=0?"NYX-MOTOR-SAIDA-"+exit:"NYX-MOTOR-CANAL";
        main.post(()->{if(!dead&&engine==p)processError(label);});
      }
    },"Local-engine").start();
  }
  private void send(String data){if(input!=null)try{input.write(data);input.newLine();input.flush();}catch(IOException e){Process p=engine;main.post(()->{if(!dead&&engine==p)processError("NYX-MOTOR-ENVIO");});}}
  void accept(JSONObject req){
    if(dead)return;
    try{commands.execute(()->{
      if(dead)return;
      String op=req.optString("op");
      try{
        if("bootRetry".equals(op)){
          start();
          if(running(engine))send("{\"op\":\"boot\"}");
          return;
        }
        if("boot".equals(op)){if(engine==null)start();}
        else if("retry".equals(op)||"pair".equals(op))start();
        if(running(engine))send(req.toString());
        else if("attachmentUpload".equals(op)||"locationUpload".equals(op)){
          String t=req.optString("token");if(CaptureProvider.valid(t))CaptureProvider.file(this,t).delete();
          JSONObject event=new JSONObject().put("type","deviceNotice").put("value","Motor indisponível. Reconecte e tente novamente.");main.post(()->emit(event));
        }else if("voiceUpload".equals(op)){
          JSONObject result=new JSONObject().put("type","voiceResult").put("value",new JSONObject().put("token",req.optString("token")).put("error","Motor indisponível. Reconecte e tente novamente."));
          main.post(()->emit(result));
        }
      }catch(Exception ex){main.post(()->processError("NYX-MOTOR-INICIO"));}
    });}catch(RejectedExecutionException ignored){}
  }
  @Override public void onDestroy(){
    dead=true;listener=null;
    stopForeground(STOP_FOREGROUND_REMOVE);
    commands.execute(()->{
      try{if(input!=null)input.close();}catch(IOException ignored){}
      Process p=engine;
      if(running(p))try{
        if(Build.VERSION.SDK_INT>=26){if(!p.waitFor(1500,TimeUnit.MILLISECONDS))p.destroyForcibly();}
        else {
          long deadline=android.os.SystemClock.elapsedRealtime()+1500;
          while(running(p)&&android.os.SystemClock.elapsedRealtime()<deadline)Thread.sleep(35);
          if(running(p))p.destroy();
        }
      }catch(InterruptedException e){p.destroy();Thread.currentThread().interrupt();}
    });
    super.onDestroy();
  }
}
