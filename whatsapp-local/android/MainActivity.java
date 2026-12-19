package com.nyxwa.app;

import android.app.Activity;
import android.content.*;
import android.os.Bundle;
import android.os.IBinder;
import android.webkit.*;
import android.graphics.Color;
import android.view.Window;
import org.json.*;

public final class MainActivity extends Activity {
  private static final String PAGE="https://nyx.local/index.html";
  private WebView ui;
  private VoiceNotes voice;
  private DeviceActions device;
  private static final java.util.concurrent.ExecutorService AI=java.util.concurrent.Executors.newSingleThreadExecutor();
  private boolean aiBusy;
  private void ai(JSONObject req){
    if(aiBusy)return;
    aiBusy=true;
    AI.execute(()->{
      JSONObject value;
      try{value=new Groq(getApplicationContext()).handle(req);}catch(Exception e){
        value=new JSONObject();
        try{value.put("action",req.optString("op")).put("request",req.optInt("request"))
          .put("error",e instanceof IllegalArgumentException?e.getMessage():"Não foi possível concluir a ação na Groq. Confira a conexão e a configuração.");}catch(JSONException ignored){}
      }
      final JSONObject result=value;
      runOnUiThread(()->{aiBusy=false;if(!dead)try{deliver(new JSONObject().put("type","ai").put("value",result));}catch(JSONException ignored){}});
    });
  }
  private EngineService service;
  private boolean dead, bound, foregroundRequested, ready;
  private int rendererRestarts;
  private final EngineService.Listener listener=e->{
    String type=e.optString("type");
    if("voiceResult".equals(type)){voice.result(e.optJSONObject("value"));return;}
    if("renderer".equals(type)||("status".equals(type)&&"error".equals(e.optJSONObject("value").optString("phase"))))voice.motorInterrupted();
    deliver(e);
  };
  private final ServiceConnection connection=new ServiceConnection(){
    @Override public void onServiceConnected(ComponentName name,IBinder binder){
      if(dead)return;
      service=((EngineService.LocalBinder)binder).service();
      service.attach(listener);
      if(ready)requestBoot();
    }
    @Override public void onServiceDisconnected(ComponentName name){
      service=null;voice.motorInterrupted();
      if(!dead)notice("O motor local foi interrompido. Diagnóstico: NYX-MOTOR-SERVICO.");
    }
  };
  @Override public void onCreate(Bundle state){
    super.onCreate(state);voice=new VoiceNotes(this);device=new DeviceActions(this,state);
    Window w=getWindow(); w.setStatusBarColor(Color.rgb(21,16,31)); w.setNavigationBarColor(Color.rgb(21,16,31));
    makeView();
  }
  @Override protected void onStart(){
    super.onStart();
    onStartEngine();
  }
  private void onStartEngine(){
    if(foregroundRequested)return;
    Intent i=new Intent(this,EngineService.class);
    try{
      if(android.os.Build.VERSION.SDK_INT>=26)startForegroundService(i);else startService(i);
      bound=bindService(i,connection,BIND_AUTO_CREATE);
      foregroundRequested=bound;
      if(!bound)notice("O motor local não pôde ser conectado. Diagnóstico: NYX-MOTOR-SERVICO.");
    }catch(RuntimeException e){notice("O Android não iniciou o motor em segundo plano. Diagnóstico: NYX-MOTOR-SERVICO.");}
  }
  private void makeView(){
    ready=false;
    ui=new WebView(this); ui.setBackgroundColor(Color.rgb(21,16,31)); setContentView(ui);
    WebSettings s=ui.getSettings(); s.setJavaScriptEnabled(true); s.setAllowFileAccess(false); s.setAllowContentAccess(false);
    s.setBlockNetworkLoads(false); // All requests are handled locally below; no network fallback.
    ui.addJavascriptInterface(new Bridge(ui),"Local");
    ui.setWebViewClient(new WebViewClient(){
      @Override public boolean onRenderProcessGone(WebView v,RenderProcessGoneDetail detail){
        if(dead||v!=ui)return true;
        if(v.getParent() instanceof android.view.ViewGroup)((android.view.ViewGroup)v.getParent()).removeView(v);
        v.destroy();
        if(++rendererRestarts>1){
          android.widget.TextView msg=new android.widget.TextView(MainActivity.this);
          msg.setPadding(24,48,24,24);msg.setText("A tela do Nyx WA foi encerrada duas vezes. Feche e abra o app. Diagnóstico: NYX-WEBVIEW.");
          ui=null;setContentView(msg);return true;
        }
        voice.reset();makeView();return true;
      }
      @Override public boolean shouldOverrideUrlLoading(WebView v,WebResourceRequest r){return true;}
      @Override public boolean shouldOverrideUrlLoading(WebView v,String url){return true;}
      @Override public WebResourceResponse shouldInterceptRequest(WebView v,WebResourceRequest r){
        return LocalContent.serve(MainActivity.this,r);
      }
    });
    // Virtual origin: HTML from APK, media from the private cache.
    ui.loadUrl(PAGE);
  }
  private void deliver(JSONObject event){
    if(ready&&ui!=null){String data=JSONObject.quote(event.toString());ui.evaluateJavascript("window.receive&&window.receive(JSON.parse("+data+"))",null);}
  }
  private void notice(String message){
    fallback=message;
    try{deliver(new JSONObject().put("type","renderer").put("value",message));}catch(JSONException ignored){}
  }
  private String fallback;
  private void boot(){
    if(service==null)return;
    service.replay(listener);requestBoot();
  }
  private void requestBoot(){
    try{service.accept(new JSONObject().put("op","boot"));}catch(JSONException ignored){}
  }
  final class Bridge{
    private final WebView owner;
    Bridge(WebView owner){this.owner=owner;}
    @JavascriptInterface public void call(String data){
      if(data==null||data.length()>29000)return;
      runOnUiThread(()->{
        if(dead||owner!=ui)return;
        try{
          JSONObject req=new JSONObject(data);String op=req.optString("op");
          if(op.matches("device(Camera|Video|Gallery|Contacts|Notifications|Location|Map)")){device.handle(op,req);}
          else if("copy".equals(op)){
            String code=req.optString("code");
            if(code.matches("[A-Za-z0-9 -]{6,16}"))((ClipboardManager)getSystemService(CLIPBOARD_SERVICE)).setPrimaryClip(ClipData.newPlainText("Código de vinculação",code));
          }else if("groqKeys".equals(op)){
            try{startActivity(new Intent(Intent.ACTION_VIEW,android.net.Uri.parse("https://console.groq.com/keys")).addCategory(Intent.CATEGORY_BROWSABLE));}catch(ActivityNotFoundException e){notice("Não há um navegador disponível.");}
          }else if(op.matches("voice(Start|Stop|Discard|Send)")){voice.handle(op,req);
          }else if(op.matches("ai(Status|Save|Remove|Ask)")){ai(req);
          }else if("boot".equals(op)){
            ready=true;boot();
            if(fallback!=null)notice(fallback);
            else if(rendererRestarts>0)notice("A tela foi restaurada. O estado da conexão é mostrado acima.");
          }else if("bootRetry".equals(op)){
            if(service!=null)service.accept(req);
            else if(!foregroundRequested)onStartEngine();
            else notice("O motor local ainda não está disponível. Diagnóstico: NYX-MOTOR-SERVICO.");
          }else if(!op.matches("voiceUpload|attachmentUpload|locationUpload|deviceContactsUpdate")&&service!=null)service.accept(req);
          else notice("O motor local ainda não está disponível. Diagnóstico: NYX-MOTOR-SERVICO.");
        }catch(JSONException ignored){}
      });
    }
  }
  @Override public void onBackPressed(){
    if(!dead&&ui!=null)ui.evaluateJavascript("window.goBack ? window.goBack() : false",x->{if(!dead&&"false".equals(x))moveTaskToBack(true);});
    else moveTaskToBack(true);
  }
  void voiceEvent(int request,String state,String error,String token){
    try{deliver(new JSONObject().put("type","voice").put("value",new JSONObject().put("request",request).put("state",state).put("error",error).put("token",token)));}catch(JSONException ignored){}
  }
  boolean submitVoice(String chat,int request,String token){
    if(service==null)return false;
    try{service.accept(new JSONObject().put("op","voiceUpload").put("id",chat).put("request",request).put("token",token));return true;}
    catch(JSONException e){return false;}
  }
  @Override public void onRequestPermissionsResult(int request,String[] permissions,int[] grants){
    super.onRequestPermissionsResult(request,permissions,grants);
    device.permission(request);
    if(request==VoiceNotes.PERMISSION)notice(grants.length>0&&grants[0]==android.content.pm.PackageManager.PERMISSION_GRANTED?"Microfone liberado. Segure o botão para gravar.":"Autorize o microfone nas configurações do Android para gravar.");
  }
  void deviceNotice(String message){try{deliver(new JSONObject().put("type","deviceNotice").put("value",message));}catch(JSONException ignored){}}
  boolean submitDevice(JSONObject req){if(service==null)return false;service.accept(req);return true;}
  @Override protected void onActivityResult(int req,int result,Intent data){super.onActivityResult(req,result,data);device.result(req,result,data);}
  @Override protected void onSaveInstanceState(Bundle state){super.onSaveInstanceState(state);device.save(state);}
  @Override protected void onResume(){super.onResume();if(ready&&service!=null)try{service.accept(new JSONObject().put("op","resume"));}catch(JSONException ignored){}}
  @Override protected void onPause(){voice.pause();super.onPause();}
  @Override protected void onDestroy(){
    voice.close();
    dead=true;ready=false;
    if(service!=null)service.detach(listener);
    if(bound)unbindService(connection);
    if(ui!=null){ui.removeJavascriptInterface("Local");ui.destroy();ui=null;}
    super.onDestroy();
  }
}
