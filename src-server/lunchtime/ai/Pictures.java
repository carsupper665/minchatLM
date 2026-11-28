package lunchtime.ai;

import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageWriteParam;
import javax.imageio.ImageWriter;
import javax.imageio.stream.ImageOutputStream;

public final class Pictures {
    public static final class Saved {
        public final Path path;
        public final String mime;
        public final int width;
        public final int height;
        public final int bytes;
        /** 2.6.3: true when the original was over the limit and re-encoded. */
        public boolean compressed;
        public String note;
        public Saved(Path path, String mime, int width, int height, int bytes) {
            this.path = path;
            this.mime = mime;
            this.width = width;
            this.height = height;
            this.bytes = bytes;
        }
    }

    private Pictures() {}

    /** Effective per-image limit: min(transport/grok cap, admin maxImageBytes). See {@link lunchtime.ai.net.ImageFit}. */
    public static int limit() {
        int cfg = AiConfig.get().maxImageBytes;
        return cfg > 0 ? Math.min(cfg, lunchtime.ai.net.ImageFit.MAX_BYTES) : lunchtime.ai.net.ImageFit.MAX_BYTES;
    }

    /**
     * 2.6.3: save the original bytes in their own format (PNG stays PNG, no scaling, no JPEG) unless the
     * image is over {@link #limit()}; only then re-encode to just under it ({@link Saved#compressed}).
     * Name kept for callers; it no longer always compresses.
     */
    public static Saved compressAndSave(byte[] raw, String declaredMime, Path destNoExt) throws Exception {
        lunchtime.ai.net.ImageFit.Result r = lunchtime.ai.net.ImageFit.fit(raw, limit());
        Path dest = Path.of(destNoExt.toString() + "." + r.ext);
        Files.createDirectories(dest.getParent());
        Files.write(dest, r.data);
        Saved s = new Saved(dest, r.mime, r.width, r.height, r.data.length);
        s.compressed = r.compressed;
        s.note = r.note();
        return s;
    }

    /** Re-encode an already-compressed image as JPEG at most {@code maxBytes} (null if impossible). */
    public static byte[] shrinkJpeg(byte[] raw, int maxBytes) throws Exception {
        BufferedImage img = ImageIO.read(new ByteArrayInputStream(raw));
        if (img == null) return null;
        if (img.getType() != BufferedImage.TYPE_INT_RGB) img = scale(img, img.getWidth(), img.getHeight());
        return shrinkLoop(new BufferedImage[] {img}, maxBytes);
    }

    /** Lower quality, then scale down by 0.75 steps; holder[0] receives the final image. */
    static byte[] shrinkLoop(BufferedImage[] holder, int maxBytes) throws Exception {
        BufferedImage img = holder[0];
        for (int step = 0; step < 8; step++) {
            for (float q : new float[] {0.8f, 0.65f, 0.5f}) {
                byte[] out = jpeg(img, q);
                if (out.length <= maxBytes) { holder[0] = img; return out; }
            }
            int nw = Math.max(1, (int) (img.getWidth() * 0.75));
            int nh = Math.max(1, (int) (img.getHeight() * 0.75));
            if (nw < 64 || nh < 64) break;
            img = scale(img, nw, nh);
        }
        holder[0] = img;
        return null;
    }

    private static BufferedImage scale(BufferedImage src, int nw, int nh) {
        BufferedImage dst = new BufferedImage(nw, nh, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = dst.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
        g.drawImage(src, 0, 0, nw, nh, java.awt.Color.WHITE, null);
        g.dispose();
        return dst;
    }

    static byte[] jpeg(BufferedImage img, float quality) throws Exception {
        ImageWriter writer = ImageIO.getImageWritersByFormatName("jpeg").next();
        ImageWriteParam param = writer.getDefaultWriteParam();
        param.setCompressionMode(ImageWriteParam.MODE_EXPLICIT);
        param.setCompressionQuality(quality);
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        try (ImageOutputStream ios = ImageIO.createImageOutputStream(bos)) {
            writer.setOutput(ios);
            writer.write(null, new IIOImage(img, null, null), param);
        } finally {
            writer.dispose();
        }
        return bos.toByteArray();
    }
}
