package lunchtime.ai.client;

import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import javax.imageio.ImageIO;

/**
 * Parses Windows clipboard image payloads ({@code CF_DIB}, {@code CF_DIBV5},
 * and PNG bytes) into {@link BufferedImage}s. No AWT Toolkit / clipboard and
 * no Win32 calls — safe to unit-test on Linux with captured or synthetic DIB
 * bytes.
 */
public final class WindowsDib {
    public static final int BI_RGB = 0;
    public static final int BI_RLE8 = 1;
    public static final int BI_RLE4 = 2;
    public static final int BI_BITFIELDS = 3;

    private WindowsDib() {}

    /** Try PNG magic, then DIB/DIBV5. Returns null if unrecognized. */
    public static BufferedImage decode(byte[] data) {
        if (data == null || data.length < 8) return null;
        if (isPng(data)) {
            try {
                return ImageIO.read(new ByteArrayInputStream(data));
            } catch (Exception e) {
                return null;
            }
        }
        return decodeDib(data);
    }

    public static boolean isPng(byte[] data) {
        return data != null && data.length >= 8
                && (data[0] & 0xFF) == 0x89 && data[1] == 0x50 && data[2] == 0x4E && data[3] == 0x47
                && data[4] == 0x0D && data[5] == 0x0A && data[6] == 0x1A && data[7] == 0x0A;
    }

    public static BufferedImage decodeDib(byte[] data) {
        if (data == null || data.length < 40) return null;
        // Some sources prefix a BITMAPFILEHEADER (14 bytes, 'BM').
        int off = 0;
        if (data.length > 54 && data[0] == 'B' && data[1] == 'M') {
            off = 14;
        }
        if (data.length - off < 40) return null;
        ByteBuffer buf = ByteBuffer.wrap(data, off, data.length - off).order(ByteOrder.LITTLE_ENDIAN);
        int biSize = buf.getInt(0);
        if (biSize < 40 || biSize > 256) return null;
        // Fallback: prepend a BMP file header and let ImageIO try.
        BufferedImage viaIo = tryImageIoBmp(data, off);
        BufferedImage parsed = parseDib(data, off);
        return parsed != null ? parsed : viaIo;
    }

    private static BufferedImage tryImageIoBmp(byte[] dib, int off) {
        try {
            int payload = dib.length - off;
            byte[] bmp = new byte[14 + payload];
            bmp[0] = 'B';
            bmp[1] = 'M';
            writeIntLE(bmp, 2, bmp.length);
            writeIntLE(bmp, 6, 0);
            int header = ByteBuffer.wrap(dib, off, 4).order(ByteOrder.LITTLE_ENDIAN).getInt();
            int bitCount = Short.toUnsignedInt(
                    ByteBuffer.wrap(dib, off + 14, 2).order(ByteOrder.LITTLE_ENDIAN).getShort());
            int clrUsed = ByteBuffer.wrap(dib, off + 32, 4).order(ByteOrder.LITTLE_ENDIAN).getInt();
            int palette = 0;
            if (bitCount > 0 && bitCount <= 8) {
                int colors = clrUsed != 0 ? clrUsed : (1 << bitCount);
                palette = colors * (header >= 40 ? 4 : 3);
            }
            int masks = 0;
            int compression = ByteBuffer.wrap(dib, off + 16, 4).order(ByteOrder.LITTLE_ENDIAN).getInt();
            if (compression == BI_BITFIELDS) {
                masks = (header == 40) ? 12 : 0;
            }
            writeIntLE(bmp, 10, 14 + header + palette + masks);
            System.arraycopy(dib, off, bmp, 14, payload);
            return ImageIO.read(new ByteArrayInputStream(bmp));
        } catch (Exception e) {
            return null;
        }
    }

    private static void writeIntLE(byte[] a, int i, int v) {
        a[i] = (byte) v;
        a[i + 1] = (byte) (v >>> 8);
        a[i + 2] = (byte) (v >>> 16);
        a[i + 3] = (byte) (v >>> 24);
    }

