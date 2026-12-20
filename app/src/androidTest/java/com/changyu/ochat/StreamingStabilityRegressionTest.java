package com.changyu.ochat;

import android.graphics.Rect;
import android.graphics.drawable.ColorDrawable;
import android.os.SystemClock;
import android.text.Spanned;
import android.view.MotionEvent;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import io.noties.markwon.Markwon;
import io.noties.markwon.image.AsyncDrawable;
import io.noties.markwon.image.AsyncDrawableSpan;
import org.junit.Test;
import org.junit.runner.RunWith;
import java.lang.reflect.Field;
import static org.junit.Assert.*;

@RunWith(AndroidJUnit4.class)
public class StreamingStabilityRegressionTest {
 private static Object field(Object object,String name){
  try{Field f=object.getClass().getDeclaredField(name);f.setAccessible(true);return f.get(object);}
  catch(Exception e){throw new AssertionError(e);}
 }

 @Test public void conversationScrollSuppressesFocusAutoScrollAndCoordinatesFlings(){
  try(ActivityScenario<MainActivity> scenario=ActivityScenario.launch(MainActivity.class)){
   scenario.onActivity(a->{
    ScrollView scroll=(ScrollView)field(a,"conversationScroll");
    FollowOutput follow=(FollowOutput)field(a,"follow");
    assertTrue(scroll instanceof FollowOutput.ConversationScrollView);
    FollowOutput.ConversationScrollView conversation=(FollowOutput.ConversationScrollView)scroll;
    assertEquals(0,conversation.computeScrollDeltaToGetChildRectOnScreen(new Rect(0,0,100,100)));

    LinearLayout list=(LinearLayout)field(a,"messageList");
    list.addView(new TextView(a),new LinearLayout.LayoutParams(-1,5000));
    follow.resume();
    assertTrue(follow.following());
    // Downward fling while following must be suppressed so OverScroller never fights FollowOutput.
    assertFalse(follow.allowFling(800));
    assertTrue(follow.following());
    // Upward fling while following must detach cleanly and let the user scroll history.
    assertTrue(follow.allowFling(-800));
    assertFalse(follow.following());
    // Once detached, both fling directions pass through natively.
    assertTrue(follow.allowFling(800));
    assertTrue(follow.allowFling(-800));
   });
  }
 }

 @Test public void reverseDragUpwardDetachesFollowOutput(){
  try(ActivityScenario<MainActivity> scenario=ActivityScenario.launch(MainActivity.class)){
   scenario.onActivity(a->{
    LinearLayout list=(LinearLayout)field(a,"messageList");
    list.addView(new TextView(a),new LinearLayout.LayoutParams(-1,6000));
    FollowOutput follow=(FollowOutput)field(a,"follow");
    follow.resume();
    assertTrue(follow.following());
    long t=SystemClock.uptimeMillis();
    MotionEvent down=MotionEvent.obtain(t,t,MotionEvent.ACTION_DOWN,200f,500f,0);
    MotionEvent dragUp=MotionEvent.obtain(t,t+16,MotionEvent.ACTION_MOVE,200f,380f,0);
    MotionEvent reverseDown=MotionEvent.obtain(t,t+32,MotionEvent.ACTION_MOVE,200f,460f,0);
    MotionEvent up=MotionEvent.obtain(t,t+48,MotionEvent.ACTION_UP,200f,460f,0);
    follow.observeTouch(down,true);
    follow.observeTouch(dragUp,true);
    assertTrue(follow.following());
    follow.observeTouch(reverseDown,true);
    assertFalse(follow.following());
    follow.observeTouch(up,true);
    down.recycle();dragUp.recycle();reverseDown.recycle();up.recycle();
   });
  }
 }

 @Test public void streamingMessageReusesCompletedProseAndPreventsHeightShrinkBounce(){
  try(ActivityScenario<MainActivity> scenario=ActivityScenario.launch(MainActivity.class)){
   scenario.onActivity(a->{
    Markwon markwon=MarkdownRenderer.create(a);
    MarkdownMessageView view=new MarkdownMessageView(a,markwon);
    view.setMessageId("stream-1");
    int widthSpec=View.MeasureSpec.makeMeasureSpec(480,View.MeasureSpec.EXACTLY);
    int heightSpec=View.MeasureSpec.makeMeasureSpec(0,View.MeasureSpec.UNSPECIFIED);

    String p1="第一段已经输出完成，用来验证不会被重复渲染。";
    String openLink="[点击查看文档](https://example.com/very/long/path/that/wraps/across/multiple/lines/in/the/viewport/while/streaming/before/closing";
    view.setStreamingMarkdown(p1+"\n\n"+openLink);
    view.measure(widthSpec,heightSpec);
    int heightWithOpenLink=view.getMeasuredHeight();

    assertEquals(2,view.getChildCount());
    TextView firstBlock=(TextView)view.getChildAt(0);
    TextView tailBlock=(TextView)view.getChildAt(1);
    CharSequence firstRenderedText=firstBlock.getText();
    assertTrue("Completed earlier block should already be selectable",firstBlock.isTextSelectable());
    assertFalse("Active streaming tail must not enable selectable Editor during streaming",tailBlock.isTextSelectable());

    // Closing the long URL link shrinks the natural TextView height, but streaming high-water must prevent bounce.
    view.setStreamingMarkdown(p1+"\n\n"+openLink+")");
    view.measure(widthSpec,heightSpec);
    int heightAfterLinkClose=view.getMeasuredHeight();
    assertSame("Completed prose block view must be reused",firstBlock,view.getChildAt(0));
    assertSame("Completed prose block text must not be re-rendered",firstRenderedText,firstBlock.getText());
    assertTrue("Streaming height must stay monotonic when syntax closes",heightAfterLinkClose>=heightWithOpenLink);

    // Finishing the stream enables text selection on the tail and settles cleanly to natural height.
    view.setMarkdown(p1+"\n\n"+openLink+")");
    view.measure(widthSpec,heightSpec);
    int finalHeight=view.getMeasuredHeight();
    assertSame(firstBlock,view.getChildAt(0));
    assertSame(tailBlock,view.getChildAt(1));
    assertTrue("Finished tail block must become selectable",tailBlock.isTextSelectable());
    assertTrue("Finished height should settle back below temporary open-link peak",finalHeight<heightWithOpenLink);
   });
  }
 }

