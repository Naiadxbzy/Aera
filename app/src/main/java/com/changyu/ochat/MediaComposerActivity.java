package com.changyu.ochat;

import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.text.InputFilter;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.appcompat.app.AppCompatActivity;
import androidx.core.graphics.ColorUtils;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Local on-device GIF & MP4 video creation workshop:
 * - Multi-image to animated GIF89a
 * - Multi-image to H.264 MP4 slideshow video
 * - Video (device gallery or generated video) to animated GIF89a
 */
public class MediaComposerActivity extends AppCompatActivity {
    static final String TITLE = "本地制作 GIF 与视频";
    static final String MODE_IMAGES_TO_GIF = MediaGenerationService.OP_IMAGES_TO_GIF;
    static final String MODE_IMAGES_TO_MP4 = MediaGenerationService.OP_IMAGES_TO_MP4;
    static final String MODE_VIDEO_TO_GIF = MediaGenerationService.OP_VIDEO_TO_GIF;

    private static final int PICK_IMAGES = 401;
    private static final int PICK_VIDEO = 402;
    private static final int SAVE_OUTPUT = 403;
    private static final int MAX_LOCAL_IMAGES = 60;

    private ThemePalette palette;
    private MediaGenerationStore store;
    private final ExecutorService workers = Executors.newSingleThreadExecutor();
    private final List<ImageSource> selectedImages = new ArrayList<>();
    private final Runnable onServiceChanged = this::refreshStatusCard;

    private String sessionId = "";
    private String mode = MODE_IMAGES_TO_GIF;
    private String activeJobId = "";
    private String exportJobId = "";

    // Video-to-GIF source
    private String sourceVideoJobId = "";
    private Uri sourceVideoUri;
    private String sourceVideoLabel = "";
    private long sourceVideoDurationMs;
    private int sourceVideoWidth;
    private int sourceVideoHeight;
    private Bitmap sourceVideoThumb;

    // Multi-image GIF options
    private int gifDelayMs = 300;
    private int gifMaxSide = 480;
    private int gifLoopCount = 0; // 0 = infinite
    private boolean gifCoverCrop = false;
    private boolean gifDither = true;

    // Multi-image MP4 options
    private int mp4Width = 1280;
    private int mp4Height = 720;
    private int mp4ImageDurationMs = 2000;
    private int mp4Fps = 24;
    private boolean mp4Crossfade = true;
    private boolean mp4CoverCrop = true;

    // Video-to-GIF options
    private long v2gDurationMs = 0L; // 0 = full video
    private int v2gFps = 10;
    private int v2gMaxSide = 480;
    private boolean v2gDither = true;

    private boolean busyLoading;
    private boolean started;

    // UI views
    private Button tabImagesGif, tabImagesMp4, tabVideoGif;
    private LinearLayout imageSection, videoSection, gifOptsSection, mp4OptsSection, v2gOptsSection;
    private LinearLayout imageListContainer, videoPreviewBox, statusContainer;
    private TextView imageCountHint;
    private Button pickImagesBtn, pickHistoryImagesBtn, pickVideoBtn, pickHistoryVideoBtn, submitBtn;
    private Button gifDelayBtn, gifSizeBtn, gifFitBtn, gifLoopBtn, gifDitherBtn;
    private Button mp4ResBtn, mp4DurBtn, mp4FpsBtn, mp4TransBtn, mp4FitBtn;
    private EditText v2gStartInput;
    private Button v2gDurBtn, v2gFpsBtn, v2gSizeBtn, v2gDitherBtn;

    private static final class ImageSource {
        final File file;
        final String label;
        final boolean ownedTemp;
        Bitmap thumb;

        ImageSource(File file, String label, boolean ownedTemp, Bitmap thumb) {
            this.file = file;
            this.label = label;
            this.ownedTemp = ownedTemp;
            this.thumb = thumb;
        }
    }

    static Intent intent(Context context, String sessionId, String initialMode) {
        return new Intent(context, MediaComposerActivity.class)
                .putExtra("sessionId", sessionId == null ? "" : sessionId)
                .putExtra("mode", initialMode == null ? MODE_IMAGES_TO_GIF : initialMode);
    }

    static Intent convertVideoIntent(Context context, String sessionId, String sourceJobId) {
        return new Intent(context, MediaComposerActivity.class)
                .putExtra("sessionId", sessionId == null ? "" : sessionId)
                .putExtra("mode", MODE_VIDEO_TO_GIF)
                .putExtra("sourceJobId", sourceJobId == null ? "" : sourceJobId);
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        ThemePalette.applyActivityTheme(this);
        super.onCreate(savedInstanceState);
        palette = ThemePalette.resolve(this);
        store = new MediaGenerationStore(this);

        sessionId = getIntent().getStringExtra("sessionId");
        if (sessionId == null) sessionId = "";
        String requestedMode = getIntent().getStringExtra("mode");
        if (MODE_IMAGES_TO_MP4.equals(requestedMode) || MODE_VIDEO_TO_GIF.equals(requestedMode)) {
            mode = requestedMode;
        }
        String prefillJob = getIntent().getStringExtra("sourceJobId");
        if (prefillJob != null && !prefillJob.isEmpty()) {
            mode = MODE_VIDEO_TO_GIF;
            sourceVideoJobId = prefillJob;
        }
        if (savedInstanceState != null) {
            mode = savedInstanceState.getString("mode", mode);
            activeJobId = savedInstanceState.getString("activeJobId", "");
            exportJobId = savedInstanceState.getString("exportJobId", "");
            sourceVideoJobId = savedInstanceState.getString("sourceVideoJobId", sourceVideoJobId);
            String savedUri = savedInstanceState.getString("sourceVideoUri", "");
            if (!savedUri.isEmpty()) sourceVideoUri = Uri.parse(savedUri);
            gifDelayMs = savedInstanceState.getInt("gifDelayMs", gifDelayMs);
            gifMaxSide = savedInstanceState.getInt("gifMaxSide", gifMaxSide);
            gifLoopCount = savedInstanceState.getInt("gifLoopCount", gifLoopCount);
            gifCoverCrop = savedInstanceState.getBoolean("gifCoverCrop", gifCoverCrop);
            gifDither = savedInstanceState.getBoolean("gifDither", gifDither);
            mp4Width = savedInstanceState.getInt("mp4Width", mp4Width);
            mp4Height = savedInstanceState.getInt("mp4Height", mp4Height);
            mp4ImageDurationMs = savedInstanceState.getInt("mp4ImageDurationMs", mp4ImageDurationMs);
            mp4Fps = savedInstanceState.getInt("mp4Fps", mp4Fps);
            mp4Crossfade = savedInstanceState.getBoolean("mp4Crossfade", mp4Crossfade);
            mp4CoverCrop = savedInstanceState.getBoolean("mp4CoverCrop", mp4CoverCrop);
            v2gDurationMs = savedInstanceState.getLong("v2gDurationMs", v2gDurationMs);
            v2gFps = savedInstanceState.getInt("v2gFps", v2gFps);
            v2gMaxSide = savedInstanceState.getInt("v2gMaxSide", v2gMaxSide);
            v2gDither = savedInstanceState.getBoolean("v2gDither", v2gDither);
        }

        buildUi();
        renderAll();

        if (!sourceVideoJobId.isEmpty()) {
            loadVideoInfoFromJob(sourceVideoJobId);
        } else if (sourceVideoUri != null) {
            loadVideoInfoFromUri(sourceVideoUri);
        }
    }

