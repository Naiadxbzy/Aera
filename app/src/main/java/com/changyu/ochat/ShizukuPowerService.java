package com.changyu.ochat;

import android.content.Context;
import android.os.Binder;
import android.os.Process;
import android.os.RemoteException;
import androidx.annotation.Keep;
import java.io.IOException;

/** Short-lived Shizuku UserService. Never receives prompts, credentials or arbitrary commands. */
@Keep
public final class ShizukuPowerService extends IBackgroundPowerService.Stub {
 private final int ownerUid;
 @Keep public ShizukuPowerService(){ownerUid=-1;}
 @Keep public ShizukuPowerService(Context context){
  ownerUid=PowerExemption.PACKAGE.equals(context.getPackageName())?context.getApplicationInfo().uid:-1;
 }
 private void enforceOwner(){
  int caller=Binder.getCallingUid();
  if(ownerUid<0||caller!=ownerUid||caller==Process.myUid())throw new SecurityException("Only the owning Aera process may change its exemption");
 }
 @Override public synchronized int setExempt(boolean enabled,boolean allowRemoval)throws RemoteException{
  enforceOwner();
  try{return PowerExemption.change(enabled,allowRemoval,BackgroundPowerCommand::shizuku);}
  catch(IOException failure){throw new RemoteException(failure.getMessage());}
 }
 @Override public synchronized int setDataSaverExempt(boolean enabled,boolean allowRemoval)throws RemoteException{
  enforceOwner();
  try{return DataSaverExemption.change(ownerUid,enabled,allowRemoval,BackgroundPowerCommand::shizuku);}
  catch(IOException failure){throw new RemoteException(failure.getMessage());}
 }
 @Override public void destroy(){
  int caller=Binder.getCallingUid();
  if(caller!=0&&caller!=2000&&caller!=ownerUid)throw new SecurityException("Not the owner");
  System.exit(0);
 }
}
