package com.changyu.ochat;

import org.json.*;
import java.io.IOException;
import java.util.*;

/** Provider part order is canonical. Ordinary tail deltas never rebuild the full answer. */
final class ResponseStream {
 private static final int REASONING_TEXT_OFFSET=1_000_000;
 private final Parts answer=new Parts(""),thought=new Parts("\n\n");
 private final Map<String,Integer> items=new HashMap<>();
 private final Set<Long> sequences=new HashSet<>();
 final SearchSources sources=new SearchSources();
 String searchStatus="",answerDelta="",thoughtDelta="";
 boolean searchCalled,answerReplaced,thoughtReplaced;

 String text(){return answer.snapshot();}
 String reasoning(){return thought.snapshot();}
 boolean hasText(){return answer.length>0;}
 boolean hasReasoning(){return thought.length>0;}

 void accept(String event,JSONObject data)throws Exception{
  answerDelta="";thoughtDelta="";answerReplaced=false;thoughtReplaced=false;
  String type=ReasoningText.nonNullString(data,"type");
  if(type.isEmpty())type=event==null?"":event;
  if(data.has("sequence_number")){
   long sequence=data.optLong("sequence_number",-1);
   if(sequence>=0&&!sequences.add(sequence))return;
   if(sequences.size()>262144)throw SseReader.malformed("事件数量超过限制");
  }

  sources.collect(data);
  if(type.startsWith("response.web_search_call.")){
   searchCalled=true;
   searchStatus=toolStatus(type.substring("response.web_search_call.".length()));
  }
  JSONObject item=data.optJSONObject("item");
  if(item!=null&&"web_search_call".equals(ReasoningText.nonNullString(item,"type"))){
   searchCalled=true;
   searchStatus=toolStatus(ReasoningText.nonNullString(item,"status"));
  }
  JSONObject response=data.optJSONObject("response");
  if(response!=null)inspectSearch(response);
  if("error".equals(type)||"response.failed".equals(type))throw new IOException(ApiFailure.provider(data));
  if(type.startsWith("response.refusal."))throw new IOException("refusal：模型拒绝回答");

  String id=ReasoningText.nonNullString(data,"item_id");
  if(id.isEmpty()&&item!=null)id=ReasoningText.nonNullString(item,"id");
  int output=data.optInt("output_index",items.getOrDefault(id,0));
  if(!id.isEmpty()){
   if(items.size()>=4096&&!items.containsKey(id))throw SseReader.malformed("条目数量超过限制");
   items.put(id,output);
  }
  int contentIndex=data.optInt("content_index",0);
  long contentKey=key(output,contentIndex);
  long summaryKey=key(output,data.optInt("summary_index",0));
  long reasoningContentKey=key(output,REASONING_TEXT_OFFSET+contentIndex);
  switch(type){
   case "response.output_text.delta":
    answerDelta=answer.append(contentKey,ReasoningText.nonNullString(data,"delta"));
    answerReplaced=answerDelta==null;
    break;
   case "response.output_text.done":{
    String text=ReasoningText.nonNullString(data,"text");
    if(!text.isEmpty())answerReplaced=answer.replace(contentKey,text);
    break;
   }
   case "response.content_part.added":
   case "response.content_part.done":{
    JSONObject part=data.optJSONObject("part");
    if(part!=null){
     String partType=ReasoningText.nonNullString(part,"type");
     if("output_text".equals(partType)){
      String text=ReasoningText.nonNullString(part,"text");
      if(!text.isEmpty()&&"response.content_part.done".equals(type))answerReplaced=answer.replace(contentKey,text);
     }else if(ReasoningText.isReasoningType(partType)){
      String value=ReasoningText.read(part);
      if(!value.isEmpty())thoughtReplaced=thought.replace(reasoningContentKey,value);
     }
    }
    break;
   }
   case "response.reasoning_summary_text.delta":
    thoughtDelta=thought.append(summaryKey,ReasoningText.nonNullString(data,"delta"));
    thoughtReplaced=thoughtDelta==null;
    break;
   case "response.reasoning_summary_text.done":{
    String text=ReasoningText.nonNullString(data,"text");
    if(!text.isEmpty())thoughtReplaced=thought.replace(summaryKey,text);
    break;
   }
   case "response.reasoning_text.delta":
   case "response.reasoning.delta":{
    String rDelta=ReasoningText.nonNullString(data,"delta");
    if(rDelta.isEmpty())rDelta=ReasoningText.read(data.opt("delta"));
    thoughtDelta=thought.append(reasoningContentKey,rDelta);
    thoughtReplaced=thoughtDelta==null;
    break;
   }
   case "response.reasoning_text.done":
   case "response.reasoning.done":{
    String rText=ReasoningText.nonNullString(data,"text");
    if(rText.isEmpty())rText=ReasoningText.read(data);
    if(!rText.isEmpty())thoughtReplaced=thought.replace(reasoningContentKey,rText);
    break;
   }
   case "response.reasoning_summary_part.added":
   case "response.reasoning_summary_part.done":{
    String summary=ReasoningText.read(data.optJSONObject("part"));
    if(!summary.isEmpty())thoughtReplaced=thought.replace(summaryKey,summary);
    break;
   }
   case "response.output_item.done":
    if(item!=null)replaceItem(output,item);
    break;
   case "response.completed":
   case "response.incomplete":
   case "response.cancelled":
    if(response!=null){
     if(ApiFailure.isProviderError(response,ReasoningText.nonNullString(response,"status")))throw new IOException(ApiFailure.provider(data));
     JSONArray finalOutput=response.optJSONArray("output");
     for(int i=0;finalOutput!=null&&i<finalOutput.length();i++){
      JSONObject finalItem=finalOutput.optJSONObject(i);
      if(finalItem!=null)replaceItem(i,finalItem);
     }
    }
    if(type.equals("response.incomplete")&&!hasText()&&!hasReasoning()){
     throw new IOException("token_limit：输出预算耗尽，没有可用答案");
    }
    break;
  }
 }

