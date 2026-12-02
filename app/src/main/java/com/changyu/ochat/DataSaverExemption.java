package com.changyu.ochat;

import java.io.IOException;

/** Verifies the calling app's UID policy before and after a change. */
final class DataSaverExemption {
 private static final String ALLOWLIST="restrict-background-whitelist", DENYLIST="restrict-background-blacklist";

 static int change(int uid,boolean enabled,boolean allowRemoval,PowerExemption.Command shell)throws IOException{
  if(uid<10000)throw new IllegalArgumentException("Expected an app UID");
  boolean before=containsUid(shell.run(listCommand(true)),true,uid);
  if(before==enabled)return PowerExemption.UNCHANGED;
  if(!enabled&&!allowRemoval)throw new IOException("只能撤销由 Aera 添加的流量节省豁免");
  // netpolicy add replaces the UID policy. Preserve an existing explicit restriction.
  if(enabled&&containsUid(shell.run(listCommand(false)),false,uid)){
   throw new IOException("系统已限制 Aera 的后台流量，请先在系统应用流量设置中调整");
  }
  shell.run(writeCommand(uid,enabled));
  if(containsUid(shell.run(listCommand(true)),true,uid)!=enabled){
   throw new IOException("系统未应用流量节省豁免设置");
  }
  return enabled?PowerExemption.ADDED:PowerExemption.REMOVED;
 }

 static String[] listCommand(boolean allowed){
  return new String[]{"/system/bin/cmd","netpolicy","list",allowed?ALLOWLIST:DENYLIST};
 }

 static String[] writeCommand(int uid,boolean enabled){
  return new String[]{"/system/bin/cmd","netpolicy",enabled?"add":"remove",ALLOWLIST,Integer.toString(uid)};
 }

 private static boolean containsUid(String output,boolean allowed,int uid)throws IOException{
  String text=output.trim();
  String prefix=allowed?"Restrict background whitelisted UIDs:":"Restrict background blacklisted UIDs:";
  if(!text.startsWith(prefix))throw new IOException("系统未返回可识别的流量节省豁免状态");
  String entries=text.substring(prefix.length()).trim();
  if("none".equals(entries))return false;
  String ownUid=Integer.toString(uid);
  boolean found=false;
  for(String entry:entries.split("\\s+")){
   if(!entry.matches("[0-9]+"))throw new IOException("系统未返回可识别的流量节省豁免状态");
   if(ownUid.equals(entry))found=true;
  }
  return found;
 }

 private DataSaverExemption(){}
}
