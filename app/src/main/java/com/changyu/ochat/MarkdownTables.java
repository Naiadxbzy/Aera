package com.changyu.ochat;

import java.util.*;

/** Pure-Java GFM pipe-table detector and incremental splitter for zero-twitch table rendering. */
final class MarkdownTables {
 static final int ALIGN_LEFT=0, ALIGN_CENTER=1, ALIGN_RIGHT=2;

 static final class Table {
  final List<String> headers;
  final List<Integer> alignments;
  final List<List<String>> rows;

  Table(List<String> headers,List<Integer> alignments,List<List<String>> rows){
   this.headers=headers;
   this.alignments=alignments;
   this.rows=rows;
  }

  int columns(){return headers.size();}
 }

 static final class Segment {
  final boolean table;
  final String source;
  final Table parsed;

  private Segment(boolean table,String source,Table parsed){
   this.table=table;
   this.source=source;
   this.parsed=parsed;
  }

  static Segment prose(String source){return new Segment(false,source,null);}
  static Segment table(String source,Table parsed){return new Segment(true,source,parsed);}
 }

 static List<Segment> split(String proseBlock){
  if(proseBlock==null||proseBlock.isEmpty())return Collections.emptyList();
  if(proseBlock.indexOf('|')<0)return Collections.singletonList(Segment.prose(proseBlock));

  List<int[]> lines=lineBounds(proseBlock);
  if(lines.size()<2)return Collections.singletonList(Segment.prose(proseBlock));

  List<Segment> segments=new ArrayList<>();
  int proseStart=-1,proseEnd=-1;
  int i=0;
  while(i<lines.size()){
   if(i+1<lines.size()){
    String headerLine=proseBlock.substring(lines.get(i)[0],lines.get(i)[1]);
    String delimLine=proseBlock.substring(lines.get(i+1)[0],lines.get(i+1)[1]);
    List<String> headers=parseHeader(headerLine);
    List<Integer> alignments=headers==null?null:parseDelimiter(delimLine,headers.size());
    if(headers!=null&&alignments!=null){
     if(proseStart>=0&&proseEnd>proseStart){
      String before=proseBlock.substring(proseStart,proseEnd).trim();
      if(!before.isEmpty())segments.add(Segment.prose(before));
      proseStart=-1;proseEnd=-1;
     }
     int tableStart=lines.get(i)[0];
     int tableEnd=lines.get(i+1)[1];
     List<List<String>> rows=new ArrayList<>();
     int j=i+2;
     while(j<lines.size()){
      String rowLine=proseBlock.substring(lines.get(j)[0],lines.get(j)[1]);
      if(!isTableRow(rowLine))break;
      rows.add(normalizeRow(splitCells(rowLine),headers.size()));
      tableEnd=lines.get(j)[1];
      j++;
     }
     segments.add(Segment.table(proseBlock.substring(tableStart,tableEnd),new Table(headers,alignments,rows)));
     i=j;
     continue;
    }
   }
   int start=lines.get(i)[0],end=lines.get(i)[1];
   if(!isBlank(proseBlock,start,end)){
    if(proseStart<0)proseStart=start;
    proseEnd=end;
   }
   i++;
  }
  if(proseStart>=0&&proseEnd>proseStart){
   String after=proseBlock.substring(proseStart,proseEnd).trim();
   if(!after.isEmpty())segments.add(Segment.prose(after));
  }
  return segments.isEmpty()?Collections.singletonList(Segment.prose(proseBlock)):segments;
 }

 private static List<String> parseHeader(String line){
  String trimmed=line.trim();
  if(trimmed.isEmpty()||trimmed.startsWith(">")||trimmed.indexOf('|')<0)return null;
  // Require unescaped pipe outside inline code.
  if(!hasUnescapedPipe(trimmed))return null;
  List<String> cells=splitCells(trimmed);
  if(cells.isEmpty())return null;
  if(cells.size()==1&&!(trimmed.startsWith("|")&&trimmed.endsWith("|")))return null;
  return cells;
 }

