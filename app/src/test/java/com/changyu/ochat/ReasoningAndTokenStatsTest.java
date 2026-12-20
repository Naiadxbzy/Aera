package com.changyu.ochat;

import org.json.*;
import org.junit.Test;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.*;

import static org.junit.Assert.*;

/** Regression tests for DeepSeek/multi-model reasoning extraction and TokenStats engine. */
public class ReasoningAndTokenStatsTest {
 private String event(String json){return "data: "+json+"\n\n";}

 private ReasoningTransportTest.Sink parse(String protocol,String events)throws Exception{
  ReasoningTransportTest.Sink sink=new ReasoningTransportTest.Sink();
  new ChatApiClient().parseSse(new ByteArrayInputStream(events.getBytes(StandardCharsets.UTF_8)),protocol,sink);
  return sink;
 }

 @Test public void deepseekChatAndQwen3ExposeThinkingToggleWhileDefaultStaysAutomatic()throws Exception{
  ModelCapabilities dsChat=new ModelCapabilities("deepseek-chat",ChatApiClient.CHAT_COMPLETIONS,new JSONObject());
  assertArrayEquals(new String[]{"default","none","enabled"},dsChat.efforts);
  ModelCapabilities dsV3=new ModelCapabilities("deepseek-ai/DeepSeek-V3",ChatApiClient.CHAT_COMPLETIONS,new JSONObject());
  assertArrayEquals(new String[]{"default","none","enabled"},dsV3.efforts);

  JSONArray history=new JSONArray().put(new JSONObject().put("role","user").put("content","hi"));
  ChatApiClient api=new ChatApiClient();

  JSONObject dsAuto=api.requestBody("deepseek-chat",history,.7,4096,.9,"default",ChatApiClient.CHAT_COMPLETIONS,SearchOptions.OFF);
  assertFalse(dsAuto.has("thinking"));
  assertFalse(dsAuto.has("reasoning_effort"));

  JSONObject dsEnabled=api.requestBody("deepseek-chat",history,.7,4096,.9,"enabled",ChatApiClient.CHAT_COMPLETIONS,SearchOptions.OFF);
  assertEquals("enabled",dsEnabled.getJSONObject("thinking").getString("type"));

  JSONObject dsAnthropic=api.requestBody("deepseek-chat",history,.7,4096,.9,"enabled",ChatApiClient.ANTHROPIC,SearchOptions.OFF);
  assertEquals("enabled",dsAnthropic.getJSONObject("thinking").getString("type"));

  ModelCapabilities qwen3=new ModelCapabilities("Qwen/Qwen3-32B",ChatApiClient.CHAT_COMPLETIONS,new JSONObject());
  assertEquals("qwen",qwen3.family);
  assertArrayEquals(new String[]{"default","none","enabled"},qwen3.efforts);
  JSONObject qwenEnabled=api.requestBody("Qwen/Qwen3-32B",history,.7,4096,.9,"enabled",ChatApiClient.CHAT_COMPLETIONS,SearchOptions.OFF);
  assertTrue(qwenEnabled.getBoolean("enable_thinking"));
  JSONObject qwenOff=api.requestBody("Qwen/Qwen3-32B",history,.7,4096,.9,"none",ChatApiClient.CHAT_COMPLETIONS,SearchOptions.OFF);
  assertFalse(qwenOff.getBoolean("enable_thinking"));

  JSONObject customGeminiConfig=new JSONObject().put("capabilityMode","custom").put("reasoningLevels","low,high");
  JSONObject customGemini=new ChatApiClient().withModel(customGeminiConfig)
   .requestBody("custom-gemini-next",history,.7,4096,.9,"high",ChatApiClient.GEMINI,SearchOptions.OFF)
   .getJSONObject("generationConfig").getJSONObject("thinkingConfig");
  assertTrue(customGemini.getBoolean("includeThoughts"));
  assertEquals("high",customGemini.getString("thinkingLevel"));
 }

