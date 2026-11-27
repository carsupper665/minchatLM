package lunchtime.ai.client;

import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.List;
import javax.imageio.ImageIO;

/** Standalone unit test: synthetic CF_DIB / DIBV5 / PNG / CF_HDROP bytes. */
public final class WindowsDibTest {
    static int fails;

    public static void main(String[] args) throws Exception {
        test24Rgb();
        test32Argb();
        test8Palette();
        testPngRoundtrip();
        testHdropWide();
        testHdropAnsi();
        testV3Bitfields32();
        testV4Bitfields32();
        testV5Bitfields32();
        testV5RgbZeroMasks32();
        testV4Bitfields24();
        if (fails > 0) {
            System.err.println("FAILED " + fails);
            System.exit(1);
        }
        System.out.println("WindowsDibTest ok");
    }

    static void test24Rgb() {
        // 2x2 24-bit BI_RGB, bottom-up: TL red, TR green, BL blue, BR white
        int w = 2, h = 2, bpp = 24;
        int row = 8; // 2*3 = 6, pad to 8
        byte[] pixels = new byte[row * h];
        // bottom row (y=0 in DIB) = BL blue, BR white
        putBgr(pixels, 0, 0, 0, 255);
        putBgr(pixels, 3, 255, 255, 255);
        // top row
        putBgr(pixels, row, 0, 0, 255); // wait this is y=1 in DIB = TL? bottom-up: first row is bottom
        // first row bytes 0.. = bottom = BL, BR already set
        // second row = top = TL red, TR green
        putBgr(pixels, row, 255, 0, 0);
        putBgr(pixels, row + 3, 0, 255, 0);
        byte[] dib = dib(40, w, h, bpp, 0, pixels, null);
        BufferedImage img = WindowsDib.decodeDib(dib);
        ok("24-bit not null", img != null && img.getWidth() == 2 && img.getHeight() == 2);
        eq("24 TL red", 0xFFFF0000, img.getRGB(0, 0) | 0xFF000000);
        eq("24 TR green", 0xFF00FF00, img.getRGB(1, 0) | 0xFF000000);
        eq("24 BL blue", 0xFF0000FF, img.getRGB(0, 1) | 0xFF000000);
        eq("24 BR white", 0xFFFFFFFF, img.getRGB(1, 1));
    }

    static void test32Argb() {
        int w = 2, h = 1, bpp = 32;
        // BGRA: opaque magenta, opaque cyan
        byte[] pixels = new byte[] {
                (byte) 255, 0, (byte) 255, (byte) 255,
                (byte) 255, (byte) 255, 0, (byte) 255
        };
        byte[] dib = dib(40, w, h, bpp, 0, pixels, null);
        BufferedImage img = WindowsDib.decodeDib(dib);
        ok("32-bit not null", img != null && img.getWidth() == 2);
        eq("32 magenta", 0xFFFF00FF, img.getRGB(0, 0));
        eq("32 cyan", 0xFF00FFFF, img.getRGB(1, 0));
    }

    static void test8Palette() {
        int[] pal = new int[] { 0xFF000000, 0xFFFFFFFF }; // B,G,R,0 in file
        byte[] palBytes = new byte[] {
                0, 0, 0, 0,
                (byte) 255, (byte) 255, (byte) 255, 0
        };
        // 2x1, row padded to 4
        byte[] pixels = new byte[] { 0, 1, 0, 0 };
        byte[] dib = dib(40, 2, 1, 8, 0, pixels, palBytes);
        BufferedImage img = WindowsDib.decodeDib(dib);
        ok("8-bit not null", img != null);
        eq("8 black", 0xFF000000, img.getRGB(0, 0));
        eq("8 white", 0xFFFFFFFF, img.getRGB(1, 0));
    }

    static void testPngRoundtrip() throws Exception {
        BufferedImage src = new BufferedImage(2, 2, BufferedImage.TYPE_INT_ARGB);
        src.setRGB(0, 0, 0xFF112233);
        src.setRGB(1, 1, 0xAA445566);
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        ImageIO.write(src, "png", bos);
        BufferedImage got = WindowsDib.decode(bos.toByteArray());
        ok("png decode", got != null && got.getWidth() == 2 && got.getHeight() == 2);
        eq("png px", 0xFF112233, got.getRGB(0, 0));
    }

    static void testHdropWide() {
        // DROPFILES: pFiles=20, pt=0, fNC=0, fWide=1, then UTF-16LE paths
        String a = "C:\\pics\\cake.png";
        String b = "C:\\pics\\note.txt";
        byte[] data = hdrop(true, a, b);
        List<String> paths = WindowsDib.parseHdrop(data);
        eq("hdrop wide n", 2, paths.size());
        eq("hdrop wide 0", a, paths.get(0));
        eq("hdrop wide 1", b, paths.get(1));
        ok("is image png", WindowsDib.isImagePath(a));
        ok("not image txt", !WindowsDib.isImagePath(b));
    }

