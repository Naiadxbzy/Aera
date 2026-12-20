package com.changyu.ochat;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Bundle;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.graphics.ColorUtils;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** Token usage statistics dashboard and interactive local token/cost calculator. */
public class TokenStatsActivity extends AppCompatActivity {
 static final String EXTRA_SESSION_ID="sessionId";
 static final String EXTRA_TAB="tab";
 static final int TAB_STATS=0, TAB_CALC=1;

 private SharedPreferences prefs;
 private ThemePalette palette;
 private String sessionId="";
 private int activeTab=TAB_STATS;
 private TokenStats.Period period=TokenStats.Period.ALL;
 private List<TokenStats.Record> records=new ArrayList<>();
 private List<ModelOption> modelOptions=new ArrayList<>();
 private int selectedModelIndex=0;

 private LinearLayout tabBar,contentContainer;
 private EditText calcInput,customInPrice,customOutPrice;
 private TextView calcResultTitle,calcResultDetail,calcWindowText,calcCostText,modelPickerLabel;
 private View calcWindowFill;
 private String calcDraftText="";

 private static final class ModelOption {
  final String label,modelId,currency;
  final int contextLength;
  final double inputPrice,outputPrice;
  ModelOption(String label,String modelId,int contextLength,double inputPrice,double outputPrice,String currency){
   this.label=label;this.modelId=modelId;this.contextLength=contextLength;
   this.inputPrice=inputPrice;this.outputPrice=outputPrice;this.currency=currency;
  }
 }

 static Intent intent(Context context,String sessionId,int tab){
  Intent i=new Intent(context,TokenStatsActivity.class);
  if(sessionId!=null&&!sessionId.isEmpty())i.putExtra(EXTRA_SESSION_ID,sessionId);
  i.putExtra(EXTRA_TAB,tab);
  return i;
 }

 @Override protected void onCreate(Bundle state){
  ThemePalette.applyActivityTheme(this);
  super.onCreate(state);
  palette=ThemePalette.resolve(this);
  getWindow().setStatusBarColor(palette.page);
  getWindow().setNavigationBarColor(palette.page);
  getWindow().getDecorView().setSystemUiVisibility(palette.dark?0:View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR);
  prefs=getSharedPreferences("chat",MODE_PRIVATE);
  sessionId=getIntent()==null?"":getIntent().getStringExtra(EXTRA_SESSION_ID);
  if(sessionId==null)sessionId="";
  activeTab=getIntent()==null?TAB_STATS:getIntent().getIntExtra(EXTRA_TAB,TAB_STATS);
  loadData();
  setContentView(buildRoot());
  renderContent();
 }

 private void loadData(){
  records=TokenStatsStore.load(this,prefs);
  modelOptions=readModelOptions();
  if(selectedModelIndex>=modelOptions.size())selectedModelIndex=0;
 }

 private List<ModelOption> readModelOptions(){
  List<ModelOption> list=new ArrayList<>();
  String activeModelId=prefs.getString("model","");
  int activeIdx=-1;
  JSONArray providers=ModelStore.read(prefs);
  for(int i=0;i<providers.length();i++){
   JSONObject provider=providers.optJSONObject(i);
   if(provider==null)continue;
   String pName=provider.optString("name","");
   JSONArray models=provider.optJSONArray("models");
   for(int j=0;models!=null&&j<models.length();j++){
    JSONObject m=models.optJSONObject(j);
    if(m==null)continue;
    String id=m.optString("id","");
    if(id.isEmpty())continue;
    String name=m.optString("displayName",id);
    int ctx=ModelCapabilities.positive(m,"contextLength",ContextBudget.DEFAULT_CONTEXT);
    double inPrice=TokenStats.parsePrice(m,"inputPrice");
    double outPrice=TokenStats.parsePrice(m,"outputPrice");
    String currency=m.optString("currency","USD");
    String label=pName.isEmpty()?name:(name+" · "+pName);
    if(id.equals(activeModelId)&&activeIdx<0)activeIdx=list.size();
    list.add(new ModelOption(label,id,ctx,inPrice,outPrice,currency));
   }
  }
  if(list.isEmpty()){
   list.add(new ModelOption("通用估算（128K 上下文）","",128000,-1d,-1d,"USD"));
  }else if(activeIdx>=0){
   selectedModelIndex=activeIdx;
  }
  return list;
 }

