package com.changyu.ochat;

import org.junit.Test;
import java.util.*;
import static org.junit.Assert.*;

public class MarkdownTablesTest {

 @Test public void splitsEmbeddedTableWithoutBlankLinesAndParsesAlignments(){
  String block="对比结果如下：\n| 模型 | 速度 | 成本 |\n| :--- | :---: | ---: |\n| DeepSeek | 快 | 低 |\n| GPT | 较快 | 中 |\n总结完成。";
  List<MarkdownTables.Segment> segments=MarkdownTables.split(block);
  assertEquals(3,segments.size());
  assertFalse(segments.get(0).table);
  assertEquals("对比结果如下：",segments.get(0).source);

  assertTrue(segments.get(1).table);
  MarkdownTables.Table table=segments.get(1).parsed;
  assertEquals(Arrays.asList("模型","速度","成本"),table.headers);
  assertEquals(Arrays.asList(MarkdownTables.ALIGN_LEFT,MarkdownTables.ALIGN_CENTER,MarkdownTables.ALIGN_RIGHT),table.alignments);
  assertEquals(2,table.rows.size());
  assertEquals(Arrays.asList("DeepSeek","快","低"),table.rows.get(0));
  assertEquals(Arrays.asList("GPT","较快","中"),table.rows.get(1));

  assertFalse(segments.get(2).table);
  assertEquals("总结完成。",segments.get(2).source);
 }

 @Test public void preservesEscapedPipesAndInlineCodePipesInsideCells(){
  String block="| 语法 | 说明 |\n| --- | --- |\n| `a|b` | a\\|b 管道 |";
  List<MarkdownTables.Segment> segments=MarkdownTables.split(block);
  assertEquals(1,segments.size());
  assertTrue(segments.get(0).table);
  MarkdownTables.Table t=segments.get(0).parsed;
  assertEquals(2,t.columns());
  assertEquals(1,t.rows.size());
  assertEquals("`a|b`",t.rows.get(0).get(0));
  assertEquals("a|b 管道",t.rows.get(0).get(1));
 }

 @Test public void streamingPartialRowsKeepStableColumnCountAndExistingRowsUntouched(){
  String full="| 列1 | 列2 | 列3 |\n| --- | --- | --- |\n| A1 | B1 | C1 |\n| A2 | B2 | C2 |";
  int afterDelim=full.indexOf("| --- | --- | --- |")+"| --- | --- | --- |".length();
  for(int len=afterDelim;len<=full.length();len++){
   List<MarkdownTables.Segment> segments=MarkdownTables.split(full.substring(0,len));
   assertEquals("Single table segment at len "+len,1,segments.size());
   assertTrue("Must remain table at len "+len,segments.get(0).table);
   MarkdownTables.Table t=segments.get(0).parsed;
   assertEquals(3,t.columns());
   for(List<String> row:t.rows){
    assertEquals("Row column count must stay fixed at len "+len,3,row.size());
   }
  }
 }

 @Test public void nonTablePipesAndBlockquotesStayProse(){
  String prose="选项 A | 选项 B\n普通第二行";
  List<MarkdownTables.Segment> s1=MarkdownTables.split(prose);
  assertEquals(1,s1.size());
  assertFalse(s1.get(0).table);

  String quote="> | A | B |\n> | --- | --- |\n> | 1 | 2 |";
  List<MarkdownTables.Segment> s2=MarkdownTables.split(quote);
  assertEquals(1,s2.size());
  assertFalse(s2.get(0).table);
 }
}
