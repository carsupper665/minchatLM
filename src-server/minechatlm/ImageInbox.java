package minechatlm;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import minechatlm.net.ImageFit;

/** Assembles chunked image uploads per (player, requestId). */
public final class ImageInbox {
    record ReceivedImage(byte[][] parts, String mime) {}

    private static final class Assembly {
        final int total;
        final String mime;
        final byte[][] parts;
        final long started = System.currentTimeMillis();
        int got;

        Assembly(int total, String mime) {
            this.total = total;
            this.mime = mime == null ? "image/jpeg" : mime;
            this.parts = new byte[total][];
        }
        boolean add(int index, byte[] data) {
            if (index < 0 || index >= total || data == null) return false;
            if (parts[index] == null) {
                parts[index] = data;
                got++;
            }
            return got == total;
        }
    }

    private static final Map<String, Assembly> MAP = new HashMap<>();

    private ImageInbox() {}

    private static String key(UUID player, int requestId, int imageSlot) {
        return player + ":" + requestId + ":" + imageSlot;
    }

    /** Takes ownership of the packet's bytes. Returns true when the slot is complete. */
    public static synchronized boolean put(UUID player, int requestId, int imageSlot, int index, int total, String mime, byte[] data) {
        if (total < 1 || total > 256) throw new IllegalArgumentException("bad chunk total");
        if (data != null && data.length > ImageFit.MAX_CHUNK) {
            throw new IllegalArgumentException("chunk too large");
        }
        String k = key(player, requestId, imageSlot);
        if (!MAP.containsKey(k)) {
            // 2.6.3: bound memory per player (8 images × 256 chunks max in flight).
            evictOld();
            String prefix = player + ":";
            long mine = MAP.keySet().stream().filter(x -> x.startsWith(prefix)).count();
            if (mine >= 8) throw new IllegalArgumentException("too many images in flight");
        }
        Assembly a = MAP.compute(k, (kk, old) -> {
            if (old == null || old.total != total) return new Assembly(total, mime);
            return old;
        });
        return a.add(index, data);
    }

    /** Transfers complete images in slot order and clears the whole request even if a slot is missing. */
    static synchronized List<ReceivedImage> take(UUID player, int requestId, int imageCount) {
        List<ReceivedImage> images = new ArrayList<>();
        try {
            for (int slot = 0; slot < imageCount; slot++) {
                Assembly a = MAP.remove(key(player, requestId, slot));
                if (a == null || a.got != a.total) {
                    throw new IllegalArgumentException("圖片尚未傳完（第 " + (slot + 1) + " 張）。");
                }
                images.add(new ReceivedImage(a.parts, a.mime));
            }
            return images;
        } finally {
            clear(player, requestId);
        }
    }

    public static synchronized void clear(UUID player, int requestId) {
        String prefix = player + ":" + requestId + ":";
        MAP.keySet().removeIf(k -> k.startsWith(prefix));
    }

    public static synchronized void clearAll() {
        MAP.clear();
    }

    public static synchronized void evictOld() {
        long cut = System.currentTimeMillis() - 120_000;
        MAP.entrySet().removeIf(e -> e.getValue().started < cut);
    }
}
