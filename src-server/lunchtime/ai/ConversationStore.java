package lunchtime.ai;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.reflect.TypeToken;
import java.io.Reader;
import java.lang.reflect.Type;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.ExecutionException;

public final class ConversationStore {
    public static final class Msg {
        public String role = "assistant";
        public String text = "";
        public long ts = 0;
        public List<String> images = new ArrayList<>();
        public String thinking = "";
    }

    private static final Gson GSON = new GsonBuilder().disableHtmlEscaping().create();
    private static final Type LIST = new TypeToken<List<Msg>>() {}.getType();
    private static final Map<String, List<Msg>> MAP = new HashMap<>();
    private static final ExecutorService DISK = Executors.newSingleThreadExecutor(task -> {
        Thread thread = new Thread(task, "lunchtime-ai-conv-io");
        thread.setDaemon(true);
        return thread;
    });
    private static final Set<String> WARMING = new HashSet<>();
    // The last queued cold append doubles as a barrier for readers and later appends.
    private static final Map<String, Future<?>> PENDING = new HashMap<>();
    private static final Map<String, Long> CLEARED = new HashMap<>();
    private static long cacheEpoch;
    private static final int KEEP = 50;
    private static final long UNDO_MS = 60_000L;
    private static final class Snap {
        final List<Msg> msgs;
        final long at;
        Snap(List<Msg> msgs) { this.msgs = msgs; this.at = System.currentTimeMillis(); }
    }
    private static final Map<String, Snap> UNDO = new HashMap<>();

    private ConversationStore() {}

    /** Drop in-memory caches when the storage root changes (integrated server ↔ client local brain). */
    public static synchronized void resetCache() {
        cacheEpoch++;
        MAP.clear();
        WARMING.clear();
        PENDING.clear();
        CLEARED.clear();
        UNDO.clear();
    }

    public static Path dir() {
        return AiConfig.root().resolve("conversations");
    }

    public static synchronized void warmAsync(UUID id) {
        String key = id.toString();
        if (MAP.containsKey(key) || PENDING.containsKey(key) || !WARMING.add(key)) return;
        Path target = dir().resolve(key + ".json");
        long epoch = cacheEpoch;
        long cleared = CLEARED.getOrDefault(key, 0L);
        DISK.execute(() -> {
            try {
                loadPlayer(key, target, epoch, cleared);
            } finally {
                synchronized (ConversationStore.class) {
                    if (epoch == cacheEpoch) WARMING.remove(key);
                }
            }
        });
    }

    private static boolean current(String key, long epoch, long cleared) {
        return epoch == cacheEpoch && cleared == CLEARED.getOrDefault(key, 0L);
    }

    private static void loadPlayer(String key, Path target, long epoch, long cleared) {
        synchronized (ConversationStore.class) {
            if (!current(key, epoch, cleared) || MAP.containsKey(key)) return;
        }
        List<Msg> loaded = null;
        try {
            if (Files.isRegularFile(target)) {
                try (Reader r = Files.newBufferedReader(target, StandardCharsets.UTF_8)) {
                    loaded = GSON.fromJson(r, LIST);
                }
            }
        } catch (Exception e) {
            LunchtimeAi.LOGGER.warn("[lunchtime-ai] conversation load failed: {}", e.toString());
        }
        synchronized (ConversationStore.class) {
            if (current(key, epoch, cleared)) MAP.putIfAbsent(key, loaded == null ? new ArrayList<>() : loaded);
        }
    }

    public static void loadPlayer(UUID id) {
        get(id);
    }

    public static List<Msg> get(UUID id) {
        String key = id.toString();
        while (true) {
            Future<?> ready;
            synchronized (ConversationStore.class) {
                ready = pending(key);
                if (ready == null && MAP.containsKey(key)) return new ArrayList<>(MAP.get(key));
                if (ready == null) {
                    warmAsync(id);
                    ready = DISK.submit(() -> {});
                }
            }
            try {
                ready.get();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return List.of();
            } catch (ExecutionException e) {
                LunchtimeAi.LOGGER.warn("[lunchtime-ai] conversation read failed: {}", e.toString());
                return List.of();
            }
        }
    }

    private static Future<?> pending(String key) {
        Future<?> future = PENDING.get(key);
        if (future != null && future.isDone()) {
            PENDING.remove(key);
            return null;
        }
        return future;
    }

    public static void add(UUID id, String role, String text, List<String> images) {
        add(id, role, text, images, "");
    }

