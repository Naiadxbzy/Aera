package com.changyu.ochat;

import java.util.*;
import java.util.regex.Pattern;

/** Splits non-fenced Markdown prose into stable top-level blocks at safe blank-line boundaries. */
final class MarkdownBlocks {
 private static final Pattern UNSAFE_SPLIT=Pattern.compile("(?m)^[ ]{0,3}\\[[^]\\r\\n]+\\]:|(?is)<(?:script|style|iframe|object|embed|noscript|template)\\b");
 private static final Pattern AUTO_LIST_ONE=Pattern.compile("^[ ]{0,3}1[.)](?:[ \\t]|$)");
 private static final Pattern LIST_ITEM_OR_INDENT=Pattern.compile("^(?:[ ]{0,3}(?:[-+*]|\\d+[.)])(?:[ \\t]|$)|[ ]{2,}|\\t)");

 private MarkdownBlocks(){}

 static List<String> splitProse(String prose){
  if(prose==null||prose.isEmpty())return Collections.emptyList();
  String trimmed=trimBlankEdges(prose);
  if(trimmed.isEmpty())return Collections.emptyList();
  if(UNSAFE_SPLIT.matcher(trimmed).find())return Collections.singletonList(trimmed);

  List<int[]> lines=lineBounds(trimmed);
  List<String> blocks=new ArrayList<>();
  int blockStart=-1,blockEnd=-1;
  boolean inDollarDisplay=false,inBracketDisplay=false,lastLineListContext=false;
  int envDepth=0;

  for(int i=0;i<lines.size();i++){
   int[] line=lines.get(i);
   boolean blank=isBlank(trimmed,line[0],line[1]);
   if(blank){
    if(blockStart<0)continue;
    if(inDollarDisplay||inBracketDisplay||envDepth>0)continue;
    int next=nextNonBlank(trimmed,lines,i+1);
    if(next<0)break;
    int[] nextLine=lines.get(next);
    if(isIndentedContinuation(trimmed,nextLine[0],nextLine[1])
     ||(lastLineListContext&&isAutoNumberedOne(trimmed,nextLine[0],nextLine[1]))){
     continue;
    }
    blocks.add(trimmed.substring(blockStart,blockEnd));
    blockStart=-1;
    blockEnd=-1;
    lastLineListContext=false;
    i=next-1;
    continue;
   }
   if(blockStart<0)blockStart=line[0];
   blockEnd=line[1];
   State state=scanMathState(trimmed,line[0],line[1],inDollarDisplay,inBracketDisplay,envDepth);
   inDollarDisplay=state.dollar;
   inBracketDisplay=state.bracket;
   envDepth=state.envDepth;
   lastLineListContext=LIST_ITEM_OR_INDENT.matcher(trimmed.substring(line[0],line[1])).find();
  }
  if(blockStart>=0&&blockEnd>blockStart)blocks.add(trimmed.substring(blockStart,blockEnd));
  return blocks;
 }

 private static final class State {
  final boolean dollar,bracket;final int envDepth;
  State(boolean dollar,boolean bracket,int envDepth){this.dollar=dollar;this.bracket=bracket;this.envDepth=envDepth;}
 }

 private static State scanMathState(String text,int start,int end,boolean dollar,boolean bracket,int envDepth){
  int codeTicks=0;
  for(int i=start;i<end;i++){
   char c=text.charAt(i);
   if(c=='`'){
    int run=1;
    while(i+run<end&&text.charAt(i+run)=='`')run++;
    if(codeTicks==0)codeTicks=run;
    else if(codeTicks==run)codeTicks=0;
    i+=run-1;
    continue;
   }
   if(codeTicks>0)continue;
   if(c=='\\'&&i+1<end){
    char next=text.charAt(i+1);
    if(next=='['){bracket=true;i++;continue;}
    if(next==']'){bracket=false;i++;continue;}
    if(matchesAt(text,i,"\\begin{",end)){envDepth++;i+=6;continue;}
    if(matchesAt(text,i,"\\end{",end)){if(envDepth>0)envDepth--;i+=4;continue;}
    i++;
    continue;
   }
   if(c=='$'&&i+1<end&&text.charAt(i+1)=='$'&&(i+2>=end||text.charAt(i+2)!='$')){
    dollar=!dollar;
    i++;
   }
  }
  return new State(dollar,bracket,envDepth);
 }

 private static boolean matchesAt(String text,int index,String literal,int end){
  return index+literal.length()<=end&&text.regionMatches(index,literal,0,literal.length());
 }

 private static List<int[]> lineBounds(String text){
  List<int[]> result=new ArrayList<>();
  int start=0,length=text.length();
  for(int i=0;i<length;i++){
   if(text.charAt(i)=='\n'){
    int end=(i>start&&text.charAt(i-1)=='\r')?i-1:i;
    result.add(new int[]{start,end});
    start=i+1;
   }
  }
  if(start<=length){
   int end=(length>start&&text.charAt(length-1)=='\r')?length-1:length;
   result.add(new int[]{start,end});
  }
  return result;
 }

 private static String trimBlankEdges(String text){
  List<int[]> lines=lineBounds(text);
  int first=0,last=lines.size()-1;
  while(first<=last&&isBlank(text,lines.get(first)[0],lines.get(first)[1]))first++;
  while(last>=first&&isBlank(text,lines.get(last)[0],lines.get(last)[1]))last--;
  if(first>last)return "";
  return text.substring(lines.get(first)[0],lines.get(last)[1]);
 }

 private static int nextNonBlank(String text,List<int[]> lines,int from){
  for(int i=from;i<lines.size();i++){
   int[] line=lines.get(i);
   if(!isBlank(text,line[0],line[1]))return i;
  }
  return -1;
 }

 private static boolean isBlank(String text,int start,int end){
  for(int i=start;i<end;i++){
   char c=text.charAt(i);
   if(c!=' '&&c!='\t'&&c!='\r')return false;
  }
  return true;
 }

 private static boolean isIndentedContinuation(String text,int start,int end){
  if(start>=end)return false;
  char first=text.charAt(start);
  if(first=='\t')return true;
  return first==' '&&start+1<end&&text.charAt(start+1)==' ';
 }

 private static boolean isAutoNumberedOne(String text,int start,int end){
  return AUTO_LIST_ONE.matcher(text.substring(start,end)).find();
 }
}
