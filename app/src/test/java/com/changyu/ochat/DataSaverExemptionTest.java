package com.changyu.ochat;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import org.junit.Test;
import static org.junit.Assert.*;

public class DataSaverExemptionTest {
 private static final int UID=10123;

 private static final class Shell implements PowerExemption.Command {
  boolean allowed,denied,ignoreWrites;
  final List<String> operations=new ArrayList<>();

  @Override public String run(String[] command){
   assertEquals("/system/bin/cmd",command[0]);
   assertEquals("netpolicy",command[1]);
   operations.add(command[2]+" "+command[3]);
   if("list".equals(command[2])){
    if("restrict-background-blacklist".equals(command[3])){
     return "Restrict background blacklisted UIDs: "+(denied?UID:"none")+"\n";
    }
    assertEquals("restrict-background-whitelist",command[3]);
    return "Restrict background whitelisted UIDs: 101230 "+(allowed?UID+" ":"")+"\n";
   }
   assertEquals("restrict-background-whitelist",command[3]);
   assertEquals(Integer.toString(UID),command[4]);
   if(!ignoreWrites)allowed="add".equals(command[2]);
   return "";
  }
 }

 @Test public void addsOnlyOwnUidAndVerifiesReadback()throws IOException{
  Shell shell=new Shell();
  assertEquals(PowerExemption.ADDED,DataSaverExemption.change(UID,true,false,shell));
  assertEquals(Arrays.asList("list restrict-background-whitelist","list restrict-background-blacklist",
   "add restrict-background-whitelist","list restrict-background-whitelist"),shell.operations);
  assertTrue(shell.allowed);
 }

 @Test public void preservesExplicitDataRestriction(){
  Shell shell=new Shell();shell.denied=true;
  assertThrows(IOException.class,()->DataSaverExemption.change(UID,true,false,shell));
  assertFalse(shell.allowed);assertTrue(shell.denied);assertEquals(2,shell.operations.size());
 }

 @Test public void existingPolicyIsNeitherClaimedNorRemovedWithoutOwnership()throws IOException{
  Shell shell=new Shell();shell.allowed=true;
  assertEquals(PowerExemption.UNCHANGED,DataSaverExemption.change(UID,true,false,shell));
  assertThrows(IOException.class,()->DataSaverExemption.change(UID,false,false,shell));
  assertTrue(shell.allowed);assertEquals(2,shell.operations.size());
 }

 @Test public void removesOnlyOwnedPolicy()throws IOException{
  Shell shell=new Shell();shell.allowed=true;
  assertEquals(PowerExemption.REMOVED,DataSaverExemption.change(UID,false,true,shell));
  assertFalse(shell.allowed);
  assertEquals(Arrays.asList("list restrict-background-whitelist","remove restrict-background-whitelist",
   "list restrict-background-whitelist"),shell.operations);
 }

 @Test public void rejectsUnknownReadbackAndIgnoredWrites(){
  List<String> operations=new ArrayList<>();
  assertThrows(IOException.class,()->DataSaverExemption.change(UID,true,false,args->{
   operations.add(args[2]);return "Permission denied";
  }));
  assertEquals(Collections.singletonList("list"),operations);
  Shell shell=new Shell();shell.ignoreWrites=true;
  assertThrows(IOException.class,()->DataSaverExemption.change(UID,true,false,shell));
 }
}
