package com.nyxwa.app;

import android.Manifest;
import android.content.pm.PackageManager;
import android.media.MediaRecorder;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import java.io.File;
import java.util.UUID;
import org.json.JSONObject;

final class VoiceNotes {
  static final int PERMISSION=431;
  private final MainActivity activity;
  private final Handler main=new Handler(Looper.getMainLooper());
  private final File directory;
  private MediaRecorder recorder;
  private File draft;
  private String chat="";
  private int request;
  private boolean sending;
  private long start;
  private final Runnable limit=()->finish(false);
  VoiceNotes(MainActivity a){activity=a;directory=new File(a.getCacheDir(),"voice-drafts");}
  private void update(String state,String error){activity.voiceEvent(request,state,error, "ready".equals(state)&&draft!=null?draft.getName():"");}
  void handle(String op,JSONObject c){
    if("voiceStart".equals(op)){
      if(sending||recorder!=null)return;
      discard();request=c.optInt("request");chat=c.optString("id");
      if(request<=0||!chat.matches("(?:[1-9][0-9]{7,14}|[0-9-]+@(s\\.whatsapp\\.net|g\\.us|lid))")){update("idle","Conversa inválida.");return;}
      begin();return;
    }
    if(c.optInt("request")!=request||sending)return;
    if("voiceStop".equals(op))finish(c.optBoolean("send"));
    else if("voiceDiscard".equals(op)){discard();update("idle","");}
    else if("voiceSend".equals(op))send();
  }
  private void begin(){
    if(Build.VERSION.SDK_INT<29){update("idle","A gravação de notas de voz exige Android 10 ou superior.");return;}
    if(activity.checkSelfPermission(Manifest.permission.RECORD_AUDIO)!=PackageManager.PERMISSION_GRANTED){
      activity.requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO},PERMISSION);update("idle","");return;
    }
    directory.mkdirs();
    draft=new File(directory,UUID.randomUUID().toString().replace("-","")+".ogg");
    try{
      recorder=Build.VERSION.SDK_INT>=31?new MediaRecorder(activity):new MediaRecorder();
      recorder.setAudioSource(MediaRecorder.AudioSource.MIC);
      recorder.setOutputFormat(MediaRecorder.OutputFormat.OGG);
      recorder.setAudioEncoder(MediaRecorder.AudioEncoder.OPUS);
      recorder.setAudioChannels(1);recorder.setAudioSamplingRate(48000);recorder.setAudioEncodingBitRate(32000);
      recorder.setOutputFile(draft.getAbsolutePath());
      recorder.setOnErrorListener((r,w,e)->{if(recorder==r){discard();update("idle","A gravação foi interrompida.");}});
      recorder.prepare();recorder.start();start=SystemClock.elapsedRealtime();
      main.postDelayed(limit,300000);update("recording","");
    }catch(Exception e){discard();update("idle","Não foi possível iniciar o microfone.");}
  }
  private void finish(boolean autoSend){
    if(recorder==null)return;
    boolean ok=SystemClock.elapsedRealtime()-start>=500;
    try{recorder.stop();}catch(RuntimeException e){ok=false;}finally{release();}
    if(!ok||draft==null||draft.length()<64){discard();update("idle","Áudio muito curto ou gravação interrompida.");return;}
    if(autoSend)send();else update("ready","");
  }
  private void send(){
    if(draft==null||recorder!=null||sending)return;
    if(!activity.submitVoice(chat,request,draft.getName())){update("ready","Motor indisponível. Reconecte e tente novamente.");return;}
    sending=true;update("sending","");
  }
  void result(JSONObject r){
    if(!sending||!r.optString("token").equals(draft.getName()))return;
    sending=false;
    String error=r.optString("error");
    if(error.isEmpty()){discard();update("idle","");}else update("ready",error);
  }
  void motorInterrupted(){if(sending){sending=false;update("ready","Sem confirmação. Confira a conversa antes de reenviar.");}}
  void pause(){if(recorder!=null){discard();update("idle","Gravação cancelada ao sair da tela.");}}
  void reset(){if(!sending){discard();} }
  void close(){if(!sending)discard();else release();}
  private void release(){
    main.removeCallbacks(limit);if(recorder!=null){try{recorder.release();}catch(RuntimeException ignored){}recorder=null;}
  }
  private void discard(){release();if(draft!=null){draft.delete();draft=null;}}
}
