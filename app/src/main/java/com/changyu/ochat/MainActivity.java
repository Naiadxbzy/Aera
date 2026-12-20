package com.changyu.ochat;

import android.content.*;import android.app.AlertDialog;import android.graphics.*;import android.graphics.drawable.GradientDrawable;import android.net.Uri;import android.os.*;import android.provider.OpenableColumns;import android.text.Html;import android.text.InputType;import android.view.*;import android.view.inputmethod.InputMethodManager;import android.widget.*;import androidx.annotation.Nullable;import androidx.appcompat.app.AppCompatActivity;import androidx.appcompat.widget.SwitchCompat;import androidx.core.view.ViewCompat;import androidx.core.view.WindowInsetsCompat;import androidx.drawerlayout.widget.DrawerLayout;import org.json.*;import java.io.*;import java.nio.charset.StandardCharsets;import java.text.SimpleDateFormat;import java.util.*;

public class MainActivity extends AppCompatActivity {
 private int ink=Color.rgb(36,37,43),muted=Color.rgb(119,121,131),purple=Color.rgb(103,80,164),page=Color.rgb(250,248,252),card=Color.WHITE; private static final int PICK_ATTACHMENT=41, EXPORT_MARKDOWN=83, EXPORT_GENERATED_IMAGE=84;
 private final Handler draftHandler=new Handler(Looper.getMainLooper());
 private final Runnable saveDraft=this::persistComposerDraft;
 private String draftSessionId="",attachmentPickerSession="",exportImageJobId="";
 private boolean draftsReady,restoringDraft,imageToolEnabled;
 private EditText expandedDraftEditor;
 private ConversationFindBar conversationFind;
 private View composerArea;
 private LinearLayout imageToolBar;
 private TextView imageToolSummary;
 private ImageButton imageToolButton;
 private static final java.util.concurrent.ExecutorService MARKDOWN_EXPORTS=java.util.concurrent.Executors.newSingleThreadExecutor();
 private MarkdownTarget markdownTarget;
 private AttachmentUi attachmentUi;
 private GeneratedImageUi generatedImageUi;
 private final ArrayDeque<IncomingShare.Request> attachmentImports=new ArrayDeque<>();private IncomingShare.Request activeAttachmentImport;private boolean sharedIntentConsumed;
 private LinearLayout messageList,attachmentPreview,historyList;private ScrollView conversationScroll;private EditText composer;private TextView modelLabel,modelSelector,conversationTitle;private SwitchCompat webSwitch;private String provider="OpenAI Compatible",model="gpt-4o-mini",reasoning="default";private final List<JSONObject> pendingAttachments=new ArrayList<>();private final Map<String,String> preparedAttachments=new HashMap<>();private boolean attachmentLoading;private volatile int attachmentGeneration;private final java.util.concurrent.ExecutorService attachmentWorker=java.util.concurrent.Executors.newSingleThreadExecutor();private java.util.concurrent.Future<?> attachmentTask;private LinearLayout attachmentChoices;private android.animation.ValueAnimator attachmentAnimation;private boolean choicesOpen;private SharedPreferences prefs;private final ChatApiClient.CancellationHandle topicCancellation=new ChatApiClient.CancellationHandle();private final ChatApiClient apiClient=new ChatApiClient(topicCancellation);private boolean sending; private final Set<String> topicRequestsInFlight=new HashSet<>();
 private final SharedPreferences.OnSharedPreferenceChangeListener modelPreferences=(p,k)->{
  if("provider".equals(k)||"providerId".equals(k)||"model".equals(k)||"modelId".equals(k)||"reasoningEffort".equals(k)||ImageToolConfig.PREF_MODE.equals(k)||ImageToolConfig.PREF_PROVIDER.equals(k)||ImageToolConfig.PREF_SIZE.equals(k)||(k!=null&&k.startsWith("media.model.")))runOnUiThread(this::refreshModelLabels);
  if("sessions".equals(k)||"currentSessionId".equals(k))runOnUiThread(this::refreshConversationTitle);
 };
 private SharedPreferences scoped(){JSONObject session=MessageEdits.findSession(readSessions(),prefs.getString("currentSessionId",""));return session==null?prefs:new SessionConfig(prefs,session);}
 private ModelCapabilities capabilities(){JSONObject p=activeProvider();return new ModelCapabilities(model,p.optString("protocol",ChatApiClient.CHAT_COMPLETIONS),ModelCapabilities.find(p,model));}
 private void refreshModelLabels(){
  if(prefs==null)return;SharedPreferences config=scoped();provider=config.getString("provider","");model=config.getString("modelId",config.getString("model",""));reasoning=config.getString("reasoningEffort","default");
  JSONObject selected=ModelCapabilities.find(activeProvider(),model);String display=selected.optString("displayName",model);if(display.trim().isEmpty())display="选择模型";
  if(modelSelector!=null)UiStyle.textIfChanged(modelSelector,display+"  ›");
  if(modelLabel!=null)UiStyle.textIfChanged(modelLabel,ReasoningSheet.label(reasoning)+"  ›");
  if(webSwitch!=null&&webSwitch.isChecked()!=config.getBoolean("webSearchEnabled",false))webSwitch.setChecked(config.getBoolean("webSearchEnabled",false));
  renderImageToolBar();
 }
 @Override protected void onDestroy(){if(isFinishing()&&!isChangingConfigurations())SessionLaunchPolicy.markTaskRemoved();if(follow!=null)follow.cancel();topicCancellation.cancel();if(prefs!=null)prefs.unregisterOnSharedPreferenceChangeListener(modelPreferences);ChatGenerationService.detach(generationListener);if(activeReply!=null&&generation==null){stopReply();}attachmentGeneration++;if(attachmentUi!=null)attachmentUi.close();if(generatedImageUi!=null)generatedImageUi.close();if(historyBrowser!=null)historyBrowser.close();if(conversationFind!=null)conversationFind.close();draftsReady=false;draftHandler.removeCallbacks(saveDraft);attachmentWorker.shutdownNow();if(attachmentAnimation!=null)attachmentAnimation.cancel();super.onDestroy();}
 private ChatGenerationService.Run generation;private MarkdownMessageView generationBody;private final Map<String,Bundle> codeViewStates=new HashMap<>();private final Map<String,Boolean> reasoningExpanded=new LinkedHashMap<>();private final ChatGenerationService.Listener generationListener=this::renderGeneration;
 private ImageButton sendButton;private boolean sendButtonStopped; private ReplyContext activeReply; private FollowOutput follow; private ImageButton bottomButton; private final Map<String,Viewport> viewports=new LinkedHashMap<>(); private int restoreGeneration;
 private final int[] touchPosition=new int[2];
 private int swipePage=-1;
 private float swipeOriginX,swipeOriginY;
 private void launchGeneration(ReplyContext request,String base,String key,JSONArray history,JSONObject session,Map<String,String> prepared,String query){
  boolean directImage=request.imageTool!=null&&!request.imageTool.isAiMode();
  String runModel=directImage?request.imageTool.model:request.modelId;
  ChatGenerationService.Run run=new ChatGenerationService.Run(request.sessionId,runModel,directImage?"default":request.effort,request.timestamp);
  run.imageTool=request.imageTool;
  run.base=base;run.key=key;run.history=history;run.session=SessionRepository.get(prefs).snapshot(request.sessionId);run.prepared=new HashMap<>(prepared);run.query=query;
  run.protocol=directImage?request.imageTool.protocol:request.protocol;run.search=directImage?SearchOptions.OFF:request.search;run.branchId=request.branchId;
  run.temperature=request.temperature;run.topP=request.topP;run.outputTokens=request.outputTokens;
  if(directImage){
   try{run.configuredModel=new JSONObject().put("id",request.imageTool.model).put("displayName",request.imageTool.model);}
   catch(JSONException ignored){run.configuredModel=new JSONObject();}
  }else{
   JSONObject selectedProvider=activeProvider();
   run.providerId=selectedProvider.optString("id");
   run.configuredModel=ModelCapabilities.find(selectedProvider,request.modelId);
  }
  try{
   if(Build.VERSION.SDK_INT>=33&&androidx.core.content.ContextCompat.checkSelfPermission(this,android.Manifest.permission.POST_NOTIFICATIONS)!=android.content.pm.PackageManager.PERMISSION_GRANTED&&!prefs.getBoolean("askedGenerationNotifications",false)){
    prefs.edit().putBoolean("askedGenerationNotifications",true).apply();requestPermissions(new String[]{android.Manifest.permission.POST_NOTIFICATIONS},87);
   }
   generation=run;generationBody=null;ChatGenerationService.launch(this,run);
  }catch(RuntimeException failure){generation=null;finishRequest(request.visibleRow,"无法启动后台生成，请重试。",true);}
 }
 private void renderGeneration(ChatGenerationService.Run run){
  if(isDestroyed()||!run.sessionId.equals(prefs.getString("currentSessionId","")))return;
  if(run.finished){
   if(generation!=null&&generation!=run)return;
   finishGenerationView(run);
   return;
  }
  generation=run;
  if(!sending){sending=true;updateSendButton();}
  if(!visibleLatest||!run.sessionId.equals(visibleSession)||(pager!=null&&pager.getCurrentItem()==0))return;
  if(generationBody==null||!run.id.equals(generationBody.messageId())){
   JSONObject session=MessageEdits.findSession(readSessions(),run.sessionId);
   if(session==null)return;
   JSONArray messages=session.optJSONArray("messages");
   int size=messages==null?0:messages.length();
   clearLiveRow();
   if(visibleEnd!=size){
    if(size==visibleEnd+1&&visibleEnd-visibleStart<50){
     removeQueueRow();
     JSONObject next=messages.optJSONObject(visibleEnd);
     if(next!=null)renderSavedMessage(session,next);
     visibleEnd=size;
    }else{
     int y=conversationScroll.getScrollY();
     renderSessionMessages(session,Math.max(0,size-40));
     if(!follow.following())restoreScroll(y);
    }
   }
   updateQueueRow(session);
   activeReply=new ReplyContext(run.sessionId,run.modelId,run.effort,run.timestamp);
   activeReply.search=run.search;
   generationBody=markdownText("");
   generationBody.setMessageId(run.id);
   activeReply.visibleRow=assistantRow(generationBody,run.timestamp,run.modelId);
   MessageStatusView progress=new MessageStatusView(this,R.drawable.ic_status_reply,true);
   progress.setTag("generation-status");
   LinearLayout box=(LinearLayout)activeReply.visibleRow.getChildAt(0);
   box.addView(progress,0,new LinearLayout.LayoutParams(-2,-2));
   messageList.addView(activeReply.visibleRow);
  }
  String answer=run.answer(),thought=run.thought();
  MessageStatusView progress=activeReply.visibleRow.findViewWithTag("generation-status");
  boolean showProgress=(answer.isEmpty()&&thought.isEmpty())||(run.imageTool!=null&&run.generatedImages.length()==0);
  progress.setVisibility(showProgress?View.VISIBLE:View.GONE);
  if(progress.getVisibility()==View.VISIBLE)UiStyle.textIfChanged(progress,run.status);
  generationBody.setVisibility(answer.isEmpty()?View.GONE:View.VISIBLE);
  generationBody.setStreamingMarkdown(answer);
  bindReasoning(activeReply.visibleRow,run.id,thought,answer.isEmpty(),false,
   ChatApiClient.RESPONSES.equals(run.protocol)||ChatApiClient.GEMINI.equals(run.protocol),true);
  String searchStatus=run.searchStatus.isEmpty()?run.searchNote:run.searchStatus;
  if(!searchStatus.equals(activeReply.searchStatus)||activeReply.sources!=run.sources){
   activeReply.searchStatus=searchStatus;
   activeReply.sources=run.sources;
   refreshSearch(activeReply);
  }
 }

 private void clearLiveRow(){
  if(activeReply!=null&&activeReply.visibleRow!=null)messageList.removeView(activeReply.visibleRow);
  activeReply=null;
  generationBody=null;
 }

 private void finishGenerationView(ChatGenerationService.Run run){
  JSONObject session=MessageEdits.findSession(readSessions(),run.sessionId);
  generation=null;
  sending=false;
  updateSendButton();
  if(session!=null&&run.sessionId.equals(visibleSession)&&visibleLatest){
   JSONArray messages=session.optJSONArray("messages");
   int index=MessageEdits.indexOf(messages,run.id),size=messages==null?0:messages.length();
   if(generationBody!=null&&run.id.equals(generationBody.messageId())&&index>=0&&index==visibleEnd&&size==index+1){
    LinearLayout row=activeReply.visibleRow,box=(LinearLayout)row.getChildAt(0);
    codeViewStates.put(run.id,generationBody.codeState());
    View progress=box.findViewWithTag("generation-status");
    if(progress!=null)box.removeView(progress);
    JSONObject saved=messages.optJSONObject(index);
    generationBody.setMarkdown(saved.optBoolean("error")?"":saved.optString("text"));
    bindSavedMessage(row,session,saved);
    activeReply=null;
    generationBody=null;
    visibleEnd=size;
   }else{
    clearLiveRow();
    if(visibleEnd!=size){
     int y=conversationScroll.getScrollY();
     renderSessionMessages(session,Math.max(0,size-40));
     if(!follow.following())restoreScroll(y);
    }
   }
   updateQueueRow(session);
   refreshVisibleVersions(session);
  }
  refreshConversationTitle();
  refreshHistory();
  if(conversationFind!=null)conversationFind.refresh();
  scrollBottom();
 }

