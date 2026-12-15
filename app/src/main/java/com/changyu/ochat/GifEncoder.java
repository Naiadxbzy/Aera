package com.changyu.ochat;

import java.io.BufferedOutputStream;
import java.io.Closeable;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;

/**
 * Pure-Java streaming GIF89a encoder with Median-Cut 256-color quantization,
 * optional Floyd-Steinberg dithering, and 12-bit variable-width LZW compression.
 * Constant memory per frame: frames are written directly to the output stream.
 */
final class GifEncoder implements Closeable {
    static final int MAX_DIMENSION = 4096;
    private static final int MAX_COLORS = 256;
    private static final int HIST_SIZE = 32 * 32 * 32; // 5-bit per channel RGB555
    private static final int LZW_HASH_SIZE = 5003;
    private static final int LZW_MAX_BITS = 12;
    private static final int LZW_MAX_CODE = 1 << LZW_MAX_BITS;

    private final BufferedOutputStream out;
    private final int width;
    private final int height;
    private final int loopCount;
    private final int[] histogram = new int[HIST_SIZE];
    private final int[] paletteCache = new int[HIST_SIZE];
    private final byte[] indexedPixels;
    private final int[] lzwHashTable = new int[LZW_HASH_SIZE];
    private final int[] lzwCodeTable = new int[LZW_HASH_SIZE];
    private final byte[] lzwPacket = new byte[256];

    private boolean headerWritten;
    private boolean finished;
    private int frameCount;
    private double delayCarryMs;

    /**
     * @param output    destination stream (not closed by {@link #close()} unless {@link #finish()} is called)
     * @param width     canvas width in pixels (1..4096)
     * @param height    canvas height in pixels (1..4096)
     * @param loopCount 0 for infinite looping, -1 for no loop extension (play once), or >0 repeat count
     */
    GifEncoder(OutputStream output, int width, int height, int loopCount) throws IOException {
        if (output == null) throw new IOException("输出流为空");
        if (width <= 0 || height <= 0 || width > MAX_DIMENSION || height > MAX_DIMENSION) {
            throw new IOException("GIF 尺寸无效：" + width + "x" + height);
        }
        this.out = new BufferedOutputStream(output, 32768);
        this.width = width;
        this.height = height;
        this.loopCount = loopCount;
        this.indexedPixels = new byte[width * height];
    }

    int getFrameCount() {
        return frameCount;
    }

    /**
     * Quantizes and writes a single ARGB_8888 frame to the GIF stream.
     *
     * @param argb    pixel array of length at least {@code width * height}
     * @param delayMs desired frame duration in milliseconds (minimum 20ms recommended)
     * @param dither  whether to apply Floyd-Steinberg error diffusion dithering
     */
    void addFrame(int[] argb, int delayMs, boolean dither) throws IOException {
        if (finished) throw new IOException("GIF 编码器已关闭");
        if (argb == null || argb.length < width * height) {
            throw new IOException("帧像素数据不完整");
        }
        if (!headerWritten) {
            writeHeader();
            headerWritten = true;
        }

        byte[] localPalette = buildPalette(argb);
        mapPixels(argb, localPalette, dither);

        int effectiveDelayMs = Math.max(20, delayMs);
        double totalMs = effectiveDelayMs + delayCarryMs;
        int delayCs = Math.max(2, (int) Math.round(totalMs / 10.0));
        delayCarryMs = totalMs - delayCs * 10.0;

        writeGraphicControlExtension(delayCs);
        writeImageDescriptor();
        out.write(localPalette);
        writeLzwImageData();
        frameCount++;
    }

    void finish() throws IOException {
        if (finished) return;
        finished = true;
        if (!headerWritten) {
            throw new IOException("至少需要一帧才能生成 GIF");
        }
        out.write(0x3B); // GIF trailer
        out.flush();
    }

    @Override
    public void close() throws IOException {
        if (!finished && headerWritten) {
            finish();
        } else {
            out.flush();
        }
    }

