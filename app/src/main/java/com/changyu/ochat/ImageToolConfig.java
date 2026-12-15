package com.changyu.ochat;

import android.content.SharedPreferences;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;

/** Configuration for in-chat media generation tool (image, video, and AI GIF; AI-authored or direct prompt). */
final class ImageToolConfig {
    static final String MODE_AI = "ai";
    static final String MODE_DIRECT = "direct";
    static final String MEDIA_IMAGE = "image";
    static final String MEDIA_VIDEO = "video";
    static final String MEDIA_GIF = "gif";

    static final String PREF_MODE = "imageToolMode";
    static final String PREF_PROVIDER = "imageToolProviderId";
    static final String PREF_SIZE = "imageToolSize";
    static final String PREF_MEDIA_TYPE = "imageToolMediaType";
    static final String PREF_SECONDS = "imageToolSeconds";

    final String mode;
    final String providerId;
    final String providerName;
    final String protocol;
    final String model;
    final String size;
    final String mediaType;
    final int seconds;

    ImageToolConfig(String mode, String providerId, String providerName, String protocol, String model, String size) {
        this(mode, providerId, providerName, protocol, model, size, MEDIA_IMAGE, 0);
    }

    ImageToolConfig(String mode, String providerId, String providerName, String protocol, String model, String size,
                    String mediaType, int seconds) {
        this.mode = normalizeMode(mode);
        this.providerId = providerId == null ? "" : providerId.trim();
        this.providerName = providerName == null ? "" : providerName.trim();
        this.protocol = protocol == null || protocol.trim().isEmpty() ? ChatApiClient.CHAT_COMPLETIONS : protocol.trim();
        this.model = model == null ? "" : model.trim();
        this.mediaType = normalizeMediaType(mediaType);
        this.size = normalizeSize(size, this.protocol, usesVideoEndpoint(this.mediaType));
        this.seconds = usesVideoEndpoint(this.mediaType) ? Math.max(0, Math.min(30, seconds)) : 0;
    }

    static String normalizeMode(String mode) {
        return MODE_DIRECT.equals(mode) ? MODE_DIRECT : MODE_AI;
    }

    static String normalizeMediaType(String type) {
        if (MEDIA_VIDEO.equals(type)) return MEDIA_VIDEO;
        if (MEDIA_GIF.equals(type)) return MEDIA_GIF;
        return MEDIA_IMAGE;
    }

    static boolean usesVideoEndpoint(String type) {
        return MEDIA_VIDEO.equals(type) || MEDIA_GIF.equals(type);
    }

    boolean isAiMode() {
        return !MODE_DIRECT.equals(mode);
    }

    boolean isVideo() {
        return MEDIA_VIDEO.equals(mediaType);
    }

    boolean isGif() {
        return MEDIA_GIF.equals(mediaType);
    }

    boolean usesVideoEndpoint() {
        return usesVideoEndpoint(mediaType);
    }

    String mediaLabel() {
        if (isVideo()) return "视频";
        if (isGif()) return "GIF";
        return "图片";
    }

    String actionLabel() {
        if (isVideo()) return "生成视频";
        if (isGif()) return "制作 GIF";
        return "生成图片";
    }

    String modeLabel() {
        return isAiMode() ? "AI 写提示词" : "自写提示词";
    }

    String modeShortSummary() {
        String target = isVideo() ? "生视频" : isGif() ? "制作 GIF" : "生图";
        return isAiMode() ? "AI 分析并编写提示词" : "自己写提示词直接" + target;
    }

    static boolean supportsImageGeneration(JSONObject provider) {
        if (provider == null) return false;
        String protocol = provider.optString("protocol", ChatApiClient.CHAT_COMPLETIONS);
        return ChatApiClient.CHAT_COMPLETIONS.equals(protocol)
                || ChatApiClient.RESPONSES.equals(protocol)
                || ChatApiClient.GEMINI.equals(protocol);
    }

    static List<JSONObject> compatibleProviders(SharedPreferences prefs) {
        return compatibleProviders(ModelStore.read(prefs));
    }

