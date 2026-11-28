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
    /** 2.6.3: originals are sent as-is; see {@link lunchtime.ai.net.ImageFit} for how the limit was measured. */
    public static final int MAX_BYTES = lunchtime.ai.net.ImageFit.MAX_BYTES;

    private ClientImages() {}

    /** min(transport/grok cap, the server's maxImageBytes when the status JSON carries one). */
    public static int limit() {
        int lim = MAX_BYTES;
        try {
            com.google.gson.JsonObject o = com.google.gson.JsonParser.parseString(ClientState.statusJson).getAsJsonObject();
            if (o.has("maxImageBytes")) {
                int srv = o.get("maxImageBytes").getAsInt();
                if (srv > 0) lim = Math.min(lim, srv);
            }
        } catch (Throwable ignored) {}
        return lim;
    }

    /** Screenshot / file: original bytes unless over {@link #limit()}. */
    public static ClientState.Attachment fromFile(Path path) {
        try {
            byte[] raw = Files.readAllBytes(path);
            lunchtime.ai.net.ImageFit.Result r = lunchtime.ai.net.ImageFit.fit(raw, limit());
            return attachment(r, path.getFileName().toString());
        } catch (Exception e) {
            LunchtimeAiClient.LOGGER.warn("[lunchtime-ai-client] read shot failed: {}", e.toString());
            return null;
        }
    }

    /** Clipboard bitmap: lossless PNG unless over {@link #limit()}, then JPEG/scaled to just fit. */
    public static ClientState.Attachment compress(BufferedImage src, String name) {
        try {
            return attachment(lunchtime.ai.net.ImageFit.fitImage(src, limit()), name);
        } catch (Exception e) {
            LunchtimeAiClient.LOGGER.warn("[lunchtime-ai-client] image encode failed: {}", e.toString());
            return null;
        }
    }

    static ClientState.Attachment attachment(lunchtime.ai.net.ImageFit.Result r, String name) {
        String outName = name == null || name.isBlank() ? "paste." + r.ext : name;
        int dot = outName.lastIndexOf('.');
        outName = (dot > 0 ? outName.substring(0, dot) : outName) + "." + r.ext;
        ClientState.Attachment a = new ClientState.Attachment(outName, r.mime, r.data);
        a.note = r.note();
        if (a.note != null) {
            LunchtimeAiClient.LOGGER.info("[lunchtime-ai-client] {} ({} -> {} bytes)", a.note, r.originalBytes, r.data.length);
        }
        return a;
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