    private void buildUi() {
        LinearLayout root = column();
        root.setBackgroundColor(palette.page);

        LinearLayout bar = row();
        Button back = button("‹", v -> finish());
        back.setContentDescription("返回");
        bar.addView(back, new LinearLayout.LayoutParams(dp(52), dp(48)));
        bar.addView(UiStyle.text(this, TITLE, 20, palette.ink, true));
        root.addView(bar, new LinearLayout.LayoutParams(-1, dp(ScreenInsets.TOP_BAR_DP)));

        ScrollView scroll = new ScrollView(this);
        LinearLayout body = column();
        body.setPadding(dp(18), dp(6), dp(18), dp(28));

        // Mode switcher row
        LinearLayout modeRow = row();
        tabImagesGif = tabButton("多图制 GIF", v -> switchMode(MODE_IMAGES_TO_GIF));
        tabImagesMp4 = tabButton("多图制视频", v -> switchMode(MODE_IMAGES_TO_MP4));
        tabVideoGif = tabButton("视频转 GIF", v -> switchMode(MODE_VIDEO_TO_GIF));
        modeRow.addView(tabImagesGif, weighted(0, 6));
        modeRow.addView(tabImagesMp4, weighted(3, 3));
        modeRow.addView(tabVideoGif, weighted(6, 0));
        body.addView(modeRow);

        // Multi-image picker section
        imageSection = column();
        imageCountHint = UiStyle.text(this, "", 13, palette.muted, false);
        imageSection.addView(imageCountHint, spaced(12));
        LinearLayout pickRow = row();
        pickImagesBtn = button("添加相册图片", v -> openImagePicker());
        pickHistoryImagesBtn = button("从生成记录选取", v -> pickFromHistoryImages());
        pickRow.addView(pickImagesBtn, weighted(0, 6));
        pickRow.addView(pickHistoryImagesBtn, weighted(6, 0));
        imageSection.addView(pickRow, spaced(8));
        imageListContainer = column();
        imageSection.addView(imageListContainer, spaced(8));
        body.addView(imageSection);

        // Video picker section
        videoSection = column();
        LinearLayout videoPickRow = row();
        pickVideoBtn = button("选择设备视频", v -> openVideoPicker());
        pickHistoryVideoBtn = button("从生成记录选取视频", v -> pickFromHistoryVideos());
        videoPickRow.addView(pickVideoBtn, weighted(0, 6));
        videoPickRow.addView(pickHistoryVideoBtn, weighted(6, 0));
        videoSection.addView(videoPickRow, spaced(12));
        videoPreviewBox = column();
        videoSection.addView(videoPreviewBox, spaced(8));
        body.addView(videoSection);

        // GIF options
        gifOptsSection = column();
        gifDelayBtn = field(gifOptsSection, "每帧时长", v -> chooseGifDelay());
        gifSizeBtn = field(gifOptsSection, "输出长边尺寸", v -> chooseGifSize());
        gifFitBtn = field(gifOptsSection, "画面适配", v -> chooseGifFit());
        gifLoopBtn = field(gifOptsSection, "循环播放", v -> chooseGifLoop());
        gifDitherBtn = field(gifOptsSection, "色彩抖动优化", v -> {
            gifDither = !gifDither;
            renderAll();
        });
        body.addView(gifOptsSection);

        // MP4 options
        mp4OptsSection = column();
        mp4ResBtn = field(mp4OptsSection, "视频分辨率与画幅", v -> chooseMp4Resolution());
        mp4DurBtn = field(mp4OptsSection, "每张图片停留时长", v -> chooseMp4Duration());
        mp4FpsBtn = field(mp4OptsSection, "视频帧率", v -> chooseMp4Fps());
        mp4TransBtn = field(mp4OptsSection, "图片切换过渡", v -> {
            mp4Crossfade = !mp4Crossfade;
            renderAll();
        });
        mp4FitBtn = field(mp4OptsSection, "画面适配", v -> {
            mp4CoverCrop = !mp4CoverCrop;
            renderAll();
        });
        body.addView(mp4OptsSection);

        // Video-to-GIF options
        v2gOptsSection = column();
        label(v2gOptsSection, "起始时间（秒）");
        v2gStartInput = new EditText(this);
        v2gStartInput.setSingleLine(true);
        v2gStartInput.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL);
        v2gStartInput.setFilters(new InputFilter[]{new InputFilter.LengthFilter(10)});
        v2gStartInput.setText("0");
        v2gStartInput.setHint("0");
        v2gStartInput.setTextColor(palette.ink);
        v2gStartInput.setHintTextColor(palette.muted);
        v2gStartInput.setPadding(dp(14), dp(12), dp(14), dp(12));
        v2gStartInput.setBackground(UiStyle.surface(this, palette.surface, 14, true));
        v2gOptsSection.addView(v2gStartInput, spaced(4));
        v2gDurBtn = field(v2gOptsSection, "截取时长", v -> chooseV2gDuration());
        v2gFpsBtn = field(v2gOptsSection, "GIF 帧率", v -> chooseV2gFps());
        v2gSizeBtn = field(v2gOptsSection, "输出长边尺寸", v -> chooseV2gSize());
        v2gDitherBtn = field(v2gOptsSection, "色彩抖动优化", v -> {
            v2gDither = !v2gDither;
            renderAll();
        });
        body.addView(v2gOptsSection);