 private View buildRoot(){
  LinearLayout root=new LinearLayout(this);
  root.setOrientation(LinearLayout.VERTICAL);
  root.setBackgroundColor(palette.page);

  LinearLayout bar=new LinearLayout(this);
  bar.setGravity(Gravity.CENTER_VERTICAL);
  bar.setPadding(dp(12),dp(10),dp(12),dp(8));
  TextView back=UiStyle.text(this,"‹",32,palette.ink,false);
  back.setGravity(Gravity.CENTER);
  back.setContentDescription("返回");
  back.setOnClickListener(v->finish());
  bar.addView(back,new LinearLayout.LayoutParams(dp(44),dp(44)));
  bar.addView(UiStyle.text(this,"Token 统计与计算",20,palette.ink,true),new LinearLayout.LayoutParams(0,-2,1));
  TextView more=UiStyle.text(this,"⋮",24,palette.ink,false);
  more.setGravity(Gravity.CENTER);
  more.setContentDescription("统计操作");
  more.setOnClickListener(v->showMoreActions());
  bar.addView(more,new LinearLayout.LayoutParams(dp(44),dp(44)));
  root.addView(bar,new LinearLayout.LayoutParams(-1,dp(ScreenInsets.TOP_BAR_DP)));

  tabBar=new LinearLayout(this);
  tabBar.setOrientation(LinearLayout.HORIZONTAL);
  tabBar.setPadding(dp(18),dp(4),dp(18),dp(10));
  root.addView(tabBar,new LinearLayout.LayoutParams(-1,-2));

  ScrollView scroll=new ScrollView(this);
  contentContainer=new LinearLayout(this);
  contentContainer.setOrientation(LinearLayout.VERTICAL);
  contentContainer.setPadding(dp(18),dp(6),dp(18),dp(32));
  scroll.addView(contentContainer,new ScrollView.LayoutParams(-1,-2));
  root.addView(scroll,new LinearLayout.LayoutParams(-1,0,1));
  ScreenInsets.apply(this,root);
  return root;
 }

 private void renderTabs(){
  tabBar.removeAllViews();
  String[] labels={"用量统计","Token 计算器"};
  for(int i=0;i<labels.length;i++){
   final int tab=i;
   boolean selected=activeTab==tab;
   TextView chip=UiStyle.text(this,labels[i],14,selected?palette.onPrimary:palette.ink,selected);
   chip.setGravity(Gravity.CENTER);
   chip.setPadding(dp(16),dp(10),dp(16),dp(10));
   UiStyle.clickable(chip,selected?palette.primary:palette.surface,18,!selected);
   chip.setOnClickListener(v->{
    if(activeTab!=tab){
     if(calcInput!=null)calcDraftText=calcInput.getText().toString();
     activeTab=tab;
     renderContent();
    }
   });
   LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(0,-2,1);
   if(i>0)lp.leftMargin=dp(10);
   tabBar.addView(chip,lp);
  }
 }

 private void renderContent(){
  renderTabs();
  contentContainer.removeAllViews();
  if(activeTab==TAB_STATS)buildStatsView();
  else buildCalculatorView();
 }