    private static BufferedImage parseDib(byte[] data, int off) {
        ByteBuffer buf = ByteBuffer.wrap(data, off, data.length - off).order(ByteOrder.LITTLE_ENDIAN);
        int biSize = buf.getInt(0);
        int width = buf.getInt(4);
        int heightRaw = buf.getInt(8);
        boolean topDown = heightRaw < 0;
        int height = Math.abs(heightRaw);
        int planes = Short.toUnsignedInt(buf.getShort(12));
        int bitCount = Short.toUnsignedInt(buf.getShort(14));
        int compression = buf.getInt(16);
        int clrUsed = buf.getInt(32);
        if (width <= 0 || height <= 0 || width > 16384 || height > 16384) return null;
        if (planes != 1) return null;
        if (compression != BI_RGB && compression != BI_BITFIELDS) return null;
        if (bitCount != 1 && bitCount != 4 && bitCount != 8 && bitCount != 16
                && bitCount != 24 && bitCount != 32) return null;

        int pos = off + biSize;
        int rMask = 0x00FF0000, gMask = 0x0000FF00, bMask = 0x000000FF, aMask = 0xFF000000;
        boolean hasAlphaMask = false;
        if (biSize >= 52) {
            // V2 (52), V3 (56), V4 (108) and V5 (124): masks live INSIDE the
            // header at offset 40, including when compression is BI_BITFIELDS.
            // Do not skip extra mask bytes after the header.
            rMask = buf.getInt(40);
            gMask = buf.getInt(44);
            bMask = buf.getInt(48);
            if (biSize >= 56) {
                aMask = buf.getInt(52);
                hasAlphaMask = aMask != 0;
            }
            if (rMask == 0 && gMask == 0 && bMask == 0) {
                // V5 BI_RGB often stores zero masks; treat as standard BGRA.
                rMask = 0x00FF0000;
                gMask = 0x0000FF00;
                bMask = 0x000000FF;
                aMask = 0xFF000000;
                hasAlphaMask = false;
            }
        } else if (compression == BI_BITFIELDS) {
            // 40-byte BITMAPINFOHEADER (V3): 3 colour masks follow the header.
            if (data.length < pos + 12) return null;
            ByteBuffer m = ByteBuffer.wrap(data, pos, 12).order(ByteOrder.LITTLE_ENDIAN);
            rMask = m.getInt(0);
            gMask = m.getInt(4);
            bMask = m.getInt(8);
            pos += 12;
            hasAlphaMask = false;
            aMask = 0;
        }

        int[] palette = null;
        if (bitCount <= 8) {
            int colors = clrUsed != 0 ? clrUsed : (1 << bitCount);
            colors = Math.min(colors, 1 << bitCount);
            palette = new int[colors];
            for (int i = 0; i < colors; i++) {
                if (pos + 4 > data.length) return null;
                int b = data[pos] & 0xFF, g = data[pos + 1] & 0xFF, r = data[pos + 2] & 0xFF;
                int a = 0xFF;
                pos += 4;
                palette[i] = (a << 24) | (r << 16) | (g << 8) | b;
            }
        }

        int rowBits = width * bitCount;
        int rowBytes = ((rowBits + 31) / 32) * 4;
        long need = (long) rowBytes * height;
        if (pos + need > data.length + 4) {
            // allow a little short; we'll clamp
        }
        BufferedImage img = new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB);
        for (int y = 0; y < height; y++) {
            int row = topDown ? y : (height - 1 - y);
            int rowOff = pos + y * rowBytes;
            for (int x = 0; x < width; x++) {
                int argb;
                try {
                    argb = sample(data, rowOff, x, bitCount, palette, rMask, gMask, bMask, aMask, hasAlphaMask);
                } catch (Exception e) {
                    argb = 0x00000000;
                }
                img.setRGB(x, row, argb);
            }
        }
        return img;
    }

    private static int sample(byte[] data, int rowOff, int x, int bitCount, int[] palette,
                              int rMask, int gMask, int bMask, int aMask, boolean hasAlphaMask) {
        switch (bitCount) {
            case 1 -> {
                int b = data[rowOff + (x / 8)] & 0xFF;
                int bit = 7 - (x & 7);
                int idx = (b >> bit) & 1;
                return palette != null && idx < palette.length ? palette[idx] : (idx == 0 ? 0xFF000000 : 0xFFFFFFFF);
            }
            case 4 -> {
                int b = data[rowOff + (x / 2)] & 0xFF;
                int idx = ((x & 1) == 0) ? ((b >> 4) & 0xF) : (b & 0xF);
                return palette != null && idx < palette.length ? palette[idx] : 0xFF000000;
            }
            case 8 -> {
                int idx = data[rowOff + x] & 0xFF;
                return palette != null && idx < palette.length ? palette[idx] : 0xFF000000;
            }
            case 16 -> {
                int i = rowOff + x * 2;
                int v = (data[i] & 0xFF) | ((data[i + 1] & 0xFF) << 8);
                // Default 5-5-5 if no masks
                if (rMask == 0x00FF0000) {
                    int r = (v >> 10) & 31, g = (v >> 5) & 31, b = v & 31;
                    return 0xFF000000 | (scale5(r) << 16) | (scale5(g) << 8) | scale5(b);
                }
                return packMasks(v, rMask, gMask, bMask, 0, false);
            }
            case 24 -> {
                int i = rowOff + x * 3;
                int b = data[i] & 0xFF, g = data[i + 1] & 0xFF, r = data[i + 2] & 0xFF;
                return 0xFF000000 | (r << 16) | (g << 8) | b;
            }
            case 32 -> {
                int i = rowOff + x * 4;
                int v = (data[i] & 0xFF)
                        | ((data[i + 1] & 0xFF) << 8)
                        | ((data[i + 2] & 0xFF) << 16)
                        | ((data[i + 3] & 0xFF) << 24);
                if (rMask == 0x00FF0000 && gMask == 0x0000FF00 && bMask == 0x000000FF) {
                    int b = v & 0xFF, g = (v >> 8) & 0xFF, r = (v >> 16) & 0xFF;
                    int a = hasAlphaMask ? ((v >> 24) & 0xFF) : 0xFF;
                    return (a << 24) | (r << 16) | (g << 8) | b;
                }
                return packMasks(v, rMask, gMask, bMask, aMask, hasAlphaMask);
            }
            default -> {
                return 0;
            }
        }
    }

    private static int scale5(int v) {
        return (v << 3) | (v >> 2);
    }

    private static int packMasks(int v, int rMask, int gMask, int bMask, int aMask, boolean hasA) {
        int r = channel(v, rMask), g = channel(v, gMask), b = channel(v, bMask);
        int a = hasA && aMask != 0 ? channel(v, aMask) : 0xFF;
        return (a << 24) | (r << 16) | (g << 8) | b;
    }

    private static int channel(int v, int mask) {
        if (mask == 0) return 0;
        int bits = Integer.bitCount(mask);
        int shift = Integer.numberOfTrailingZeros(mask);
        int raw = (v & mask) >>> shift;
        if (bits >= 8) return raw >> (bits - 8);
        if (bits <= 0) return 0;
        return (raw * 255) / ((1 << bits) - 1);
    }

    /** UTF-16LE path list after a DROPFILES header ({@code pFiles}, {@code fWide}). */
    public static List<String> parseHdrop(byte[] data) {
        List<String> out = new ArrayList<>();
        if (data == null || data.length < 20) return out;
        ByteBuffer buf = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN);
        int pFiles = buf.getInt(0);
        int fWide = buf.getInt(16);
        int pos = pFiles > 0 && pFiles < data.length ? pFiles : 20;
        if (fWide != 0) {
            StringBuilder cur = new StringBuilder();
            while (pos + 1 < data.length) {
                int ch = (data[pos] & 0xFF) | ((data[pos + 1] & 0xFF) << 8);
                pos += 2;
                if (ch == 0) {
                    if (cur.length() == 0) break;
                    out.add(cur.toString());
                    cur.setLength(0);
                } else {
                    cur.append((char) ch);
                }
            }
        } else {
            StringBuilder cur = new StringBuilder();
            while (pos < data.length) {
                int ch = data[pos++] & 0xFF;
                if (ch == 0) {
                    if (cur.length() == 0) break;
                    out.add(cur.toString());
                    cur.setLength(0);
                } else {
                    cur.append((char) ch);
                }
            }
        }
        return out;
    }

    public static boolean isImagePath(String path) {
        if (path == null) return false;
        String n = path.toLowerCase(Locale.ROOT);
        return n.endsWith(".png") || n.endsWith(".jpg") || n.endsWith(".jpeg")
                || n.endsWith(".gif") || n.endsWith(".bmp") || n.endsWith(".webp")
                || n.endsWith(".tif") || n.endsWith(".tiff");
    }
}