        submitBtn = button("", v -> submit());
        submitBtn.setTextColor(palette.onPrimary);
        UiStyle.clickable(submitBtn, palette.primary, 16);
        body.addView(submitBtn, spaced(16));

        statusContainer = column();
        body.addView(statusContainer, spaced(12));

        scroll.addView(body);
        root.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
        setContentView(root);
        ScreenInsets.apply(this, root);
    }

    private void switchMode(String target) {
        if (mode.equals(target)) return;
        mode = target;
        renderAll();
    }

    private void renderAll() {
        styleTab(tabImagesGif, MODE_IMAGES_TO_GIF.equals(mode));
        styleTab(tabImagesMp4, MODE_IMAGES_TO_MP4.equals(mode));
        styleTab(tabVideoGif, MODE_VIDEO_TO_GIF.equals(mode));

        boolean isImages = MODE_IMAGES_TO_GIF.equals(mode) || MODE_IMAGES_TO_MP4.equals(mode);
        imageSection.setVisibility(isImages ? View.VISIBLE : View.GONE);
        videoSection.setVisibility(MODE_VIDEO_TO_GIF.equals(mode) ? View.VISIBLE : View.GONE);
        gifOptsSection.setVisibility(MODE_IMAGES_TO_GIF.equals(mode) ? View.VISIBLE : View.GONE);
        mp4OptsSection.setVisibility(MODE_IMAGES_TO_MP4.equals(mode) ? View.VISIBLE : View.GONE);
        v2gOptsSection.setVisibility(MODE_VIDEO_TO_GIF.equals(mode) ? View.VISIBLE : View.GONE);

        imageCountHint.setText(selectedImages.isEmpty()
                ? "请添加多张图片并调整顺序（最多 " + MAX_LOCAL_IMAGES + " 张）"
                : "已选择 " + selectedImages.size() + " 张图片，可上下调整帧顺序");
        pickImagesBtn.setEnabled(!busyLoading && selectedImages.size() < MAX_LOCAL_IMAGES);
        pickHistoryImagesBtn.setEnabled(!busyLoading && selectedImages.size() < MAX_LOCAL_IMAGES);
        renderImageList();
        renderVideoInfo();

        gifDelayBtn.setText(String.format(Locale.US, "%.1f 秒 / 帧（约 %.1f fps）", gifDelayMs / 1000.0, 1000.0 / gifDelayMs));
        gifSizeBtn.setText(gifMaxSide + " px");
        gifFitBtn.setText(gifCoverCrop ? "裁切铺满画面" : "完整适应留边");
        gifLoopBtn.setText(gifLoopCount == 0 ? "无限循环" : gifLoopCount < 0 ? "仅播放 1 次" : "循环 " + gifLoopCount + " 次");
        gifDitherBtn.setText(gifDither ? "开启（色彩更平滑）" : "关闭（体积更小）");

        mp4ResBtn.setText(mp4ResolutionLabel(mp4Width, mp4Height));
        mp4DurBtn.setText(String.format(Locale.US, "%.1f 秒 / 张", mp4ImageDurationMs / 1000.0));
        mp4FpsBtn.setText(mp4Fps + " fps");
        mp4TransBtn.setText(mp4Crossfade ? "淡入淡出过渡" : "直接切换");
        mp4FitBtn.setText(mp4CoverCrop ? "裁切铺满画面" : "完整适应留边");

        v2gDurBtn.setText(v2gDurationMs <= 0 ? "转换全部时长（最多 240 帧）" : (v2gDurationMs / 1000) + " 秒");
        v2gFpsBtn.setText(v2gFps + " fps");
        v2gSizeBtn.setText(v2gMaxSide + " px");
        v2gDitherBtn.setText(v2gDither ? "开启（色彩更平滑）" : "关闭（体积更小）");

        if (MODE_IMAGES_TO_GIF.equals(mode)) {
            submitBtn.setText("开始制作 GIF 动图");
            submitBtn.setEnabled(!busyLoading && !selectedImages.isEmpty());
        } else if (MODE_IMAGES_TO_MP4.equals(mode)) {
            submitBtn.setText("开始合成 MP4 视频");
            submitBtn.setEnabled(!busyLoading && !selectedImages.isEmpty());
        } else {
            submitBtn.setText("开始转换视频为 GIF");
            submitBtn.setEnabled(!busyLoading && (!sourceVideoJobId.isEmpty() || sourceVideoUri != null));
        }
    }

    private void renderImageList() {
        imageListContainer.removeAllViews();
        for (int i = 0; i < selectedImages.size(); i++) {
            final int index = i;
            ImageSource item = selectedImages.get(i);
            LinearLayout card = row();
            card.setPadding(dp(10), dp(8), dp(10), dp(8));
            card.setBackground(UiStyle.surface(this, palette.surface, 14, true));

            ImageView thumb = new ImageView(this);
            thumb.setScaleType(ImageView.ScaleType.CENTER_CROP);
            thumb.setBackgroundColor(palette.page);
            if (item.thumb != null && !item.thumb.isRecycled()) {
                thumb.setImageBitmap(item.thumb);
            }
            card.addView(thumb, new LinearLayout.LayoutParams(dp(48), dp(48)));

            LinearLayout info = column();
            info.setPadding(dp(10), 0, dp(6), 0);
            info.addView(UiStyle.text(this, "第 " + (i + 1) + " 帧", 14, palette.ink, true));
            TextView name = UiStyle.text(this, item.label, 12, palette.muted, false);
            name.setSingleLine(true);
            name.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);
            info.addView(name);
            card.addView(info, new LinearLayout.LayoutParams(0, -2, 1));

            Button up = smallButton("↑", v -> {
                if (index > 0) {
                    ImageSource moved = selectedImages.remove(index);
                    selectedImages.add(index - 1, moved);
                    renderAll();
                }
            });
            up.setEnabled(index > 0);
            Button down = smallButton("↓", v -> {
                if (index < selectedImages.size() - 1) {
                    ImageSource moved = selectedImages.remove(index);
                    selectedImages.add(index + 1, moved);
                    renderAll();
                }
            });
            down.setEnabled(index < selectedImages.size() - 1);
            Button remove = smallButton("×", v -> {
                ImageSource removed = selectedImages.remove(index);
                disposeImageSource(removed);
                renderAll();
            });
            card.addView(up, new LinearLayout.LayoutParams(dp(38), dp(38)));
            card.addView(down, new LinearLayout.LayoutParams(dp(38), dp(38)));
            card.addView(remove, new LinearLayout.LayoutParams(dp(38), dp(38)));

            imageListContainer.addView(card, spaced(6));
        }
    }

    private void renderVideoInfo() {
        videoPreviewBox.removeAllViews();
        if (sourceVideoJobId.isEmpty() && sourceVideoUri == null) {
            videoPreviewBox.addView(UiStyle.text(this, "尚未选择源视频，可从设备相册或历史生成记录中选择。", 13, palette.muted, false));
            return;
        }
        LinearLayout card = row();
        card.setPadding(dp(12), dp(10), dp(12), dp(10));
        card.setBackground(UiStyle.surface(this, palette.surface, 14, true));
        if (sourceVideoThumb != null && !sourceVideoThumb.isRecycled()) {
            ImageView iv = new ImageView(this);
            iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
            iv.setImageBitmap(sourceVideoThumb);
            card.addView(iv, new LinearLayout.LayoutParams(dp(72), dp(54)));
        }
        LinearLayout info = column();
        info.setPadding(dp(10), 0, 0, 0);
        info.addView(UiStyle.text(this, sourceVideoLabel.isEmpty() ? "已选择视频" : sourceVideoLabel, 14, palette.ink, true));
        String meta = sourceVideoDurationMs > 0
                ? String.format(Locale.US, "时长 %.1f 秒 · %dx%d", sourceVideoDurationMs / 1000.0, sourceVideoWidth, sourceVideoHeight)
                : "正在读取视频信息…";
        info.addView(UiStyle.text(this, meta, 12, palette.muted, false));
        card.addView(info, new LinearLayout.LayoutParams(0, -2, 1));
        videoPreviewBox.addView(card);
    }

    private void openImagePicker() {
        int remaining = MAX_LOCAL_IMAGES - selectedImages.size();
        if (remaining <= 0) {
            toast("最多支持 " + MAX_LOCAL_IMAGES + " 张图片");
            return;
        }
        Intent pick;
        if (Build.VERSION.SDK_INT >= 33) {
            pick = new Intent(android.provider.MediaStore.ACTION_PICK_IMAGES).setType("image/*");
            pick.putExtra(android.provider.MediaStore.EXTRA_PICK_IMAGES_MAX,
                    Math.min(remaining, android.provider.MediaStore.getPickImagesMaxLimit()));
        } else {
            pick = AttachmentSelection.documents(true);
        }
        try {
            startActivityForResult(pick, PICK_IMAGES);
        } catch (ActivityNotFoundException missing) {
            try { startActivityForResult(AttachmentSelection.documents(true), PICK_IMAGES); }
            catch (ActivityNotFoundException none) { toast("没有可用的图片选择器"); }
        }
    }

    private void openVideoPicker() {
        Intent pick = new Intent(Intent.ACTION_OPEN_DOCUMENT)
                .addCategory(Intent.CATEGORY_OPENABLE)
                .setType("video/*");
        try {
            startActivityForResult(pick, PICK_VIDEO);
        } catch (ActivityNotFoundException missing) {
            toast("没有可用的视频选择器");
        }
    }

    private void pickFromHistoryImages() {
        workers.execute(() -> {
            List<JSONObject> all = store.list(null);
            List<JSONObject> images = new ArrayList<>();
            for (JSONObject job : all) {
                if (!"complete".equals(job.optString("state"))) continue;
                String mime = job.optString("mime");
                if (mime.startsWith("image/") && !"image/gif".equals(mime) && store.resultFile(job.optString("id")).isFile()) {
                    images.add(job);
                }
            }
            runOnUiThread(() -> {
                if (isDestroyed()) return;
                if (images.isEmpty()) {
                    toast("暂无已完成的生成图片记录");
                    return;
                }
                String[] titles = new String[images.size()];
                for (int i = 0; i < images.size(); i++) {
                    JSONObject item = images.get(i);
                    String prompt = item.optString("prompt", "").trim();
                    if (prompt.length() > 36) prompt = prompt.substring(0, 36) + "…";
                    titles[i] = item.optString("model", "图片") + " · " + (prompt.isEmpty() ? item.optString("id").substring(0, 8) : prompt);
                }
                ChoiceDialogs.single(this, "选择历史生成图片", titles, -1, index -> {
                    JSONObject chosen = images.get(index);
                    File file = store.resultFile(chosen.optString("id"));
                    workers.execute(() -> {
                        Bitmap thumb = decodeThumb(file);
                        runOnUiThread(() -> {
                            if (isDestroyed()) { if (thumb != null) thumb.recycle(); return; }
                            if (selectedImages.size() < MAX_LOCAL_IMAGES) {
                                selectedImages.add(new ImageSource(file, titles[index], false, thumb));
                                renderAll();
                            } else if (thumb != null) {
                                thumb.recycle();
                            }
                        });
                    });
                });
            });
        });
    }

    private void pickFromHistoryVideos() {
        workers.execute(() -> {
            List<JSONObject> all = store.list(null);
            List<JSONObject> videos = new ArrayList<>();
            for (JSONObject job : all) {
                if (!"complete".equals(job.optString("state"))) continue;
                if (job.optString("mime").startsWith("video/") && store.resultFile(job.optString("id")).isFile()) {
                    videos.add(job);
                }
            }
            runOnUiThread(() -> {
                if (isDestroyed()) return;
                if (videos.isEmpty()) {
                    toast("暂无已完成的视频记录");
                    return;
                }
                String[] titles = new String[videos.size()];
                for (int i = 0; i < videos.size(); i++) {
                    JSONObject item = videos.get(i);
                    String prompt = item.optString("prompt", "").trim();
                    if (prompt.length() > 36) prompt = prompt.substring(0, 36) + "…";
                    titles[i] = item.optString("model", "视频") + " · " + (prompt.isEmpty() ? item.optString("id").substring(0, 8) : prompt);
                }
                ChoiceDialogs.single(this, "选择历史视频", titles, -1, index -> {
                    sourceVideoUri = null;
                    sourceVideoJobId = videos.get(index).optString("id");
                    loadVideoInfoFromJob(sourceVideoJobId);
                });
            });
        });
    }

    private void loadVideoInfoFromJob(String jobId) {
        busyLoading = true;
        renderAll();
        workers.execute(() -> {
            File file = store.resultFile(jobId);
            JSONObject record = store.get(jobId);
            try {
                MediaComposeEngine.VideoInfo info = MediaComposeEngine.probeVideo(getApplicationContext(), file, null, 240);
                String label = record == null ? "历史视频" : record.optString("prompt", "历史视频");
                if (label.length() > 40) label = label.substring(0, 40) + "…";
                final String finalLabel = label;
                runOnUiThread(() -> {
                    busyLoading = false;
                    if (isDestroyed()) { if (info.thumbnail != null) info.thumbnail.recycle(); return; }
                    replaceVideoThumb(info.thumbnail);
                    sourceVideoLabel = finalLabel;
                    sourceVideoDurationMs = info.durationMs;
                    sourceVideoWidth = info.width;
                    sourceVideoHeight = info.height;
                    renderAll();
                });
            } catch (Exception failure) {
                runOnUiThread(() -> {
                    busyLoading = false;
                    if (!isDestroyed()) {
                        sourceVideoJobId = "";
                        toast(ApiFailure.local(failure));
                        renderAll();
                    }
                });
            }
        });
    }

    private void loadVideoInfoFromUri(Uri uri) {
        busyLoading = true;
        renderAll();
        Context app = getApplicationContext();
        workers.execute(() -> {
            try {
                MediaComposeEngine.VideoInfo info = MediaComposeEngine.probeVideo(app, null, uri, 240);
                String name = "已选设备视频";
                try {
                    JSONObject desc = AttachmentBatch.descriptor(app.getContentResolver(), uri);
                    String display = desc.optString("displayName");
                    if (!display.isEmpty()) name = display;
                } catch (Exception ignored) {}
                final String finalName = name;
                runOnUiThread(() -> {
                    busyLoading = false;
                    if (isDestroyed()) { if (info.thumbnail != null) info.thumbnail.recycle(); return; }
                    replaceVideoThumb(info.thumbnail);
                    sourceVideoLabel = finalName;
                    sourceVideoDurationMs = info.durationMs;
                    sourceVideoWidth = info.width;
                    sourceVideoHeight = info.height;
                    renderAll();
                });
            } catch (Exception failure) {
                runOnUiThread(() -> {
                    busyLoading = false;
                    if (!isDestroyed()) {
                        sourceVideoUri = null;
                        toast(ApiFailure.local(failure));
                        renderAll();
                    }
                });
            }
        });
    }

    private void replaceVideoThumb(Bitmap next) {
        if (sourceVideoThumb != null && !sourceVideoThumb.isRecycled()) sourceVideoThumb.recycle();
        sourceVideoThumb = next;
    }

    private void submit() {
        if (busyLoading) return;
        String jobId = MediaGenerationStore.newId();
        String chosenMode = mode;
        busyLoading = true;
        renderAll();
        Context app = getApplicationContext();

        if (MODE_IMAGES_TO_GIF.equals(chosenMode) || MODE_IMAGES_TO_MP4.equals(chosenMode)) {
            if (selectedImages.isEmpty()) {
                busyLoading = false;
                renderAll();
                toast("请先添加至少 1 张图片");
                return;
            }
            List<File> files = new ArrayList<>(selectedImages.size());
            for (ImageSource src : selectedImages) files.add(src.file);
            workers.execute(() -> {
                try {
                    JSONArray stored = store.storeComposeImages(jobId, files);
                    JSONObject job = new JSONObject()
                            .put("id", jobId)
                            .put("sessionId", sessionId)
                            .put("createdAt", System.currentTimeMillis())
                            .put("operation", chosenMode)
                            .put("video", MODE_IMAGES_TO_MP4.equals(chosenMode))
                            .put("model", MODE_IMAGES_TO_MP4.equals(chosenMode) ? "本地视频合成" : "本地 GIF 制作")
                            .put("prompt", MODE_IMAGES_TO_MP4.equals(chosenMode)
                                    ? ("多图合成 MP4（" + files.size() + " 张 · " + mp4Width + "x" + mp4Height + "）")
                                    : ("多图制作 GIF（" + files.size() + " 帧 · " + gifMaxSide + "px）"))
                            .put("sourceImages", stored)
                            .put("backgroundColor", Color.BLACK);
                    if (MODE_IMAGES_TO_GIF.equals(chosenMode)) {
                        job.put("maxSide", gifMaxSide)
                                .put("frameDelayMs", gifDelayMs)
                                .put("loopCount", gifLoopCount)
                                .put("coverCrop", gifCoverCrop)
                                .put("dither", gifDither);
                    } else {
                        job.put("videoWidth", mp4Width)
                                .put("videoHeight", mp4Height)
                                .put("fps", mp4Fps)
                                .put("imageDurationMs", mp4ImageDurationMs)
                                .put("coverCrop", mp4CoverCrop)
                                .put("crossfade", mp4Crossfade);
                    }
                    startLocalJobOnUi(jobId, job);
                } catch (Exception failure) {
                    try { store.delete(jobId); } catch (Exception ignored) {}
                    runOnUiThread(() -> {
                        busyLoading = false;
                        if (!isDestroyed()) { renderAll(); toast(ApiFailure.local(failure)); }
                    });
                }
            });
            return;
        }

        // Video to GIF
        long parsedStartMs = 0L;
        try {
            String raw = v2gStartInput.getText().toString().trim();
            if (!raw.isEmpty()) parsedStartMs = Math.max(0L, Math.round(Double.parseDouble(raw) * 1000.0));
        } catch (NumberFormatException ignored) {
            parsedStartMs = 0L;
        }
        final long startMs = parsedStartMs;
        final String jobRef = sourceVideoJobId;
        final Uri uriRef = sourceVideoUri;
        final String labelRef = sourceVideoLabel;
        workers.execute(() -> {
            try {
                if (jobRef.isEmpty()) {
                    store.storeComposeVideo(jobId, app, null, uriRef);
                }
                JSONObject job = new JSONObject()
                        .put("id", jobId)
                        .put("sessionId", sessionId)
                        .put("createdAt", System.currentTimeMillis())
                        .put("operation", MODE_VIDEO_TO_GIF)
                        .put("video", false)
                        .put("model", "本地视频转 GIF")
                        .put("prompt", "视频转 GIF · " + (labelRef.isEmpty() ? "本地视频" : labelRef))
                        .put("sourceJobId", jobRef)
                        .put("startMs", startMs)
                        .put("clipDurationMs", v2gDurationMs)
                        .put("fps", v2gFps)
                        .put("maxSide", v2gMaxSide)
                        .put("loopCount", 0)
                        .put("dither", v2gDither);
                startLocalJobOnUi(jobId, job);
            } catch (Exception failure) {
                try { store.delete(jobId); } catch (Exception ignored) {}
                runOnUiThread(() -> {
                    busyLoading = false;
                    if (!isDestroyed()) { renderAll(); toast(ApiFailure.local(failure)); }
                });
            }
        });
    }

    private void startLocalJobOnUi(String jobId, JSONObject job) {
        runOnUiThread(() -> {
            busyLoading = false;
            if (isDestroyed()) {
                workers.execute(() -> { try { store.delete(jobId); } catch (Exception ignored) {} });
                return;
            }
            try {
                MediaGenerationService.start(this, job);
                activeJobId = jobId;
                renderAll();
                refreshStatusCard();
                toast("已开始制作，可留在此页等待或前往工作台查看记录");
            } catch (Exception failure) {
                workers.execute(() -> { try { store.delete(jobId); } catch (Exception ignored) {} });
                renderAll();
                toast(ApiFailure.local(failure));
            }
        });
    }

    private void refreshStatusCard() {
        if (!started || statusContainer == null) return;
        statusContainer.removeAllViews();
        if (activeJobId.isEmpty()) return;
        String id = activeJobId;
        workers.execute(() -> {
            JSONObject job = store.get(id);
            runOnUiThread(() -> {
                if (!started || isDestroyed() || job == null) return;
                statusContainer.removeAllViews();
                boolean active = MediaGenerationService.active(id);
                String state = job.optString("state");
                boolean completed = "complete".equals(state) && store.resultFile(id).isFile();
                LinearLayout card = column();
                card.setPadding(dp(14), dp(12), dp(14), dp(12));
                card.setBackground(UiStyle.surface(this, palette.surface, 16, true));
                card.addView(UiStyle.text(this, job.optString("model", "本地制作"), 15, palette.ink, true));
                card.addView(UiStyle.text(this, job.optString("prompt"), 14, palette.ink, false));
                String status = active ? job.optString("detail", "制作中…")
                        : completed ? "制作完成" : job.optString("detail", "制作失败");
                card.addView(UiStyle.text(this, status, 13, palette.muted, false));
                LinearLayout actions = row();
                if (completed) {
                    action(actions, "预览", v -> MediaPreview.show(this, store.resultFile(id), job.optString("mime")));
                    action(actions, "保存到…", v -> saveOutput(id, job.optString("mime")));
                } else if (active) {
                    action(actions, "停止", v -> {
                        v.setEnabled(false);
                        MediaGenerationService.stop(id);
                    });
                }
                if (actions.getChildCount() > 0) card.addView(actions, spaced(8));
                statusContainer.addView(card);
            });
        });
    }

    private void saveOutput(String id, String mime) {
        exportJobId = id;
        try {
            startActivityForResult(MediaPreview.createDocument(mime, id), SAVE_OUTPUT);
        } catch (RuntimeException unavailable) {
            exportJobId = "";
            toast("无法打开文件选择器");
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (resultCode != RESULT_OK || data == null) return;
        if (requestCode == PICK_IMAGES) {
            List<Uri> uris = AttachmentBatch.collect(data);
            if (uris.isEmpty()) return;
            int remaining = MAX_LOCAL_IMAGES - selectedImages.size();
            if (uris.size() > remaining) {
                toast("最多添加 " + MAX_LOCAL_IMAGES + " 张图片");
                uris = new ArrayList<>(uris.subList(0, Math.max(0, remaining)));
            }
            importPickedImages(uris);
        } else if (requestCode == PICK_VIDEO) {
            Uri uri = data.getData();
            if (uri == null) return;
            sourceVideoJobId = "";
            sourceVideoUri = uri;
            loadVideoInfoFromUri(uri);
        } else if (requestCode == SAVE_OUTPUT) {
            String id = exportJobId;
            exportJobId = "";
            Uri target = data.getData();
            if (id.isEmpty() || target == null) return;
            File source = store.resultFile(id);
            workers.execute(() -> {
                try {
                    MediaPreview.export(getApplicationContext(), source, target);
                    runOnUiThread(() -> toast("文件已保存"));
                } catch (Exception failure) {
                    runOnUiThread(() -> toast(ApiFailure.local(failure)));
                }
            });
        }
    }

    private void importPickedImages(List<Uri> uris) {
        busyLoading = true;
        renderAll();
        Context app = getApplicationContext();
        File cacheDir = new File(getCacheDir(), "compose-picked");
        workers.execute(() -> {
            if (!cacheDir.isDirectory()) cacheDir.mkdirs();
            List<ImageSource> imported = new ArrayList<>();
            List<String> errors = new ArrayList<>();
            for (Uri uri : uris) {
                try {
                    JSONObject desc = AttachmentBatch.descriptor(app.getContentResolver(), uri);
                    String name = desc.optString("displayName", "图片");
                    File temp = File.createTempFile("pick-", ".img", cacheDir);
                    try (java.io.InputStream in = app.getContentResolver().openInputStream(uri);
                         java.io.FileOutputStream out = new java.io.FileOutputStream(temp)) {
                        if (in == null) throw new java.io.IOException("无法读取图片：" + name);
                        byte[] buf = new byte[16384];
                        long total = 0;
                        int count;
                        while ((count = in.read(buf)) != -1) {
                            total += count;
                            if (total > MediaHttp.IMAGE_LIMIT) throw new java.io.IOException("图片过大：" + name);
                            out.write(buf, 0, count);
                        }
                    }
                    Bitmap thumb = decodeThumb(temp);
                    if (thumb == null) {
                        temp.delete();
                        errors.add("无法识别图片：" + name);
                        continue;
                    }
                    imported.add(new ImageSource(temp, name, true, thumb));
                } catch (Exception failure) {
                    errors.add(ApiFailure.local(failure));
                }
            }
            runOnUiThread(() -> {
                busyLoading = false;
                if (isDestroyed()) {
                    for (ImageSource item : imported) disposeImageSource(item);
                    return;
                }
                for (ImageSource item : imported) {
                    if (selectedImages.size() < MAX_LOCAL_IMAGES) selectedImages.add(item);
                    else disposeImageSource(item);
                }
                renderAll();
                if (!errors.isEmpty()) toast(android.text.TextUtils.join("；", errors));
            });
        });
    }

    private static Bitmap decodeThumb(File file) {
        try {
            return AttachmentBatch.decode(file, 160);
        } catch (Exception ignored) {
            return null;
        }
    }

    private static void disposeImageSource(ImageSource item) {
        if (item == null) return;
        if (item.thumb != null && !item.thumb.isRecycled()) item.thumb.recycle();
        if (item.ownedTemp && item.file != null && item.file.exists()) item.file.delete();
    }

    // Choice pickers
    private void chooseGifDelay() {
        int[] values = {100, 150, 200, 300, 500, 800, 1000};
        String[] labels = {"0.1 秒（10 fps）", "0.15 秒（约 6.7 fps）", "0.2 秒（5 fps）", "0.3 秒", "0.5 秒", "0.8 秒", "1.0 秒"};
        int checked = 3;
        for (int i = 0; i < values.length; i++) if (values[i] == gifDelayMs) checked = i;
        ChoiceDialogs.single(this, "每帧时长", labels, checked, i -> { gifDelayMs = values[i]; renderAll(); });
    }

    private void chooseGifSize() {
        int[] values = {320, 480, 640, 720};
        String[] labels = {"320 px（轻量小体积）", "480 px（推荐均衡）", "640 px（高清）", "720 px（超清）"};
        int checked = 1;
        for (int i = 0; i < values.length; i++) if (values[i] == gifMaxSide) checked = i;
        ChoiceDialogs.single(this, "输出长边尺寸", labels, checked, i -> { gifMaxSide = values[i]; renderAll(); });
    }

    private void chooseGifFit() {
        ChoiceDialogs.single(this, "画面适配", new String[]{"完整适应留边", "裁切铺满画面"}, gifCoverCrop ? 1 : 0, i -> {
            gifCoverCrop = i == 1;
            renderAll();
        });
    }

    private void chooseGifLoop() {
        int[] values = {0, -1, 3};
        String[] labels = {"无限循环", "仅播放 1 次", "循环 3 次"};
        int checked = gifLoopCount == 0 ? 0 : gifLoopCount < 0 ? 1 : 2;
        ChoiceDialogs.single(this, "循环播放", labels, checked, i -> { gifLoopCount = values[i]; renderAll(); });
    }

    private void chooseMp4Resolution() {
        int[][] sizes = {{1280, 720}, {720, 1280}, {720, 720}, {960, 720}, {720, 960}};
        String[] labels = {"横屏 16:9（1280×720）", "竖屏 9:16（720×1280）", "方形 1:1（720×720）", "横屏 4:3（960×720）", "竖屏 3:4（720×960）"};
        int checked = 0;
        for (int i = 0; i < sizes.length; i++) if (sizes[i][0] == mp4Width && sizes[i][1] == mp4Height) checked = i;
        ChoiceDialogs.single(this, "视频分辨率与画幅", labels, checked, i -> {
            mp4Width = sizes[i][0];
            mp4Height = sizes[i][1];
            renderAll();
        });
    }

    private static String mp4ResolutionLabel(int w, int h) {
        if (w == 1280 && h == 720) return "横屏 16:9（1280×720）";
        if (w == 720 && h == 1280) return "竖屏 9:16（720×1280）";
        if (w == 720 && h == 720) return "方形 1:1（720×720）";
        if (w == 960 && h == 720) return "横屏 4:3（960×720）";
        if (w == 720 && h == 960) return "竖屏 3:4（720×960）";
        return w + "×" + h;
    }

    private void chooseMp4Duration() {
        int[] values = {1000, 1500, 2000, 3000, 5000};
        String[] labels = {"1.0 秒 / 张", "1.5 秒 / 张", "2.0 秒 / 张", "3.0 秒 / 张", "5.0 秒 / 张"};
        int checked = 2;
        for (int i = 0; i < values.length; i++) if (values[i] == mp4ImageDurationMs) checked = i;
        ChoiceDialogs.single(this, "每张图片停留时长", labels, checked, i -> { mp4ImageDurationMs = values[i]; renderAll(); });
    }

    private void chooseMp4Fps() {
        int[] values = {24, 30};
        String[] labels = {"24 fps（电影感、体积小）", "30 fps（更流畅）"};
        ChoiceDialogs.single(this, "视频帧率", labels, mp4Fps == 30 ? 1 : 0, i -> { mp4Fps = values[i]; renderAll(); });
    }

    private void chooseV2gDuration() {
        long[] values = {0L, 2000L, 4000L, 6000L, 8000L, 10000L};
        String[] labels = {"全部时长（最多 240 帧）", "2 秒", "4 秒", "6 秒", "8 秒", "10 秒"};
        int checked = 0;
        for (int i = 0; i < values.length; i++) if (values[i] == v2gDurationMs) checked = i;
        ChoiceDialogs.single(this, "截取时长", labels, checked, i -> { v2gDurationMs = values[i]; renderAll(); });
    }

    private void chooseV2gFps() {
        int[] values = {5, 8, 10, 12, 15};
        String[] labels = {"5 fps（体积最小）", "8 fps", "10 fps（推荐）", "12 fps", "15 fps（流畅）"};
        int checked = 2;
        for (int i = 0; i < values.length; i++) if (values[i] == v2gFps) checked = i;
        ChoiceDialogs.single(this, "GIF 帧率", labels, checked, i -> { v2gFps = values[i]; renderAll(); });
    }

    private void chooseV2gSize() {
        int[] values = {320, 480, 640};
        String[] labels = {"320 px（轻量）", "480 px（推荐）", "640 px（高清）"};
        int checked = 1;
        for (int i = 0; i < values.length; i++) if (values[i] == v2gMaxSide) checked = i;
        ChoiceDialogs.single(this, "输出长边尺寸", labels, checked, i -> { v2gMaxSide = values[i]; renderAll(); });
    }

    @Override
    protected void onStart() {
        super.onStart();
        started = true;
        MediaGenerationService.listen(onServiceChanged);
        refreshStatusCard();
    }

    @Override
    protected void onStop() {
        started = false;
        MediaGenerationService.unlisten(onServiceChanged);
        super.onStop();
    }

    @Override
    protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        out.putString("mode", mode);
        out.putString("activeJobId", activeJobId);
        out.putString("exportJobId", exportJobId);
        out.putString("sourceVideoJobId", sourceVideoJobId);
        if (sourceVideoUri != null) out.putString("sourceVideoUri", sourceVideoUri.toString());
        out.putInt("gifDelayMs", gifDelayMs);
        out.putInt("gifMaxSide", gifMaxSide);
        out.putInt("gifLoopCount", gifLoopCount);
        out.putBoolean("gifCoverCrop", gifCoverCrop);
        out.putBoolean("gifDither", gifDither);
        out.putInt("mp4Width", mp4Width);
        out.putInt("mp4Height", mp4Height);
        out.putInt("mp4ImageDurationMs", mp4ImageDurationMs);
        out.putInt("mp4Fps", mp4Fps);
        out.putBoolean("mp4Crossfade", mp4Crossfade);
        out.putBoolean("mp4CoverCrop", mp4CoverCrop);
        out.putLong("v2gDurationMs", v2gDurationMs);
        out.putInt("v2gFps", v2gFps);
        out.putInt("v2gMaxSide", v2gMaxSide);
        out.putBoolean("v2gDither", v2gDither);
    }

    @Override
    protected void onDestroy() {
        replaceVideoThumb(null);
        for (ImageSource item : selectedImages) disposeImageSource(item);
        selectedImages.clear();
        workers.shutdown();
        super.onDestroy();
    }

    // View helpers
    private int dp(int value) { return UiStyle.dp(this, value); }
    private LinearLayout column() { LinearLayout c = new LinearLayout(this); c.setOrientation(LinearLayout.VERTICAL); return c; }
    private LinearLayout row() { LinearLayout c = new LinearLayout(this); c.setGravity(Gravity.CENTER_VERTICAL); return c; }
    private TextView label(LinearLayout p, String text) {
        TextView v = UiStyle.text(this, text, 14, palette.ink, true);
        p.addView(v, spaced(10));
        return v;
    }
    private Button button(String text, View.OnClickListener listener) {
        Button b = new Button(this);
        b.setText(text);
        b.setAllCaps(false);
        b.setTextColor(palette.ink);
        UiStyle.clickable(b, palette.surface, 14);
        b.setOnClickListener(listener);
        return b;
    }
    private Button tabButton(String text, View.OnClickListener listener) {
        Button b = button(text, listener);
        b.setMinWidth(0);
        b.setMinimumWidth(0);
        b.setTextSize(13);
        return b;
    }
    private Button smallButton(String text, View.OnClickListener listener) {
        Button b = button(text, listener);
        b.setMinWidth(0);
        b.setMinimumWidth(0);
        b.setPadding(0, 0, 0, 0);
        return b;
    }
    private void styleTab(Button tab, boolean selected) {
        int fill = selected ? ColorUtils.blendARGB(palette.surface, palette.primary, .18f) : palette.surface;
        UiStyle.clickable(tab, fill, 14, true);
        tab.setTextColor(selected ? ThemePalette.readable(palette.primary, fill) : palette.ink);
    }
    private Button field(LinearLayout p, String name, View.OnClickListener listener) {
        label(p, name);
        Button b = button("", listener);
        p.addView(b, spaced(4));
        return b;
    }
    private void action(LinearLayout p, String text, View.OnClickListener listener) {
        Button b = button(text, listener);
        b.setMinWidth(0);
        b.setMinimumWidth(0);
        p.addView(b, new LinearLayout.LayoutParams(0, -2, 1));
    }
    private LinearLayout.LayoutParams spaced(int topDp) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-1, -2);
        p.topMargin = dp(topDp);
        return p;
    }
    private LinearLayout.LayoutParams weighted(int leftDp, int rightDp) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(0, -2, 1);
        p.leftMargin = dp(leftDp);
        p.rightMargin = dp(rightDp);
        return p;
    }
    private void toast(String s) { Toast.makeText(getApplicationContext(), s, Toast.LENGTH_LONG).show(); }
}
