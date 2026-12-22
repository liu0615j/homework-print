package com.liu0615j.homeworkprint;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/** Minimal TIFF decoder for images embedded in PPTX/DOCX (Android
 *  BitmapFactory cannot read TIFF). Supports uncompressed, PackBits and
 *  LZW, 8-bit RGB/RGBA/CMYK/grey, horizontal predictor. Pure Java. */
public final class TiffDecoder {
    public static final class Image {
        public int width, height;
        public int[] argb;
    }

    private TiffDecoder() {}

    public static boolean isTiff(byte[] d) {
        return d != null && d.length > 8
                && ((d[0] == 'I' && d[1] == 'I' && d[2] == 42 && d[3] == 0)
                || (d[0] == 'M' && d[1] == 'M' && d[2] == 0 && d[3] == 42));
    }

    public static Image decode(byte[] d) throws IOException {
        if (!isTiff(d)) throw new IOException("not tiff");
        boolean le = d[0] == 'I';
        int ifd = (int) u32(d, 4, le);
        int count = u16(d, ifd, le);
        long width = 0, height = 0, rowsPerStrip = Long.MAX_VALUE;
        int compression = 1, photometric = 2, spp = 3, predictor = 1;
        int[] bits = {8, 8, 8, 8};
        List<Long> stripOffsets = new ArrayList<>();
        List<Long> stripCounts = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            int off = ifd + 2 + i * 12;
            int tag = u16(d, off, le);
            int type = u16(d, off + 2, le);
            long num = u32(d, off + 4, le);
            long[] vals = values(d, off + 8, type, num, le);
            switch (tag) {
                case 256: width = vals[0]; break;
                case 257: height = vals[0]; break;
                case 258:
                    for (int j = 0; j < Math.min(4, vals.length); j++) bits[j] = (int) vals[j];
                    break;
                case 259: compression = (int) vals[0]; break;
                case 262: photometric = (int) vals[0]; break;
                case 273: for (long v : vals) stripOffsets.add(v); break;
                case 277: spp = (int) vals[0]; break;
                case 278: rowsPerStrip = vals[0]; break;
                case 279: for (long v : vals) stripCounts.add(v); break;
                case 317: predictor = (int) vals[0]; break;
                default: break;
            }
        }
        if (width <= 0 || height <= 0 || width * height > 40000000L)
            throw new IOException("bad tiff size");
        for (int b : bits) if (b != 8) throw new IOException("only 8-bit tiff");
        int w = (int) width, h = (int) height;
        byte[] raw = new byte[w * h * spp];
        int rowsDone = 0;
        for (int s = 0; s < stripOffsets.size() && rowsDone < h; s++) {
            int rows = (int) Math.min(rowsPerStrip, h - rowsDone);
            int need = w * rows * spp;
            int srcOff = stripOffsets.get(s).intValue();
            int srcLen = s < stripCounts.size() ? stripCounts.get(s).intValue()
                    : d.length - srcOff;
            byte[] strip;
            if (compression == 1) {
                strip = new byte[Math.min(need, srcLen)];
                System.arraycopy(d, srcOff, strip, 0, strip.length);
            } else if (compression == 32773) {
                strip = packBits(d, srcOff, srcLen, need);
            } else if (compression == 5) {
                strip = lzw(d, srcOff, srcLen, need);
            } else {
                throw new IOException("unsupported tiff compression " + compression);
            }
            if (predictor == 2) {
                for (int r = 0; r < rows; r++) {
                    int base = r * w * spp;
                    for (int x = spp; x < w * spp; x++)
                        strip[base + x] = (byte) (strip[base + x] + strip[base + x - spp]);
                }
            }
            System.arraycopy(strip, 0, raw, rowsDone * w * spp,
                    Math.min(need, strip.length));
            rowsDone += rows;
        }
        Image img = new Image();
        img.width = w;
        img.height = h;
        img.argb = new int[w * h];
        for (int i = 0; i < w * h; i++) {
            int o = i * spp;
            int r, g, b, a = 255;
            if (photometric == 5 && spp >= 4) { // CMYK
                int c = raw[o] & 0xFF, m = raw[o + 1] & 0xFF;
                int yv = raw[o + 2] & 0xFF, kk = raw[o + 3] & 0xFF;
                r = (255 - c) * (255 - kk) / 255;
                g = (255 - m) * (255 - kk) / 255;
                b = (255 - yv) * (255 - kk) / 255;
            } else if (spp >= 3) {
                r = raw[o] & 0xFF; g = raw[o + 1] & 0xFF; b = raw[o + 2] & 0xFF;
                if (spp >= 4) a = raw[o + 3] & 0xFF;
            } else {
                r = g = b = raw[o] & 0xFF;
                if (photometric == 0) { r = 255 - r; g = r; b = r; }
                if (spp == 2) a = raw[o + 1] & 0xFF;
            }
            img.argb[i] = (a << 24) | (r << 16) | (g << 8) | b;
        }
        return img;
    }

    private static long[] values(byte[] d, int off, int type, long num, boolean le) {
        int typeSize = type == 3 ? 2 : type == 4 ? 4 : type == 5 ? 8 : 1;
        long total = typeSize * num;
        int pos = total <= 4 ? off : (int) u32(d, off, le);
        long[] out = new long[(int) Math.min(num, 100000)];
        for (int i = 0; i < out.length; i++) {
            if (type == 3) out[i] = u16(d, pos + i * 2, le);
            else if (type == 4) out[i] = u32(d, pos + i * 4, le);
            else out[i] = d[pos + i] & 0xFF;
        }
        return out;
    }

    private static int u16(byte[] d, int off, boolean le) {
        if (off + 2 > d.length) return 0;
        return le ? (d[off] & 0xFF) | ((d[off + 1] & 0xFF) << 8)
                : ((d[off] & 0xFF) << 8) | (d[off + 1] & 0xFF);
    }

    private static long u32(byte[] d, int off, boolean le) {
        if (off + 4 > d.length) return 0;
        if (le) return (d[off] & 0xFFL) | ((d[off + 1] & 0xFFL) << 8)
                | ((d[off + 2] & 0xFFL) << 16) | ((d[off + 3] & 0xFFL) << 24);
        return ((d[off] & 0xFFL) << 24) | ((d[off + 1] & 0xFFL) << 16)
                | ((d[off + 2] & 0xFFL) << 8) | (d[off + 3] & 0xFFL);
    }

    private static byte[] packBits(byte[] d, int off, int len, int need) {
        ByteArrayOutputStream out = new ByteArrayOutputStream(need);
        int i = off, end = Math.min(d.length, off + len);
        while (i < end && out.size() < need) {
            int n = d[i++];
            if (n >= 0) {
                int cnt = n + 1;
                for (int j = 0; j < cnt && i < end; j++) out.write(d[i++]);
            } else if (n != -128) {
                int cnt = -n + 1;
                if (i < end) {
                    byte v = d[i++];
                    for (int j = 0; j < cnt; j++) out.write(v);
                }
            }
        }
        return out.toByteArray();
    }

    /** TIFF LZW: MSB-first codes, clear=256, EOI=257, early change. */
    private static byte[] lzw(byte[] d, int off, int len, int need) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream(need);
        List<byte[]> table = new ArrayList<>(4096);
        resetTable(table);
        int codeSize = 9;
        byte[] prev = null;
        long bitPos = 0;
        long totalBits = (long) len * 8;
        while (out.size() < need) {
            if (bitPos + codeSize > totalBits) break;
            int code = 0;
            for (int i = 0; i < codeSize; i++) {
                long p = bitPos + i;
                int byteIdx = off + (int) (p / 8);
                int bit = (d[byteIdx] >> (7 - (int) (p % 8))) & 1;
                code = (code << 1) | bit;
            }
            bitPos += codeSize;
            if (code == 256) {
                resetTable(table);
                codeSize = 9;
                prev = null;
                continue;
            }
            if (code == 257) break;
            byte[] entry;
            if (code < table.size() && table.get(code) != null) {
                entry = table.get(code);
            } else if (prev != null && code == table.size()) {
                entry = new byte[prev.length + 1];
                System.arraycopy(prev, 0, entry, 0, prev.length);
                entry[prev.length] = prev[0];
            } else {
                throw new IOException("bad tiff lzw code");
            }
            out.write(entry, 0, entry.length);
            if (prev != null && table.size() < 4096) {
                byte[] added = new byte[prev.length + 1];
                System.arraycopy(prev, 0, added, 0, prev.length);
                added[prev.length] = entry[0];
                table.add(added);
                // early change: grow code size one code sooner than GIF
                if (table.size() + 1 >= (1 << codeSize) && codeSize < 12) codeSize++;
            }
            prev = entry;
        }
        return out.toByteArray();
    }

    private static void resetTable(List<byte[]> table) {
        table.clear();
        for (int i = 0; i < 256; i++) table.add(new byte[]{(byte) i});
        table.add(null); // 256 clear
        table.add(null); // 257 EOI
    }
}
