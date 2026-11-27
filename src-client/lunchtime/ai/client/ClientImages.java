package lunchtime.ai.client;

import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageWriteParam;
import javax.imageio.ImageWriter;
import javax.imageio.stream.ImageOutputStream;

public final class ClientImages {
    public static final int MAX_EDGE = 1280;
    public static final int MAX_BYTES = 1_200_000;

    private ClientImages() {}

    public static ClientState.Attachment fromFile(Path path) {
        try {
            BufferedImage img = ImageIO.read(path.toFile());
            if (img == null) return null;
            return compress(img, path.getFileName().toString());
        } catch (Exception e) {
            LunchtimeAiClient.LOGGER.warn("[lunchtime-ai-client] read shot failed: {}", e.toString());
            return null;
        }
    }

    public static ClientState.Attachment compress(BufferedImage src, String name) {
        try {
            BufferedImage img = src;
            int w = img.getWidth();
            int h = img.getHeight();
            if (w > MAX_EDGE || h > MAX_EDGE) {
                double s = Math.min(MAX_EDGE / (double) w, MAX_EDGE / (double) h);
                int nw = Math.max(1, (int) Math.round(w * s));
                int nh = Math.max(1, (int) Math.round(h * s));
                BufferedImage scaled = new BufferedImage(nw, nh, BufferedImage.TYPE_INT_RGB);
                Graphics2D g = scaled.createGraphics();
                g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
                g.setColor(Color.WHITE);
                g.fillRect(0, 0, nw, nh);
                g.drawImage(img, 0, 0, nw, nh, null);
                g.dispose();
                img = scaled;
            }
            byte[] jpeg = jpeg(img, 0.85f);
            if (jpeg.length > MAX_BYTES) jpeg = jpeg(img, 0.6f);
            if (jpeg.length > MAX_BYTES) {
                LunchtimeAiClient.LOGGER.warn("[lunchtime-ai-client] image still too large: {}", jpeg.length);
                return null;
            }
            String outName = name;
            if (outName == null || outName.isBlank()) outName = "paste.jpg";
            if (!outName.toLowerCase().endsWith(".jpg") && !outName.toLowerCase().endsWith(".jpeg")) {
                int dot = outName.lastIndexOf('.');
                outName = (dot > 0 ? outName.substring(0, dot) : outName) + ".jpg";
            }
            return new ClientState.Attachment(outName, "image/jpeg", jpeg);
        } catch (Exception e) {
            LunchtimeAiClient.LOGGER.warn("[lunchtime-ai-client] compress failed: {}", e.toString());
            return null;
        }
    }

    static byte[] jpeg(BufferedImage img, float q) throws Exception {
        if (img.getType() != BufferedImage.TYPE_INT_RGB) {
            BufferedImage rgb = new BufferedImage(img.getWidth(), img.getHeight(), BufferedImage.TYPE_INT_RGB);
            Graphics2D g = rgb.createGraphics();
            g.setColor(Color.WHITE);
            g.fillRect(0, 0, img.getWidth(), img.getHeight());
            g.drawImage(img, 0, 0, null);
            g.dispose();
            img = rgb;
        }
        ImageWriter writer = ImageIO.getImageWritersByFormatName("jpeg").next();
        ImageWriteParam param = writer.getDefaultWriteParam();
        param.setCompressionMode(ImageWriteParam.MODE_EXPLICIT);
        param.setCompressionQuality(q);
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        try (ImageOutputStream ios = ImageIO.createImageOutputStream(bos)) {
            writer.setOutput(ios);
            writer.write(null, new IIOImage(img, null, null), param);
        } finally {
            writer.dispose();
        }
        return bos.toByteArray();
    }

    public static Path latestScreenshot(Path gameDir) {
        Path dir = gameDir.resolve("screenshots");
        if (!Files.isDirectory(dir)) return null;
        try (var stream = Files.list(dir)) {
            return stream
                    .filter(p -> {
                        String n = p.getFileName().toString().toLowerCase();
                        return n.endsWith(".png") || n.endsWith(".jpg") || n.endsWith(".jpeg");
                    })
                    .max((a, b) -> {
                        try {
                            return Files.getLastModifiedTime(a).compareTo(Files.getLastModifiedTime(b));
                        } catch (Exception e) {
                            return 0;
                        }
                    })
                    .orElse(null);
        } catch (Exception e) {
            return null;
        }
    }
}
