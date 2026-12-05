package com.changyu.ochat;

import android.content.*;
import android.graphics.*;
import android.net.Uri;
import android.provider.OpenableColumns;
import android.util.Base64;
import org.json.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;

/** URI-only persistence. Payloads exist only while preparing/sending a request. */
final class AttachmentBatch {
 static final int MAX_COUNT=10;
 static List<Uri> collect(Intent data){
  LinkedHashSet<Uri> out=new LinkedHashSet<>();
  if(data!=null){if(data.getData()!=null)out.add(data.getData());ClipData clip=data.getClipData();if(clip!=null)for(int i=0;i<clip.getItemCount();i++){Uri u=clip.getItemAt(i).getUri();if(u!=null)out.add(u);}}
  return new ArrayList<>(out);
 }
 static JSONObject descriptor(ContentResolver resolver,Uri uri)throws JSONException{
  String mime=resolver.getType(uri),name="附件";if(mime==null)mime="application/octet-stream";
  try(android.database.Cursor c=resolver.query(uri,new String[]{OpenableColumns.DISPLAY_NAME},null,null,null)){if(c!=null&&c.moveToFirst()){int i=c.getColumnIndex(OpenableColumns.DISPLAY_NAME);if(i>=0&&!c.isNull(i))name=c.getString(i);}}catch(Exception ignored){}
  mime=normalizedMime(mime,name);
  return new JSONObject().put("id",UUID.randomUUID().toString()).put("uri",uri.toString()).put("mime",mime).put("displayName",name).put("type",mime.startsWith("image/")?"image":mime.startsWith("text/")||mime.contains("csv")?"text":"document");
 }
 static String attachmentKey(JSONObject descriptor){
  if(descriptor==null)return "";
  String id=descriptor.optString("id");
  return id.isEmpty()?descriptor.optString("uri"):id;
 }
 static String ensureKey(JSONObject descriptor)throws JSONException{
  String id=descriptor.optString("id");
  if(id.isEmpty()){id=UUID.randomUUID().toString();descriptor.put("id",id);}
  return id;
 }
 static String uniqueFilename(String filename,String mime,Set<String> used){
  String name=filename==null?"":filename.trim();
  boolean pdf="application/pdf".equalsIgnoreCase(mime);
  if(name.isEmpty())name=pdf?"attachment.pdf":"attachment";
  else if(pdf&&!name.toLowerCase(Locale.ROOT).endsWith(".pdf"))name+=".pdf";
  if(used==null)return name;
  if(used.add(name.toLowerCase(Locale.ROOT)))return name;
  int dot=name.lastIndexOf('.');
  String stem=dot>0?name.substring(0,dot):name;
  String ext=dot>0?name.substring(dot):"";
  for(int i=2;;i++){
   String candidate=stem+" ("+i+")"+ext;
   if(used.add(candidate.toLowerCase(Locale.ROOT)))return candidate;
  }
 }
 static Bitmap decode(ContentResolver resolver,Uri uri,int max)throws IOException{
  BitmapFactory.Options o=new BitmapFactory.Options();o.inJustDecodeBounds=true;
  try(InputStream in=resolver.openInputStream(uri)){BitmapFactory.decodeStream(in,null,o);}
  if(o.outWidth<=0||o.outHeight<=0)throw new IOException("图片无法解码");
  int sample=1;while(o.outWidth/sample>max||o.outHeight/sample>max)sample*=2;
  o.inJustDecodeBounds=false;o.inSampleSize=sample;
  try(InputStream in=resolver.openInputStream(uri)){Bitmap b=BitmapFactory.decodeStream(in,null,o);if(b==null)throw new IOException("图片无法解码");return b;}
 }
 static Bitmap decode(File file,int max)throws IOException{
  BitmapFactory.Options o=new BitmapFactory.Options();o.inJustDecodeBounds=true;
  BitmapFactory.decodeFile(file.getPath(),o);
  if(o.outWidth<=0||o.outHeight<=0)throw new IOException("图片无法解码");
  int sample=1;while(o.outWidth/sample>max||o.outHeight/sample>max)sample*=2;
  o.inJustDecodeBounds=false;o.inSampleSize=sample;
  Bitmap b=BitmapFactory.decodeFile(file.getPath(),o);if(b==null)throw new IOException("图片无法解码");return b;
 }
 static String payload(Context context,JSONObject d)throws Exception{
  Uri uri=Uri.parse(d.optString("uri"));if(!"content".equals(uri.getScheme()))throw new IOException("附件地址无效");
  String mime=d.optString("mime"),name=d.optString("displayName");
  if(isPdf(mime,name)){try(InputStream input=context.getContentResolver().openInputStream(uri)){return AttachmentSnapshots.capturePdf(context,d,input);}}
  if(isRasterImage(mime,name)){try(InputStream input=context.getContentResolver().openInputStream(uri)){return AttachmentSnapshots.captureImage(context,d,input);}}
  if(!isSvg(mime,name)&&!isOfficeOrTextDocument(mime,name)&&!mime.contains("csv")){
   try(InputStream input=context.getContentResolver().openInputStream(uri)){
    if(input==null)throw new IOException("文件不可读取");
    BufferedInputStream source=new BufferedInputStream(input);source.mark(1024);
    byte[] header=new byte[1024];int length=0,count;
    while(length<header.length&&(count=source.read(header,length,header.length-length))!=-1){if(Thread.currentThread().isInterrupted())throw new InterruptedIOException("附件读取已取消");length+=count;}
    source.reset();
    if(new String(header,0,length,StandardCharsets.ISO_8859_1).contains("%PDF-")){
     d.put("mime","application/pdf").put("type","document");
     return AttachmentSnapshots.capturePdf(context,d,source);
    }
    String sniffed=sniffImageMime(header,length,"","");
    if(sniffed.startsWith("image/")){
     d.put("mime",sniffed).put("type","image");
     return AttachmentSnapshots.captureImage(context,d,source);
    }
   }
  }
  return payload(context.getContentResolver(),d);
 }
 static String payload(ContentResolver resolver,JSONObject d)throws Exception{
  Uri u=Uri.parse(d.optString("uri"));if(!"content".equals(u.getScheme()))throw new IOException("附件地址无效");
  String mime=d.optString("mime"),name=d.optString("displayName");
  // Prefer PDF identification before a provider's generic or inaccurate text MIME.
  if(isPdf(mime,name)){try(InputStream input=resolver.openInputStream(u)){return pdfPayload(input);}}
  if(isRasterImage(mime,name)){try(InputStream input=resolver.openInputStream(u)){return imagePayload(input,mime,name);}}
  if(isSvg(mime,name)||isOfficeOrTextDocument(mime,name)||mime.contains("csv")){
   try(InputStream input=resolver.openInputStream(u)){
    String text=extractDocumentText(input,mime,name);
    if(text.trim().isEmpty())throw new IOException("文件中未提取到可发送的文字："+name);
    return text;
   }
  }
  try(InputStream input=resolver.openInputStream(u)){
   if(input==null)throw new IOException("文件不可读取");
   BufferedInputStream source=new BufferedInputStream(input);source.mark(1024);
   byte[] header=new byte[1024];int length=0,count;
   while(length<header.length&&(count=source.read(header,length,header.length-length))!=-1){if(Thread.currentThread().isInterrupted())throw new InterruptedIOException("附件读取已取消");length+=count;}
   source.reset();
   if(new String(header,0,length,StandardCharsets.ISO_8859_1).contains("%PDF-"))return pdfPayload(source);
   String sniffed=sniffImageMime(header,length,"","");
   if(sniffed.startsWith("image/"))return imagePayload(source,sniffed,name);
  }
  throw new IOException("不支持直接发送此格式："+name+"。请使用 PDF、图片或可读取的文本文档。");
 }
 /** Encodes the unchanged original image bytes without resizing or recompression. */
 static String imagePayload(InputStream input,String mime,String name)throws IOException{
  if(input==null)throw new IOException("图片不可读取");
  BufferedInputStream in=new BufferedInputStream(input);in.mark(64);
  byte[] header=new byte[64];int length=0,count;
  while(length<header.length&&(count=in.read(header,length,header.length-length))!=-1){if(Thread.currentThread().isInterrupted())throw new InterruptedIOException("附件读取已取消");length+=count;}
  if(length==0)throw new IOException("图片文件为空");
  String actualMime=sniffImageMime(header,length,mime,name);
  if(!actualMime.startsWith("image/")||isSvg(actualMime,name))throw new IOException("文件不是可识别的图片格式");
  in.reset();ByteArrayOutputStream bytes=new ByteArrayOutputStream();bytes.write(("data:"+actualMime+";base64,").getBytes(StandardCharsets.US_ASCII));
  try(android.util.Base64OutputStream encoded=new android.util.Base64OutputStream(bytes,Base64.NO_WRAP|Base64.NO_CLOSE)){
   byte[] buffer=new byte[16384];while((count=in.read(buffer))!=-1){if(Thread.currentThread().isInterrupted())throw new InterruptedIOException("附件读取已取消");encoded.write(buffer,0,count);}
  }
  return bytes.toString(StandardCharsets.US_ASCII.name());
 }
 /** Encodes the unchanged PDF, including scanned page images, without retaining a raw file copy. */
 static String pdfPayload(InputStream input)throws IOException{
  if(input==null)throw new IOException("文件不可读取");
  BufferedInputStream in=new BufferedInputStream(input);in.mark(1024);
  byte[] header=new byte[1024];int length=0,count;
  while(length<header.length&&(count=in.read(header,length,header.length-length))!=-1){if(Thread.currentThread().isInterrupted())throw new InterruptedIOException("附件读取已取消");length+=count;}
  if(!new String(header,0,length,StandardCharsets.ISO_8859_1).contains("%PDF-"))throw new IOException("文件不是可识别的 PDF，请检查格式或重新导出");
  in.reset();ByteArrayOutputStream bytes=new ByteArrayOutputStream();bytes.write("data:application/pdf;base64,".getBytes(StandardCharsets.US_ASCII));
  try(android.util.Base64OutputStream encoded=new android.util.Base64OutputStream(bytes,Base64.NO_WRAP|Base64.NO_CLOSE)){
   byte[] buffer=new byte[16384];while((count=in.read(buffer))!=-1){if(Thread.currentThread().isInterrupted())throw new InterruptedIOException("附件读取已取消");encoded.write(buffer,0,count);}
  }
  return bytes.toString(StandardCharsets.US_ASCII.name());
 }
 static boolean isPdf(String mime,String name){return "application/pdf".equalsIgnoreCase(mime)||(name!=null&&name.toLowerCase(Locale.ROOT).endsWith(".pdf"));}
 static boolean isSvg(String mime,String name){String m=mime==null?"":mime.toLowerCase(Locale.ROOT),n=name==null?"":name.toLowerCase(Locale.ROOT);return "image/svg+xml".equals(m)||n.endsWith(".svg");}
 static boolean isRasterImage(String mime,String name){
  if(isSvg(mime,name))return false;
  String m=mime==null?"":mime.toLowerCase(Locale.ROOT),n=name==null?"":name.toLowerCase(Locale.ROOT);
  return m.startsWith("image/")||n.matches(".*\\.(png|jpe?g|webp|gif|bmp|avif|heic|heif|tiff?)$");
 }
 static String resolveImageMime(File file,String fallbackMime,String name)throws IOException{
  byte[] header=new byte[64];int count=0,n;
  try(InputStream in=new FileInputStream(file)){
   while(count<header.length&&(n=in.read(header,count,header.length-count))!=-1)count+=n;
  }
  if(count==0)throw new IOException("图片文件为空");
  return sniffImageMime(header,count,fallbackMime,name);
 }
 static String sniffImageMime(byte[] h,int len,String fallbackMime,String name){
  if(len>=8&&(h[0]&255)==0x89&&h[1]=='P'&&h[2]=='N'&&h[3]=='G'&&h[4]==0x0d&&h[5]==0x0a&&h[6]==0x1a&&h[7]==0x0a)return "image/png";
  if(len>=3&&(h[0]&255)==0xff&&(h[1]&255)==0xd8&&(h[2]&255)==0xff)return "image/jpeg";
  if(len>=6&&h[0]=='G'&&h[1]=='I'&&h[2]=='F'&&h[3]=='8'&&(h[4]=='7'||h[4]=='9')&&h[5]=='a')return "image/gif";
  if(len>=12&&h[0]=='R'&&h[1]=='I'&&h[2]=='F'&&h[3]=='F'&&h[8]=='W'&&h[9]=='E'&&h[10]=='B'&&h[11]=='P')return "image/webp";
  if(len>=2&&h[0]=='B'&&h[1]=='M')return "image/bmp";
  if(len>=4&&((h[0]=='I'&&h[1]=='I'&&h[2]==42&&h[3]==0)||(h[0]=='M'&&h[1]=='M'&&h[2]==0&&h[3]==42)))return "image/tiff";
  if(len>=12&&h[4]=='f'&&h[5]=='t'&&h[6]=='y'&&h[7]=='p'){
   String brand=new String(h,8,4,StandardCharsets.US_ASCII).toLowerCase(Locale.ROOT);
   if("avif".equals(brand)||"avis".equals(brand))return "image/avif";
   if("heic".equals(brand)||"heix".equals(brand)||"hevc".equals(brand)||"hevx".equals(brand))return "image/heic";
   if("mif1".equals(brand)||"msf1".equals(brand)||"heif".equals(brand)){
    int boxSize=((h[0]&255)<<24)|((h[1]&255)<<16)|((h[2]&255)<<8)|(h[3]&255);
    int limit=boxSize>=16?Math.min(len,boxSize):len;
    for(int off=16;off+4<=limit;off+=4){
     String compat=new String(h,off,4,StandardCharsets.US_ASCII).toLowerCase(Locale.ROOT);
     if("avif".equals(compat)||"avis".equals(compat))return "image/avif";
     if("heic".equals(compat)||"heix".equals(compat)||"hevc".equals(compat)||"hevx".equals(compat))return "image/heic";
    }
    return "image/heif";
   }
  }
  String fallback=normalizedMime(fallbackMime,name);
  if(fallback.startsWith("image/")&&!"image/*".equals(fallback)&&!isSvg(fallback,name))return fallback;
  return "";
 }
 static boolean isOfficeOrTextDocument(String mime,String name){String m=mime==null?"":mime.toLowerCase(Locale.ROOT),n=name==null?"":name.toLowerCase(Locale.ROOT);return m.startsWith("text/")||m.contains("json")||m.contains("xml")||m.contains("rtf")||m.contains("wordprocessingml")||m.contains("presentationml")||m.contains("spreadsheetml")||m.contains("msword")||m.contains("ms-excel")||m.contains("ms-powerpoint")||n.endsWith(".docx")||n.endsWith(".pptx")||n.endsWith(".xlsx")||n.endsWith(".doc")||n.endsWith(".ppt")||n.endsWith(".xls")||n.endsWith(".rtf")||n.endsWith(".md")||n.endsWith(".html")||n.endsWith(".xml")||n.endsWith(".json");}
 static String extractDocumentText(byte[] bytes,String mime,String name)throws IOException{return extractDocumentText(new ByteArrayInputStream(bytes),mime,name);}
 /** The caller owns and closes input. Text extraction never loads the entire document into memory. */
 static String extractDocumentText(InputStream input,String mime,String name)throws IOException{return DocumentText.extract(input,mime,name);}
 private static final String FAILURE_PREFIX="\u0000OChatAttachmentError:";
 static String failure(String message){return FAILURE_PREFIX+(message==null?"附件读取失败":message);}
 static boolean isFailure(String payload){return payload!=null&&payload.startsWith(FAILURE_PREFIX);}
 static String failureMessage(String payload){return isFailure(payload)?payload.substring(FAILURE_PREFIX.length()):"";}
 /** A plain-text document can itself start with "data:" or contain a complete data URI. */
 private static String embeddedMime(String payload){
  if(payload==null||!payload.startsWith("data:"))return "";
  int semi=payload.indexOf(';'),comma=payload.indexOf(',');
  if(semi<=5||semi>128||comma!=semi+7||comma+1>=payload.length()||!";base64".equals(payload.substring(semi,comma)))return "";
  String mime=payload.substring(5,semi).toLowerCase(Locale.ROOT);
  return mime.matches("[a-z0-9!#$&^_.+-]+/[a-z0-9!#$&^_.+-]+")?mime:"";
 }
 private static String binaryMime(JSONObject descriptor,String payload){
  String encoded=embeddedMime(payload);if(encoded.isEmpty())return "";
  String mime=descriptor.optString("mime").toLowerCase(Locale.ROOT),name=descriptor.optString("displayName");
  if(isPdf(mime,name))return encoded;
  if(isOfficeOrTextDocument(mime,name)||mime.contains("csv")){
   // Preserve legacy explicit Office file snapshots; newly extracted Office text remains text.
   boolean rawOffice=encoded.equals(mime)&&(mime.contains("wordprocessingml")||mime.contains("presentationml")||mime.contains("spreadsheetml")||mime.contains("msword")||mime.contains("ms-excel")||mime.contains("ms-powerpoint"));
   if(!rawOffice)return "";
  }
  return encoded;
 }
 static int estimatedBytes(JSONObject descriptor,String payload){return payload==null?0:binaryMime(descriptor,payload).isEmpty()?payload.getBytes(StandardCharsets.UTF_8).length:encodedBytes(payload);}
 static int estimatedBytes(String payload){return payload==null?0:embeddedMime(payload).isEmpty()?payload.getBytes(StandardCharsets.UTF_8).length:encodedBytes(payload);}
 private static int encodedBytes(String payload){int count=payload.length()-payload.indexOf(',')-1,padding=payload.endsWith("==")?2:payload.endsWith("=")?1:0;return Math.max(0,count*3/4-padding);}
 static JSONArray content(String text,List<JSONObject> descriptors,List<String> payloads,String protocol)throws JSONException{
  if(descriptors.size()>MAX_COUNT)throw new JSONException("最多添加 10 个附件");
  if(payloads.size()!=descriptors.size())throw new JSONException("附件准备未完成，请重新选择文件");
  JSONArray content=new JSONArray().put(new JSONObject().put("type","text").put("text",text));
  for(int i=0;i<descriptors.size();i++){String payload=payloads.get(i);if(payload==null||isFailure(payload))throw new JSONException(payload==null?"附件准备未完成":failureMessage(payload));content.put(part(descriptors.get(i),payload,protocol));}
  return content;
 }
 static JSONArray contentForProtocol(String text,List<JSONObject> descriptors,List<String> payloads,String protocol)throws JSONException{return content(text,descriptors,payloads,protocol);}
 static String normalizedMime(String mime,String name){
  String m=mime==null?"":mime.trim().toLowerCase(Locale.ROOT);
  if("image/jpg".equals(m))m="image/jpeg";
  if(m.isEmpty()||"application/octet-stream".equals(m)||"image/*".equals(m)){
   String n=name==null?"":name.toLowerCase(Locale.ROOT);
   String ext=n.contains(".")?n.substring(n.lastIndexOf('.')+1):"";
   if(Arrays.asList("txt","log","md","kt","kts","java","py","js","ts","tsx","jsx","css","c","cpp","h","rs","go","sh","sql","yaml","yml","toml","ini").contains(ext))return "text/plain";
   if("jpg".equals(ext)||"jpeg".equals(ext))return "image/jpeg";
   if("png".equals(ext))return "image/png";
   if("webp".equals(ext))return "image/webp";
   if("gif".equals(ext))return "image/gif";
   if("bmp".equals(ext))return "image/bmp";
   if("heic".equals(ext))return "image/heic";
   if("heif".equals(ext))return "image/heif";
   if("avif".equals(ext))return "image/avif";
   if("tif".equals(ext)||"tiff".equals(ext))return "image/tiff";
   if("svg".equals(ext))return "image/svg+xml";
   try{
    android.webkit.MimeTypeMap map=android.webkit.MimeTypeMap.getSingleton();
    String guessed=map==null?null:map.getMimeTypeFromExtension(ext);
    if(guessed!=null){
     guessed=guessed.toLowerCase(Locale.ROOT);
     return "image/jpg".equals(guessed)?"image/jpeg":guessed;
    }
   }catch(RuntimeException ignored){}
   if(n.endsWith(".pdf"))return "application/pdf";if(n.endsWith(".txt"))return "text/plain";if(n.endsWith(".md"))return "text/markdown";if(n.endsWith(".csv"))return "text/csv";if(n.endsWith(".json"))return "application/json";if(n.endsWith(".docx"))return "application/vnd.openxmlformats-officedocument.wordprocessingml.document";
  }
  return m.isEmpty()?"application/octet-stream":m;
 }
 static JSONObject part(Context context,JSONObject descriptor,String payload,String protocol)throws Exception{
  if(AttachmentSnapshots.isPdfPayload(payload)){
   FileAttachmentData data=AttachmentSnapshots.pdfData(context,payload);String name=descriptor.optString("displayName","attachment.pdf");
   if(ChatApiClient.RESPONSES.equals(protocol))return new JSONObject().put("type","input_file").put("filename",name).put("file_data",data);
   return new JSONObject().put("type","file").put("file",new JSONObject().put("filename",name).put("file_data",data));
  }
  if(AttachmentSnapshots.isImagePayload(payload)){
   FileAttachmentData data=AttachmentSnapshots.imageData(context,descriptor,payload);
   return new JSONObject().put("type","image_url").put("image_url",new JSONObject().put("url",data));
  }
  return part(descriptor,payload,protocol);
 }
 static JSONObject part(JSONObject descriptor,String payload)throws JSONException{return part(descriptor,payload,"responses");}
 static JSONObject part(JSONObject descriptor,String payload,String protocol)throws JSONException{
  String mime=binaryMime(descriptor,payload);
  if(mime.startsWith("image/"))return new JSONObject().put("type","image_url").put("image_url",new JSONObject().put("url",payload));
  if(!mime.isEmpty()){String filename=descriptor.optString("displayName","attachment");if("responses".equals(protocol))return new JSONObject().put("type","input_file").put("file_data",payload).put("filename",filename);if("application/pdf".equals(mime))return new JSONObject().put("type","file").put("file",new JSONObject().put("file_data",payload).put("filename",filename));return new JSONObject().put("type","text").put("text","该文件需 Responses API 才能作为文件输入："+filename);}
  return new JSONObject().put("type","text").put("text",payload);
 }
 static JSONArray content(String text,List<JSONObject> descriptors,List<String> payloads)throws JSONException{return content(text,descriptors,payloads,ChatApiClient.RESPONSES);}
}