 private void buildStatsView(){
  // Period chips
  LinearLayout periods=new LinearLayout(this);
  periods.setOrientation(LinearLayout.HORIZONTAL);
  TokenStats.Period[] allPeriods=TokenStats.Period.values();
  for(int i=0;i<allPeriods.length;i++){
   final TokenStats.Period p=allPeriods[i];
   boolean selected=period==p;
   TextView chip=UiStyle.text(this,p.label,13,selected?palette.primary:palette.muted,selected);
   chip.setGravity(Gravity.CENTER);
   chip.setPadding(dp(10),dp(8),dp(10),dp(8));
   int bg=selected?ColorUtils.blendARGB(palette.surface,palette.primary,palette.dark?.22f:.12f):palette.surface;
   UiStyle.clickable(chip,bg,14,!selected);
   chip.setOnClickListener(v->{
    if(period!=p){period=p;renderContent();}
   });
   LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(0,-2,1);
   if(i>0)lp.leftMargin=dp(8);
   periods.addView(chip,lp);
  }
  LinearLayout.LayoutParams periodsLp=new LinearLayout.LayoutParams(-1,-2);
  periodsLp.bottomMargin=dp(14);
  contentContainer.addView(periods,periodsLp);

  TokenStats.Summary summary=TokenStats.aggregate(records,period,System.currentTimeMillis());

  // Hero card
  LinearLayout hero=card();
  hero.addView(UiStyle.text(this,period.label+"累计 Token",13,palette.muted,false));
  TextView totalBig=UiStyle.text(this,TokenStats.formatCompact(summary.total),34,palette.primary,true);
  totalBig.setPadding(0,dp(4),0,dp(2));
  hero.addView(totalBig);
  hero.addView(UiStyle.text(this,"精确计数："+TokenStats.formatExact(summary.total)+" token",12,palette.muted,false));

  // 2x2 grid
  LinearLayout row1=new LinearLayout(this);row1.setOrientation(LinearLayout.HORIZONTAL);
  row1.setPadding(0,dp(14),0,0);
  row1.addView(metricTile("输入 Token",TokenStats.formatCompact(summary.input),
   summary.cached>0?"缓存命中 "+String.format(Locale.ROOT,"%.0f%%",summary.cacheHitRate()):TokenStats.formatExact(summary.input)),
   weightLp(0,dp(6)));
  row1.addView(metricTile("输出 Token",TokenStats.formatCompact(summary.output),
   summary.reasoning>0?"含思考 "+TokenStats.formatCompact(summary.reasoning):TokenStats.formatExact(summary.output)),
   weightLp(dp(6),0));
  hero.addView(row1,new LinearLayout.LayoutParams(-1,-2));

  LinearLayout row2=new LinearLayout(this);row2.setOrientation(LinearLayout.HORIZONTAL);
  row2.setPadding(0,dp(10),0,0);
  row2.addView(metricTile("回复次数",summary.calls+" 次",
   "精确 "+summary.measuredCalls+" · 估算 "+summary.estimatedCalls),
   weightLp(0,dp(6)));
  row2.addView(metricTile("预估费用",TokenStats.formatCosts(summary.costs),
   summary.costs.isEmpty()?"可在模型详情填写单价":"仅供参考，以账单为准"),
   weightLp(dp(6),0));
  hero.addView(row2,new LinearLayout.LayoutParams(-1,-2));

  if(summary.cached>0||summary.cacheWrite>0||summary.reasoning>0){
   StringBuilder extra=new StringBuilder();
   if(summary.cached>0)extra.append("缓存读取 ").append(TokenStats.formatExact(summary.cached));
   if(summary.cacheWrite>0){
    if(extra.length()>0)extra.append(" · ");
    extra.append("缓存写入 ").append(TokenStats.formatExact(summary.cacheWrite));
   }
   if(summary.reasoning>0){
    if(extra.length()>0)extra.append(" · ");
    extra.append("思考链 ").append(TokenStats.formatExact(summary.reasoning));
   }
   TextView extraView=UiStyle.text(this,extra.toString(),12,palette.muted,false);
   extraView.setPadding(0,dp(12),0,0);
   hero.addView(extraView);
  }
  addCardView(hero);

  // Current session breakdown if opened from a conversation
  if(!sessionId.isEmpty()){
   JSONObject currentSession=SessionRepository.get(prefs).snapshot(sessionId);
   if(currentSession!=null){
    TokenStats.Summary cur=TokenStats.aggregateSession(currentSession);
    LinearLayout curCard=card();
    curCard.addView(UiStyle.text(this,"当前对话用量",14,palette.ink,true));
    String title=currentSession.optString("title","新对话");
    TextView sub=UiStyle.text(this,title+" · "+cur.calls+" 次回复",12,palette.muted,false);
    sub.setPadding(0,dp(2),0,dp(8));
    curCard.addView(sub);
    curCard.addView(UiStyle.text(this,
     "总计 "+TokenStats.formatExact(cur.total)+" token（输入 "+TokenStats.formatExact(cur.input)+" / 输出 "+TokenStats.formatExact(cur.output)+"）"
      +(cur.cached>0?"\n缓存读取："+TokenStats.formatExact(cur.cached):"")
      +(cur.reasoning>0?"\n思考链："+TokenStats.formatExact(cur.reasoning):"")
      +(cur.costs.isEmpty()?"":"\n估算费用："+TokenStats.formatCosts(cur.costs)),
     13,palette.ink,false));
    TextView calcBtn=UiStyle.text(this,"在计算器中测算此对话上下文  ›",13,palette.primary,true);
    calcBtn.setPadding(0,dp(10),0,0);
    calcBtn.setOnClickListener(v->{
     calcDraftText=TokenStats.sessionContextText(currentSession);
     activeTab=TAB_CALC;
     renderContent();
    });
    curCard.addView(calcBtn);
    addCardView(curCard);
   }
  }

  if(summary.calls==0){
   LinearLayout empty=card();
   empty.addView(UiStyle.text(this,"当前时间范围内暂无用量记录",15,palette.ink,true));
   TextView hint=UiStyle.text(this,"开始对话后会自动记录每次回复的输入、输出、缓存与思考 Token，也可使用右上角菜单从现有对话重新同步，或切换到「Token 计算器」估算任意文本。",13,palette.muted,false);
   hint.setPadding(0,dp(6),0,dp(10));
   empty.addView(hint);
   TextView goCalc=UiStyle.text(this,"前往 Token 计算器  ›",14,palette.primary,true);
   goCalc.setOnClickListener(v->{activeTab=TAB_CALC;renderContent();});
   empty.addView(goCalc);
   addCardView(empty);
  }else{
   // 7-day trend
   long maxDay=0L;
   for(TokenStats.DaySummary d:summary.daily)if(d.total>maxDay)maxDay=d.total;
   if(maxDay>0L){
    LinearLayout trend=card();
    trend.addView(UiStyle.text(this,"近 7 天趋势",14,palette.ink,true));
    for(TokenStats.DaySummary d:summary.daily){
     LinearLayout line=new LinearLayout(this);
     line.setOrientation(LinearLayout.HORIZONTAL);
     line.setGravity(Gravity.CENTER_VERTICAL);
     line.setPadding(0,dp(8),0,0);
     TextView date=UiStyle.text(this,d.label,12,palette.muted,false);
     line.addView(date,new LinearLayout.LayoutParams(dp(46),-2));

     LinearLayout track=new LinearLayout(this);
     track.setBackground(UiStyle.surface(this,ColorUtils.blendARGB(palette.page,palette.ink,palette.dark?.14f:.07f),6,false));
     float ratio=maxDay>0L?(float)d.total/maxDay:0f;
     View fill=new View(this);
     fill.setBackground(UiStyle.surface(this,palette.primary,6,false));
     if(ratio>0f){
      track.addView(fill,new LinearLayout.LayoutParams(0,-1,Math.max(0.03f,ratio)));
      if(ratio<1f)track.addView(new View(this),new LinearLayout.LayoutParams(0,-1,Math.max(0f,1f-Math.max(0.03f,ratio))));
     }
     LinearLayout.LayoutParams trackLp=new LinearLayout.LayoutParams(0,dp(10),1);
     trackLp.setMargins(dp(8),0,dp(10),0);
     line.addView(track,trackLp);

     TextView val=UiStyle.text(this,d.total>0?TokenStats.formatCompact(d.total)+" ("+d.calls+")":"0",12,palette.ink,false);
     val.setGravity(Gravity.END);
     line.addView(val,new LinearLayout.LayoutParams(dp(74),-2));
     trend.addView(line,new LinearLayout.LayoutParams(-1,-2));
    }
    addCardView(trend);
   }

   // Per-model breakdown
   TextView sectionTitle=UiStyle.text(this,"按模型统计（"+summary.byModel.size()+"）",13,palette.muted,true);
   sectionTitle.setPadding(dp(4),dp(6),0,dp(8));
   contentContainer.addView(sectionTitle);

   long maxModel=summary.byModel.isEmpty()?0L:summary.byModel.get(0).total;
   for(TokenStats.ModelSummary ms:summary.byModel){
    LinearLayout mCard=card();
    LinearLayout header=new LinearLayout(this);
    header.setOrientation(LinearLayout.HORIZONTAL);
    header.setGravity(Gravity.CENTER_VERTICAL);
    header.addView(UiStyle.text(this,ms.modelName,15,palette.ink,true),new LinearLayout.LayoutParams(0,-2,1));
    header.addView(UiStyle.text(this,TokenStats.formatCompact(ms.total)+" token",14,palette.primary,true));
    mCard.addView(header,new LinearLayout.LayoutParams(-1,-2));

    // Share bar
    LinearLayout track=new LinearLayout(this);
    track.setBackground(UiStyle.surface(this,ColorUtils.blendARGB(palette.page,palette.ink,palette.dark?.14f:.07f),5,false));
    float share=maxModel>0L?(float)ms.total/maxModel:0f;
    if(share>0f){
     View fill=new View(this);
     fill.setBackground(UiStyle.surface(this,palette.primary,5,false));
     track.addView(fill,new LinearLayout.LayoutParams(0,-1,Math.max(0.03f,share)));
     if(share<1f)track.addView(new View(this),new LinearLayout.LayoutParams(0,-1,Math.max(0f,1f-Math.max(0.03f,share))));
    }
    LinearLayout.LayoutParams tLp=new LinearLayout.LayoutParams(-1,dp(6));
    tLp.setMargins(0,dp(8),0,dp(8));
    mCard.addView(track,tLp);

    StringBuilder details=new StringBuilder();
    details.append("输入 ").append(TokenStats.formatExact(ms.input))
     .append(" · 输出 ").append(TokenStats.formatExact(ms.output))
     .append(" · ").append(ms.calls).append(" 次");
    if(ms.cached>0)details.append("\n缓存读取 ").append(TokenStats.formatExact(ms.cached));
    if(ms.reasoning>0)details.append(ms.cached>0?" · 思考链 ":"\n思考链 ").append(TokenStats.formatExact(ms.reasoning));
    if(!ms.costs.isEmpty())details.append("\n估算费用：").append(TokenStats.formatCosts(ms.costs));
    mCard.addView(UiStyle.text(this,details.toString(),12,palette.muted,false));
    addCardView(mCard);
   }
  }

  TextView note=UiStyle.text(this,"说明：优先统计服务端返回的精确 Token 用量；当服务端未返回 usage 时自动使用本地规则估算补全，并在「回复次数」中区分精确与估算。删除对话不会清除累计统计。",12,palette.muted,false);
  note.setPadding(dp(4),dp(6),dp(4),dp(8));
  contentContainer.addView(note);
 }

