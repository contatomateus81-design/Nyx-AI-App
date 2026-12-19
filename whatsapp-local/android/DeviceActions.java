package com.nyxwa.app;
import android.Manifest;import android.app.*;import android.content.*;import android.content.pm.PackageManager;import android.database.Cursor;import android.location.*;import android.net.Uri;import android.os.*;import android.provider.*;import java.io.*;import java.util.UUID;import java.util.concurrent.*;import org.json.*;
final class DeviceActions {
 static final int CAPTURE=751,GALLERY=752,CONTACTS=753,LOCATION=754,NOTIFY=755;
 static final int MAX=48*1024*1024;
 static final ExecutorService IO=Executors.newSingleThreadExecutor();
 final MainActivity a;String target="",token="";boolean selecting;
 DeviceActions(MainActivity act,Bundle state){a=act;if(state!=null){target=state.getString("device.target","");token=state.getString("device.token","");selecting=state.getBoolean("device.selecting");}}
 void save(Bundle b){b.putString("device.target",target);b.putString("device.token",token);b.putBoolean("device.selecting",selecting);}
 boolean has(String p){return a.checkSelfPermission(p)==PackageManager.PERMISSION_GRANTED;}
 void message(String m){a.deviceNotice(m);}
 void handle(String op,JSONObject req){try{
  if(op.equals("deviceContacts")){if(has(Manifest.permission.READ_CONTACTS))contacts();else a.requestPermissions(new String[]{Manifest.permission.READ_CONTACTS},CONTACTS);return;}
  if(op.equals("deviceNotifications")){if(Build.VERSION.SDK_INT>=33&&!has(Manifest.permission.POST_NOTIFICATIONS)){a.requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS},NOTIFY);return;}if(!a.getSystemService(NotificationManager.class).areNotificationsEnabled()){Intent settings=new Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra("android.provider.extra.APP_PACKAGE",a.getPackageName()).putExtra("app_package",a.getPackageName()).putExtra("app_uid",a.getApplicationInfo().uid);try{a.startActivity(settings);}catch(ActivityNotFoundException e){a.startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,Uri.parse("package:"+a.getPackageName())));}return;}message("Notificações autorizadas.");return;}
  if(op.equals("deviceMap")){double lat=req.optDouble("lat"),lon=req.optDouble("lon");if(valid(lat,lon))a.startActivity(new Intent(Intent.ACTION_VIEW,Uri.parse("geo:"+lat+","+lon+"?q="+lat+","+lon)));return;}
  String id=req.optString("id");if(!id.matches("[0-9-]+@(s\\.whatsapp\\.net|lid|g\\.us)|[1-9][0-9]{7,14}"))return;
  if(selecting)return;target=id;
  if(op.equals("deviceLocation")){if(canLocate())locate(id);else a.requestPermissions(new String[]{Manifest.permission.ACCESS_FINE_LOCATION,Manifest.permission.ACCESS_COARSE_LOCATION},LOCATION);return;}
  if(op.equals("deviceGallery")){Intent i=new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*").putExtra(Intent.EXTRA_MIME_TYPES,new String[]{"image/jpeg","image/png","image/webp","video/mp4","video/3gpp"});selecting=true;a.startActivityForResult(i,GALLERY);return;}
  boolean video=op.equals("deviceVideo");token=newFile(video?"mp4":"jpg");Uri uri=Uri.parse("content://"+CaptureProvider.AUTH+"/"+token);
  Intent i=new Intent(video?MediaStore.ACTION_VIDEO_CAPTURE:MediaStore.ACTION_IMAGE_CAPTURE).putExtra(MediaStore.EXTRA_OUTPUT,uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION|Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
  i.setClipData(ClipData.newRawUri("Captura",uri));if(video)i.putExtra(MediaStore.EXTRA_SIZE_LIMIT,(long)MAX);selecting=true;a.startActivityForResult(i,CAPTURE);
 }catch(Exception e){if(CaptureProvider.valid(token))CaptureProvider.file(a,token).delete();token="";selecting=false;message("Não foi possível abrir este recurso no aparelho.");}}
 boolean canLocate(){return has(Manifest.permission.ACCESS_COARSE_LOCATION)||has(Manifest.permission.ACCESS_FINE_LOCATION);}
 void permission(int request){if(request==CONTACTS){if(has(Manifest.permission.READ_CONTACTS))contacts();else message("Acesso à agenda não autorizado.");}if(request==LOCATION){if(canLocate())locate(target);else message("Acesso à localização não autorizado.");}if(request==NOTIFY)message(has(Manifest.permission.POST_NOTIFICATIONS)?"Notificações autorizadas.":"Notificações não autorizadas.");}
 static boolean valid(double lat,double lon){return Math.abs(lat)<=90&&Math.abs(lon)<=180;}
 void contacts(){IO.execute(()->{JSONArray rows=new JSONArray();try(Cursor c=a.getContentResolver().query(ContactsContract.CommonDataKinds.Phone.CONTENT_URI,new String[]{"display_name","data4"},"data4 IS NOT NULL",null,null)){while(c!=null&&rows.length()<1500&&c.moveToNext()){String n=c.getString(1),name=c.getString(0);if(n!=null&&n.matches("\\+[1-9][0-9]{7,14}")&&name!=null&&!name.trim().isEmpty())rows.put(new JSONObject().put("number",n.substring(1)).put("name",name.substring(0,Math.min(100,name.length()))));}a.runOnUiThread(()->{try{if(!a.submitDevice(new JSONObject().put("op","deviceContactsUpdate").put("rows",rows)))message("Abra o Nyx conectado e importe novamente.");}catch(JSONException ignored){}});}catch(Exception e){a.runOnUiThread(()->message("Não foi possível ler a agenda."));}});}
 void locate(String id){LocationManager lm=a.getSystemService(LocationManager.class);Handler h=new Handler(Looper.getMainLooper());try{
  String p=has(Manifest.permission.ACCESS_FINE_LOCATION)&&lm.isProviderEnabled(LocationManager.GPS_PROVIDER)?LocationManager.GPS_PROVIDER:LocationManager.NETWORK_PROVIDER;
  if(!lm.isProviderEnabled(p)){message("Ative a localização do Android e tente novamente.");return;}
  message("Buscando sua localização atual…");
  final LocationListener[] cb=new LocationListener[1];Runnable timeout=()->{lm.removeUpdates(cb[0]);if(!a.isFinishing())message("Não consegui obter a localização. Tente novamente em local aberto.");};
  cb[0]=new LocationListener(){
  @Override public void onProviderEnabled(String provider){}
  @Override public void onProviderDisabled(String provider){}
  @Override public void onStatusChanged(String provider,int status,Bundle extras){}
  @Override public void onLocationChanged(Location l){if(SystemClock.elapsedRealtimeNanos()-l.getElapsedRealtimeNanos()>30_000_000_000L)return;lm.removeUpdates(cb[0]);h.removeCallbacks(timeout);if(a.isFinishing()||a.isDestroyed()||!a.hasWindowFocus())return;double lat=l.getLatitude(),lon=l.getLongitude();if(!valid(lat,lon))return;
  new AlertDialog.Builder(a).setTitle("Enviar localização atual?").setMessage("Envia um ponto no mapa para esta conversa. Sua posição não será acompanhada em tempo real.").setNegativeButton("Cancelar",null).setPositiveButton("Enviar",(d,n)->{try{if(!a.submitDevice(new JSONObject().put("op","locationUpload").put("id",id).put("lat",lat).put("lon",lon)))message("Reconecte e tente novamente.");}catch(JSONException ignored){}}).show();}};
  lm.requestLocationUpdates(p,0,0,cb[0],Looper.getMainLooper());h.postDelayed(timeout,18000);
 }catch(Exception e){message("Localização indisponível.");}}
 String newFile(String ext)throws IOException{String n=UUID.randomUUID().toString().replace("-","")+"."+ext;File f=CaptureProvider.file(a,n);f.getParentFile().mkdirs();if(!f.createNewFile())throw new IOException();return n;}
 void result(int req,int result,Intent data){if(req!=CAPTURE&&req!=GALLERY)return;selecting=false;String id=target,n=token;token="";
  if(req==CAPTURE&&CaptureProvider.valid(n)){a.revokeUriPermission(Uri.parse("content://"+CaptureProvider.AUTH+"/"+n),Intent.FLAG_GRANT_READ_URI_PERMISSION|Intent.FLAG_GRANT_WRITE_URI_PERMISSION);File f=CaptureProvider.file(a,n);if(result==Activity.RESULT_OK&&f.length()>0&&f.length()<=MAX)confirm(id,n);else{f.delete();if(result==Activity.RESULT_OK)message("A câmera não salvou a captura ou excedeu o limite de 48 MB.");}return;}
  if(req!=GALLERY||result!=Activity.RESULT_OK||data==null||data.getData()==null)return;Uri u=data.getData();if(!"content".equals(u.getScheme()))return;
  IO.execute(()->{String t=null;try{String m=a.getContentResolver().getType(u);String e="image/jpeg".equals(m)?"jpg":"image/png".equals(m)?"png":"image/webp".equals(m)?"webp":"video/mp4".equals(m)?"mp4":"video/3gpp".equals(m)?"3gp":null;if(e==null)throw new IOException();t=newFile(e);try(InputStream in=a.getContentResolver().openInputStream(u);OutputStream out=new FileOutputStream(CaptureProvider.file(a,t))){if(in==null)throw new IOException();byte[] b=new byte[65536];int total=0,k;while((k=in.read(b))!=-1){if((total+=k)>MAX)throw new IOException();out.write(b,0,k);}if(total==0)throw new IOException();}String file=t;a.runOnUiThread(()->confirm(id,file));}catch(Exception e){if(t!=null)CaptureProvider.file(a,t).delete();a.runOnUiThread(()->message("Formato não suportado ou arquivo acima de 48 MB."));}});
 }
 void confirm(String id,String n){File f=CaptureProvider.file(a,n);if(a.isDestroyed()||a.isFinishing()){f.delete();return;}boolean video=CaptureProvider.mime(n).startsWith("video/");new AlertDialog.Builder(a).setTitle(video?"Enviar vídeo?":"Enviar foto?").setMessage("A mídia selecionada será enviada para a conversa em que você abriu a câmera.").setNegativeButton("Cancelar",(d,k)->f.delete()).setOnCancelListener(d->f.delete()).setPositiveButton("Enviar",(d,k)->{try{if(a.submitDevice(new JSONObject().put("op","attachmentUpload").put("id",id).put("token",n))){message("Enviando mídia…");return;}}catch(JSONException ignored){}f.delete();message("Reconecte e tente novamente.");}).show();}
}