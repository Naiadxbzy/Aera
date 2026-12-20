package com.changyu.ochat;

import org.json.*;
import java.text.DecimalFormat;
import java.text.SimpleDateFormat;
import java.util.*;

/** Pure-Java token usage aggregation, cost calculation, and local text token estimation. */
final class TokenStats {
 enum Period {
  ALL("全部"),
  TODAY("今日"),
  DAYS_7("近 7 天"),
  DAYS_30("近 30 天");

  final String label;
  Period(String label){this.label=label;}
 }

 static final class Record {
  final String id,sessionId,modelId,modelName,currency;
  final long timestamp,input,output,cached,cacheWrite,reasoning;
  final long estimatedInput,estimatedOutput;
  final boolean measured;
  final double inputPrice,outputPrice;

  Record(String id,String sessionId,String modelId,String modelName,long timestamp,
         boolean measured,long input,long output,long cached,long cacheWrite,long reasoning,
         long estimatedInput,long estimatedOutput,double inputPrice,double outputPrice,String currency){
   this.id=id==null?"":id;
   this.sessionId=sessionId==null?"":sessionId;
   this.modelId=modelId==null?"":modelId;
   this.modelName=(modelName==null||modelName.trim().isEmpty())?(this.modelId.isEmpty()?"未知模型":this.modelId):modelName.trim();
   this.timestamp=Math.max(0L,timestamp);
   this.measured=measured;
   this.input=input;
   this.output=output;
   this.cached=Math.max(0L,cached);
   this.cacheWrite=Math.max(0L,cacheWrite);
   this.reasoning=Math.max(0L,reasoning);
   this.estimatedInput=Math.max(0L,estimatedInput);
   this.estimatedOutput=Math.max(0L,estimatedOutput);
   this.inputPrice=inputPrice;
   this.outputPrice=outputPrice;
   this.currency=(currency==null||currency.trim().isEmpty())?"USD":currency.trim().toUpperCase(Locale.ROOT);
  }

  long effectiveInput(){return measured&&input>=0?input:estimatedInput;}
  long effectiveOutput(){return measured&&output>=0?output:estimatedOutput;}
  long effectiveTotal(){return effectiveInput()+effectiveOutput();}
  boolean hasPricing(){return inputPrice>=0d||outputPrice>=0d;}

  double estimatedCost(){
   if(!hasPricing())return -1d;
   double inRate=Math.max(0d,inputPrice),outRate=Math.max(0d,outputPrice);
   return (effectiveInput()*inRate+effectiveOutput()*outRate)/1_000_000d;
  }

  JSONObject toJson()throws JSONException{
   JSONObject o=new JSONObject();
   o.put("id",id).put("sessionId",sessionId).put("modelId",modelId).put("modelName",modelName)
    .put("timestamp",timestamp).put("measured",measured)
    .put("input",input).put("output",output)
    .put("cached",cached).put("cacheWrite",cacheWrite).put("reasoning",reasoning)
    .put("estimatedInput",estimatedInput).put("estimatedOutput",estimatedOutput)
    .put("currency",currency);
   if(inputPrice>=0d)o.put("inputPrice",inputPrice);
   if(outputPrice>=0d)o.put("outputPrice",outputPrice);
   return o;
  }

  static Record fromJson(JSONObject o){
   if(o==null)return null;
   return new Record(
    o.optString("id",""),
    o.optString("sessionId",""),
    o.optString("modelId",""),
    o.optString("modelName",""),
    o.optLong("timestamp",0L),
    o.optBoolean("measured",false),
    o.optLong("input",-1L),
    o.optLong("output",-1L),
    o.optLong("cached",0L),
    o.optLong("cacheWrite",0L),
    o.optLong("reasoning",0L),
    o.optLong("estimatedInput",0L),
    o.optLong("estimatedOutput",0L),
    o.has("inputPrice")?o.optDouble("inputPrice",-1d):-1d,
    o.has("outputPrice")?o.optDouble("outputPrice",-1d):-1d,
    o.optString("currency","USD")
   );
  }