 private void buildCalculatorView(){
  ModelOption currentModel=modelOptions.get(selectedModelIndex);

  // Model selector card
  LinearLayout modelCard=card();
  modelCard.addView(UiStyle.text(this,"参考模型与上下文窗口",13,palette.muted,true));
  modelPickerLabel=UiStyle.text(this,"",15,palette.ink,true);
  modelPickerLabel.setPadding(dp(14),dp(12),dp(14),dp(12));
  UiStyle.clickable(modelPickerLabel,palette.page,14,true);
  modelPickerLabel.setOnClickListener(v->pickModel());
  LinearLayout.LayoutParams pickerLp=new LinearLayout.LayoutParams(-1,-2);
  pickerLp.topMargin=dp(8);
  modelCard.addView(modelPickerLabel,pickerLp);

  // Optional custom price inputs (per 1M tokens)
  LinearLayout priceRow=new LinearLayout(this);
  priceRow.setOrientation(LinearLayout.HORIZONTAL);
  priceRow.setPadding(0,dp(10),0,0);
  customInPrice=numberInput("输入单价 / 1M");
  customOutPrice=numberInput("输出单价 / 1M");
  if(currentModel.inputPrice>=0d)customInPrice.setText(trimTrailingZero(currentModel.inputPrice));
  if(currentModel.outputPrice>=0d)customOutPrice.setText(trimTrailingZero(currentModel.outputPrice));
  TextWatcher priceWatcher=new SimpleWatcher(this::updateCalculator);
  customInPrice.addTextChangedListener(priceWatcher);
  customOutPrice.addTextChangedListener(priceWatcher);
  priceRow.addView(customInPrice,weightLp(0,dp(6)));
  priceRow.addView(customOutPrice,weightLp(dp(6),0));
  modelCard.addView(priceRow,new LinearLayout.LayoutParams(-1,-2));
  addCardView(modelCard);

  // Input card
  LinearLayout inputCard=card();
  LinearLayout topActions=new LinearLayout(this);
  topActions.setOrientation(LinearLayout.HORIZONTAL);
  topActions.setGravity(Gravity.CENTER_VERTICAL);
  topActions.addView(UiStyle.text(this,"输入或粘贴文本",14,palette.ink,true),new LinearLayout.LayoutParams(0,-2,1));
  if(!sessionId.isEmpty()){
   topActions.addView(actionPill("载入当前对话",v->{
    JSONObject s=SessionRepository.get(prefs).snapshot(sessionId);
    String ctx=TokenStats.sessionContextText(s);
    if(ctx.isEmpty())Toast.makeText(this,"当前对话暂无文本消息",Toast.LENGTH_SHORT).show();
    else calcInput.setText(ctx);
   }));
  }
  topActions.addView(actionPill("粘贴",v->pasteIntoCalculator()));
  topActions.addView(actionPill("清空",v->calcInput.setText("")));
  inputCard.addView(topActions,new LinearLayout.LayoutParams(-1,-2));

  calcInput=new EditText(this);
  calcInput.setHint("在此输入或粘贴需要计算 Token 的文本、提示词或代码…");
  calcInput.setTextColor(palette.ink);
  calcInput.setHintTextColor(palette.muted);
  calcInput.setTextSize(14);
  calcInput.setGravity(Gravity.TOP|Gravity.START);
  calcInput.setMinLines(5);
  calcInput.setMaxLines(12);
  calcInput.setPadding(dp(12),dp(12),dp(12),dp(12));
  calcInput.setBackground(UiStyle.surface(this,palette.page,14,true));
  if(!calcDraftText.isEmpty())calcInput.setText(calcDraftText);
  calcInput.addTextChangedListener(new SimpleWatcher(()->{
   calcDraftText=calcInput.getText().toString();
   updateCalculator();
  }));
  LinearLayout.LayoutParams inputLp=new LinearLayout.LayoutParams(-1,-2);
  inputLp.topMargin=dp(10);
  inputCard.addView(calcInput,inputLp);
  addCardView(inputCard);

  // Live result card
  LinearLayout resultCard=card();
  resultCard.addView(UiStyle.text(this,"估算结果",13,palette.muted,true));
  calcResultTitle=UiStyle.text(this,"0 token",30,palette.primary,true);
  calcResultTitle.setPadding(0,dp(4),0,dp(2));
  resultCard.addView(calcResultTitle);
  calcResultDetail=UiStyle.text(this,"",13,palette.ink,false);
  resultCard.addView(calcResultDetail);

  // Context window bar
  LinearLayout track=new LinearLayout(this);
  track.setBackground(UiStyle.surface(this,ColorUtils.blendARGB(palette.page,palette.ink,palette.dark?.14f:.07f),6,false));
  calcWindowFill=new View(this);
  calcWindowFill.setBackground(UiStyle.surface(this,palette.primary,6,false));
  track.addView(calcWindowFill,new LinearLayout.LayoutParams(0,-1,0f));
  LinearLayout.LayoutParams trackLp=new LinearLayout.LayoutParams(-1,dp(8));
  trackLp.setMargins(0,dp(12),0,dp(6));
  resultCard.addView(track,trackLp);

  calcWindowText=UiStyle.text(this,"",12,palette.muted,false);
  resultCard.addView(calcWindowText);
  calcCostText=UiStyle.text(this,"",13,palette.ink,false);
  calcCostText.setPadding(0,dp(10),0,0);
  resultCard.addView(calcCostText);
  addCardView(resultCard);

  TextView tip=UiStyle.text(this,"提示：不同模型分词器（GPT / Claude / DeepSeek / Qwen / Gemini）存在约 10%–25% 差异，此处给出 Aera 上下文预算标准估算及常见 BPE 区间供参考。",12,palette.muted,false);
  tip.setPadding(dp(4),dp(4),dp(4),dp(8));
  contentContainer.addView(tip);

  updateModelLabel();
  updateCalculator();
 }

