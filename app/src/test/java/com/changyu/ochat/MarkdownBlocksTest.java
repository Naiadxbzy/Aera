package com.changyu.ochat;

import org.junit.Test;
import java.util.*;
import static org.junit.Assert.*;

public class MarkdownBlocksTest {

 @Test public void splitsParagraphsOnBlankLinesAndTrimsBlankEdges(){
  assertEquals(Collections.emptyList(),MarkdownBlocks.splitProse(null));
  assertEquals(Collections.emptyList(),MarkdownBlocks.splitProse(""));
  assertEquals(Collections.emptyList(),MarkdownBlocks.splitProse("   \n\t\n  "));
  assertEquals(
   Arrays.asList("第一段","第二段\n续行","第三段"),
   MarkdownBlocks.splitProse("\n\n第一段\n\n第二段\n续行\n\n\n第三段\n\n")
  );
 }

 @Test public void keepsDisplayMathAndEnvironmentsTogetherAcrossBlankLines(){
  String source="前导段落\n\n$$\na^2 + b^2\n\n= c^2\n$$\n\n\\[\nx + y\n\n= z\n\\]\n\n\\begin{aligned}\n1\n\n2\n\\end{aligned}\n\n尾段";
  List<String> blocks=MarkdownBlocks.splitProse(source);
  assertEquals(5,blocks.size());
  assertEquals("前导段落",blocks.get(0));
  assertEquals("$$\na^2 + b^2\n\n= c^2\n$$",blocks.get(1));
  assertEquals("\\[\nx + y\n\n= z\n\\]",blocks.get(2));
  assertEquals("\\begin{aligned}\n1\n\n2\n\\end{aligned}",blocks.get(3));
  assertEquals("尾段",blocks.get(4));
 }

 @Test public void inlineCodeDollarSignsDoNotLockSplitting(){
  List<String> blocks=MarkdownBlocks.splitProse("说明 `$$` 符号\n\n下一段");
  assertEquals(Arrays.asList("说明 `$$` 符号","下一段"),blocks);
 }

 @Test public void keepsIndentedContinuationsAndAutoNumberedListsIntact(){
  String list="1. 第一项\n\n   第二段续行\n\n2. 第二项";
  assertEquals(Arrays.asList("1. 第一项\n\n   第二段续行","2. 第二项"),MarkdownBlocks.splitProse(list));

  String autoList="1. 第一项\n\n1. 第二项";
  assertEquals(Collections.singletonList(autoList),MarkdownBlocks.splitProse(autoList));
 }

 @Test public void fallsBackToSingleBlockWhenReferenceLinkDefinitionsExist(){
  String source="请参考[文档][ref]\n\n[ref]: https://example.com";
  assertEquals(Collections.singletonList(source),MarkdownBlocks.splitProse(source));
 }

 @Test public void preservesCompletedBlockPrefixIdenticallyDuringStreaming(){
  String full="第一段包含公式 $E=mc^2$。\n\n| 列1 | 列2 |\n| --- | --- |\n| A | B |\n\n第三段继续输出很长的内容。";
  String firstBlock="第一段包含公式 $E=mc^2$。";
  String secondBlock="| 列1 | 列2 |\n| --- | --- |\n| A | B |";
  int afterFirst=full.indexOf("\n\n")+2;
  int afterSecond=full.indexOf("\n\n",afterFirst)+2;

  for(int len=afterFirst;len<=full.length();len++){
   List<String> blocks=MarkdownBlocks.splitProse(full.substring(0,len));
   assertEquals("First completed block must stay identical at length "+len,firstBlock,blocks.get(0));
   if(len>=afterSecond){
    assertEquals("Second completed block must stay identical at length "+len,secondBlock,blocks.get(1));
   }
  }
 }

 @Test public void handlesCrlfWithoutLeavingTrailingCarriageReturns(){
  List<String> blocks=MarkdownBlocks.splitProse("第一段\r\n\r\n第二段\r\n");
  assertEquals(Arrays.asList("第一段","第二段"),blocks);
 }
}
