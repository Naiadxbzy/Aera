package com.changyu.ochat;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Prompt-planning instruction and response parser for AI-driven image tool calls. */
final class ImageToolPrompt {
    private static final Pattern FENCE = Pattern.compile("```(?:json|JSON)?\\s*([\\s\\S]*?)```");
    private static final Pattern PROMPT_PREFIX = Pattern.compile("^(?:(?:image\\s*)?prompt|提示词|生图提示词)\\s*[:：]\\s*", Pattern.CASE_INSENSITIVE);

    static final class Plan {
        final String prompt;
        final String aspectRatio;
        final String reply;
        final boolean structured;

        Plan(String prompt, String aspectRatio, String reply, boolean structured) {
            this.prompt = prompt;
            this.aspectRatio = aspectRatio;
            this.reply = reply;
            this.structured = structured;
        }
    }

    static JSONArray prepareHistory(JSONArray history, String targetModel, String userSize) throws JSONException {
        return prepareHistory(history, targetModel, userSize, 0, ImageToolConfig.MEDIA_IMAGE);
    }

    static JSONArray prepareHistory(JSONArray history, String targetModel, String userSize, int referenceImageCount) throws JSONException {
        return prepareHistory(history, targetModel, userSize, referenceImageCount, ImageToolConfig.MEDIA_IMAGE);
    }

    static JSONArray prepareHistory(JSONArray history, String targetModel, String userSize,
                                    int referenceImageCount, String mediaType) throws JSONException {
        // Preserve live FileAttachmentData instances (never round-trip through JSONArray.toString()).
        JSONArray out = new JSONArray();
        String instruction = buildInstruction(targetModel, userSize, referenceImageCount, mediaType);
        boolean merged = history.length() > 0 && history.optJSONObject(0) != null
                && "system".equals(history.optJSONObject(0).optString("role"));
        if (!merged) {
            out.put(new JSONObject().put("role", "system").put("content", instruction));
        }
        for (int i = 0; i < history.length(); i++) {
            JSONObject item = history.optJSONObject(i);
            if (i == 0 && merged) {
                JSONObject system = copyObject(item);
                String existing = item.optString("content", "").trim();
                system.put("content", existing.isEmpty() ? instruction : existing + "\n\n" + instruction);
                out.put(system);
            } else {
                out.put(history.get(i));
            }
        }
        return out;
    }

    private static JSONObject copyObject(JSONObject source) throws JSONException {
        JSONObject copy = new JSONObject();
        java.util.Iterator<String> keys = source.keys();
        while (keys.hasNext()) {
            String key = keys.next();
            copy.put(key, source.get(key));
        }
        return copy;
    }

    private static String buildInstruction(String targetModel, String userSize, int referenceImageCount, String mediaType) {
        boolean isVideo = ImageToolConfig.MEDIA_VIDEO.equals(mediaType);
        boolean isGif = ImageToolConfig.MEDIA_GIF.equals(mediaType);
        String toolTitle = isVideo ? "生成视频" : isGif ? "制作 GIF 动图" : "生成图片";
        String modelRole = (isVideo || isGif) ? "视频生成模型" : "生图模型";
        StringBuilder sb = new StringBuilder();
        sb.append("用户已开启「").append(toolTitle).append("」工具，即将调用客户端").append(modelRole);
        if (targetModel != null && !targetModel.trim().isEmpty()) {
            sb.append("（").append(targetModel.trim()).append("）");
        }
        if (isGif) {
            sb.append("生成短视频并自动转码为循环 GIF 动图");
        }
        sb.append("。\n");
        if (referenceImageCount > 0) {
            sb.append("用户本轮附带了 ").append(referenceImageCount)
                    .append(" 张参考图，客户端会将这些参考图直接原样传给").append(modelRole).append("。\n");
        }
        sb.append("请你先分析用户的最新请求以及上下文（包括引用或附件内容），提炼并编写一段具体、清晰、画面感强、可直接用于").append(modelRole).append("的提示词。\n");
        sb.append("要求：\n");
        sb.append("1. 只输出一个 JSON 对象，不要在 JSON 外附加多余说明或解释。\n");
        sb.append("2. JSON 字段格式如下：\n");
        if (isVideo || isGif) {
            sb.append("{\"prompt\":\"完整独立的动态镜头描述（主体、动作变化、运镜方式、光线、风格、氛围");
            if (isGif) sb.append("，动作简洁连贯适合循环播放");
            sb.append("）\",\"aspect_ratio\":\"");
            if (userSize != null && !userSize.trim().isEmpty()) {
                sb.append("用户已固定画幅为 ").append(userSize.trim()).append("，此处留空字符串即可");
            } else {
                sb.append("仅当用户明确要求横竖屏时填写 16:9 / 9:16，否则留空字符串");
            }
            sb.append("\",\"reply\":\"给用户的一句简短中文说明\"}\n");
        } else {
            sb.append("{\"prompt\":\"完整独立的画面描述（主体、构图、光线、风格、色彩、细节、氛围）\",\"aspect_ratio\":\"");
            if (userSize != null && !userSize.trim().isEmpty()) {
                sb.append("用户已固定画幅为 ").append(userSize.trim()).append("，此处留空字符串即可");
            } else {
                sb.append("仅当用户明确要求画幅/横竖屏时填写 1:1 / 16:9 / 9:16 / 4:3 / 3:4，否则留空字符串");
            }
            sb.append("\",\"reply\":\"给用户的一句简短中文说明\"}\n");
        }
        if (referenceImageCount > 0) {
            sb.append("3. 请明确说明参考图中的哪些主体、人物特征、构图或风格需要保留，以及需要修改、运动或新增的具体细节；若用户要求画面中出现特定文字，请原样保留该文字。\n");
        } else {
            sb.append("3. prompt 必须是独立完整的画面描述，不能包含“按上面说的”“延续刚才”等指代词；若用户要求画面中出现特定文字，请原样保留该文字。\n");
        }
        sb.append("4. 严禁输出 Markdown 以外的无关前后缀。");
        return sb.toString();
    }