 private void pickModel(){
  String[] labels=new String[modelOptions.size()];
  for(int i=0;i<modelOptions.size();i++)labels[i]=modelOptions.get(i).label;
  ChoiceDialogs.single(this,"选择参考模型",labels,selectedModelIndex,which->{
   selectedModelIndex=which;
   ModelOption chosen=modelOptions.get(selectedModelIndex);
   if(customInPrice!=null)customInPrice.setText(chosen.inputPrice>=0d?trimTrailingZero(chosen.inputPrice):"");
   if(customOutPrice!=null)customOutPrice.setText(chosen.outputPrice>=0d?trimTrailingZero(chosen.outputPrice):"");
   updateModelLabel();
   updateCalculator();
  });
 }

 private void updateModelLabel(){
  if(modelPickerLabel==null)return;
  ModelOption m=modelOptions.get(selectedModelIndex);
  modelPickerLabel.setText(m.label+"  ▾\n上下文上限："+TokenStats.formatExact(m.contextLength)+" token");
 }

 private void updateCalculator(){
  if(calcInput==null||calcResultTitle==null)return;
  String text=calcInput.getText().toString();
  TokenStats.EstimateResult res=TokenStats.estimateText(text);
  ModelOption m=modelOptions.get(selectedModelIndex);
  calcResultTitle.setText(TokenStats.formatExact(res.estimatedTokens)+" token");
  if(res.characters==0){
   calcResultDetail.setText("输入文本后将实时计算估算 Token 与字符构成。");
  }else{
   calcResultDetail.setText(
    "常见 BPE 区间：约 "+TokenStats.formatExact(res.optimisticTokens)+" ~ "+TokenStats.formatExact(res.conservativeTokens)+" token\n"
     +"总字符："+TokenStats.formatExact(res.characters)+"（中文/CJK "+res.cjkChars+" · ASCII "+res.asciiChars
     +(res.otherChars>0?" · 其他 "+res.otherChars:"")+"）\n"
     +"行数："+res.lines+" · 英文/数字词数："+res.words
   );
  }
  int ctx=Math.max(512,m.contextLength);
  float ratio=Math.min(1f,res.estimatedTokens/(float)ctx);
  LinearLayout parent=(LinearLayout)calcWindowFill.getParent();
  parent.removeAllViews();
  if(ratio>0f){
   parent.addView(calcWindowFill,new LinearLayout.LayoutParams(0,-1,Math.max(0.02f,ratio)));
   if(ratio<1f)parent.addView(new View(this),new LinearLayout.LayoutParams(0,-1,Math.max(0f,1f-Math.max(0.02f,ratio))));
  }else{
   parent.addView(calcWindowFill,new LinearLayout.LayoutParams(0,-1,0f));
  }
  calcWindowText.setText(String.format(Locale.ROOT,"占所选模型上下文窗口：%.2f%%（%s / %s）",
   res.estimatedTokens*100d/ctx,TokenStats.formatExact(res.estimatedTokens),TokenStats.formatExact(ctx)));

  double inPrice=parseFieldDouble(customInPrice);
  double outPrice=parseFieldDouble(customOutPrice);
  if(inPrice>=0d||outPrice>=0d){
   StringBuilder cost=new StringBuilder("按当前单价估算（").append(m.currency).append("）：");
   if(inPrice>=0d)cost.append("\n· 作为输入：").append(TokenStats.formatPriceAmount(res.estimatedTokens*inPrice/1_000_000d,m.currency));
   if(outPrice>=0d)cost.append("\n· 作为输出：").append(TokenStats.formatPriceAmount(res.estimatedTokens*outPrice/1_000_000d,m.currency));
   calcCostText.setText(cost.toString());
  }else{
   calcCostText.setText("填写上方每百万 Token 单价，或选择已配置单价的模型，即可实时估算费用。");
  }
 }