    static List<JSONObject> compatibleProviders(JSONArray entries) {
        List<JSONObject> result = new ArrayList<>();
        if (entries == null) return result;
        for (int i = 0; i < entries.length(); i++) {
            JSONObject provider = entries.optJSONObject(i);
            if (supportsImageGeneration(provider)) result.add(provider);
        }
        return result;
    }

    static JSONObject findProvider(JSONArray entries, String id) {
        if (entries == null || id == null || id.isEmpty()) return null;
        for (int i = 0; i < entries.length(); i++) {
            JSONObject provider = entries.optJSONObject(i);
            if (provider != null && id.equals(provider.optString("id"))) return provider;
        }
        return null;
    }

    static String modelPrefKey(String providerId) {
        return modelPrefKey(providerId, MEDIA_IMAGE);
    }

    static String modelPrefKey(String providerId, String mediaType) {
        return "media.model." + providerId + (usesVideoEndpoint(mediaType) ? ".video" : ".image");
    }

    static String defaultModel(String protocol) {
        return defaultModel(protocol, MEDIA_IMAGE);
    }

    static String defaultModel(String protocol, String mediaType) {
        boolean video = usesVideoEndpoint(mediaType);
        if (ChatApiClient.GEMINI.equals(protocol)) {
            return video ? "gemini-omni-1.2-flash" : "gemini-3.1-flash-image";
        }
        return video ? "" : "gpt-image-1";
    }

    static String savedModel(SharedPreferences prefs, JSONObject provider) {
        return savedModel(prefs, provider, MEDIA_IMAGE);
    }

    static String savedModel(SharedPreferences prefs, JSONObject provider, String mediaType) {
        if (provider == null) return "";
        String id = provider.optString("id");
        String saved = id.isEmpty() ? "" : prefs.getString(modelPrefKey(id, mediaType), "").trim();
        if (!saved.isEmpty()) return saved;
        return defaultModel(provider.optString("protocol", ChatApiClient.CHAT_COMPLETIONS), mediaType);
    }

    static List<String> modelSuggestions(SharedPreferences prefs, JSONObject provider) {
        return modelSuggestions(prefs, provider, MEDIA_IMAGE);
    }

    static List<String> modelSuggestions(SharedPreferences prefs, JSONObject provider, String mediaType) {
        LinkedHashSet<String> choices = new LinkedHashSet<>();
        if (provider != null) {
            String saved = prefs.getString(modelPrefKey(provider.optString("id"), mediaType), "").trim();
            if (!saved.isEmpty()) choices.add(saved);
            String suggestion = defaultModel(provider.optString("protocol", ChatApiClient.CHAT_COMPLETIONS), mediaType);
            if (!suggestion.isEmpty()) choices.add(suggestion);
            JSONArray configured = provider.optJSONArray("models");
            if (configured != null) {
                for (int i = 0; i < configured.length(); i++) {
                    JSONObject item = configured.optJSONObject(i);
                    String id = item == null ? "" : item.optString("id").trim();
                    if (!id.isEmpty()) choices.add(id);
                }
            }
        }
        return new ArrayList<>(choices);
    }

    static String[] sizeValues(String protocol) {
        return sizeValues(protocol, false);
    }

    static String[] sizeValues(String protocol, boolean video) {
        if (ChatApiClient.GEMINI.equals(protocol)) {
            return video ? new String[]{"", "16:9", "9:16"} : new String[]{"", "1:1", "16:9", "9:16", "4:3", "3:4"};
        }
        return video ? new String[]{"", "1280x720", "720x1280"} : new String[]{"", "1024x1024", "1536x1024", "1024x1536"};
    }

    static String[] sizeLabels(String protocol) {
        return sizeLabels(protocol, false);
    }

    static String[] sizeLabels(String protocol, boolean video) {
        String[] values = sizeValues(protocol, video);
        String[] labels = values.clone();
        labels[0] = "模型默认";
        return labels;
    }

