package com.changyu.ochat;

import android.content.Context;
import android.os.Bundle;
import android.view.View;
import android.widget.*;
import io.noties.markwon.Markwon;
import java.util.*;

/** Reuses each prose block, table and code viewport across streamed snapshots so layout, math and scroll positions stay stable. */
final class MarkdownMessageView extends LinearLayout {
 private final Markwon renderer;private final ThemePalette palette;
 private String source="",messageId="";private boolean streamingMode,streamingPadded;
 private float size=16,extra=0,multiplier=1.18f;
 private int streamingHighWater,streamingWidth,streamingSourceLength;
 MarkdownMessageView(Context context,Markwon renderer){
  super(context);this.renderer=renderer;palette=ThemePalette.resolve(context);setOrientation(VERTICAL);setTag("markdown-message");
 }
 void setStreamingMarkdown(String source){setMarkdown(source,true);}
 void setMarkdown(String source){setMarkdown(source,false);}
 private void setMarkdown(String source,boolean streaming){
  if(source==null)source="";
  if(this.source.equals(source)&&streamingMode==streaming&&getChildCount()>0)return;
  boolean hadStreamingPadding=streamingPadded;
  if(!streaming||source.isEmpty()||source.length()<streamingSourceLength){
   streamingHighWater=0;streamingWidth=0;streamingPadded=false;
  }
  this.source=source;streamingMode=streaming;
  streamingSourceLength=streaming?source.length():0;
  int cursor=0,index=0;
  for(MarkdownRenderer.Fence fence:MarkdownRenderer.codeBlocks(source)){
   String prose=source.substring(cursor,fence.start);
   for(String block:MarkdownBlocks.splitProse(prose))index=proseOrTable(index,block,false);
   int end=fence.bodyEnd;
   if(streaming&&!fence.closed&&!fence.literalMarkup){
    int line=source.lastIndexOf('\n',end-1)+1;
    if(line>=fence.bodyStart&&line<end){
     String tail=source.substring(line,end).trim();
     char marker=source.charAt(fence.start);
     if(!tail.isEmpty()&&tail.chars().allMatch(value->value==marker))end=line;
    }
   }
   String raw=source.substring(fence.bodyStart,end);
   CodeBlockView code;
   if(index<getChildCount()&&getChildAt(index) instanceof CodeBlockView)code=(CodeBlockView)getChildAt(index);else{
    if(index<getChildCount())removeViewAt(index);code=new CodeBlockView(getContext());
    LayoutParams params=new LayoutParams(-1,-2);params.setMargins(0,dp(8),0,dp(8));addView(code,index,params);
   }
   code.setSource(raw,fence.language);index++;cursor=fence.end;
  }
  String tail=source.substring(cursor);
  List<String> tailBlocks=MarkdownBlocks.splitProse(tail);
  if(!tailBlocks.isEmpty()){
   for(int i=0;i<tailBlocks.size();i++)index=proseOrTable(index,tailBlocks.get(i),streaming&&i==tailBlocks.size()-1);
  }else if(index==0){
   index=prose(index,"",streaming);
  }
  if(index<getChildCount())removeViews(index,getChildCount()-index);
  if(!streaming&&hadStreamingPadding)requestLayout();
 }

 private int proseOrTable(int index,String block,boolean activeTail){
  List<MarkdownTables.Segment> segments=MarkdownTables.split(block);
  if(segments.isEmpty())return prose(index,block,activeTail);
  for(int i=0;i<segments.size();i++){
   MarkdownTables.Segment seg=segments.get(i);
   boolean segTail=activeTail&&i==segments.size()-1;
   if(seg.table)index=table(index,seg.source,seg.parsed,segTail);
   else index=prose(index,seg.source,segTail);
  }
  return index;
 }

 private int table(int index,String source,MarkdownTables.Table parsed,boolean activeTail){
  MarkdownTableView tableView;
  if(index<getChildCount()&&getChildAt(index) instanceof MarkdownTableView){
   tableView=(MarkdownTableView)getChildAt(index);
  }else{
   if(index<getChildCount())removeViewAt(index);
   tableView=new MarkdownTableView(getContext(),renderer);
   tableView.setBodyTextSize(size);
   LayoutParams params=new LayoutParams(-1,-2);
   params.setMargins(0,dp(8),0,dp(8));
   addView(tableView,index,params);
  }
  tableView.setTable(source,parsed,activeTail);
  return index+1;
 }