  static Record fromMessage(String sessionId,JSONObject message,int fallbackIndex){
   if(message==null||message.optBoolean("user"))return null;
   JSONObject usage=message.optJSONObject("usage");
   boolean hasInput=usage!=null&&usage.has("input")&&!usage.isNull("input")&&usage.optLong("input",-1L)>=0L;
   boolean hasOutput=usage!=null&&usage.has("output")&&!usage.isNull("output")&&usage.optLong("output",-1L)>=0L;
   boolean measured=hasInput||hasOutput;
   String answer=ReasoningText.nonNullString(message,"text");
   String thought=ReasoningText.nonNullString(message,"reasoningContent");
   if(message.optBoolean("error")&&!measured&&answer.trim().isEmpty()&&thought.trim().isEmpty())return null;
   long inTokens=hasInput?usage.optLong("input",0L):-1L;
   long outTokens=hasOutput?usage.optLong("output",0L):-1L;
   long cached=usage==null?0L:Math.max(0L,usage.optLong("cached",0L));
   long cacheWrite=usage==null?0L:Math.max(0L,usage.optLong("cacheWrite",0L));
   long reasoning=usage==null?0L:Math.max(0L,usage.optLong("reasoning",0L));
   long estIn=Math.max(0L,message.optLong("estimatedInputTokens",0L));
   long estOut=estimateMessageOutputTokens(answer,thought);
   if(!measured&&estIn==0L&&estOut==0L)return null;
   String id=ReasoningText.nonNullString(message,"id");
   long ts=message.optLong("timestamp",0L);
   if(id.isEmpty())id=(sessionId==null?"":sessionId)+":"+ts+":"+fallbackIndex;
   String modelId=ReasoningText.nonNullString(message,"modelId");
   String modelName=ReasoningText.nonNullString(message,"modelName");
   JSONObject pricing=message.optJSONObject("pricing");
   double inPrice=parsePrice(pricing,"inputPrice");
   double outPrice=parsePrice(pricing,"outputPrice");
   String currency=pricing==null?"USD":ReasoningText.nonNullString(pricing,"currency");
   return new Record(id,sessionId,modelId,modelName,ts,measured,inTokens,outTokens,cached,cacheWrite,reasoning,estIn,estOut,inPrice,outPrice,currency);
  }
 }

 static final class ModelSummary {
  final String modelId,modelName;
  int calls,measuredCalls,estimatedCalls;
  long input,output,total,cached,cacheWrite,reasoning;
  final Map<String,Double> costs=new LinkedHashMap<>();

  ModelSummary(String modelId,String modelName){
   this.modelId=modelId;
   this.modelName=modelName;
  }

  void add(Record r){
   calls++;
   if(r.measured)measuredCalls++;else estimatedCalls++;
   long in=r.effectiveInput(),out=r.effectiveOutput();
   input+=in;output+=out;total+=in+out;
   cached+=r.cached;cacheWrite+=r.cacheWrite;reasoning+=r.reasoning;
   double cost=r.estimatedCost();
   if(cost>=0d)costs.put(r.currency,costs.getOrDefault(r.currency,0d)+cost);
  }
 }

 static final class DaySummary {
  final String label;
  final long dayStartMs;
  int calls;
  long input,output,total;

  DaySummary(String label,long dayStartMs){
   this.label=label;
   this.dayStartMs=dayStartMs;
  }
 }

 static final class Summary {
  int calls,measuredCalls,estimatedCalls;
  long input,output,total,cached,cacheWrite,reasoning;
  long measuredInput,measuredOutput,estimatedInput,estimatedOutput;
  final Map<String,Double> costs=new LinkedHashMap<>();
  final List<ModelSummary> byModel=new ArrayList<>();
  final List<DaySummary> daily=new ArrayList<>();

  double cacheHitRate(){
   if(input<=0L||cached<=0L)return 0d;
   return Math.min(100d,cached*100d/input);
  }
 }

 static final class EstimateResult {
  final int characters,cjkChars,asciiChars,otherChars,lines,words;
  final int estimatedTokens,optimisticTokens,conservativeTokens;

  EstimateResult(int characters,int cjkChars,int asciiChars,int otherChars,int lines,int words,
                 int estimatedTokens,int optimisticTokens,int conservativeTokens){
   this.characters=characters;
   this.cjkChars=cjkChars;
   this.asciiChars=asciiChars;
   this.otherChars=otherChars;
   this.lines=lines;
   this.words=words;
   this.estimatedTokens=estimatedTokens;
   this.optimisticTokens=optimisticTokens;
   this.conservativeTokens=conservativeTokens;
  }
 }

 static long estimateMessageOutputTokens(String answer,String thought){
  long total=0L;
  if(answer!=null&&!answer.isEmpty())total+=ContextBudget.estimate(answer);
  if(thought!=null&&!thought.isEmpty())total+=ContextBudget.estimate(thought);
  return total;
 }