 @Test public void rerenderingTextViewTransfersResolvedAsyncDrawableWithoutZeroHeightCollapse(){
  try(ActivityScenario<MainActivity> scenario=ActivityScenario.launch(MainActivity.class)){
   scenario.onActivity(a->{
    Markwon markwon=MarkdownRenderer.create(a);
    TextView view=new TextView(a);
    MarkdownRenderer.renderStreaming(markwon,view,"公式 $E=mc^2$ 正在输出");
    Spanned first=(Spanned)view.getText();
    AsyncDrawableSpan[] firstSpans=first.getSpans(0,first.length(),AsyncDrawableSpan.class);
    assertEquals(1,firstSpans.length);
    AsyncDrawable firstDrawable=firstSpans[0].getDrawable();
    ColorDrawable fakeRendered=new ColorDrawable(0xFF000000);
    fakeRendered.setBounds(0,0,120,44);
    firstDrawable.initWithKnownDimensions(600,view.getTextSize());
    firstDrawable.setResult(fakeRendered);
    assertFalse(firstDrawable.getBounds().isEmpty());

    // Re-render the same paragraph with appended streaming tokens: resolved drawable must transfer synchronously.
    MarkdownRenderer.renderStreaming(markwon,view,"公式 $E=mc^2$ 正在输出更多内容");
    Spanned second=(Spanned)view.getText();
    AsyncDrawableSpan[] secondSpans=second.getSpans(0,second.length(),AsyncDrawableSpan.class);
    assertEquals(1,secondSpans.length);
    AsyncDrawable secondDrawable=secondSpans[0].getDrawable();
    assertTrue("Resolved drawable must be transferred synchronously",secondDrawable.hasResult());
    assertSame(fakeRendered,secondDrawable.getResult());
    assertFalse("Transferred drawable must keep non-empty bounds on first layout pass",secondDrawable.getBounds().isEmpty());
   });
  }
 }

 @Test public void streamingMarkdownTableReusesTableViewAndNeverCollapsesHeight(){
  try(ActivityScenario<MainActivity> scenario=ActivityScenario.launch(MainActivity.class)){
   scenario.onActivity(a->{
    Markwon markwon=MarkdownRenderer.create(a);
    MarkdownMessageView view=new MarkdownMessageView(a,markwon);
    view.setMessageId("stream-table-1");
    int widthSpec=View.MeasureSpec.makeMeasureSpec(720,View.MeasureSpec.EXACTLY);
    int heightSpec=View.MeasureSpec.makeMeasureSpec(0,View.MeasureSpec.UNSPECIFIED);

    StringBuilder streamed=new StringBuilder("对比如下：\n\n| 模型 | 速度 | 质量 |\n| --- | :---: | ---: |");
    view.setStreamingMarkdown(streamed.toString());
    view.measure(widthSpec,heightSpec);
    assertEquals(2,view.getChildCount());
    assertTrue(view.getChildAt(1) instanceof MarkdownTableView);
    View tableView=view.getChildAt(1);
    int prevHeight=view.getMeasuredHeight();
    assertTrue(prevHeight>0);

    for(int r=1;r<=10;r++){
     streamed.append("\n| 模型").append(r).append(" | 极快");
     view.setStreamingMarkdown(streamed.toString());
     view.measure(widthSpec,heightSpec);
     assertSame("TableView must be reused on partial row "+r,tableView,view.getChildAt(1));
     int midHeight=view.getMeasuredHeight();
     assertTrue("Height must never collapse on partial row "+r,midHeight>=prevHeight);
     prevHeight=midHeight;

     streamed.append(" | **很稳** |");
     view.setStreamingMarkdown(streamed.toString());
     view.measure(widthSpec,heightSpec);
     assertSame("TableView must be reused on complete row "+r,tableView,view.getChildAt(1));
     int rowHeight=view.getMeasuredHeight();
     assertTrue("Height must never collapse on complete row "+r,rowHeight>=prevHeight);
     prevHeight=rowHeight;
    }

    view.setMarkdown(streamed.toString());
    view.measure(widthSpec,heightSpec);
    assertSame(tableView,view.getChildAt(1));
    assertTrue(view.getMeasuredHeight()>0);
   });
  }
 }
}