 private static final class ProseText extends androidx.appcompat.widget.AppCompatTextView{
  String rendered;boolean selectable;
  float appliedSize=-1f,appliedExtra=-1f,appliedMultiplier=-1f;
  ProseText(Context context){super(context);}
 }
 private int prose(int index,String source,boolean activeTail){
  ProseText text;
  int topMargin=index>0&&getChildAt(index-1) instanceof ProseText?dp(10):0;
  if(index<getChildCount()&&getChildAt(index) instanceof ProseText){
   text=(ProseText)getChildAt(index);
   LayoutParams lp=(LayoutParams)text.getLayoutParams();
   if(lp.topMargin!=topMargin){lp.topMargin=topMargin;text.setLayoutParams(lp);}
  }else{
   if(index<getChildCount())removeViewAt(index);text=new ProseText(getContext());text.setTextColor(palette.ink);text.setLinkTextColor(palette.primary);
   LayoutParams lp=new LayoutParams(-1,-2);lp.topMargin=topMargin;addView(text,index,lp);
  }
  if(!source.equals(text.rendered)){
   if(text.appliedSize!=size){text.setTextSize(size);text.appliedSize=size;}
   if(text.appliedExtra!=extra||text.appliedMultiplier!=multiplier){
    text.setLineSpacing(extra,multiplier);text.appliedExtra=extra;text.appliedMultiplier=multiplier;
   }
   try{
    if(activeTail){
     MarkdownRenderer.renderStreaming(renderer,text,source);
    }else{
     MarkdownRenderer.render(renderer,text,source);
     text.selectable=true;
    }
   }catch(RuntimeException malformed){
    android.util.Log.w("Markdown","Unable to render message markup",malformed);
    text.setText(source);
   }
   text.rendered=source;
  }else if(!activeTail&&!text.selectable){
   MarkdownRenderer.enableSelection(text);
   text.selectable=true;
  }
  return index+1;
 }
 @Override protected void onMeasure(int widthMeasureSpec,int heightMeasureSpec){
  super.onMeasure(widthMeasureSpec,heightMeasureSpec);
  if(streamingMode&&!source.isEmpty()){
   int width=getMeasuredWidth();
   if(streamingWidth!=width){streamingWidth=width;streamingHighWater=0;}
   int height=getMeasuredHeight();
   if(height<streamingHighWater){
    streamingPadded=true;
    setMeasuredDimension(width,resolveSize(streamingHighWater,heightMeasureSpec));
   }else{
    streamingHighWater=height;
    streamingPadded=false;
   }
  }else{
   streamingPadded=false;
  }
 }
 void setTextSize(float size){
  this.size=size;
  for(int i=0;i<getChildCount();i++){
   View child=getChildAt(i);
   if(child instanceof ProseText){((ProseText)child).setTextSize(size);((ProseText)child).appliedSize=size;}
   else if(child instanceof MarkdownTableView)((MarkdownTableView)child).setBodyTextSize(size);
  }
 }
 void setLineSpacing(float extra,float multiplier){
  this.extra=extra;this.multiplier=multiplier;
  for(int i=0;i<getChildCount();i++){
   View child=getChildAt(i);
   if(child instanceof ProseText){
    ProseText p=(ProseText)child;p.setLineSpacing(extra,multiplier);p.appliedExtra=extra;p.appliedMultiplier=multiplier;
   }
  }
 }
 void setMessageId(String id){
  String next=id==null?"":id;
  if(!messageId.equals(next)){messageId=next;streamingHighWater=0;streamingWidth=0;streamingSourceLength=0;streamingPadded=false;}
 }
 String messageId(){return messageId;}
 Bundle codeState(){
  Bundle bundle=new Bundle();int index=0;for(int i=0;i<getChildCount();i++)if(getChildAt(i) instanceof CodeBlockView)bundle.putBundle(Integer.toString(index++),((CodeBlockView)getChildAt(i)).state());
  return bundle;
 }
 void restoreCodeState(Bundle state){
  if(state==null)return;int index=0;for(int i=0;i<getChildCount();i++)if(getChildAt(i) instanceof CodeBlockView)((CodeBlockView)getChildAt(i)).restore(state.getBundle(Integer.toString(index++)));
 }
 private int dp(int n){return UiStyle.dp(getContext(),n);}
}