 @Test public void chatCompletionsReadsExtendedReasoningKeysStructuredContentAndMessageFallback()throws Exception{
  ReasoningTransportTest.Sink s=parse(ChatApiClient.CHAT_COMPLETIONS,
   event("{\"choices\":[{\"delta\":{\"reasoning_content\":null,\"thinking\":\"step1 \"}}]}")+
   event("{\"choices\":[{\"delta\":{\"thought\":\"step2 \"}}]}")+
   event("{\"choices\":[{\"delta\":{\"reasoning_text\":\"step3 \"}}]}")+
   event("{\"choices\":[{\"delta\":{\"content\":[{\"type\":\"thinking\",\"thinking\":\"step4\"},{\"type\":\"text\",\"text\":\"Final \"}]}}]}")+
   event("{\"choices\":[{\"message\":{\"reasoning_content\":\"!\",\"content\":\"Answer\"},\"finish_reason\":\"stop\"}]}")+
   event("{\"choices\":[],\"usage\":{\"prompt_tokens\":100,\"completion_tokens\":40,\"prompt_cache_hit_tokens\":64}}")+
   event("[DONE]"));
  assertEquals("step1 step2 step3 step4!",s.thought.toString());
  assertEquals("Final Answer",s.answer.toString());
  assertEquals("complete",s.result.state);
  assertEquals(64L,s.result.usage.getLong("cached"));
 }

 @Test public void deepseekPrefilledOrphanCloseThinkTagIsSplitSafelyAcrossChunks()throws Exception{
  ReasoningTransportTest.Sink s=parse(ChatApiClient.CHAT_COMPLETIONS,
   event("{\"choices\":[{\"delta\":{\"content\":\"先分析问题背景\\n再验证条件\"}}]}")+
   event("{\"choices\":[{\"delta\":{\"content\":\"\\n</thi\"}}]}")+
   event("{\"choices\":[{\"delta\":{\"content\":\"nk>\\n这是最终回答\"}}]}")+
   event("{\"choices\":[{\"delta\":{\"content\":\"的补充。\" },\"finish_reason\":\"stop\"}]}")+
   event("[DONE]"));
  assertEquals("先分析问题背景\n再验证条件",s.thought.toString());
  assertEquals("这是最终回答的补充。",s.answer.toString());
  assertEquals("complete",s.result.state);
 }

 @Test public void orphanCloseThinkInsideCodeFenceOrInlineBackticksStaysLiteral()throws Exception{
  ReasoningTransportTest.Sink fenced=parse(ChatApiClient.CHAT_COMPLETIONS,
   event("{\"choices\":[{\"delta\":{\"content\":\"示例：\\n```xml\\n</think>\\n```\\n结束\"},\"finish_reason\":\"stop\"}]}")+
   event("[DONE]"));
  assertEquals("",fenced.thought.toString());
  assertEquals("示例：\n```xml\n</think>\n```\n结束",fenced.answer.toString());

  ReasoningTransportTest.Sink inline=parse(ChatApiClient.CHAT_COMPLETIONS,
   event("{\"choices\":[{\"delta\":{\"content\":\"模型会输出 `</think>` 作为结束标记。\"},\"finish_reason\":\"stop\"}]}")+
   event("[DONE]"));
  assertEquals("",inline.thought.toString());
  assertEquals("模型会输出 `</think>` 作为结束标记。",inline.answer.toString());
 }

 @Test public void alternativeLeadingTagVariantsAreExtracted(){
  String[][] cases={
   {"<thinking>plan A</thinking>Done","plan A","Done"},
   {"<thought>plan B</thought>\nDone","plan B","\nDone"},
   {"<reasoning>plan C</reasoning>Done","plan C","Done"},
   {"<|begin_of_thought|>plan D<|end_of_thought|>Done","plan D","Done"}
  };
  for(String[] c:cases){
   StringBuilder ans=new StringBuilder(),th=new StringBuilder();
   ReasoningText.Tags tags=new ReasoningText.Tags(ans::append,th::append);
   for(int i=0;i<c[0].length();i++)tags.append(c[0].substring(i,i+1));
   tags.finish();
   assertEquals(c[0],c[1],th.toString());
   assertEquals(c[0],c[2],ans.toString());
  }
 }

