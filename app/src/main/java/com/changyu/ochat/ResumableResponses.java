package com.changyu.ochat;

import android.os.SystemClock;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.IOException;
import java.util.Locale;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Pattern;

import okhttp3.Call;
import okhttp3.Callback;
import okhttp3.HttpUrl;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import okio.BufferedSink;

/** A single OpenAI background response. Only retrievals are retried after creation. */
final class ResumableResponses {
 private static final long RECOVERY_WINDOW=TimeUnit.MINUTES.toMillis(10);
 private static final Pattern ID=Pattern.compile("resp_[a-zA-Z0-9_-]{1,250}");
 private static final MediaType JSON=MediaType.get("application/json; charset=utf-8");
 private static final OkHttpClient HTTP=new OkHttpClient.Builder()
  .followRedirects(false).followSslRedirects(false).retryOnConnectionFailure(false)
  .connectTimeout(20,TimeUnit.SECONDS).readTimeout(90,TimeUnit.SECONDS).writeTimeout(120,TimeUnit.SECONDS)
  .pingInterval(25,TimeUnit.SECONDS)
  .build();
 static int pingIntervalMillis(){return HTTP.pingIntervalMillis();}
 private static final ScheduledExecutorService RETRIES=Executors.newSingleThreadScheduledExecutor();

 final ResponseStream stream=new ResponseStream();
 final NativeToolState tools=new NativeToolState();
 final JSONObject usage=new JSONObject();
 private final ChatApiClient client;
 private final OkHttpClient http;
 private final HttpUrl endpoint;
 private final String key;
 private final ChatApiClient.StreamCallback callback;
 private final AtomicBoolean cancelSent=new AtomicBoolean();
 private volatile String responseId;
 private volatile boolean cancelledByUser;
 private long cursor=-1,outageStart=-1;
 private int retryCount;

 ResumableResponses(ChatApiClient client,HttpUrl endpoint,String key,ChatApiClient.StreamCallback callback,String responseId){
  this(client,HTTP,endpoint,key,callback,responseId);
 }

 ResumableResponses(ChatApiClient client,OkHttpClient http,HttpUrl endpoint,String key,ChatApiClient.StreamCallback callback,String responseId){
  this.client=client;this.http=http;this.endpoint=endpoint;this.key=key;this.callback=callback;this.responseId=responseId;
 }

 static boolean isOpenAiEndpoint(HttpUrl url){
  return url!=null&&url.isHttps()&&"api.openai.com".equals(url.host())&&url.port()==443
   &&"/v1/responses".equals(url.encodedPath())&&url.query()==null&&url.fragment()==null
   &&url.encodedUsername().isEmpty()&&url.encodedPassword().isEmpty();
 }

 static boolean validId(String id){return id!=null&&ID.matcher(id).matches();}

 void create(JSONObject body)throws JSONException{
  body.put("background",true);
  RequestBody json=JsonRequestBody.create(body,JSON);
  RequestBody once=new RequestBody(){
   @Override public MediaType contentType(){return json.contentType();}
   @Override public long contentLength()throws IOException{return json.contentLength();}
   @Override public boolean isOneShot(){return true;}
   @Override public void writeTo(BufferedSink sink)throws IOException{json.writeTo(sink);}
  };
  request(authenticated(endpoint,"text/event-stream").post(once).build(),body,false);
 }

 void resume(){retrieve(false);}

 private void retrieve(boolean snapshot){
  if(stopped())return;
  request(authenticated(retrievalUrl(snapshot),snapshot?"application/json":"text/event-stream").get().build(),null,snapshot);
 }

 HttpUrl retrievalUrl(boolean snapshot){
  HttpUrl.Builder url=endpoint.newBuilder().addPathSegment(responseId)
   .addQueryParameter("include[]","web_search_call.action.sources");
  if(!snapshot){
   url.addQueryParameter("stream","true");
   if(cursor>=0)url.addQueryParameter("starting_after",Long.toString(cursor));
  }
  return url.build();
 }

 boolean acceptEvent(String type,JSONObject event)throws IOException{
  if("keepalive".equals(type))return false;
  JSONObject response=event.optJSONObject("response");
  if(response!=null&&!response.isNull("id")){
   String id=response.optString("id");
   if(!validId(id)||!responseId.isEmpty()&&!responseId.equals(id))throw new IOException("服务端返回了无效的响应 ID。");
   if(responseId.isEmpty()){
    responseId=id;
    if(cancelledByUser)cancelRemote();
    else callback.onResumableResponse(id);
   }
  }
  long sequence=event.optLong("sequence_number",-1);
  if(sequence>=0){
   if(sequence<=cursor)return false;
   cursor=sequence;
   outageStart=-1;retryCount=0;
  }
  return !stopped();
 }