    public static void add(UUID id, String role, String text, List<String> images, String thinking) {
        Future<?> queued = append(id, role, text, images, thinking);
        if (queued == null) return;
        try {
            queued.get();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (ExecutionException e) {
            LunchtimeAi.LOGGER.warn("[lunchtime-ai] conversation append failed: {}", e.toString());
        }
    }

    public static void addAsyncOnMain(UUID id, String role, String text, List<String> images) {
        append(id, role, text, images, "");
    }

    private static synchronized Future<?> append(UUID id, String role, String text, List<String> images, String thinking) {
        String key = id.toString();
        Msg m = new Msg();
        m.role = role;
        m.text = text == null ? "" : text;
        m.ts = System.currentTimeMillis();
        m.thinking = thinking == null ? "" : thinking;
        if (images != null) m.images = new ArrayList<>(images);
        if (pending(key) == null && MAP.containsKey(key)) {
            appendMessage(key, m);
            save(id);
            return null;
        }

        Path target = dir().resolve(key + ".json");
        long epoch = cacheEpoch;
        long cleared = CLEARED.getOrDefault(key, 0L);
        Future<?> queued = DISK.submit(() -> {
            loadPlayer(key, target, epoch, cleared);
            String json;
            synchronized (ConversationStore.class) {
                if (!current(key, epoch, cleared)) return;
                appendMessage(key, m);
                json = GSON.toJson(MAP.get(key));
            }
            // This append already owns its place in the disk queue.
            write(target, json);
        });
        PENDING.put(key, queued);
        return queued;
    }

    private static void appendMessage(String key, Msg message) {
        List<Msg> list = MAP.get(key);
        list.add(message);
        while (list.size() > KEEP) list.remove(0);
    }

    public static synchronized void save(UUID id) {
        Path target = dir().resolve(id + ".json");
        String key = id.toString();
        if (pending(key) == null) {
            String json = GSON.toJson(MAP.getOrDefault(key, List.of()));
            DISK.execute(() -> write(target, json));
            return;
        }
        long epoch = cacheEpoch;
        long cleared = CLEARED.getOrDefault(key, 0L);
        Future<?> queued = DISK.submit(() -> {
            String json;
            synchronized (ConversationStore.class) {
                if (!current(key, epoch, cleared)) return;
                json = GSON.toJson(MAP.getOrDefault(key, List.of()));
            }
            write(target, json);
        });
        PENDING.put(key, queued);
    }

    private static void write(Path target, String json) {
        try {
            Files.createDirectories(target.getParent());
            Files.writeString(target, json, StandardCharsets.UTF_8);
        } catch (Exception e) {
            LunchtimeAi.LOGGER.warn("[lunchtime-ai] conversation save failed: {}", e.toString());
        }
    }

    public static void flushDisk() {
        try {
            DISK.submit(() -> {}).get(5, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (Exception e) {
            LunchtimeAi.LOGGER.warn("[lunchtime-ai] conversation flush failed: {}", e.toString());
        }
    }

    public static String historyJson(UUID id) {
        return GSON.toJson(get(id));
    }

    public static synchronized void clear(UUID id) {
        String key = id.toString();
        discardPending(key);
        MAP.put(key, new ArrayList<>());
        Path p = dir().resolve(key + ".json");
        DISK.execute(() -> {
            try {
                Files.deleteIfExists(p);
            } catch (Exception e) {
                LunchtimeAi.LOGGER.warn("[lunchtime-ai] conversation delete failed: {}", e.toString());
            }
        });
    }

    private static void discardPending(String key) {
        CLEARED.merge(key, 1L, Long::sum);
        PENDING.remove(key);
    }

    public static void snapshot(UUID id) {
        List<Msg> history = get(id);
        List<Msg> copy = new ArrayList<>();
        for (Msg m : history) {
            Msg n = new Msg();
            n.role = m.role;
            n.text = m.text;
            n.ts = m.ts;
            n.thinking = m.thinking;
            if (m.images != null) n.images = new ArrayList<>(m.images);
            copy.add(n);
        }
        synchronized (ConversationStore.class) {
            UNDO.put(id.toString(), new Snap(copy));
        }
    }

    public static synchronized boolean restoreSnapshot(UUID id) {
        Snap s = UNDO.get(id.toString());
        if (s == null || System.currentTimeMillis() - s.at > UNDO_MS) {
            UNDO.remove(id.toString());
            return false;
        }
        String key = id.toString();
        discardPending(key);
        MAP.put(key, new ArrayList<>(s.msgs));
        UNDO.remove(key);
        save(id);
        return true;
    }

    public static synchronized boolean hasSnapshot(UUID id) {
        Snap s = UNDO.get(id.toString());
        return s != null && System.currentTimeMillis() - s.at <= UNDO_MS;
    }
}
