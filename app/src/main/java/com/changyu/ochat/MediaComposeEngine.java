package com.changyu.ochat;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.RectF;
import android.media.ExifInterface;
import android.media.MediaMetadataRetriever;
import android.net.Uri;
import android.os.Build;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.util.List;

/**
 * Local on-device media creator:
 * 1) Multi-image sequence -> animated GIF89a
 * 2) Multi-image slideshow -> H.264 MP4 video (with optional crossfade transition)
 * 3) Video (local file or content URI) -> animated GIF89a
 */
final class MediaComposeEngine {
    static final int MAX_GIF_FRAMES = 240;
    static final int MAX_GIF_SIDE = 720;

    interface Progress {
        void onProgress(String detail) throws Exception;
    }

    static final class VideoInfo {
        final long durationMs;
        final int width;
        final int height;
        final Bitmap thumbnail;

        VideoInfo(long durationMs, int width, int height, Bitmap thumbnail) {
            this.durationMs = durationMs;
            this.width = width;
            this.height = height;
            this.thumbnail = thumbnail;
        }
    }

    static final class GifOptions {
        final int maxSide;
        final int frameDelayMs;
        final int loopCount; // 0 = infinite
        final boolean coverCrop;
        final boolean dither;
        final int backgroundColor;

        GifOptions(int maxSide, int frameDelayMs, int loopCount, boolean coverCrop, boolean dither, int backgroundColor) {
            this.maxSide = Math.max(120, Math.min(MAX_GIF_SIDE, maxSide));
            this.frameDelayMs = Math.max(40, Math.min(5000, frameDelayMs));
            this.loopCount = loopCount;
            this.coverCrop = coverCrop;
            this.dither = dither;
            this.backgroundColor = backgroundColor;
        }
    }

    static final class VideoOptions {
        final int width;
        final int height;
        final int fps;
        final int imageDurationMs;
        final boolean coverCrop;
        final boolean crossfade;
        final int backgroundColor;

        VideoOptions(int width, int height, int fps, int imageDurationMs, boolean coverCrop, boolean crossfade, int backgroundColor) {
            this.width = Mp4Encoder.alignDimension(width);
            this.height = Mp4Encoder.alignDimension(height);
            this.fps = Math.max(10, Math.min(30, fps));
            this.imageDurationMs = Math.max(300, Math.min(15000, imageDurationMs));
            this.coverCrop = coverCrop;
            this.crossfade = crossfade;
            this.backgroundColor = backgroundColor;
        }
    }

    static final class VideoToGifOptions {
        final long startMs;
        final long durationMs; // <= 0 means until end (capped by maxFrames)
        final int fps;
        final int maxSide;
        final int loopCount;
        final boolean dither;

        VideoToGifOptions(long startMs, long durationMs, int fps, int maxSide, int loopCount, boolean dither) {
            this.startMs = Math.max(0, startMs);
            this.durationMs = durationMs;
            this.fps = Math.max(2, Math.min(20, fps));
            this.maxSide = Math.max(120, Math.min(MAX_GIF_SIDE, maxSide));
            this.loopCount = loopCount;
            this.dither = dither;
        }
    }

    private MediaComposeEngine() {}