    static Plan parse(String raw, String fallbackRequest) {
        String safeFallback = fallbackRequest == null ? "" : fallbackRequest.trim();
        if (raw == null || raw.trim().isEmpty()) {
            return new Plan(safeFallback, "", "", false);
        }
        String trimmed = raw.trim();
        Plan parsed = tryJsonObject(trimmed);
        if (parsed != null) return parsed;

        Matcher fenced = FENCE.matcher(trimmed);
        while (fenced.find()) {
            String block = fenced.group(1);
            parsed = tryJsonObject(block == null ? "" : block.trim());
            if (parsed != null) return parsed;
        }

        String embedded = extractJsonObject(trimmed);
        if (embedded != null) {
            parsed = tryJsonObject(embedded);
            if (parsed != null) return parsed;
        }

        String cleaned = stripFences(trimmed);
        cleaned = PROMPT_PREFIX.matcher(cleaned).replaceFirst("").trim();
        if (cleaned.length() >= 2 && ((cleaned.startsWith("\"") && cleaned.endsWith("\""))
                || (cleaned.startsWith("“") && cleaned.endsWith("”")))) {
            cleaned = cleaned.substring(1, cleaned.length() - 1).trim();
        }
        if (cleaned.isEmpty()) cleaned = safeFallback;
        return new Plan(cleaned, "", "", false);
    }

    private static Plan tryJsonObject(String candidate) {
        if (candidate == null || !candidate.startsWith("{") || !candidate.endsWith("}")) return null;
        try {
            JSONObject obj = new JSONObject(candidate);
            String prompt = obj.optString("prompt", "").trim();
            if (prompt.isEmpty()) prompt = obj.optString("image_prompt", "").trim();
            if (prompt.isEmpty()) return null;
            String ratio = obj.optString("aspect_ratio", obj.optString("size", "")).trim();
            String reply = obj.optString("reply", obj.optString("summary", "")).trim();
            return new Plan(prompt, ratio, reply, true);
        } catch (JSONException ignored) {
            return null;
        }
    }

    private static String extractJsonObject(String text) {
        int start = -1;
        int depth = 0;
        boolean inString = false;
        boolean escaped = false;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (inString) {
                if (escaped) {
                    escaped = false;
                } else if (c == '\\') {
                    escaped = true;
                } else if (c == '"') {
                    inString = false;
                }
                continue;
            }
            if (c == '"') {
                inString = true;
            } else if (c == '{') {
                if (depth == 0) start = i;
                depth++;
            } else if (c == '}') {
                if (depth > 0) {
                    depth--;
                    if (depth == 0) {
                        String slice = text.substring(start, i + 1);
                        if (slice.contains("\"prompt\"") || slice.contains("\"image_prompt\"")) {
                            return slice;
                        }
                        start = -1;
                    }
                }
            }
        }
        return null;
    }

    private static String stripFences(String text) {
        String out = text.trim();
        if (out.startsWith("```")) {
            int nl = out.indexOf('\n');
            if (nl >= 0) out = out.substring(nl + 1);
            if (out.endsWith("```")) out = out.substring(0, out.length() - 3);
        }
        return out.trim();
    }

    /** Concise context summary appended to assistant history turns so follow-up media edits stay coherent. */
    static String historyContextNote(JSONArray generatedImages) {
        if (generatedImages == null || generatedImages.length() == 0) return "";
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < generatedImages.length(); i++) {
            JSONObject image = generatedImages.optJSONObject(i);
            if (image == null) continue;
            if (sb.length() > 0) sb.append('\n');
            String model = image.optString("model", "");
            String prompt = image.optString("prompt", "").trim();
            String mime = image.optString("mime", "");
            String mediaType = image.optString("mediaType", "");
            boolean isVideo = mime.startsWith("video/") || ImageToolConfig.MEDIA_VIDEO.equals(mediaType);
            boolean isGif = !isVideo && ("image/gif".equalsIgnoreCase(mime) || ImageToolConfig.MEDIA_GIF.equals(mediaType));
            sb.append(isVideo ? "[已生成视频" : isGif ? "[已生成 GIF" : "[已生成图片");
            if (!model.isEmpty()) sb.append("，模型：").append(model);
            if (!prompt.isEmpty()) {
                if (prompt.length() > 600) prompt = prompt.substring(0, 600) + "…";
                sb.append("，提示词：").append(prompt);
            }
            sb.append(']');
        }
        return sb.toString();
    }

    private ImageToolPrompt() {}
}
