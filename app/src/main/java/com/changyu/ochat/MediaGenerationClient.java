package com.changyu.ochat;

import java.io.File;
import java.io.IOException;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeUnit;
import okhttp3.HttpUrl;
import okhttp3.MediaType;
import okhttp3.MultipartBody;
import okhttp3.RequestBody;
import org.json.JSONArray;
import org.json.JSONObject;

/** Generates one artifact on a worker thread; durable progress is reported before polling or downloading. */
final class MediaGenerationClient {
    interface Progress {
        void update(String remoteId, String status) throws Exception;
    }

    /** Lossless local reference image streamed directly to image/video generation endpoints. */
    static final class ReferenceImage {
        final FileAttachmentData data;
        final String displayName;

        ReferenceImage(File file, String mime, String displayName) {
            this(new FileAttachmentData(file, mime, false), displayName);
        }

        ReferenceImage(FileAttachmentData data, String displayName) {
            this.data = data.base64();
            this.displayName = displayName == null ? "" : displayName;
        }
    }

    static String generate(JSONObject provider, String model, String prompt, boolean video, String size,
                           int seconds, String resumeId, File destination, ChatApiClient.CancellationHandle cancel,
                           Progress progress) throws Exception {
        return generate(provider, model, prompt, video, size, seconds, resumeId, destination,
                Collections.emptyList(), cancel, progress);
    }

    static String generate(JSONObject provider, String model, String prompt, boolean video, String size,
                           int seconds, String resumeId, File destination, List<ReferenceImage> references,
                           ChatApiClient.CancellationHandle cancel, Progress progress) throws Exception {
        String base = provider.optString("api").trim();
        String protocol = provider.optString("protocol", ChatApiClient.CHAT_COMPLETIONS);
        String key = provider.optString("apiKey");
        if (model == null || model.trim().isEmpty()) throw new IOException("请选择生成模型");
        if (prompt == null || prompt.trim().isEmpty()) throw new IOException("请输入提示词");
        List<ReferenceImage> refs = references == null ? Collections.emptyList() : references;
        MediaHttp http = new MediaHttp(base, key, protocol, cancel);
        try {
            http.check();
            if (ChatApiClient.GEMINI.equals(protocol)) {
                return GeminiMediaClient.run(http, base, model.trim(), prompt, video, size, seconds,
                        resumeId, destination, refs, progress);
            }
            if (!ChatApiClient.CHAT_COMPLETIONS.equals(protocol) && !ChatApiClient.RESPONSES.equals(protocol))
                throw new IOException("该供应商协议不支持媒体生成");
            String root = apiRoot(base);
            if (video) {
                if ("api.openai.com".equals(HttpUrl.get(root).host()))
                    throw new IOException("OpenAI 官方视频接口已停用，请选用支持视频生成的供应商");
                if (refs.size() > 1)
                    throw new IOException("OpenAI 兼容视频接口最多支持 1 张参考图，请减少参考图或改用 Gemini 协议");
                return video(http, root, model.trim(), prompt, size, seconds, resumeId, refs, destination, progress);
            }
            JSONObject result = refs.isEmpty()
                    ? generateTextImage(http, root, model.trim(), prompt, size)
                    : editWithReferences(http, root, model.trim(), prompt, size, refs);
            if (result.has("error") && !result.isNull("error")) throw new IOException(ApiFailure.provider(result));
            JSONArray results = result.optJSONArray("data");
            JSONObject image = results == null ? null : results.optJSONObject(0);
            if (image == null) throw new IOException("接口未返回生成的图片");
            progress.update("", "正在保存图片");
            if (!image.isNull("b64_json") && !image.optString("b64_json").isEmpty())
                return http.base64(image.getString("b64_json"), "image/png", destination);
            if (!image.isNull("url") && !image.optString("url").isEmpty())
                return http.download(image.getString("url"), destination, false);
            throw new IOException("接口未返回图片内容或下载地址");
        } catch (IOException failure) {
            http.check();
            throw new IOException(ApiFailure.safe(failure.getMessage(), key), failure);
        }
    }

    private static JSONObject generateTextImage(MediaHttp http, String root, String model, String prompt,
                                                String size) throws Exception {
        JSONObject body = new JSONObject().put("model", model).put("prompt", prompt).put("n", 1);
        if (size != null && !size.isEmpty() && !"auto".equals(size)) body.put("size", size);
        return http.json(root + "/images/generations", body);
    }