    /** Probes duration, resolution, and first-frame thumbnail of a video file or content URI. */
    static VideoInfo probeVideo(Context context, File file, Uri uri, int thumbMaxSide) throws IOException {
        MediaMetadataRetriever retriever = new MediaMetadataRetriever();
        try {
            setVideoSource(context, retriever, file, uri);
            long durationMs = parseLongSafe(retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION), 0L);
            int w = (int) parseLongSafe(retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH), 0L);
            int h = (int) parseLongSafe(retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT), 0L);
            int rot = (int) parseLongSafe(retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION), 0L);
            if (rot == 90 || rot == 270) {
                int tmp = w; w = h; h = tmp;
            }
            Bitmap thumb = extractScaledFrame(retriever, 0L, thumbMaxSide, false);
            if ((w <= 0 || h <= 0) && thumb != null) {
                w = thumb.getWidth();
                h = thumb.getHeight();
            }
            return new VideoInfo(durationMs, w, h, thumb);
        } catch (RuntimeException failure) {
            throw new IOException("无法读取视频信息：" + failure.getMessage(), failure);
        } finally {
            releaseQuietly(retriever);
        }
    }

    static Bitmap extractVideoThumbnail(File videoFile, int maxSide) {
        if (videoFile == null || !videoFile.isFile()) return null;
        MediaMetadataRetriever retriever = new MediaMetadataRetriever();
        try {
            retriever.setDataSource(videoFile.getAbsolutePath());
            return extractScaledFrame(retriever, 0L, maxSide, false);
        } catch (RuntimeException ignored) {
            return null;
        } finally {
            releaseQuietly(retriever);
        }
    }

    /** Composes an ordered list of image files into an animated GIF89a written atomically to {@code destination}. */
    static String composeImagesToGif(List<File> images, File destination, GifOptions options,
                                     ChatApiClient.CancellationHandle cancel, Progress progress) throws Exception {
        checkCancel(cancel);
        if (images == null || images.isEmpty()) throw new IOException("请至少选择 1 张图片");
        if (images.size() > MAX_GIF_FRAMES) throw new IOException("单次最多支持 " + MAX_GIF_FRAMES + " 帧");

        int[] canvasSize = resolveGifCanvasSize(images.get(0), options.maxSide);
        int canvasW = canvasSize[0];
        int canvasH = canvasSize[1];

        File temp = File.createTempFile("compose-gif-", ".part", destination.getAbsoluteFile().getParentFile());
        Bitmap frameBitmap = Bitmap.createBitmap(canvasW, canvasH, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(frameBitmap);
        Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
        int[] pixels = new int[canvasW * canvasH];

        try {
            try (FileOutputStream fos = new FileOutputStream(temp);
                 GifEncoder encoder = new GifEncoder(fos, canvasW, canvasH, options.loopCount)) {
                int total = images.size();
                for (int i = 0; i < total; i++) {
                    checkCancel(cancel);
                    report(progress, "正在编码 GIF 帧 · " + (i + 1) + "/" + total);
                    Bitmap src = decodeOrientedBitmap(images.get(i), Math.max(canvasW, canvasH) * 2);
                    if (src == null) throw new IOException("无法解码第 " + (i + 1) + " 张图片");
                    try {
                        drawFitted(canvas, src, canvasW, canvasH, options.coverCrop, options.backgroundColor, paint);
                    } finally {
                        src.recycle();
                    }
                    frameBitmap.getPixels(pixels, 0, canvasW, 0, 0, canvasW, canvasH);
                    encoder.addFrame(pixels, options.frameDelayMs, options.dither);
                }
                encoder.finish();
            }
            checkCancel(cancel);
            publishTemp(temp, destination);
            return "image/gif";
        } finally {
            frameBitmap.recycle();
            if (temp.exists()) temp.delete();
        }
    }

    /** Composes an ordered list of images into an H.264 MP4 slideshow video with optional crossfade. */
    static String composeImagesToMp4(List<File> images, File destination, VideoOptions options,
                                     ChatApiClient.CancellationHandle cancel, Progress progress) throws Exception {
        checkCancel(cancel);
        if (images == null || images.isEmpty()) throw new IOException("请至少选择 1 张图片");

        int width = options.width;
        int height = options.height;
        int fps = options.fps;
        int framesPerImage = Math.max(1, Math.round(options.imageDurationMs * fps / 1000f));
        int transitionFrames = (options.crossfade && images.size() > 1)
                ? Math.min(Math.max(1, fps / 2), Math.max(1, framesPerImage / 3))
                : 0;
        int totalFrames = images.size() * framesPerImage;
        if (totalFrames > 3600) {
            throw new IOException("视频总帧数过长，请减少图片数量或缩短每张停留时长");
        }
        int bitrate = computeBitrate(width, height, fps);

        File temp = File.createTempFile("compose-mp4-", ".part", destination.getAbsoluteFile().getParentFile());
        Bitmap currentSlide = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
        Bitmap nextSlide = transitionFrames > 0 ? Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888) : null;
        Bitmap blended = transitionFrames > 0 ? Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888) : null;
        Canvas currentCanvas = new Canvas(currentSlide);
        Canvas nextCanvas = nextSlide != null ? new Canvas(nextSlide) : null;
        Canvas blendCanvas = blended != null ? new Canvas(blended) : null;
        Paint drawPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
        Paint alphaPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);

        try {
            try (Mp4Encoder encoder = new Mp4Encoder(temp, width, height, fps, bitrate)) {
                int encW = encoder.getWidth();
                int encH = encoder.getHeight();
                if (encW != width || encH != height) {
                    throw new IOException("视频编码分辨率对齐异常");
                }
                renderImageToSlide(images.get(0), currentCanvas, width, height, options.coverCrop, options.backgroundColor, drawPaint);
                int frameIndex = 0;
                int lastPercent = -1;
                for (int i = 0; i < images.size(); i++) {
                    boolean hasNext = i + 1 < images.size();
                    int holdFrames = (hasNext && transitionFrames > 0) ? (framesPerImage - transitionFrames) : framesPerImage;
                    for (int f = 0; f < holdFrames; f++) {
                        checkCancel(cancel);
                        long ptsUs = (frameIndex * 1_000_000L) / fps;
                        encoder.encodeFrame(currentSlide, ptsUs);
                        frameIndex++;
                        int pct = Math.min(99, (frameIndex * 100) / totalFrames);
                        if (pct != lastPercent && (pct % 5 == 0 || frameIndex == 1)) {
                            lastPercent = pct;
                            report(progress, "正在合成视频 · " + pct + "%");
                        }
                    }
                    if (hasNext) {
                        if (transitionFrames > 0 && nextCanvas != null && blendCanvas != null) {
                            renderImageToSlide(images.get(i + 1), nextCanvas, width, height, options.coverCrop, options.backgroundColor, drawPaint);
                            for (int t = 1; t <= transitionFrames; t++) {
                                checkCancel(cancel);
                                int alpha = Math.max(0, Math.min(255, Math.round(255f * t / (transitionFrames + 1f))));
                                blendCanvas.drawBitmap(currentSlide, 0f, 0f, null);
                                alphaPaint.setAlpha(alpha);
                                blendCanvas.drawBitmap(nextSlide, 0f, 0f, alphaPaint);
                                long ptsUs = (frameIndex * 1_000_000L) / fps;
                                encoder.encodeFrame(blended, ptsUs);
                                frameIndex++;
                                int pct = Math.min(99, (frameIndex * 100) / totalFrames);
                                if (pct != lastPercent && pct % 5 == 0) {
                                    lastPercent = pct;
                                    report(progress, "正在合成视频 · " + pct + "%");
                                }
                            }
                            // Copy nextSlide into currentSlide for next iteration
                            currentCanvas.drawBitmap(nextSlide, 0f, 0f, null);
                        } else {
                            renderImageToSlide(images.get(i + 1), currentCanvas, width, height, options.coverCrop, options.backgroundColor, drawPaint);
                        }
                    }
                }
                report(progress, "正在封装 MP4 文件");
                encoder.finish((frameIndex * 1_000_000L) / fps);
            }
            checkCancel(cancel);
            publishTemp(temp, destination);
            return "video/mp4";
        } finally {
            currentSlide.recycle();
            if (nextSlide != null) nextSlide.recycle();
            if (blended != null) blended.recycle();
            if (temp.exists()) temp.delete();
        }
    }

    /** Extracts frames from a video (file or content URI) and encodes them into an animated GIF89a. */
    static String convertVideoToGif(Context context, File videoFile, Uri videoUri, File destination,
                                    VideoToGifOptions options, ChatApiClient.CancellationHandle cancel,
                                    Progress progress) throws Exception {
        checkCancel(cancel);
        MediaMetadataRetriever retriever = new MediaMetadataRetriever();
        File temp = null;
        try {
            temp = File.createTempFile("video-gif-", ".part", destination.getAbsoluteFile().getParentFile());
            setVideoSource(context, retriever, videoFile, videoUri);
            long totalDurationMs = parseLongSafe(retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION), 0L);
            if (totalDurationMs <= 0) {
                throw new IOException("无法读取视频时长或视频文件为空");
            }
            long startMs = Math.min(options.startMs, Math.max(0L, totalDurationMs - 100L));
            long remainingMs = Math.max(100L, totalDurationMs - startMs);
            long clipDurationMs = options.durationMs > 0 ? Math.min(options.durationMs, remainingMs) : remainingMs;

            int frameIntervalMs = Math.max(50, Math.round(1000f / options.fps));
            int estimatedFrames = Math.max(1, (int) Math.ceil(clipDurationMs / (double) frameIntervalMs));
            if (estimatedFrames > MAX_GIF_FRAMES) {
                estimatedFrames = MAX_GIF_FRAMES;
                frameIntervalMs = Math.max(50, (int) Math.round(clipDurationMs / (double) estimatedFrames));
            }

            // Probe first frame to establish exact output canvas dimensions
            Bitmap firstFrame = extractScaledFrame(retriever, startMs * 1000L, options.maxSide, true);
            if (firstFrame == null) {
                throw new IOException("无法从该视频提取画面帧");
            }
            int outW = firstFrame.getWidth();
            int outH = firstFrame.getHeight();
            int[] pixels = new int[outW * outH];
            Bitmap normalized = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888);
            Canvas normCanvas = new Canvas(normalized);
            Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);

            try (FileOutputStream fos = new FileOutputStream(temp);
                 GifEncoder encoder = new GifEncoder(fos, outW, outH, options.loopCount)) {
                try {
                    drawFitted(normCanvas, firstFrame, outW, outH, false, Color.BLACK, paint);
                    normalized.getPixels(pixels, 0, outW, 0, 0, outW, outH);
                    encoder.addFrame(pixels, frameIntervalMs, options.dither);
                } finally {
                    firstFrame.recycle();
                }
                report(progress, "正在将视频转为 GIF · 1/" + estimatedFrames);

                for (int i = 1; i < estimatedFrames; i++) {
                    checkCancel(cancel);
                    long timeMs = startMs + (long) i * frameIntervalMs;
                    if (timeMs > totalDurationMs) break;
                    Bitmap frame = extractScaledFrame(retriever, timeMs * 1000L, options.maxSide, true);
                    if (frame == null) continue;
                    try {
                        drawFitted(normCanvas, frame, outW, outH, false, Color.BLACK, paint);
                    } finally {
                        frame.recycle();
                    }
                    normalized.getPixels(pixels, 0, outW, 0, 0, outW, outH);
                    encoder.addFrame(pixels, frameIntervalMs, options.dither);
                    if (i % 2 == 0 || i == estimatedFrames - 1) {
                        report(progress, "正在将视频转为 GIF · " + (i + 1) + "/" + estimatedFrames);
                    }
                }
                encoder.finish();
            } finally {
                normalized.recycle();
            }

            checkCancel(cancel);
            publishTemp(temp, destination);
            return "image/gif";
        } catch (RuntimeException failure) {
            throw new IOException("视频转 GIF 失败：" + failure.getMessage(), failure);
        } finally {
            releaseQuietly(retriever);
            if (temp != null && temp.exists() && !temp.delete()) {
                android.util.Log.w("MediaCompose", "Could not delete temp file: " + temp.getName());
            }
        }
    }

    private static void setVideoSource(Context context, MediaMetadataRetriever retriever, File file, Uri uri) throws IOException {
        if (file != null && file.isFile()) {
            retriever.setDataSource(file.getAbsolutePath());
        } else if (uri != null && context != null) {
            retriever.setDataSource(context, uri);
        } else {
            throw new IOException("视频源文件不存在");
        }
    }

    private static Bitmap extractScaledFrame(MediaMetadataRetriever retriever, long timeUs, int maxSide, boolean precise) {
        int option = precise ? MediaMetadataRetriever.OPTION_CLOSEST : MediaMetadataRetriever.OPTION_CLOSEST_SYNC;
        Bitmap raw = null;
        if (Build.VERSION.SDK_INT >= 27 && maxSide > 0) {
            try {
                raw = retriever.getScaledFrameAtTime(timeUs, option, maxSide, maxSide);
            } catch (RuntimeException ignored) {
                raw = null;
            }
            if (raw == null && precise) {
                try {
                    raw = retriever.getScaledFrameAtTime(timeUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, maxSide, maxSide);
                } catch (RuntimeException ignored) {
                    raw = null;
                }
            }
            if (raw != null) return raw;
        }
        try {
            raw = retriever.getFrameAtTime(timeUs, option);
        } catch (RuntimeException ignored) {
            raw = null;
        }
        if (raw == null && precise) {
            try {
                raw = retriever.getFrameAtTime(timeUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC);
            } catch (RuntimeException ignored) {
                raw = null;
            }
        }
        if (raw == null) return null;
        if (maxSide <= 0 || Math.max(raw.getWidth(), raw.getHeight()) <= maxSide) return raw;
        float scale = maxSide / (float) Math.max(raw.getWidth(), raw.getHeight());
        int dstW = Math.max(2, Math.round(raw.getWidth() * scale));
        int dstH = Math.max(2, Math.round(raw.getHeight() * scale));
        Bitmap scaled = Bitmap.createScaledBitmap(raw, dstW, dstH, true);
        if (scaled != raw) raw.recycle();
        return scaled;
    }

    private static int[] resolveGifCanvasSize(File firstImage, int maxSide) throws IOException {
        BitmapFactory.Options opts = new BitmapFactory.Options();
        opts.inJustDecodeBounds = true;
        BitmapFactory.decodeFile(firstImage.getPath(), opts);
        int w = opts.outWidth;
        int h = opts.outHeight;
        if (w <= 0 || h <= 0) throw new IOException("无法识别首张图片尺寸");
        int orientation = readExifOrientation(firstImage);
        if (orientation == ExifInterface.ORIENTATION_ROTATE_90
                || orientation == ExifInterface.ORIENTATION_ROTATE_270
                || orientation == ExifInterface.ORIENTATION_TRANSPOSE
                || orientation == ExifInterface.ORIENTATION_TRANSVERSE) {
            int tmp = w; w = h; h = tmp;
        }
        int side = Math.max(w, h);
        float scale = side > maxSide ? (maxSide / (float) side) : 1f;
        int outW = Math.max(2, Math.round(w * scale));
        int outH = Math.max(2, Math.round(h * scale));
        // Even dimensions for neat scaling
        outW = (outW + 1) & ~1;
        outH = (outH + 1) & ~1;
        return new int[]{Math.min(MAX_GIF_SIDE, outW), Math.min(MAX_GIF_SIDE, outH)};
    }

    private static void renderImageToSlide(File imageFile, Canvas target, int width, int height,
                                           boolean coverCrop, int bgColor, Paint paint) throws IOException {
        Bitmap src = decodeOrientedBitmap(imageFile, Math.max(width, height) * 2);
        if (src == null) throw new IOException("无法解码图片：" + imageFile.getName());
        try {
            drawFitted(target, src, width, height, coverCrop, bgColor, paint);
        } finally {
            src.recycle();
        }
    }

    private static Bitmap decodeOrientedBitmap(File file, int maxSide) {
        BitmapFactory.Options opts = new BitmapFactory.Options();
        opts.inJustDecodeBounds = true;
        BitmapFactory.decodeFile(file.getPath(), opts);
        if (opts.outWidth <= 0 || opts.outHeight <= 0) return null;
        int side = Math.max(opts.outWidth, opts.outHeight);
        opts.inSampleSize = 1;
        while (side / opts.inSampleSize > maxSide && maxSide > 0) opts.inSampleSize *= 2;
        opts.inJustDecodeBounds = false;
        opts.inPreferredConfig = Bitmap.Config.ARGB_8888;
        Bitmap decoded = BitmapFactory.decodeFile(file.getPath(), opts);
        if (decoded == null) return null;
        int orientation = readExifOrientation(file);
        Matrix matrix = exifMatrix(orientation);
        if (matrix.isIdentity()) return decoded;
        Bitmap rotated = Bitmap.createBitmap(decoded, 0, 0, decoded.getWidth(), decoded.getHeight(), matrix, true);
        if (rotated != decoded) decoded.recycle();
        return rotated;
    }

    private static int readExifOrientation(File file) {
        try {
            ExifInterface exif = new ExifInterface(file.getAbsolutePath());
            return exif.getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL);
        } catch (IOException | RuntimeException ignored) {
            return ExifInterface.ORIENTATION_NORMAL;
        }
    }

    private static Matrix exifMatrix(int orientation) {
        Matrix m = new Matrix();
        switch (orientation) {
            case ExifInterface.ORIENTATION_FLIP_HORIZONTAL: m.setScale(-1, 1); break;
            case ExifInterface.ORIENTATION_ROTATE_180: m.setRotate(180); break;
            case ExifInterface.ORIENTATION_FLIP_VERTICAL: m.setRotate(180); m.postScale(-1, 1); break;
            case ExifInterface.ORIENTATION_TRANSPOSE: m.setRotate(90); m.postScale(-1, 1); break;
            case ExifInterface.ORIENTATION_ROTATE_90: m.setRotate(90); break;
            case ExifInterface.ORIENTATION_TRANSVERSE: m.setRotate(-90); m.postScale(-1, 1); break;
            case ExifInterface.ORIENTATION_ROTATE_270: m.setRotate(-90); break;
            default: break;
        }
        return m;
    }

    private static void drawFitted(Canvas canvas, Bitmap src, int dstW, int dstH,
                                   boolean coverCrop, int bgColor, Paint paint) {
        canvas.drawColor(bgColor);
        int sw = src.getWidth();
        int sh = src.getHeight();
        if (sw <= 0 || sh <= 0) return;
        if (coverCrop) {
            float scale = Math.max(dstW / (float) sw, dstH / (float) sh);
            float cropW = dstW / scale;
            float cropH = dstH / scale;
            int left = Math.max(0, Math.round((sw - cropW) * 0.5f));
            int top = Math.max(0, Math.round((sh - cropH) * 0.5f));
            int right = Math.min(sw, Math.round(left + cropW));
            int bottom = Math.min(sh, Math.round(top + cropH));
            canvas.drawBitmap(src, new Rect(left, top, right, bottom), new RectF(0, 0, dstW, dstH), paint);
        } else {
            float scale = Math.min(dstW / (float) sw, dstH / (float) sh);
            float rw = sw * scale;
            float rh = sh * scale;
            float left = (dstW - rw) * 0.5f;
            float top = (dstH - rh) * 0.5f;
            canvas.drawBitmap(src, null, new RectF(left, top, left + rw, top + rh), paint);
        }
    }

    private static int computeBitrate(int width, int height, int fps) {
        long pixelsPerSec = (long) width * height * fps;
        long target = pixelsPerSec / 6L;
        return (int) Math.max(1_500_000L, Math.min(8_000_000L, target));
    }

    private static void publishTemp(File temp, File destination) throws IOException {
        if (destination.exists() && !destination.delete()) {
            throw new IOException("无法覆盖旧的临时媒体文件");
        }
        if (!temp.renameTo(destination)) {
            throw new IOException("无法保存制作结果");
        }
    }

    private static void checkCancel(ChatApiClient.CancellationHandle cancel) throws InterruptedIOException {
        if ((cancel != null && cancel.isCancelled()) || Thread.currentThread().isInterrupted()) {
            throw new InterruptedIOException("制作已停止");
        }
    }

    private static void report(Progress progress, String detail) throws Exception {
        if (progress != null) progress.onProgress(detail);
    }

    private static long parseLongSafe(String raw, long fallback) {
        if (raw == null || raw.trim().isEmpty()) return fallback;
        try { return Long.parseLong(raw.trim()); }
        catch (NumberFormatException ignored) { return fallback; }
    }

    private static void releaseQuietly(MediaMetadataRetriever retriever) {
        try { retriever.release(); } catch (Exception ignored) {}
    }
}
