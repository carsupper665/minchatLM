package lunchtime.ai;

import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import javax.imageio.ImageIO;
import lunchtime.ai.net.ImageFit;

/**
 * 2.6.3 (H): originals untouched unless over the limit.
 * usage: ImageFitTest [shot-4k.png] [noise-8mb.png]
 */
public final class ImageFitTest {
    static int fails;
    static void check(boolean ok, String what) {
        System.out.println((ok ? "ok   " : "FAIL ") + what);
        if (!ok) fails++;
    }

    public static void main(String[] args) throws Exception {
        check(ImageFit.MAX_BYTES == 7_168_000, "limit = 256 x MAX_CHUNK = 7168000");

        // small PNG: byte-identical, stays PNG
        BufferedImage small = new BufferedImage(64, 48, BufferedImage.TYPE_INT_ARGB);
        for (int y = 0; y < 48; y++) for (int x = 0; x < 64; x++) small.setRGB(x, y, 0x80000000 | (x * 4 << 16) | (y * 5 << 8));
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        ImageIO.write(small, "png", bos);
        byte[] png = bos.toByteArray();
        ImageFit.Result r = ImageFit.fit(png, ImageFit.MAX_BYTES);
        check(r.data == png || Arrays.equals(r.data, png), "small PNG bytes unchanged");
        check("image/png".equals(r.mime) && !r.compressed && r.note() == null && r.width == 64 && r.height == 48, "small PNG keeps format, no note, dims 64x48");

        // small JPEG unchanged too
        bos = new ByteArrayOutputStream();
        BufferedImage rgb = new BufferedImage(64, 48, BufferedImage.TYPE_INT_RGB);
        ImageIO.write(rgb, "jpeg", bos);
        byte[] jpg = bos.toByteArray();
        r = ImageFit.fit(jpg, ImageFit.MAX_BYTES);
        check(Arrays.equals(r.data, jpg) && "image/jpeg".equals(r.mime), "small JPEG bytes unchanged");

        // server save path: same bytes on disk, .png extension
        Path tmp = Files.createTempDirectory("imgfit");
        Pictures.Saved saved = Pictures.compressAndSave(png, "image/png", tmp.resolve("a"));
        check(saved.path.toString().endsWith(".png") && Arrays.equals(Files.readAllBytes(saved.path), png) && !saved.compressed,
                "Pictures.compressAndSave small PNG -> identical .png file");

        // clipboard bitmap: lossless PNG
        r = ImageFit.fitImage(small, ImageFit.MAX_BYTES);
        BufferedImage back = ImageIO.read(new ByteArrayInputStream(r.data));
        boolean same = back.getWidth() == 64 && back.getHeight() == 48;
        for (int y = 0; same && y < 48; y++) for (int x = 0; same && x < 64; x++) same = back.getRGB(x, y) == small.getRGB(x, y);
        check(same && "image/png".equals(r.mime) && !r.compressed, "clipboard bitmap -> lossless PNG (pixels equal)");

        // garbage rejected
        try { ImageFit.fit(new byte[100], ImageFit.MAX_BYTES); check(false, "garbage rejected"); }
        catch (IllegalArgumentException e) { check(true, "garbage rejected: " + e.getMessage()); }

        if (args.length > 0) {
            byte[] shot = Files.readAllBytes(Path.of(args[0]));
            long t0 = System.nanoTime();
            r = ImageFit.fit(shot, ImageFit.MAX_BYTES);
            check(Arrays.equals(r.data, shot) && !r.compressed && "image/png".equals(r.mime),
                    "4K screenshot " + shot.length + " B (< limit) sent as original PNG " + r.width + "x" + r.height
                            + " in " + (System.nanoTime() - t0) / 1_000_000 + " ms");
            int lower = 2_000_000; // e.g. an admin maxImageBytes
            t0 = System.nanoTime();
            r = ImageFit.fit(shot, lower);
            check(r.compressed && r.data.length <= lower && r.data.length > lower / 3 && "image/jpeg".equals(r.mime) && r.note() != null,
                    "4K screenshot over a 2,000,000 B limit -> " + r.data.length + " B " + r.width + "x" + r.height + " JPEG, note=" + r.note()
                            + " (" + (System.nanoTime() - t0) / 1_000_000 + " ms)");
        }
        if (args.length > 1) {
            byte[] big = Files.readAllBytes(Path.of(args[1]));
            long t0 = System.nanoTime();
            r = ImageFit.fit(big, ImageFit.MAX_BYTES);
            check(big.length > ImageFit.MAX_BYTES && r.compressed && r.data.length <= ImageFit.MAX_BYTES && r.data.length > ImageFit.MAX_BYTES / 3,
                    "over-limit image " + big.length + " B -> " + r.data.length + " B " + r.width + "x" + r.height + " " + r.mime
                            + ", note=" + r.note() + " (" + (System.nanoTime() - t0) / 1_000_000 + " ms)");
        }
        System.out.println(fails == 0 ? "ImageFitTest ok" : "ImageFitTest FAILED " + fails);
        if (fails > 0) System.exit(1);
    }
}
