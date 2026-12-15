package com.changyu.ochat;

import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.text.InputFilter;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.*;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import org.json.JSONArray;
import org.json.JSONObject;
import java.io.File;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class MediaStudioActivity extends AppCompatActivity {
    static final String TITLE = "图片与视频";
    private static final int SAVE = 301, PICK_REF = 302;
    private ThemePalette palette;
    private SharedPreferences prefs;
    private MediaGenerationStore store;
    private AttachmentUi attachmentUi;
    private final List<JSONObject> providers = new ArrayList<>();
    private final List<JSONObject> referenceImages = new ArrayList<>();
    private final ExecutorService files = Executors.newSingleThreadExecutor();
    private final Runnable refresh = this::refreshHistory;
    private String sessionId, providerId, exportId = "", preferredProvider = "";
    private boolean video, gifMode, allSessions, refreshing, pendingRefresh, started, loadingReferences;
    private EditText prompt;
    private AutoCompleteTextView model;
    private Button typeChoice, providerChoice, sizeChoice, durationChoice, addReference, submit;
    private TextView lengthLabel, historyTitle;
    private LinearLayout referenceSection, referencePreview, history;
    private String size = "";
    private int seconds;
    private int shownCount = 20;
    private long submitAgainAt;

    static Intent intent(Context context, String session, String provider) {
        return new Intent(context, MediaStudioActivity.class)
                .putExtra("sessionId", session).putExtra("providerId", provider);
    }

    @Override protected void onCreate(Bundle saved) {
        ThemePalette.applyActivityTheme(this);
        super.onCreate(saved);
        palette = ThemePalette.resolve(this);
        prefs = getSharedPreferences("chat", MODE_PRIVATE);
        store = new MediaGenerationStore(this);
        sessionId = getIntent().getStringExtra("sessionId");
        if (sessionId == null || sessionId.isEmpty()) { finish(); return; }
        providerId = getIntent().getStringExtra("providerId");
        if (saved != null) {
            providerId = saved.getString("providerId", providerId);
            video = saved.getBoolean("video");
            gifMode = saved.getBoolean("gifMode");
            allSessions = saved.getBoolean("all");
            exportId = saved.getString("exportId", "");
            submitAgainAt = saved.getLong("submitAgainAt");
            String savedRefs = saved.getString("referenceImages", "");
            if (!savedRefs.isEmpty()) {
                try {
                    JSONArray restored = new JSONArray(savedRefs);
                    for (int i = 0; i < Math.min(AttachmentBatch.MAX_COUNT, restored.length()); i++) {
                        JSONObject item = restored.optJSONObject(i);
                        if (item != null) referenceImages.add(item);
                    }
                } catch (Exception ignored) {}
            }
        }
        LinearLayout root = column();
        root.setBackgroundColor(palette.page);
        LinearLayout bar = row();
        Button back = button("‹", v -> finish());
        back.setContentDescription("返回");
        bar.addView(back, new LinearLayout.LayoutParams(dp(52), dp(48)));
        bar.addView(UiStyle.text(this, TITLE, 21, palette.ink, true));
        root.addView(bar, new LinearLayout.LayoutParams(-1, dp(ScreenInsets.TOP_BAR_DP)));
        ScrollView scroll = new ScrollView(this);
        LinearLayout body = column();
        body.setPadding(dp(18), 0, dp(18), dp(28));
        body.setFocusableInTouchMode(true);
        LinearLayout localBanner = column();
        localBanner.setPadding(dp(14), dp(12), dp(14), dp(12));
        localBanner.setBackground(UiStyle.surface(this, palette.surface, 16, true));
        localBanner.addView(UiStyle.text(this, "本地制作 GIF 与视频", 15, palette.ink, true));
        localBanner.addView(UiStyle.text(this, "无需消耗 API：多图制 GIF、多图合成 MP4、视频裁剪转 GIF", 12, palette.muted, false));
        LinearLayout localBtns = row();
        action(localBtns, "多图制 GIF", v -> startActivity(MediaComposerActivity.intent(this, sessionId, MediaComposerActivity.MODE_IMAGES_TO_GIF)));
        action(localBtns, "多图制视频", v -> startActivity(MediaComposerActivity.intent(this, sessionId, MediaComposerActivity.MODE_IMAGES_TO_MP4)));
        action(localBtns, "视频转 GIF", v -> startActivity(MediaComposerActivity.intent(this, sessionId, MediaComposerActivity.MODE_VIDEO_TO_GIF)));
        localBanner.addView(localBtns, spaced());
        body.addView(localBanner, spaced());
        typeChoice = field(body, "AI 生成类型", v -> choose("AI 生成类型", new String[]{"图片", "视频", "GIF 动图"},
                gifMode ? 2 : video ? 1 : 0, index -> {
            boolean nextVideo = index == 1;
            boolean nextGif = index == 2;
            if (video != nextVideo || gifMode != nextGif) {
                video = nextVideo;
                gifMode = nextGif;
                resetModel();
                renderOptions();
            }
        }));
        providerChoice = field(body, "供应商", v -> chooseProvider());
        label(body, "模型 ID");
        model = new AutoCompleteTextView(this);
        model.setSingleLine(true);
        model.setHint("输入或选择模型 ID");
        model.setContentDescription("模型 ID");
        model.setThreshold(1);
        model.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        model.setFilters(new InputFilter[]{new InputFilter.LengthFilter(256)});
        body.addView(model);
        sizeChoice = field(body, "画幅", v -> chooseSize());
        lengthLabel = label(body, "时长");
        durationChoice = button("", v -> chooseDuration());
        body.addView(durationChoice);
        referenceSection = column();
        LinearLayout refHeader = row();
        refHeader.addView(UiStyle.text(this, "参考图（可选）", 14, palette.ink, true), new LinearLayout.LayoutParams(0, -2, 1));
        addReference = button("添加参考图", v -> openReferencePicker());
        addReference.setContentDescription("添加参考图");
        refHeader.addView(addReference);
        referenceSection.addView(refHeader, spaced());
        referencePreview = column();
        referenceSection.addView(referencePreview);
        body.addView(referenceSection);
        label(body, "提示词");
        prompt = new EditText(this);
        prompt.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        prompt.setGravity(Gravity.TOP | Gravity.START);
        prompt.setMinLines(3);
        prompt.setMaxLines(6);
        prompt.setFilters(new InputFilter[]{new InputFilter.LengthFilter(16000)});
        prompt.setHint("描述要生成的画面");
        prompt.setContentDescription("生成提示词");
        body.addView(prompt);
        submit = button("", v -> generate());
        submit.setTextColor(palette.onPrimary);
        UiStyle.clickable(submit, palette.primary, 16);
        body.addView(submit, spaced());
        LinearLayout heading = row();
        historyTitle = UiStyle.text(this, "生成记录", 19, palette.ink, true);
        heading.addView(historyTitle, new LinearLayout.LayoutParams(0,-2,1));
        Button scope = button(allSessions ? "全部会话" : "当前会话", null);
        scope.setOnClickListener(v -> {
            allSessions = !allSessions;
            scope.setText(allSessions ? "全部会话" : "当前会话");
            shownCount = 20;
            refreshHistory();
        });
        heading.addView(scope);
        body.addView(heading, spaced());
        history = column();
        body.addView(history);
        scroll.addView(body);
        root.addView(scroll, new LinearLayout.LayoutParams(-1,0,1));
        setContentView(root);
        ScreenInsets.apply(this, root);
        loadProviders();
        resetModel();
        if (saved != null) {
            model.setText(saved.getString("model", ""), false);
            prompt.setText(saved.getString("prompt", ""));
            size = saved.getString("size", "");
            seconds = saved.getInt("seconds");
        }
        renderReferencePreview();
        renderOptions();
    }

    private AttachmentUi attachmentUi() {
        if (attachmentUi == null) attachmentUi = new AttachmentUi(this);
        return attachmentUi;
    }

    private boolean usesVideoEndpoint() {
        return video || gifMode;
    }

    private boolean supportsReferences() {
        return true;
    }

    private int maxReferenceCount() {
        return (usesVideoEndpoint() && !gemini()) ? 1 : AttachmentBatch.MAX_COUNT;
    }

    private void openReferencePicker() {
        int maxRefs = maxReferenceCount();
        if (referenceImages.size() >= maxRefs) {
            toast("当前模式最多添加 " + maxRefs + " 张参考图");
            return;
        }
        Intent pick;
        if (Build.VERSION.SDK_INT >= 33) {
            pick = new Intent(android.provider.MediaStore.ACTION_PICK_IMAGES).setType("image/*");
            pick.putExtra(android.provider.MediaStore.EXTRA_PICK_IMAGES_MAX,
                    Math.min(maxRefs - referenceImages.size(), android.provider.MediaStore.getPickImagesMaxLimit()));
        } else {
            pick = AttachmentSelection.documents(true);
        }
        try {
            startActivityForResult(pick, PICK_REF);
        } catch (ActivityNotFoundException missing) {
            try { startActivityForResult(AttachmentSelection.documents(true), PICK_REF); }
            catch (ActivityNotFoundException none) { toast("没有可用的图片选择器"); }
        }
    }

    private void importReferenceImages(List<Uri> uris, int flags) {
        if (uris.isEmpty()) return;
        loadingReferences = true;
        renderOptions();
        renderReferencePreview();
        Context app = getApplicationContext();
        files.execute(() -> {
            List<JSONObject> imported = new ArrayList<>();
            List<String> errors = new ArrayList<>();
            for (Uri uri : uris) {
                try {
                    JSONObject descriptor = AttachmentSelection.retain(app, uri, flags);
                    String payload = AttachmentBatch.payload(app, descriptor);
                    if (!AttachmentSnapshots.isImagePayload(payload)) {
                        AttachmentSelection.discard(app, descriptor);
                        errors.add("仅支持添加图片作为参考图：" + descriptor.optString("displayName", "文件"));
                        continue;
                    }
                    imported.add(descriptor);
                } catch (Exception failure) {
                    errors.add(ApiFailure.local(failure));
                }
            }
            runOnUiThread(() -> {
                loadingReferences = false;
                if (isDestroyed()) {
                    for (JSONObject item : imported) AttachmentSelection.discard(app, item);
                    return;
                }
                for (JSONObject item : imported) {
                    if (referenceImages.size() < AttachmentBatch.MAX_COUNT) referenceImages.add(item);
                    else AttachmentSelection.discard(app, item);
                }
                renderReferencePreview();
                renderOptions();
                if (!errors.isEmpty()) toast(android.text.TextUtils.join("；", errors));
            });
        });
    }

    private void renderReferencePreview() {
        if (referencePreview == null) return;
        referencePreview.removeAllViews();
        if (referenceImages.isEmpty()) return;
        HorizontalScrollView scroll = new HorizontalScrollView(this);
        scroll.setTag("studio-reference-tray");
        scroll.setHorizontalScrollBarEnabled(false);
        scroll.setClipToPadding(false);
        scroll.setPadding(0, dp(6), 0, dp(4));
        LinearLayout items = new LinearLayout(this);
        items.setGravity(Gravity.CENTER_VERTICAL);
        scroll.addView(items, new ViewGroup.LayoutParams(-2, dp(96)));
        for (JSONObject descriptor : referenceImages) {
            View item = attachmentUi().pending(descriptor, loadingReferences,
                    () -> attachmentUi().preview(descriptor),
                    () -> {
                        referenceImages.remove(descriptor);
                        AttachmentSelection.discard(getApplicationContext(), descriptor);
                        renderReferencePreview();
                        renderOptions();
                    });
            LinearLayout.LayoutParams params = (LinearLayout.LayoutParams) item.getLayoutParams();
            params.rightMargin = dp(8);
            items.addView(item, params);
        }
        referencePreview.addView(scroll, new LinearLayout.LayoutParams(-1, dp(106)));
    }

    private void loadProviders() {
        providers.clear();
        JSONArray entries = ModelStore.read(prefs);
        for (int i = 0; i < entries.length(); i++) {
            JSONObject p = entries.optJSONObject(i);
            if (p == null) continue;
            String protocol = p.optString("protocol", ChatApiClient.CHAT_COMPLETIONS);
            if (ChatApiClient.CHAT_COMPLETIONS.equals(protocol) || ChatApiClient.RESPONSES.equals(protocol)
                    || ChatApiClient.GEMINI.equals(protocol)) providers.add(p);
        }
        if (selected() == null) providerId = providers.isEmpty() ? "" : providers.get(0).optString("id");
    }

    private JSONObject selected() {
        for (JSONObject p : providers) if (p.optString("id").equals(providerId)) return p;
        return null;
    }
    private boolean gemini() {
        JSONObject p = selected();
        return p != null && ChatApiClient.GEMINI.equals(p.optString("protocol"));
    }

    private void chooseProvider() {
        List<String> names = new ArrayList<>();
        int checked = -1;
        for (JSONObject p : providers) {
            if (p.optString("id").equals(providerId)) checked = names.size();
            names.add(p.optString("name", "供应商"));
        }
        names.add("管理供应商…");
        choose("供应商", names.toArray(new String[0]), checked, i -> {
            if (i == providers.size()) { startActivity(new Intent(this, ProviderListActivity.class)); return; }
            providerId = providers.get(i).optString("id");
            resetModel();
            renderOptions();
        });
    }

    private String lastModelKey() { return "media.model." + providerId + (usesVideoEndpoint() ? ".video" : ".image"); }

    private void resetModel() {
        preferredProvider = providerId;
        LinkedHashSet<String> choices = new LinkedHashSet<>();
        String last = prefs.getString(lastModelKey(), "");
        if (!last.isEmpty()) choices.add(last);
        JSONObject provider = selected();
        String suggestion = gemini() ? (usesVideoEndpoint() ? "gemini-omni-1.2-flash" : "gemini-3.1-flash-image")
                : usesVideoEndpoint() ? "" : "gpt-image-1";
        if (!suggestion.isEmpty()) choices.add(suggestion);
        JSONArray configured = provider == null ? null : provider.optJSONArray("models");
        if (configured != null) for (int i = 0; i < configured.length(); i++) {
            JSONObject item = configured.optJSONObject(i);
            if (item != null && !item.optString("id").isEmpty()) choices.add(item.optString("id"));
        }
        model.setAdapter(new ArrayAdapter<>(this, android.R.layout.simple_dropdown_item_1line, new ArrayList<>(choices)));
        model.setText(last.isEmpty() ? suggestion : last, false);
        model.setOnClickListener(v -> model.showDropDown());
        size = "";
        seconds = gifMode ? 4 : 0;
    }

    private void chooseSize() {
        String[] values = gemini()
                ? (usesVideoEndpoint() ? new String[]{"", "16:9", "9:16"} : new String[]{"", "1:1", "16:9", "9:16", "4:3", "3:4"})
                : (usesVideoEndpoint() ? new String[]{"", "1280x720", "720x1280"} : new String[]{"", "1024x1024", "1536x1024", "1024x1536"});
        String[] titles = values.clone();
        titles[0] = "模型默认";
        choose("画幅", titles, java.util.Arrays.asList(values).indexOf(size), i -> {size = values[i]; renderOptions();});
    }

    private void chooseDuration() {
        int[] values = gemini() ? new int[]{0, 4, 6, 8, 10, 12, 15} : new int[]{0, 4, 8, 12};
        String[] titles = new String[values.length];
        int selected = 0;
        for (int i=0; i<values.length; i++) {
            titles[i] = values[i]==0 ? "模型默认" : values[i]+" 秒";
            if (seconds==values[i]) selected=i;
        }
        choose("时长", titles, selected, i -> {seconds=values[i]; renderOptions();});
    }

    private void renderOptions() {
        JSONObject p=selected();
        typeChoice.setText(gifMode ? "GIF 动图（AI 视频自动转 GIF）" : video ? "视频" : "图片");
        providerChoice.setText(p==null ? "配置供应商…" : p.optString("name", "供应商"));
        sizeChoice.setText(size.isEmpty() ? "模型默认" : size);
        durationChoice.setVisibility(usesVideoEndpoint() ? View.VISIBLE : View.GONE);
        lengthLabel.setVisibility(usesVideoEndpoint() ? View.VISIBLE : View.GONE);
        durationChoice.setText(seconds==0 ? "模型默认" : seconds+" 秒");
        referenceSection.setVisibility(supportsReferences() ? View.VISIBLE : View.GONE);
        addReference.setText(referenceImages.isEmpty() ? "添加参考图" : "添加参考图（" + referenceImages.size() + "）");
        addReference.setEnabled(!loadingReferences && referenceImages.size() < maxReferenceCount());
        submit.setText(gifMode ? "AI 制作 GIF 动图" : video ? "生成视频" : "生成图片");
        long wait = submitAgainAt - android.os.SystemClock.uptimeMillis();
        submit.setEnabled(p != null && !loadingReferences && wait <= 0);
        if (wait > 0) submit.postDelayed(() -> {
            if (!isDestroyed() && android.os.SystemClock.uptimeMillis() >= submitAgainAt) submit.setEnabled(selected() != null && !loadingReferences);
        }, wait);
    }

    private void generate() {
        if (android.os.SystemClock.uptimeMillis() < submitAgainAt || loadingReferences) return;
        String text=prompt.getText().toString().trim(), modelId=model.getText().toString().trim();
        if (modelId.isEmpty()) {model.setError("请输入模型 ID");model.requestFocus();return;}
        if (text.isEmpty()) {prompt.setError("请输入提示词");prompt.requestFocus();return;}
        JSONObject provider=selected();
        if (provider==null) return;
        String operation = gifMode ? MediaGenerationService.OP_AI_GIF : MediaGenerationService.OP_AI;
        boolean jobVideo = video;
        int jobSeconds = usesVideoEndpoint() ? seconds : 0;
        boolean attachRefs = supportsReferences() && !referenceImages.isEmpty();
        if (attachRefs && referenceImages.size() > maxReferenceCount()) {
            toast("当前模式最多支持 " + maxReferenceCount() + " 张参考图，请先移除多余参考图");
            return;
        }
        if (!attachRefs) {
            try {
                JSONObject job=new JSONObject().put("id", MediaGenerationStore.newId()).put("sessionId",sessionId)
                        .put("createdAt",System.currentTimeMillis()).put("providerId",providerId)
                        .put("providerName",provider.optString("name")).put("endpoint",MediaGenerationService.endpointIdentity(provider))
                        .put("model",modelId).put("prompt",text).put("operation", operation).put("video",jobVideo).put("size",size)
                        .put("seconds",jobSeconds);
                MediaGenerationService.start(this,job);
                submitAgainAt = android.os.SystemClock.uptimeMillis() + 1000;
                renderOptions();
                prefs.edit().putString(lastModelKey(),modelId).apply();
                toast("已提交生成任务");
            } catch (Exception failure) {toast(ApiFailure.local(failure));}
            return;
        }
        List<JSONObject> snapshot = new ArrayList<>(referenceImages);
        String jobId = MediaGenerationStore.newId();
        String chosenProviderId = providerId, chosenSize = size;
        String modelPrefKey = lastModelKey();
        loadingReferences = true;
        renderOptions();
        Context app = getApplicationContext();
        files.execute(() -> {
            try {
                JSONArray storedRefs = store.storeReferences(jobId, snapshot, app);
                JSONObject job = new JSONObject().put("id", jobId).put("sessionId", sessionId)
                        .put("createdAt", System.currentTimeMillis()).put("providerId", chosenProviderId)
                        .put("providerName", provider.optString("name")).put("endpoint", MediaGenerationService.endpointIdentity(provider))
                        .put("model", modelId).put("prompt", text).put("operation", operation).put("video", jobVideo).put("size", chosenSize)
                        .put("seconds", jobSeconds).put("references", storedRefs);
                runOnUiThread(() -> {
                    loadingReferences = false;
                    if (isDestroyed()) { files.execute(() -> { try { store.delete(jobId); } catch (Exception ignored) {} }); return; }
                    try {
                        MediaGenerationService.start(this, job);
                        submitAgainAt = android.os.SystemClock.uptimeMillis() + 1000;
                        renderOptions();
                        prefs.edit().putString(modelPrefKey, modelId).apply();
                        toast("已提交生成任务");
                    } catch (Exception failure) {
                        files.execute(() -> { try { store.delete(jobId); } catch (Exception ignored) {} });
                        renderOptions();
                        toast(ApiFailure.local(failure));
                    }
                });
            } catch (Exception failure) {
                try { store.delete(jobId); } catch (Exception ignored) {}
                runOnUiThread(() -> {
                    loadingReferences = false;
                    if (!isDestroyed()) { renderOptions(); toast(ApiFailure.local(failure)); }
                });
            }
        });
    }

    @Override protected void onStart() {
        super.onStart();
        if (history==null) return;
        started=true;
        loadProviders();
        if (!providerId.equals(preferredProvider)) resetModel();
        renderOptions();
        MediaGenerationService.listen(refresh);
        refreshHistory();
    }
    @Override protected void onStop() {started=false; MediaGenerationService.unlisten(refresh);super.onStop();}
    @Override protected void onDestroy() {
        if (attachmentUi != null) { attachmentUi.close(); attachmentUi = null; }
        if (isFinishing() && !isChangingConfigurations()) {
            for (JSONObject item : referenceImages) AttachmentSelection.discard(getApplicationContext(), item);
            referenceImages.clear();
        }
        files.shutdown();
        super.onDestroy();
    }
    @Override protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        if (prompt==null) return;
        out.putString("prompt",prompt.getText().toString());
        out.putString("model",model.getText().toString());
        out.putString("providerId",providerId);
        out.putBoolean("video",video);out.putBoolean("gifMode",gifMode);out.putString("size",size);out.putInt("seconds",seconds);
        out.putBoolean("all",allSessions);out.putString("exportId",exportId);
        out.putLong("submitAgainAt", submitAgainAt);
        if (!referenceImages.isEmpty()) {
            JSONArray array = new JSONArray();
            for (JSONObject item : referenceImages) array.put(item);
            out.putString("referenceImages", array.toString());
        }
    }

    private void refreshHistory() {
        if (!started) return;
        if (refreshing) {pendingRefresh=true; return;}
        refreshing=true;
        String filter=allSessions ? null : sessionId;
        files.execute(() -> {
            List<JSONObject> records=store.list(filter);
            MediaGenerationService.recover(store, records);
            runOnUiThread(() -> {
                refreshing=false;
                if (started && !isDestroyed()) renderHistory(records);
                if (pendingRefresh) {pendingRefresh=false;refreshHistory();}
            });
        });
    }

    private void renderHistory(List<JSONObject> records) {
        history.removeAllViews();
        if (records.isEmpty()) history.addView(UiStyle.text(this,"暂无生成记录",14,palette.muted,false));
        for (int i=0; i<Math.min(shownCount,records.size()); i++) {
            JSONObject job=records.get(i);
            String id=job.optString("id"), state=job.optString("state");
            boolean active=MediaGenerationService.active(id);
            boolean completed="complete".equals(state) && store.resultFile(id).isFile();
            String status=active ? job.optString("detail","生成中") : completed ? "已完成" :
                    "running".equals(state) ? "生成已中断" : "publishing".equals(state) ? "等待恢复生成文件" :
                    "complete".equals(state) ? "生成文件缺失" : job.optString("detail","生成失败");
            LinearLayout card=column();
            card.setPadding(dp(14),dp(10),dp(14),dp(10));
            card.setBackground(UiStyle.surface(this,palette.surface,16,true));
            String op = job.optString("operation", MediaGenerationService.OP_AI);
            boolean isLocal = MediaGenerationService.isLocalOperation(op);
            String mime = job.optString("mime");
            boolean isVideoResult = mime.startsWith("video/") || (job.optBoolean("video") && !"image/gif".equals(mime));
            String type = MediaGenerationService.OP_IMAGES_TO_GIF.equals(op) || MediaGenerationService.OP_VIDEO_TO_GIF.equals(op)
                    ? "本地 GIF"
                    : MediaGenerationService.OP_IMAGES_TO_MP4.equals(op) ? "本地视频"
                    : (MediaGenerationService.OP_AI_GIF.equals(op) || "image/gif".equals(mime)) ? "GIF 动图"
                    : isVideoResult ? "视频" : "图片";
            JSONArray refs = job.optJSONArray("references");
            int refCount = refs != null ? refs.length() : job.optInt("referenceCount", 0);
            String refNote = refCount > 0 ? " · 含 " + refCount + " 张参考图" : "";
            card.addView(UiStyle.text(this,type+" · "+job.optString("model")+refNote,15,palette.ink,true));
            TextView description=UiStyle.text(this,job.optString("prompt"),15,palette.ink,false);
            description.setMaxLines(3);
            description.setEllipsize(android.text.TextUtils.TruncateAt.END);
            card.addView(description);
            card.addView(UiStyle.text(this,status,13,palette.muted,false));
            LinearLayout actions=row();
            if (completed) {
                Runnable convertToGif = isVideoResult
                        ? () -> startActivity(MediaComposerActivity.convertVideoIntent(this, sessionId, id))
                        : null;
                action(actions,"预览",v -> MediaPreview.show(this,store.resultFile(id),mime,convertToGif));
                if (isVideoResult) action(actions,"转为 GIF",v -> convertToGif.run());
                action(actions,"保存到…",v -> saveAs(job));
            } else if (active) {
                action(actions,"停止",v -> {
                    v.setEnabled(false);
                    MediaGenerationService.stop(id);
                    toast(isLocal ? "正在停止本地制作。" : "正在停止接收，供应商可能仍在生成。");
                });
            } else {
                if (!job.optString("remoteId").isEmpty()) action(actions,"继续获取",v -> resume(job));
                if (!isLocal) action(actions,"重新生成",v -> regenerate(job));
            }
            if (!active) action(actions,"删除",v -> delete(job));
            card.addView(actions);
            history.addView(card,spaced());
        }
        if (shownCount<records.size()) history.addView(button("显示更多",v->{shownCount+=20;refreshHistory();}));
    }

    private void resume(JSONObject job) {
        try {MediaGenerationService.start(this,job);}catch(Exception e){toast(ApiFailure.local(e));}
    }
    private void regenerate(JSONObject job) {
        new AlertDialog.Builder(this).setTitle("重新生成").setMessage("使用原提示词和模型提交新任务，供应商可能再次计费。")
                .setNegativeButton("取消",null).setPositiveButton("生成",(d,w)->{
                    JSONArray refs = job.optJSONArray("references");
                    if (refs == null || refs.length() == 0) {
                        try {
                            JSONObject copy=new JSONObject(job.toString());
                            copy.remove("remoteId");copy.remove("mime");
                            copy.put("id",MediaGenerationStore.newId()).put("createdAt",System.currentTimeMillis());
                            MediaGenerationService.start(this,copy);
                        } catch(Exception e){toast(ApiFailure.local(e));}
                        return;
                    }
                    String sourceId = job.optString("id");
                    String newId = MediaGenerationStore.newId();
                    files.execute(() -> {
                        try {
                            JSONObject copy = new JSONObject(job.toString());
                            copy.remove("remoteId"); copy.remove("mime");
                            copy.put("id", newId).put("createdAt", System.currentTimeMillis());
                            copy.put("references", store.copyReferences(sourceId, newId, refs));
                            runOnUiThread(() -> {
                                if (isDestroyed()) { files.execute(() -> { try { store.delete(newId); } catch (Exception ignored) {} }); return; }
                                try { MediaGenerationService.start(this, copy); }
                                catch (Exception e) {
                                    files.execute(() -> { try { store.delete(newId); } catch (Exception ignored) {} });
                                    toast(ApiFailure.local(e));
                                }
                            });
                        } catch (Exception e) {
                            try { store.delete(newId); } catch (Exception ignored) {}
                            runOnUiThread(() -> { if (!isDestroyed()) toast(ApiFailure.local(e)); });
                        }
                    });
                }).show();
    }
    private void delete(JSONObject job) {
        new AlertDialog.Builder(this).setTitle("删除生成记录？").setMessage("此操作会同时删除应用内保存的生成文件。")
                .setNegativeButton("取消",null).setPositiveButton("删除",(d,w)->{
                    String id=job.optString("id");
                    if (MediaGenerationService.active(id)) return;
                    files.execute(()->{try {store.delete(id);}catch(Exception e){runOnUiThread(()->toast(ApiFailure.local(e)));}
                        runOnUiThread(refresh);});
                }).show();
    }
    private void saveAs(JSONObject job) {
        exportId=job.optString("id");
        try {startActivityForResult(MediaPreview.createDocument(job.optString("mime"),exportId),SAVE);}
        catch(RuntimeException e){exportId="";toast("无法打开文件选择器");}
    }
    @Override protected void onActivityResult(int request,int result,Intent data) {
        super.onActivityResult(request,result,data);
        if (request==PICK_REF) {
            if (result!=RESULT_OK||data==null) return;
            List<Uri> selected = AttachmentBatch.collect(data);
            int remaining = AttachmentBatch.MAX_COUNT - referenceImages.size();
            if (selected.size() > remaining) {
                toast("最多添加 " + AttachmentBatch.MAX_COUNT + " 张参考图");
                selected = new ArrayList<>(selected.subList(0, Math.max(0, remaining)));
            }
            importReferenceImages(selected, data.getFlags());
            return;
        }
        if (request!=SAVE) return;
        String id=exportId;
        exportId="";
        Uri uri=data==null?null:data.getData();
        if(result!=RESULT_OK||uri==null||id.isEmpty())return;
        File file=store.resultFile(id);
        files.execute(()->{
            try {MediaPreview.export(getApplicationContext(),file,uri);runOnUiThread(()->toast("文件已保存"));}
            catch(Exception failure){runOnUiThread(()->toast(ApiFailure.local(failure)));}
        });
    }

    private interface Selected {void select(int index);}
    private void choose(String title,String[] items,int checked,Selected selected) {
        ChoiceDialogs.single(this,title,items,checked,selected::select);
    }
    private int dp(int value){return UiStyle.dp(this,value);}
    private LinearLayout column(){LinearLayout c=new LinearLayout(this);c.setOrientation(LinearLayout.VERTICAL);return c;}
    private LinearLayout row(){LinearLayout c=new LinearLayout(this);c.setGravity(Gravity.CENTER_VERTICAL);return c;}
    private TextView label(LinearLayout p,String text){
        TextView v=UiStyle.text(this,text,14,palette.ink,true);p.addView(v,spaced());return v;
    }
    private Button button(String text,View.OnClickListener listener){
        Button b=new Button(this);b.setText(text);b.setAllCaps(false);b.setTextColor(palette.ink);
        UiStyle.clickable(b,palette.surface,14);b.setOnClickListener(listener);return b;
    }
    private Button field(LinearLayout p,String name,View.OnClickListener listener){
        label(p,name);Button b=button("",listener);p.addView(b);return b;
    }
    private void action(LinearLayout p,String text,View.OnClickListener listener){
        Button b=button(text,listener);b.setMinWidth(0);b.setMinimumWidth(0);
        p.addView(b,new LinearLayout.LayoutParams(0,-2,1));
    }
    private LinearLayout.LayoutParams spaced(){LinearLayout.LayoutParams p=new LinearLayout.LayoutParams(-1,-2);p.topMargin=dp(10);return p;}
    private void toast(String s){Toast.makeText(getApplicationContext(),s,Toast.LENGTH_LONG).show();}
}
