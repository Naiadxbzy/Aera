package com.changyu.ochat;

import android.content.ComponentName;
import android.content.Context;
import android.content.ServiceConnection;
import android.content.pm.PackageManager;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import rikka.shizuku.Shizuku;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Permission and binding belong to the screen; an already confirmed operation safely finishes off-screen. */
final class ShizukuBackgroundController implements AutoCloseable {
 interface Listener {void changed();void result(String message);}
 private static final int REQUEST=719;
 private static final java.util.concurrent.atomic.AtomicBoolean OPERATION=new java.util.concurrent.atomic.AtomicBoolean();
 private final Context context;
 private final Listener listener;
 private final Handler main=new Handler(Looper.getMainLooper());
 private final ExecutorService worker=Executors.newSingleThreadExecutor();
 private final Shizuku.UserServiceArgs args;
 private boolean closed,binding,running,requesting,busy;
 private boolean enable,includeDataSaver;
 private interface Setting {int change(boolean enabled,boolean allowRemoval)throws Exception;}
 private final Shizuku.OnBinderReceivedListener received=()->changed();
 private final Shizuku.OnBinderDeadListener dead=()->main.post(()->{
  if(busy&&!running){finish("Shizuku 已断开，请启动后重试");}else changed();
 });
 private final Shizuku.OnRequestPermissionResultListener permission=(code,grant)->main.post(()->{
  if(closed||code!=REQUEST||!requesting)return;
  requesting=false;
  if(grant==PackageManager.PERMISSION_GRANTED)bind();
  else finish("未获得 Shizuku 授权；普通增强仍然可用，可在 Shizuku 中管理授权");
 });
 private final Runnable timeout=()->{if(binding&&!running)finish("连接 Shizuku 服务超时，请检查其运行状态后重试");};
 private final ServiceConnection connection=new ServiceConnection(){
  @Override public void onServiceConnected(ComponentName name,IBinder binder){
   main.post(()->{
    if(closed||!binding||running)return;
    main.removeCallbacks(timeout);
    IBackgroundPowerService service=IBackgroundPowerService.Stub.asInterface(binder);
    runOperation(false,service::setExempt,service::setDataSaverExempt);
   });
  }
  @Override public void onServiceDisconnected(ComponentName name){main.post(()->{if(busy&&!running)finish("Shizuku 服务已断开，请重试");});}
 };
 ShizukuBackgroundController(Context context,Listener listener){
  this.context=context.getApplicationContext();this.listener=listener;
  args=new Shizuku.UserServiceArgs(new ComponentName(this.context,ShizukuPowerService.class))
   .tag("ochat.background.power."+android.os.Process.myUid()).version(2).daemon(false).processNameSuffix("background_power");
  Shizuku.addBinderReceivedListenerSticky(received);
  Shizuku.addBinderDeadListener(dead);Shizuku.addRequestPermissionResultListener(permission);
 }
 static boolean available(){try{return Shizuku.pingBinder()&&!Shizuku.isPreV11()&&Shizuku.getVersion()>=13;}catch(RuntimeException error){return false;}}
 static boolean authorized(){try{return available()&&Shizuku.checkSelfPermission()==PackageManager.PERMISSION_GRANTED;}catch(RuntimeException error){return false;}}
 static String state(){
  if(!available())return "Shizuku 未运行或版本过旧（需要 v13 及以上）";
  if(!authorized())return "Shizuku 已运行 · 未授权";
  try{return "Shizuku 已授权 · "+(Shizuku.getUid()==0?"Root":"ADB");}catch(RuntimeException error){return "Shizuku 状态不可用";}
 }
 boolean busy(){return busy;}
 void apply(boolean enabled){apply(enabled,false,false);}
 void applyEnhanced(boolean enabled,boolean root){apply(enabled,true,root);}
 private void apply(boolean enabled,boolean dataSaver,boolean root){
  if(closed||busy)return;
  if(!root&&!available()){listener.result("请先安装并启动 Shizuku v13 或更新版本");changed();return;}
  if(!enabled&&!BackgroundProtection.owned(context)&&(!dataSaver||!BackgroundProtection.dataSaverOwned(context))){
   listener.result("没有可由 Aera 撤销的豁免，请在系统设置中管理");return;
  }
  if(!OPERATION.compareAndSet(false,true)){listener.result("另一个后台设置操作正在处理中，请稍后重试");return;}
  enable=enabled;includeDataSaver=dataSaver;busy=true;changed();
  if(root){
   int uid=context.getApplicationInfo().uid;
   PowerExemption.Command command=args->BackgroundPowerCommand.root(uid,args);
   runOperation(true,(on,owned)->PowerExemption.change(on,owned,command),
    (on,owned)->DataSaverExemption.change(uid,on,owned,command));
   return;
  }
  try{
   if(authorized())bind();
   else if(Shizuku.shouldShowRequestPermissionRationale())finish("Shizuku 授权被拒绝，请在 Shizuku 的已授权应用中允许 Aera 后重试");
   else {requesting=true;Shizuku.requestPermission(REQUEST);}
  }catch(RuntimeException failure){finish("无法请求 Shizuku："+ApiFailure.local(failure));}
 }
 private void runOperation(boolean root,Setting power,Setting dataSaver){
  running=true;
  worker.execute(()->{
   String message;
   try{
    if(root)BackgroundPowerCommand.verifyRoot();
    else if(!authorized())throw new SecurityException("Shizuku 授权已失效，请重新授权");
    String powerResult=updateSetting("省电豁免",BackgroundProtection.OWNED,power);
    String dataResult=includeDataSaver?updateSetting("流量节省豁免",BackgroundProtection.DATA_SAVER_OWNED,dataSaver):"";
    message=powerResult.isEmpty()?dataResult:dataResult.isEmpty()?powerResult:powerResult+"\n"+dataResult;
   }catch(Exception failure){
    message=(root?"Root":"Shizuku")+" 设置失败："+ApiFailure.local(failure);
   }
   final String result=message;
   main.post(()->{running=false;finish(result);if(closed)worker.shutdown();});
  });
 }
 private String updateSetting(String label,String key,Setting setting){
  android.content.SharedPreferences preferences=BackgroundProtection.device(context);
  boolean owned=preferences.getBoolean(key,false);
  if(!enable&&!owned)return "";
  try{
   int changed=setting.change(enable,owned);
   boolean recorded=true;
   if(changed==PowerExemption.ADDED)recorded=preferences.edit().putBoolean(key,true).commit();
   else if(!enable)recorded=preferences.edit().remove(key).commit();
   if(!recorded)return label+"已修改，本机撤销记录保存失败，请在系统设置中管理";
   if(BackgroundProtection.OWNED.equals(key)&&BackgroundProtection.exempt(context)!=enable){
    return "系统省电状态与操作结果不同，请在系统设置中检查";
   }
   if(enable)return changed==PowerExemption.ADDED?"已开启"+label:label+"已开启";
   return "已撤销由 Aera 添加的"+label;
  }catch(Exception failure){
   return label+"设置失败："+ApiFailure.local(failure);
  }
 }
 private void bind(){
  if(closed)return;
  if(!authorized()){finish("Shizuku 未运行或授权已失效，请重试");return;}
  try{binding=true;main.postDelayed(timeout,15000);Shizuku.bindUserService(args,connection);}
  catch(RuntimeException failure){finish("无法连接 Shizuku 服务："+ApiFailure.local(failure));}
 }
 private void cleanup(){
  main.removeCallbacks(timeout);
  if(binding){binding=false;try{Shizuku.unbindUserService(args,connection,true);}catch(RuntimeException ignored){}
   try{Shizuku.unbindUserService(args,connection,false);}catch(RuntimeException ignored){}}
 }
 private void finish(String message){cleanup();if(busy)OPERATION.set(false);busy=false;requesting=false;if(!closed){listener.changed();listener.result(message);}}
 private void changed(){if(!closed)main.post(()->{if(!closed)listener.changed();});}
 @Override public void close(){
  closed=true;Shizuku.removeBinderReceivedListener(received);Shizuku.removeBinderDeadListener(dead);Shizuku.removeRequestPermissionResultListener(permission);
  if(!running){finish("");worker.shutdown();} // Do not kill a confirmed command before its ownership record is saved.
 }
}
