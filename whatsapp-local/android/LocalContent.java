package com.nyxwa.app;
import android.content.Context;
import android.net.Uri;
import android.webkit.*;
import java.io.*;
import java.util.*;
import java.util.regex.*;

final class LocalContent {
  private static final Pattern MEDIA=Pattern.compile("/media/([0-9a-f]{64}\\.(jpg|png|webp|ogg|mp3|m4a|aac|mp4|webm|3gp))");
  private static final Pattern VOICE=Pattern.compile("/voice/([0-9a-f]{32}\\.ogg)");
  private static final Pattern RANGE=Pattern.compile("bytes=(\\d{0,18})-(\\d{0,18})");
  private static final Map<String,String> MIME=new HashMap<>();
  static {String[] pairs={"jpg","image/jpeg","png","image/png","webp","image/webp","ogg","audio/ogg","mp3","audio/mpeg","m4a","audio/mp4","aac","audio/aac","mp4","video/mp4","webm","video/webm","3gp","video/3gpp"}; for(int i=0;i<pairs.length;i+=2)MIME.put(pairs[i],pairs[i+1]);}
  private static Map<String,String> headers(){Map<String,String> h=new HashMap<>();h.put("Cache-Control","no-store");h.put("X-Content-Type-Options","nosniff");return h;}
  private static WebResourceResponse fail(int code,String reason,Map<String,String> h){return new WebResourceResponse("text/plain","UTF-8",code,reason,h,new ByteArrayInputStream(new byte[0]));}
  static WebResourceResponse serve(Context c,WebResourceRequest request){
    Uri url=request.getUrl(); Map<String,String> h=headers();
    if(!"GET".equals(request.getMethod())||!"https".equals(url.getScheme())||!"nyx.local".equals(url.getEncodedAuthority())||url.getEncodedQuery()!=null)return fail(403,"Blocked",h);
    String route=url.getEncodedPath();
    try {
      if("/index.html".equals(route)&&request.isForMainFrame())return new WebResourceResponse("text/html","UTF-8",200,"OK",h,c.getAssets().open("index.html"));
      Matcher m=MEDIA.matcher(route==null?"":route);
      Matcher voice=VOICE.matcher(route==null?"":route);
      boolean draft=voice.matches();
      if(request.isForMainFrame()||(!draft&&!m.matches()))return fail(404,"Not Found",h);
      File f=new File(new File(c.getCacheDir(),draft?"voice-drafts":"chat-media"),draft?voice.group(1):m.group(1));
      long total=f.length(),first=0,last=total-1;
      if(total<=0)return fail(404,"Not Found",h);
      String range=null;for(Map.Entry<String,String> e:request.getRequestHeaders().entrySet())if("Range".equalsIgnoreCase(e.getKey()))range=e.getValue();
      h.put("Accept-Ranges","bytes");
      if(range!=null){
        Matcher r=RANGE.matcher(range);
        boolean ok=r.matches();
        if(ok){String start=r.group(1),end=r.group(2);ok=!start.isEmpty()||!end.isEmpty();
          if(ok&&start.isEmpty()){long suffix=Long.parseLong(end);first=Math.max(0,total-suffix);}
          else if(ok){first=Long.parseLong(start);if(!end.isEmpty())last=Math.min(last,Long.parseLong(end));}
        }
        if(!ok||first>=total||first>last){h.put("Content-Range","bytes */"+total);return fail(416,"Range Not Satisfiable",h);}
        h.put("Content-Range","bytes "+first+"-"+last+"/"+total);
      }
      long count=last-first+1;h.put("Content-Length",Long.toString(count));
      final RandomAccessFile input=new RandomAccessFile(f,"r");
      try{input.seek(first);}catch(IOException e){input.close();throw e;}
      InputStream stream=new InputStream(){long left=count;
        @Override public int read()throws IOException{if(left<=0)return -1;int b=input.read();if(b>=0)left--;return b;}
        @Override public int read(byte[] b,int off,int len)throws IOException{if(len==0)return 0;if(left<=0)return -1;int n=input.read(b,off,(int)Math.min(left,len));if(n>0)left-=n;return n;}
        @Override public int available(){return (int)Math.min(left,Integer.MAX_VALUE);}
        @Override public void close()throws IOException{input.close();}
      };
      return new WebResourceResponse(draft?"audio/ogg":MIME.get(m.group(2)),null,range==null?200:206,range==null?"OK":"Partial Content",h,stream);
    }catch(IOException e){return fail(404,"Not Found",headers());}
  }
}