 private void request(Request request,JSONObject initialBody,boolean snapshot){
  if(stopped())return;
  client.enqueue(http,request,new Callback(){
   @Override public void onFailure(Call call,IOException error){retry(snapshot,ApiFailure.local(error));}

   @Override public void onResponse(Call call,Response response){
    try(Response result=response){
     if(stopped())return;
     if(!result.isSuccessful()){
      int code=result.code();
      String detail=ApiFailure.http(result,ChatApiClient.RESPONSES,initialBody,key);
      if(initialBody==null&&(code==408||code==429||code>=500))retry(snapshot,detail);
      else if(initialBody==null&&!snapshot&&(code==400||code==404||code==410||code==422))retrieve(true);
      else if(initialBody==null&&(code==404||code==410))fail("服务端已无法找到原回复，可能超过了暂存时间。");
      else fail(detail);
      return;
     }
     if(result.body()==null)throw new ConnectionLost();
     String type=result.header("Content-Type");
     boolean json=type!=null&&type.toLowerCase(Locale.ROOT).contains("application/json");
     if(snapshot||json){
      JSONObject saved;
      try{saved=ChatApiClient.readJson(result);}
      catch(java.net.SocketException|java.io.InterruptedIOException|java.io.EOFException failure){throw new ConnectionLost(failure);}
      completeFromSnapshot(saved);
      return;
     }
     if(initialBody==null)callback.onStatus("已连接原回复，正在接收输出…");
     client.parseSse(result.body().byteStream(),ChatApiClient.RESPONSES,callback,ResumableResponses.this);
    }catch(ConnectionLost lost){
     boolean trySnapshot=snapshot||initialBody==null&&retryCount>=2;
     retry(trySnapshot,ApiFailure.local(lost));
    }catch(Exception failure){fail(ApiFailure.local(failure));}
   }
  });
 }

 private void completeFromSnapshot(JSONObject response)throws Exception{
  if(ApiFailure.isProviderError(response,response.optString("type")))throw new IOException(ApiFailure.provider(response));
  String id=response.optString("id");
  if(!validId(id)||!responseId.isEmpty()&&!responseId.equals(id))throw new IOException("服务端返回了无效的响应 ID。");
  if(responseId.isEmpty()){
   responseId=id;
   if(cancelledByUser){cancelRemote();return;}
   callback.onResumableResponse(id);
  }
  String status=response.optString("status"),reason;
  switch(status){
   case "queued":
   case "in_progress":
    retry(true,"正在等待服务端生成原回复。");
    return;
   case "completed":
    reason="stop";
    break;
   case "incomplete":
    JSONObject detail=response.optJSONObject("incomplete_details");
    reason=detail==null?"max_output_tokens":detail.optString("reason","max_output_tokens");
    break;
   case "cancelled":
    reason="interrupted";
    break;
   default:
    throw new IOException("服务端返回了未知的回复状态。");
  }
  String type="response."+status;
  JSONObject event=new JSONObject().put("response",response);
  tools.observe(ChatApiClient.RESPONSES,type,event,callback);
  try{stream.accept(type,event);}
  catch(IOException failure){
   if(failure.getMessage()==null||!failure.getMessage().startsWith("refusal"))throw failure;
   reason="refusal";
  }
  if(stopped())return;
  String text=stream.hasText()?stream.text():!stream.hasReasoning()?tools.fallback():"";
  if(!text.isEmpty())callback.onSnapshot(text);
  if(stream.hasReasoning())callback.onReasoningSnapshot(stream.reasoning());
  if(stream.sources.items.length()>0||stream.searchCalled)callback.onSearchSources(stream.sources,stream.searchStatus);
  GenerationResult.merge(usage,GenerationResult.usage(response.optJSONObject("usage")));
  if(text.isEmpty()&&!stream.hasReasoning()&&"stop".equals(reason))fail("模型返回了空内容。");
  else callback.onFinished(GenerationResult.of(reason,usage));
 }

 private void retry(boolean snapshot,String detail){
  if(stopped())return;
  if(responseId.isEmpty()){fail("无法取得服务端的响应 ID。\n"+detail);return;}
  long now=SystemClock.elapsedRealtime();
  if(outageStart<0)outageStart=now;
  long delay=Math.min(30_000L,1_000L<<Math.min(retryCount++,5));
  if(now-outageStart+delay>RECOVERY_WINDOW){
   fail("原回复重连已超时，已保留接收到的输出。\n"+detail);
   return;
  }
  callback.onStatus(snapshot?"正在查询服务端原回复…":"正在重连原回复…");
  RETRIES.schedule(()->retrieve(snapshot),delay,TimeUnit.MILLISECONDS);
 }

 private void fail(String detail){
  if(!stopped())callback.onError(ApiFailure.safe(detail,key));
 }

 void cancelRemote(){
  cancelledByUser=true;
  String id=responseId;
  if(id.isEmpty()||!cancelSent.compareAndSet(false,true))return;
  HttpUrl url=endpoint.newBuilder().addPathSegment(id).addPathSegment("cancel").build();
  // Closing the local call is separate from cancelling provider-side work.
  http.newCall(authenticated(url,"application/json").post(RequestBody.create(new byte[0],null)).build()).enqueue(new Callback(){
   @Override public void onFailure(Call call,IOException failure){}
   @Override public void onResponse(Call call,Response response){response.close();}
  });
 }

 private boolean stopped(){return cancelledByUser||client.cancelled();}

 private Request.Builder authenticated(HttpUrl url,String accept){
  Request.Builder request=new Request.Builder().url(url).header("Accept",accept);
  NativeProtocols.auth(request,key,ChatApiClient.RESPONSES);
  return request;
 }

 static final class ConnectionLost extends IOException {
  ConnectionLost(){super("流连接在结束事件前关闭。");}
  ConnectionLost(IOException cause){super(cause.getMessage(),cause);}
 }
}