 private static List<Integer> parseDelimiter(String line,int expectedColumns){
  String trimmed=line.trim();
  if(trimmed.isEmpty()||trimmed.startsWith(">")||trimmed.indexOf('-')<0)return null;
  if(!hasUnescapedPipe(trimmed))return null;
  List<String> cells=splitCells(trimmed);
  if(cells.size()!=expectedColumns)return null;
  List<Integer> alignments=new ArrayList<>(expectedColumns);
  for(String cell:cells){
   String s=cell.trim();
   if(s.isEmpty())return null;
   boolean leftColon=s.startsWith(":");
   boolean rightColon=s.endsWith(":")&&s.length()>1;
   int start=leftColon?1:0;
   int end=rightColon?s.length()-1:s.length();
   if(end-start<1)return null;
   for(int k=start;k<end;k++)if(s.charAt(k)!='-')return null;
   if(leftColon&&rightColon)alignments.add(ALIGN_CENTER);
   else if(rightColon)alignments.add(ALIGN_RIGHT);
   else alignments.add(ALIGN_LEFT);
  }
  return alignments;
 }

 private static boolean isTableRow(String line){
  String trimmed=line.trim();
  if(trimmed.isEmpty()||trimmed.startsWith(">"))return false;
  if(trimmed.startsWith("#")||trimmed.startsWith("```")||trimmed.startsWith("~~~"))return false;
  return hasUnescapedPipe(trimmed);
 }

 private static boolean hasUnescapedPipe(String s){
  int codeTicks=0;
  for(int i=0;i<s.length();i++){
   char c=s.charAt(i);
   if(c=='`'){
    int run=1;
    while(i+run<s.length()&&s.charAt(i+run)=='`')run++;
    if(codeTicks==0)codeTicks=run;
    else if(codeTicks==run)codeTicks=0;
    i+=run-1;
    continue;
   }
   if(codeTicks>0)continue;
   if(c=='\\'&&i+1<s.length()){i++;continue;}
   if(c=='|')return true;
  }
  return false;
 }

 static List<String> splitCells(String line){
  String trimmed=line.trim();
  int start=0,end=trimmed.length();
  if(start<end&&trimmed.charAt(start)=='|')start++;
  if(end>start&&trimmed.charAt(end-1)=='|'&&!isEscaped(trimmed,end-1))end--;

  List<String> cells=new ArrayList<>();
  StringBuilder current=new StringBuilder();
  int codeTicks=0;
  for(int i=start;i<end;i++){
   char c=trimmed.charAt(i);
   if(c=='`'){
    int run=1;
    while(i+run<end&&trimmed.charAt(i+run)=='`')run++;
    if(codeTicks==0)codeTicks=run;
    else if(codeTicks==run)codeTicks=0;
    current.append(trimmed,i,i+run);
    i+=run-1;
    continue;
   }
   if(codeTicks==0&&c=='\\'&&i+1<end&&trimmed.charAt(i+1)=='|'){
    current.append('|');
    i++;
    continue;
   }
   if(codeTicks==0&&c=='|'){
    cells.add(current.toString().trim());
    current.setLength(0);
    continue;
   }
   current.append(c);
  }
  cells.add(current.toString().trim());
  return cells;
 }

 private static List<String> normalizeRow(List<String> raw,int columns){
  List<String> row=new ArrayList<>(columns);
  for(int c=0;c<columns;c++){
   if(c<raw.size())row.add(raw.get(c));
   else row.add("");
  }
  return row;
 }

 private static boolean isEscaped(String s,int index){
  int count=0;
  for(int i=index-1;i>=0&&s.charAt(i)=='\\';i--)count++;
  return (count&1)!=0;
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

 private static boolean isBlank(String text,int start,int end){
  for(int i=start;i<end;i++){
   char c=text.charAt(i);
   if(c!=' '&&c!='\t'&&c!='\r')return false;
  }
  return true;
 }

 private MarkdownTables(){}
}
