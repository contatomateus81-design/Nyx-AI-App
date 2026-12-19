package com.nyxwa.app;
import android.content.*;
import android.security.keystore.*;
import android.util.Base64;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import javax.crypto.*;
import javax.crypto.spec.GCMParameterSpec;
import javax.net.ssl.HttpsURLConnection;
import org.json.*;

final class Groq {
 private static final String ALIAS="nyx-groq-v1";
 private final SharedPreferences prefs;
 Groq(Context c){prefs=c.getSharedPreferences("groq",Context.MODE_PRIVATE);}
 private javax.crypto.SecretKey key(boolean create)throws Exception{
  KeyStore ks=KeyStore.getInstance("AndroidKeyStore");ks.load(null);
  if(ks.containsAlias(ALIAS))return (javax.crypto.SecretKey)ks.getKey(ALIAS,null);
  if(!create)throw new IOException();
  KeyGenerator kg=KeyGenerator.getInstance("AES","AndroidKeyStore");
  kg.init(new KeyGenParameterSpec.Builder(ALIAS,KeyProperties.PURPOSE_ENCRYPT|KeyProperties.PURPOSE_DECRYPT)
    .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build());return kg.generateKey();
 }
 private static String b64(byte[] b){return Base64.encodeToString(b,Base64.NO_WRAP);}
 private static byte[] decode(String s){return Base64.decode(s,Base64.NO_WRAP);}
 private String secret()throws Exception{
  Cipher c=Cipher.getInstance("AES/GCM/NoPadding");c.init(Cipher.DECRYPT_MODE,key(false),new GCMParameterSpec(128,decode(prefs.getString("iv",""))));
  return new String(c.doFinal(decode(prefs.getString("secret",""))),StandardCharsets.UTF_8);
 }
 private JSONObject call(String endpoint,String token,JSONObject body)throws Exception{
  HttpsURLConnection c=(HttpsURLConnection)new URL("https://api.groq.com/openai/v1/"+endpoint).openConnection();
  try{
   c.setInstanceFollowRedirects(false);c.setConnectTimeout(9000);c.setReadTimeout(18000);c.setRequestProperty("Authorization","Bearer "+token);
   if(body!=null){c.setRequestMethod("POST");c.setDoOutput(true);c.setRequestProperty("Content-Type","application/json");byte[] payload=body.toString().getBytes(StandardCharsets.UTF_8);c.setFixedLengthStreamingMode(payload.length);try(OutputStream out=c.getOutputStream()){out.write(payload);}}
   int status=c.getResponseCode();
   if(status==401||status==403)throw new IllegalArgumentException("A Groq não aceitou esta chave.");
   if(status==429)throw new IllegalArgumentException("Limite da Groq atingido. Tente mais tarde.");
   if(status==400||status==404)throw new IllegalArgumentException("A Groq não aceitou o modelo ou a solicitação.");
   if(status!=200)throw new IOException();
   try(InputStream in=c.getInputStream();ByteArrayOutputStream out=new ByteArrayOutputStream()){byte[] b=new byte[4096];int n;while((n=in.read(b))!=-1){if(out.size()+n>524288)throw new IOException();out.write(b,0,n);}return new JSONObject(new String(out.toByteArray(),StandardCharsets.UTF_8));}
  }finally{c.disconnect();}
 }
 JSONObject handle(JSONObject req)throws Exception{
  String op=req.optString("op"); JSONObject result=new JSONObject().put("action",op);
  if("aiSave".equals(op)){
   String token=req.optString("key").trim(),model=req.optString("model").trim();
   if(!token.matches("[A-Za-z0-9_\u002d]{12,300}")||!model.matches("[A-Za-z0-9_./:\u002d]{1,120}"))throw new IllegalArgumentException("Preencha a chave e o ID do modelo.");
   JSONArray data=call("models",token,null).getJSONArray("data");boolean found=false;
   for(int i=0;i<data.length();i++)if(model.equals(data.getJSONObject(i).optString("id"))){found=true;break;}
   if(!found)throw new IllegalArgumentException("Modelo não encontrado. Copie um ID disponível no console da Groq.");
   Cipher c=Cipher.getInstance("AES/GCM/NoPadding");c.init(Cipher.ENCRYPT_MODE,key(true));
   if(!prefs.edit().putString("model",model).putString("iv",b64(c.getIV())).putString("secret",b64(c.doFinal(token.getBytes(StandardCharsets.UTF_8)))).commit())throw new IOException();
  }else if("aiRemove".equals(op)){
   if(!prefs.edit().clear().commit())throw new IOException();
   KeyStore ks=KeyStore.getInstance("AndroidKeyStore");ks.load(null);ks.deleteEntry(ALIAS);
  }else if("aiAsk".equals(op)){
   String model=prefs.getString("model",""), prompt=req.optString("prompt").trim();
   if(model.isEmpty())throw new IllegalArgumentException("Configure a IA em Minha conta.");
   if(prompt.isEmpty()||prompt.length()>3000)throw new IllegalArgumentException("Digite uma pergunta de até 3.000 caracteres.");
   JSONObject body=new JSONObject().put("model",model).put("max_completion_tokens",512).put("messages",new JSONArray().put(new JSONObject().put("role","user").put("content",prompt)));
   String answer=call("chat/completions",secret(),body).getJSONArray("choices").getJSONObject(0).getJSONObject("message").optString("content","").trim();
   if(answer.isEmpty())throw new IllegalArgumentException("O modelo não devolveu uma resposta de texto.");
   result.put("answer",answer.substring(0,Math.min(answer.length(),4096))).put("chat",req.optString("chat")).put("request",req.optInt("request"));
  }
  return result.put("model",prefs.getString("model",""));
 }
}