    static int[] durationValues(String protocol) {
        return ChatApiClient.GEMINI.equals(protocol)
                ? new int[]{0, 4, 6, 8, 10, 12, 15}
                : new int[]{0, 4, 8, 12};
    }

    static String[] durationLabels(String protocol) {
        int[] values = durationValues(protocol);
        String[] labels = new String[values.length];
        for (int i = 0; i < values.length; i++) {
            labels[i] = values[i] == 0 ? "模型默认" : values[i] + " 秒";
        }
        return labels;
    }

    static String normalizeSize(String raw, String protocol) {
        return normalizeSize(raw, protocol, false);
    }

    static String normalizeSize(String raw, String protocol, boolean video) {
        if (raw == null) return "";
        String value = raw.trim();
        if (value.isEmpty() || "auto".equalsIgnoreCase(value)) return "";
        String[] valid = sizeValues(protocol, video);
        for (String item : valid) {
            if (item.equals(value)) return item;
        }
        return mapAspectRatioForProtocol(value, protocol, video);
    }

    /** Maps a suggested aspect ratio or dimension string to a valid size value for the target protocol. */
    static String mapAspectRatioForProtocol(String raw, String protocol) {
        return mapAspectRatioForProtocol(raw, protocol, false);
    }

    static String mapAspectRatioForProtocol(String raw, String protocol, boolean video) {
        if (raw == null) return "";
        String value = raw.trim().toLowerCase(Locale.ROOT).replace("×", "x").replace("：", ":");
        if (value.isEmpty() || "auto".equals(value) || "default".equals(value)) return "";
        boolean gemini = ChatApiClient.GEMINI.equals(protocol);
        if (gemini) {
            if (video) {
                switch (value) {
                    case "16:9":
                    case "1280x720":
                    case "1536x1024":
                    case "landscape":
                    case "wide":
                        return "16:9";
                    case "9:16":
                    case "720x1280":
                    case "1024x1536":
                    case "portrait":
                    case "vertical":
                        return "9:16";
                    default:
                        return "";
                }
            }
            switch (value) {
                case "1:1":
                case "1024x1024":
                case "square":
                    return "1:1";
                case "16:9":
                case "1536x1024":
                case "landscape":
                case "wide":
                    return "16:9";
                case "9:16":
                case "1024x1536":
                case "portrait":
                case "vertical":
                    return "9:16";
                case "4:3":
                    return "4:3";
                case "3:4":
                    return "3:4";
                default:
                    if (value.matches("[1-9][0-9]?:[1-9][0-9]?")) {
                        return Arrays.asList(sizeValues(protocol, false)).contains(value) ? value : "";
                    }
                    return "";
            }
        }
        if (video) {
            switch (value) {
                case "16:9":
                case "1280x720":
                case "1536x1024":
                case "landscape":
                case "wide":
                    return "1280x720";
                case "9:16":
                case "720x1280":
                case "1024x1536":
                case "portrait":
                case "vertical":
                    return "720x1280";
                default:
                    return "";
            }
        }
        switch (value) {
            case "1:1":
            case "1024x1024":
            case "square":
                return "1024x1024";
            case "16:9":
            case "4:3":
            case "3:2":
            case "1536x1024":
            case "landscape":
            case "wide":
                return "1536x1024";
            case "9:16":
            case "3:4":
            case "2:3":
            case "1024x1536":
            case "portrait":
            case "vertical":
                return "1024x1536";
            default:
                return "";
        }
    }

