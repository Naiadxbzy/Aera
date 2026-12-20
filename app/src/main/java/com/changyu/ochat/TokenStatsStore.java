package com.changyu.ochat;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Log;
import org.json.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;

/** Persistent local ledger of token usage so stats survive conversation deletions and edits. */
final class TokenStatsStore {
 private static final String FILE_NAME="token_stats.json";
 private static final int MAX_RECORDS=5000;
 private static final Object LOCK=new Object();
 private static List<TokenStats.Record> cached;
 private static boolean backfilled;

 static List<TokenStats.Record> load(Context context,SharedPreferences prefs){
  synchronized(LOCK){
   ensureLoaded(context);
   if(!backfilled&&prefs!=null){
    mergeFromSessionsLocked(prefs);
    backfilled=true;
    saveLocked(context);
   }
   return new ArrayList<>(cached);
  }
 }

 static void recordMessage(Context context,String sessionId,JSONObject message){
  if(context==null||message==null)return;
  TokenStats.Record record=TokenStats.Record.fromMessage(sessionId,message,0);
  if(record==null)return;
  synchronized(LOCK){
   ensureLoaded(context);
   upsertLocked(record);
   trimLocked();
   saveLocked(context);
  }
 }

 static int syncFromSessions(Context context,SharedPreferences prefs){
  if(context==null||prefs==null)return 0;
  synchronized(LOCK){
   ensureLoaded(context);
   int added=mergeFromSessionsLocked(prefs);
   backfilled=true;
   trimLocked();
   saveLocked(context);
   return added;
  }
 }

 static void clear(Context context){
  if(context==null)return;
  synchronized(LOCK){
   cached=new ArrayList<>();
   backfilled=true;
   saveLocked(context);
  }
 }

 static String briefSummary(Context context,SharedPreferences prefs){
  List<TokenStats.Record> records=load(context,prefs);
  if(records.isEmpty())return "暂无用量记录 · 支持文本 Token 计算";
  TokenStats.Summary all=TokenStats.aggregate(records,TokenStats.Period.ALL,System.currentTimeMillis());
  TokenStats.Summary today=TokenStats.aggregate(records,TokenStats.Period.TODAY,System.currentTimeMillis());
  return "累计 "+TokenStats.formatCompact(all.total)+" token（今日 "+TokenStats.formatCompact(today.total)+"）· 共 "+all.calls+" 次回复";
 }

 private static void ensureLoaded(Context context){
  if(cached!=null)return;
  cached=new ArrayList<>();
  backfilled=false;
  File file=new File(context.getFilesDir(),FILE_NAME);
  if(!file.exists())return;
  try(FileInputStream in=new FileInputStream(file)){
   ByteArrayOutputStream out=new ByteArrayOutputStream();
   byte[] buf=new byte[8192];
   int n;
   while((n=in.read(buf))>0)out.write(buf,0,n);
   JSONObject root=new JSONObject(new String(out.toByteArray(),StandardCharsets.UTF_8));
   backfilled=root.optBoolean("backfilled",false);
   JSONArray arr=root.optJSONArray("records");
   if(arr!=null){
    for(int i=0;i<arr.length();i++){
     TokenStats.Record r=TokenStats.Record.fromJson(arr.optJSONObject(i));
     if(r!=null)cached.add(r);
    }
   }
  }catch(Exception failure){
   Log.w("TokenStats","Unable to load token stats ledger",failure);
   cached=new ArrayList<>();
  }
 }

 private static int mergeFromSessionsLocked(SharedPreferences prefs){
  int added=0;
  List<JSONObject> sessions=SessionRepository.get(prefs).snapshots();
  Set<String> existing=new HashSet<>();
  for(TokenStats.Record r:cached)if(!r.id.isEmpty())existing.add(r.id);
  for(JSONObject session:sessions){
   if(session==null)continue;
   String sid=session.optString("id","");
   JSONArray messages=session.optJSONArray("messages");
   for(int i=0;messages!=null&&i<messages.length();i++){
    TokenStats.Record r=TokenStats.Record.fromMessage(sid,messages.optJSONObject(i),i);
    if(r!=null&&!r.id.isEmpty()&&existing.add(r.id)){
     cached.add(r);
     added++;
    }
   }
  }
  return added;
 }

 private static void upsertLocked(TokenStats.Record record){
  if(!record.id.isEmpty()){
   for(int i=cached.size()-1;i>=0;i--){
    if(record.id.equals(cached.get(i).id)){
     cached.set(i,record);
     return;
    }
   }
  }
  cached.add(record);
 }

 private static void trimLocked(){
  if(cached.size()<=MAX_RECORDS)return;
  cached.sort((a,b)->Long.compare(a.timestamp,b.timestamp));
  cached=new ArrayList<>(cached.subList(cached.size()-MAX_RECORDS,cached.size()));
 }

 private static void saveLocked(Context context){
  File target=new File(context.getFilesDir(),FILE_NAME);
  File temp=new File(context.getFilesDir(),FILE_NAME+".tmp");
  try{
   JSONArray arr=new JSONArray();
   for(TokenStats.Record r:cached)arr.put(r.toJson());
   JSONObject root=new JSONObject().put("version",1).put("backfilled",backfilled).put("records",arr);
   try(FileOutputStream out=new FileOutputStream(temp)){
    out.write(root.toString().getBytes(StandardCharsets.UTF_8));
    out.getFD().sync();
   }
   if(target.exists()&&!target.delete())Log.w("TokenStats","Could not replace old token stats file");
   if(!temp.renameTo(target))Log.w("TokenStats","Could not finalize token stats file");
  }catch(Exception failure){
   Log.w("TokenStats","Unable to save token stats ledger",failure);
   if(temp.exists()&&!temp.delete())Log.w("TokenStats","Could not remove temp token stats file");
  }
 }

 private TokenStatsStore(){}
}
