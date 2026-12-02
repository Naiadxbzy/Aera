package com.changyu.ochat;

import okhttp3.*;
import okio.*;
import org.json.*;
import org.junit.Test;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import static org.junit.Assert.*;

public class LosslessImageAttachmentTest {
 private static final MediaType JSON=MediaType.get("application/json; charset=utf-8");

 @Test public void normalizedMimeAndRasterDetectionHandleAllImageTypes(){
  assertEquals("image/jpeg",AttachmentBatch.normalizedMime("image/jpg","photo.jpg"));
  assertEquals("image/jpeg",AttachmentBatch.normalizedMime("image/*","photo.jpeg"));
  assertEquals("image/png",AttachmentBatch.normalizedMime("application/octet-stream","shot.PNG"));
  assertEquals("image/webp",AttachmentBatch.normalizedMime("","sticker.webp"));
  assertEquals("image/gif",AttachmentBatch.normalizedMime("application/octet-stream","anim.gif"));
  assertEquals("image/bmp",AttachmentBatch.normalizedMime("application/octet-stream","raw.bmp"));
  assertEquals("image/heic",AttachmentBatch.normalizedMime("application/octet-stream","IMG_0001.heic"));
  assertEquals("image/heif",AttachmentBatch.normalizedMime("application/octet-stream","IMG_0002.heif"));
  assertEquals("image/avif",AttachmentBatch.normalizedMime("application/octet-stream","pic.avif"));
  assertEquals("image/tiff",AttachmentBatch.normalizedMime("application/octet-stream","scan.tiff"));
  assertEquals("image/svg+xml",AttachmentBatch.normalizedMime("application/octet-stream","icon.svg"));

  assertTrue(AttachmentBatch.isRasterImage("image/png","shot.png"));
  assertTrue(AttachmentBatch.isRasterImage("application/octet-stream","shot.webp"));
  assertTrue(AttachmentBatch.isRasterImage("image/*","unknown"));
  assertTrue(AttachmentBatch.isSvg("image/svg+xml","icon.svg"));
  assertFalse(AttachmentBatch.isRasterImage("image/svg+xml","icon.svg"));
  assertFalse(AttachmentBatch.isRasterImage("text/plain","icon.svg"));
 }

 @Test public void sniffImageMimePrefersMagicBytesOverMismatchedNames(){
  byte[] png={(byte)0x89,'P','N','G',0x0d,0x0a,0x1a,0x0a,0,0,0,13};
  byte[] jpeg={(byte)0xff,(byte)0xd8,(byte)0xff,(byte)0xe0,0,16};
  byte[] gif={'G','I','F','8','9','a',1,0};
  byte[] webp={'R','I','F','F',0,0,0,0,'W','E','B','P'};
  byte[] bmp={'B','M',0,0,0,0};
  byte[] tiffLe={'I','I',42,0,8,0,0,0};
  byte[] tiffBe={'M','M',0,42,0,0,0,8};
  byte[] heic={0,0,0,24,'f','t','y','p','h','e','i','c',0,0,0,0};
  byte[] avif={0,0,0,24,'f','t','y','p','a','v','i','f',0,0,0,0};
  byte[] mif1Avif={0,0,0,24,'f','t','y','p','m','i','f','1',0,0,0,0,'m','i','f','1','a','v','i','f'};
  byte[] mif1Heic={0,0,0,24,'f','t','y','p','m','i','f','1',0,0,0,0,'m','i','f','1','h','e','i','c'};
  byte[] mif1Only={0,0,0,20,'f','t','y','p','m','i','f','1',0,0,0,0,'m','i','f','1'};

  // PNG bytes mislabeled as JPEG must still resolve to image/png.
  assertEquals("image/png",AttachmentBatch.sniffImageMime(png,png.length,"image/jpeg","wrong.jpg"));
  assertEquals("image/jpeg",AttachmentBatch.sniffImageMime(jpeg,jpeg.length,"application/octet-stream","blob.bin"));
  assertEquals("image/gif",AttachmentBatch.sniffImageMime(gif,gif.length,"",""));
  assertEquals("image/webp",AttachmentBatch.sniffImageMime(webp,webp.length,"",""));
  assertEquals("image/bmp",AttachmentBatch.sniffImageMime(bmp,bmp.length,"",""));
  assertEquals("image/tiff",AttachmentBatch.sniffImageMime(tiffLe,tiffLe.length,"",""));
  assertEquals("image/tiff",AttachmentBatch.sniffImageMime(tiffBe,tiffBe.length,"",""));
  assertEquals("image/heic",AttachmentBatch.sniffImageMime(heic,heic.length,"",""));
  assertEquals("image/avif",AttachmentBatch.sniffImageMime(avif,avif.length,"",""));
  assertEquals("image/avif",AttachmentBatch.sniffImageMime(mif1Avif,mif1Avif.length,"",""));
  assertEquals("image/heic",AttachmentBatch.sniffImageMime(mif1Heic,mif1Heic.length,"",""));
  assertEquals("image/heif",AttachmentBatch.sniffImageMime(mif1Only,mif1Only.length,"",""));
  assertEquals("image/x-icon",AttachmentBatch.sniffImageMime(new byte[]{0,0,1,0},4,"image/x-icon","favicon.ico"));
  assertEquals("",AttachmentBatch.sniffImageMime("plain text".getBytes(StandardCharsets.UTF_8),10,"application/octet-stream","note.bin"));
 }

