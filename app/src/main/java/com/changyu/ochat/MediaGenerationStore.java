package com.changyu.ochat;

import android.content.Context;
import android.util.AtomicFile;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;

/** Jobs and result files are private to the app. Each metadata update is atomic. */
final class MediaGenerationStore {
    private static final Object LOCK = new Object();
    private final File root;

    MediaGenerationStore(Context context) {
        root = new File(context.getNoBackupFilesDir(), "generated-media");
    }

    static String newId() {
        return UUID.randomUUID().toString();
    }

    private File directory(String id) {
        if (id == null || id.length() != 36 || !id.matches("[a-f0-9]{8}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{12}")) {
            throw new IllegalArgumentException("无效的任务标识");
        }
        return new File(root, id);
    }

    /** Required fields: id, sessionId, createdAt (epoch ms). Never pass credentials. */
    void save(JSONObject job) throws IOException {
        synchronized (LOCK) {
            File dir = directory(job.optString("id"));
            if (!dir.isDirectory() && !dir.mkdirs()) throw new IOException("无法建立任务目录");
            AtomicFile metadata = new AtomicFile(new File(dir, "task.json"));
            FileOutputStream stream = null;
            try {
                byte[] data = job.toString().getBytes(StandardCharsets.UTF_8);
                if (data.length > MAX_METADATA_BYTES) throw new IOException("任务说明过长");
                stream = metadata.startWrite();
                stream.write(data);
                metadata.finishWrite(stream);
            } catch (IOException | RuntimeException e) {
                if (stream != null) metadata.failWrite(stream);
                throw e;
            }
        }
    }

    private static final int MAX_METADATA_BYTES = 1024 * 1024;
    JSONObject get(String id) {
        synchronized (LOCK) {
            AtomicFile file = new AtomicFile(new File(directory(id), "task.json"));
            try (FileInputStream input = file.openRead()) {
                long length = input.getChannel().size();
                if (length <= 0 || length > MAX_METADATA_BYTES) return null;
                byte[] bytes = new byte[(int) length];
                new java.io.DataInputStream(input).readFully(bytes);
                JSONObject record = new JSONObject(new String(bytes, StandardCharsets.UTF_8));
                return id.equals(record.optString("id")) ? record : null;
            } catch (IOException | JSONException e) {
                return null;
            }
        }
    }

    /** Returns newest first. A null sessionId lists jobs from all sessions. */
    List<JSONObject> list(String sessionId) {
        synchronized (LOCK) {
            File[] dirs = root.listFiles();
            if (dirs == null) return Collections.emptyList();
            List<JSONObject> result = new ArrayList<>();
            for (File dir : dirs) {
                if (!dir.isDirectory()) continue;
                JSONObject job;
                try { job = get(dir.getName()); }
                catch (IllegalArgumentException invalid) { continue; }
                if (job != null && (sessionId == null || sessionId.equals(job.optString("sessionId")))) {
                    result.add(job);
                }
            }
            result.sort(Comparator.comparingLong((JSONObject job) -> job.optLong("createdAt")).reversed());
            return result;
        }
    }

    /** Call save before passing this path to the network client. */
    File temporaryFile(String id) {
        return new File(directory(id), "output.part");
    }

    File resultFile(String id) {
        return new File(directory(id), "output.media");
    }

    /** Publish only after the network request has completed and the file has been validated. */
    void finish(String id) throws IOException {
        synchronized (LOCK) {
            File temp = temporaryFile(id);
            if (!temp.isFile() || temp.length() == 0) throw new IOException("生成结果为空");
            if (!temp.renameTo(resultFile(id))) throw new IOException("无法保存生成结果");
        }
    }

    void discardPartial(String id) {
        synchronized (LOCK) { temporaryFile(id).delete(); }
    }

    File referenceFile(String id, String fileName) throws IOException {
        if (fileName == null || !fileName.matches("ref_[0-9]{1,2}\\.img")) {
            throw new IOException("参考图标识无效");
        }
        return new File(directory(id), fileName);
    }

    org.json.JSONArray storeReferences(String id, List<JSONObject> descriptors, Context context) throws Exception {
        org.json.JSONArray saved = new org.json.JSONArray();
        if (descriptors == null || descriptors.isEmpty()) return saved;
        File dir = directory(id);
        synchronized (LOCK) {
            if (!dir.isDirectory() && !dir.mkdirs()) throw new IOException("无法建立任务目录");
        }
        int limit = Math.min(AttachmentBatch.MAX_COUNT, descriptors.size());
        for (int i = 0; i < limit; i++) {
            JSONObject descriptor = descriptors.get(i);
            if (descriptor == null) continue;
            String fileName = "ref_" + saved.length() + ".img";
            File target = referenceFile(id, fileName);
            String payload = AttachmentSnapshots.read(context, descriptor);
            if (payload == null) payload = AttachmentBatch.payload(context, descriptor);
            if (!AttachmentSnapshots.isImagePayload(payload)) {
                throw new IOException("参考图不是可识别的图片：" + descriptor.optString("displayName", "图片"));
            }
            FileAttachmentData source = AttachmentSnapshots.imageData(context, descriptor, payload);
            source.validate();
            copyFile(source.file, target);
            saved.put(new JSONObject()
                    .put("file", fileName)
                    .put("mime", source.mime)
                    .put("displayName", descriptor.optString("displayName", "reference_" + (saved.length() + 1))));
        }
        return saved;
    }

