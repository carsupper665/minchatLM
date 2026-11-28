package lunchtime.ai.net;

import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.util.Iterator;
import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.ImageWriteParam;
import javax.imageio.ImageWriter;
import javax.imageio.stream.ImageInputStream;
import javax.imageio.stream.ImageOutputStream;

/**
 * 2.6.3: images go out as the original bytes; they are only re-encoded when they exceed the limit.
 *
 * <p>Limit = min(transport cap, what grok ACP accepts):
 * <ul>
 *   <li>Transport: an image travels as at most 256 chunks of {@link #MAX_CHUNK} (ImageInbox rejects
 *       total &gt; 256), i.e. 256 × 28 000 = <b>7 168 000 bytes</b>.</li>
 *   <li>grok ACP, measured 2026-11-29 with grok 1.0.92 + a mock model API (ACP driver, raw
 *       stdio): session/prompt image blocks of 6.4 MB, 8.0 MB, 11.0 MB, 16.0 MB and
 *       22.0 MB PNG were all accepted (stopReason end_turn); grok itself re-encodes to ≈1551 px JPEG
 *       (≈1.3 MB) before calling the model API. So grok's limit is &gt; 22 MB.</li>
 * </ul>
 * The smaller one is the transport cap, so {@link #MAX_BYTES} = 7 168 000. A server admin may set a lower
 * {@code maxImageBytes}; callers pass the effective limit.
 */
public final class ImageFit {
    public static final int MAX_CHUNK = 28000;
    public static final int MAX_BYTES = 256 * MAX_CHUNK;

    public static final class Result {
        public final byte[] data;
        public final String mime;
        public final String ext;
        public final int width;
        public final int height;
        public final boolean compressed;
        public final int originalBytes;
        Result(byte[] data, String mime, String ext, int width, int height, boolean compressed, int originalBytes) {
            this.data = data;
            this.mime = mime;
            this.ext = ext;
            this.width = width;
            this.height = height;
            this.compressed = compressed;
            this.originalBytes = originalBytes;
        }
        /** Player-facing note, null when the original was kept. */
        public String note() {
            if (!compressed) return null;
            return "圖片 " + mb(originalBytes) + " 超過上限，已壓縮為 " + mb(data.length) + "（" + width + "×" + height + " JPEG）";
        }
    }

    private ImageFit() {}

    public static String mb(long bytes) {
        return String.format(java.util.Locale.ROOT, "%.1f MB", bytes / 1_000_000.0);
    }

    /** Magic-byte sniff. */
    public static String sniff(byte[] b) {
        if (b == null || b.length < 12) return null;
        if ((b[0] & 0xff) == 0x89 && b[1] == 'P' && b[2] == 'N' && b[3] == 'G') return "image/png";
        if ((b[0] & 0xff) == 0xFF && (b[1] & 0xff) == 0xD8) return "image/jpeg";
        if (b[0] == 'G' && b[1] == 'I' && b[2] == 'F') return "image/gif";
        if (b[0] == 'R' && b[1] == 'I' && b[2] == 'F' && b[3] == 'F' && b[8] == 'W' && b[9] == 'E' && b[10] == 'B' && b[11] == 'P') return "image/webp";
        return null;
    }

    public static String ext(String mime) {
        if (mime == null) return "png";
        return switch (mime) {
            case "image/jpeg" -> "jpg";
            case "image/gif" -> "gif";
            case "image/webp" -> "webp";
            default -> "png";
        };
    }

    /** Width/height from the header only (no full decode); null when ImageIO has no reader. */
    public static int[] dims(byte[] raw) {
        try (ImageInputStream in = ImageIO.createImageInputStream(new ByteArrayInputStream(raw))) {
            if (in == null) return null;
            Iterator<ImageReader> it = ImageIO.getImageReaders(in);
            if (!it.hasNext()) return null;
            ImageReader r = it.next();
            try {
                r.setInput(in, true, true);
                return new int[] {r.getWidth(0), r.getHeight(0)};
            } finally {
                r.dispose();
            }
        } catch (Exception e) {
            return null;
        }
    }

    /**
     * Encoded bytes (file, upload): returned unchanged when within {@code limit} and a known image
     * format; otherwise decoded and re-encoded to just under the limit.
     */
    public static Result fit(byte[] raw, int limit) throws Exception {
        if (raw == null || raw.length == 0) throw new IllegalArgumentException("空的圖片。");
        String mime = sniff(raw);
        if (mime == null) throw new IllegalArgumentException("無法解讀圖片（不是 PNG/JPEG/GIF/WebP）。");
        int[] wh = dims(raw);
        if (raw.length <= limit) {
            if (wh == null && !"image/webp".equals(mime)) throw new IllegalArgumentException("無法解讀圖片。");
            return new Result(raw, mime, ext(mime), wh == null ? 0 : wh[0], wh == null ? 0 : wh[1], false, raw.length);
        }
        BufferedImage img = ImageIO.read(new ByteArrayInputStream(raw));
        if (img == null) throw new IllegalArgumentException("圖片超過上限且無法解碼壓縮（" + mime + "）。");
        return shrink(img, limit, raw.length);
    }

    /** Decoded bitmap (clipboard): lossless PNG when it fits, otherwise re-encoded to fit. */
    public static Result fitImage(BufferedImage img, int limit) throws Exception {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        ImageIO.write(img, "png", bos);
        byte[] png = bos.toByteArray();
        if (png.length <= limit) return new Result(png, "image/png", "png", img.getWidth(), img.getHeight(), false, png.length);
        return shrink(img, limit, png.length);
    }

    /** JPEG at full size first, then scale by √(limit/size) steps until it fits. */
    static Result shrink(BufferedImage src, int limit, int originalBytes) throws Exception {
        BufferedImage img = rgb(src, src.getWidth(), src.getHeight());
        for (int step = 0; step < 12; step++) {
            for (float q : new float[] {0.92f, 0.85f, 0.75f}) {
                byte[] out = jpeg(img, q);
                if (out.length <= limit) return new Result(out, "image/jpeg", "jpg", img.getWidth(), img.getHeight(), true, originalBytes);
                if (q == 0.75f) {
                    double s = Math.sqrt(limit / (double) out.length) * 0.95;
                    s = Math.min(0.9, Math.max(0.3, s));
                    int nw = Math.max(1, (int) (img.getWidth() * s));
                    int nh = Math.max(1, (int) (img.getHeight() * s));
                    if (nw < 32 || nh < 32) throw new IllegalArgumentException("圖片無法壓縮到上限 " + mb(limit) + " 內。");
                    img = rgb(img, nw, nh);
                }
            }
        }
        throw new IllegalArgumentException("圖片無法壓縮到上限 " + mb(limit) + " 內。");
    }

    private static BufferedImage rgb(BufferedImage src, int w, int h) {
        if (src.getType() == BufferedImage.TYPE_INT_RGB && src.getWidth() == w && src.getHeight() == h) return src;
        BufferedImage dst = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = dst.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
        g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
        g.drawImage(src, 0, 0, w, h, Color.WHITE, null);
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