 @Test public void anthropicBlockTrackingNullSafetyAndTagFallbackWork()throws Exception{
  ReasoningTransportTest.Sink s=parse(ChatApiClient.ANTHROPIC,
   event("{\"type\":\"message_start\",\"message\":{\"usage\":{\"input_tokens\":50,\"cache_creation_input_tokens\":20,\"cache_read_input_tokens\":10}}}")+
   event("{\"type\":\"content_block_start\",\"index\":0,\"content_block\":{\"type\":\"thinking\",\"thinking\":null}}")+
   event("{\"type\":\"content_block_delta\",\"index\":0,\"delta\":{\"type\":\"thinking_delta\",\"thinking\":\"Step A \",\"text\":null}}")+
   event("{\"type\":\"content_block_delta\",\"index\":0,\"delta\":{\"text\":\"Step B\"}}")+
   event("{\"type\":\"content_block_delta\",\"index\":0,\"delta\":{\"type\":\"signature_delta\",\"signature\":\"opaque\"}}")+
   event("{\"type\":\"content_block_stop\",\"index\":0}")+
   event("{\"type\":\"content_block_start\",\"index\":1,\"content_block\":{\"type\":\"text\",\"text\":null}}")+
   event("{\"type\":\"content_block_delta\",\"index\":1,\"delta\":{\"type\":\"text_delta\",\"text\":\"Real answer\"}}")+
   event("{\"type\":\"message_delta\",\"delta\":{\"stop_reason\":\"end_turn\"},\"usage\":{\"output_tokens\":25}}")+
   event("{\"type\":\"message_stop\"}"));
  assertEquals("Step A Step B",s.thought.toString());
  assertEquals("Real answer",s.answer.toString());
  assertEquals(10L,s.result.usage.getLong("cached"));
  assertEquals(20L,s.result.usage.getLong("cacheWrite"));

  // DeepSeek/Qwen proxy returning <think> tags inside Anthropic text_delta
  ReasoningTransportTest.Sink taggedAnthropic=parse(ChatApiClient.ANTHROPIC,
   event("{\"type\":\"content_block_start\",\"index\":0,\"content_block\":{\"type\":\"text\",\"text\":\"\"}}")+
   event("{\"type\":\"content_block_delta\",\"index\":0,\"delta\":{\"type\":\"text_delta\",\"text\":\"<think>DeepSeek thought</think>Hello\"}}")+
   event("{\"type\":\"message_delta\",\"delta\":{\"stop_reason\":\"end_turn\"}}")+
   event("{\"type\":\"message_stop\"}"));
  assertEquals("DeepSeek thought",taggedAnthropic.thought.toString());
  assertEquals("Hello",taggedAnthropic.answer.toString());
 }

 @Test public void responsesApiReadsReasoningTextDeltasAndItemContent()throws Exception{
  ReasoningTransportTest.Sink streamed=parse(ChatApiClient.RESPONSES,
   event("{\"type\":\"response.reasoning_text.delta\",\"output_index\":0,\"content_index\":0,\"delta\":\"Chain \"}")+
   event("{\"type\":\"response.reasoning_text.delta\",\"output_index\":0,\"content_index\":0,\"delta\":\"of thought\"}")+
   event("{\"type\":\"response.output_text.delta\",\"output_index\":1,\"content_index\":0,\"delta\":\"Result\"}")+
   event("{\"type\":\"response.completed\",\"response\":{\"output\":[{\"type\":\"reasoning\",\"content\":[{\"type\":\"reasoning_text\",\"text\":\"Chain of thought\"}]},{\"type\":\"message\",\"content\":[{\"type\":\"output_text\",\"text\":\"Result\"}]}]}}"));
  assertEquals("Chain of thought",streamed.thought.toString());
  assertEquals("Result",streamed.answer.toString());

  ReasoningTransportTest.Sink finalOnly=parse(ChatApiClient.RESPONSES,
   event("{\"type\":\"response.completed\",\"response\":{\"output\":[{\"type\":\"reasoning\",\"content\":[{\"type\":\"reasoning_text\",\"text\":\"Final reasoning text\"}]},{\"type\":\"message\",\"content\":[{\"type\":\"output_text\",\"text\":\"Final answer\"}]}]}}"));
  assertEquals("Final reasoning text",finalOnly.thought.toString());
  assertEquals("Final answer",finalOnly.answer.toString());
 }