    private void writeHeader() throws IOException {
        out.write("GIF89a".getBytes(StandardCharsets.US_ASCII));
        writeShortLE(width);
        writeShortLE(height);
        // Packed: no global color table (0), color res = 7 (8-bit), sort = 0, gct size = 0
        out.write(0x70);
        out.write(0x00); // background color index
        out.write(0x00); // pixel aspect ratio

        if (loopCount >= 0) {
            writeNetscapeExtension(Math.min(65535, loopCount));
        }
    }

    private void writeNetscapeExtension(int repeats) throws IOException {
        out.write(0x21); // Extension Introducer
        out.write(0xFF); // Application Extension Label
        out.write(11);   // Block Size
        out.write("NETSCAPE2.0".getBytes(StandardCharsets.US_ASCII));
        out.write(3);    // Sub-block size
        out.write(1);    // Sub-block ID
        writeShortLE(repeats);
        out.write(0);    // Block terminator
    }

    private void writeGraphicControlExtension(int delayCs) throws IOException {
        out.write(0x21); // Extension Introducer
        out.write(0xF9); // Graphic Control Label
        out.write(4);    // Block Size
        // Disposal method = 1 (do not dispose / overwrite full opaque canvas), no transparency
        out.write(0x04);
        writeShortLE(Math.min(65535, Math.max(2, delayCs)));
        out.write(0x00); // transparent color index (unused)
        out.write(0x00); // block terminator
    }

    private void writeImageDescriptor() throws IOException {
        out.write(0x2C); // Image Separator
        writeShortLE(0); // left
        writeShortLE(0); // top
        writeShortLE(width);
        writeShortLE(height);
        // Packed: local color table flag = 1, interlace = 0, sort = 0, reserved = 0, lct size = 7 (256 colors)
        out.write(0x87);
    }

    private void writeShortLE(int value) throws IOException {
        out.write(value & 0xFF);
        out.write((value >>> 8) & 0xFF);
    }

    /** Median-Cut quantization over a 5-bit RGB histogram (32x32x32 bins) into 256 RGB entries. */
    private byte[] buildPalette(int[] argb) {
        Arrays.fill(histogram, 0);
        int count = width * height;
        for (int i = 0; i < count; i++) {
            int c = argb[i];
            int r5 = (c >>> 19) & 0x1F;
            int g5 = (c >>> 11) & 0x1F;
            int b5 = (c >>> 3) & 0x1F;
            histogram[(r5 << 10) | (g5 << 5) | b5]++;
        }

        int uniqueCount = 0;
        for (int i = 0; i < HIST_SIZE; i++) {
            if (histogram[i] > 0) uniqueCount++;
        }
        int[] uniqueBins = new int[Math.max(1, uniqueCount)];
        int idx = 0;
        for (int i = 0; i < HIST_SIZE; i++) {
            if (histogram[i] > 0) uniqueBins[idx++] = i;
        }
        if (uniqueCount == 0) {
            uniqueBins[0] = 0;
            histogram[0] = 1;
            uniqueCount = 1;
        }

        List<ColorBox> boxes = new ArrayList<>(MAX_COLORS);
        boxes.add(new ColorBox(uniqueBins, 0, uniqueCount, histogram));

        while (boxes.size() < MAX_COLORS) {
            int bestIndex = -1;
            long bestScore = -1;
            for (int i = 0; i < boxes.size(); i++) {
                ColorBox box = boxes.get(i);
                if (!box.canSplit()) continue;
                long score = box.splitPriority();
                if (score > bestScore) {
                    bestScore = score;
                    bestIndex = i;
                }
            }
            if (bestIndex < 0) break;
            ColorBox toSplit = boxes.remove(bestIndex);
            ColorBox[] pair = toSplit.split(uniqueBins, histogram);
            boxes.add(pair[0]);
            boxes.add(pair[1]);
        }

        byte[] palette = new byte[MAX_COLORS * 3];
        for (int i = 0; i < boxes.size(); i++) {
            int rgb = boxes.get(i).averageRgb(uniqueBins, histogram);
            palette[i * 3] = (byte) ((rgb >>> 16) & 0xFF);
            palette[i * 3 + 1] = (byte) ((rgb >>> 8) & 0xFF);
            palette[i * 3 + 2] = (byte) (rgb & 0xFF);
        }
        // Pad any unused entries with the last valid color
        if (boxes.size() < MAX_COLORS && !boxes.isEmpty()) {
            int last = (boxes.size() - 1) * 3;
            byte lr = palette[last], lg = palette[last + 1], lb = palette[last + 2];
            for (int i = boxes.size(); i < MAX_COLORS; i++) {
                palette[i * 3] = lr;
                palette[i * 3 + 1] = lg;
                palette[i * 3 + 2] = lb;
            }
        }
        return palette;
    }

