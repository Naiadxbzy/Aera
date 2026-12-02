package com.changyu.ochat;

import android.os.SystemClock;
import android.text.TextUtils;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/** Short-lived processes for the background settings approved by the user. */
final class BackgroundPowerCommand {
 private static final int OUTPUT_LIMIT=65536;
 private static final long COMMAND_TIMEOUT_MS=10000, ROOT_AUTHORIZATION_TIMEOUT_MS=45000;

 static String shizuku(String[] args)throws IOException{
  return execute(args,COMMAND_TIMEOUT_MS);
 }

 static void verifyRoot()throws IOException{
  String uid=execute(new String[]{"su","-c","/system/bin/id -u"},ROOT_AUTHORIZATION_TIMEOUT_MS);
  if(!"0".equals(uid))throw new IOException("未获得 Root 授权");
 }

 static String root(int uid,String[] args)throws IOException{
  if(uid!=android.os.Process.myUid()||uid<10000)throw new SecurityException("Expected Aera's UID");
  if(!Arrays.equals(args,PowerExemption.command('='))&&!Arrays.equals(args,PowerExemption.command('+'))
    &&!Arrays.equals(args,PowerExemption.command('-'))&&!Arrays.equals(args,DataSaverExemption.listCommand(true))
    &&!Arrays.equals(args,DataSaverExemption.listCommand(false))&&!Arrays.equals(args,DataSaverExemption.writeCommand(uid,true))
    &&!Arrays.equals(args,DataSaverExemption.writeCommand(uid,false))){
   throw new SecurityException("Unsupported background setting");
  }
  // Every token is from a fixed command above or the current app's decimal UID.
  return execute(new String[]{"su","-c",TextUtils.join(" ",args)},COMMAND_TIMEOUT_MS);
 }

 private static String execute(String[] args,long timeout)throws IOException{
  Process process=new ProcessBuilder(args).redirectErrorStream(true).start();
  FutureTask<String> output=new FutureTask<>(()->readOutput(process));
  Thread reader=new Thread(output,"background-power-output");reader.setDaemon(true);reader.start();
  long deadline=SystemClock.elapsedRealtime()+timeout;
  try{
   int exitCode;
   while(true){
    try{exitCode=process.exitValue();break;}
    catch(IllegalThreadStateException running){
     if(SystemClock.elapsedRealtime()>=deadline)throw new TimeoutException();
     Thread.sleep(50);
    }
   }
   String result=output.get(Math.max(1,deadline-SystemClock.elapsedRealtime()),TimeUnit.MILLISECONDS);
   if(exitCode!=0)throw new IOException("系统或权限管理器拒绝了后台设置");
   return result;
  }catch(InterruptedException cancelled){
   Thread.currentThread().interrupt();throw new IOException("后台设置操作已取消",cancelled);
  }catch(TimeoutException timeoutFailure){
   throw new IOException("后台设置操作超时，请确认权限请求后重试",timeoutFailure);
  }catch(ExecutionException failure){
   throw new IOException("无法读取后台设置的系统状态",failure.getCause());
  }finally{
   process.destroy();output.cancel(true);
  }
 }

 private static String readOutput(Process process)throws IOException{
  try(InputStream input=process.getInputStream();ByteArrayOutputStream bytes=new ByteArrayOutputStream()){
   byte[] buffer=new byte[1024];int count;
   while((count=input.read(buffer))!=-1){
    if(bytes.size()+count>OUTPUT_LIMIT)throw new IOException("系统返回了异常的后台设置结果");
    bytes.write(buffer,0,count);
   }
   return new String(bytes.toByteArray(),StandardCharsets.UTF_8).trim();
  }
 }

 private BackgroundPowerCommand(){}
}