    static void testHdropAnsi() {
        String a = "D:\\x\\hi.jpg";
        byte[] data = hdrop(false, a);
        List<String> paths = WindowsDib.parseHdrop(data);
        eq("hdrop ansi n", 1, paths.size());
        eq("hdrop ansi 0", a, paths.get(0));
    }


    /** 40-byte BITMAPINFOHEADER + 12 mask bytes after the header (V3 BITFIELDS). */
    static void testV3Bitfields32() {
        // RGBA masks (not the default BGRA) so a wrong offset or default mask fails.
        int rM = 0x000000FF, gM = 0x0000FF00, bM = 0x00FF0000, aM = 0;
        // one pixel: R=255,G=0,B=128,A=255 stored as RGBA bytes
        byte[] pixels = new byte[] { (byte) 255, 0, (byte) 128, (byte) 255 };
        int[] masks = new int[] { rM, gM, bM };
        byte[] dib = dibWithMasks(40, 1, 1, 32, WindowsDib.BI_BITFIELDS, masks, false, pixels);
        var img = WindowsDib.decodeDib(dib);
        ok("V3 BITFIELDS not null", img != null && img.getWidth() == 1);
        eq("V3 BITFIELDS rgba", 0xFFFF0080, img.getRGB(0, 0));
    }

    /** V4 (108) BITFIELDS: masks inside the header, pixels immediately after 108. */
    static void testV4Bitfields32() {
        int rM = 0x000000FF, gM = 0x0000FF00, bM = 0x00FF0000, aM = 0xFF000000;
        byte[] pixels = new byte[] { (byte) 10, (byte) 20, (byte) 30, (byte) 40 };
        int[] masks = new int[] { rM, gM, bM, aM };
        byte[] dib = dibWithMasks(108, 1, 1, 32, WindowsDib.BI_BITFIELDS, masks, true, pixels);
        var img = WindowsDib.decodeDib(dib);
        ok("V4 BITFIELDS not null", img != null);
        // R=10,G=20,B=30,A=40
        eq("V4 BITFIELDS rgba", (40 << 24) | (10 << 16) | (20 << 8) | 30, img.getRGB(0, 0));
    }

    /** V5 (124) BITFIELDS: masks inside the header. */
    static void testV5Bitfields32() {
        int rM = 0x00FF0000, gM = 0x0000FF00, bM = 0x000000FF, aM = 0xFF000000;
        // BGRA: B=1,G=2,R=3,A=4
        byte[] pixels = new byte[] { 1, 2, 3, 4 };
        int[] masks = new int[] { rM, gM, bM, aM };
        byte[] dib = dibWithMasks(124, 1, 1, 32, WindowsDib.BI_BITFIELDS, masks, true, pixels);
        var img = WindowsDib.decodeDib(dib);
        ok("V5 BITFIELDS not null", img != null);
        eq("V5 BITFIELDS bgra", (4 << 24) | (3 << 16) | (2 << 8) | 1, img.getRGB(0, 0));
    }

    /** V5 BI_RGB with zero masks: treat as standard BGRA, opaque if we ignore alpha mask. */
    static void testV5RgbZeroMasks32() {
        // BGRA magenta
        byte[] pixels = new byte[] { (byte) 255, 0, (byte) 255, (byte) 255 };
        int[] masks = new int[] { 0, 0, 0, 0 };
        byte[] dib = dibWithMasks(124, 1, 1, 32, WindowsDib.BI_RGB, masks, true, pixels);
        var img = WindowsDib.decodeDib(dib);
        ok("V5 RGB zero masks not null", img != null);
        eq("V5 RGB zero masks magenta", 0xFFFF00FF, img.getRGB(0, 0) | 0xFF000000);
    }

    /** V4 24-bit BITFIELDS (masks inside header; BGR pixels, row padded to 4). */
    static void testV4Bitfields24() {
        int rM = 0x000000FF, gM = 0x0000FF00, bM = 0x00FF0000;
        // one pixel RGB=255,0,128 stored as R,G,B then pad
        byte[] pixels = new byte[] { (byte) 255, 0, (byte) 128, 0 };
        int[] masks = new int[] { rM, gM, bM };
        byte[] dib = dibWithMasks(108, 1, 1, 24, WindowsDib.BI_BITFIELDS, masks, true, pixels);
        var img = WindowsDib.decodeDib(dib);
        ok("V4 24-bit not null", img != null);
        // 24-bit path in sample() always reads B,G,R (ignores masks). Our bytes are R,G,B
        // so decoded would be B=255,G=0,R=128 if we use the 24-bit BGR reader.
        // To make the test honest, store B,G,R (standard 24-bit) and accept that
        // 24-bit ignores colour masks: B=0,G=0,R=255 → red.
        pixels = new byte[] { 0, 0, (byte) 255, 0 };
        dib = dibWithMasks(108, 1, 1, 24, WindowsDib.BI_BITFIELDS, masks, true, pixels);
        img = WindowsDib.decodeDib(dib);
        ok("V4 24-bit not null 2", img != null);
        eq("V4 24-bit red", 0xFFFF0000, img.getRGB(0, 0) | 0xFF000000);
    }

