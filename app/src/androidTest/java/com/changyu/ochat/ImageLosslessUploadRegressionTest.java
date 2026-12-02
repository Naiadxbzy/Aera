package com.changyu.ochat;

import android.content.Context;
import android.graphics.*;
import android.net.Uri;
import android.util.Base64;
import androidx.core.content.FileProvider;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import okhttp3.MediaType;
import okio.Buffer;
import org.json.*;
import org.junit.Test;
import org.junit.runner.RunWith;
import java.io.*;
import java.util.*;
import java.util.zip.CRC32;
import static org.junit.Assert.*;

@RunWith(AndroidJUnit4.class)
public class ImageLosslessUploadRegressionTest {
 private final Context context=InstrumentationRegistry.getInstrumentation().getTargetContext();

 private File temporary(String suffix)throws Exception{
  File dir=new File(context.getFilesDir(),"imported_attachments");
  assertTrue(dir.isDirectory()||dir.mkdirs());
  return File.createTempFile("lossless-img-",suffix,dir);
 }

 private Uri uri(File file){
  return FileProvider.getUriForFile(context,context.getPackageName()+".attachments",file);
 }

 private long crc(File file)throws Exception{
  CRC32 crc=new CRC32();
  try(InputStream in=new FileInputStream(file)){
   byte[] buffer=new byte[16384];int n;
   while((n=in.read(buffer))!=-1)crc.update(buffer,0,n);
  }
  return crc.getValue();
 }

 private byte[] readAll(File file)throws Exception{
  ByteArrayOutputStream out=new ByteArrayOutputStream();
  try(InputStream in=new FileInputStream(file)){
   byte[] buffer=new byte[16384];int n;
   while((n=in.read(buffer))!=-1)out.write(buffer,0,n);
  }
  return out.toByteArray();
 }