 @Test public void geminiHandlesNullTextStringThoughtAndThinkTagFallback()throws Exception{
  ReasoningTransportTest.Sink s=parse(ChatApiClient.GEMINI,
   event("{\"candidates\":[{\"content\":{\"parts\":[{\"thought\":\"Proxy thought\",\"text\":null},{\"text\":\"Answer\"}]},\"finishReason\":\"STOP\"}]}"));
  assertEquals("Proxy thought",s.thought.toString());
  assertEquals("Answer",s.answer.toString());
 }

 @Test public void tokenStatsEstimatesTextAndAggregatesPeriodsModelsAndCosts()throws Exception{
  TokenStats.EstimateResult empty=TokenStats.estimateText("");
  assertEquals(0,empty.estimatedTokens);
  assertEquals(0,empty.characters);

  TokenStats.EstimateResult mixed=TokenStats.estimateText("Hello world!\n你好世界");
  assertEquals(17,mixed.characters);
  assertEquals(4,mixed.cjkChars);
  assertEquals(13,mixed.asciiChars);
  assertEquals(2,mixed.lines);
  assertEquals(2,mixed.words);
  assertEquals(ContextBudget.estimate("Hello world!\n你好世界"),mixed.estimatedTokens);
  assertTrue(mixed.optimisticTokens<=mixed.estimatedTokens);
  assertTrue(mixed.conservativeTokens>=mixed.estimatedTokens);

  TimeZone utc=TimeZone.getTimeZone("UTC");
  Calendar cal=Calendar.getInstance(utc);
  cal.set(2026,Calendar.MAY,10,12,0,0);
  cal.set(Calendar.MILLISECOND,0);
  long now=cal.getTimeInMillis();
  long twoDaysAgo=now-2L*24*3600*1000;
  long twentyDaysAgo=now-20L*24*3600*1000;

  List<TokenStats.Record> records=Arrays.asList(
   new TokenStats.Record("m1","s1","deepseek-chat","DeepSeek Chat",now,true,1000,500,400,0,200,900,450,0.28,0.42,"USD"),
   // Duplicate ID should be ignored
   new TokenStats.Record("m1","s1","deepseek-chat","DeepSeek Chat",now,true,1000,500,400,0,200,900,450,0.28,0.42,"USD"),
   // Estimated-only record from 2 days ago
   new TokenStats.Record("m2","s1","gpt-5","GPT-5",twoDaysAgo,false,-1,-1,0,0,0,800,300,2.0,8.0,"CNY"),
   // Older record from 20 days ago
   new TokenStats.Record("m3","s2","deepseek-chat","DeepSeek Chat",twentyDaysAgo,true,2000,1000,0,0,0,0,0,0.28,0.42,"USD")
  );

  TokenStats.Summary all=TokenStats.aggregate(records,TokenStats.Period.ALL,now,utc);
  assertEquals(3,all.calls);
  assertEquals(2,all.measuredCalls);
  assertEquals(1,all.estimatedCalls);
  assertEquals(3800L,all.input);
  assertEquals(1800L,all.output);
  assertEquals(5600L,all.total);
  assertEquals(400L,all.cached);
  assertEquals(200L,all.reasoning);
  assertEquals(2,all.byModel.size());
  assertEquals("deepseek-chat",all.byModel.get(0).modelId);
  assertEquals(4500L,all.byModel.get(0).total);
  assertEquals(2,all.costs.size());
  assertTrue(all.costs.containsKey("USD"));
  assertTrue(all.costs.containsKey("CNY"));

  TokenStats.Summary today=TokenStats.aggregate(records,TokenStats.Period.TODAY,now,utc);
  assertEquals(1,today.calls);
  assertEquals(1500L,today.total);
  assertEquals(40d,today.cacheHitRate(),0.01d);

  TokenStats.Summary week=TokenStats.aggregate(records,TokenStats.Period.DAYS_7,now,utc);
  assertEquals(2,week.calls);
  assertEquals(2600L,week.total);

  TokenStats.Summary month=TokenStats.aggregate(records,TokenStats.Period.DAYS_30,now,utc);
  assertEquals(3,month.calls);

  assertEquals("999",TokenStats.formatCompact(999));
  assertEquals("1.5K",TokenStats.formatCompact(1500));
  assertEquals("125K",TokenStats.formatCompact(125000));
  assertEquals("1.25M",TokenStats.formatCompact(1_250_000));
 }
}