    private void mapPixels(int[] argb, byte[] palette, boolean dither) {
        Arrays.fill(paletteCache, -1);
        if (!dither) {
            int count = width * height;
            for (int i = 0; i < count; i++) {
                int c = argb[i];
                int r = (c >>> 16) & 0xFF;
                int g = (c >>> 8) & 0xFF;
                int b = c & 0xFF;
                indexedPixels[i] = (byte) nearestColorCached(r, g, b, palette);
            }
            return;
        }

        // Floyd-Steinberg dithering using two rolling error rows (minimal allocation)
        int rowLen = width + 2;
        int[] errR0 = new int[rowLen], errG0 = new int[rowLen], errB0 = new int[rowLen];
        int[] errR1 = new int[rowLen], errG1 = new int[rowLen], errB1 = new int[rowLen];

        for (int y = 0; y < height; y++) {
            int rowOffset = y * width;
            Arrays.fill(errR1, 0);
            Arrays.fill(errG1, 0);
            Arrays.fill(errB1, 0);
            for (int x = 0; x < width; x++) {
                int c = argb[rowOffset + x];
                int r = clamp8(((c >>> 16) & 0xFF) + (errR0[x + 1] >> 4));
                int g = clamp8(((c >>> 8) & 0xFF) + (errG0[x + 1] >> 4));
                int b = clamp8((c & 0xFF) + (errB0[x + 1] >> 4));

                int index = nearestColorCached(r, g, b, palette);
                indexedPixels[rowOffset + x] = (byte) index;

                int pr = palette[index * 3] & 0xFF;
                int pg = palette[index * 3 + 1] & 0xFF;
                int pb = palette[index * 3 + 2] & 0xFF;

                int dr = r - pr;
                int dg = g - pg;
                int db = b - pb;

                // Distribute quantization error: 7/16 right, 3/16 bottom-left, 5/16 bottom, 1/16 bottom-right
                errR0[x + 2] += dr * 7;
                errG0[x + 2] += dg * 7;
                errB0[x + 2] += db * 7;

                errR1[x] += dr * 3;
                errG1[x] += dg * 3;
                errB1[x] += db * 3;

                errR1[x + 1] += dr * 5;
                errG1[x + 1] += dg * 5;
                errB1[x + 1] += db * 5;

                errR1[x + 2] += dr;
                errG1[x + 2] += dg;
                errB1[x + 2] += db;
            }
            int[] tmp;
            tmp = errR0; errR0 = errR1; errR1 = tmp;
            tmp = errG0; errG0 = errG1; errG1 = tmp;
            tmp = errB0; errB0 = errB1; errB1 = tmp;
        }
    }

