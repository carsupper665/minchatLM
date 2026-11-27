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
        public Saved(Path path, String mime, int width, int height, int bytes) {
            this.path = path;
            this.mime = mime;
            this.width = width;
            this.height = height;
            this.bytes = bytes;
        }
    }

    private Pictures() {}

    public static Saved compressAndSave(byte[] raw, String declaredMime, Path destNoExt) throws Exception {
        BufferedImage img = ImageIO.read(new ByteArrayInputStream(raw));
        if (img == null) throw new IllegalArgumentException("無法解讀圖片（不是 PNG/JPEG/GIF/WebP）。");
        int max = AiConfig.get().maxImageDimension;
        int w = img.getWidth();
        int h = img.getHeight();
        if (w > max || h > max) {
            double s = Math.min(max / (double) w, max / (double) h);
            int nw = Math.max(1, (int) Math.round(w * s));
            int nh = Math.max(1, (int) Math.round(h * s));
            BufferedImage scaled = new BufferedImage(nw, nh, BufferedImage.TYPE_INT_RGB);
            Graphics2D g = scaled.createGraphics();
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
            g.drawImage(img, 0, 0, nw, nh, null);
            g.dispose();
            img = scaled;
            w = nw;
            h = nh;
        } else if (img.getType() != BufferedImage.TYPE_INT_RGB) {
            BufferedImage rgb = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
            Graphics2D g = rgb.createGraphics();
            g.drawImage(img, 0, 0, w, h, java.awt.Color.WHITE, null);
            g.dispose();
            img = rgb;
        }
        // Prefer JPEG for photos; keep PNG if source was mostly graphics and small.
        boolean wantPng = declaredMime != null && declaredMime.toLowerCase(Locale.ROOT).contains("png") && raw.length < 200_000;
        Path dest;
        String mime;
        byte[] out;
        if (wantPng) {
            dest = Path.of(destNoExt.toString() + ".png");
            mime = "image/png";
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            ImageIO.write(img, "png", bos);
            out = bos.toByteArray();
        } else {
            dest = Path.of(destNoExt.toString() + ".jpg");
            mime = "image/jpeg";
            out = jpeg(img, 0.85f);
        }
        if (out.length > AiConfig.get().maxImageBytes) {
            out = jpeg(img, 0.65f);
            dest = Path.of(destNoExt.toString() + ".jpg");
            mime = "image/jpeg";
        }
        if (out.length > AiConfig.get().maxImageBytes) {
            throw new IllegalArgumentException("壓縮後圖片仍超過上限 " + AiConfig.get().maxImageBytes + " bytes。");
        }
        Files.createDirectories(dest.getParent());
        Files.write(dest, out);
        return new Saved(dest, mime, w, h, out.length);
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
