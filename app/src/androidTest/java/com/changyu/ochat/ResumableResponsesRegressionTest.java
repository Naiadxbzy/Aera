package com.changyu.ochat;

import androidx.test.ext.junit.runners.AndroidJUnit4;

import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import okhttp3.HttpUrl;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Protocol;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;
import okio.Buffer;

import static org.junit.Assert.*;

@RunWith(AndroidJUnit4.class)
public class ResumableResponsesRegressionTest {
 @Test public void reconnectKeepsOutputAndSkipsDuplicateAndKeepaliveEvents()throws Exception{
  ChatApiClient client=new ChatApiClient();
  Received received=new Received();
  ResumableResponses recovery=new ResumableResponses(client,HttpUrl.get("https://api.openai.com/v1/responses"),"",received,"");
  String first=
   "data: {\"type\":\"response.created\",\"sequence_number\":0,\"response\":{\"id\":\"resp_fixture\"}}\n\n"
   +"data: {\"type\":\"response.output_text.delta\",\"sequence_number\":1,\"delta\":\"part one\"}\n\n"
   +"data: {\"type\":\"keepalive\",\"sequence_number\":99}\n\n";
  try{
   parse(client,received,recovery,first);
   fail("EOF before the final event should trigger a resume");
  }catch(ResumableResponses.ConnectionLost expected){}
  assertEquals("resp_fixture",received.id);
  assertEquals("part one",received.text);
  assertNull(received.result);
  assertEquals("1",recovery.retrievalUrl(false).queryParameter("starting_after"));
  assertEquals("true",recovery.retrievalUrl(false).queryParameter("stream"));

  String second=
   "data: {\"type\":\"response.output_text.delta\",\"sequence_number\":1,\"delta\":\"ignored\"}\n\n"
   +"data: {\"type\":\"response.output_text.delta\",\"sequence_number\":2,\"delta\":\" and two\"}\n\n"
   +"data: {\"type\":\"response.completed\",\"sequence_number\":3,\"response\":{\"id\":\"resp_fixture\",\"usage\":{\"output_tokens\":4}}}\n\n";
  parse(client,received,recovery,second);
  assertEquals("part one and two",received.text);
  assertEquals("complete",received.result.state);
  assertEquals(4,received.result.usage.optInt("output"));
 }

 @Test public void prematureEofRetrievesTheExistingResponseWithoutReplayingCreation()throws Exception{
  LinkedBlockingQueue<Request> requests=new LinkedBlockingQueue<>();
  MediaType eventStream=MediaType.get("text/event-stream");
  OkHttpClient http=new OkHttpClient.Builder().addInterceptor(chain->{
   Request request=chain.request();
   requests.add(request);
   String events;
   if("POST".equals(request.method())){
    events="data: {\"type\":\"response.created\",\"sequence_number\":0,\"response\":{\"id\":\"resp_fixture\"}}\n\n"
     +"data: {\"type\":\"response.output_text.delta\",\"sequence_number\":1,\"delta\":\"hello\"}\n\n";
   }else{
    events="data: {\"type\":\"response.output_text.delta\",\"sequence_number\":2,\"delta\":\" again\"}\n\n"
     +"data: {\"type\":\"response.completed\",\"sequence_number\":3,\"response\":{\"id\":\"resp_fixture\"}}\n\n";
   }
   return new Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("OK")
    .header("Content-Type","text/event-stream").body(ResponseBody.create(events,eventStream)).build();
  }).build();
  Received received=new Received();
  ResumableResponses recovery=new ResumableResponses(new ChatApiClient(),http,
   HttpUrl.get("https://api.openai.com/v1/responses"),"",received,"");
  recovery.create(new JSONObject().put("model","fixture").put("stream",true).put("store",false));

  assertTrue("Waiting for the retried GET to finish",received.terminal.await(8,TimeUnit.SECONDS));
  assertNull(received.error);
  assertEquals("hello again",received.text);
  assertEquals("complete",received.result.state);
  Request create=requests.remove();
  assertEquals("POST",create.method());
  assertNotNull(create.body());
  assertTrue(create.body().isOneShot());
  Buffer encoded=new Buffer();
  create.body().writeTo(encoded);
  JSONObject body=new JSONObject(encoded.readUtf8());
  assertTrue(body.getBoolean("background"));
  assertFalse(body.getBoolean("store"));
  Request reconnect=requests.remove();
  assertEquals("GET",reconnect.method());
  assertEquals("/v1/responses/resp_fixture",reconnect.url().encodedPath());
  assertEquals("1",reconnect.url().queryParameter("starting_after"));
  assertEquals("true",reconnect.url().queryParameter("stream"));
  assertTrue(requests.isEmpty());
 }

 @Test public void recoveryOnlyAcceptsCanonicalOpenAiOriginAndValidIds(){
  assertTrue(ChatApiClient.supportsResumableResponses("https://api.openai.com/v1"));
  assertTrue(ChatApiClient.supportsResumableResponses("https://api.openai.com/v1/responses"));
  assertFalse(ChatApiClient.supportsResumableResponses("http://api.openai.com/v1"));
  assertFalse(ChatApiClient.supportsResumableResponses("https://api.openai.com.evil.example/v1"));
  assertFalse(ChatApiClient.supportsResumableResponses("https://api.openai.com:444/v1"));
  assertFalse(ChatApiClient.supportsResumableResponses("https://user@api.openai.com/v1"));
  assertFalse(ChatApiClient.supportsResumableResponses("https://api.openai.com/v1/responses?key=other"));
  assertFalse(ChatApiClient.validResumableResponseId("resp_/../other"));
  assertTrue(ChatApiClient.validResumableResponseId("resp_fixture"));
 }

 private static void parse(ChatApiClient client,Received received,ResumableResponses recovery,String events)throws Exception{
  client.parseSse(new ByteArrayInputStream(events.getBytes(StandardCharsets.UTF_8)),ChatApiClient.RESPONSES,received,recovery);
 }

 private static final class Received implements ChatApiClient.StreamCallback{
  final CountDownLatch terminal=new CountDownLatch(1);
  String id="",text="",error;
  GenerationResult result;
  @Override public void onResumableResponse(String value){id=value;}
  @Override public void onDelta(String value){text+=value;}
  @Override public void onSnapshot(String value){text=value;}
  @Override public void onReasoning(String value){}
  @Override public void onStatus(String value){}
  @Override public void onDone(){}
  @Override public void onFinished(GenerationResult value){result=value;terminal.countDown();}
  @Override public void onError(String value){error=value;terminal.countDown();}
 }
}