 void inspectSearch(JSONObject response){
  JSONArray output=response.optJSONArray("output");
  for(int i=0;output!=null&&i<output.length();i++){
   JSONObject item=output.optJSONObject(i);
   if(item!=null&&"web_search_call".equals(ReasoningText.nonNullString(item,"type"))){
    searchCalled=true;
    searchStatus=toolStatus(ReasoningText.nonNullString(item,"status"));
   }
  }
  if("incomplete".equals(ReasoningText.nonNullString(response,"status"))&&searchCalled)searchStatus="内置搜索已调用 · 回复未完成";
 }

 private static String toolStatus(String status){
  switch(status){
   case "in_progress":return "内置搜索已调用 · 准备中…";
   case "searching":return "内置搜索正在搜索…";
   case "completed":return "内置搜索完成";
   case "failed":return "内置搜索失败";
   case "incomplete":return "内置搜索未完成";
   default:return "内置搜索已调用";
  }
 }

 private void replaceItem(int output,JSONObject item)throws IOException{
  String itemType=ReasoningText.nonNullString(item,"type");
  if("reasoning".equals(itemType)){
   boolean found=false;
   JSONArray summaries=item.optJSONArray("summary");
   for(int i=0;summaries!=null&&i<summaries.length();i++){
    String value=ReasoningText.read(summaries.opt(i));
    if(!value.isEmpty()){found=true;thoughtReplaced|=thought.replace(key(output,i),value);}
   }
   JSONArray content=item.optJSONArray("content");
   for(int i=0;content!=null&&i<content.length();i++){
    String value=ReasoningText.read(content.opt(i));
    if(!value.isEmpty()){found=true;thoughtReplaced|=thought.replace(key(output,REASONING_TEXT_OFFSET+i),value);}
   }
   if(!found){
    String direct=ReasoningText.delta(item);
    if(direct.isEmpty())direct=ReasoningText.nonNullString(item,"text");
    if(!direct.isEmpty())thoughtReplaced|=thought.replace(key(output,REASONING_TEXT_OFFSET),direct);
   }
  }else if("message".equals(itemType)){
   JSONArray content=item.optJSONArray("content");
   for(int i=0;content!=null&&i<content.length();i++){
    JSONObject part=content.optJSONObject(i);
    if(part==null)continue;
    String partType=ReasoningText.nonNullString(part,"type");
    if("refusal".equals(partType))throw new IOException("refusal：模型拒绝回答");
    if("output_text".equals(partType)){
     String text=ReasoningText.nonNullString(part,"text");
     if(!text.isEmpty())answerReplaced|=answer.replace(key(output,i),text);
    }else if(ReasoningText.isReasoningType(partType)){
     String value=ReasoningText.read(part);
     if(!value.isEmpty())thoughtReplaced|=thought.replace(key(output,REASONING_TEXT_OFFSET+i),value);
    }
   }
  }
 }

 private static long key(int output,int content){return ((long)output<<32)|(content&0xffffffffL);}

 private static final class Parts {
  private final TreeMap<Long,StringBuilder> values=new TreeMap<>();
  private final String separator;
  int length;
  Parts(String separator){this.separator=separator;}

  String append(long key,String delta)throws IOException{
   if(delta.isEmpty())return "";
   ensureCapacity(key,length+delta.length());
   boolean atEnd=values.isEmpty()||key>=values.lastKey(),newPart=!values.containsKey(key);
   String prefix=newPart&&length>0?separator:"";
   values.computeIfAbsent(key,ignored->new StringBuilder()).append(delta);
   length+=delta.length();
   return atEnd?prefix+delta:null;
  }

  boolean replace(long key,String text)throws IOException{
   StringBuilder old=values.get(key);
   if(old==null&&text.isEmpty()||old!=null&&text.contentEquals(old))return false;
   int next=length-(old==null?0:old.length())+text.length();
   ensureCapacity(key,next);
   if(text.isEmpty())values.remove(key);
   else values.put(key,new StringBuilder(text));
   length=next;
   return true;
  }

  private void ensureCapacity(long key,int next)throws IOException{
   if(next>SseReader.MAX_TEXT||values.size()>=4096&&!values.containsKey(key)){
    throw new IOException("response_limit：回复超过本机可显示的大小，已保留收到的内容。");
   }
  }

  String snapshot(){
   StringBuilder result=new StringBuilder(length);
   for(StringBuilder value:values.values()){
    if(result.length()>0)result.append(separator);
    result.append(value);
   }
   return result.toString();
  }
 }
}