    private int nearestColorCached(int r, int g, int b, byte[] palette) {
        int key = ((r >>> 3) << 10) | ((g >>> 3) << 5) | (b >>> 3);
        int cached = paletteCache[key];
        if (cached >= 0) return cached;
        // Center of the RGB555 bucket for better accuracy
        int cr = ((r >>> 3) << 3) | 4;
        int cg = ((g >>> 3) << 3) | 4;
        int cb = ((b >>> 3) << 3) | 4;
        int bestIndex = 0;
        int bestDist = Integer.MAX_VALUE;
        for (int i = 0; i < MAX_COLORS; i++) {
            int pr = palette[i * 3] & 0xFF;
            int pg = palette[i * 3 + 1] & 0xFF;
            int pb = palette[i * 3 + 2] & 0xFF;
            int dr = cr - pr;
            int dg = cg - pg;
            int db = cb - pb;
            // Perceptual weighting (approx 2*R^2 + 4*G^2 + 3*B^2)
            int dist = (dr * dr * 2) + (dg * dg * 4) + (db * db * 3);
            if (dist < bestDist) {
                bestDist = dist;
                bestIndex = i;
                if (dist == 0) break;
            }
        }
        paletteCache[key] = bestIndex;
        return bestIndex;
    }

    private static int clamp8(int v) {
        return v < 0 ? 0 : (v > 255 ? 255 : v);
    }

    /** Variable-width GIF LZW compression (min code size = 8, max 12 bits). */
    private void writeLzwImageData() throws IOException {
        final int initCodeSize = 8;
        final int clearCode = 1 << initCodeSize; // 256
        final int eofCode = clearCode + 1;       // 257

        out.write(initCodeSize);

        int nBits = initCodeSize + 1;
        int maxCode = (1 << nBits) - 1;
        int freeEntry = clearCode + 2;

        Arrays.fill(lzwHashTable, -1);

        BitPacker packer = new BitPacker();
        packer.emit(clearCode, nBits);

        int pixelCount = width * height;
        int ent = indexedPixels[0] & 0xFF;
        for (int i = 1; i < pixelCount; i++) {
            int c = indexedPixels[i] & 0xFF;
            int fcode = (c << LZW_MAX_BITS) + ent;
            int h = (c << 4) ^ ent;
            if (h >= LZW_HASH_SIZE) h -= LZW_HASH_SIZE;

            if (lzwHashTable[h] == fcode) {
                ent = lzwCodeTable[h];
                continue;
            }
            if (lzwHashTable[h] >= 0) {
                int disp = h == 0 ? 1 : LZW_HASH_SIZE - h;
                boolean found = false;
                while (true) {
                    h -= disp;
                    if (h < 0) h += LZW_HASH_SIZE;
                    if (lzwHashTable[h] == fcode) {
                        ent = lzwCodeTable[h];
                        found = true;
                        break;
                    }
                    if (lzwHashTable[h] < 0) break;
                }
                if (found) continue;
            }

            packer.emit(ent, nBits);
            ent = c;

            if (freeEntry < LZW_MAX_CODE) {
                if (freeEntry > maxCode) {
                    nBits++;
                    maxCode = nBits == LZW_MAX_BITS ? LZW_MAX_CODE : (1 << nBits) - 1;
                }
                lzwCodeTable[h] = freeEntry++;
                lzwHashTable[h] = fcode;
            } else {
                Arrays.fill(lzwHashTable, -1);
                freeEntry = clearCode + 2;
                packer.emit(clearCode, nBits);
                nBits = initCodeSize + 1;
                maxCode = (1 << nBits) - 1;
            }
        }

        packer.emit(ent, nBits);
        if (freeEntry > maxCode && nBits < LZW_MAX_BITS) {
            nBits++;
        }
        packer.emit(eofCode, nBits);
        packer.flushAll();
        out.write(0x00); // Block terminator
    }

    private final class BitPacker {
        private int curAccum;
        private int curBits;
        private int packetCount;

        void emit(int code, int bits) throws IOException {
            curAccum |= (code << curBits);
            curBits += bits;
            while (curBits >= 8) {
                addByte((byte) (curAccum & 0xFF));
                curAccum >>>= 8;
                curBits -= 8;
            }
        }