    org.json.JSONArray copyReferences(String sourceId, String targetId, org.json.JSONArray refs) throws IOException, JSONException {
        org.json.JSONArray copied = new org.json.JSONArray();
        if (refs == null || refs.length() == 0) return copied;
        File dir = directory(targetId);
        synchronized (LOCK) {
            if (!dir.isDirectory() && !dir.mkdirs()) throw new IOException("无法建立任务目录");
        }
        for (int i = 0; i < refs.length(); i++) {
            JSONObject item = refs.optJSONObject(i);
            if (item == null) continue;
            File source = referenceFile(sourceId, item.optString("file"));
            if (!source.isFile()) throw new IOException("原任务的参考图已不存在，请重新选择参考图");
            String fileName = "ref_" + copied.length() + ".img";
            copyFile(source, referenceFile(targetId, fileName));
            copied.put(new JSONObject()
                    .put("file", fileName)
                    .put("mime", item.optString("mime", "image/png"))
                    .put("displayName", item.optString("displayName", "reference_" + (copied.length() + 1))));
        }
        return copied;
    }

    List<MediaGenerationClient.ReferenceImage> loadReferences(String id, org.json.JSONArray refs) throws IOException {
        if (refs == null || refs.length() == 0) return Collections.emptyList();
        List<MediaGenerationClient.ReferenceImage> out = new ArrayList<>();
        for (int i = 0; i < refs.length(); i++) {
            JSONObject item = refs.optJSONObject(i);
            if (item == null) continue;
            File file = referenceFile(id, item.optString("file"));
            if (!file.isFile()) throw new IOException("参考图文件已缺失，请重新添加");
            String mime = AttachmentBatch.resolveImageMime(file, item.optString("mime"), item.optString("displayName"));
            if (!mime.startsWith("image/")) throw new IOException("参考图格式无效");
            out.add(new MediaGenerationClient.ReferenceImage(file, mime, item.optString("displayName")));
        }
        return out;
    }

    File composeImageFile(String id, String fileName) throws IOException {
        if (fileName == null || !fileName.matches("src_[0-9]{1,3}\\.img")) {
            throw new IOException("素材图片标识无效");
        }
        return new File(directory(id), fileName);
    }

    File composeVideoFile(String id) {
        return new File(directory(id), "source.vid");
    }

    org.json.JSONArray storeComposeImages(String id, List<File> sources) throws IOException {
        org.json.JSONArray saved = new org.json.JSONArray();
        if (sources == null || sources.isEmpty()) throw new IOException("请至少选择 1 张图片");
        File dir = directory(id);
        synchronized (LOCK) {
            if (!dir.isDirectory() && !dir.mkdirs()) throw new IOException("无法建立任务目录");
        }
        int limit = Math.min(MediaComposeEngine.MAX_GIF_FRAMES, sources.size());
        for (int i = 0; i < limit; i++) {
            File src = sources.get(i);
            if (src == null || !src.isFile()) throw new IOException("素材图片不存在");
            String fileName = "src_" + saved.length() + ".img";
            copyFile(src, composeImageFile(id, fileName));
            saved.put(fileName);
        }
        return saved;
    }

    List<File> loadComposeImages(String id, org.json.JSONArray names) throws IOException {
        if (names == null || names.length() == 0) throw new IOException("任务素材列表为空");
        List<File> out = new ArrayList<>(names.length());
        for (int i = 0; i < names.length(); i++) {
            File file = composeImageFile(id, names.optString(i));
            if (!file.isFile()) throw new IOException("素材图片已缺失，请重新选择");
            out.add(file);
        }
        return out;
    }

    void storeComposeVideo(String id, Context context, File localFile, android.net.Uri uri) throws IOException {
        File dir = directory(id);
        synchronized (LOCK) {
            if (!dir.isDirectory() && !dir.mkdirs()) throw new IOException("无法建立任务目录");
        }
        File target = composeVideoFile(id);
        if (localFile != null && localFile.isFile()) {
            copyFile(localFile, target);
            return;
        }
        if (uri == null || context == null) throw new IOException("视频源文件无效");
        try (java.io.InputStream in = context.getContentResolver().openInputStream(uri);
             FileOutputStream out = new FileOutputStream(target)) {
            if (in == null) throw new IOException("无法读取所选视频");
            byte[] buffer = new byte[32768];
            long total = 0;
            int count;
            while ((count = in.read(buffer)) != -1) {
                total += count;
                if (total > MediaHttp.VIDEO_LIMIT) throw new IOException("视频文件超过大小限制（256 MB）");
                out.write(buffer, 0, count);
            }
            if (total == 0) throw new IOException("所选视频文件为空");
        } catch (SecurityException e) {
            throw new IOException("没有读取所选视频的权限", e);
        }
    }

    private static void copyFile(File source, File target) throws IOException {
        try (FileInputStream in = new FileInputStream(source); FileOutputStream out = new FileOutputStream(target)) {
            byte[] buffer = new byte[16384];
            int count;
            while ((count = in.read(buffer)) != -1) out.write(buffer, 0, count);
        }
    }

    void delete(String id) throws IOException {
        synchronized (LOCK) {
            File dir = directory(id);
            if (!dir.exists()) return;
            File[] files = dir.listFiles();
            if (files == null) throw new IOException("无法读取任务目录");
            // Keep the job visible if deleting its media fails, so deletion can be retried.
            for (File file : files) {
                if (!file.getName().startsWith("task.json") && !file.delete()) {
                    throw new IOException("无法删除生成文件");
                }
            }
            new AtomicFile(new File(dir, "task.json")).delete();
            if (!dir.delete()) throw new IOException("无法删除任务目录");
        }
    }
}
