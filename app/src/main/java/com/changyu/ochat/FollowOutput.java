package com.changyu.ochat;

import android.content.Context;
import android.graphics.Rect;
import android.os.SystemClock;
import android.view.*;
import android.widget.ScrollView;
import java.util.function.Consumer;

/** Tracks an explicit reading gesture and retargets one animation as the answer grows. */
final class FollowOutput {
 /** Suppresses focus/setText auto-scroll jumps and coordinates flings with FollowOutput. */
 static final class ConversationScrollView extends ScrollView {
  private FollowOutput follow;
  ConversationScrollView(Context context){super(context);}
  void attachFollow(FollowOutput follow){this.follow=follow;}
  @Override protected int computeScrollDeltaToGetChildRectOnScreen(Rect rect){return 0;}
  @Override public void fling(int velocityY){
   if(follow!=null&&!follow.allowFling(velocityY))return;
   super.fling(velocityY);
  }
 }

 private final ScrollView scroll;
 private final Consumer<Boolean> detached;
 private final int touchSlop;
 private boolean following=true,pending,touching;
 private float downX,minY;
 private long lastFrame;
 private final Runnable tick=this::flush;

 FollowOutput(ScrollView scroll,Consumer<Boolean> detached){
  this.scroll=scroll;
  this.detached=detached;
  touchSlop=ViewConfiguration.get(scroll.getContext()).getScaledTouchSlop();
  if(scroll instanceof ConversationScrollView)((ConversationScrollView)scroll).attachFollow(this);
  scroll.setOnGenericMotionListener((view,event)->{
   if(event.getAction()==MotionEvent.ACTION_SCROLL&&event.getAxisValue(MotionEvent.AXIS_VSCROLL)>0)detach();
   return false;
  });
  scroll.addOnLayoutChangeListener((v,l,t,r,b,ol,ot,or,ob)->{if(b-t!=ob-ot||r-l!=or-ol)changed();});
  if(scroll.getChildCount()>0)scroll.getChildAt(0).addOnLayoutChangeListener((v,l,t,r,b,ol,ot,or,ob)->{if(b-t!=ob-ot||r-l!=or-ol)changed();});
 }

 void observeTouch(MotionEvent event,boolean inConversation){
  switch(event.getActionMasked()){
   case MotionEvent.ACTION_DOWN:
    touching=inConversation;
    if(touching){
     cancel();
     downX=event.getRawX();minY=event.getRawY();
    }
    break;
   case MotionEvent.ACTION_MOVE:
    if(touching){
     float rawY=event.getRawY();
     if(rawY<minY)minY=rawY;
     float distance=rawY-minY;
     if(distance>touchSlop&&distance>Math.abs(event.getRawX()-downX)&&bottom()>0)detach();
    }
    break;
   case MotionEvent.ACTION_UP:
   case MotionEvent.ACTION_CANCEL:
    touching=false;
    changed();
    break;
  }
 }

 boolean allowFling(int velocityY){
  if(!following)return true;
  if(velocityY<0){
   detach();
   return true;
  }
  changed();
  return false;
 }

 private void stopFling(){
  if(scroll.getChildCount()==0)return;
  scroll.smoothScrollBy(0,0);
  scroll.smoothScrollBy(0,0);
 }

 private void flush(){
  pending=false;
  if(!following||touching)return;
  int distance=bottom()-scroll.getScrollY();
  if(distance==0){lastFrame=0;return;}
  long now=SystemClock.uptimeMillis();
  long elapsed=lastFrame==0?16:Math.max(1,Math.min(64,now-lastFrame));
  lastFrame=now;
  int step;
  if(Math.abs(distance)<=2||Math.abs(distance)>Math.max(1,scroll.getHeight())*3)step=distance;
  else step=(int)Math.copySign(Math.max(1,Math.round(Math.abs(distance)*(1-Math.exp(-elapsed/48.0)))),distance);
  scroll.scrollTo(0,scroll.getScrollY()+step);
  if(bottom()!=scroll.getScrollY())changed();
  else lastFrame=0;
 }

 int bottom(){return scroll.getChildCount()==0?0:Math.max(0,scroll.getChildAt(0).getHeight()-scroll.getHeight()+scroll.getPaddingTop()+scroll.getPaddingBottom());}
 boolean nearBottom(){return bottom()-scroll.getScrollY()<=48*scroll.getResources().getDisplayMetrics().density;}
 boolean following(){return following;}
 void begin(){if(nearBottom())resume();else detach();}
 void resume(){following=true;detached.accept(false);stopFling();changed();}
 void detach(){if(!following)return;following=false;cancel();detached.accept(true);}
 void cancel(){scroll.removeCallbacks(tick);pending=false;lastFrame=0;}
 void changed(){if(following&&!pending&&!touching&&bottom()!=scroll.getScrollY()){pending=true;scroll.postOnAnimation(tick);}}
}
