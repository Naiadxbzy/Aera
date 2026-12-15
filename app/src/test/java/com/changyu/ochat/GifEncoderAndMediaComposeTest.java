package com.changyu.ochat;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.*;

public class GifEncoderAndMediaComposeTest {
    @Rule public TemporaryFolder files = new TemporaryFolder();

    private static final byte[] PNG_1X1 = Base64.getDecoder().decode(
            "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAOxPo9sAAAAASUVORK5CYII=");
    private static final byte[] MP4_STUB = {0, 0, 0, 24, 102, 116, 121, 112, 105, 115, 111, 109};

    @Test
    public void gifEncoderProducesValidMultiFrameGifWithDecodableLzw() throws Exception {
        int w = 96, h = 72;
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (GifEncoder encoder = new GifEncoder(out, w, h, 0)) {
            encoder.addFrame(gradientFrame(w, h, 0), 120, true);
            encoder.addFrame(gradientFrame(w, h, 85), 120, false);
            encoder.addFrame(solidFrame(w, h, 0xFF3366CC), 150, false);
            encoder.finish();
        }
        byte[] bytes = out.toByteArray();
        assertTrue("GIF output should be non-trivial", bytes.length > 100);
        assertEquals("GIF89a", new String(bytes, 0, 6, StandardCharsets.US_ASCII));
        assertEquals((byte) 0x3B, bytes[bytes.length - 1]);
        assertTrue("Infinite loop should write NETSCAPE2.0 block",
                containsBytes(bytes, "NETSCAPE2.0".getBytes(StandardCharsets.US_ASCII)));

        DecodedGif decoded = decodeGif89a(bytes);
        assertEquals(w, decoded.width);
        assertEquals(h, decoded.height);
        assertEquals(3, decoded.frames.size());
        assertEquals(12, decoded.delaysCs.get(0).intValue());
        assertEquals(12, decoded.delaysCs.get(1).intValue());
        assertEquals(15, decoded.delaysCs.get(2).intValue());

        // Third frame was solid #3366CC; verify center pixel decoded from LCT + LZW matches within 5-bit quantization tolerance.
        int[] frame3 = decoded.frames.get(2);
        assertEquals(w * h, frame3.length);
        int rgb = frame3[(h / 2) * w + (w / 2)];
        assertTrue(Math.abs(((rgb >> 16) & 0xFF) - 0x33) <= 4);
        assertTrue(Math.abs(((rgb >> 8) & 0xFF) - 0x66) <= 4);
        assertTrue(Math.abs((rgb & 0xFF) - 0xCC) <= 4);
    }