 static EstimateResult estimateText(String text){
  if(text==null||text.isEmpty())return new EstimateResult(0,0,0,0,0,0,0,0,0);
  int chars=text.length(),cjk=0,ascii=0,other=0,lines=1,words=0;
  boolean inWord=false;
  for(int i=0;i<chars;i++){
   char c=text.charAt(i);
   if(c=='\n')lines++;
   if(c<128){
    ascii++;
    if(Character.isLetterOrDigit(c)){
     if(!inWord){words++;inWord=true;}
    }else inWord=false;
   }else{
    inWord=false;
    if(isCjk(c))cjk++;
    else other++;
   }
  }
  // Primary estimate aligns with ContextBudget.estimate for consistency across the app.
  int primary=ContextBudget.estimate(text);
  // Typical BPE range: ~4 ASCII chars/token & ~0.7-1.1 token/CJK char (optimistic) to ContextBudget (conservative).
  int optimistic=Math.max(1,(int)Math.ceil(ascii/4.0+cjk*0.75+other*1.0));
  int conservative=Math.max(primary,(int)Math.ceil(ascii/2.6+cjk*1.45+other*1.6));
  if(optimistic>primary)optimistic=primary;
  return new EstimateResult(chars,cjk,ascii,other,lines,words,primary,optimistic,conservative);
 }

 private static boolean isCjk(char c){
  Character.UnicodeBlock block=Character.UnicodeBlock.of(c);
  return block==Character.UnicodeBlock.CJK_UNIFIED_IDEOGRAPHS
   ||block==Character.UnicodeBlock.CJK_UNIFIED_IDEOGRAPHS_EXTENSION_A
   ||block==Character.UnicodeBlock.CJK_COMPATIBILITY_IDEOGRAPHS
   ||block==Character.UnicodeBlock.CJK_SYMBOLS_AND_PUNCTUATION
   ||block==Character.UnicodeBlock.HIRAGANA
   ||block==Character.UnicodeBlock.KATAKANA
   ||block==Character.UnicodeBlock.HANGUL_SYLLABLES;
 }

 static Summary aggregate(List<Record> records,Period period,long nowMs){
  return aggregate(records,period,nowMs,TimeZone.getDefault());
 }

 static Summary aggregate(List<Record> records,Period period,long nowMs,TimeZone tz){
  Summary summary=new Summary();
  long startOfToday=startOfDay(nowMs,tz);
  long cutoff=0L;
  if(period==Period.TODAY)cutoff=startOfToday;
  else if(period==Period.DAYS_7)cutoff=addDays(startOfToday,-6,tz);
  else if(period==Period.DAYS_30)cutoff=addDays(startOfToday,-29,tz);

  // Build 7-day buckets ending today.
  SimpleDateFormat dayFmt=new SimpleDateFormat("MM-dd",Locale.ROOT);
  dayFmt.setTimeZone(tz);
  long[] dayStarts=new long[7];
  for(int i=0;i<7;i++){
   dayStarts[i]=addDays(startOfToday,i-6,tz);
   summary.daily.add(new DaySummary(dayFmt.format(new Date(dayStarts[i])),dayStarts[i]));
  }
  long dayBucketEnd=addDays(startOfToday,1,tz);

  Map<String,ModelSummary> models=new LinkedHashMap<>();
  Set<String> seenIds=new HashSet<>();
  if(records!=null){
   for(Record r:records){
    if(r==null)continue;
    if(!r.id.isEmpty()&&!seenIds.add(r.id))continue;
    if(period!=Period.ALL&&r.timestamp<cutoff)continue;
    summary.calls++;
    long in=r.effectiveInput(),out=r.effectiveOutput();
    if(r.measured){
     summary.measuredCalls++;
     summary.measuredInput+=in;
     summary.measuredOutput+=out;
    }else{
     summary.estimatedCalls++;
     summary.estimatedInput+=in;
     summary.estimatedOutput+=out;
    }
    summary.input+=in;
    summary.output+=out;
    summary.total+=in+out;
    summary.cached+=r.cached;
    summary.cacheWrite+=r.cacheWrite;
    summary.reasoning+=r.reasoning;
    double cost=r.estimatedCost();
    if(cost>=0d)summary.costs.put(r.currency,summary.costs.getOrDefault(r.currency,0d)+cost);

    String modelKey=!r.modelId.isEmpty()?r.modelId:r.modelName;
    ModelSummary ms=models.get(modelKey);
    if(ms==null){
     ms=new ModelSummary(r.modelId,r.modelName);
     models.put(modelKey,ms);
    }
    ms.add(r);

    if(r.timestamp>=dayStarts[0]&&r.timestamp<dayBucketEnd){
     for(int i=6;i>=0;i--){
      if(r.timestamp>=dayStarts[i]){
       DaySummary d=summary.daily.get(i);
       d.calls++;d.input+=in;d.output+=out;d.total+=in+out;
       break;
      }
     }
    }
   }
  }
  summary.byModel.addAll(models.values());
  summary.byModel.sort((a,b)->Long.compare(b.total,a.total));
  return summary;
 }

