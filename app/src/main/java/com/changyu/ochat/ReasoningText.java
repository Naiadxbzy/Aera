package com.changyu.ochat;

import org.json.*;
import java.util.*;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/** Reads only provider-supplied readable text; opaque signatures/encrypted blocks stay opaque. */
final class ReasoningText {
 private static final String[] DELTA_KEYS={
  "reasoning_content","reasoning","reasoning_details",
  "thinking","thinking_content","thought","thoughts","thought_content",
  "reasoning_text","reasoning_summary"
 };
 private static final String[] OBJECT_TEXT_KEYS={
  "text","thinking","summary","reasoning_content","reasoning","thought","content","delta","value"
 };
 private static final Set<String> ALLOWED_TYPES=new HashSet<>(Arrays.asList(
  "text","summary_text","thinking","reasoning","thought",
  "reasoning.text","reasoning.summary","reasoning_text","reasoning_content",
  "thinking_delta","reasoning_delta","output_reasoning"
 ));
 private static final Set<String> EXPLICIT_REASONING_TYPES=new HashSet<>(Arrays.asList(
  "summary_text","thinking","reasoning","thought",
  "reasoning.text","reasoning.summary","reasoning_text","reasoning_content",
  "thinking_delta","reasoning_delta","output_reasoning"
 ));

 static String nonNullString(JSONObject obj,String key){
  if(obj==null||obj.isNull(key))return "";
  Object value=obj.opt(key);
  return value instanceof String?(String)value:"";
 }

 static boolean isReasoningType(String type){
  return type!=null&&EXPLICIT_REASONING_TYPES.contains(type.toLowerCase(Locale.ROOT));
 }

 static String delta(JSONObject value){
  if(value==null)return "";
  for(String key:DELTA_KEYS){
   String text=read(value.opt(key));
   if(!text.isEmpty())return text;
  }
  return "";
 }

 /** Extracts explicit thinking/reasoning blocks from structured content arrays (never plain text blocks). */
 static String contentReasoning(Object content){
  if(!(content instanceof JSONArray))return "";
  JSONArray parts=(JSONArray)content;
  StringBuilder out=new StringBuilder();
  for(int i=0;i<parts.length();i++){
   JSONObject part=parts.optJSONObject(i);
   if(part==null)continue;
   String type=nonNullString(part,"type").toLowerCase(Locale.ROOT);
   if(EXPLICIT_REASONING_TYPES.contains(type)){
    out.append(read(part));
   }else if(part.optBoolean("thought")&&!part.isNull("text")){
    out.append(nonNullString(part,"text"));
   }
  }
  return out.toString();
 }

 static String read(Object value){
  if(value instanceof String)return (String)value;
  if(value instanceof JSONArray){
   StringBuilder out=new StringBuilder();
   JSONArray a=(JSONArray)value;
   for(int i=0;i<a.length();i++)out.append(read(a.opt(i)));
   return out.toString();
  }
  if(!(value instanceof JSONObject))return "";
  JSONObject p=(JSONObject)value;
  String type=nonNullString(p,"type").toLowerCase(Locale.ROOT);
  if(!type.isEmpty()&&!ALLOWED_TYPES.contains(type))return "";
  for(String key:OBJECT_TEXT_KEYS){
   Object nested=p.opt(key);
   if(nested instanceof String||nested instanceof JSONArray||nested instanceof JSONObject){
    String result=read(nested);
    if(!result.isEmpty())return result;
   }
  }
  return "";
 }

 /**
  * Extracts leading reasoning tag blocks (&lt;think&gt;, &lt;thinking&gt;, &lt;thought&gt;, &lt;reasoning&gt;,
  * &lt;|thought|&gt;, &lt;|begin_of_thought|&gt;) across arbitrary chunk splits, and safely handles
  * prompt-prefilled orphan closing tags (e.g. DeepSeek/vLLM/Ollama emitting only &lt;/think&gt;).
  */
 static final class Tags {
  private static final String[][] PAIRS={
   {"<think>","</think>"},
   {"<thinking>","</thinking>"},
   {"<thought>","</thought>"},
   {"<reasoning>","</reasoning>"},
   {"<|thought|>","<|/thought|>"},
   {"<|thought|>","</|thought|>"},
   {"<|begin_of_thought|>","<|end_of_thought|>"}
  };
  private static final int MAX_ORPHAN_SCAN=131072;

  private final Consumer<String> answer,reasoning,answerSnapshot,reasoningSnapshot;
  private final BooleanSupplier hasExternalReasoning;
  private final StringBuilder pending=new StringBuilder();
  private final StringBuilder orphanBuffer=new StringBuilder();
  private int phase; // 0: undecided, 1: inside leading tag, 2: normal answer
  private String activeClose="</think>";
  private boolean orphanDone;

  Tags(Consumer<String> answer,Consumer<String> reasoning){
   this(answer,reasoning,null,null,()->true);
  }

  Tags(Consumer<String> answer,Consumer<String> reasoning,
       Consumer<String> answerSnapshot,Consumer<String> reasoningSnapshot,
       BooleanSupplier hasExternalReasoning){
   this.answer=answer;
   this.reasoning=reasoning;
   this.answerSnapshot=answerSnapshot;
   this.reasoningSnapshot=reasoningSnapshot;
   this.hasExternalReasoning=hasExternalReasoning==null?()->true:hasExternalReasoning;
  }