    @Test
    public void gifEncoderHandlesLzwTableResetAndNoLoopOption() throws Exception {
        // High-entropy noise frame triggers LZW 12-bit table resets (>4096 codes).
        int w = 160, h = 120;
        int[] noisy = new int[w * h];
        int seed = 0x1234567;
        for (int i = 0; i < noisy.length; i++) {
            seed = seed * 1664525 + 1013904223;
            noisy[i] = 0xFF000000 | (seed & 0x00FFFFFF);
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (GifEncoder encoder = new GifEncoder(out, w, h, -1)) {
            encoder.addFrame(noisy, 80, true);
            encoder.finish();
        }
        byte[] bytes = out.toByteArray();
        assertEquals("GIF89a", new String(bytes, 0, 6, StandardCharsets.US_ASCII));
        assertFalse("loopCount < 0 should omit NETSCAPE2.0 block",
                containsBytes(bytes, "NETSCAPE2.0".getBytes(StandardCharsets.US_ASCII)));

        DecodedGif decoded = decodeGif89a(bytes);
        assertEquals(1, decoded.frames.size());
        assertEquals(w * h, decoded.frames.get(0).length);
    }

    @Test
    public void gifEncoderCompensatesFractionalCentisecondDelay() throws Exception {
        int w = 16, h = 16;
        int[] frame = solidFrame(w, h, 0xFFFF0000);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (GifEncoder encoder = new GifEncoder(out, w, h, 0)) {
            // 3 * 33ms = 99ms -> delays should accumulate to 10 centiseconds (e.g., 3, 3, 4).
            encoder.addFrame(frame, 33, false);
            encoder.addFrame(frame, 33, false);
            encoder.addFrame(frame, 33, false);
            encoder.finish();
        }
        DecodedGif decoded = decodeGif89a(out.toByteArray());
        assertEquals(3, decoded.delaysCs.size());
        int sum = 0;
        for (int cs : decoded.delaysCs) sum += cs;
        assertEquals(10, sum);
    }

    @Test
    public void imageToolConfigSupportsVideoAndGifModesWithJsonRoundTrip() throws Exception {
        ImageToolConfig video = new ImageToolConfig(
                ImageToolConfig.MODE_AI, "g1", "Gemini", ChatApiClient.GEMINI,
                "gemini-omni-1.2-flash", "1280x720", ImageToolConfig.MEDIA_VIDEO, 8);
        assertTrue(video.isVideo());
        assertFalse(video.isGif());
        assertTrue(video.usesVideoEndpoint());
        assertEquals("16:9", video.size);
        assertEquals(8, video.seconds);
        assertEquals("生成视频", video.actionLabel());

        ImageToolConfig restoredVideo = ImageToolConfig.fromJson(video.toJson());
        assertNotNull(restoredVideo);
        assertEquals(ImageToolConfig.MEDIA_VIDEO, restoredVideo.mediaType);
        assertEquals(8, restoredVideo.seconds);
        assertEquals("16:9", restoredVideo.size);

        ImageToolConfig gif = new ImageToolConfig(
                ImageToolConfig.MODE_DIRECT, "o1", "Relay", ChatApiClient.CHAT_COMPLETIONS,
                "veo-compat", "9:16", ImageToolConfig.MEDIA_GIF, 4);
        assertTrue(gif.isGif());
        assertFalse(gif.isVideo());
        assertTrue(gif.usesVideoEndpoint());
        assertEquals("720x1280", gif.size);
        assertEquals(4, gif.seconds);
        assertEquals("制作 GIF", gif.actionLabel());

        ImageToolConfig restoredGif = ImageToolConfig.fromJson(gif.toJson());
        assertNotNull(restoredGif);
        assertEquals(ImageToolConfig.MEDIA_GIF, restoredGif.mediaType);
        assertEquals(4, restoredGif.seconds);
        assertEquals("720x1280", restoredGif.size);
    }

    @Test
    public void imageToolPromptAndMarkdownDistinguishVideoAndGif() throws Exception {
        JSONArray base = new JSONArray().put(new JSONObject().put("role", "user").put("content", "做一段猫咪挥手循环动画"));
        JSONArray videoHistory = ImageToolPrompt.prepareHistory(base, "gemini-omni-1.2-flash", "16:9", 0, ImageToolConfig.MEDIA_VIDEO);
        assertTrue(videoHistory.getJSONObject(0).getString("content").contains("视频生成模型"));

        JSONArray gifHistory = ImageToolPrompt.prepareHistory(base, "gemini-omni-1.2-flash", "16:9", 0, ImageToolConfig.MEDIA_GIF);
        assertTrue(gifHistory.getJSONObject(0).getString("content").contains("GIF"));

        JSONArray records = new JSONArray()
                .put(new JSONObject().put("jobId", "00000000-0000-0000-0000-000000000010")
                        .put("mime", "video/mp4").put("mediaType", ImageToolConfig.MEDIA_VIDEO)
                        .put("model", "gemini-omni-1.2-flash").put("mode", ImageToolConfig.MODE_AI)
                        .put("prompt", "Ocean waves rolling under moonlight"))
                .put(new JSONObject().put("jobId", "00000000-0000-0000-0000-000000000011")
                        .put("mime", "image/gif").put("mediaType", ImageToolConfig.MEDIA_GIF)
                        .put("model", "gemini-omni-1.2-flash").put("mode", ImageToolConfig.MODE_DIRECT)
                        .put("prompt", "Cute cat waving paw loop"));

        String note = ImageToolPrompt.historyContextNote(records);
        assertTrue(note.contains("[已生成视频"));
        assertTrue(note.contains("[已生成 GIF"));

        JSONObject session = new JSONObject()
                .put("id", "s2")
                .put("title", "视频与 GIF 测试")
                .put("activeBranchId", "")
                .put("messages", new JSONArray()
                        .put(new JSONObject().put("id", "u1").put("user", true).put("text", "生成视频和 GIF"))
                        .put(new JSONObject().put("id", "a1").put("user", false).put("text", "已完成。")
                                .put("modelName", "gemini-2.5-pro").put("generatedImages", records)));
        StringWriter writer = new StringWriter();
        ConversationMarkdown.write(writer, session, "", "");
        String md = writer.toString();
        assertTrue(md.contains("**生成媒体**"));
        assertTrue(md.contains("[视频]"));
        assertTrue(md.contains("[GIF]"));
    }

    @Test
    public void openAiCompatibleVideoAcceptsSingleInputReferenceAndRejectsMultiple() throws Exception {
        byte[] refPng = new byte[PNG_1X1.length + 8];
        System.arraycopy(PNG_1X1, 0, refPng, 0, PNG_1X1.length);
        System.arraycopy("VID_REF1".getBytes(StandardCharsets.US_ASCII), 0, refPng, PNG_1X1.length, 8);
        File refFile = new File(files.getRoot(), "vid_ref.png");
        Files.write(refFile.toPath(), refPng);

        try (MediaFixtureServer api = new MediaFixtureServer()) {
            AtomicReference<byte[]> rawBody = new AtomicReference<>();
            api.createContext("/v1/videos", e -> {
                rawBody.set(e.body);
                e.respond(200, new JSONObject().put("id", "vid_ref_job").put("status", "completed")
                        .toString().getBytes(StandardCharsets.UTF_8));
            });
            api.createContext("/v1/videos/vid_ref_job/content", e -> e.respond(200, MP4_STUB));

            JSONObject provider = new JSONObject()
                    .put("api", api.base() + "/v1/chat/completions")
                    .put("apiKey", "fixture-secret");
            File out = new File(files.getRoot(), "vid_out.mp4");
            MediaGenerationClient.ReferenceImage ref = new MediaGenerationClient.ReferenceImage(refFile, "image/png", "first.png");

            String mime = MediaGenerationClient.generate(provider, "compat-video", "镜头缓慢拉近", true,
                    "1280x720", 4, "", out, Collections.singletonList(ref),
                    new ChatApiClient.CancellationHandle(), (id, status) -> {});
            assertEquals("video/mp4", mime);
            assertArrayEquals(MP4_STUB, Files.readAllBytes(out.toPath()));
            String text = new String(rawBody.get(), StandardCharsets.UTF_8);
            assertTrue(text.contains("name=\"input_reference\"; filename=\"first.png\""));
            assertTrue(text.contains("Content-Type: image/png"));
            assertTrue("Video input_reference bytes must be lossless", containsBytes(rawBody.get(), refPng));

            // >1 reference images must fail fast without submitting a broken request.
            File out2 = new File(files.getRoot(), "vid_out2.mp4");
            try {
                MediaGenerationClient.generate(provider, "compat-video", "两张图", true,
                        "1280x720", 4, "", out2, Arrays.asList(ref, ref),
                        new ChatApiClient.CancellationHandle(), (id, status) -> {});
                fail("Should reject more than 1 reference image for OpenAI-compatible video");
            } catch (IOException expected) {
                assertNotNull(expected.getMessage());
                assertTrue(expected.getMessage().contains("1 张参考图"));
            }
        }
    }

    @Test
    public void detectsGifMagicBytesAccurately() throws Exception {
        File gif89 = new File(files.getRoot(), "anim.bin");
        Files.write(gif89.toPath(), new byte[]{'G', 'I', 'F', '8', '9', 'a', 1, 0});
        assertTrue(MediaPreview.isGifFile(gif89));

        File gif87 = new File(files.getRoot(), "old.bin");
        Files.write(gif87.toPath(), new byte[]{'G', 'I', 'F', '8', '7', 'a', 1, 0});
        assertTrue(MediaPreview.isGifFile(gif87));

        File png = new File(files.getRoot(), "still.bin");
        Files.write(png.toPath(), PNG_1X1);
        assertFalse(MediaPreview.isGifFile(png));
    }

    @Test
    public void gifEncoderEofBitWidthHandlesExactDictionaryBoundary() throws Exception {
        // Sweep pixel counts around 255..262 distinct consecutive transitions so freeEntry hits 512 on the final pixel.
        for (int len = 250; len <= 265; len++) {
            int[] pixels = new int[len];
            for (int i = 0; i < len; i++) {
                // Distinct 5-bit RGB triples so each transition adds a fresh dictionary entry.
                int r = ((i * 37) & 0x1F) << 3;
                int g = ((i * 17 + 7) & 0x1F) << 3;
                int b = ((i * 53 + 13) & 0x1F) << 3;
                pixels[i] = 0xFF000000 | (r << 16) | (g << 8) | b;
            }
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            try (GifEncoder encoder = new GifEncoder(out, len, 1, 0)) {
                encoder.addFrame(pixels, 100, false);
                encoder.finish();
            }
            DecodedGif decoded = decodeGif89a(out.toByteArray());
            assertEquals(1, decoded.frames.size());
            assertEquals("Length " + len + " failed exact LZW EOF boundary decode", len, decoded.frames.get(0).length);
        }
    }

    @Test
    public void readsNetscapeLoopCountFromEncodedGif() throws Exception {
        int[] frame = solidFrame(8, 8, 0xFF00AAFF);
        File infinite = new File(files.getRoot(), "loop_inf.gif");
        try (java.io.FileOutputStream fos = new java.io.FileOutputStream(infinite);
             GifEncoder enc = new GifEncoder(fos, 8, 8, 0)) {
            enc.addFrame(frame, 100, false);
            enc.finish();
        }
        assertEquals(0, GifDrawableView.readGifLoopCount(infinite));

        File once = new File(files.getRoot(), "loop_once.gif");
        try (java.io.FileOutputStream fos = new java.io.FileOutputStream(once);
             GifEncoder enc = new GifEncoder(fos, 8, 8, -1)) {
            enc.addFrame(frame, 100, false);
            enc.finish();
        }
        assertEquals(-1, GifDrawableView.readGifLoopCount(once));

        File three = new File(files.getRoot(), "loop_three.gif");
        try (java.io.FileOutputStream fos = new java.io.FileOutputStream(three);
             GifEncoder enc = new GifEncoder(fos, 8, 8, 3)) {
            enc.addFrame(frame, 100, false);
            enc.finish();
        }
        assertEquals(3, GifDrawableView.readGifLoopCount(three));
    }

    // ---- Strict GIF89a + LZW binary decoder for JVM verification ----

    private static final class DecodedGif {
        final int width;
        final int height;
        final List<int[]> frames = new ArrayList<>();
        final List<Integer> delaysCs = new ArrayList<>();

        DecodedGif(int width, int height) {
            this.width = width;
            this.height = height;
        }
    }

    private static DecodedGif decodeGif89a(byte[] data) {
        assertEquals("GIF89a", new String(data, 0, 6, StandardCharsets.US_ASCII));
        int pos = 6;
        int screenW = u16(data, pos); pos += 2;
        int screenH = u16(data, pos); pos += 2;
        int packed = data[pos++] & 0xFF;
        pos += 2; // bg + aspect
        int[] gct = null;
        if ((packed & 0x80) != 0) {
            int gctSize = 1 << ((packed & 0x07) + 1);
            gct = readColorTable(data, pos, gctSize);
            pos += gctSize * 3;
        }

        DecodedGif gif = new DecodedGif(screenW, screenH);
        int pendingDelay = -1;
        while (pos < data.length) {
            int block = data[pos++] & 0xFF;
            if (block == 0x3B) {
                assertEquals("Trailer must be the final byte", data.length, pos);
                return gif;
            } else if (block == 0x21) {
                int label = data[pos++] & 0xFF;
                if (label == 0xF9) {
                    int size = data[pos++] & 0xFF;
                    assertEquals(4, size);
                    pos++; // packed
                    pendingDelay = u16(data, pos); pos += 2;
                    pos++; // transparent index
                    assertEquals(0, data[pos++] & 0xFF);
                } else {
                    while (true) {
                        int sub = data[pos++] & 0xFF;
                        if (sub == 0) break;
                        pos += sub;
                    }
                }
            } else if (block == 0x2C) {
                int left = u16(data, pos); pos += 2;
                int top = u16(data, pos); pos += 2;
                int imgW = u16(data, pos); pos += 2;
                int imgH = u16(data, pos); pos += 2;
                assertEquals(0, left);
                assertEquals(0, top);
                assertEquals(screenW, imgW);
                assertEquals(screenH, imgH);
                int imgPacked = data[pos++] & 0xFF;
                int[] ct = gct;
                if ((imgPacked & 0x80) != 0) {
                    int lctSize = 1 << ((imgPacked & 0x07) + 1);
                    ct = readColorTable(data, pos, lctSize);
                    pos += lctSize * 3;
                }
                assertNotNull("Color table must be present", ct);
                int minCodeSize = data[pos++] & 0xFF;
                ByteArrayOutputStream lzwBytes = new ByteArrayOutputStream();
                while (true) {
                    int sub = data[pos++] & 0xFF;
                    if (sub == 0) break;
                    lzwBytes.write(data, pos, sub);
                    pos += sub;
                }
                byte[] indices = decodeLzw(lzwBytes.toByteArray(), minCodeSize, imgW * imgH);
                int[] rgbPixels = new int[indices.length];
                for (int i = 0; i < indices.length; i++) {
                    rgbPixels[i] = ct[indices[i] & 0xFF];
                }
                gif.frames.add(rgbPixels);
                gif.delaysCs.add(pendingDelay);
                pendingDelay = -1;
            } else {
                fail("Unexpected GIF block introducer: 0x" + Integer.toHexString(block));
            }
        }
        fail("Missing GIF trailer 0x3B");
        return gif;
    }

    private static int[] readColorTable(byte[] data, int offset, int count) {
        int[] table = new int[count];
        for (int i = 0; i < count; i++) {
            int r = data[offset + i * 3] & 0xFF;
            int g = data[offset + i * 3 + 1] & 0xFF;
            int b = data[offset + i * 3 + 2] & 0xFF;
            table[i] = 0xFF000000 | (r << 16) | (g << 8) | b;
        }
        return table;
    }

    private static byte[] decodeLzw(byte[] compressed, int minCodeSize, int expectedPixels) {
        int clearCode = 1 << minCodeSize;
        int eoiCode = clearCode + 1;
        int codeSize = minCodeSize + 1;
        int nextCode = eoiCode + 1;

        int[] prefix = new int[4096];
        byte[] suffix = new byte[4096];
        byte[] stack = new byte[4096];
        for (int i = 0; i < clearCode; i++) {
            prefix[i] = -1;
            suffix[i] = (byte) i;
        }

        byte[] output = new byte[expectedPixels];
        int outPos = 0;
        int bitBuf = 0;
        int bitCount = 0;
        int bytePos = 0;
        int prevCode = -1;
        byte firstChar = 0;

        while (true) {
            while (bitCount < codeSize) {
                assertTrue("Unexpected end of LZW stream", bytePos < compressed.length);
                bitBuf |= (compressed[bytePos++] & 0xFF) << bitCount;
                bitCount += 8;
            }
            int code = bitBuf & ((1 << codeSize) - 1);
            bitBuf >>>= codeSize;
            bitCount -= codeSize;

            if (code == clearCode) {
                codeSize = minCodeSize + 1;
                nextCode = eoiCode + 1;
                prevCode = -1;
                continue;
            }
            if (code == eoiCode) {
                break;
            }
            if (prevCode == -1) {
                assertTrue("Initial code must be literal", code < clearCode);
                output[outPos++] = suffix[code];
                prevCode = code;
                firstChar = suffix[code];
                continue;
            }

            int inCode = code;
            int top = 0;
            if (code == nextCode) {
                stack[top++] = firstChar;
                code = prevCode;
            } else {
                assertTrue("Invalid LZW code: " + code + " >= " + nextCode, code < nextCode);
            }
            while (code >= clearCode) {
                stack[top++] = suffix[code];
                code = prefix[code];
            }
            firstChar = suffix[code];
            stack[top++] = firstChar;
            for (int i = top - 1; i >= 0; i--) {
                assertTrue("LZW output overflow", outPos < expectedPixels);
                output[outPos++] = stack[i];
            }
            if (nextCode < 4096) {
                prefix[nextCode] = prevCode;
                suffix[nextCode] = firstChar;
                nextCode++;
                if (nextCode == (1 << codeSize) && codeSize < 12) {
                    codeSize++;
                }
            }
            prevCode = inCode;
        }
        assertEquals("LZW decoded pixel count mismatch", expectedPixels, outPos);
        return output;
    }

    private static int u16(byte[] data, int pos) {
        return (data[pos] & 0xFF) | ((data[pos + 1] & 0xFF) << 8);
    }

    private static int[] gradientFrame(int w, int h, int shift) {
        int[] pixels = new int[w * h];
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                int r = ((x * 255 / Math.max(1, w - 1)) + shift) & 0xFF;
                int g = (y * 255 / Math.max(1, h - 1)) & 0xFF;
                int b = (255 - ((x + y) * 128 / Math.max(1, w + h))) & 0xFF;
                pixels[y * w + x] = 0xFF000000 | (r << 16) | (g << 8) | b;
            }
        }
        return pixels;
    }

    private static int[] solidFrame(int w, int h, int argb) {
        int[] pixels = new int[w * h];
        Arrays.fill(pixels, argb);
        return pixels;
    }

    private static boolean containsBytes(byte[] haystack, byte[] needle) {
        outer:
        for (int i = 0; i <= haystack.length - needle.length; i++) {
            for (int j = 0; j < needle.length; j++) {
                if (haystack[i + j] != needle[j]) continue outer;
            }
            return true;
        }
        return false;
    }
}