 private void pasteIntoCalculator(){
  ClipboardManager cm=(ClipboardManager)getSystemService(CLIPBOARD_SERVICE);
  if(cm==null||!cm.hasPrimaryClip()){Toast.makeText(this,"剪贴板为空",Toast.LENGTH_SHORT).show();return;}
  ClipData clip=cm.getPrimaryClip();
  if(clip==null||clip.getItemCount()==0){Toast.makeText(this,"剪贴板为空",Toast.LENGTH_SHORT).show();return;}
  CharSequence pasted=clip.getItemAt(0).coerceToText(this);
  if(pasted==null||pasted.length()==0){Toast.makeText(this,"剪贴板无可用文本",Toast.LENGTH_SHORT).show();return;}
  calcInput.setText(pasted.toString());
 }

 private void showMoreActions(){
  ChoiceDialogs.single(this,"统计操作",new String[]{"从现有对话重新同步","清空历史统计记录"},-1,which->{
   if(which==0){
    int added=TokenStatsStore.syncFromSessions(this,prefs);
    records=TokenStatsStore.load(this,prefs);
    Toast.makeText(this,added>0?"已补充同步 "+added+" 条回复记录":"所有现有对话记录均已同步",Toast.LENGTH_SHORT).show();
    renderContent();
   }else{
    TextView msg=UiStyle.text(this,"将清空本地保存的累计 Token 统计记录（不会删除任何聊天记录）。之后可在右上角选择「从现有对话重新同步」。",14,palette.ink,false);
    new PanelDialog(this,"确认清空统计","",msg).compact()
     .action(AlertDialog.BUTTON_NEGATIVE,"取消",null)
     .action(AlertDialog.BUTTON_POSITIVE,"清空",()->{
      TokenStatsStore.clear(this);
      records=TokenStatsStore.load(this,prefs);
      Toast.makeText(this,"已清空历史统计记录",Toast.LENGTH_SHORT).show();
      renderContent();
     }).show();
   }
  });
 }