  void append(String text){
   if(text==null||text.isEmpty())return;
   if(phase==2){
    emitAnswer(text);
    return;
   }
   pending.append(text);
   if(phase==0){
    int first=0;
    while(first<pending.length()&&Character.isWhitespace(pending.charAt(first)))first++;
    String start=pending.substring(first).toLowerCase(Locale.ROOT);
    if(start.isEmpty())return;
    String matchedOpen=null,matchedClose=null;
    boolean possiblePrefix=false;
    for(String[] pair:PAIRS){
     String open=pair[0];
     if(start.startsWith(open)){
      matchedOpen=open;matchedClose=pair[1];break;
     }
     if(start.length()<open.length()&&open.startsWith(start))possiblePrefix=true;
    }
    if(matchedOpen==null){
     if(possiblePrefix)return;
     String flushed=pending.toString();
     pending.setLength(0);
     phase=2;
     emitAnswer(flushed);
     return;
    }
    pending.delete(0,first+matchedOpen.length());
    activeClose=matchedClose;
    phase=1;
    orphanDone=true;
   }
   String current=pending.toString(),lower=current.toLowerCase(Locale.ROOT);
   int close=lower.indexOf(activeClose);
   // Also accept alternate closing spelling for <|thought|>
   String matchedClose=activeClose;
   if(close<0&&"<|/thought|>".equals(activeClose)){
    int alt=lower.indexOf("</|thought|>");
    if(alt>=0){close=alt;matchedClose="</|thought|>";}
   }
   if(close>=0){
    if(close>0)reasoning.accept(current.substring(0,close));
    String tail=current.substring(close+matchedClose.length());
    pending.setLength(0);
    phase=2;
    orphanDone=true;
    if(!tail.isEmpty())answer.accept(tail);
    return;
   }
   int hold=trailingClosePrefix(lower,activeClose);
   if("<|/thought|>".equals(activeClose))hold=Math.max(hold,trailingClosePrefix(lower,"</|thought|>"));
   int emit=current.length()-hold;
   if(emit>0){
    reasoning.accept(current.substring(0,emit));
    pending.delete(0,emit);
   }
  }

  private void emitAnswer(String text){
   if(orphanDone||answerSnapshot==null||reasoningSnapshot==null||hasExternalReasoning.getAsBoolean()){
    orphanDone=true;
    orphanBuffer.setLength(0);
    answer.accept(text);
    return;
   }
   if(orphanBuffer.length()+text.length()>MAX_ORPHAN_SCAN){
    orphanDone=true;
    orphanBuffer.setLength(0);
    answer.accept(text);
    return;
   }
   orphanBuffer.append(text);
   if(trySplitOrphanClose()){
    orphanDone=true;
    orphanBuffer.setLength(0);
    return;
   }
   answer.accept(text);
  }

  private boolean trySplitOrphanClose(){
   String full=orphanBuffer.toString();
   String lower=full.toLowerCase(Locale.ROOT);
   int bestIndex=-1;
   String bestOpen=null,bestClose=null;
   for(String[] pair:PAIRS){
    int idx=lower.indexOf(pair[1]);
    if(idx>=0&&(bestIndex<0||idx<bestIndex)){
     bestIndex=idx;bestOpen=pair[0];bestClose=pair[1];
    }
   }
   if(bestIndex<=0)return false;
   String before=full.substring(0,bestIndex);
   if(before.trim().isEmpty())return false;
   // If the matching opening tag appears earlier, it's an inline example, not a prefilled prompt tag.
   if(before.toLowerCase(Locale.ROOT).contains(bestOpen))return false;
   // Never split closing tags inside Markdown fenced code blocks or inline code spans.
   if(insideCode(before))return false;
   String after=full.substring(bestIndex+bestClose.length());
   if(after.startsWith("\r\n"))after=after.substring(2);
   else if(after.startsWith("\n"))after=after.substring(1);
   reasoningSnapshot.accept(before.replaceAll("[ \\t\\r\\n]+$",""));
   answerSnapshot.accept(after);
   return true;
  }

  private static boolean insideCode(String prefix){
   boolean inFence=false;
   String fenceMarker="";
   int lineStart=0;
   for(int i=0;i<=prefix.length();i++){
    if(i==prefix.length()||prefix.charAt(i)=='\n'){
     String line=prefix.substring(lineStart,i).trim();
     if(!inFence){
      if(line.startsWith("```")){inFence=true;fenceMarker="```";}
      else if(line.startsWith("~~~")){inFence=true;fenceMarker="~~~";}
     }else if(line.startsWith(fenceMarker)){
      inFence=false;fenceMarker="";
     }
     lineStart=i+1;
    }
   }
   if(inFence)return true;
   int lastNl=prefix.lastIndexOf('\n');
   String currentLine=lastNl>=0?prefix.substring(lastNl+1):prefix;
   int ticks=0;
   for(int i=0;i<currentLine.length();i++)if(currentLine.charAt(i)=='`')ticks++;
   return (ticks%2)==1;
  }

  private static int trailingClosePrefix(String lower,String closeTag){
   for(int size=Math.min(closeTag.length()-1,lower.length());size>0;size--){
    if(closeTag.startsWith(lower.substring(lower.length()-size)))return size;
   }
   return 0;
  }

  void finish(){
   if(pending.length()>0){
    String leftover=pending.toString();
    pending.setLength(0);
    if(phase==1)reasoning.accept(leftover);
    else emitAnswer(leftover);
   }
   orphanBuffer.setLength(0);
  }
 }

 private ReasoningText(){}
}
