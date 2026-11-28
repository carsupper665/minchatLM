package lunchtime.ai.client;

import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;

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