 private LinearLayout card(){
  LinearLayout box=new LinearLayout(this);
  box.setOrientation(LinearLayout.VERTICAL);
  box.setPadding(dp(16),dp(14),dp(16),dp(14));
  box.setBackground(UiStyle.surface(this,palette.surface,18,true));
  return box;
 }

 private void addCardView(View card){
  LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(-1,-2);
  lp.bottomMargin=dp(12);
  contentContainer.addView(card,lp);
 }

 private LinearLayout metricTile(String title,String value,String sub){
  LinearLayout tile=new LinearLayout(this);
  tile.setOrientation(LinearLayout.VERTICAL);
  tile.setPadding(dp(12),dp(10),dp(12),dp(10));
  tile.setBackground(UiStyle.surface(this,palette.page,14,false));
  tile.addView(UiStyle.text(this,title,12,palette.muted,false));
  TextView val=UiStyle.text(this,value,16,palette.ink,true);
  val.setPadding(0,dp(3),0,dp(2));
  tile.addView(val);
  tile.addView(UiStyle.text(this,sub,11,palette.muted,false));
  return tile;
 }

 private TextView actionPill(String text,View.OnClickListener click){
  TextView v=UiStyle.text(this,text,12,palette.primary,true);
  v.setPadding(dp(10),dp(6),dp(10),dp(6));
  UiStyle.clickable(v,ColorUtils.blendARGB(palette.surface,palette.primary,palette.dark?.2f:.1f),12,false);
  v.setOnClickListener(click);
  LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(-2,-2);
  lp.leftMargin=dp(6);
  v.setLayoutParams(lp);
  return v;
 }

