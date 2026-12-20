package com.changyu.ochat;

import android.content.Context;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.LayerDrawable;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.ViewConfiguration;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.TableLayout;
import android.widget.TableRow;

import androidx.appcompat.widget.AppCompatTextView;
import androidx.core.graphics.ColorUtils;

import io.noties.markwon.Markwon;

import java.util.List;

/**
 * Single-pass native GFM table view that reuses existing rows and cells incrementally during streaming.
 * Eliminates Markwon TableRowSpan's two-pass zero-height collapse and page twitching.
 */
final class MarkdownTableView extends LinearLayout {
 private final Markwon renderer;
 private final ThemePalette palette;
 private final TableLayout tableLayout;
 private final int borderColor,headerBg,evenBg,oddBg,maxCellWidth,minCellWidth,padH,padV,strokePx;

 private String renderedSource="";
 private boolean streamingMode;
 private int columnCount;
 private float textSize=14f;
 private int streamingHighWater,streamingWidth,lastRowCount;

 MarkdownTableView(Context context,Markwon renderer){
  super(context);
  this.renderer=renderer;
  this.palette=ThemePalette.resolve(context);
  setOrientation(VERTICAL);
  setTag("markdown-table");
  setClipToOutline(true);

  borderColor=ColorUtils.blendARGB(palette.surface,palette.ink,palette.dark?.24f:.14f);
  headerBg=ColorUtils.blendARGB(palette.surface,palette.primary,palette.dark?.18f:.09f);
  evenBg=palette.surface;
  oddBg=ColorUtils.blendARGB(palette.surface,palette.ink,palette.dark?.05f:.025f);
  strokePx=Math.max(1,dp(1));
  padH=dp(11);
  padV=dp(8);
  minCellWidth=dp(56);
  int screenW=context.getResources().getDisplayMetrics().widthPixels;
  maxCellWidth=Math.max(dp(160),Math.min(dp(260),Math.round(screenW*0.66f)));

  GradientDrawable frame=new GradientDrawable();
  frame.setColor(evenBg);
  frame.setCornerRadius(dp(12));
  frame.setStroke(strokePx,borderColor);
  setBackground(frame);

  TableHorizontalScroll scroller=new TableHorizontalScroll(context);
  scroller.setFillViewport(true);
  scroller.setHorizontalScrollBarEnabled(true);
  scroller.setOverScrollMode(OVER_SCROLL_NEVER);

  tableLayout=new TableLayout(context);
  tableLayout.setStretchAllColumns(true);
  tableLayout.setShrinkAllColumns(false);
  tableLayout.setPadding(strokePx,strokePx,strokePx,strokePx);
  scroller.addView(tableLayout,new HorizontalScrollView.LayoutParams(-2,-2));
  addView(scroller,new LayoutParams(-1,-2));
 }

 void setTable(String source,MarkdownTables.Table table,boolean streaming){
  if(source==null)source="";
  if(renderedSource.equals(source)&&streamingMode==streaming&&tableLayout.getChildCount()>0)return;
  boolean wasStreaming=streamingMode;
  renderedSource=source;
  streamingMode=streaming;

  int cols=table.columns();
  int totalRows=1+table.rows.size();
  if(!streaming||cols!=columnCount||totalRows<lastRowCount){
   streamingHighWater=0;
   streamingWidth=0;
  }
  if(cols!=columnCount){
   tableLayout.removeAllViews();
   columnCount=cols;
  }
  lastRowCount=totalRows;

  // Row 0: Header
  bindRow(0,table.headers,table.alignments,true,streaming,totalRows==1);

  // Rows 1..N: Body
  for(int r=0;r<table.rows.size();r++){
   bindRow(r+1,table.rows.get(r),table.alignments,false,streaming,r==table.rows.size()-1);
  }

  if(tableLayout.getChildCount()>totalRows){
   tableLayout.removeViews(totalRows,tableLayout.getChildCount()-totalRows);
  }
  if(wasStreaming&&!streaming)requestLayout();
 }

 private void bindRow(int rowIndex,List<String> cells,List<Integer> alignments,boolean header,boolean streaming,boolean lastRow){
  TableRow row;
  if(rowIndex<tableLayout.getChildCount()&&tableLayout.getChildAt(rowIndex) instanceof TableRow){
   row=(TableRow)tableLayout.getChildAt(rowIndex);
  }else{
   row=new TableRow(getContext());
   tableLayout.addView(row,rowIndex,new TableLayout.LayoutParams(-1,-2));
  }
  int bg=header?headerBg:((rowIndex%2)==0?oddBg:evenBg);
  for(int c=0;c<cells.size();c++){
   CellText cell;
   if(c<row.getChildCount()&&row.getChildAt(c) instanceof CellText){
    cell=(CellText)row.getChildAt(c);
   }else{
    cell=new CellText(getContext());
    cell.setTextColor(palette.ink);
    cell.setLinkTextColor(palette.primary);
    cell.setTextSize(textSize);
    cell.setLineSpacing(dp(2),1.12f);
    cell.setPadding(padH,padV,padH,padV);
    cell.setMinWidth(minCellWidth);
    cell.setMaxWidth(maxCellWidth);
    TableRow.LayoutParams lp=new TableRow.LayoutParams(-2,-1);
    row.addView(cell,c,lp);
   }

   int align=c<alignments.size()?alignments.get(c):MarkdownTables.ALIGN_LEFT;
   int gravity=Gravity.CENTER_VERTICAL|(align==MarkdownTables.ALIGN_CENTER?Gravity.CENTER_HORIZONTAL:align==MarkdownTables.ALIGN_RIGHT?Gravity.END:Gravity.START);
   if(cell.appliedGravity!=gravity){
    cell.setGravity(gravity);
    cell.appliedGravity=gravity;
   }
   boolean drawRightBorder=c<cells.size()-1;
   boolean drawBottomBorder=!lastRow;
   if(cell.appliedBg!=bg||cell.appliedRightBorder!=drawRightBorder||cell.appliedBottomBorder!=drawBottomBorder){
    cell.setBackground(cellBackground(bg,drawRightBorder,drawBottomBorder));
    cell.appliedBg=bg;
    cell.appliedRightBorder=drawRightBorder;
    cell.appliedBottomBorder=drawBottomBorder;
   }
   if(cell.appliedHeader!=header){
    cell.setTypeface(Typeface.create("sans-serif",header?Typeface.BOLD:Typeface.NORMAL));
    cell.appliedHeader=header;
   }

   String content=cells.get(c);
   if(!content.equals(cell.rendered)){
    renderCell(cell,content,streaming);
    cell.rendered=content;
    cell.selectable=!streaming;
   }else if(!streaming&&!cell.selectable){
    MarkdownRenderer.enableSelection(cell);
    cell.selectable=true;
   }
  }
  if(row.getChildCount()>cells.size()){
   row.removeViews(cells.size(),row.getChildCount()-cells.size());
  }
 }

