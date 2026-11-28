package lunchtime.ai;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/** Assembles chunked image uploads per (player, requestId). */
public final class ImageInbox {
    public static final class Assembly {
        public final int total;
        public final String mime;
        public final byte[][] parts;
        public final long started = System.currentTimeMillis();
        public int got;
        public Assembly(int total, String mime) {
            this.total = total;
            this.mime = mime == null ? "image/jpeg" : mime;
            this.parts = new byte[total][];
        }
        public synchronized boolean add(int index, byte[] data) {
            if (index < 0 || index >= total) return false;
            if (parts[index] == null) {
                parts[index] = data;
                got++;
            }
            return complete();
        }
        public boolean complete() { return got == total; }
        public byte[] concat() {
            int n = 0;
            for (byte[] p : parts) {
                if (p == null) throw new IllegalStateException("incomplete");
                n += p.length;
            }
            byte[] all = new byte[n];
            int o = 0;
            for (byte[] p : parts) {
                System.arraycopy(p, 0, all, o, p.length);
                o += p.length;
            }
            return all;
        }
    }

    private static final Map<String, Assembly> MAP = new ConcurrentHashMap<>();

    private ImageInbox() {}

    private static String key(UUID player, int requestId, int imageSlot) {
        return player + ":" + requestId + ":" + imageSlot;
    }

    public static Assembly put(UUID player, int requestId, int imageSlot, int index, int total, String mime, byte[] data) {
        if (total < 1 || total > 256) throw new IllegalArgumentException("bad chunk total");
        if (data != null && data.length > lunchtime.ai.net.AiC2S.MAX_CHUNK) {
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
        a.add(index, data);
        return a;
    }

    public static Assembly get(UUID player, int requestId, int imageSlot) {
        return MAP.get(key(player, requestId, imageSlot));
    }

    public static void clear(UUID player, int requestId) {
        String prefix = player + ":" + requestId + ":";
        MAP.keySet().removeIf(k -> k.startsWith(prefix));
    }

    public static void evictOld() {
        long cut = System.currentTimeMillis() - 120_000;
        MAP.entrySet().removeIf(e -> e.getValue().started < cut);
    }
}