    static ImageToolConfig resolve(SharedPreferences prefs, String preferredProviderId) {
        String mode = normalizeMode(prefs.getString(PREF_MODE, MODE_AI));
        String mediaType = normalizeMediaType(prefs.getString(PREF_MEDIA_TYPE, MEDIA_IMAGE));
        int seconds = prefs.getInt(PREF_SECONDS, 0);
        JSONArray all = ModelStore.read(prefs);
        List<JSONObject> compatible = compatibleProviders(all);
        JSONObject provider = findProvider(all, prefs.getString(PREF_PROVIDER, ""));
        if (!supportsImageGeneration(provider)) provider = null;
        if (provider == null && preferredProviderId != null && !preferredProviderId.isEmpty()) {
            JSONObject preferred = findProvider(all, preferredProviderId);
            if (supportsImageGeneration(preferred)) provider = preferred;
        }
        if (provider == null && !compatible.isEmpty()) provider = compatible.get(0);
        if (provider == null) {
            return new ImageToolConfig(mode, "", "", ChatApiClient.CHAT_COMPLETIONS, "", "", mediaType, seconds);
        }
        String protocol = provider.optString("protocol", ChatApiClient.CHAT_COMPLETIONS);
        String model = savedModel(prefs, provider, mediaType);
        String size = normalizeSize(prefs.getString(PREF_SIZE, ""), protocol, usesVideoEndpoint(mediaType));
        return new ImageToolConfig(mode, provider.optString("id"), provider.optString("name", "供应商"),
                protocol, model, size, mediaType, seconds);
    }

    static void save(SharedPreferences prefs, String mode, String providerId, String model, String size) {
        save(prefs, mode, providerId, model, size, MEDIA_IMAGE, 0);
    }

    static void save(SharedPreferences prefs, String mode, String providerId, String model, String size,
                     String mediaType, int seconds) {
        String normalizedType = normalizeMediaType(mediaType);
        SharedPreferences.Editor editor = prefs.edit()
                .putString(PREF_MODE, normalizeMode(mode))
                .putString(PREF_PROVIDER, providerId == null ? "" : providerId.trim())
                .putString(PREF_SIZE, size == null ? "" : size.trim())
                .putString(PREF_MEDIA_TYPE, normalizedType)
                .putInt(PREF_SECONDS, usesVideoEndpoint(normalizedType) ? Math.max(0, seconds) : 0);
        if (providerId != null && !providerId.trim().isEmpty() && model != null && !model.trim().isEmpty()) {
            editor.putString(modelPrefKey(providerId.trim(), normalizedType), model.trim());
        }
        editor.apply();
    }

    String validate(JSONObject provider) {
        String label = mediaLabel();
        if (provider == null || providerId.isEmpty()) {
            return "未找到支持" + label + "生成的供应商。请先配置 OpenAI / 兼容接口或 Gemini 供应商。";
        }
        if (!supportsImageGeneration(provider)) {
            return "当前所选媒体供应商协议不支持" + label + "生成，请改选 OpenAI / 兼容接口或 Gemini 供应商。";
        }
        String api = provider.optString("api").trim();
        if (!api.startsWith("http://") && !api.startsWith("https://")) {
            return "媒体供应商的 API 地址无效，请在供应商设置中检查。";
        }
        if (provider.optString("apiKey").trim().isEmpty()) {
            return "请填写媒体供应商「" + provider.optString("name", "供应商") + "」的 API Key。";
        }
        if (model.isEmpty()) {
            return "请选择或输入" + label + "生成模型 ID。";
        }
        return "";
    }

    JSONObject toJson() throws JSONException {
        JSONObject obj = new JSONObject()
                .put("mode", mode)
                .put("providerId", providerId)
                .put("providerName", providerName)
                .put("protocol", protocol)
                .put("model", model)
                .put("size", size);
        if (!MEDIA_IMAGE.equals(mediaType)) {
            obj.put("mediaType", mediaType);
            if (seconds > 0) obj.put("seconds", seconds);
        }
        return obj;
    }

    static ImageToolConfig fromJson(JSONObject value) {
        if (value == null) return null;
        return new ImageToolConfig(
                value.optString("mode", MODE_AI),
                value.optString("providerId", ""),
                value.optString("providerName", ""),
                value.optString("protocol", ChatApiClient.CHAT_COMPLETIONS),
                value.optString("model", ""),
                value.optString("size", ""),
                value.optString("mediaType", MEDIA_IMAGE),
                value.optInt("seconds", 0)
        );
    }
}
