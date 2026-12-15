package com.changyu.ochat;

import android.graphics.Bitmap;
import android.media.Image;
import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaCodecList;
import android.media.MediaFormat;
import android.media.MediaMuxer;
import android.util.Range;

import java.io.Closeable;
import java.io.File;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Native Android H.264/AVC MP4 encoder using {@link MediaCodec} and {@link MediaMuxer}.
 * Negotiates candidate codecs (hardware & software) with {@code COLOR_FormatYUV420Flexible}
 * ({@link MediaCodec#getInputImage}) first, and falls back to explicit planar/semi-planar
 * {@link ByteBuffer} formats honoring negotiated stride and slice height (API 24–37).
 */
final class Mp4Encoder implements Closeable {
    private static final String MIME_AVC = MediaFormat.MIMETYPE_VIDEO_AVC;
    private static final long TIMEOUT_US = 15_000L;

    private MediaCodec codec;
    private final MediaMuxer muxer;
    private final int width;
    private final int height;
    private final int fps;
    private final int requestedBitrate;
    private final List<EncoderChoice> explicitFallbackCandidates;
    private int colorFormat;
    private int inputStride;
    private int inputSliceHeight;
    private boolean hasEncodedFrame;
    private final int[] pixelBuffer;
    private final MediaCodec.BufferInfo bufferInfo = new MediaCodec.BufferInfo();

    private int videoTrackIndex = -1;
    private boolean muxerStarted;
    private boolean muxerStopped;
    private boolean finished;
    private boolean released;

    Mp4Encoder(File outputFile, int requestedWidth, int requestedHeight, int fps, int bitrate) throws IOException {
        if (outputFile == null) throw new IOException("视频输出路径无效");
        this.width = alignDimension(requestedWidth);
        this.height = alignDimension(requestedHeight);
        this.fps = Math.max(1, Math.min(60, fps));
        this.requestedBitrate = Math.max(500_000, bitrate);
        this.pixelBuffer = new int[this.width * this.height];

        List<EncoderChoice> candidates = collectCandidates(this.width, this.height, this.fps);
        if (candidates.isEmpty()) {
            throw new IOException("当前设备缺少可用的 H.264 视频编码器");
        }
        this.explicitFallbackCandidates = new ArrayList<>();
        for (EncoderChoice c : candidates) {
            if (c.colorFormat != MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible) {
                explicitFallbackCandidates.add(c);
            }
        }

        StartedCodec started = openFirstWorkingCodec(candidates, this.width, this.height, this.fps, this.requestedBitrate);
        MediaMuxer createdMuxer = null;
        try {
            createdMuxer = new MediaMuxer(outputFile.getAbsolutePath(), MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);
            this.codec = started.codec;
            this.colorFormat = started.choice.colorFormat;
            refreshInputLayout();
            this.muxer = createdMuxer;
        } catch (Exception failure) {
            releaseCodecQuietly(started.codec);
            if (createdMuxer != null) {
                try { createdMuxer.release(); } catch (Exception ignored) {}
            }
            if (failure instanceof IOException) throw (IOException) failure;
            throw new IOException("初始化视频封装器失败：" + failure.getMessage(), failure);
        }
    }

    int getWidth() { return width; }
    int getHeight() { return height; }

    static int alignDimension(int value) {
        int clamped = Math.max(64, Math.min(1920, value));
        int aligned = (clamped / 16) * 16;
        return Math.max(64, aligned);
    }

    /** Encodes one frame whose dimensions must match {@link #getWidth()} x {@link #getHeight()}. */
    void encodeFrame(Bitmap bitmap, long presentationTimeUs) throws IOException {
        if (finished || released) throw new IOException("视频编码器已结束");
        if (bitmap == null || bitmap.getWidth() != width || bitmap.getHeight() != height) {
            throw new IOException("视频帧尺寸不匹配");
        }
        bitmap.getPixels(pixelBuffer, 0, width, 0, 0, width, height);

        int inputIndex = dequeueInputBufferWithDrain();
        if (inputIndex < 0) {
            throw new IOException("视频编码器输入缓冲超时");
        }

        int writtenBytes;
        if (colorFormat == MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible) {
            Image inputImage = null;
            try {
                inputImage = codec.getInputImage(inputIndex);
            } catch (Exception ignored) {
                inputImage = null;
            }
            if (inputImage != null) {
                try {
                    writtenBytes = fillImageYuv420(inputImage, pixelBuffer, width, height);
                } finally {
                    inputImage.close();
                }
            } else if (!hasEncodedFrame && !explicitFallbackCandidates.isEmpty()) {
                // Flexible codec did not provide Image planes; switch cleanly to an explicit YUV layout before any frame is queued.
                switchToExplicitCandidate();
                inputIndex = dequeueInputBufferWithDrain();
                if (inputIndex < 0) {
                    throw new IOException("切换显式 YUV 编码器后输入缓冲超时");
                }
                writtenBytes = fillExplicitInputBuffer(inputIndex);
            } else {
                throw new IOException("当前设备编码器不支持 Flexible YUV Image 输入，且无可用显式 YUV 回退");
            }
        } else {
            writtenBytes = fillExplicitInputBuffer(inputIndex);
        }

        codec.queueInputBuffer(inputIndex, 0, writtenBytes, presentationTimeUs, 0);
        hasEncodedFrame = true;
        drainOutput(false);
    }

    void finish(long endPresentationTimeUs) throws IOException {
        if (finished || released) return;
        finished = true;
        int inputIndex = dequeueInputBufferWithDrain();
        if (inputIndex < 0) {
            throw new IOException("视频编码器提交结束信号超时");
        }
        codec.queueInputBuffer(inputIndex, 0, 0, endPresentationTimeUs, MediaCodec.BUFFER_FLAG_END_OF_STREAM);
        drainOutput(true);
        if (!muxerStarted) {
            throw new IOException("视频编码未产生有效数据");
        }
        try {
            muxer.stop();
            muxerStopped = true;
        } catch (RuntimeException failure) {
            throw new IOException("封装 MP4 文件失败：" + failure.getMessage(), failure);
        }
    }

    @Override
    public void close() {
        if (released) return;
        released = true;
        releaseCodecQuietly(codec);
        if (muxerStarted && !muxerStopped) {
            try { muxer.stop(); } catch (Exception ignored) {}
            muxerStopped = true;
        }
        try { muxer.release(); } catch (Exception ignored) {}
    }

    private void switchToExplicitCandidate() throws IOException {
        releaseCodecQuietly(codec);
        StartedCodec started = openFirstWorkingCodec(explicitFallbackCandidates, width, height, fps, requestedBitrate);
        this.codec = started.codec;
        this.colorFormat = started.choice.colorFormat;
        refreshInputLayout();
    }

    private void refreshInputLayout() {
        inputStride = width;
        inputSliceHeight = height;
        try {
            MediaFormat inputFormat = codec.getInputFormat();
            if (inputFormat.containsKey(MediaFormat.KEY_STRIDE)) {
                int s = inputFormat.getInteger(MediaFormat.KEY_STRIDE);
                if (s >= width) inputStride = s;
            }
            if (inputFormat.containsKey(MediaFormat.KEY_SLICE_HEIGHT)) {
                int sh = inputFormat.getInteger(MediaFormat.KEY_SLICE_HEIGHT);
                if (sh >= height) inputSliceHeight = sh;
            }
        } catch (Exception ignored) {
        }
    }

    private int fillExplicitInputBuffer(int inputIndex) throws IOException {
        ByteBuffer buffer = codec.getInputBuffer(inputIndex);
        if (buffer == null) throw new IOException("无法获取视频编码器输入缓冲区");
        buffer.clear();
        boolean semiPlanar = colorFormat == MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420SemiPlanar;
        return fillByteBufferYuv420(buffer, pixelBuffer, width, height, inputStride, inputSliceHeight, semiPlanar);
    }

    private int dequeueInputBufferWithDrain() throws IOException {
        for (int attempt = 0; attempt < 200; attempt++) {
            int index = codec.dequeueInputBuffer(TIMEOUT_US);
            if (index >= 0) return index;
            drainOutput(false);
        }
        return -1;
    }

    private void drainOutput(boolean endOfStream) throws IOException {
        int emptyTries = 0;
        while (true) {
            int outputIndex = codec.dequeueOutputBuffer(bufferInfo, TIMEOUT_US);
            if (outputIndex == MediaCodec.INFO_TRY_AGAIN_LATER) {
                if (!endOfStream) break;
                if (++emptyTries > 200) throw new IOException("等待视频编码收尾超时");
            } else if (outputIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                if (muxerStarted) throw new IOException("视频输出格式发生意外变更");
                MediaFormat outputFormat = codec.getOutputFormat();
                videoTrackIndex = muxer.addTrack(outputFormat);
                muxer.start();
                muxerStarted = true;
            } else if (outputIndex >= 0) {
                emptyTries = 0;
                ByteBuffer encodedData = codec.getOutputBuffer(outputIndex);
                if (encodedData != null && bufferInfo.size > 0
                        && (bufferInfo.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0) {
                    if (!muxerStarted) {
                        MediaFormat outputFormat = codec.getOutputFormat();
                        videoTrackIndex = muxer.addTrack(outputFormat);
                        muxer.start();
                        muxerStarted = true;
                    }
                    encodedData.position(bufferInfo.offset);
                    encodedData.limit(bufferInfo.offset + bufferInfo.size);
                    muxer.writeSampleData(videoTrackIndex, encodedData, bufferInfo);
                }
                codec.releaseOutputBuffer(outputIndex, false);
                if ((bufferInfo.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                    break;
                }
            }
        }
    }

    private static int fillImageYuv420(Image image, int[] argb, int width, int height) {
        Image.Plane[] planes = image.getPlanes();
        ByteBuffer yBuf = planes[0].getBuffer();
        ByteBuffer uBuf = planes[1].getBuffer();
        ByteBuffer vBuf = planes[2].getBuffer();
        int yRowStride = planes[0].getRowStride();
        int yPixelStride = planes[0].getPixelStride();
        int uRowStride = planes[1].getRowStride();
        int uPixelStride = planes[1].getPixelStride();
        int vRowStride = planes[2].getRowStride();
        int vPixelStride = planes[2].getPixelStride();

        for (int y = 0; y < height; y++) {
            int argbRow = y * width;
            int yRow = y * yRowStride;
            int uvRow = y >> 1;
            for (int x = 0; x < width; x++) {
                int c = argb[argbRow + x];
                int r = (c >>> 16) & 0xFF;
                int g = (c >>> 8) & 0xFF;
                int b = c & 0xFF;
                int yVal = ((66 * r + 129 * g + 25 * b + 128) >> 8) + 16;
                yBuf.put(yRow + x * yPixelStride, (byte) clamp8(yVal));

                if ((y & 1) == 0 && (x & 1) == 0) {
                    int uVal = ((-38 * r - 74 * g + 112 * b + 128) >> 8) + 128;
                    int vVal = ((112 * r - 94 * g - 18 * b + 128) >> 8) + 128;
                    int uvX = x >> 1;
                    uBuf.put(uvRow * uRowStride + uvX * uPixelStride, (byte) clamp8(uVal));
                    vBuf.put(uvRow * vRowStride + uvX * vPixelStride, (byte) clamp8(vVal));
                }
            }
        }
        return width * height * 3 / 2;
    }

    private static int fillByteBufferYuv420(ByteBuffer buffer, int[] argb, int width, int height,
                                            int stride, int sliceHeight, boolean semiPlanar) throws IOException {
        int effStride = Math.max(width, stride);
        int effSlice = Math.max(height, sliceHeight);
        int yPlaneSize = effStride * effSlice;
        int uvHeight = (height + 1) / 2;
        int uvPlaneHeight = (effSlice + 1) / 2;
        int uvStride = semiPlanar ? effStride : (effStride + 1) / 2;
        int requiredBytes = semiPlanar
                ? yPlaneSize + uvStride * uvHeight
                : yPlaneSize + uvStride * uvPlaneHeight + uvStride * uvHeight;
        if (buffer.capacity() < requiredBytes) {
            // Retry with tightly packed dimensions if negotiated stride exceeds buffer capacity.
            effStride = width;
            effSlice = height;
            yPlaneSize = effStride * effSlice;
            uvPlaneHeight = (effSlice + 1) / 2;
            uvStride = semiPlanar ? effStride : (effStride + 1) / 2;
            requiredBytes = semiPlanar
                    ? yPlaneSize + uvStride * uvHeight
                    : yPlaneSize + uvStride * uvPlaneHeight + uvStride * uvHeight;
            if (buffer.capacity() < requiredBytes) {
                throw new IOException("视频编码器输入缓冲区容量不足");
            }
        }

        int uBase = yPlaneSize;
        int vBase = yPlaneSize + uvStride * uvPlaneHeight;
        for (int y = 0; y < height; y++) {
            int argbRow = y * width;
            int yRow = y * effStride;
            int uvRow = y >> 1;
            for (int x = 0; x < width; x++) {
                int c = argb[argbRow + x];
                int r = (c >>> 16) & 0xFF;
                int g = (c >>> 8) & 0xFF;
                int b = c & 0xFF;
                int yVal = ((66 * r + 129 * g + 25 * b + 128) >> 8) + 16;
                buffer.put(yRow + x, (byte) clamp8(yVal));
                if ((y & 1) == 0 && (x & 1) == 0) {
                    int uVal = ((-38 * r - 74 * g + 112 * b + 128) >> 8) + 128;
                    int vVal = ((112 * r - 94 * g - 18 * b + 128) >> 8) + 128;
                    int uvX = x >> 1;
                    if (semiPlanar) {
                        int pos = uBase + uvRow * uvStride + uvX * 2;
                        buffer.put(pos, (byte) clamp8(uVal));
                        buffer.put(pos + 1, (byte) clamp8(vVal));
                    } else {
                        buffer.put(uBase + uvRow * uvStride + uvX, (byte) clamp8(uVal));
                        buffer.put(vBase + uvRow * uvStride + uvX, (byte) clamp8(vVal));
                    }
                }
            }
        }
        return requiredBytes;
    }

    private static int clamp8(int v) {
        return v < 0 ? 0 : (v > 255 ? 255 : v);
    }

    private static void releaseCodecQuietly(MediaCodec target) {
        if (target == null) return;
        try { target.stop(); } catch (Exception ignored) {}
        try { target.release(); } catch (Exception ignored) {}
    }

    private static final class EncoderChoice {
        final String codecName;
        final int colorFormat;
        final Range<Integer> bitrateRange;

        EncoderChoice(String codecName, int colorFormat, Range<Integer> bitrateRange) {
            this.codecName = codecName;
            this.colorFormat = colorFormat;
            this.bitrateRange = bitrateRange;
        }
    }

    private static final class StartedCodec {
        final MediaCodec codec;
        final EncoderChoice choice;

        StartedCodec(MediaCodec codec, EncoderChoice choice) {
            this.codec = codec;
            this.choice = choice;
        }
    }

    private static StartedCodec openFirstWorkingCodec(List<EncoderChoice> candidates,
                                                      int width, int height, int fps, int requestedBitrate) throws IOException {
        Exception lastError = null;
        for (EncoderChoice choice : candidates) {
            MediaCodec created = null;
            try {
                int bitrate = requestedBitrate;
                if (choice.bitrateRange != null) {
                    bitrate = choice.bitrateRange.clamp(bitrate);
                }
                created = MediaCodec.createByCodecName(choice.codecName);
                MediaFormat format = MediaFormat.createVideoFormat(MIME_AVC, width, height);
                format.setInteger(MediaFormat.KEY_COLOR_FORMAT, choice.colorFormat);
                format.setInteger(MediaFormat.KEY_BIT_RATE, bitrate);
                format.setInteger(MediaFormat.KEY_FRAME_RATE, fps);
                format.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 2);
                created.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
                created.start();
                return new StartedCodec(created, choice);
            } catch (Exception failure) {
                lastError = failure;
                releaseCodecQuietly(created);
            }
        }
        throw new IOException("初始化视频编码器失败：" + (lastError == null ? "无可用编码器" : lastError.getMessage()), lastError);
    }

    private static List<EncoderChoice> collectCandidates(int width, int height, int fps) {
        List<EncoderChoice> strict = collectCandidatesInternal(width, height, fps, true);
        if (!strict.isEmpty()) return strict;
        return collectCandidatesInternal(width, height, fps, false);
    }

    private static List<EncoderChoice> collectCandidatesInternal(int width, int height, int fps, boolean checkRate) {
        List<EncoderChoice> hwFlex = new ArrayList<>();
        List<EncoderChoice> swFlex = new ArrayList<>();
        List<EncoderChoice> hwExplicit = new ArrayList<>();
        List<EncoderChoice> swExplicit = new ArrayList<>();

        MediaCodecList list = new MediaCodecList(MediaCodecList.REGULAR_CODECS);
        for (MediaCodecInfo info : list.getCodecInfos()) {
            if (!info.isEncoder()) continue;
            boolean supportsAvc = false;
            for (String t : info.getSupportedTypes()) {
                if (MIME_AVC.equalsIgnoreCase(t)) {
                    supportsAvc = true;
                    break;
                }
            }
            if (!supportsAvc) continue;
            try {
                MediaCodecInfo.CodecCapabilities caps = info.getCapabilitiesForType(MIME_AVC);
                MediaCodecInfo.VideoCapabilities vcaps = caps.getVideoCapabilities();
                if (vcaps != null) {
                    if (checkRate) {
                        if (!vcaps.areSizeAndRateSupported(width, height, fps)) continue;
                    } else if (!vcaps.isSizeSupported(width, height)) {
                        continue;
                    }
                }
                Range<Integer> bitrateRange = vcaps == null ? null : vcaps.getBitrateRange();
                boolean sw = isSoftwareCodec(info.getName());
                boolean hasFlex = false, hasSemi = false, hasPlanar = false;
                if (caps.colorFormats != null) {
                    for (int f : caps.colorFormats) {
                        if (f == MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible) hasFlex = true;
                        else if (f == MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420SemiPlanar) hasSemi = true;
                        else if (f == MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Planar) hasPlanar = true;
                    }
                }
                if (hasFlex) {
                    (sw ? swFlex : hwFlex).add(new EncoderChoice(
                            info.getName(), MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible, bitrateRange));
                }
                if (hasSemi) {
                    (sw ? swExplicit : hwExplicit).add(new EncoderChoice(
                            info.getName(), MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420SemiPlanar, bitrateRange));
                }
                if (hasPlanar) {
                    (sw ? swExplicit : hwExplicit).add(new EncoderChoice(
                            info.getName(), MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Planar, bitrateRange));
                }
            } catch (Exception ignored) {
            }
        }
        List<EncoderChoice> ordered = new ArrayList<>();
        ordered.addAll(hwFlex);
        ordered.addAll(swFlex);
        ordered.addAll(hwExplicit);
        ordered.addAll(swExplicit);
        return ordered;
    }

    private static boolean isSoftwareCodec(String name) {
        String lower = name == null ? "" : name.toLowerCase(Locale.ROOT);
        return lower.startsWith("omx.google.") || lower.startsWith("c2.android.");
    }
}