 static Summary aggregateSession(JSONObject session){
  List<Record> records=new ArrayList<>();
  if(session!=null){
   String sid=session.optString("id","");
   JSONArray messages=session.optJSONArray("messages");
   for(int i=0;messages!=null&&i<messages.length();i++){
    Record r=Record.fromMessage(sid,messages.optJSONObject(i),i);
    if(r!=null)records.add(r);
   }
  }
  return aggregate(records,Period.ALL,System.currentTimeMillis());
 }

 static String sessionContextText(JSONObject session){
  if(session==null)return "";
  JSONArray messages=session.optJSONArray("messages");
  if(messages==null||messages.length()==0)return "";
  StringBuilder out=new StringBuilder();
  for(int i=0;i<messages.length();i++){
   JSONObject m=messages.optJSONObject(i);
   if(m==null)continue;
   String text=ReasoningText.nonNullString(m,"text").trim();
   if(text.isEmpty())continue;
   if(out.length()>0)out.append("\n\n");
   out.append(m.optBoolean("user")?"[用户] ":"[助手] ").append(text);
  }
  return out.toString();
 }

 static String formatCompact(long value){
  if(value<0L)value=0L;
  if(value<1000L)return String.valueOf(value);
  if(value<1_000_000L){
   double k=value/1000d;
   return k>=100d?String.format(Locale.ROOT,"%.0fK",k):String.format(Locale.ROOT,"%.1fK",k);
  }
  if(value<1_000_000_000L){
   double m=value/1_000_000d;
   return m>=100d?String.format(Locale.ROOT,"%.1fM",m):String.format(Locale.ROOT,"%.2fM",m);
  }
  return String.format(Locale.ROOT,"%.2fB",value/1_000_000_000d);
 }

 static String formatExact(long value){
  return new DecimalFormat("#,###").format(Math.max(0L,value));
 }

 static String formatCosts(Map<String,Double> costs){
  if(costs==null||costs.isEmpty())return "未配置单价";
  StringBuilder out=new StringBuilder();
  for(Map.Entry<String,Double> e:costs.entrySet()){
   if(out.length()>0)out.append(" · ");
   out.append(formatPriceAmount(e.getValue(),e.getKey()));
  }
  return out.toString();
 }

 static String formatPriceAmount(double amount,String currency){
  String cur=(currency==null||currency.trim().isEmpty())?"USD":currency.trim().toUpperCase(Locale.ROOT);
  String pattern=amount==0d?"0.0000":amount<0.01d?"%.6f":amount<1d?"%.4f":"%.3f";
  if(amount==0d)return "0.0000 "+cur;
  return String.format(Locale.ROOT,pattern,amount)+" "+cur;
 }

 static double parsePrice(JSONObject pricing,String key){
  if(pricing==null)return -1d;
  String raw=ReasoningText.nonNullString(pricing,key).trim();
  if(raw.isEmpty())return -1d;
  try{
   double v=Double.parseDouble(raw);
   return Double.isFinite(v)&&v>=0d?v:-1d;
  }catch(NumberFormatException ignored){
   return -1d;
  }
 }

 private static long startOfDay(long nowMs,TimeZone tz){
  Calendar c=Calendar.getInstance(tz);
  c.setTimeInMillis(nowMs);
  c.set(Calendar.HOUR_OF_DAY,0);
  c.set(Calendar.MINUTE,0);
  c.set(Calendar.SECOND,0);
  c.set(Calendar.MILLISECOND,0);
  return c.getTimeInMillis();
 }

 private static long addDays(long baseMs,int days,TimeZone tz){
  Calendar c=Calendar.getInstance(tz);
  c.setTimeInMillis(baseMs);
  c.add(Calendar.DAY_OF_MONTH,days);
  return c.getTimeInMillis();
 }

 private TokenStats(){}
}
