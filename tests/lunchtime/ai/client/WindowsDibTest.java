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