 @Test public void fileBackedImagesStreamVerbatimAcrossAllProtocolsAndInputShapes()throws Exception{
  File file=File.createTempFile("lossless-img-",".img");
  byte[] raw=new byte[16384+37];
  raw[0]=(byte)0x89;raw[1]='P';raw[2]='N';raw[3]='G';raw[4]=0x0d;raw[5]=0x0a;raw[6]=0x1a;raw[7]=0x0a;
  for(int i=8;i<raw.length;i++)raw[i]=(byte)((i*31+7)&0xff);
  String expectedBase64=java.util.Base64.getEncoder().encodeToString(raw);
  String expectedDataUri="data:image/png;base64,"+expectedBase64;
  try{
   try(OutputStream out=new FileOutputStream(file)){out.write(raw);}
   FileAttachmentData data=new FileAttachmentData(file,"image/png",true);
   JSONObject[] shapes={
    new JSONObject().put("type","image_url").put("image_url",new JSONObject().put("url",data)),
    new JSONObject().put("type","input_image").put("image_url",data).put("detail","high")
   };
   for(JSONObject shape:shapes){
    for(String protocol:new String[]{ChatApiClient.CHAT_COMPLETIONS,ChatApiClient.RESPONSES,ChatApiClient.ANTHROPIC,ChatApiClient.GEMINI}){
     JSONArray content=new JSONArray().put(new JSONObject().put("type","text").put("text","inspect")).put(shape);
     JSONArray history=new JSONArray().put(new JSONObject().put("role","user").put("content",content));
     JSONObject body=new ChatApiClient().requestBody("fixture",history,.7,512,1,"default",protocol,SearchOptions.OFF);
     Buffer sink=new Buffer();RequestBody requestBody=JsonRequestBody.create(body,JSON);requestBody.writeTo(sink);
     assertEquals(requestBody.contentLength(),sink.size());
     String wire=sink.readUtf8();
     assertFalse("Must never serialize placeholder in "+protocol,wire.contains("本地附件数据"));
     assertFalse("Must never leak path in "+protocol,wire.contains(file.getAbsolutePath()));
     JSONObject parsed=new JSONObject(wire);
     if(ChatApiClient.CHAT_COMPLETIONS.equals(protocol)){
      JSONObject part=parsed.getJSONArray("messages").getJSONObject(0).getJSONArray("content").getJSONObject(1);
      assertEquals("image_url",part.getString("type"));
      assertEquals(expectedDataUri,part.getJSONObject("image_url").getString("url"));
      if("input_image".equals(shape.getString("type")))assertEquals("high",part.getJSONObject("image_url").getString("detail"));
     }else if(ChatApiClient.RESPONSES.equals(protocol)){
      JSONObject part=parsed.getJSONArray("input").getJSONObject(0).getJSONArray("content").getJSONObject(1);
      assertEquals("input_image",part.getString("type"));
      assertEquals(expectedDataUri,part.getString("image_url"));
     }else if(ChatApiClient.ANTHROPIC.equals(protocol)){
      JSONObject part=parsed.getJSONArray("messages").getJSONObject(0).getJSONArray("content").getJSONObject(1);
      assertEquals("image",part.getString("type"));
      assertEquals("image/png",part.getJSONObject("source").getString("media_type"));
      assertEquals(expectedBase64,part.getJSONObject("source").getString("data"));
     }else if(ChatApiClient.GEMINI.equals(protocol)){
      JSONObject inline=parsed.getJSONArray("contents").getJSONObject(0).getJSONArray("parts").getJSONObject(1).getJSONObject("inlineData");
      assertEquals("image/png",inline.getString("mimeType"));
      assertEquals(expectedBase64,inline.getString("data"));
     }
    }
   }
  }finally{file.delete();}
 }

 @Test public void largeRawImageStreamsWithoutMaterializingTheWholePayload()throws Exception{
  File file=File.createTempFile("large-img-",".img");
  try{
   try(RandomAccessFile out=new RandomAccessFile(file,"rw")){
    out.write(new byte[]{(byte)0x89,'P','N','G',0x0d,0x0a,0x1a,0x0a});
    out.setLength(10_000_005L);
   }
   JSONArray content=new JSONArray().put(new JSONObject().put("type","image_url").put("image_url",new JSONObject().put("url",new FileAttachmentData(file,"image/png",true))));
   JSONArray history=new JSONArray().put(new JSONObject().put("role","user").put("content",content));
   JSONObject body=new ChatApiClient().requestBody("fixture",history,.7,512,1,"default",ChatApiClient.CHAT_COMPLETIONS,SearchOptions.OFF);
   RequestBody requestBody=JsonRequestBody.create(body,JSON);
   final long[] written={0};
   BufferedSink sink=Okio.buffer(Okio.sink(new OutputStream(){public void write(int b){written[0]++;}public void write(byte[] b,int o,int n){written[0]+=n;}}));
   requestBody.writeTo(sink);sink.flush();
   assertEquals(requestBody.contentLength(),written[0]);
   assertTrue(written[0]>10_000_005L);
  }finally{file.delete();}
 }
}
