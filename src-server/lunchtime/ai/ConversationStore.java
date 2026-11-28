package lunchtime.ai;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.reflect.TypeToken;
import java.io.Reader;
import java.io.Writer;
import java.lang.reflect.Type;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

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
    private static final Map<String, List<Msg>> MAP = new ConcurrentHashMap<>();
    private static final int KEEP = 50;
    private static final long UNDO_MS = 60_000L;
    private static final class Snap {
        final List<Msg> msgs;
        final long at;
        Snap(List<Msg> msgs) { this.msgs = msgs; this.at = System.currentTimeMillis(); }
    }
    private static final Map<String, Snap> UNDO = new ConcurrentHashMap<>();

    private ConversationStore() {}

    /** Drop in-memory caches when the storage root changes (integrated server ↔ client local brain). */
    public static synchronized void resetCache() {
        MAP.clear();
        UNDO.clear();
    }

    public static Path dir() {
        return AiConfig.root().resolve("conversations");
    }

    public static synchronized void loadPlayer(UUID id) {
        String key = id.toString();
        if (MAP.containsKey(key)) return;
        Path p = dir().resolve(key + ".json");
        if (!Files.isRegularFile(p)) {
            MAP.put(key, new ArrayList<>());
            return;
        }
        try (Reader r = Files.newBufferedReader(p, StandardCharsets.UTF_8)) {
            List<Msg> loaded = GSON.fromJson(r, LIST);
            MAP.put(key, loaded != null ? loaded : new ArrayList<>());
        } catch (Exception e) {
            LunchtimeAi.LOGGER.warn("[lunchtime-ai] conversation load failed: {}", e.toString());
            MAP.put(key, new ArrayList<>());
        }
    }

    public static synchronized List<Msg> get(UUID id) {
        loadPlayer(id);
        return new ArrayList<>(MAP.get(id.toString()));
    }

    public static synchronized void add(UUID id, String role, String text, List<String> images) {
        add(id, role, text, images, "");
    }

    public static synchronized void add(UUID id, String role, String text, List<String> images, String thinking) {
        loadPlayer(id);
        List<Msg> list = MAP.get(id.toString());
        Msg m = new Msg();
        m.role = role;
        m.text = text == null ? "" : text;
        m.ts = System.currentTimeMillis();
        m.thinking = thinking == null ? "" : thinking;
        if (images != null) m.images = new ArrayList<>(images);
        list.add(m);
        while (list.size() > KEEP) list.remove(0);
        save(id);
    }

    public static synchronized void save(UUID id) {
        try {
            Files.createDirectories(dir());
            try (Writer w = Files.newBufferedWriter(dir().resolve(id + ".json"), StandardCharsets.UTF_8)) {
                GSON.toJson(MAP.getOrDefault(id.toString(), List.of()), w);
            }
        } catch (Exception e) {
            LunchtimeAi.LOGGER.warn("[lunchtime-ai] conversation save failed: {}", e.toString());
        }
    }

    public static String historyJson(UUID id) {
        return GSON.toJson(get(id));
    }

    public static synchronized void clear(UUID id) {
        loadPlayer(id);
        MAP.put(id.toString(), new ArrayList<>());
        Path p = dir().resolve(id + ".json");
        try { Files.deleteIfExists(p); } catch (Exception e) {
            LunchtimeAi.LOGGER.warn("[lunchtime-ai] conversation delete failed: {}", e.toString());
        }
    }

    public static synchronized void snapshot(UUID id) {
        loadPlayer(id);
        List<Msg> copy = new ArrayList<>();
        for (Msg m : MAP.getOrDefault(id.toString(), List.of())) {
            Msg n = new Msg();
            n.role = m.role;
            n.text = m.text;
            n.ts = m.ts;
            n.thinking = m.thinking;
            if (m.images != null) n.images = new ArrayList<>(m.images);
            copy.add(n);
        }
        UNDO.put(id.toString(), new Snap(copy));
    }

    public static synchronized boolean restoreSnapshot(UUID id) {
        Snap s = UNDO.get(id.toString());
        if (s == null || System.currentTimeMillis() - s.at > UNDO_MS) {
            UNDO.remove(id.toString());
            return false;
        }
        MAP.put(id.toString(), new ArrayList<>(s.msgs));
        UNDO.remove(id.toString());
        save(id);
        return true;
    }

    public static synchronized boolean hasSnapshot(UUID id) {
        Snap s = UNDO.get(id.toString());
        return s != null && System.currentTimeMillis() - s.at <= UNDO_MS;
    }
}