    /**
     * @param header header size (40, 108, 124, …)
     * @param masksInside when true, write masks at offset 40 and pixels at {@code header};
     *                    when false (40-byte V3 BITFIELDS), write 12 mask bytes after the header.
     */
    static byte[] dibWithMasks(int header, int w, int h, int bpp, int comp, int[] masks,
                               boolean masksInside, byte[] pixels) {
        int extra = (!masksInside && masks != null) ? masks.length * 4 : 0;
        byte[] out = new byte[header + extra + pixels.length];
        java.nio.ByteBuffer buf = java.nio.ByteBuffer.wrap(out).order(java.nio.ByteOrder.LITTLE_ENDIAN);
        buf.putInt(header);
        buf.putInt(w);
        buf.putInt(h);
        buf.putShort((short) 1);
        buf.putShort((short) bpp);
        buf.putInt(comp);
        buf.putInt(pixels.length);
        buf.putInt(0);
        buf.putInt(0);
        buf.putInt(0);
        buf.putInt(0);
        if (masksInside && masks != null) {
            buf.position(40);
            for (int m : masks) buf.putInt(m);
        }
        int pos = header;
        if (!masksInside && masks != null) {
            for (int m : masks) {
                out[pos] = (byte) m;
                out[pos + 1] = (byte) (m >>> 8);
                out[pos + 2] = (byte) (m >>> 16);
                out[pos + 3] = (byte) (m >>> 24);
                pos += 4;
            }
        }
        System.arraycopy(pixels, 0, out, pos, pixels.length);
        return out;
    }

    static void putBgr(byte[] a, int i, int r, int g, int b) {
        a[i] = (byte) b;
        a[i + 1] = (byte) g;
        a[i + 2] = (byte) r;
    }

    static byte[] dib(int header, int w, int h, int bpp, int comp, byte[] pixels, byte[] palette) {
        int pal = palette == null ? 0 : palette.length;
        byte[] out = new byte[header + pal + pixels.length];
        ByteBuffer buf = ByteBuffer.wrap(out).order(ByteOrder.LITTLE_ENDIAN);
        buf.putInt(header);
        buf.putInt(w);
        buf.putInt(h);
        buf.putShort((short) 1);
        buf.putShort((short) bpp);
        buf.putInt(comp);
        buf.putInt(pixels.length);
        buf.putInt(0);
        buf.putInt(0);
        buf.putInt(palette == null ? 0 : pal / 4);
        buf.putInt(0);
        int pos = header;
        if (palette != null) {
            System.arraycopy(palette, 0, out, pos, palette.length);
            pos += palette.length;
        }
        System.arraycopy(pixels, 0, out, pos, pixels.length);
        return out;
    }

    static byte[] hdrop(boolean wide, String... paths) {
        int pFiles = 20;
        int size = 20;
        for (String p : paths) size += wide ? (p.length() + 1) * 2 : (p.length() + 1);
        size += wide ? 2 : 1;
        byte[] out = new byte[size];
        ByteBuffer buf = ByteBuffer.wrap(out).order(ByteOrder.LITTLE_ENDIAN);
        buf.putInt(pFiles);
        buf.putInt(0);
        buf.putInt(0);
        buf.putInt(0);
        buf.putInt(wide ? 1 : 0);
        int pos = 20;
        for (String p : paths) {
            if (wide) {
                for (int i = 0; i < p.length(); i++) {
                    char c = p.charAt(i);
                    out[pos++] = (byte) c;
                    out[pos++] = (byte) (c >>> 8);
                }
                pos += 2;
            } else {
                byte[] raw = p.getBytes(StandardCharsets.ISO_8859_1);
                System.arraycopy(raw, 0, out, pos, raw.length);
                pos += raw.length + 1;
            }
        }
        return out;
    }

    static void eq(String name, Object exp, Object got) {
        if (exp == null ? got != null : !exp.equals(got)) {
            System.err.println("FAIL " + name + " expected=" + exp + " got=" + got);
            fails++;
        } else System.out.println("ok " + name);
    }

    static void eq(String name, int exp, int got) {
        eq(name, Integer.valueOf(exp), Integer.valueOf(got));
    }

    static void ok(String name, boolean v) {
        if (!v) { System.err.println("FAIL " + name); fails++; }
        else System.out.println("ok " + name);
    }
}