 private EditText numberInput(String hint){
  EditText e=new EditText(this);
  e.setHint(hint);
  e.setSingleLine(true);
  e.setInputType(InputType.TYPE_CLASS_NUMBER|InputType.TYPE_NUMBER_FLAG_DECIMAL);
  e.setTextColor(palette.ink);
  e.setHintTextColor(palette.muted);
  e.setTextSize(13);
  e.setPadding(dp(12),dp(10),dp(12),dp(10));
  e.setBackground(UiStyle.surface(this,palette.page,12,true));
  return e;
 }

 private static double parseFieldDouble(EditText field){
  if(field==null)return -1d;
  String s=field.getText().toString().trim();
  if(s.isEmpty())return -1d;
  try{
   double v=Double.parseDouble(s);
   return Double.isFinite(v)&&v>=0d?v:-1d;
  }catch(NumberFormatException ignored){return -1d;}
 }

 private static String trimTrailingZero(double v){
  String s=String.format(Locale.ROOT,"%.6f",v);
  while(s.contains(".")&&(s.endsWith("0")||s.endsWith(".")))s=s.substring(0,s.length()-1);
  return s;
 }

 private LinearLayout.LayoutParams weightLp(int left,int right){
  LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(0,-2,1);
  lp.leftMargin=left;lp.rightMargin=right;
  return lp;
 }

 private int dp(int n){return UiStyle.dp(this,n);}

 private static final class SimpleWatcher implements TextWatcher {
  private final Runnable callback;
  SimpleWatcher(Runnable callback){this.callback=callback;}
  public void beforeTextChanged(CharSequence s,int a,int b,int c){}
  public void onTextChanged(CharSequence s,int a,int b,int c){}
  public void afterTextChanged(Editable s){callback.run();}
 }
}
