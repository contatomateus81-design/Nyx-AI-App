package com.nyxwa.app;
import android.content.*;import android.database.Cursor;import android.net.Uri;import android.os.ParcelFileDescriptor;import java.io.*;
public final class CaptureProvider extends ContentProvider {
 static final String AUTH="com.nyxwa.app.capture";
 static File file(Context c,String n){return new File(new File(c.getCacheDir(),"outbound"),n);}
 static boolean valid(String n){return n!=null&&n.matches("[a-f0-9]{32}\\.(jpg|png|webp|mp4|3gp)");}
 public boolean onCreate(){return true;}
 public ParcelFileDescriptor openFile(Uri u,String mode)throws FileNotFoundException{String n=u.getLastPathSegment();if(!valid(n)||u.getPathSegments().size()!=1)throw new FileNotFoundException();File f=file(getContext(),n);if(!f.isFile())throw new FileNotFoundException();return ParcelFileDescriptor.open(f,ParcelFileDescriptor.parseMode(mode));}
 static String mime(String n){if(n.endsWith(".jpg"))return "image/jpeg";if(n.endsWith(".png"))return "image/png";if(n.endsWith(".webp"))return "image/webp";if(n.endsWith(".3gp"))return "video/3gpp";return "video/mp4";}
 public String getType(Uri u){String n=u.getLastPathSegment();return valid(n)?mime(n):null;}
 public Cursor query(Uri u,String[] p,String s,String[] a,String o){return null;}public Uri insert(Uri u,ContentValues v){throw new UnsupportedOperationException();}public int delete(Uri u,String s,String[] a){return 0;}public int update(Uri u,ContentValues v,String s,String[] a){return 0;}
}