 private void renderCell(CellText cell,String content,boolean streaming){
  if(content.isEmpty()){
   if(!streaming)MarkdownRenderer.enableSelection(cell);
   cell.setText("");
   return;
  }
  if(!hasInlineMarkup(content)){
   if(!streaming)MarkdownRenderer.enableSelection(cell);
   cell.setText(content);
   return;
  }
  try{
   if(streaming)MarkdownRenderer.renderStreaming(renderer,cell,content);
   else MarkdownRenderer.render(renderer,cell,content);
  }catch(RuntimeException malformed){
   android.util.Log.w("MarkdownTable","Unable to render table cell markup",malformed);
   if(!streaming)MarkdownRenderer.enableSelection(cell);
   cell.setText(content);
  }
 }

 private static boolean hasInlineMarkup(String s){
  for(int i=0;i<s.length();i++){
   char c=s.charAt(i);
   if(c=='*'||c=='_'||c=='`'||c=='['||c=='~'||c=='$'||c=='\\'||c=='<')return true;
  }
  return false;
 }

 private LayerDrawable cellBackground(int fillColor,boolean rightBorder,boolean bottomBorder){
  GradientDrawable border=new GradientDrawable();
  border.setColor(borderColor);
  GradientDrawable fill=new GradientDrawable();
  fill.setColor(fillColor);
  LayerDrawable layer=new LayerDrawable(new GradientDrawable[]{border,fill});
  layer.setLayerInset(1,0,0,rightBorder?strokePx:0,bottomBorder?strokePx:0);
  return layer;
 }

 void setBodyTextSize(float baseSize){
  float target=Math.max(12f,baseSize-1.5f);
  if(Math.abs(target-textSize)<0.1f)return;
  textSize=target;
  for(int r=0;r<tableLayout.getChildCount();r++){
   if(!(tableLayout.getChildAt(r) instanceof TableRow))continue;
   TableRow row=(TableRow)tableLayout.getChildAt(r);
   for(int c=0;c<row.getChildCount();c++){
    if(row.getChildAt(c) instanceof CellText)((CellText)row.getChildAt(c)).setTextSize(textSize);
   }
  }
 }

 @Override protected void onMeasure(int widthMeasureSpec,int heightMeasureSpec){
  super.onMeasure(widthMeasureSpec,heightMeasureSpec);
  if(streamingMode&&!renderedSource.isEmpty()){
   int width=getMeasuredWidth();
   if(streamingWidth!=width){streamingWidth=width;streamingHighWater=0;}
   int height=getMeasuredHeight();
   if(height<streamingHighWater){
    setMeasuredDimension(width,resolveSize(streamingHighWater,heightMeasureSpec));
   }else{
    streamingHighWater=height;
   }
  }
 }

 private int dp(int n){return UiStyle.dp(getContext(),n);}

 private static final class CellText extends AppCompatTextView {
  String rendered;
  boolean selectable,appliedHeader,appliedRightBorder,appliedBottomBorder;
  int appliedGravity=-1,appliedBg;
  CellText(Context context){super(context);}
 }

 /** Claims horizontal gestures for wide tables while letting vertical scrolling flow smoothly to the conversation. */
 private static final class TableHorizontalScroll extends HorizontalScrollView {
  private float downX,downY;
  private final int slop;

  TableHorizontalScroll(Context context){
   super(context);
   slop=ViewConfiguration.get(context).getScaledTouchSlop();
  }

  @Override public boolean onInterceptTouchEvent(MotionEvent ev){
   int action=ev.getActionMasked();
   if(action==MotionEvent.ACTION_DOWN){
    downX=ev.getX();downY=ev.getY();
   }else if(action==MotionEvent.ACTION_MOVE){
    float dx=Math.abs(ev.getX()-downX),dy=Math.abs(ev.getY()-downY);
    if(dx>slop&&dx>dy&&canScrollHorizontally()){
     if(getParent()!=null)getParent().requestDisallowInterceptTouchEvent(true);
    }else if(dy>slop&&dy>dx){
     if(getParent()!=null)getParent().requestDisallowInterceptTouchEvent(false);
     return false;
    }
   }else if(action==MotionEvent.ACTION_UP||action==MotionEvent.ACTION_CANCEL){
    if(getParent()!=null)getParent().requestDisallowInterceptTouchEvent(false);
   }
   return super.onInterceptTouchEvent(ev);
  }

  private boolean canScrollHorizontally(){
   return getChildCount()>0&&getChildAt(0).getWidth()>getWidth()-getPaddingLeft()-getPaddingRight();
  }
 }
}
