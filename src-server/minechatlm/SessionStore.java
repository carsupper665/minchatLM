package minechatlm;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.reflect.TypeToken;
import java.io.Reader;
import java.lang.reflect.Type;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import net.minecraft.server.level.ServerPlayer;

public final class SessionStore {
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();
    private static final Type TYPE = new TypeToken<Map<String, PlayerSession>>() {}.getType();
    private static final Map<String, PlayerSession> MAP = new HashMap<>();

    private static final Object DISK_LOCK = new Object();
    private static long saveSeq, writtenSeq;

    private SessionStore() {}

    public static Path path() {
        return AiConfig.root().resolve("sessions.json");
    }

    public static synchronized void load() {
        MAP.clear();
        Path p = path();
        synchronized (DISK_LOCK) {
            try (var temps = Files.newDirectoryStream(p.getParent(), "sessions-*.tmp")) {
                for (Path temp : temps) {
                    if (Files.isDirectory(temp, java.nio.file.LinkOption.NOFOLLOW_LINKS)) continue;
                    try {
                        Files.deleteIfExists(temp);
                    } catch (Exception e) {
                        MineChatLm.LOGGER.warn("[mine-chat-lm] sessions temp cleanup failed for {}: {}", temp, e.toString());
                    }
                }
            } catch (java.nio.file.NoSuchFileException ignored) {
                // The session directory may not exist on first load.
            } catch (Exception e) {
                MineChatLm.LOGGER.warn("[mine-chat-lm] sessions temp scan failed: {}", e.toString());
            }
        }
        if (!Files.isRegularFile(p)) {
            return;
        }
        try (Reader reader = Files.newBufferedReader(p, StandardCharsets.UTF_8)) {
            Map<String, PlayerSession> loaded = GSON.fromJson(reader, TYPE);
            if (loaded != null) {
                MAP.putAll(loaded);
            }
        } catch (Exception e) {
            MineChatLm.LOGGER.warn("[mine-chat-lm] sessions load failed: {}", e.toString());
        }
    }

    public static void save() {
        String json;
        Path p;
        long seq;
        synchronized (SessionStore.class) {
            json = GSON.toJson(MAP);
            p = path();
            seq = ++saveSeq;
        }
        synchronized (DISK_LOCK) {
            if (seq < writtenSeq) return;
            Path temp = null;
            try {
                Files.createDirectories(p.getParent());
                temp = Files.createTempFile(p.getParent(), "sessions-", ".tmp");
                Files.writeString(temp, json, StandardCharsets.UTF_8);
                Files.move(temp, p, java.nio.file.StandardCopyOption.ATOMIC_MOVE,
                        java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                temp = null;
                writtenSeq = seq;
            } catch (Exception e) {
                MineChatLm.LOGGER.warn("[mine-chat-lm] sessions save failed: {}", e.toString());
            } finally {
                if (temp != null) {
                    try {
                        Files.deleteIfExists(temp);
                    } catch (Exception e) {
                        MineChatLm.LOGGER.warn("[mine-chat-lm] sessions temp cleanup failed for {}: {}", temp, e.toString());
                    }
                }
            }
        }
    }

    public static synchronized PlayerSession get(ServerPlayer player) {
        return get(player.getUUID(), player.getGameProfile().getName());
    }

    public static synchronized PlayerSession get(UUID uuid, String name) {
        String key = uuid.toString();
        PlayerSession s = MAP.get(key);
        if (s == null) {
            s = new PlayerSession();
            s.playerUuid = key;
            s.playerName = name == null ? "" : name;
            MAP.put(key, s);
        } else if (name != null && !name.isBlank()) {
            s.playerName = name;
        }
        s.rollDaily(PlayerSession.today(AiConfig.get()));
        return s;
    }

    public static synchronized PlayerSession get(UUID uuid) {
        return MAP.get(uuid.toString());
    }
}
