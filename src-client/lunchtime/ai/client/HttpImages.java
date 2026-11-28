package lunchtime.ai.client;

import com.mojang.blaze3d.platform.NativeImage;
import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.resources.ResourceLocation;

/** Downloads https images for Markdown, with a size cap. Never follows to http. */
public final class HttpImages {
    public static final class Entry {
        public final ResourceLocation loc;
        public final int w;
        public final int h;
        public volatile boolean failed;
        public Entry(ResourceLocation loc, int w, int h) {
            this.loc = loc;
            this.w = w;
            this.h = h;
        }
    }

    private static final int MAX_BYTES = 2_000_000;
    private static final Map<String, Entry> CACHE = new ConcurrentHashMap<>();
    private static final HttpClient HTTP = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(8))
            .followRedirects(HttpClient.Redirect.NORMAL)
            .build();
    private static int seq;
    private static final AtomicInteger VERSION = new AtomicInteger();

    private HttpImages() {}

    /** Bumped when a download finishes or fails so the chat can relayout at the real height. */
    public static int version() { return VERSION.get(); }

    public static Entry get(String url) {
        if (url == null || url.isBlank()) return null;
        Entry existing = CACHE.get(url);
        if (existing != null) return existing;
        if (!url.startsWith("https://")) return fail(url);
        Entry placeholder = new Entry(null, 0, 0);
        if (CACHE.putIfAbsent(url, placeholder) != null) return CACHE.get(url);
        Thread t = new Thread(() -> download(url), "lunchtime-ai-img");
        t.setDaemon(true);
        t.start();
        return placeholder;
    }

    private static void download(String url) {
        try {
            HttpRequest req = HttpRequest.newBuilder(URI.create(url))
                    .timeout(Duration.ofSeconds(12))
                    .header("User-Agent", "LunchtimeAI/2.1")
                    .GET()
                    .build();
            HttpResponse<byte[]> res = HTTP.send(req, HttpResponse.BodyHandlers.ofByteArray());
            if (res.statusCode() / 100 != 2 || res.body() == null) {
                LunchtimeAiClient.LOGGER.info("[lunchtime-ai-client] image HTTP {}: {}", res.statusCode(), url);
                fail(url);
                return;
            }
            byte[] body = res.body();
            if (body.length > MAX_BYTES) {
                LunchtimeAiClient.LOGGER.warn("[lunchtime-ai-client] image too large: {} {}", url, body.length);
                fail(url);
                return;
            }
            NativeImage ni;
            try (InputStream in = new ByteArrayInputStream(body)) {
                ni = NativeImage.read(in);
            }
            Minecraft.getInstance().execute(() -> {
                try {
                    DynamicTexture tex = new DynamicTexture(ni);
                    tex.setFilter(true, false);
                    ResourceLocation loc = Minecraft.getInstance().getTextureManager()
                            .register("lunchtime_ai/http_" + (++seq), tex);
                    CACHE.put(url, new Entry(loc, ni.getWidth(), ni.getHeight()));
                    VERSION.incrementAndGet();
                } catch (Exception e) {
                    ni.close();
                    fail(url);
                }
            });
        } catch (Exception e) {
            LunchtimeAiClient.LOGGER.info("[lunchtime-ai-client] image fetch failed: {} {}", url, e.toString());
            fail(url);
        }
    }

    private static Entry fail(String url) {
        Entry e = new Entry(null, 0, 0);
        e.failed = true;
        CACHE.put(url, e);
        VERSION.incrementAndGet();
        return e;
    }
}