 private void writeHighResPng(File file,int width,int height)throws Exception{
  Bitmap bitmap=Bitmap.createBitmap(width,height,Bitmap.Config.ARGB_8888);
  try{
   Canvas canvas=new Canvas(bitmap);
   Paint paint=new Paint();
   canvas.drawColor(Color.rgb(24,42,78));
   paint.setColor(Color.rgb(230,90,65));
   canvas.drawRect(0,0,width/2f,height/2f,paint);
   paint.setColor(Color.rgb(70,195,130));
   canvas.drawCircle(width*0.75f,height*0.65f,Math.min(width,height)*0.2f,paint);
   // Sharp 1px checkerboard patch that JPEG compression or downscaling would destroy.
   for(int y=10;y<74;y++)for(int x=10;x<74;x++){
    bitmap.setPixel(x,y,((x+y)&1)==0?Color.WHITE:Color.BLACK);
   }
   try(OutputStream out=new FileOutputStream(file)){
    assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG,100,out));
   }
  }finally{bitmap.recycle();}
 }

 private void writeNoisyLargePng(File file,int width,int height)throws Exception{
  int[] pixels=new int[width*height];
  Random random=new Random(142);
  for(int i=0;i<pixels.length;i++)pixels[i]=0xff000000|(random.nextInt()&0x00ffffff);
  Bitmap bitmap=Bitmap.createBitmap(pixels,width,height,Bitmap.Config.ARGB_8888);
  try(OutputStream out=new FileOutputStream(file)){
   assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG,100,out));
  }finally{bitmap.recycle();}
 }

 @Test public void highResPngUploadsWithoutResizingOrJpegRecompression()throws Exception{
  File original=temporary(".png");JSONObject descriptor=null;
  try{
   writeHighResPng(original,2400,1600);
   long expectedSize=original.length(),expectedCrc=crc(original);

   descriptor=AttachmentBatch.descriptor(context.getContentResolver(),uri(original));
   assertEquals("image/png",descriptor.getString("mime"));
   assertEquals("image",descriptor.getString("type"));

   // Context path captures verbatim .img snapshot without any Bitmap decode or compression.
   String payload=AttachmentBatch.payload(context,descriptor);
   assertTrue(AttachmentSnapshots.isImagePayload(payload));
   assertTrue(AttachmentSnapshots.isFilePayload(payload));
   assertFalse(descriptor.has("payloadSnapshot"));
   assertTrue(descriptor.optString("payloadSnapshotFile").endsWith(".img"));

   FileAttachmentData data=AttachmentSnapshots.imageData(context,descriptor,payload);
   assertEquals("image/png",data.mime);
   assertEquals(expectedSize,data.size);
   assertEquals(expectedCrc,crc(data.file));

   // Verify exact 2400x1600 dimensions remain intact (never shrunk to 1024px).
   BitmapFactory.Options bounds=new BitmapFactory.Options();bounds.inJustDecodeBounds=true;
   BitmapFactory.decodeFile(data.file.getPath(),bounds);
   assertEquals(2400,bounds.outWidth);
   assertEquals(1600,bounds.outHeight);

   // Resolver path must also emit exact verbatim PNG bytes with data:image/png;base64,.
   String inline=AttachmentBatch.payload(context.getContentResolver(),descriptor);
   assertTrue(inline.startsWith("data:image/png;base64,"));
   assertArrayEquals(readAll(original),Base64.decode(inline.substring(inline.indexOf(',')+1),Base64.NO_WRAP));

   // Stream across all 4 protocols and confirm byte-for-byte original PNG payload on the wire.
   String expectedB64=Base64.encodeToString(readAll(original),Base64.NO_WRAP);
   for(String protocol:new String[]{ChatApiClient.CHAT_COMPLETIONS,ChatApiClient.RESPONSES,ChatApiClient.ANTHROPIC,ChatApiClient.GEMINI}){
    JSONObject part=AttachmentBatch.part(context,descriptor,payload,protocol);
    JSONArray history=new JSONArray().put(new JSONObject().put("role","user").put("content",new JSONArray().put(new JSONObject().put("type","text").put("text","check")).put(part)));
    JSONObject body=new ChatApiClient().requestBody("fixture",history,.7,512,1,"default",protocol,SearchOptions.OFF);
    Buffer wire=new Buffer();
    JsonRequestBody.create(body,MediaType.get("application/json; charset=utf-8")).writeTo(wire);
    String text=wire.readUtf8();
    assertFalse(text.contains("本地附件数据"));
    assertTrue("Missing exact PNG bytes in "+protocol,text.contains(expectedB64));
   }
  }finally{if(descriptor!=null)AttachmentSnapshots.discard(context,descriptor);original.delete();}
 }

 @Test public void imagePickedAsGenericFileOrWrongExtensionKeepsExactBytesAndTrueMime()throws Exception{
  File original=temporary(".bin");JSONObject descriptor=null;
  try{
   writeHighResPng(original,1400,900);
   long expectedCrc=crc(original);
   descriptor=new JSONObject().put("uri",uri(original).toString()).put("mime","application/octet-stream").put("displayName","upload.bin").put("type","document");
   String payload=AttachmentBatch.payload(context,descriptor);
   assertTrue(AttachmentSnapshots.isImagePayload(payload));
   assertEquals("image/png",descriptor.getString("mime"));
   assertEquals("image",descriptor.getString("type"));
   FileAttachmentData data=AttachmentSnapshots.imageData(context,descriptor,payload);
   assertEquals("image/png",data.mime);
   assertEquals(expectedCrc,crc(data.file));
  }finally{if(descriptor!=null)AttachmentSnapshots.discard(context,descriptor);original.delete();}

  File misnamed=temporary(".jpg");JSONObject wrongDesc=null;
  try{
   writeHighResPng(misnamed,1200,800);
   long expectedCrc=crc(misnamed);
   wrongDesc=new JSONObject().put("uri",uri(misnamed).toString()).put("mime","image/jpeg").put("displayName","actually_png.jpg").put("type","image");
   String payload=AttachmentBatch.payload(context,wrongDesc);
   assertTrue(AttachmentSnapshots.isImagePayload(payload));
   assertEquals("image/png",wrongDesc.getString("mime"));
   assertEquals(expectedCrc,crc(AttachmentSnapshots.imageData(context,wrongDesc,payload).file));
  }finally{if(wrongDesc!=null)AttachmentSnapshots.discard(context,wrongDesc);misnamed.delete();}
 }

 @Test public void largeLosslessImageAboveOldSnapshotLimitStreamsWithoutError()throws Exception{
  File original=temporary(".png");JSONObject descriptor=null;
  try{
   // Noisy 1024x900 PNG is >2.5 MiB, exceeding old 2 MiB MAX_PAYLOAD_CHARS.
   writeNoisyLargePng(original,1024,900);
   assertTrue("Expected >2.2 MiB lossless PNG, got "+original.length(),original.length()>2_200_000L);
   long expectedCrc=crc(original);

   descriptor=AttachmentBatch.descriptor(context.getContentResolver(),uri(original));
   String payload=AttachmentBatch.payload(context,descriptor);
   assertTrue(AttachmentSnapshots.isImagePayload(payload));
   assertEquals(payload,AttachmentSnapshots.read(context,descriptor));
   FileAttachmentData data=AttachmentSnapshots.imageData(context,descriptor,payload);
   assertEquals(original.length(),data.size);
   assertEquals(expectedCrc,crc(data.file));

   // Original deleted: preview thumbnail decode from snapshot file and backup export still work losslessly.
   assertTrue(original.delete());
   Bitmap thumb=AttachmentBatch.decode(data.file,320);
   try{assertTrue(thumb.getWidth()>0&&thumb.getHeight()>0);}finally{thumb.recycle();}
  }finally{if(descriptor!=null)AttachmentSnapshots.discard(context,descriptor);original.delete();}
 }

 @Test public void imageSnapshotSurvivesBackupAndRespectsPruneAndFileUriRejection()throws Exception{
  File original=temporary(".png"),archive=temporary(".zip");JSONObject descriptor=null;JSONArray restored=null;
  try{
   writeHighResPng(original,1600,1200);
   long expectedCrc=crc(original);
   // Unshared file:// URI must still be rejected.
   JSONObject bad=new JSONObject().put("uri",Uri.fromFile(original).toString()).put("displayName","private.png").put("mime","image/png");
   try{AttachmentBatch.payload(context,bad);fail("file:// must be rejected");}
   catch(IOException expected){assertTrue(expected.getMessage().contains("附件地址无效"));}

   descriptor=AttachmentBatch.descriptor(context.getContentResolver(),uri(original));
   String payload=AttachmentBatch.payload(context,descriptor);
   File snapshot=AttachmentSnapshots.imageData(context,descriptor,payload).file;
   assertTrue(snapshot.isFile());
   assertTrue(original.delete());

   // Referenced .img snapshot must not be deleted by prune().
   long future=snapshot.lastModified()+AttachmentSnapshots.ORPHAN_GRACE_MILLIS+60_000L;
   JSONArray sessions=new JSONArray().put(new JSONObject().put("id","img-backup").put("messages",new JSONArray().put(new JSONObject().put("user",true).put("text","Image").put("attachments",new JSONArray().put(descriptor)))));
   assertEquals(0,AttachmentSnapshots.prune(context,Collections.singletonList(sessions.toString()),future));
   assertTrue(snapshot.isFile());

   // Backup export reads raw uncompressed bytes from .img snapshot and restores identically.
   assertEquals(0,ConversationBackup.exportTo(context,uri(archive),sessions.toString()));
   restored=ConversationBackup.importFrom(context,uri(archive));
   JSONObject file=restored.getJSONObject(0).getJSONArray("messages").getJSONObject(0).getJSONArray("attachments").getJSONObject(0);
   assertFalse(file.has("payloadSnapshotFile"));
   assertFalse(file.has("payloadSnapshot"));
   String restoredPayload=AttachmentBatch.payload(context,file);
   assertTrue(AttachmentSnapshots.isImagePayload(restoredPayload));
   assertEquals(expectedCrc,crc(AttachmentSnapshots.imageData(context,file,restoredPayload).file));
   AttachmentSnapshots.discard(context,file);
  }finally{
   if(restored!=null)ConversationBackup.discard(context,restored);
   if(descriptor!=null)AttachmentSnapshots.discard(context,descriptor);
   original.delete();archive.delete();
  }
 }
}