    private static JSONObject editWithReferences(MediaHttp http, String root, String model, String prompt,
                                                 String size, List<ReferenceImage> refs) throws Exception {
        MultipartBody.Builder form = new MultipartBody.Builder().setType(MultipartBody.FORM)
                .addFormDataPart("model", model)
                .addFormDataPart("prompt", prompt)
                .addFormDataPart("n", "1");
        if (size != null && !size.isEmpty() && !"auto".equals(size)) {
            form.addFormDataPart("size", size);
        }
        // Single-image edits use "image" for maximum gateway compatibility; multi-image edits use "image[]".
        String fieldName = refs.size() == 1 ? "image" : "image[]";
        for (int i = 0; i < refs.size(); i++) {
            ReferenceImage ref = refs.get(i);
            ref.data.validate();
            MediaType mediaType = MediaType.parse(ref.data.mime);
            if (mediaType == null) throw new IOException("参考图格式无效：" + ref.data.mime);
            String filename = referenceFilename(ref.displayName, ref.data.mime, i + 1);
            form.addFormDataPart(fieldName, filename, RequestBody.create(ref.data.file, mediaType));
        }
        return http.requestJson(root + "/images/edits", form.build());
    }

    static String referenceFilename(String displayName, String mime, int index) {
        String ext = extensionForMime(mime);
        String base = displayName == null ? "" : displayName.trim();
        base = base.replaceAll("[\\\\/\"\\r\\n\\t]", "_").trim();
        int dot = base.lastIndexOf('.');
        if (dot > 0) base = base.substring(0, dot).trim();
        if (base.isEmpty()) base = "reference_" + index;
        if (base.length() > 64) base = base.substring(0, 64);
        return base + ext;
    }

    private static String extensionForMime(String mime) {
        String m = mime == null ? "" : mime.toLowerCase(Locale.ROOT);
        if ("image/jpeg".equals(m)) return ".jpg";
        if ("image/webp".equals(m)) return ".webp";
        if ("image/gif".equals(m)) return ".gif";
        if ("image/bmp".equals(m)) return ".bmp";
        if ("image/avif".equals(m)) return ".avif";
        if ("image/heic".equals(m)) return ".heic";
        if ("image/heif".equals(m)) return ".heif";
        if ("image/tiff".equals(m)) return ".tif";
        return ".png";
    }

    private static String video(MediaHttp http, String root, String model, String prompt, String size,
                                int seconds, String remote, List<ReferenceImage> refs, File destination,
                                Progress progress) throws Exception {
        String endpoint = root + "/videos";
        JSONObject job;
        if (remote == null || remote.isEmpty()) {
            MultipartBody.Builder form = new MultipartBody.Builder().setType(MultipartBody.FORM)
                    .addFormDataPart("model", model).addFormDataPart("prompt", prompt);
            if (size != null && !size.isEmpty() && !"auto".equals(size)) form.addFormDataPart("size", size);
            if (seconds > 0) form.addFormDataPart("seconds", Integer.toString(seconds));
            if (refs != null && !refs.isEmpty()) {
                ReferenceImage ref = refs.get(0);
                ref.data.validate();
                MediaType mediaType = MediaType.parse(ref.data.mime);
                if (mediaType == null) throw new IOException("参考图格式无效：" + ref.data.mime);
                String filename = referenceFilename(ref.displayName, ref.data.mime, 1);
                form.addFormDataPart("input_reference", filename, RequestBody.create(ref.data.file, mediaType));
            }
            job = http.requestJson(endpoint, form.build());
            if (job.has("error") && !job.isNull("error")) throw new IOException(ApiFailure.provider(job));
            remote = job.optString("id");
        } else {
            job = null;
        }
        if (remote == null || !remote.matches("[A-Za-z0-9_~-][A-Za-z0-9_.~-]{0,255}"))
            throw new IOException("视频任务编号无效");
        String statusUrl = endpoint + "/" + remote;
        long deadline = System.nanoTime() + TimeUnit.MINUTES.toNanos(30);
        progress.update(remote, "正在查询视频任务");
        while (true) {
            if (job == null) job = http.json(statusUrl, null);
            if (job.has("error") && !job.isNull("error")) throw new IOException(ApiFailure.provider(job));
            String status = job.optString("status");
            if ("completed".equals(status)) {
                progress.update(remote, "正在下载视频");
                return http.download(statusUrl + "/content", destination, true);
            }
            if (!"queued".equals(status) && !"in_progress".equals(status))
                throw new IOException("视频任务未完成（" + ApiFailure.safe(status, "") + "）");
            int percent = job.optInt("progress", -1);
            String message = "queued".equals(status) ? "视频排队中" : "正在生成视频";
            if (percent >= 0 && percent <= 100) message += " · " + percent + "%";
            progress.update(remote, message);
            if (System.nanoTime() >= deadline) throw new IOException("等待视频超时，可继续查询原任务");
            http.pause();
            job = null;
        }
    }

    private static String apiRoot(String base) {
        return base.replaceFirst("[?#].*$", "").replaceAll("/+$", "")
                .replaceFirst("/(?:chat/completions|responses|images/generations|images/edits|videos)$", "");
    }

    private MediaGenerationClient() {}
}