        void flushAll() throws IOException {
            if (curBits > 0) {
                addByte((byte) (curAccum & 0xFF));
                curAccum = 0;
                curBits = 0;
            }
            flushPacket();
        }

        private void addByte(byte b) throws IOException {
            lzwPacket[packetCount++] = b;
            if (packetCount >= 254) {
                flushPacket();
            }
        }

        private void flushPacket() throws IOException {
            if (packetCount > 0) {
                out.write(packetCount);
                out.write(lzwPacket, 0, packetCount);
                packetCount = 0;
            }
        }
    }

    private static final class ColorBox {
        final int start;
        final int end; // exclusive
        int minR, maxR, minG, maxG, minB, maxB;
        long totalPixels;

        ColorBox(int[] bins, int start, int end, int[] histogram) {
            this.start = start;
            this.end = end;
            fit(bins, histogram);
        }

        private void fit(int[] bins, int[] histogram) {
            minR = minG = minB = 31;
            maxR = maxG = maxB = 0;
            totalPixels = 0;
            for (int i = start; i < end; i++) {
                int bin = bins[i];
                int r = (bin >>> 10) & 0x1F;
                int g = (bin >>> 5) & 0x1F;
                int b = bin & 0x1F;
                if (r < minR) minR = r;
                if (r > maxR) maxR = r;
                if (g < minG) minG = g;
                if (g > maxG) maxG = g;
                if (b < minB) minB = b;
                if (b > maxB) maxB = b;
                totalPixels += histogram[bin];
            }
        }

        boolean canSplit() {
            return (end - start) > 1;
        }

        long splitPriority() {
            int spanR = (maxR - minR) * 2;
            int spanG = (maxG - minG) * 4;
            int spanB = (maxB - minB) * 3;
            int maxSpan = Math.max(spanR, Math.max(spanG, spanB));
            return (long) (maxSpan + 1) * Math.max(1L, totalPixels);
        }

        ColorBox[] split(int[] bins, int[] histogram) {
            int spanR = (maxR - minR) * 2;
            int spanG = (maxG - minG) * 4;
            int spanB = (maxB - minB) * 3;
            final int shift;
            if (spanG >= spanR && spanG >= spanB) {
                shift = 5;
            } else if (spanR >= spanB) {
                shift = 10;
            } else {
                shift = 0;
            }

            // Sort slice along the widest perceptual channel using boxed Integer only for this slice
            Integer[] slice = new Integer[end - start];
            for (int i = start; i < end; i++) slice[i - start] = bins[i];
            Arrays.sort(slice, Comparator.comparingInt(v -> (v >>> shift) & 0x1F));
            for (int i = 0; i < slice.length; i++) bins[start + i] = slice[i];

            long half = totalPixels / 2;
            long running = 0;
            int splitAt = start + 1;
            for (int i = start; i < end - 1; i++) {
                running += histogram[bins[i]];
                splitAt = i + 1;
                if (running >= half) break;
            }
            return new ColorBox[]{
                    new ColorBox(bins, start, splitAt, histogram),
                    new ColorBox(bins, splitAt, end, histogram)
            };
        }

        int averageRgb(int[] bins, int[] histogram) {
            long rSum = 0, gSum = 0, bSum = 0, weight = 0;
            for (int i = start; i < end; i++) {
                int bin = bins[i];
                long w = histogram[bin];
                int r = (((bin >>> 10) & 0x1F) << 3) | 4;
                int g = (((bin >>> 5) & 0x1F) << 3) | 4;
                int b = ((bin & 0x1F) << 3) | 4;
                rSum += r * w;
                gSum += g * w;
                bSum += b * w;
                weight += w;
            }
            if (weight <= 0) return 0;
            int r = clamp8((int) (rSum / weight));
            int g = clamp8((int) (gSum / weight));
            int b = clamp8((int) (bSum / weight));
            return (r << 16) | (g << 8) | b;
        }
    }
}
