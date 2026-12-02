package com.changyu.ochat;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

public class ChatRecoveryRegressionTest {
 private static final long ACCEPTED_AT=1000;
 private static final String OPENAI="https://api.openai.com/v1";

 @Test public void restoresTheSameReplyAndItsSavedText()throws Exception{
  JSONObject draft=draft();
  JSONObject message=message();
  ChatGenerationService.Run run=ChatGenerationService.restoreRun("session",draft,message,
    providers(OPENAI,"current-key"),ACCEPTED_AT-1);

  assertNotNull(run);
  assertTrue(run.restoring);
  assertEquals("resp_existing",run.responseId);
  assertEquals(ACCEPTED_AT,run.responseAcceptedAt);
  assertEquals("reply",run.id);
  assertEquals("session",run.sessionId);
  assertEquals("branch",run.branchId);
  assertEquals("official",run.providerId);
  assertEquals(ChatApiClient.RESPONSES,run.protocol);
  assertEquals(OPENAI,run.base);
  assertEquals("current-key",run.key);
  assertEquals("已保存的正文",run.answer());
  assertEquals("已保存的思考",run.thought());
  assertEquals("模型",run.configuredModel.optString("displayName"));
 }

 @Test public void explicitUserStopPreventsRestoringTheReply()throws Exception{
  JSONObject draft=draft();
  JSONObject message=message();
  JSONArray providers=providers(OPENAI,"current-key");

  assertNull(ChatGenerationService.restoreRun("session",draft,message,providers,ACCEPTED_AT));
  assertNull(ChatGenerationService.restoreRun("session",draft,message,providers,ACCEPTED_AT+1));
 }

 @Test public void refusesRecoveryWithoutTheOriginalOfficialProviderOrValidId()throws Exception{
  JSONObject draft=draft();
  JSONObject message=message();

  assertNull(ChatGenerationService.restoreRun("session",draft,message,new JSONArray(),0));
  assertNull(ChatGenerationService.restoreRun("session",draft,message,providers(OPENAI," "),0));
  assertNull(ChatGenerationService.restoreRun("session",draft,message,
    providers("https://api.openai.com.example/v1","test-key"),0));
  draft.put("responseId","resp_invalid/other");
  assertNull(ChatGenerationService.restoreRun("session",draft,message,providers(OPENAI,"test-key"),0));
 }

 @Test public void replayKeepsTheCheckpointVisibleAndAppendsNewTextOnce(){
  StreamingMarkdown output=new StreamingMarkdown(new StringBuffer("已保存"),()->{});
  ChatGenerationService.ReplayText replay=new ChatGenerationService.ReplayText(output,true);

  replay.update("已",false);
  assertEquals("已保存",output.snapshot());
  replay.update("已保",true);
  assertEquals("已保存",output.snapshot());
  replay.update("存",false);
  assertEquals("已保存",output.snapshot());
  replay.update("，继续",false);
  replay.complete();
  assertEquals("已保存，继续",output.snapshot());
 }

 @Test public void aSuccessfulReplayCanReturnAShorterCanonicalReply(){
  StreamingMarkdown output=new StreamingMarkdown(new StringBuffer("尚未完成的回复"),()->{});
  ChatGenerationService.ReplayText replay=new ChatGenerationService.ReplayText(output,true);

  replay.update("完成",true);
  assertEquals("尚未完成的回复",output.snapshot());
  replay.complete();
  assertEquals("完成",output.snapshot());
 }

 @Test public void streamingClientsEnableHttp2KeepalivePing(){
  assertEquals(25_000,ChatApiClient.pingIntervalMillis());
  assertEquals(25_000,ResumableResponses.pingIntervalMillis());
  assertEquals(25_000,MediaHttp.pingIntervalMillis());
 }

 private static JSONObject draft()throws Exception{
  return new JSONObject().put("responseId","resp_existing").put("responseAcceptedAt",ACCEPTED_AT)
    .put("providerId","official").put("branchId","branch");
 }

 private static JSONObject message()throws Exception{
  return new JSONObject().put("id","reply").put("text","已保存的正文").put("reasoningContent","已保存的思考")
    .put("modelId","test-model").put("timestamp",900).put("pricing",new JSONObject().put("displayName","模型"));
 }

 private static JSONArray providers(String base,String key)throws Exception{
  return new JSONArray().put(new JSONObject().put("id","official").put("api",base).put("apiKey",key));
 }
}