 private void refreshVisibleVersions(JSONObject session){
  String anchor=ConversationBranches.anchor(session);
  View row=messageList.findViewWithTag("message:"+anchor);
  if(row!=null){
   JSONObject message=findMessage(session.optString("id"),anchor);
   if(message!=null)bindVersions(row,session,message);
  }
 }
 @Override protected void onStop(){persistComposerDraft();ChatGenerationService.detach(generationListener);super.onStop();}
 @Override protected void onSaveInstanceState(Bundle out){saveIncomingState(out);cacheCodeViewStates();Bundle states=new Bundle();for(Map.Entry<String,Bundle> item:codeViewStates.entrySet())states.putBundle(item.getKey(),item.getValue());out.putBundle("codeViewStates",states);Bundle reasoningState=new Bundle();for(Map.Entry<String,Boolean> item:reasoningExpanded.entrySet())reasoningState.putBoolean(item.getKey(),item.getValue());out.putBundle("reasoningExpanded",reasoningState);saveViewport();Viewport viewport=viewports.get(visibleSession);if(viewport!=null)out.putBundle("viewport",viewport.bundle(visibleSession));super.onSaveInstanceState(out);}
 @Override protected void onNewIntent(Intent intent){super.onNewIntent(intent);if(IncomingShare.accepts(intent)){receiveSharedIntent(intent);return;}setIntent(intent);if(resumingGeneration(intent))openRunningConversation();}
 private boolean resumingGeneration(Intent intent){try{return intent!=null&&!IncomingShare.accepts(intent)&&intent.getBooleanExtra("resumeGeneration",false);}catch(RuntimeException malformed){return false;}}
 private void openRunningConversation(){
  ChatGenerationService.Run run=ChatGenerationService.active();if(run==null)return;
  JSONObject session=MessageEdits.findSession(readSessions(),run.sessionId);if(session==null)return;
  restoreSession(session);closeHistory();
 }
 private void cacheCodeViewStates(){if(messageList==null)return;for(int i=0;i<messageList.getChildCount();i++){MarkdownMessageView view=messageList.getChildAt(i).findViewWithTag("markdown-message");if(view!=null&&!view.messageId().isEmpty())codeViewStates.put(view.messageId(),view.codeState());}}
 private String protocol(){return activeProvider().optString("protocol",ChatApiClient.CHAT_COMPLETIONS);}
 private static final class ReplyContext {final ChatApiClient.CancellationHandle cancel=new ChatApiClient.CancellationHandle();final ChatApiClient client=new ChatApiClient(cancel);final StringBuffer partial=new StringBuffer();StreamingMarkdown stream;String searchStatus="",searchResults="";SearchSources sources=new SearchSources();LinearLayout visibleRow;final String sessionId,modelId,effort;final long timestamp;SearchOptions search=SearchOptions.OFF;ImageToolConfig imageTool;String protocol="chat_completions",branchId="",temperature="0.7",topP="0.9",outputTokens=ContextBudget.DEFAULT_OUTPUT_TEXT;volatile boolean finished;ReplyContext(String sessionId,String modelId,String effort){this(sessionId,modelId,effort,System.currentTimeMillis());}ReplyContext(String sessionId,String modelId,String effort,long timestamp){this.sessionId=sessionId;this.modelId=modelId;this.effort=effort;this.timestamp=timestamp;}}
 @Override protected void onCreate(@Nullable Bundle state){ThemePalette.applyActivityTheme(this);super.onCreate(state);if(state!=null){Bundle viewport=state.getBundle("viewport");if(viewport!=null)viewports.put(viewport.getString("session",""),Viewport.from(viewport));Bundle savedReasoning=state.getBundle("reasoningExpanded");if(savedReasoning!=null)for(String key:savedReasoning.keySet())reasoningExpanded.put(key,savedReasoning.getBoolean(key));Bundle saved=state.getBundle("codeViewStates");if(saved!=null)for(String key:saved.keySet())codeViewStates.put(key,saved.getBundle(key));}prefs=getSharedPreferences("chat",MODE_PRIVATE);ModelStore.migrate(prefs);applyCustomTheme();getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);getWindow().setStatusBarColor(page);getWindow().setNavigationBarColor(page);getWindow().getDecorView().setSystemUiVisibility(ThemePalette.resolve(this).dark?0:View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR);provider=prefs.getString("provider",provider);model=prefs.getString("model",model);reasoning=prefs.getString("reasoningEffort","default");setContentView(buildScreen());prefs.registerOnSharedPreferenceChangeListener(modelPreferences);refreshModelLabels();ChatGenerationService.recoverInterrupted(this);initializeSessions(SessionLaunchPolicy.claimColdStart()&&state==null&&!resumingGeneration(getIntent()));refreshConversationTitle();restoreIncomingState(state);draftsReady=true;SessionRepository.get(prefs).manageSnapshots(this,pendingAttachments);if(!sharedIntentConsumed&&IncomingShare.accepts(getIntent()))receiveSharedIntent(getIntent());resumeAttachmentWork();}
 private androidx.viewpager2.widget.ViewPager2 pager;
 private View buildScreen(){LinearLayout root=new LinearLayout(this);root.setOrientation(LinearLayout.VERTICAL);root.setBackgroundColor(page);root.addView(buildTopBar(),new LinearLayout.LayoutParams(-1,dp(ScreenInsets.TOP_BAR_DP)));
  conversationFind=new ConversationFindBar(this,prefs,()->SessionRepository.get(prefs).snapshot(visibleSession),
   hit->jumpToMessage(visibleSession,hit.id,hit.reasoning),this::clearMessageHighlight,showing->{
    if(composerArea!=null)composerArea.setVisibility(showing?View.GONE:View.VISIBLE);
    if(showing&&follow!=null)follow.detach();
   });
  root.addView(conversationFind,new LinearLayout.LayoutParams(-1,-2));
  root.addView(buildConversation(),new LinearLayout.LayoutParams(-1,0,1));composerArea=buildComposer();root.addView(composerArea,new LinearLayout.LayoutParams(-1,-2));LinearLayout history=buildHistoryPanel();ScreenInsets.apply(this,root);ScreenInsets.apply(this,history);pager=new androidx.viewpager2.widget.ViewPager2(this);pager.setId(View.generateViewId());pager.setLayoutDirection(View.LAYOUT_DIRECTION_LTR);pager.setOffscreenPageLimit(1);View[] pages={history,root};pager.setAdapter(new androidx.recyclerview.widget.RecyclerView.Adapter<PageHolder>(){public int getItemCount(){return 2;}public PageHolder onCreateViewHolder(ViewGroup parent,int type){FrameLayout host=new FrameLayout(MainActivity.this);host.setLayoutParams(new ViewGroup.LayoutParams(-1,-1));return new PageHolder(host);}public void onBindViewHolder(PageHolder h,int position){FrameLayout host=(FrameLayout)h.itemView;host.removeAllViews();View v=pages[position];if(v.getParent()!=null)((ViewGroup)v.getParent()).removeView(v);host.addView(v,new FrameLayout.LayoutParams(-1,-1));}});pager.setCurrentItem(1,false);pager.registerOnPageChangeCallback(new androidx.viewpager2.widget.ViewPager2.OnPageChangeCallback(){public void onPageSelected(int position){if(position==0){if(conversationFind.showing())conversationFind.hide();hideKeyboard();persistComposerDraft();refreshHistory();}else if(generation!=null&&!generation.finished)renderGeneration(generation);}});getOnBackPressedDispatcher().addCallback(this,new androidx.activity.OnBackPressedCallback(true){public void handleOnBackPressed(){if(choicesOpen){setAttachmentChoices(false);return;}if(conversationFind.showing()){conversationFind.hide();return;}if(pager.getCurrentItem()==0)pager.setCurrentItem(1,true);else{setEnabled(false);getOnBackPressedDispatcher().onBackPressed();setEnabled(true);}}});return pager;}
 private static final class PageHolder extends androidx.recyclerview.widget.RecyclerView.ViewHolder {PageHolder(View v){super(v);}}
 private void openHistory(){persistComposerDraft();refreshHistory();hideKeyboard();pager.setCurrentItem(0,true);}
 private void closeHistory(){pager.setCurrentItem(1,true);}
 @Override public boolean dispatchTouchEvent(MotionEvent event){
  int action=event.getActionMasked();
  boolean inConversation=false;
  if(action==MotionEvent.ACTION_DOWN){
   View hit=touchTarget(getWindow().getDecorView(),event.getRawX(),event.getRawY());
   boolean insideChoices=false,insideAttach=false;
   boolean protectedTouch=hit instanceof EditText||hit instanceof SeekBar||hit instanceof TextView&&((TextView)hit).hasSelection();
   for(View view=hit;view!=null;view=view.getParent() instanceof View?(View)view.getParent():null){
    if(view==conversationScroll)inConversation=true;
    if(view==attachmentChoices)insideChoices=true;
    if("添加附件".equals(view.getContentDescription()))insideAttach=true;
    if(view instanceof HorizontalScrollView||view instanceof CodeBlockView)protectedTouch=true;
   }
   if(choicesOpen&&!insideChoices&&!insideAttach)setAttachmentChoices(false);
   if(pager!=null){
    boolean eligible=!protectedTouch&&event.getX()>dp(24)&&event.getX()<pager.getWidth()-dp(24);
    pager.setUserInputEnabled(eligible);
    swipePage=eligible?pager.getCurrentItem():-1;
    swipeOriginX=event.getRawX();
    swipeOriginY=event.getRawY();
   }
  }else if(action==MotionEvent.ACTION_POINTER_DOWN)swipePage=-1;
  else if(action==MotionEvent.ACTION_MOVE&&swipePage>=0){
   float horizontal=Math.abs(event.getRawX()-swipeOriginX),vertical=Math.abs(event.getRawY()-swipeOriginY);
   int slop=ViewConfiguration.get(this).getScaledTouchSlop();
   if(vertical>slop&&vertical>horizontal)swipePage=-1;
   else if(horizontal>slop&&horizontal>vertical*1.4f&&pager.getChildAt(0) instanceof ViewGroup){
    ((ViewGroup)pager.getChildAt(0)).requestDisallowInterceptTouchEvent(false);
   }
  }
  if(follow!=null)follow.observeTouch(event,inConversation);
  boolean handled=super.dispatchTouchEvent(event);
  if(pager!=null&&(action==MotionEvent.ACTION_UP||action==MotionEvent.ACTION_CANCEL)){
   if(action==MotionEvent.ACTION_UP&&swipePage>=0&&pager.getCurrentItem()==swipePage){
    float dx=event.getRawX()-swipeOriginX,dy=event.getRawY()-swipeOriginY;
    if(Math.abs(dx)>pager.getWidth()*.2f&&Math.abs(dx)>Math.abs(dy)*1.4f){
     int target=dx>0?0:1;
     if(target!=swipePage)pager.setCurrentItem(target,true);
    }
   }
   swipePage=-1;
   pager.post(()->pager.setUserInputEnabled(true));
  }
  return handled;
 }
 private View touchTarget(View view,float x,float y){
  view.getLocationOnScreen(touchPosition);
  int left=touchPosition[0],top=touchPosition[1];
  if(view.getVisibility()!=View.VISIBLE||x<left||y<top||x>=left+view.getWidth()||y>=top+view.getHeight())return null;
  if(view instanceof ViewGroup){
   ViewGroup group=(ViewGroup)view;
   for(int i=group.getChildCount()-1;i>=0;i--){
    View hit=touchTarget(group.getChildAt(i),x,y);
    if(hit!=null)return hit;
   }
  }
  return view;
 }
 private View buildTopBar(){
  LinearLayout bar=new LinearLayout(this);bar.setGravity(Gravity.CENTER_VERTICAL);bar.setPadding(dp(16),dp(8),dp(16),dp(8));
  ImageButton menu=vectorButton(R.drawable.ic_menu,"打开历史记录",ink);menu.setOnClickListener(v->openHistory());
  bar.addView(menu,new LinearLayout.LayoutParams(dp(48),dp(48)));
  conversationTitle=label("新对话",20,ink,true);conversationTitle.setContentDescription("当前对话名称");
  conversationTitle.setPadding(dp(12),0,dp(12),0);conversationTitle.setSingleLine(true);conversationTitle.setEllipsize(android.text.TextUtils.TruncateAt.END);
  bar.addView(conversationTitle,new LinearLayout.LayoutParams(0,-1,1));conversationTitle.setGravity(Gravity.CENTER_VERTICAL);
  TextView actions=iconButton("⋮");actions.setContentDescription("对话操作");
  actions.setOnClickListener(v->showCurrentConversationActions());
  bar.addView(actions,new LinearLayout.LayoutParams(dp(44),dp(48)));
  ImageButton add=vectorButton(R.drawable.ic_plus,"新建对话",purple);UiStyle.clickable(add,card,16);add.setOnClickListener(v->resetConversation());bar.addView(add,new LinearLayout.LayoutParams(dp(48),dp(48)));return bar;
 }
 private void showCurrentConversationActions(){
  JSONObject session=MessageEdits.findSession(readSessions(),visibleSession);
  if(session==null)return;
  String id=session.optString("id");
  hideKeyboard();
  ChoiceDialogs.single(this,"对话操作",new String[]{"查找消息","导出为 Markdown","对话设置","Token 统计与计算","图片与视频","制作 GIF / 视频"},-1,which->{
   if(!id.equals(visibleSession))return;
   if(which==0){setAttachmentChoices(false);conversationFind.show();}
   else if(which==1)startMarkdownExport(id,"");
   else if(which==2)showConversationSettings();
   else if(which==3)startActivity(TokenStatsActivity.intent(this,id,TokenStatsActivity.TAB_STATS));
   else if(which==4)startActivity(MediaStudioActivity.intent(this,id,scoped().getString("providerId","")));
   else startActivity(MediaComposerActivity.intent(this,id,MediaComposerActivity.MODE_IMAGES_TO_GIF));
  });
 }
 private View buildConversation(){conversationScroll=new FollowOutput.ConversationScrollView(this);conversationScroll.setFillViewport(true);conversationScroll.setClipToPadding(false);conversationScroll.setVerticalScrollBarEnabled(false);messageList=new LinearLayout(this);messageList.setOrientation(LinearLayout.VERTICAL);messageList.setPadding(dp(24),dp(16),dp(24),dp(24));LinearLayout w=new LinearLayout(this);w.setOrientation(LinearLayout.VERTICAL);w.setGravity(Gravity.CENTER_HORIZONTAL);w.setPadding(0,dp(52),0,dp(32));if(HomeCopy.isIconMode(prefs)){ImageView welcome=WelcomeImage.create(this,prefs.getString("welcomeImageUri",""),prefs.getString("welcomeImageShape","circle"));if(welcome!=null)w.addView(welcome,new LinearLayout.LayoutParams(dp(76),dp(76)));else w.addView(label(HomeCopy.get(prefs,"welcomeSymbol"),38,purple,true));}else{TextView welcomeTitle=label(HomeCopy.get(prefs,"welcomeTitle"),26,ink,true);welcomeTitle.setGravity(Gravity.CENTER);w.addView(welcomeTitle);TextView welcomeBody=label(HomeCopy.get(prefs,"welcomeBody"),15,muted,false);welcomeBody.setGravity(Gravity.CENTER);welcomeBody.setLineSpacing(dp(4),1.15f);welcomeBody.setPadding(dp(16),dp(16),dp(16),0);w.addView(welcomeBody);}messageList.addView(w,new LinearLayout.LayoutParams(-1,-2));messageList.addOnLayoutChangeListener((v,l,t,r,b,ol,ot,or,ob)->w.setVisibility(messageList.getChildCount()>1?View.GONE:View.VISIBLE));conversationScroll.addView(messageList);conversationScroll.setDescendantFocusability(ViewGroup.FOCUS_AFTER_DESCENDANTS);FrameLayout host=new FrameLayout(this);host.addView(conversationScroll,new FrameLayout.LayoutParams(-1,-1));bottomButton=vectorButton(R.drawable.ic_arrow_down,"回到底部",muted);bottomButton.setBackground(roundDrawable(card,20));bottomButton.setVisibility(View.INVISIBLE);FrameLayout.LayoutParams buttonParams=new FrameLayout.LayoutParams(dp(40),dp(40),Gravity.BOTTOM|Gravity.RIGHT);buttonParams.setMargins(dp(12),dp(12),dp(12),dp(12));host.addView(bottomButton,buttonParams);follow=new FollowOutput(conversationScroll,detached->updateBottomButton());conversationScroll.setOnScrollChangeListener((v,x,y,oldX,oldY)->updateBottomButton());conversationScroll.addOnLayoutChangeListener((v,l,t,r,b,ol,ot,or,ob)->updateBottomButton());messageList.addOnLayoutChangeListener((v,l,t,r,b,ol,ot,or,ob)->updateBottomButton());bottomButton.setOnClickListener(v->jumpToBottom());return host;}
 private void updateBottomButton(){
  if(follow==null||bottomButton==null)return;
  int distance=Math.max(0,follow.bottom()-conversationScroll.getScrollY());
  boolean visible=bottomButton.getVisibility()==View.VISIBLE;
  float threshold=sending?dp(88):Math.max(dp(160),conversationScroll.getHeight()*.25f);
  boolean show=!follow.following()&&(!visibleLatest||(visible?distance>dp(32):distance>threshold));
  int visibility=show?View.VISIBLE:View.INVISIBLE;
  if(bottomButton.getVisibility()!=visibility)bottomButton.setVisibility(visibility);
 }
 private void jumpToBottom(){
  if(conversationFind!=null&&conversationFind.showing())conversationFind.hide();
  if(!visibleLatest){
   JSONObject session=MessageEdits.findSession(readSessions(),visibleSession);
   if(session!=null){
    JSONArray messages=session.optJSONArray("messages");
    renderSessionMessages(session,Math.max(0,(messages==null?0:messages.length())-40));
    if(generation!=null&&!generation.finished)renderGeneration(generation);
   }
  }
  ++restoreGeneration;
  follow.resume();
 }
 private ImageButton vectorButton(int resource,String description,int tint){ImageButton button=new ImageButton(this);button.setImageResource(resource);button.setScaleType(ImageView.ScaleType.CENTER);button.setPadding(0,0,0,0);button.setImageTintList(android.content.res.ColorStateList.valueOf(tint==muted?ThemePalette.readable(tint,card,page):tint));android.util.TypedValue background=new android.util.TypedValue();getTheme().resolveAttribute(android.R.attr.selectableItemBackgroundBorderless,background,true);button.setBackgroundResource(background.resourceId);button.setContentDescription(description);return button;}
 private View buildComposer(){
  LinearLayout area=new LinearLayout(this);area.setOrientation(LinearLayout.VERTICAL);area.setPadding(dp(16),dp(6),dp(16),dp(12));
  LinearLayout opts=new LinearLayout(this);opts.setGravity(Gravity.CENTER_VERTICAL);
  opts.addView(label(HomeCopy.get(prefs,"searchLabel"),12,muted,false));
  webSwitch=new SwitchCompat(this);webSwitch.setContentDescription("联网搜索");webSwitch.setChecked(scoped().getBoolean("webSearchEnabled",false));
  webSwitch.setOnCheckedChangeListener((button,checked)->{SharedPreferences config=scoped();if(config.getBoolean("webSearchEnabled",false)!=checked)config.edit().putBoolean("webSearchEnabled",checked).apply();});
  opts.addView(webSwitch,new LinearLayout.LayoutParams(dp(52),dp(48)));
  modelSelector=label("",12,purple,true);modelSelector.setSingleLine(true);modelSelector.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);modelSelector.setGravity(Gravity.RIGHT|Gravity.CENTER_VERTICAL);modelSelector.setPadding(dp(12),0,dp(4),0);modelSelector.setContentDescription("选择模型");modelSelector.setOnClickListener(v->showModelSelector());
  opts.addView(modelSelector,new LinearLayout.LayoutParams(0,dp(48),1));area.addView(opts,new LinearLayout.LayoutParams(-1,-2));
  attachmentPreview=new LinearLayout(this);attachmentPreview.setOrientation(LinearLayout.VERTICAL);area.addView(attachmentPreview,new LinearLayout.LayoutParams(-1,-2));
  LinearLayout panel=new LinearLayout(this);panel.setOrientation(LinearLayout.VERTICAL);panel.setPadding(dp(8),dp(6),dp(8),dp(8));
  panel.setBackground(UiStyle.surface(this,card,24,true));panel.setElevation(0);panel.setTranslationZ(0);
  imageToolBar=new LinearLayout(this);imageToolBar.setTag("image-tool-bar");imageToolBar.setGravity(Gravity.CENTER_VERTICAL);
  imageToolBar.setPadding(dp(12),dp(4),dp(4),dp(4));imageToolBar.setVisibility(View.GONE);
  imageToolSummary=label("",13,ThemePalette.readable(purple,card),true);
  imageToolSummary.setSingleLine(true);imageToolSummary.setEllipsize(android.text.TextUtils.TruncateAt.END);
  imageToolSummary.setGravity(Gravity.CENTER_VERTICAL);imageToolSummary.setMinHeight(dp(40));
  imageToolSummary.setContentDescription("配置生成图片工具");
  imageToolSummary.setOnClickListener(v->showImageToolSheet());
  imageToolBar.addView(imageToolSummary,new LinearLayout.LayoutParams(0,-2,1));
  TextView closeImageTool=label("×",18,muted,true);closeImageTool.setGravity(Gravity.CENTER);
  closeImageTool.setContentDescription("关闭生成图片工具");
  closeImageTool.setOnClickListener(v->setImageToolEnabled(false));
  imageToolBar.addView(closeImageTool,new LinearLayout.LayoutParams(dp(40),dp(40)));
  LinearLayout.LayoutParams barParams=new LinearLayout.LayoutParams(-1,-2);barParams.setMargins(dp(4),dp(2),dp(4),dp(4));
  panel.addView(imageToolBar,barParams);
  composer=new androidx.appcompat.widget.AppCompatEditText(this){
   @Override protected void onSelectionChanged(int start,int end){
    super.onSelectionChanged(start,end);
    scheduleComposerDraft();
   }
  };
  composer.setHint(HomeCopy.get(prefs,"composerHint"));composer.setHintTextColor(muted);composer.setTextColor(ink);composer.setTextSize(16);
  composer.setSingleLine(false);composer.setMinLines(1);composer.setMaxLines(5);composer.setGravity(Gravity.TOP);
  composer.setInputType(InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_FLAG_MULTI_LINE|InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
  composer.setBackgroundColor(Color.TRANSPARENT);composer.setPadding(dp(12),dp(10),dp(12),dp(8));composer.setContentDescription("消息输入框");
  panel.addView(composer,new LinearLayout.LayoutParams(-1,-2));
  LinearLayout tools=new LinearLayout(this);tools.setGravity(Gravity.CENTER_VERTICAL);
  ImageButton at=vectorButton(R.drawable.ic_attach,"添加附件",muted);at.setOnClickListener(v->toggleAttachmentChoices());tools.addView(at,new LinearLayout.LayoutParams(dp(48),dp(48)));
  imageToolButton=vectorButton(R.drawable.ic_image_gen,"生成图片工具",muted);
  imageToolButton.setOnClickListener(v->toggleImageTool());
  imageToolButton.setOnLongClickListener(v->{showImageToolSheet();return true;});
  tools.addView(imageToolButton,new LinearLayout.LayoutParams(dp(44),dp(48)));
  ImageButton expand=vectorButton(R.drawable.ic_expand,"展开输入框",muted);expand.setOnClickListener(v->showExpandedComposer());tools.addView(expand,new LinearLayout.LayoutParams(dp(44),dp(48)));
  ImageButton prompts=vectorButton(R.drawable.ic_prompt,"插入提示词",muted);
  prompts.setOnClickListener(v->showPromptLibrary());
  tools.addView(prompts,new LinearLayout.LayoutParams(dp(44),dp(48)));
  modelLabel=label(ReasoningSheet.label(reasoning)+"  ›",12,muted,false);modelLabel.setSingleLine(true);modelLabel.setEllipsize(android.text.TextUtils.TruncateAt.END);modelLabel.setGravity(Gravity.CENTER_VERTICAL);modelLabel.setContentDescription("选择思考强度");modelLabel.setOnClickListener(v->showReasoningSelector());
  tools.addView(modelLabel,new LinearLayout.LayoutParams(0,dp(48),1));
  sendButton=vectorButton(R.drawable.ic_send,"发送消息",ThemePalette.resolve(this).onPrimary);UiStyle.clickable(sendButton,purple,18);
  sendButton.setOnClickListener(v->{if(sending&&composer.getText().toString().trim().isEmpty()&&pendingAttachments.isEmpty())stopReply();else sendMessage();});sendButton.setOnLongClickListener(v->{showConversationSettings();return true;});composer.addTextChangedListener(new android.text.TextWatcher(){public void beforeTextChanged(CharSequence x,int a,int c,int d){}public void onTextChanged(CharSequence x,int a,int b,int c){updateSendButton();scheduleComposerDraft();}public void afterTextChanged(android.text.Editable e){}});tools.addView(sendButton,new LinearLayout.LayoutParams(dp(48),dp(48)));
  panel.addView(tools,new LinearLayout.LayoutParams(-1,-2));area.addView(panel,new LinearLayout.LayoutParams(-1,-2));
  renderImageToolBar();
  attachmentChoices=new LinearLayout(this);attachmentChoices.setTag("attachment-choices");attachmentChoices.setPadding(0,dp(8),0,dp(4));attachmentChoices.setVisibility(View.GONE);
  for(String choice:new String[]{"图片","文件"}){TextView option=label(choice,15,ink,true);option.setGravity(Gravity.CENTER);option.setContentDescription("选择"+choice);UiStyle.clickable(option,card,16);option.setOnClickListener(v->{setAttachmentChoices(false);if("文件".equals(choice))openFileManagers();else openImagePicker();});LinearLayout.LayoutParams cp=new LinearLayout.LayoutParams(0,dp(48),1);cp.setMargins(dp(4),0,dp(4),0);attachmentChoices.addView(option,cp);}
  area.addView(attachmentChoices,new LinearLayout.LayoutParams(-1,0));return area;
 }
 private boolean isActive(ReplyContext reply){return reply==activeReply&&!reply.finished&&!reply.cancel.isCancelled()&&!isDestroyed();}
 private void updateSendButton(){if(sendButton==null)return;boolean stop=sending&&composer!=null&&composer.getText().toString().trim().isEmpty()&&pendingAttachments.isEmpty();if(sendButtonStopped!=stop){sendButtonStopped=stop;sendButton.setImageResource(stop?R.drawable.ic_stop:R.drawable.ic_send);}String description=stop?"停止回复并清空本对话队列":sending?"加入发送队列":"发送消息";if(!description.contentEquals(sendButton.getContentDescription()))sendButton.setContentDescription(description);}
 private void stopReply(){if(generation!=null&&!generation.finished){try{ChatGenerationService.stop(this,generation);}catch(RuntimeException failure){Toast.makeText(this,"暂时无法停止，请重试。",Toast.LENGTH_SHORT).show();}return;}if(follow!=null)follow.detach();ReplyContext reply=activeReply;if(reply==null)return;if(reply.search.builtin){reply.searchStatus="内置搜索 / 回复已停止";refreshSearch(reply);}String partial=reply.stream==null?reply.partial.toString():reply.stream.seal();if(!partial.isEmpty()){completeReply(reply,partial,false);return;}reply.cancel.cancel();if(reply.stream!=null)reply.stream.finish("");reply.finished=true;activeReply=null;sending=false;updateSendButton();if(reply.visibleRow!=null)messageList.removeView(reply.visibleRow);}
 private ImageToolConfig currentImageTool(){
  return imageToolEnabled?ImageToolConfig.resolve(prefs,scoped().getString("providerId","")):null;
 }
 private void toggleImageTool(){setImageToolEnabled(!imageToolEnabled);}
 private void setImageToolEnabled(boolean enabled){
  if(imageToolEnabled==enabled)return;
  imageToolEnabled=enabled;
  renderImageToolBar();
  scheduleComposerDraft();
 }
 private void renderImageToolBar(){
  if(imageToolBar==null||imageToolButton==null||prefs==null)return;
  ImageToolConfig config=ImageToolConfig.resolve(prefs,scoped().getString("providerId",""));
  imageToolBar.setVisibility(imageToolEnabled?View.VISIBLE:View.GONE);
  if(imageToolEnabled){
   int pillBg=androidx.core.graphics.ColorUtils.blendARGB(card,purple,.10f);
   imageToolBar.setBackground(UiStyle.surface(this,pillBg,14,false));
   imageToolSummary.setTextColor(ThemePalette.readable(purple,pillBg));
   String caption="✦ "+config.actionLabel()+" · "+config.modeLabel()+(config.model.isEmpty()?"":" · "+config.model)+"  ▾";
   UiStyle.textIfChanged(imageToolSummary,caption);
   UiStyle.clickable(imageToolButton,pillBg,14,false);
   imageToolButton.setImageTintList(android.content.res.ColorStateList.valueOf(ThemePalette.readable(purple,pillBg)));
   if(composer!=null){
    String hint;
    if(config.isVideo())hint=config.isAiMode()?"描述你想要的视频画面与动作，AI 会分析并编写提示词…":"直接输入视频生成提示词…";
    else if(config.isGif())hint=config.isAiMode()?"描述你想要的 GIF 动图，AI 会生成短视频并自动转为 GIF…":"直接输入 GIF 动图提示词…";
    else hint=config.isAiMode()?"描述你想要的图片（可附加参考图），AI 会分析并编写提示词…":"直接输入生图提示词（可附加参考图）…";
    composer.setHint(hint);
   }
  }else{
   android.util.TypedValue background=new android.util.TypedValue();
   getTheme().resolveAttribute(android.R.attr.selectableItemBackgroundBorderless,background,true);
   imageToolButton.setBackgroundResource(background.resourceId);
   imageToolButton.setImageTintList(android.content.res.ColorStateList.valueOf(ThemePalette.readable(muted,card,page)));
   if(composer!=null)composer.setHint(HomeCopy.get(prefs,"composerHint"));
  }
 }
 private void showImageToolSheet(){
  setAttachmentChoices(false);
  hideKeyboard();
  ImageToolSheet.show(this,prefs,scoped().getString("providerId",""),imageToolEnabled,saved->{
   imageToolEnabled=true;
   renderImageToolBar();
   scheduleComposerDraft();
  },()->setImageToolEnabled(false),
   ()->startActivity(MediaStudioActivity.intent(this,visibleSession,scoped().getString("providerId",""))),
   ()->startActivity(MediaComposerActivity.intent(this,visibleSession,MediaComposerActivity.MODE_IMAGES_TO_GIF)));
 }
 private void showPromptLibrary(){
  setAttachmentChoices(false);
  hideKeyboard();
  String owner=draftSessionId;
  new PromptLibraryUi(this,prefs).choose(value->{
   if(isDestroyed()||!owner.equals(draftSessionId))return;
   android.text.Editable input=composer.getText();
   int start=composer.getSelectionStart(),end=composer.getSelectionEnd();
   if(start<0||end<0)start=end=input.length();
   int insertAt=Math.min(start,end);
   input.replace(insertAt,Math.max(start,end),value);
   composer.setSelection(insertAt+value.length());
   composer.requestFocus();
  });
 }
 private AlertDialog expandedComposerDialog;
 private void showExpandedComposer(){
  setAttachmentChoices(false);final String original=composer.getText().toString();
  Context context=EditorDialogs.themedContext(this);EditText editor=EditorDialogs.editor(context);
  editor.setContentDescription("展开的消息编辑器");editor.setHint(HomeCopy.get(prefs,"composerHint"));
  editor.setInputType(InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_FLAG_MULTI_LINE|InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
  editor.setGravity(Gravity.TOP);editor.setTextSize(17);editor.setLineSpacing(dp(4),1.15f);
  editor.setPadding(dp(16),dp(16),dp(16),dp(16));editor.setBackground(UiStyle.surface(context,page,18,false));
  editor.setText(original);
  editor.setSelection(editor.length());
  String owner=draftSessionId;
  PanelDialog dialog=new PanelDialog(this,"编辑草稿","",editor);
  Runnable apply=()->{
   if(!owner.equals(draftSessionId))return;
   composer.setText(editor.getText());
   int caret=editor.getSelectionEnd();
   composer.setSelection(caret<0?composer.length():Math.min(caret,composer.length()));
  };
  dialog.action(AlertDialog.BUTTON_NEGATIVE,"取消",null)
   .action(AlertDialog.BUTTON_NEUTRAL,"收起",apply)
   .action(AlertDialog.BUTTON_POSITIVE,"应用",apply);
  expandedComposerDialog=dialog;
  expandedDraftEditor=editor;
  editor.addTextChangedListener(new android.text.TextWatcher(){
   public void beforeTextChanged(CharSequence text,int start,int count,int after){}
   public void onTextChanged(CharSequence text,int start,int before,int count){scheduleComposerDraft();}
   public void afterTextChanged(android.text.Editable text){}
  });
  dialog.setOnDismissListener(d->{
   if(expandedComposerDialog==dialog){expandedComposerDialog=null;expandedDraftEditor=null;scheduleComposerDraft();}
  });
  dialog.show();
 }
 private void refreshSearch(ReplyContext reply){if(reply.visibleRow!=null)addSearchCard(reply.visibleRow,reply.searchStatus,reply.sources,"");}
 private void addSearchCard(LinearLayout row,String status,SearchSources sources,String legacy){
  if(row.getChildCount()==0||!(row.getChildAt(0) instanceof LinearLayout))return;
  LinearLayout box=(LinearLayout)row.getChildAt(0);
  View oldHeading=box.findViewWithTag("search-heading"),oldContent=box.findViewWithTag("search-content");
  boolean expanded=oldContent!=null&&oldContent.getVisibility()==View.VISIBLE;
  if(oldHeading!=null)box.removeView(oldHeading);
  if(oldContent!=null)box.removeView(oldContent);
  boolean hasDetails=sources.items.length()>0||!legacy.isEmpty();
  if((status==null||status.isEmpty())&&!hasDetails)return;

  String caption=status==null||status.isEmpty()?"搜索来源":status;
  if("本次未调用内置搜索".equals(caption))caption="本次未调用联网搜索";
  MessageStatusView heading=new MessageStatusView(this,R.drawable.ic_status_search,false);
  heading.setText(caption);
  heading.setTag("search-heading");
  LinearLayout.LayoutParams headingParams=new LinearLayout.LayoutParams(-2,-2);
  headingParams.bottomMargin=dp(8);
  box.addView(heading,0,headingParams);
  if(!hasDetails)return;

  LinearLayout content=new LinearLayout(this);
  content.setOrientation(LinearLayout.VERTICAL);
  content.setTag("search-content");
  content.setVisibility(expanded?View.VISIBLE:View.GONE);
  box.addView(content,1,new LinearLayout.LayoutParams(-1,-2));
  for(int i=0;i<sources.items.length();i++){
   JSONObject source=sources.items.optJSONObject(i);
   if(source==null)continue;
   String url=source.optString("url"),domain=Uri.parse(url).getHost();
   String snippet=source.optString("snippet").replaceAll("\\s+"," ").trim();
   if(snippet.length()>300)snippet=snippet.substring(0,300)+"…";
   TextView item=label((i+1)+". "+source.optString("title",domain)+"\n"+domain+(snippet.isEmpty()?"":"\n"+snippet),13,ink,false);
   item.setPadding(dp(12),dp(10),dp(12),dp(10));
   item.setMaxLines(7);
   item.setEllipsize(android.text.TextUtils.TruncateAt.END);
   item.setBackground(roundDrawable(card,12));
   item.setContentDescription(item.getText()+"，打开来源");
   item.setOnClickListener(v->SafeLinks.open(this,url));
   LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(-1,-2);
   lp.bottomMargin=dp(6);
   content.addView(item,lp);
  }
  for(int i=0;i<sources.items.length();i++){
   JSONObject source=sources.items.optJSONObject(i);
   if(source==null||source.optString("searchSuggestionsHtml").isEmpty())continue;
   String html=source.optString("searchSuggestionsHtml");
   TextView entry=label("Google 搜索建议  ›",13,purple,true);
   entry.setMinHeight(dp(44));
   entry.setGravity(Gravity.CENTER_VERTICAL);
   entry.setOnClickListener(v->GoogleSearchSuggestions.show(this,html));
   content.addView(entry);
   break;
  }
  if(sources.items.length()==0&&!legacy.isEmpty()){
   String clean=legacy.trim();
   if(clean.startsWith("{")||clean.startsWith("["))clean="历史来源格式不可用";
   else clean=clean.replaceAll("(?m)^\\s*[-#*>]+\\s*","");
   if(clean.length()>600)clean=clean.substring(0,600)+"…";
   TextView fallback=label(clean,13,muted,false);
   fallback.setTextIsSelectable(true);
   content.addView(fallback);
  }
  heading.setAction(()->{
   boolean open=content.getVisibility()==View.GONE;
   content.setVisibility(open?View.VISIBLE:View.GONE);
   heading.setExpanded(open);
  });
  heading.setExpanded(expanded);
 }
 static JSONArray groundedMessages(JSONArray history,String results)throws JSONException{return SearchGrounding.messages(history,results);}
 private void showModelSelector(){hideKeyboard();ModelPicker.show(this,scoped(),this::refreshModelLabels,()->startActivity(new Intent(this,ProviderListActivity.class)));}
 private boolean isAnthropic(){JSONObject p=activeProvider();String type=(provider+" "+p.optString("name")+" "+p.optString("api",prefs.getString("api",""))+" "+model).toLowerCase(Locale.ROOT);return type.contains("anthropic")||type.contains("claude");}
 private void setReasoning(String value){reasoning=value;scoped().edit().putString("reasoningEffort",value).apply();refreshModelLabels();}
 private void showReasoningSelector(){hideKeyboard();ModelCapabilities caps=capabilities();if(caps.efforts.length==1){TextView hint=label("此模型由服务端决定思考强度。兼容接口可在模型详情配置支持的档位。",15,muted,false);new PanelDialog(this,"思考强度","当前模型使用自动设置",hint).compact().action(AlertDialog.BUTTON_POSITIVE,"使用自动",()->setReasoning("default")).show();return;}ReasoningSheet.show(this,ModelCapabilities.find(activeProvider(),model).optString("displayName",model),caps,reasoning,this::setReasoning);}
 private void toggleAttachmentChoices(){setAttachmentChoices(!choicesOpen);}
 private void setAttachmentChoices(boolean open){if(attachmentChoices==null||choicesOpen==open)return;choicesOpen=open;if(attachmentAnimation!=null)attachmentAnimation.cancel();attachmentChoices.setVisibility(View.VISIBLE);int start=attachmentChoices.getLayoutParams().height;attachmentAnimation=android.animation.ValueAnimator.ofInt(start,open?dp(60):0);attachmentAnimation.setDuration(160);attachmentAnimation.setInterpolator(new android.view.animation.DecelerateInterpolator());attachmentAnimation.addUpdateListener(a->{int height=(Integer)a.getAnimatedValue();ViewGroup.LayoutParams lp=attachmentChoices.getLayoutParams();lp.height=height;attachmentChoices.setLayoutParams(lp);attachmentChoices.setAlpha(height/(float)dp(60));});attachmentAnimation.addListener(new android.animation.AnimatorListenerAdapter(){public void onAnimationEnd(android.animation.Animator a){if(!choicesOpen)attachmentChoices.setVisibility(View.GONE);}});attachmentAnimation.start();}
 private void openImagePicker(){
  Intent intent;
  if(Build.VERSION.SDK_INT>=33){
   intent=new Intent(android.provider.MediaStore.ACTION_PICK_IMAGES).setType("image/*");
   intent.putExtra(android.provider.MediaStore.EXTRA_PICK_IMAGES_MAX,Math.min(10,android.provider.MediaStore.getPickImagesMaxLimit()));
  }else intent=AttachmentSelection.documents(true);
  attachmentPickerSession=draftSessionId;
  try{startActivityForResult(intent,PICK_ATTACHMENT);}catch(ActivityNotFoundException missing){openFileManagers();}
 }
 private void openFileManagers(){
  attachmentPickerSession=draftSessionId;
  try{startActivityForResult(AttachmentSelection.managers(),PICK_ATTACHMENT);}
  catch(ActivityNotFoundException missing){
   attachmentPickerSession="";
   Toast.makeText(this,"没有可用的文件管理器，请安装支持文件选择的应用",Toast.LENGTH_LONG).show();
  }
 }
 @Override protected void onActivityResult(int request,int result,@Nullable Intent data){
  super.onActivityResult(request,result,data);
  if(request==EXPORT_MARKDOWN){finishMarkdownExport(result,data);return;}
  if(request==EXPORT_GENERATED_IMAGE){finishGeneratedImageExport(result,data);return;}
  if(request==81||request==82){handleBackupResult(request,result,data);return;}
  if(request!=PICK_ATTACHMENT)return;
  String owner=attachmentPickerSession.isEmpty()?draftSessionId:attachmentPickerSession;
  attachmentPickerSession="";
  setAttachmentChoices(false);
  if(result!=RESULT_OK||data==null)return;
  List<Uri> selected=AttachmentBatch.collect(data);
  if(selected.size()>AttachmentBatch.MAX_COUNT){
   Toast.makeText(this,"最多添加 "+AttachmentBatch.MAX_COUNT+" 个附件",Toast.LENGTH_LONG).show();
   selected=new ArrayList<>(selected.subList(0,AttachmentBatch.MAX_COUNT));
  }
  if(selected.isEmpty())return;
  if(!owner.equals(draftSessionId)){
   storeAttachmentsForDraft(owner,selected,data.getFlags());
   return;
  }
  attachmentImports.addLast(new IncomingShare.Request(selected,data.getFlags(),"",false));
  startNextAttachmentImport();
 }

 private void storeAttachmentsForDraft(String owner,List<Uri> selected,int flags){
  Context app=getApplicationContext();
  attachmentWorker.execute(()->{
   List<JSONObject> kept=new ArrayList<>();
   List<String> errors=new ArrayList<>();
   for(Uri uri:selected){
    if(Thread.currentThread().isInterrupted())break;
    try{kept.add(AttachmentSelection.retain(app,uri,flags));}
    catch(Exception failure){errors.add(ApiFailure.local(failure));}
   }
   runOnUiThread(()->{
    if(isDestroyed()){for(JSONObject item:kept)AttachmentSelection.discard(app,item);return;}
    SessionRepository repository=SessionRepository.get(prefs);
    if(repository.snapshot(owner)==null){
     for(JSONObject item:kept)AttachmentSelection.discard(app,item);
     Toast.makeText(this,"原对话已删除，附件未添加。",Toast.LENGTH_SHORT).show();
     return;
    }
    if(owner.equals(draftSessionId)){
     mergeDraftAttachments(kept,pendingAttachments,errors);
     preparePendingAttachments();
    }else{
     ComposerDraft draft=ComposerDraft.read(repository.composerDraft(owner));
     List<JSONObject> attachments=new ArrayList<>();
     for(int i=0;i<draft.attachments.length();i++){
      JSONObject item=draft.attachments.optJSONObject(i);
      if(item!=null)attachments.add(item);
     }
     mergeDraftAttachments(kept,attachments,errors);
     try{repository.saveComposerDraft(owner,ComposerDraft.capture(draft.text,draft.start,draft.end,attachments,draft.imports));}
     catch(JSONException failure){
      for(JSONObject item:kept)AttachmentSelection.discard(app,item);
      errors.add("无法保存附件草稿。");
     }
     refreshHistory();
     if(errors.isEmpty())Toast.makeText(this,"附件已添加到原对话草稿。",Toast.LENGTH_SHORT).show();
    }
    if(!errors.isEmpty())showAttachmentImportErrors(errors);
   });
  });
 }

 private void mergeDraftAttachments(List<JSONObject> imported,List<JSONObject> draft,List<String> errors){
  boolean overflowed=false;
  for(JSONObject item:imported){
   if(draft.size()<AttachmentBatch.MAX_COUNT){draft.add(item);}
   else{
    if(!overflowed){errors.add("最多添加 "+AttachmentBatch.MAX_COUNT+" 个附件");overflowed=true;}
    AttachmentSelection.discard(getApplicationContext(),item);
   }
  }
 }
 private void receiveSharedIntent(Intent intent){
  sharedIntentConsumed=true;
  // Keep the launch filter stable across recreation; discard external extras and URI grants.
  Intent clean=getIntent().cloneFilter().setComponent(new ComponentName(this,MainActivity.class));clean.setSelector(null);clean.setFlags(0);setIntent(clean);
  if(attachmentImports.size()+(activeAttachmentImport==null?0:1)>=10){Toast.makeText(this,"分享任务较多，请稍后重试",Toast.LENGTH_LONG).show();return;}
  try{IncomingShare.Request request=IncomingShare.read(this,intent);if(request!=null){attachmentImports.addLast(request);closeHistory();setAttachmentChoices(false);startNextAttachmentImport();}}
  catch(IOException error){Toast.makeText(this,error.getMessage(),Toast.LENGTH_LONG).show();}
 }
 private void startNextAttachmentImport(){
  if(isDestroyed()||attachmentLoading||activeAttachmentImport!=null||attachmentImports.isEmpty())return;
  IncomingShare.Request request=attachmentImports.removeFirst();activeAttachmentImport=request;
  if(request.shared&&!request.started){
   request.started=true;request.autoSend=false;
   if(!request.text.trim().isEmpty())composer.append((composer.length()==0?"":"\n")+request.text);
  }
  scheduleComposerDraft();
  List<Uri> uris=new ArrayList<>();List<String> rejected=new ArrayList<>();
  for(Uri uri:request.uris){
   if(!"content".equals(uri.getScheme())){rejected.add("文件管理器未提供可读取的文件地址");continue;}
   if(pendingAttachments.size()+uris.size()>=AttachmentBatch.MAX_COUNT){rejected.add("最多添加 "+AttachmentBatch.MAX_COUNT+" 个附件");continue;}uris.add(uri);
  }
  if(uris.isEmpty()){if(!rejected.isEmpty())showAttachmentImportErrors(rejected);preparePendingAttachments(()->finishAttachmentImport(request));return;}
  final int generation=++attachmentGeneration;if(attachmentTask!=null)attachmentTask.cancel(true);attachmentLoading=true;renderAttachmentPreview();updateSendButton();
  attachmentTask=attachmentWorker.submit(()->{
   List<JSONObject> imported=new ArrayList<>();List<String> errors=new ArrayList<>(rejected);
   for(Uri uri:uris){if(Thread.currentThread().isInterrupted())break;try{if(request.shared)IncomingShare.validate(getApplicationContext(),uri);imported.add(AttachmentSelection.retain(getApplicationContext(),uri,request.flags));}catch(Exception error){errors.add(ApiFailure.local(error));}}
   runOnUiThread(()->{
    if(isDestroyed()||generation!=attachmentGeneration){for(JSONObject d:imported)AttachmentSelection.discard(getApplicationContext(),d);return;}
    pendingAttachments.addAll(imported);attachmentLoading=false;if(!errors.isEmpty())showAttachmentImportErrors(errors);
    preparePendingAttachments(()->finishAttachmentImport(request));
   });
  });
 }
 private void showAttachmentImportErrors(List<String> errors){
  TextView text=label(android.text.TextUtils.join("\n\n",errors),14,ink,false);text.setTextIsSelectable(true);ScrollView scroll=new ScrollView(this);scroll.addView(text);
  new PanelDialog(this,"部分附件导入失败","已成功导入的附件可以继续使用",scroll).compact().action(AlertDialog.BUTTON_POSITIVE,"知道了",null).show();
 }
 private void finishAttachmentImport(IncomingShare.Request request){
  if(activeAttachmentImport!=request)return;activeAttachmentImport=null;
  scheduleComposerDraft();
  if(request.shared&&!pendingAttachments.isEmpty())Toast.makeText(this,"分享文件已添加，请点击发送",Toast.LENGTH_LONG).show();
  startNextAttachmentImport();
 }
 private void preparePendingAttachments(){
  if(activeAttachmentImport!=null){activeAttachmentImport.autoSend=false;if(!activeAttachmentImport.uris.isEmpty())attachmentImports.addFirst(activeAttachmentImport);activeAttachmentImport=null;}
  preparePendingAttachments(null);
 }
 private void preparePendingAttachments(Runnable ready){
  final int generation=++attachmentGeneration;if(attachmentTask!=null)attachmentTask.cancel(true);attachmentLoading=!pendingAttachments.isEmpty();preparedAttachments.clear();renderAttachmentPreview();
  scheduleComposerDraft();
  final List<JSONObject> captured=new ArrayList<>();try{for(JSONObject d:pendingAttachments){AttachmentBatch.ensureKey(d);captured.add(new JSONObject(d.toString()));}}catch(JSONException error){attachmentLoading=false;return;}
  attachmentTask=attachmentWorker.submit(()->{
   Map<String,String> payloads=new HashMap<>();Map<String,JSONObject> snapshots=new HashMap<>();List<JSONObject> createdSnapshots=new ArrayList<>();boolean notice=false;
   for(JSONObject d:captured){
    if(generation!=attachmentGeneration||Thread.currentThread().isInterrupted()){discardPreparedSnapshots(createdSnapshots);return;}
    String key=AttachmentBatch.attachmentKey(d);
    String p;try{
     p=AttachmentSnapshots.read(getApplicationContext(),d);boolean hadSnapshot=p!=null;if(p==null)p=AttachmentBatch.payload(getApplicationContext(),d);
     if(!hadSnapshot){AttachmentSnapshots.capture(getApplicationContext(),d,p);if(!d.optString("payloadSnapshotFile").isEmpty())createdSnapshots.add(d);}
     snapshots.put(key,d);
    }catch(Exception error){p=AttachmentBatch.failure(error.getMessage()==null?"附件不可用，请重新选择":error.getMessage());}
    if(AttachmentBatch.isFailure(p))notice=true;payloads.put(key,p);
   }
   final boolean warn=notice;
   runOnUiThread(()->{
    if(isDestroyed()||generation!=attachmentGeneration){discardPreparedSnapshots(createdSnapshots);return;}
    for(int i=0;i<pendingAttachments.size();i++){JSONObject updated=snapshots.get(AttachmentBatch.attachmentKey(pendingAttachments.get(i)));if(updated!=null)pendingAttachments.set(i,updated);}
    preparedAttachments.putAll(payloads);attachmentLoading=false;renderAttachmentPreview();updateSendButton();
    scheduleComposerDraft();
    if(warn)Toast.makeText(this,"部分附件无法发送，请查看提示并移除或更换",Toast.LENGTH_LONG).show();
    if(ready!=null)ready.run();else startNextAttachmentImport();
   });
  });
 }
 private void discardPreparedSnapshots(List<JSONObject> snapshots){for(JSONObject d:snapshots)AttachmentSnapshots.discard(getApplicationContext(),d);}
 private void resumeAttachmentWork(){
  if(attachmentLoading||activeAttachmentImport!=null)return;if(!attachmentImports.isEmpty())startNextAttachmentImport();else if(!pendingAttachments.isEmpty()&&preparedAttachments.isEmpty())preparePendingAttachments();
 }
 private void scheduleComposerDraft(){
  if(!draftsReady||restoringDraft||draftSessionId.isEmpty())return;
  draftHandler.removeCallbacks(saveDraft);
  draftHandler.postDelayed(saveDraft,240);
 }

 private void persistComposerDraft(){
  draftHandler.removeCallbacks(saveDraft);
  if(!draftsReady||restoringDraft||draftSessionId.isEmpty())return;
  EditText editor=expandedDraftEditor==null?composer:expandedDraftEditor;
  try{
   JSONArray requests=new JSONArray();
   if(activeAttachmentImport!=null)requests.put(activeAttachmentImport.json());
   for(IncomingShare.Request request:attachmentImports)requests.put(request.json());
   JSONObject draft=ComposerDraft.capture(editor.getText().toString(),editor.getSelectionStart(),editor.getSelectionEnd(),pendingAttachments,requests,imageToolEnabled);
   SessionRepository.get(prefs).saveComposerDraft(draftSessionId,draft);
  }catch(JSONException failure){
   android.util.Log.w("Composer","Unable to save conversation draft",failure);
  }
 }

 private void switchComposerDraft(String id){
  if(id.equals(draftSessionId))return;
  persistComposerDraft();
  ++attachmentGeneration;
  if(attachmentTask!=null)attachmentTask.cancel(true);
  activeAttachmentImport=null;
  attachmentImports.clear();
  attachmentLoading=false;
  if(expandedComposerDialog!=null){
   AlertDialog dialog=expandedComposerDialog;
   expandedComposerDialog=null;
   expandedDraftEditor=null;
   dialog.dismiss();
  }
  draftSessionId=id;
  applyComposerDraft(ComposerDraft.read(SessionRepository.get(prefs).composerDraft(id)));
  if(draftsReady)resumeAttachmentWork();
 }

 private void applyComposerDraft(ComposerDraft draft){
  restoringDraft=true;
  try{
   pendingAttachments.clear();
   preparedAttachments.clear();
   attachmentImports.clear();
   imageToolEnabled=draft.imageTool;
   composer.setText(draft.text);
   composer.setSelection(draft.start,draft.end);
   for(int i=0;i<Math.min(draft.attachments.length(),AttachmentBatch.MAX_COUNT);i++){
    JSONObject entry=draft.attachments.optJSONObject(i);
    if(entry!=null&&"content".equals(Uri.parse(entry.optString("uri")).getScheme()))pendingAttachments.add(entry);
   }
   for(int i=0;i<Math.min(draft.imports.length(),10);i++){
    JSONObject request=draft.imports.optJSONObject(i);
    if(request==null)continue;
    try{attachmentImports.addLast(IncomingShare.Request.restore(request));}
    catch(JSONException invalid){android.util.Log.w("Composer","Unable to restore a pending import",invalid);}
   }
   renderImageToolBar();
   renderAttachmentPreview();
   updateSendButton();
  }finally{restoringDraft=false;}
 }

 private void saveIncomingState(Bundle out){
  persistComposerDraft();
  out.putBoolean("sharedIntentConsumed",sharedIntentConsumed);
  out.putString("attachmentPickerSession",attachmentPickerSession);
  out.putBoolean("imageToolEnabled",imageToolEnabled);
  out.putString("exportImageJobId",exportImageJobId);
  if(markdownTarget!=null)out.putBundle("markdownTarget",markdownTarget.bundle());
 }

 private void restoreIncomingState(Bundle state){
  if(state==null)return;
  sharedIntentConsumed=state.getBoolean("sharedIntentConsumed",false);
  attachmentPickerSession=state.getString("attachmentPickerSession","");
  imageToolEnabled=state.getBoolean("imageToolEnabled",imageToolEnabled);
  exportImageJobId=state.getString("exportImageJobId","");
  renderImageToolBar();
  Bundle target=state.getBundle("markdownTarget");
  if(target!=null)markdownTarget=MarkdownTarget.restore(target);
  if(!state.containsKey("composerDraft")||SessionRepository.get(prefs).hasDraft(draftSessionId))return;
  try{
   JSONObject legacy=new JSONObject().put("text",state.getString("composerDraft",""))
    .put("attachments",new JSONArray(state.getString("pendingAttachmentDescriptors","[]")))
    .put("imports",new JSONArray(state.getString("attachmentImports","[]")));
   applyComposerDraft(ComposerDraft.read(legacy));
  }catch(JSONException invalid){
   Toast.makeText(this,"部分待发文件无法恢复，请重新添加",Toast.LENGTH_LONG).show();
  }
 }
 private void removePendingAttachment(JSONObject descriptor){
  pendingAttachments.remove(descriptor);preparePendingAttachments();AttachmentSelection.discard(getApplicationContext(),descriptor);
 }

 private AttachmentUi attachmentUi(){if(attachmentUi==null)attachmentUi=new AttachmentUi(this);return attachmentUi;}
 private GeneratedImageUi generatedImageUi(){if(generatedImageUi==null)generatedImageUi=new GeneratedImageUi(this);return generatedImageUi;}
 private void renderAttachmentPreview(){
  attachmentPreview.removeAllViews();if(pendingAttachments.isEmpty())return;
  HorizontalScrollView scroll=new HorizontalScrollView(this);scroll.setTag("attachment-tray");scroll.setHorizontalScrollBarEnabled(false);
  scroll.setClipToPadding(false);scroll.setPadding(0,dp(6),0,dp(6));
  LinearLayout items=new LinearLayout(this);items.setGravity(Gravity.CENTER_VERTICAL);scroll.addView(items,new ViewGroup.LayoutParams(-2,dp(96)));
  for(JSONObject descriptor:pendingAttachments){
   View item=attachmentUi().pending(descriptor,attachmentLoading,()->previewAttachment(descriptor),()->removePendingAttachment(descriptor));
   LinearLayout.LayoutParams params=(LinearLayout.LayoutParams)item.getLayoutParams();params.rightMargin=dp(8);items.addView(item,params);
  }
  attachmentPreview.addView(scroll,new LinearLayout.LayoutParams(-1,dp(108)));
 }
 private void appendAttachment(JSONObject descriptor){
  if(descriptor==null||messageList.getChildCount()==0)return;
  View row=messageList.getChildAt(messageList.getChildCount()-1);if(!(row instanceof LinearLayout))return;
  LinearLayout message=(LinearLayout)row;View first=message.getChildAt(0);LinearLayout box;
  if(first instanceof LinearLayout)box=(LinearLayout)first;else{
   message.removeView(first);box=new LinearLayout(this);box.setOrientation(LinearLayout.VERTICAL);box.addView(first,new LinearLayout.LayoutParams(-1,-2));
   message.addView(box,new LinearLayout.LayoutParams(Math.min(getResources().getDisplayMetrics().widthPixels-dp(92),dp(310)),-2));
  }
  LinearLayout attachments=box.findViewWithTag("message-attachments");
  if(attachments==null){attachments=new LinearLayout(this);attachments.setTag("message-attachments");attachments.setOrientation(LinearLayout.VERTICAL);box.addView(attachments,0,new LinearLayout.LayoutParams(-1,-2));}
  LinearLayout.LayoutParams params=new LinearLayout.LayoutParams(-1,-2);params.bottomMargin=dp(8);
  attachments.addView(attachmentView(descriptor),params);
 }
 private View attachmentView(JSONObject descriptor){return attachmentUi().message(descriptor,()->previewAttachment(descriptor));}
 private void previewAttachment(JSONObject descriptor){hideKeyboard();attachmentUi().preview(descriptor);}
 private String queryName(Uri u){String x="附件";try(android.database.Cursor c=getContentResolver().query(u,null,null,null,null)){if(c!=null&&c.moveToFirst()){int i=c.getColumnIndex(OpenableColumns.DISPLAY_NAME);if(i>=0)x=c.getString(i);}}catch(Exception ignored){}return x;}
 private void applyCustomTheme(){ThemePalette p=ThemePalette.resolve(this);purple=p.primary;page=p.page;card=p.surface;ink=p.ink;muted=p.muted;}
 private boolean preflight(){return preflight(false,currentImageTool(),this::sendMessage);}
 private boolean preflight(boolean skipHostedTools,Runnable retry){return preflight(skipHostedTools,null,retry);}
 private boolean preflight(boolean skipHostedTools,ImageToolConfig imageTool,Runnable retry){
  if(imageTool!=null){
   String imageProblem=imageTool.validate(ImageToolConfig.findProvider(ModelStore.read(prefs),imageTool.providerId));
   if(!imageProblem.isEmpty()){
    TextView hint=label(imageProblem+"\n输入内容已保留。",15,ink,false);
    PanelDialog dialog=new PanelDialog(this,imageTool.actionLabel()+"工具未就绪","",hint).compact()
     .action(AlertDialog.BUTTON_NEGATIVE,"取消",null)
     .action(AlertDialog.BUTTON_POSITIVE,"配置媒体工具",this::showImageToolSheet);
    if(imageToolEnabled)dialog.action(AlertDialog.BUTTON_NEUTRAL,"关闭工具继续",()->{setImageToolEnabled(false);retry.run();});
    dialog.show();
    return false;
   }
   if(!imageTool.isAiMode())return true;
  }
  refreshModelLabels();JSONObject p=activeProvider(),m=ModelCapabilities.find(p,model);String problem="";
  try{
   String base=p.optString("api");if(NativeProtocols.nativeProtocol(protocol()))NativeProtocols.endpoint(base,protocol(),model,true);else ChatApiClient.endpoint(base,protocol());
   if(p.optString("apiKey").trim().isEmpty())problem="请填写供应商的 API Key。";else if(model.trim().isEmpty()||!m.has("id"))problem="请选择已配置的模型。";
   int max;try{max=Integer.parseInt(scoped().getString("outputTokens",m.optString("outputTokens",ContextBudget.DEFAULT_OUTPUT_TEXT)));}catch(Exception invalid){max=-1;}int context=ModelCapabilities.positive(m,"contextLength",ContextBudget.DEFAULT_CONTEXT);
   if(max<1||context<512)problem="输出上限必须为正整数，上下文容量至少为 512 token。";
   if(capabilities().needsBudget()&&!"default".equals(reasoning)&&!"none".equals(reasoning)&&max<=1024)problem="此 Claude 模型开启思考时，输出上限必须大于 1024 token。";
   if(!capabilities().supports(reasoning))problem="此模型不支持当前思考档位，请先选择自动或支持的档位。";
   if(capabilities().sampling){ModelStore.range(scoped().getString("conversationTemperature","0.7"),2);ModelStore.range(scoped().getString("conversationTopP","0.9"),1);}
  }catch(Exception invalid){problem="请求配置无效："+ApiFailure.local(invalid);}
  if(!problem.isEmpty()){TextView text=label(problem+"\n输入和附件已保留。",15,ink,false);new PanelDialog(this,"发送前需要完成配置","",text).compact().action(AlertDialog.BUTTON_NEGATIVE,"取消",null).action(AlertDialog.BUTTON_NEUTRAL,"思考强度",this::showReasoningSelector).action(AlertDialog.BUTTON_POSITIVE,"选择模型",this::showModelSelector).show();return false;}
  SearchOptions search=SearchOptions.capture(scoped(),protocol());
  if(skipHostedTools)search=search.withoutHostedTools();
  if(!search.error.isEmpty()||(search.tavily&&search.key.isEmpty())){
   TextView hint=label("当前联网搜索不可用。可以关闭联网继续，本次回答不会使用搜索结果。",15,ink,false);
   new PanelDialog(this,"联网搜索未就绪","输入和附件会保留",hint).compact().action(AlertDialog.BUTTON_NEGATIVE,"取消",null).action(AlertDialog.BUTTON_NEUTRAL,"配置搜索",()->startActivity(new Intent(this,SettingsOptionActivity.class).putExtra("mode","search"))).action(AlertDialog.BUTTON_POSITIVE,"关闭联网继续",()->{scoped().edit().putBoolean("webSearchEnabled",false).apply();refreshModelLabels();retry.run();}).show();return false;
  }
  return true;
 }
 private void clearSentComposer(){
  draftHandler.removeCallbacks(saveDraft);
  restoringDraft=true;
  try{
   composer.setText("");
   hideKeyboard();
   ++attachmentGeneration;
   pendingAttachments.clear();
   preparedAttachments.clear();
   setAttachmentChoices(false);
   renderAttachmentPreview();
   updateSendButton();
  }finally{restoringDraft=false;}
 }
 private void sendMessage(){
  if(attachmentLoading||activeAttachmentImport!=null||!attachmentImports.isEmpty()){Toast.makeText(this,"附件正在准备，请稍候",Toast.LENGTH_SHORT).show();return;}
  for(JSONObject attachment:pendingAttachments){String payload=preparedAttachments.get(AttachmentBatch.attachmentKey(attachment));if(payload==null||AttachmentBatch.isFailure(payload)){Toast.makeText(this,payload==null?"附件尚未准备完成":AttachmentBatch.failureMessage(payload),Toast.LENGTH_LONG).show();return;}}
  String text=composer.getText().toString().trim();if(text.isEmpty()&&pendingAttachments.isEmpty())return;
  ImageToolConfig activeImageTool=currentImageTool();
  if(activeImageTool!=null&&!activeImageTool.isAiMode()&&text.isEmpty()){Toast.makeText(this,"请输入"+activeImageTool.mediaLabel()+"生成提示词",Toast.LENGTH_SHORT).show();return;}
  if(!preflight(false,activeImageTool,this::sendMessage))return;
  String sent=text.isEmpty()?"已添加附件":text;JSONArray descriptors=new JSONArray();
  long inlineCharacters=0;
  try{for(JSONObject d:pendingAttachments){JSONObject copy=new JSONObject(d.toString());String payload=preparedAttachments.get(AttachmentBatch.attachmentKey(d));if(payload!=null&&!AttachmentSnapshots.has(copy)&&!AttachmentSnapshots.isFilePayload(payload))copy.put("payloadSnapshot",payload);
    if(payload!=null&&!AttachmentSnapshots.isFilePayload(payload))inlineCharacters+=payload.length();
    descriptors.put(copy);
   }
  }catch(JSONException invalid){Toast.makeText(this,"附件无法保存，请重新选择。",Toast.LENGTH_LONG).show();return;}
  if(inlineCharacters>AttachmentSnapshots.requestCharacterLimit()){
   Toast.makeText(this,"本次图片和文本文档过大，请减少附件数量。",Toast.LENGTH_LONG).show();
   return;
  }
  if(ChatGenerationService.active(prefs.getString("currentSessionId",""))!=null){
   try{
    JSONObject messageObj=new JSONObject().put("id",UUID.randomUUID().toString()).put("user",true).put("text",sent).put("timestamp",System.currentTimeMillis()).put("attachments",descriptors);
    if(activeImageTool!=null)messageObj.put("imageTool",activeImageTool.toJson());
    JSONObject queued=new JSONObject().put("message",messageObj).put("config",new JSONObject(((SessionConfig)scoped()).values.toString()));
    if(activeImageTool!=null)queued.put("imageTool",activeImageTool.toJson());
    ChatGenerationService.enqueue(this,prefs.getString("currentSessionId",""),queued);clearSentComposer();JSONObject session=MessageEdits.findSession(readSessions(),visibleSession);if(session!=null)updateQueueRow(session);Toast.makeText(this,"已加入队列，将在本次回复结束后发送",Toast.LENGTH_SHORT).show();refreshHistory();
   }catch(Exception failure){Toast.makeText(this,failure.getMessage(),Toast.LENGTH_LONG).show();}return;
  }
  follow.begin();
  String sessionId=saveCurrentMessage(sent,true,null,descriptors,activeImageTool);
  if(sessionId.isEmpty()){
   Toast.makeText(this,"消息未能保存，输入内容已保留。",Toast.LENGTH_LONG).show();
   return;
  }
  Map<String,String> payloads=new HashMap<>(preparedAttachments);
  clearSentComposer();
  JSONObject session=MessageEdits.findSession(readSessions(),sessionId);if(session!=null){
   JSONArray messages=session.optJSONArray("messages");
   int size=messages==null?0:messages.length();
   if(sessionId.equals(visibleSession)&&visibleLatest&&visibleBranch.equals(session.optString("activeBranchId"))&&size==visibleEnd+1&&visibleEnd-visibleStart<50){
    removeQueueRow();
    JSONObject next=messages.optJSONObject(visibleEnd);
    if(next!=null)renderSavedMessage(session,next);
    visibleEnd=size;
    updateQueueRow(session);
   }else{
    int y=conversationScroll.getScrollY();
    renderSessionMessages(session,Math.max(0,size-40));
    if(!follow.following())restoreScroll(y);
   }
  }
  ReplyContext request=captureRequest(sessionId,activeImageTool);LinearLayout row=loadingRow();row.setTag(request);request.visibleRow=row;messageList.addView(row);activeReply=request;sending=true;updateSendButton();scrollBottom();
  JSONObject p=activeProvider();launchGeneration(request,p.optString("api"),p.optString("apiKey"),buildMessages(),session,payloads,text.isEmpty()?sent:text);
 }
 private ReplyContext captureRequest(String sessionId){return captureRequest(sessionId,null);}
 private ReplyContext captureRequest(String sessionId,ImageToolConfig imageTool){
  ReplyContext request=new ReplyContext(sessionId,model,reasoning);request.imageTool=imageTool;request.temperature=scoped().getString("conversationTemperature","0.7");request.topP=scoped().getString("conversationTopP","0.9");request.outputTokens=scoped().getString("outputTokens",ModelCapabilities.find(activeProvider(),model).optString("outputTokens",ContextBudget.DEFAULT_OUTPUT_TEXT));request.protocol=protocol();request.search=SearchOptions.capture(scoped(),request.protocol);JSONObject session=MessageEdits.findSession(readSessions(),sessionId);request.branchId=session==null?"":session.optString("activeBranchId");return request;
 }
 private void requestTopicTitle(String firstMessage,String sessionId) {
  if(sessionId==null||sessionId.isEmpty())return;
  try {
   JSONObject session=null;JSONArray all=readSessions();
   for(int i=0;i<all.length();i++){JSONObject s=all.optJSONObject(i);if(s!=null&&sessionId.equals(s.optString("id"))){session=s;break;}}
   if(!canAutomaticallyTitle(session))return;
   JSONObject first=firstUserMessage(session);
   if(first==null)return;
   if(!session.optBoolean("titleFallback",false)){
    session.put("title",fallbackTitle(first)).put("titleFallback",true);
    SessionRepository.get(prefs).upsert(session);refreshConversationTitle();refreshHistory();
   }
   if(!prefs.getBoolean("topicEnabled",false)||topicRequestsInFlight.contains(sessionId))return;
   TopicConfig config;
   try{config=new TopicConfig(prefs);}catch(Exception invalid){return;}
   firstMessage=first.optString("text","").trim();
   if(firstMessage.isEmpty()||"已添加附件".equals(firstMessage)&&(first.has("attachment")||first.has("attachments")))firstMessage=fallbackTitle(first);
   final String titleSourceId=first.optString("id"),titleSourceText=first.optString("text");
   topicRequestsInFlight.add(sessionId);
   android.util.Log.i("TopicNaming","Request started for session "+sessionId);
   apiClient.topic(config.base,config.key,config.model,config.prompt,firstMessage,config.protocol,new ChatApiClient.CallbackResult<String>() {
    public void onSuccess(String title){runOnUiThread(()->{
     try {
      if(isDestroyed())return;
      String clean=ChatResponseParser.cleanTitle(title,false);
      JSONObject latest=MessageEdits.findSession(readSessions(),sessionId),firstNow=firstUserMessage(latest);
      if(canAutomaticallyTitle(latest)&&firstNow!=null&&titleSourceId.equals(firstNow.optString("id"))&&titleSourceText.equals(firstNow.optString("text"))){
       latest.put("title",clean).put("titleAutomatic",true).put("titleFallback",false);
       SessionRepository.get(prefs).upsert(latest);
       refreshConversationTitle();
       refreshHistory();
       android.util.Log.i("TopicNaming","Title saved for "+sessionId);
      }
     }catch(Exception e){topicFailure(sessionId,"persistence_error：无法清理或保存标题");}finally{topicRequestsInFlight.remove(sessionId);}
    });}
    public void onError(String message){runOnUiThread(()->{topicRequestsInFlight.remove(sessionId);if(!isDestroyed())topicFailure(sessionId,message);});}
   });
  }catch(IllegalArgumentException e){android.util.Log.w("TopicNaming","Incomplete configuration for session "+sessionId);Toast.makeText(this,e.getMessage(),Toast.LENGTH_LONG).show();}
  catch(Exception e){topicRequestsInFlight.remove(sessionId);topicFailure(sessionId,"configuration_error");}
 }
 private void topicFailure(String id,String code){android.util.Log.w("TopicNaming","session="+id+" failure="+code);Toast.makeText(this,"话题命名失败（"+code+"），请在设置中检查供应商、模型、提示词和网络。",Toast.LENGTH_LONG).show();}
 
 private LinearLayout loadingRow(){
  LinearLayout row=new LinearLayout(this);
  row.setGravity(Gravity.START|Gravity.CENTER_VERTICAL);
  row.setPadding(0,dp(5),0,dp(5));
  MessageStatusView status=new MessageStatusView(this,R.drawable.ic_status_reply,true);
  status.setText(HomeCopy.get(prefs,"thinkingStatus"));
  status.setTag("status");
  row.addView(status,new LinearLayout.LayoutParams(-2,-2));
  return row;
 }
 private void setLoading(LinearLayout r,String s){runOnUiThread(()->{if(!isActive((ReplyContext)r.getTag()))return;View v=r.findViewWithTag("status");if(v instanceof TextView)((TextView)v).setText(s);});}
 private void completeReply(ReplyContext reply,String text,boolean error){if(reply.finished)return;if(reply.stream!=null)reply.stream.finish(text);reply.finished=true;reply.cancel.cancel();if(activeReply==reply){activeReply=null;sending=false;updateSendButton();}saveAssistantMessage(reply,text,error);if(reply.visibleRow!=null&&reply.visibleRow.getParent()==messageList){JSONObject session=MessageEdits.findSession(readSessions(),reply.sessionId);JSONArray messages=session==null?null:session.optJSONArray("messages");JSONObject saved=messages==null?null:messages.optJSONObject(messages.length()-1);if(saved!=null){bindMessageActions(reply.visibleRow,reply.sessionId,saved);bindVersions(reply.visibleRow,session,saved);}}scrollBottom();}
 private MarkdownMessageView markdownText(String s){if(markwon==null)markwon=MarkdownRenderer.create(this);MarkdownMessageView view=new MarkdownMessageView(this,markwon);view.setMarkdown(s);return view;}private io.noties.markwon.Markwon markwon;
 private void renderMarkdown(MarkdownMessageView view,String value){view.setMarkdown(value);}
 private CharSequence markdown(String s){if(markwon==null)markwon=MarkdownRenderer.create(this);return markwon.toMarkdown(s==null?"":s);}
 private void finishRequest(LinearLayout r,String v,boolean err){runOnUiThread(()->{ReplyContext reply=(ReplyContext)r.getTag();if(!isActive(reply))return;if(r.getParent()!=null)messageList.removeView(r);addMessage(v,false,null,reply.timestamp,reply.modelId);reply.visibleRow=(LinearLayout)messageList.getChildAt(messageList.getChildCount()-1);addSearchCard(reply.visibleRow,reply.searchStatus,reply.sources,"");completeReply(reply,v,err);});}private void scrollBottom(){if(follow!=null)follow.changed();}private int parseInt(String s,int f){try{return Integer.parseInt(s);}catch(Exception e){return f;}}
 private JSONArray buildMessages(){try{return ChatGenerationService.history(ensureCurrentSession(readSessions()),scoped().getString("systemPrompt",""));}catch(Exception ignored){return new JSONArray();}}
 private JSONObject activeProvider(){try{SharedPreferences config=scoped();JSONArray a=ModelStore.read(prefs);String id=config.getString("providerId","");for(int i=0;i<a.length();i++){JSONObject p=a.optJSONObject(i);if(p!=null&&id.equals(p.optString("id"))){JSONObject copy=new JSONObject(p.toString());copy.put("selectedModelId",config.getString("modelId",""));return copy;}}}catch(Exception ignored){}return new JSONObject();}
 private void addMessage(String t,boolean user,String att){addMessage(t,user,att,0,"");}
 private LinearLayout assistantRow(MarkdownMessageView body,long timestamp,String modelId){LinearLayout row=new LinearLayout(this);row.setGravity(Gravity.LEFT);row.setPadding(0,dp(12),0,dp(16));LinearLayout box=new LinearLayout(this);box.setOrientation(LinearLayout.VERTICAL);box.setPadding(0,dp(11),0,dp(11));body.setTextSize(16);body.setLineSpacing(dp(3),1.18f);box.addView(body,new LinearLayout.LayoutParams(-1,-2));TextView metadata=label("",12,muted,false);metadata.setTag("message-metadata");metadata.setVisibility(View.GONE);box.addView(metadata,new LinearLayout.LayoutParams(-1,-2));box.addView(messageControlRow(false),new LinearLayout.LayoutParams(-1,dp(44)));row.addView(box,new LinearLayout.LayoutParams(-1,-2));return row;}
 private void addMessage(String t,boolean user,String att,long timestamp,String modelId){if(!user){messageList.addView(assistantRow(markdownText(t),timestamp,modelId));return;}LinearLayout r=new LinearLayout(this);r.setGravity(Gravity.RIGHT);r.setPadding(0,dp(12),0,dp(12));TextView b=label(t+(att==null?"":"\n📎 "+att),16,ink,false);b.setTextIsSelectable(true);b.setLineSpacing(dp(2),1.16f);b.setPadding(dp(18),dp(14),dp(18),dp(14));b.setBackground(UiStyle.surface(this,androidx.core.graphics.ColorUtils.blendARGB(card,purple,.08f),22,true));LinearLayout box=new LinearLayout(this);box.setOrientation(LinearLayout.VERTICAL);box.addView(b,new LinearLayout.LayoutParams(-1,-2));box.addView(messageControlRow(true),new LinearLayout.LayoutParams(-1,dp(44)));r.addView(box,new LinearLayout.LayoutParams(Math.min(getResources().getDisplayMetrics().widthPixels-dp(92),dp(310)),-2));messageList.addView(r);}
 private LinearLayout messageControlRow(boolean user){LinearLayout row=new LinearLayout(this);row.setTag("message-control-row");row.setGravity(Gravity.CENTER_VERTICAL);row.setLayoutDirection(View.LAYOUT_DIRECTION_LTR);LinearLayout slot=new LinearLayout(this);slot.setTag("revision-slot");slot.setGravity(Gravity.RIGHT|Gravity.CENTER_VERTICAL);row.addView(slot,new LinearLayout.LayoutParams(0,dp(44),1));row.addView(messageActions(user),new LinearLayout.LayoutParams(3*dp(44),dp(44)));return row;}
 private LinearLayout messageActions(boolean user){
  LinearLayout actions=new LinearLayout(this);actions.setTag("message-actions");actions.setGravity((user?Gravity.RIGHT:Gravity.LEFT)|Gravity.CENTER_VERTICAL);actions.setBaselineAligned(false);
  String[] descriptions=user?new String[]{"仅编辑用户消息","重试用户消息","复制用户消息"}:new String[]{"编辑模型消息","重试模型回复","复制模型消息"};
  int[] icons={R.drawable.ic_edit_message,R.drawable.ic_retry_message,R.drawable.ic_copy_message};
  for(int i=0;i<3;i++){ImageButton button=new ImageButton(this);button.setTag("message-action-"+i);button.setImageResource(icons[i]);button.setScaleType(ImageView.ScaleType.CENTER);button.setPadding(0,0,0,0);button.setImageTintList(android.content.res.ColorStateList.valueOf(muted));android.util.TypedValue background=new android.util.TypedValue();getTheme().resolveAttribute(android.R.attr.selectableItemBackgroundBorderless,background,true);button.setBackgroundResource(background.resourceId);button.setContentDescription(descriptions[i]);button.setEnabled(false);button.setAlpha(.45f);actions.addView(button,new LinearLayout.LayoutParams(dp(44),dp(44)));}
  return actions;
 }
 private void bindMessageActions(View row,String sessionId,JSONObject message){
  if(message==null)return;final String messageId=message.optString("id");
  MarkdownMessageView content=row.findViewWithTag("markdown-message");if(content!=null){content.setMessageId(messageId);content.restoreCodeState(codeViewStates.get(messageId));}
  TextView metadata=row.findViewWithTag("message-metadata");if(metadata!=null&&message.optBoolean("interrupted")&&!metadata.getText().toString().endsWith(" · 已中断"))metadata.append(" · 已中断");
  LinearLayout actions=row.findViewWithTag("message-actions");if(actions!=null)for(int i=0;i<3;i++){final int which=i;View button=actions.findViewWithTag("message-action-"+i);if(button==null)continue;button.setEnabled(!messageId.isEmpty());button.setAlpha(messageId.isEmpty()?.45f:1f);button.setOnClickListener(v->performMessageAction(sessionId,messageId,which));}
  View.OnLongClickListener listener=v->{showMessageActions(sessionId,messageId);return true;};
  row.setOnLongClickListener(listener);
  if(row instanceof ViewGroup){ViewGroup group=(ViewGroup)row;for(int i=0;i<group.getChildCount();i++)bindLongClick(group.getChildAt(i),listener);}
 }
 private void bindVersions(View row,JSONObject session,JSONObject message){LinearLayout slot=row.findViewWithTag("revision-slot");if(slot==null)return;slot.removeAllViews();JSONArray branches=session.optJSONArray("branches");if(branches==null||branches.length()<2||!message.optString("id").equals(ConversationBranches.anchor(session)))return;LinearLayout actions=row.findViewWithTag("message-actions");if(actions==null||!(actions.getParent() instanceof LinearLayout))return;int selected=ConversationBranches.selected(session);LinearLayout nav=new LinearLayout(this);nav.setTag("message-versions");nav.setGravity(Gravity.CENTER_VERTICAL);nav.setBaselineAligned(false);TextView prev=iconButton("‹"),next=iconButton("›"),count=label((selected+1)+" / "+branches.length(),13,muted,false);prev.setContentDescription("上一个消息版本");next.setContentDescription("下一个消息版本");prev.setEnabled(selected>0&&!sending);next.setEnabled(selected+1<branches.length()&&!sending);prev.setAlpha(prev.isEnabled()?1:.4f);next.setAlpha(next.isEnabled()?1:.4f);prev.setOnClickListener(v->switchVersion(session.optString("id"),selected-1));next.setOnClickListener(v->switchVersion(session.optString("id"),selected+1));count.setGravity(Gravity.CENTER);count.setSingleLine(true);nav.addView(prev,new LinearLayout.LayoutParams(dp(32),dp(44)));nav.addView(count,new LinearLayout.LayoutParams(dp(40),dp(44)));nav.addView(next,new LinearLayout.LayoutParams(dp(32),dp(44)));slot.addView(nav,new LinearLayout.LayoutParams(dp(104),dp(44)));}
 private void switchVersion(String sessionId,int index){if(sending||!sessionId.equals(prefs.getString("currentSessionId","")))return;try{JSONArray all=readSessions();JSONObject s=MessageEdits.findSession(all,sessionId);if(s!=null&&ConversationBranches.select(s,index)){persistSessions(all);restoreSession(s);refreshHistory();}}catch(Exception e){Toast.makeText(this,"无法切换版本",Toast.LENGTH_SHORT).show();}}
 private void bindLongClick(View view,View.OnLongClickListener listener){if(view instanceof TextView&&((TextView)view).isTextSelectable())return;view.setOnLongClickListener(listener);if(view instanceof ViewGroup){ViewGroup group=(ViewGroup)view;for(int i=0;i<group.getChildCount();i++)bindLongClick(group.getChildAt(i),listener);}}
 private JSONObject findMessage(String sessionId,String messageId){JSONObject session=MessageEdits.findSession(readSessions(),sessionId);JSONArray messages=session==null?null:session.optJSONArray("messages");if(messages!=null)for(int i=0;i<messages.length();i++){JSONObject m=messages.optJSONObject(i);if(m!=null&&messageId.equals(m.optString("id")))return m;}return null;}
 private void showMessageActions(String sessionId,String messageId){
  if(sending){Toast.makeText(this,"请等待当前回复完成",Toast.LENGTH_SHORT).show();return;}
  JSONObject message=findMessage(sessionId,messageId);if(message==null)return;
  boolean user=message.optBoolean("user");
  String[] actions=user?new String[]{"编辑","重试","复制","消息详情","导出此消息为 Markdown"}:
   new String[]{"编辑","重试","复制","消息详情","继续回答","导出此消息为 Markdown"};
  ChoiceDialogs.single(this,user?"用户消息操作":"模型消息操作",actions,-1,which->{
   if(which==actions.length-1)startMarkdownExport(sessionId,messageId);
   else if(which==3)showMessageDetails(message);
   else if(which==4)continueReply(sessionId,messageId);
   else performMessageAction(sessionId,messageId,which);
  });
 }
 private void performMessageAction(String sessionId,String messageId,int which){
  if(sending){Toast.makeText(this,"请等待当前回复完成",Toast.LENGTH_SHORT).show();return;}
  JSONObject message=findMessage(sessionId,messageId);if(message==null)return;boolean user=message.optBoolean("user");
   if(which==2){try{android.content.ClipboardManager clipboard=(android.content.ClipboardManager)getSystemService(CLIPBOARD_SERVICE);if(clipboard==null)throw new IllegalStateException();String copied=message.optString("text");if(copied.isEmpty()){JSONArray imgs=message.optJSONArray("generatedImages");if(imgs!=null&&imgs.length()>0&&imgs.optJSONObject(0)!=null)copied=imgs.optJSONObject(0).optString("prompt");}clipboard.setPrimaryClip(ClipData.newPlainText("消息",copied));Toast.makeText(this,"已复制",Toast.LENGTH_SHORT).show();}catch(Exception unavailable){Toast.makeText(this,"复制失败：剪贴板不可用",Toast.LENGTH_SHORT).show();}return;}
   if(which==1){applyMessageEdit(sessionId,messageId,null,true);return;}
   if(which!=0||!sessionId.equals(prefs.getString("currentSessionId","")))return;
   Context dialogContext=EditorDialogs.themedContext(this);EditText input=EditorDialogs.editor(dialogContext);
   input.setText(message.optString("text"));input.setTextSize(17);input.setGravity(Gravity.TOP);input.setLineSpacing(dp(4),1.15f);
   input.setPadding(dp(16),dp(16),dp(16),dp(16));input.setBackground(UiStyle.surface(this,page,18,false));
   input.setInputType(InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_FLAG_MULTI_LINE);
   PanelDialog dialog=new PanelDialog(this,"编辑消息",user?"原消息和后续历史将保留在旧版本中":"编辑并重试将保留修改后的回复，并继续回答",input);
   dialog.action(AlertDialog.BUTTON_NEGATIVE,"取消",null).action(AlertDialog.BUTTON_NEUTRAL,"仅编辑",null).action(AlertDialog.BUTTON_POSITIVE,"编辑并重试",null);
   dialog.show();
   for(int buttonId:new int[]{AlertDialog.BUTTON_NEUTRAL,AlertDialog.BUTTON_POSITIVE})dialog.getButton(buttonId).setOnClickListener(v->{
    String value=input.getText().toString();if(value.trim().isEmpty()){input.setError("消息不能为空");return;}
    applyMessageEdit(sessionId,messageId,value,buttonId==AlertDialog.BUTTON_POSITIVE);dialog.dismiss();
   });
 }
 private void applyMessageEdit(String sessionId,String messageId,String value,boolean retry){
  applyMessageEdit(sessionId,messageId,value,retry,false);
 }
 private void applyMessageEdit(String sessionId,String messageId,String value,boolean retry,boolean skipHostedTools){
  if(sending||!sessionId.equals(prefs.getString("currentSessionId","")))return;
  if(skipHostedTools&&!preflight(true,()->applyMessageEdit(sessionId,messageId,value,retry,true)))return;
  try{
   JSONArray sessions=readSessions();
   JSONObject session=ConversationBranches.edit(sessions,sessionId,messageId,value,retry);
   if(session==null)return;
   persistSessions(sessions);
   restoreSession(session);
   refreshHistory();
   if(retry)retryConversation(sessionId,skipHostedTools);
  }catch(JSONException e){Toast.makeText(this,"无法保存消息",Toast.LENGTH_SHORT).show();}
 }
 private void continueReply(String sessionId,String messageId){
  if(sending||!sessionId.equals(prefs.getString("currentSessionId","")))return;
  JSONObject session=MessageEdits.findSession(readSessions(),sessionId);
  if(session==null)return;
  JSONArray messages=session.optJSONArray("messages");
  int index=MessageEdits.indexOf(messages,messageId);
  if(index<0)return;
  if(index==messages.length()-1)retryConversation(sessionId);
  else applyMessageEdit(sessionId,messageId,messages.optJSONObject(index).optString("text"),true);
 }
 private void retryConversation(String sessionId){retryConversation(sessionId,false);}
 private void retryConversation(String sessionId,boolean skipHostedTools){
  if(sending||!sessionId.equals(prefs.getString("currentSessionId","")))return;
  JSONObject session=MessageEdits.findSession(readSessions(),sessionId);JSONArray retained=session==null?null:session.optJSONArray("messages");JSONObject last=retained==null?null:retained.optJSONObject(retained.length()-1);
  JSONObject latestUser=null;
  if(retained!=null)for(int i=retained.length()-1;i>=0;i--){JSONObject m=retained.optJSONObject(i);if(m!=null&&m.optBoolean("user")){latestUser=m;break;}}
  ImageToolConfig retryImageTool=(last!=null&&last.optBoolean("user"))?ImageToolConfig.fromJson(last.optJSONObject("imageTool")):null;
  if(!preflight(skipHostedTools,retryImageTool,()->retryConversation(sessionId,skipHostedTools)))return;
  follow.begin();
  ReplyContext request=captureRequest(sessionId,retryImageTool);
  if(skipHostedTools)request.search=request.search.withoutHostedTools();
  LinearLayout row=loadingRow();
  row.setTag(request);
  request.visibleRow=row;
  messageList.addView(row);
  activeReply=request;
  sending=true;
  updateSendButton();
  JSONArray history=buildMessages();
  if(last!=null&&!last.optBoolean("user")&&!last.optBoolean("error"))try{history.put(new JSONObject().put("role","user").put("content","请接着最后一条回复继续回答，不要重复已有内容。"));}catch(JSONException ignored){}
  String query=latestUser==null?"":latestUser.optString("text");
  JSONObject p=activeProvider();launchGeneration(request,p.optString("api"),p.optString("apiKey"),history,session,Collections.emptyMap(),query);
 }
 private void restoreHistoryAttachments(JSONObject session,JSONArray history){restoreHistoryAttachments(session,history,null,Collections.emptyMap());}
 private void restoreHistoryAttachments(JSONObject session,JSONArray history,ReplyContext request,Map<String,String> prepared){
  JSONArray messages=session==null?null:session.optJSONArray("messages");if(messages==null)return;int index=history.length()>0&&history.optJSONObject(0)!=null&&"system".equals(history.optJSONObject(0).optString("role"))?1:0;
  for(int i=0;i<messages.length();i++){JSONObject message=messages.optJSONObject(i);if(message==null||message.optBoolean("error",false))continue;JSONObject entry=history.optJSONObject(index++);JSONArray attachments=message.optJSONArray("attachments");if(entry==null||!message.optBoolean("user")||attachments==null)continue;
   try{JSONArray content=new JSONArray().put(new JSONObject().put("type","text").put("text",message.optString("text")));
    for(int j=0;j<Math.min(10,attachments.length());j++){if(isDestroyed()||Thread.currentThread().isInterrupted()||(request!=null&&request.cancel.isCancelled()))return;JSONObject attachment=attachments.optJSONObject(j);if(attachment==null)continue;Uri uri=Uri.parse(attachment.optString("uri"));if(!"content".equals(uri.getScheme()))continue;String mime=attachment.optString("mime");try{
     String payload=AttachmentSnapshots.read(getApplicationContext(),attachment);if(payload==null||payload.isEmpty())payload=prepared.get(AttachmentBatch.attachmentKey(attachment));if(payload==null||payload.isEmpty())payload=prepared.get(attachment.optString("uri"));if(payload==null)payload=AttachmentBatch.payload(getApplicationContext(),attachment);if(AttachmentBatch.isFailure(payload))throw new IOException(AttachmentBatch.failureMessage(payload));content.put(AttachmentBatch.part(getApplicationContext(),attachment,payload,request==null?ChatApiClient.RESPONSES:request.protocol));
    }catch(Exception unavailable){content.put(new JSONObject().put("type","text").put("text","附件未发送：格式不支持或文件授权已失效，请重新选择。"));}}
    entry.put("content",content);
   }catch(JSONException ignored){}
  }
 }
 private EditText historySearch;
 private LinearLayout buildHistoryPanel(){
  LinearLayout panel=new LinearLayout(this);panel.setOrientation(LinearLayout.VERTICAL);
  panel.setPadding(dp(16),dp(12),dp(16),dp(16));panel.setBackgroundColor(page);
  LinearLayout header=new LinearLayout(this);header.setGravity(Gravity.CENTER_VERTICAL);header.setPadding(dp(8),0,0,dp(12));
  header.addView(label(HomeCopy.get(prefs,"historyTitle"),22,ink,true),new LinearLayout.LayoutParams(0,-2,1));
  ImageButton add=vectorButton(R.drawable.ic_plus,"新建对话",purple);add.setOnClickListener(v->{closeHistory();resetConversation();});
  header.addView(add,new LinearLayout.LayoutParams(dp(48),dp(48)));panel.addView(header);
  historySearch=new EditText(this);historySearch.setTextSize(15);historySearch.setTextColor(ink);historySearch.setHintTextColor(muted);
  historySearch.setSingleLine(true);historySearch.setHint("搜索对话…");historySearch.setContentDescription("搜索对话");
  historySearch.setPadding(dp(18),0,dp(18),0);historySearch.setBackground(UiStyle.surface(this,card,24,false));
  panel.addView(historySearch,new LinearLayout.LayoutParams(-1,dp(48)));
  historySearch.addTextChangedListener(new android.text.TextWatcher(){public void beforeTextChanged(CharSequence s,int a,int c,int d){}public void onTextChanged(CharSequence s,int a,int b,int c){if(historyBrowser!=null)historyBrowser.filter(s.toString(),showingArchived);}public void afterTextChanged(android.text.Editable e){}});
  historyBrowser=new HistoryBrowser(this,this::openSearchResult,id->{JSONObject session=MessageEdits.findSession(readSessions(),id);if(session!=null)showSessionActions(session);});
  panel.addView(historyBrowser.view(),new LinearLayout.LayoutParams(-1,0,1));
  TextView tokenEntry=label("Token 统计与计算  ›",13,muted,false);tokenEntry.setGravity(Gravity.CENTER_VERTICAL);tokenEntry.setPadding(dp(16),0,dp(16),0);tokenEntry.setOnClickListener(v->{closeHistory();startActivity(TokenStatsActivity.intent(this,prefs.getString("currentSessionId",""),TokenStatsActivity.TAB_STATS));});panel.addView(tokenEntry,new LinearLayout.LayoutParams(-1,dp(44)));
  TextView manage=label("历史管理与备份  ›",13,muted,false);manage.setGravity(Gravity.CENTER_VERTICAL);manage.setPadding(dp(16),0,dp(16),0);manage.setOnClickListener(v->showHistoryManagement());panel.addView(manage,new LinearLayout.LayoutParams(-1,dp(44)));
  TextView settings=label("设置  ›",15,ink,true);settings.setContentDescription("打开设置");settings.setGravity(Gravity.CENTER_VERTICAL);
  settings.setPadding(dp(16),0,dp(16),0);settings.setOnClickListener(v->{closeHistory();startActivity(new Intent(this,SettingsHomeActivity.class));});
  UiStyle.clickable(settings,card,18);panel.addView(settings,new LinearLayout.LayoutParams(-1,dp(52)));return panel;
 }
 private long sessionTimestamp(JSONObject session,long now){
  long timestamp=session.optLong("updatedAt",session.optLong("createdAt",0));
  if(timestamp>0)return timestamp;
  timestamp=HistoryDates.parseLegacy(session.optString("time",""),now);
  JSONArray messages=session.optJSONArray("messages");if(messages!=null)for(int i=0;i<messages.length();i++){
   JSONObject message=messages.optJSONObject(i);if(message!=null)timestamp=Math.max(timestamp,message.optLong("timestamp",0));
  }
  if(timestamp==0)try{long id=Long.parseLong(session.optString("id",""));if(id>100000000000L)timestamp=id;}catch(NumberFormatException ignored){}
  return timestamp;
 }
 private HistoryBrowser historyBrowser;private boolean showingArchived;
 private void refreshHistory(){
  if(historyBrowser==null)return;
  SessionRepository repository=SessionRepository.get(prefs);
  historyBrowser.refresh(repository.snapshots(),prefs.getString("currentSessionId",""),repository.draftIds());
 }
 private void showSessionActions(JSONObject session){
  String time=new SimpleDateFormat("yyyy年M月d日 HH:mm",Locale.getDefault()).format(new Date(sessionTimestamp(session,System.currentTimeMillis())));
  LinearLayout actions=new LinearLayout(this);actions.setOrientation(LinearLayout.VERTICAL);PanelDialog dialog=new PanelDialog(this,session.optString("title","对话操作"),"对话时间 · "+time,actions).compact();
  String[] titles={"重命名",session.optBoolean("pinned")?"取消置顶":"置顶",session.optBoolean("archived")?"取消归档":"归档","对话设置","用量与详情","删除对话","清空排队消息","导出为 Markdown"};
  for(int i=0;i<titles.length;i++){final int action=i;TextView item=label(titles[i],16,ink,false);item.setGravity(Gravity.CENTER_VERTICAL);item.setPadding(dp(16),0,dp(16),0);UiStyle.clickable(item,card,14);LinearLayout.LayoutParams params=new LinearLayout.LayoutParams(-1,dp(48));params.bottomMargin=dp(6);actions.addView(item,params);
   item.setOnClickListener(v->{
    dialog.dismiss();
    JSONObject latest=MessageEdits.findSession(readSessions(),session.optString("id"));
    if(latest==null)return;
    if(action==0)renameSession(latest);
    else if(action==1||action==2){
     try{
      String field=action==1?"pinned":"archived";
      latest.put(field,!latest.optBoolean(field));
      SessionRepository.get(prefs).upsert(latest);
      refreshHistory();
     }catch(JSONException invalid){Toast.makeText(this,"无法更新对话。",Toast.LENGTH_SHORT).show();}
    }else if(action==3){restoreSession(latest);closeHistory();showConversationSettings();}
    else if(action==4)showSessionDetails(latest);
    else if(action==5)confirmDeleteSession(latest);
    else if(action==7)startMarkdownExport(latest.optString("id"),"");
    else {
     latest.remove("outbox");
     SessionRepository.get(prefs).upsert(latest);
     if(latest.optString("id").equals(visibleSession))updateQueueRow(latest);
     Toast.makeText(this,"已清空队列",Toast.LENGTH_SHORT).show();
    }
   });
  }dialog.action(AlertDialog.BUTTON_NEGATIVE,"关闭",null).show();
 }
 private void renameSession(JSONObject session){
  EditText input=EditorDialogs.editor(EditorDialogs.themedContext(this));input.setSingleLine(true);input.setTextSize(16);
  input.setText(session.optString("title",""));input.setSelectAllOnFocus(true);input.setMinHeight(dp(56));
  input.setBackground(UiStyle.surface(this,page,16,false));
  PanelDialog dialog=new PanelDialog(this,"重命名对话","为这段对话取一个容易找到的名字",input).compact();
  dialog.action(AlertDialog.BUTTON_NEGATIVE,"取消",null).action(AlertDialog.BUTTON_POSITIVE,"保存",null);dialog.show();
  dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v->{String title=input.getText().toString().trim();
   if(title.isEmpty()){input.setError("名称不能为空");return;}updateSession(session.optString("id"),title);dialog.dismiss();
  });
 }
 private void confirmDeleteSession(JSONObject session){
  TextView message=label("删除后无法恢复这段对话及其消息。",15,muted,false);message.setPadding(dp(8),dp(8),dp(8),dp(16));
  PanelDialog dialog=new PanelDialog(this,"删除对话？",session.optString("title",""),message).compact();
  dialog.action(AlertDialog.BUTTON_NEGATIVE,"取消",null).action(AlertDialog.BUTTON_POSITIVE,"删除",()->deleteSession(session.optString("id")));dialog.show();
 }
 private void updateSession(String id,String title){
  JSONObject session=MessageEdits.findSession(readSessions(),id);
  if(session==null)return;
  try{
   session.put("title",title).put("titleManual",true).put("titleFallback",false);
   SessionRepository.get(prefs).upsert(session);
   refreshConversationTitle();
   refreshHistory();
  }catch(JSONException invalid){Toast.makeText(this,"无法保存名称。",Toast.LENGTH_SHORT).show();}
 }
 private void deleteSession(String id){
  if(ChatGenerationService.active(id)!=null){Toast.makeText(this,"请先停止这段对话的回复",Toast.LENGTH_SHORT).show();return;}
  JSONArray old=readSessions(),updated=new JSONArray();for(int i=0;i<old.length();i++){JSONObject session=old.optJSONObject(i);if(session!=null&&!id.equals(session.optString("id")))updated.put(session);}
  try{if(updated.length()==0)updated.put(newSession());}catch(JSONException ignored){}SessionRepository.get(prefs).replaceAndClear(updated,Collections.singletonList(id));
  if(id.equals(prefs.getString("currentSessionId",""))&&updated.length()>0)restoreSession(updated.optJSONObject(updated.length()-1));refreshHistory();
 }
 private int visibleStart,visibleEnd;
 private boolean visibleLatest=true;
 private String visibleSession="",visibleBranch="";

 private static final class Viewport{
  final String branch;
  final int start,y;
  final boolean latest,following;
  Viewport(String branch,int start,int y,boolean latest,boolean following){
   this.branch=branch;this.start=start;this.y=y;this.latest=latest;this.following=following;
  }
  Bundle bundle(String id){
   Bundle data=new Bundle();
   data.putString("session",id);data.putString("branch",branch);
   data.putInt("start",start);data.putInt("y",y);data.putBoolean("latest",latest);data.putBoolean("following",following);
   return data;
  }
  static Viewport from(Bundle data){
   return new Viewport(data.getString("branch",""),data.getInt("start"),data.getInt("y"),data.getBoolean("latest"),data.getBoolean("following"));
  }
 }

 private void saveViewport(){
  if(visibleSession.isEmpty())return;
  viewports.remove(visibleSession);
  viewports.put(visibleSession,new Viewport(visibleBranch,visibleStart,conversationScroll.getScrollY(),visibleLatest,follow.following()));
  if(viewports.size()>80)viewports.remove(viewports.keySet().iterator().next());
 }

 private void restoreScroll(int y){
  int ticket=++restoreGeneration;
  conversationScroll.post(()->{if(ticket==restoreGeneration)conversationScroll.scrollTo(0,y);});
 }

 private void restoreSession(JSONObject session){
  if(messageList==null||session==null)return;
  saveViewport();
  String id=session.optString("id");
  if(conversationFind!=null&&(!id.equals(visibleSession)||!session.optString("activeBranchId").equals(visibleBranch)))conversationFind.hide();
  prefs.edit().putString("currentSessionId",id).apply();
  switchComposerDraft(id);
  generation=ChatGenerationService.active(id);
  sending=generation!=null;
  updateSendButton();
  refreshModelLabels();
  JSONArray messages=session.optJSONArray("messages");
  int tail=Math.max(0,(messages==null?0:messages.length())-40);
  Viewport viewport=viewports.get(id);
  if(viewport!=null&&!viewport.branch.equals(session.optString("activeBranchId")))viewport=null;
  ++restoreGeneration;
  follow.detach();
  renderSessionMessages(session,viewport==null||viewport.latest?tail:viewport.start);
  if(viewport==null||viewport.latest&&viewport.following)follow.resume();
  else restoreScroll(viewport.y);
  if(generation!=null)renderGeneration(generation);
  refreshConversationTitle();
 }

 private void renderSessionMessages(JSONObject session,int start){
  cacheCodeViewStates();
  clearLiveRow();
  clearMessageHighlight();
  if(messageList.getChildCount()>1)messageList.removeViews(1,messageList.getChildCount()-1);
  JSONArray messages=session.optJSONArray("messages");
  int count=messages==null?0:messages.length();
  visibleSession=session.optString("id");
  visibleBranch=session.optString("activeBranchId");
  visibleStart=Math.max(0,Math.min(start,Math.max(0,count-1)));
  visibleEnd=Math.min(count,visibleStart+40);
  visibleLatest=visibleEnd==count;
  final String sessionId=visibleSession;
  int prior=Math.max(0,visibleStart-40),next=visibleEnd;
  if(visibleStart>0)addPageButton("查看更早的消息",()->showPage(sessionId,prior));
  for(int i=visibleStart;i<visibleEnd;i++){
   JSONObject message=messages.optJSONObject(i);
   if(message!=null)renderSavedMessage(session,message);
  }
  if(!visibleLatest)addPageButton("查看后续消息",()->showPage(sessionId,next));
  updateQueueRow(session);
  updateBottomButton();
  if(codeViewStates.size()>160){
   Iterator<String> keys=codeViewStates.keySet().iterator();
   while(codeViewStates.size()>120&&keys.hasNext()){keys.next();keys.remove();}
  }
 }

 private void showPage(String sessionId,int start){
  if(!sessionId.equals(visibleSession))return;
  JSONObject session=MessageEdits.findSession(readSessions(),sessionId);
  if(session==null)return;
  follow.detach();
  renderSessionMessages(session,start);
  if(generation!=null&&!generation.finished)renderGeneration(generation);
  restoreScroll(0);
 }

 private void renderSavedMessage(JSONObject session,JSONObject message){
  boolean user=message.optBoolean("user"),error=!user&&message.optBoolean("error");
  addMessage(error?"":message.optString("text"),user,message.optString("attachment",null),message.optLong("timestamp"),message.optString("modelId",message.optString("model","")));
  LinearLayout row=(LinearLayout)messageList.getChildAt(messageList.getChildCount()-1);
  bindSavedMessage(row,session,message);
  JSONArray attachments=message.optJSONArray("attachments");
  if(user&&attachments!=null)for(int i=0;i<attachments.length();i++)appendAttachment(attachments.optJSONObject(i));
 }

 private void bindSavedMessage(LinearLayout row,JSONObject session,JSONObject message){
  String id=message.optString("id"),sessionId=session.optString("id");
  boolean user=message.optBoolean("user"),error=!user&&message.optBoolean("error");
  row.setTag("message:"+id);
  if(!user){
   String thought=message.optString("reasoningContent");
   JSONArray generatedImages=message.optJSONArray("generatedImages");
   boolean hasImages=generatedImages!=null&&generatedImages.length()>0;
   bindReasoning(row,id,thought,false,message.optBoolean("interrupted")||error,"summary".equals(message.optString("reasoningKind")),false);
   MarkdownMessageView answer=row.findViewWithTag("markdown-message");
   if(answer!=null)answer.setVisibility(error||(message.optString("text").isEmpty()&&(!thought.isEmpty()||hasImages))?View.GONE:View.VISIBLE);
   bindGeneratedImages(row,generatedImages);
  }
  bindMessageActions(row,sessionId,message);
  bindVersions(row,session,message);
  if(!user){
   String legacy=message.optString("searchResults",message.optString("searchText"));
   SearchSources sources=message.has("sources")?SearchSources.parse(message.optJSONArray("sources")):SearchSources.legacy(legacy);
   addSearchCard(row,message.optString("searchStatus",message.optString("searchNote")),sources,legacy);
   if(error)bindFailure(row,message);
   else bindCompletion(row,sessionId,message);
  }
 }

 private void bindGeneratedImages(LinearLayout row,JSONArray generatedImages){
  if(row.getChildCount()==0||!(row.getChildAt(0) instanceof LinearLayout))return;
  LinearLayout box=(LinearLayout)row.getChildAt(0);
  View existing=box.findViewWithTag("generated-images");
  if(existing!=null)box.removeView(existing);
  if(generatedImages==null||generatedImages.length()==0)return;
  LinearLayout container=new LinearLayout(this);
  container.setTag("generated-images");
  container.setOrientation(LinearLayout.VERTICAL);
  for(int i=0;i<generatedImages.length();i++){
   JSONObject record=generatedImages.optJSONObject(i);
   if(record==null)continue;
   View cardView=generatedImageUi().card(record,this::startGeneratedImageExport,this::fillComposerWithPrompt,
    rec->startActivity(MediaComposerActivity.convertVideoIntent(this,visibleSession,rec.optString("jobId"))));
   LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(-1,-2);
   lp.topMargin=dp(6);
   lp.bottomMargin=dp(6);
   container.addView(cardView,lp);
  }
  int insertAt=box.indexOfChild(box.findViewWithTag("message-metadata"));
  if(insertAt<0)insertAt=box.getChildCount();
  box.addView(container,insertAt,new LinearLayout.LayoutParams(-1,-2));
 }

 private void fillComposerWithPrompt(String promptText){
  if(composer==null||promptText==null)return;
  composer.setText(promptText);
  composer.setSelection(composer.length());
  imageToolEnabled=true;
  renderImageToolBar();
  scheduleComposerDraft();
  composer.requestFocus();
  Toast.makeText(this,"已填入输入框，可修改后重新生成",Toast.LENGTH_SHORT).show();
 }

 private void startGeneratedImageExport(JSONObject record){
  String jobId=record.optString("jobId");
  String mime=record.optString("mime","image/png");
  if(jobId.isEmpty())return;
  exportImageJobId=jobId;
  try{startActivityForResult(MediaPreview.createDocument(mime,jobId),EXPORT_GENERATED_IMAGE);}
  catch(RuntimeException unavailable){
   exportImageJobId="";
   Toast.makeText(this,"无法打开文件选择器",Toast.LENGTH_LONG).show();
  }
 }

 private void finishGeneratedImageExport(int result,@Nullable Intent data){
  String jobId=exportImageJobId;
  exportImageJobId="";
  Uri destination=data==null?null:data.getData();
  if(result!=RESULT_OK||destination==null||jobId.isEmpty())return;
  File source;
  try{source=new MediaGenerationStore(this).resultFile(jobId);}
  catch(IllegalArgumentException invalid){Toast.makeText(this,"生成图片不存在",Toast.LENGTH_LONG).show();return;}
  Context app=getApplicationContext();
  Handler main=new Handler(Looper.getMainLooper());
  MARKDOWN_EXPORTS.execute(()->{
   String outcome;
   try{MediaPreview.export(app,source,destination);outcome="图片已保存";}
   catch(Exception failure){outcome="保存失败："+ApiFailure.local(failure);}
   String message=outcome;
   main.post(()->Toast.makeText(app,message,Toast.LENGTH_LONG).show());
  });
 }

 private void removeQueueRow(){
  View queue=messageList.findViewWithTag("queue-page");
  if(queue!=null)messageList.removeView(queue);
 }

 private void updateQueueRow(JSONObject session){
  removeQueueRow();
  JSONArray queue=session.optJSONArray("outbox");
  if(queue==null||queue.length()==0)return;
  String id=session.optString("id");
  boolean active=ChatGenerationService.active(id)!=null;
  TextView button=addPageButton("有 "+queue.length()+" 条排队消息"+(active?"":" · 点击继续发送"),()->{
   String problem=ChatGenerationService.resumeQueue(this,id);
   if(!problem.isEmpty())Toast.makeText(this,problem,Toast.LENGTH_LONG).show();
  });
  button.setTag("queue-page");
  if(activeReply!=null&&activeReply.visibleRow!=null&&activeReply.visibleRow.getParent()==messageList){
   int index=messageList.indexOfChild(activeReply.visibleRow);
   messageList.removeView(button);
   messageList.addView(button,index);
  }
 }
 private TextView addPageButton(String text,Runnable action){TextView view=label(text,13,purple,false);view.setGravity(Gravity.CENTER);view.setMinHeight(dp(48));view.setOnClickListener(v->action.run());messageList.addView(view,new LinearLayout.LayoutParams(-1,-2));return view;}
 private void bindReasoning(LinearLayout row,String messageId,String text,boolean thinking,boolean interrupted,boolean summary,boolean streaming){
  ReasoningView view=row.findViewWithTag("reasoning-view");if(view==null&&(text==null||text.isEmpty()))return;
  if(view==null){if(markwon==null)markwon=MarkdownRenderer.create(this);view=new ReasoningView(this,markwon,expanded->{reasoningExpanded.put(messageId,expanded);if(reasoningExpanded.size()>160){Iterator<String> keys=reasoningExpanded.keySet().iterator();if(keys.hasNext()){keys.next();keys.remove();}}if(follow!=null)follow.detach();});((LinearLayout)row.getChildAt(0)).addView(view,0,new LinearLayout.LayoutParams(-1,-2));}
  view.bind(text,thinking,interrupted,summary,Boolean.TRUE.equals(reasoningExpanded.get(messageId)),streaming);
 }
 private void bindFailure(LinearLayout row,JSONObject message){
  LinearLayout box=(LinearLayout)row.getChildAt(0);
  MessageStatusView status=new MessageStatusView(this,R.drawable.ic_status_warning,false);
  status.setTag("reply-error");
  String summary=ApiFailure.summary(errorDetail(message));
  status.setText(summary);
  status.setContentDescription(summary+"，查看错误详情");
  status.setAction(()->showMessageDetails(message));
  int index=box.indexOfChild(box.findViewWithTag("markdown-message"));
  box.addView(status,Math.max(0,index),new LinearLayout.LayoutParams(-2,-2));
 }
 private static String errorDetail(JSONObject message){
  String detail=message.optString("finishReason");
  return detail.isEmpty()&&message.optBoolean("error")?message.optString("text"):detail;
 }
 private void bindCompletion(LinearLayout row,String sessionId,JSONObject message){
  TextView metadata=row.findViewWithTag("message-metadata");if(metadata==null)return;String state=message.optString("completionState",message.optBoolean("interrupted")?"interrupted":"complete"),note=message.optString("searchNote");
  if(row.findViewWithTag("search-heading")!=null)note="";
  boolean omitted=message.optInt("omittedMessages")>0;
  JSONObject usage=message.optJSONObject("usage");
  boolean hasUsage=usage!=null&&usage.has("input")&&usage.has("output");
  String tokenSummary="";
  if(hasUsage){
   long in=usage.optLong("input"),out=usage.optLong("output");
   tokenSummary="输入 "+TokenStats.formatCompact(in)+" · 输出 "+TokenStats.formatCompact(out)+" token";
  }
  metadata.setOnClickListener(null);
  metadata.setMinHeight(0);
  if(state.equals("complete")&&note.isEmpty()&&!omitted){
   if(tokenSummary.isEmpty()){
    metadata.setVisibility(View.GONE);
   }else{
    metadata.setVisibility(View.VISIBLE);
    metadata.setTextColor(muted);
    metadata.setText(tokenSummary);
    metadata.setOnClickListener(v->showMessageDetails(message));
   }
   return;
  }
  metadata.setVisibility(View.VISIBLE);
  String base=(state.equals("complete")?"":new GenerationResult(state,message.optString("finishReason"),usage).label())+(note.isEmpty()?"":" · "+note);
  metadata.setText(base);
  metadata.setTextColor(muted);
  if(state.equals("complete")&&omitted){
   metadata.setText("本次已省略较早的上下文"+(tokenSummary.isEmpty()?"":" · "+tokenSummary)+" · 查看详情  ›");
   metadata.setMinHeight(dp(44));
   metadata.setOnClickListener(v->showMessageDetails(message));
  }else if(state.equals("complete")&&!tokenSummary.isEmpty()){
   metadata.setText(base+" · "+tokenSummary);
   metadata.setOnClickListener(v->showMessageDetails(message));
  }
  if(state.equals("truncated")||state.equals("interrupted")||state.equals("incomplete")){
   metadata.setMinHeight(dp(44));metadata.setText(metadata.getText()+"  ›");metadata.setOnClickListener(v->continueReply(sessionId,message.optString("id")));
  }
 }
 private View highlightedMessage;

 private void openSearchResult(String id,String messageId,String query){
  JSONObject session=MessageEdits.findSession(readSessions(),id);
  if(session==null)return;
  restoreSession(session);
  closeHistory();
  if(!messageId.isEmpty())jumpToMessage(id,messageId,false);
 }

 private boolean jumpToMessage(String id,String messageId,boolean expandReasoning){
  if(!id.equals(visibleSession))return false;
  JSONObject session=MessageEdits.findSession(readSessions(),id);
  if(session==null)return false;
  JSONArray messages=session.optJSONArray("messages");
  int index=MessageEdits.indexOf(messages,messageId);
  if(index<0)return false;
  follow.detach();
  if(expandReasoning)reasoningExpanded.put(messageId,true);
  if(index<visibleStart||index>=visibleEnd){
   renderSessionMessages(session,Math.max(0,Math.min(index-3,messages.length()-40)));
  }
  if(generation!=null&&!generation.finished)renderGeneration(generation);
  View target=messageList.findViewWithTag("message:"+messageId);
  if(target==null)return false;
  if(expandReasoning&&target instanceof LinearLayout){
   JSONObject message=messages.optJSONObject(index);
   bindReasoning((LinearLayout)target,messageId,message.optString("reasoningContent"),false,
    message.optBoolean("interrupted"),"summary".equals(message.optString("reasoningKind")),false);
  }
  clearMessageHighlight();
  highlightedMessage=target;
  target.setBackground(UiStyle.surface(this,androidx.core.graphics.ColorUtils.blendARGB(page,purple,.10f),12,false));
  int ticket=++restoreGeneration;
  Runnable scroll=()->{
   if(ticket==restoreGeneration&&target.getParent()==messageList)conversationScroll.smoothScrollTo(0,target.getTop());
  };
  if(target.isLaidOut())target.post(scroll);
  else target.addOnLayoutChangeListener(new View.OnLayoutChangeListener(){
   public void onLayoutChange(View view,int l,int t,int r,int b,int ol,int ot,int or,int ob){
    view.removeOnLayoutChangeListener(this);
    scroll.run();
   }
  });
  return true;
 }

 private void clearMessageHighlight(){
  if(highlightedMessage!=null){highlightedMessage.setBackground(null);highlightedMessage=null;}
 }
 private JSONArray readSessions(){if(prefs==null)return new JSONArray();JSONArray sessions=SessionRepository.get(prefs).read();return sessions;}
 private void persistSessions(JSONArray all){try{for(int i=0;i<all.length();i++){JSONObject session=all.optJSONObject(i);if(session!=null)ConversationBranches.sync(session);}}catch(JSONException failure){throw new IllegalStateException("无法保存版本",failure);}SessionRepository.get(prefs).replace(all);}
 private void activateSession(JSONArray sessions,JSONObject session){SessionRepository.get(prefs).replace(sessions);prefs.edit().putString("currentSessionId",session.optString("id")).apply();}
 private JSONObject newSession()throws JSONException{return new JSONObject().put("id",UUID.randomUUID().toString()).put("title","新对话").put("createdAt",System.currentTimeMillis()).put("updatedAt",System.currentTimeMillis()).put("time",new SimpleDateFormat("MM-dd HH:mm",Locale.getDefault()).format(new Date())).put("messages",new JSONArray()).put("config",SessionConfig.captureForNew(prefs,MessageEdits.findSession(readSessions(),prefs.getString("currentSessionId",""))));}
 private boolean reusableEmpty(JSONObject session){JSONArray messages=session==null?null:session.optJSONArray("messages");return messages!=null&&messages.length()==0&&"新对话".equals(session.optString("title","新对话"))&&!SessionRepository.get(prefs).hasDraft(session.optString("id"))&&!session.optBoolean("titleManual",false)&&!session.optBoolean("titleAutomatic",false);}
 private JSONObject ensureCurrentSession(JSONArray sessions)throws JSONException{
  String id=prefs.getString("currentSessionId","");JSONObject empty=null;
  for(int i=0;i<sessions.length();i++){JSONObject session=sessions.optJSONObject(i);if(session==null)continue;if(id.equals(session.optString("id"))){if(session.optJSONArray("messages")==null)session.put("messages",new JSONArray());return session;}if(empty==null&&reusableEmpty(session))empty=session;}
  if(empty==null){empty=newSession();sessions.put(empty);}activateSession(sessions,empty);return empty;
 }
 /** Migrate only unnamed empty placeholders; never discard manually named or populated sessions. */
 private JSONArray collapseEmptySessions(JSONArray sessions,JSONObject current){JSONObject keep=reusableEmpty(current)?current:null;JSONArray cleaned=new JSONArray();
  if(keep==null)for(int i=0;i<sessions.length();i++){JSONObject s=sessions.optJSONObject(i);if(reusableEmpty(s)){keep=s;break;}}
  for(int i=0;i<sessions.length();i++){JSONObject s=sessions.optJSONObject(i);if(s!=null&&(!reusableEmpty(s)||s==keep))cleaned.put(s);}return cleaned;
 }
 private void initializeSessions(){initializeSessions(false);}
 private void initializeSessions(boolean coldStart){
  try{
   JSONArray all=readSessions();JSONObject current=null;ChatGenerationService.Run running=ChatGenerationService.active();
   if(running!=null&&(resumingGeneration(getIntent())||coldStart&&running.restoring))current=MessageEdits.findSession(all,running.sessionId);
   if(current==null&&coldStart){JSONObject inherited=SessionConfig.captureForNew(prefs,MessageEdits.findSession(all,prefs.getString("currentSessionId","")));for(int i=0;i<all.length();i++){JSONObject candidate=all.optJSONObject(i);if(reusableEmpty(candidate)){current=candidate;break;}}
    if(current==null){current=newSession();all.put(current);}current.put("config",inherited).put("updatedAt",System.currentTimeMillis()).put("time",new SimpleDateFormat("MM-dd HH:mm",Locale.getDefault()).format(new Date()));
   }
   if(current==null)current=ensureCurrentSession(all);
   all=collapseEmptySessions(all,current);activateSession(all,current);restoreSession(current);refreshHistory();
  }catch(JSONException error){android.util.Log.e("Sessions","Unable to initialize sessions",error);}
 }
 private void refreshConversationTitle(){
  if(conversationTitle==null||prefs==null)return;String title="新对话";
  try{JSONObject session=MessageEdits.findSession(readSessions(),prefs.getString("currentSessionId",""));if(session!=null&&!session.optString("title","").trim().isEmpty())title=session.optString("title");}catch(Exception ignored){}
  UiStyle.textIfChanged(conversationTitle,title);
 }
 private String saveCurrentMessage(String text,boolean user,String attachment){
  return saveCurrentMessage(text,user,attachment,new JSONArray(),null);
 }
 private String saveCurrentMessage(String text,boolean user,String attachment,JSONArray descriptors){
  return saveCurrentMessage(text,user,attachment,descriptors,null);
 }
 private String saveCurrentMessage(String text,boolean user,String attachment,JSONArray descriptors,ImageToolConfig imageTool){
  try{
   JSONObject session=ensureCurrentSession(readSessions());
   long time=System.currentTimeMillis();
   session.put("updatedAt",time).put("time",new SimpleDateFormat("MM-dd HH:mm",Locale.getDefault()).format(new Date(time)));
   JSONObject message=new JSONObject().put("id",UUID.randomUUID().toString()).put("text",text).put("user",user).put("timestamp",time);
   if(attachment!=null)message.put("attachment",attachment);
   if(descriptors.length()>0)message.put("attachments",descriptors);
   if(user&&imageTool!=null)message.put("imageTool",imageTool.toJson());
   session.getJSONArray("messages").put(message);
   ConversationBranches.sync(session);
   SessionRepository repository=SessionRepository.get(prefs);
   if(user)repository.upsertAfterSend(session);else repository.upsert(session);
   refreshHistory();
   if(user){
    JSONObject first=firstUserMessage(session);
    if(first!=null)requestTopicTitle(first.optString("text"),session.optString("id"));
   }
   return session.optString("id");
  }catch(JSONException|RuntimeException invalid){
   android.util.Log.e("Sessions","Unable to save sent message",invalid);
   return "";
  }
 }
 private void saveAssistantMessage(ReplyContext reply,String t,boolean error){if(reply.sessionId==null||reply.sessionId.isEmpty())return;try{JSONArray a=readSessions();for(int i=0;i<a.length();i++){JSONObject s=a.optJSONObject(i);if(s!=null&&reply.sessionId.equals(s.optString("id"))){if(!reply.branchId.equals(s.optString("activeBranchId")))return;s.put("updatedAt",System.currentTimeMillis());JSONArray messages=s.optJSONArray("messages");if(messages!=null)messages.put(new JSONObject().put("id",UUID.randomUUID().toString()).put("text",t).put("user",false).put("timestamp",reply.timestamp).put("modelId",reply.modelId).put("error",error).put("searchStatus",reply.searchStatus).put("sources",reply.sources.items));persistSessions(a);refreshHistory();return;}}}catch(Exception e){android.util.Log.e("Sessions","Unable to save assistant reply",e);}}
 private void resetConversation(){persistComposerDraft();try{JSONArray all=readSessions();JSONObject current=ensureCurrentSession(all),inherited=SessionConfig.captureForNew(prefs,current),target=reusableEmpty(current)?current:null;all=collapseEmptySessions(all,current);if(target==null)for(int i=0;i<all.length();i++){JSONObject s=all.optJSONObject(i);if(reusableEmpty(s)){target=s;break;}}if(target==null){target=newSession();all.put(target);}target.put("config",inherited).put("updatedAt",System.currentTimeMillis()).put("time",new SimpleDateFormat("MM-dd HH:mm",Locale.getDefault()).format(new Date()));activateSession(all,target);restoreSession(target);refreshHistory();}catch(JSONException e){android.util.Log.e("Sessions","Unable to activate new session",e);}}
 /** Only placeholders and our persisted provisional titles may be automatically replaced. */
 static boolean canAutomaticallyTitle(JSONObject session){return session!=null&&!session.optBoolean("titleManual",false)&&!session.optBoolean("titleAutomatic",false)&&(session.optBoolean("titleFallback",false)||session.optString("title","").trim().isEmpty()||"新对话".equals(session.optString("title")));}
 private static JSONObject firstUserMessage(JSONObject session){JSONArray messages=session.optJSONArray("messages");if(messages!=null)for(int i=0;i<messages.length();i++){JSONObject m=messages.optJSONObject(i);if(m!=null&&m.optBoolean("user"))return m;}return null;}
 static String fallbackTitle(JSONObject message){
  String text=message.optString("text","").trim();
  JSONArray attachments=message.optJSONArray("attachments");JSONObject attachment=attachments==null?null:attachments.optJSONObject(0);
  boolean hasAttachment=message.has("attachment")||attachment!=null;
  if(text.isEmpty()||(hasAttachment&&"已添加附件".equals(text))){
   String name=message.optString("attachment","").trim();
   if(name.isEmpty()&&attachment!=null)name=attachment.optString("displayName","").trim();
   text=name.isEmpty()?"附件对话":"附件："+name;
  }
  return text.substring(0,text.offsetByCodePoints(0,Math.min(20,text.codePointCount(0,text.length()))));
 }
 @Override protected void onResume(){super.onResume();ChatGenerationService.Run previous=generation;ChatGenerationService.attach(generationListener);if(previous!=null&&previous.finished&&generation==previous)renderGeneration(previous);syncVisibleSessionOnResume();if(prefs!=null){refreshModelLabels();String id=prefs.getString("currentSessionId","");JSONArray all=readSessions();for(int i=0;i<all.length();i++){JSONObject s=all.optJSONObject(i);if(s!=null&&id.equals(s.optString("id"))){JSONObject first=firstUserMessage(s);if(first!=null)requestTopicTitle(first.optString("text",""),id);break;}}}resumeAttachmentWork();}
 private void syncVisibleSessionOnResume(){
  if(prefs==null||visibleSession.isEmpty()||messageList==null)return;
  if(!visibleSession.equals(prefs.getString("currentSessionId","")))return;
  JSONObject session=MessageEdits.findSession(readSessions(),visibleSession);
  if(session==null||ChatGenerationService.active(visibleSession)!=null)return;
  JSONArray messages=session.optJSONArray("messages");
  int size=messages==null?0:messages.length();
  boolean branchChanged=!visibleBranch.equals(session.optString("activeBranchId"));
  boolean staleLive=sending||generation!=null||generationBody!=null;
  if(branchChanged||(visibleLatest&&size!=visibleEnd)||staleLive){
   generation=null;
   sending=false;
   updateSendButton();
   if(branchChanged||(visibleLatest&&size!=visibleEnd)){
    int y=conversationScroll.getScrollY();
    renderSessionMessages(session,Math.max(0,size-40));
    if(follow!=null&&follow.following())scrollBottom();else restoreScroll(y);
   }else{
    clearLiveRow();
    updateQueueRow(session);
   }
   refreshVisibleVersions(session);
   refreshConversationTitle();
   refreshHistory();
   if(conversationFind!=null)conversationFind.refresh();
  }else{
   updateQueueRow(session);
  }
 }
 private void showConversationSettings(){
  SharedPreferences config=scoped();LinearLayout body=new LinearLayout(this);body.setOrientation(LinearLayout.VERTICAL);ThemePalette palette=ThemePalette.resolve(this);
  TextView hint=label("仅应用于本对话。新对话使用设置中的默认值。",13,muted,false);hint.setPadding(0,0,0,dp(12));body.addView(hint);
  EditText prompt=EditorDialogs.editor(EditorDialogs.themedContext(this));prompt.setText(config.getString("systemPrompt",""));prompt.setHint("系统提示词");prompt.setMinLines(3);prompt.setTextSize(15);prompt.setBackground(UiStyle.surface(this,page,14,true));body.addView(prompt,new LinearLayout.LayoutParams(-1,-2));
  EditText output=EditorDialogs.editor(EditorDialogs.themedContext(this));output.setSingleLine(true);output.setText(config.getString("outputTokens",ContextBudget.DEFAULT_OUTPUT_TEXT));output.setInputType(InputType.TYPE_CLASS_NUMBER);body.addView(label("本对话输出上限 · token（按剩余上下文限制）",12,muted,false));body.addView(output,new LinearLayout.LayoutParams(-1,dp(52)));
  EditText temperature=EditorDialogs.editor(EditorDialogs.themedContext(this)),top=EditorDialogs.editor(EditorDialogs.themedContext(this));temperature.setSingleLine(true);top.setSingleLine(true);
  temperature.setText(config.getString("conversationTemperature","0.7"));top.setText(config.getString("conversationTopP","0.9"));
  boolean sampling=capabilities().sampling;temperature.setEnabled(sampling);top.setEnabled(sampling);
  for(int i=0;i<2;i++){TextView label=label(i==0?"温度 · 0–2":"Top P · 0–1",12,muted,false);label.setPadding(0,dp(14),0,dp(6));body.addView(label);EditText field=i==0?temperature:top;field.setTextSize(16);field.setBackground(UiStyle.surface(this,page,14,true));body.addView(field,new LinearLayout.LayoutParams(-1,dp(52)));}
  if(!sampling){TextView note=label("此模型不支持采样参数，本对话不会发送温度和 Top P。",13,muted,false);body.addView(note);}
  ScrollView scroll=new ScrollView(this);scroll.addView(body);PanelDialog dialog=new PanelDialog(this,"对话设置","模型和思考强度也会随对话保存",scroll).compact();dialog.action(AlertDialog.BUTTON_NEGATIVE,"取消",null).action(AlertDialog.BUTTON_POSITIVE,"保存",null).show();
  dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v->{try{int max=Integer.parseInt(output.getText().toString());int capacity=ModelCapabilities.positive(ModelCapabilities.find(activeProvider(),model),"contextLength",ContextBudget.DEFAULT_CONTEXT);if(max<=0||capacity<512){output.setError("请输入正整数；上下文容量至少 512，实际输出按剩余窗口分配");return;}if(sampling){ModelStore.range(temperature.getText().toString(),2);ModelStore.range(top.getText().toString(),1);}config.edit().putString("outputTokens",output.getText().toString()).putString("systemPrompt",prompt.getText().toString()).putString("conversationTemperature",temperature.getText().toString()).putString("conversationTopP",top.getText().toString()).apply();dialog.dismiss();}catch(Exception invalid){temperature.setError("请检查温度和 Top P 的范围");}});
 }
 private String usageText(JSONObject message){
  JSONObject usage=message.optJSONObject("usage");StringBuilder text=new StringBuilder();
  if(usage!=null&&usage.has("input")&&usage.has("output")){
   long in=usage.optLong("input"),out=usage.optLong("output");
   text.append("服务端用量：输入 ").append(TokenStats.formatExact(in)).append(" / 输出 ").append(TokenStats.formatExact(out)).append(" / 总计 ").append(TokenStats.formatExact(in+out)).append(" token");
   if(usage.has("cached"))text.append("\n其中缓存读取 ").append(TokenStats.formatExact(usage.optLong("cached")));
   if(usage.has("cacheWrite"))text.append("\n其中缓存写入 ").append(TokenStats.formatExact(usage.optLong("cacheWrite")));
   if(usage.has("reasoning"))text.append("\n其中思考 ").append(TokenStats.formatExact(usage.optLong("reasoning")));
   JSONObject prices=message.optJSONObject("pricing");if(prices!=null)try{String inP=prices.optString("inputPrice"),outP=prices.optString("outputPrice");if(!inP.isEmpty()&&!outP.isEmpty()){double cost=(in*Double.parseDouble(inP)+out*Double.parseDouble(outP))/1000000d;text.append("\n按配置单价估算：").append(String.format(Locale.ROOT,"%.6f",cost)).append(" ").append(prices.optString("currency","USD")).append("\n未计工具费用、缓存折扣等，以供应商账单为准。");}}catch(Exception ignored){}
  }else{
   text.append("供应商未返回完整用量");
   long estOut=TokenStats.estimateMessageOutputTokens(message.optString("text",""),message.optString("reasoningContent",""));
   if(estOut>0)text.append("\n本次输出估算：").append(TokenStats.formatExact(estOut)).append(" token（非精确分词）");
  }
  if(message.has("estimatedInputTokens"))text.append("\n发送上下文估算：").append(TokenStats.formatExact(message.optInt("estimatedInputTokens"))).append(" token（非精确分词）");
  if(message.optInt("omittedMessages")>0)text.append("\n本次省略较早的 ").append(message.optInt("omittedMessages")).append(" 条消息，原历史仍保留。");return text.toString();
 }
 private void showMessageDetails(JSONObject message){
  String time=new SimpleDateFormat("yyyy-MM-dd HH:mm:ss",Locale.getDefault()).format(new Date(message.optLong("timestamp")));
  boolean error=message.optBoolean("error");
  String state=message.optString("completionState",error?"error":message.optBoolean("interrupted")?"interrupted":"complete");
  String detail=errorDetail(message);
  TextView details=label("时间："+time+(message.optBoolean("user")?"":"\n模型："+message.optString("modelName",message.optString("modelId"))+"\n状态："+new GenerationResult(state,detail,message.optJSONObject("usage")).label()+"\n\n"+usageText(message)+((error||message.optBoolean("interrupted"))&&!detail.isEmpty()?"\n\n错误 / 中断详情：\n"+detail:"")),14,ink,false);
  details.setText(details.getText()+BuiltinTools.details(message.optJSONArray("toolEvents")));
  details.setTextIsSelectable(true);
  details.setPadding(dp(8),dp(8),dp(8),dp(16));
  ScrollView scroll=new ScrollView(this);
  scroll.addView(details);
  PanelDialog dialog=new PanelDialog(this,"消息详情","",scroll).compact().action(AlertDialog.BUTTON_POSITIVE,"完成",null);
  boolean legacyToolError=!message.has("retryWithoutHostedTools")&&ApiFailure.isToolError(detail)&&detail.contains("协议：responses");
  if(error&&(message.optBoolean("retryWithoutHostedTools")||legacyToolError)&&ChatApiClient.RESPONSES.equals(protocol())&&
    message.optString("modelId").equals(model)&&SearchOptions.capture(scoped(),protocol()).hasTools()){
   String sessionId=prefs.getString("currentSessionId","");
   dialog.action(AlertDialog.BUTTON_NEUTRAL,"跳过内置工具重试",()->applyMessageEdit(sessionId,message.optString("id"),null,true,true));
  }
  dialog.show();
 }
 private void showSessionDetails(JSONObject session){
  JSONArray messages=session.optJSONArray("messages");
  TokenStats.Summary sum=TokenStats.aggregateSession(session);
  StringBuilder info=new StringBuilder();
  info.append("共 ").append(messages==null?0:messages.length()).append(" 条消息 · ").append(sum.calls).append(" 次助手回复")
   .append("\n精确统计：").append(sum.measuredCalls).append(" 次 · 本地估算：").append(sum.estimatedCalls).append(" 次")
   .append("\n\n累计总计：").append(TokenStats.formatExact(sum.total)).append(" token")
   .append("\n输入累计：").append(TokenStats.formatExact(sum.input)).append(" token")
   .append("\n输出累计：").append(TokenStats.formatExact(sum.output)).append(" token");
  if(sum.cached>0)info.append("\n缓存读取：").append(TokenStats.formatExact(sum.cached)).append(" token（命中率 ").append(String.format(Locale.ROOT,"%.0f%%",sum.cacheHitRate())).append("）");
  if(sum.reasoning>0)info.append("\n思考链累计：").append(TokenStats.formatExact(sum.reasoning)).append(" token");
  if(!sum.costs.isEmpty())info.append("\n估算费用：").append(TokenStats.formatCosts(sum.costs));
  info.append("\n\n优先采用服务端返回的精确用量；未返回用量的回复按本地规则估算，费用仅供参考。");
  TextView text=label(info.toString(),14,ink,false);
  String sid=session.optString("id","");
  new PanelDialog(this,"对话用量",session.optString("title"),text).compact()
   .action(AlertDialog.BUTTON_NEUTRAL,"全部统计与计算器",()->startActivity(TokenStatsActivity.intent(this,sid,TokenStatsActivity.TAB_STATS)))
   .action(AlertDialog.BUTTON_POSITIVE,"完成",null).show();
 }
 private void showHistoryManagement(){
  String[] options={showingArchived?"查看普通对话":"查看归档对话","批量归档","批量删除","导出完整备份","导入备份"};
  ChoiceDialogs.single(this,"历史管理",options,-1,which->{if(which==0){showingArchived=!showingArchived;historyBrowser.filter(historySearch.getText().toString(),showingArchived);}else if(which==1||which==2)bulkSessions(which==2);else if(which==3){Intent intent=new Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("application/zip").putExtra(Intent.EXTRA_TITLE,"Aera-"+new SimpleDateFormat("yyyyMMdd-HHmm",Locale.ROOT).format(new Date())+".zip");startActivityForResult(intent,81);}else {Intent intent=new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("application/zip");startActivityForResult(intent,82);}});
 }
 private void bulkSessions(boolean delete){
  JSONArray all=readSessions();List<String> ids=new ArrayList<>(),titles=new ArrayList<>();for(int i=0;i<all.length();i++){JSONObject session=all.optJSONObject(i);if(session!=null&&session.optBoolean("archived")==showingArchived&&ChatGenerationService.active(session.optString("id"))==null){ids.add(session.optString("id"));titles.add(session.optString("title","新对话"));}}
  if(ids.isEmpty()){Toast.makeText(this,"没有可管理的对话（生成中的对话暂不参与）",Toast.LENGTH_SHORT).show();return;}
  ChoiceDialogs.multiple(this,delete?"选择要删除的对话":"选择要归档的对话",titles.toArray(new String[0]),new boolean[ids.size()],checked->{
   Set<String> chosen=new HashSet<>();for(int i=0;i<checked.length;i++)if(checked[i])chosen.add(ids.get(i));if(chosen.isEmpty())return;
   TextView hint=label((delete?"将永久删除":"将归档")+" "+chosen.size()+" 段对话。",15,ink,false);new PanelDialog(this,delete?"确认批量删除":"确认批量归档","",hint).compact().action(AlertDialog.BUTTON_NEGATIVE,"取消",null).action(AlertDialog.BUTTON_POSITIVE,"确认",()->{
    JSONArray next=new JSONArray(),latest=readSessions();
    Set<String> removed=new HashSet<>();
    for(int i=0;i<latest.length();i++){
     JSONObject session=latest.optJSONObject(i);
     if(session==null)continue;
     String id=session.optString("id");
     boolean selected=chosen.contains(id)&&ChatGenerationService.active(id)==null;
     if(selected&&delete){removed.add(id);continue;}
     if(selected)try{session.put("archived",true);}catch(JSONException invalid){android.util.Log.w("Sessions","Unable to archive "+id,invalid);}
     next.put(session);
    }
    try{if(next.length()==0)next.put(newSession());}catch(JSONException ignored){}SessionRepository.get(prefs).replaceAndClear(next,removed);if(MessageEdits.findSession(next,prefs.getString("currentSessionId",""))==null)restoreSession(next.optJSONObject(0));refreshHistory();
   }).show();
  });
 }
 private static final class MarkdownTarget {
  final String sessionId,branchId,messageId;
  final JSONObject snapshot;
  MarkdownTarget(String sessionId,String branchId,String messageId,JSONObject snapshot){
   this.sessionId=sessionId;this.branchId=branchId;this.messageId=messageId;this.snapshot=snapshot;
  }
  Bundle bundle(){
   Bundle value=new Bundle();
   value.putString("session",sessionId);
   value.putString("branch",branchId);
   value.putString("message",messageId);
   return value;
  }
  static MarkdownTarget restore(Bundle value){
   return new MarkdownTarget(value.getString("session",""),value.getString("branch",""),value.getString("message",""),null);
  }
 }

 private void startMarkdownExport(String sessionId,String messageId){
  JSONObject session=SessionRepository.get(prefs).snapshot(sessionId);
  JSONArray messages=session==null?null:session.optJSONArray("messages");
  if(messages==null||messages.length()==0||!messageId.isEmpty()&&MessageEdits.indexOf(messages,messageId)<0){
   Toast.makeText(this,"没有可导出的消息。",Toast.LENGTH_SHORT).show();
   return;
  }
  markdownTarget=new MarkdownTarget(sessionId,session.optString("activeBranchId"),messageId,session);
  String title=session.optString("title","Aera 对话");
  if(!messageId.isEmpty())title+=" - 单条消息";
  Intent create=new Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
   .setType("text/markdown").putExtra(Intent.EXTRA_TITLE,ConversationMarkdown.fileName(title));
  try{startActivityForResult(create,EXPORT_MARKDOWN);}
  catch(ActivityNotFoundException unavailable){
   markdownTarget=null;
   Toast.makeText(this,"设备没有可用的文件保存器。",Toast.LENGTH_SHORT).show();
  }
 }

 private void finishMarkdownExport(int result,@Nullable Intent data){
  MarkdownTarget target=markdownTarget;
  markdownTarget=null;
  if(result!=RESULT_OK||data==null||data.getData()==null||target==null)return;
  Uri destination=data.getData();
  JSONObject snapshot=target.snapshot==null?SessionRepository.get(prefs).snapshot(target.sessionId):target.snapshot;
  Context app=getApplicationContext();
  Handler main=new Handler(Looper.getMainLooper());
  MARKDOWN_EXPORTS.execute(()->{
   String outcome;
   try(OutputStream output=app.getContentResolver().openOutputStream(destination,"wt")){
    if(output==null)throw new IOException("无法打开选定的文件。");
    Writer writer=new BufferedWriter(new OutputStreamWriter(output,StandardCharsets.UTF_8));
    ConversationMarkdown.write(writer,snapshot,target.branchId,target.messageId);
    writer.flush();
    outcome="Markdown 文件已保存。";
   }catch(IOException|RuntimeException failure){outcome="Markdown 导出失败："+ApiFailure.local(failure);}
   String status=outcome;
   main.post(()->Toast.makeText(app,status,Toast.LENGTH_LONG).show());
  });
 }

 private void handleBackupResult(int request,int result,Intent data){
  if(result!=RESULT_OK||data==null||data.getData()==null)return;Uri uri=data.getData();List<JSONObject> snapshot=request==81?SessionRepository.get(prefs).snapshots():Collections.emptyList();Toast.makeText(this,request==81?"正在导出对话和附件…":"正在读取备份…",Toast.LENGTH_SHORT).show();
  attachmentWorker.execute(()->{try{if(request==81){int missing=ConversationBackup.exportTo(this,uri,snapshot);runOnUiThread(()->{if(!isDestroyed())Toast.makeText(this,missing==0?"备份已导出，不包含 API Key；请妥善保管对话内容":"备份已导出；有 "+missing+" 项附件原文件不可用，已保留可用的发送快照",Toast.LENGTH_LONG).show();});}
   else {JSONArray imported=ConversationBackup.importFrom(this,uri);runOnUiThread(()->{if(isDestroyed())return;TextView hint=label("读取到 "+imported.length()+" 段对话及备份中的附件。将作为独立对话添加，已有对话会保留。供应商凭据需要在本机配置。",15,ink,false);new PanelDialog(this,"导入备份","",hint).compact().action(AlertDialog.BUTTON_NEGATIVE,"取消",()->attachmentWorker.execute(()->ConversationBackup.discard(this,imported))).action(AlertDialog.BUTTON_POSITIVE,"导入",()->{JSONArray all=readSessions();for(int i=0;i<imported.length();i++)all.put(imported.optJSONObject(i));SessionRepository.get(prefs).replace(all);refreshHistory();Toast.makeText(this,"已导入 "+imported.length()+" 段对话",Toast.LENGTH_SHORT).show();}).show();});}
  }catch(Exception failure){runOnUiThread(()->{if(!isDestroyed())Toast.makeText(this,"备份操作失败："+failure.getMessage(),Toast.LENGTH_LONG).show();});}});
 }
 private TextView iconButton(String t){TextView v=label(t,24,ink,false);v.setGravity(Gravity.CENTER);return v;}private TextView label(String t,float z,int c,boolean b){TextView v=new TextView(this);v.setText(t);v.setTextSize(z);v.setTextColor(c);v.setTypeface(Typeface.DEFAULT,b?Typeface.BOLD:Typeface.NORMAL);return v;}private GradientDrawable roundDrawable(int c,int r){GradientDrawable d=new GradientDrawable();d.setColor(c);d.setCornerRadius(dp(r));return d;}private int dp(int n){return(int)(n*getResources().getDisplayMetrics().density+.5f);}private void hideKeyboard(){((InputMethodManager)getSystemService(Context.INPUT_METHOD_SERVICE)).hideSoftInputFromWindow(composer.getWindowToken(),0);}
}
