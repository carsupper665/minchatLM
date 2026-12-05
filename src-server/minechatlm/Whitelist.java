package minechatlm;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import java.io.Reader;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.function.Supplier;
import minechatlm.net.AiS2C;
import net.minecraft.commands.Commands;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;

public class Whitelist {
    public static final class Entry {
        public String uuid = "";
        public String name = "";
    }

    public static final class File {
        public boolean enabled = true;
        public List<Entry> players = new ArrayList<>();
    }

    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();
    private static File FILE = new File();

    private Whitelist() {}

    public static Path path() {
        return AiConfig.root().resolve("whitelist.json");
    }

    public static void loadOrCreate() {
        pushAccessChanges(() -> { loadFile(); return null; });
    }

    private static synchronized void loadFile() {
        Path p = path();
        try {
            if (Files.isRegularFile(p)) {
                try (Reader reader = Files.newBufferedReader(p, StandardCharsets.UTF_8)) {
                    File loaded = GSON.fromJson(reader, File.class);
                    if (loaded != null) {
                        if (loaded.players == null) loaded.players = new ArrayList<>();
                        FILE = loaded;
                    }
                }
            } else {
                FILE = new File();
                FILE.enabled = AiConfig.get().whitelistEnabled;
                save();
            }
            AiConfig.get().whitelistEnabled = FILE.enabled;
        } catch (Exception e) {
            MineChatLm.LOGGER.warn("[mine-chat-lm] whitelist load failed: {}", e.toString());
        }
    }

    public static synchronized void save() {
        FILE.enabled = AiConfig.get().whitelistEnabled;
        try {
            Files.createDirectories(path().getParent());
            try (Writer writer = Files.newBufferedWriter(path(), StandardCharsets.UTF_8)) {
                GSON.toJson(FILE, writer);
            }
        } catch (Exception e) {
            MineChatLm.LOGGER.warn("[mine-chat-lm] whitelist save failed: {}", e.toString());
        }
    }

    public static synchronized boolean isEnabled() {
        return FILE.enabled;
    }

    public static void setEnabled(boolean enabled) {
        pushAccessChanges(() -> { saveEnabled(enabled); return null; });
    }

    private static synchronized void saveEnabled(boolean enabled) {
        FILE.enabled = enabled;
        AiConfig.get().whitelistEnabled = enabled;
        save();
    }

    public static synchronized boolean contains(UUID id) {
        if (id == null) return false;
        for (Entry e : FILE.players) {
            if (e.uuid == null || e.uuid.isBlank()) continue;
            try {
                if (id.equals(UUID.fromString(e.uuid))) return true;
            } catch (IllegalArgumentException ignored) {}
        }
        return false;
    }

    /** 給沒通過 {@link #allows} 的玩家看的說明（含如何取得權限）。 */
    public static String denyMessage() {
        return "你沒有 AI 使用權限。請向伺服器管理者用 /aiwl add <你的ID> 把你加入白名單，"
                + "或用 /aiwl off 暫時關閉白名單。"
                + "單人世界的開檔玩家與管理者（OP 權限等級 2 以上）不受白名單限制，可直接使用。";
    }

    /**
     * OP（等級 2+）與單人世界開檔玩家。白名單與設定編輯都走這條判斷，避免兩邊不一致。
     */
    public static boolean isManager(ServerPlayer player) {
        if (player == null) return false;
        if (player.hasPermissions(Commands.LEVEL_GAMEMASTERS)) return true;
        MinecraftServer server = player.server;
        return server != null && !server.isDedicatedServer()
                && server.isSingleplayerOwner(player.getGameProfile());
    }

    /**
     * 單人開檔玩家與 OP（等級 2+）永遠可用。白名單只限制其他玩家。
     * 白名單關閉時所有人都可用。
     */
    public static synchronized boolean allows(ServerPlayer player) {
        if (player == null) return false;
        if (isManager(player)) return true;
        if (!FILE.enabled) {
            return true;
        }
        UUID id = player.getUUID();
        String name = player.getGameProfile().getName();
        for (Entry e : FILE.players) {
            if (e.uuid != null && !e.uuid.isBlank()) {
                try {
                    if (id.equals(UUID.fromString(e.uuid))) {
                        return true;
                    }
                } catch (IllegalArgumentException ignored) {
                }
            }
            if (e.name != null && e.name.equalsIgnoreCase(name)) {
                return true;
            }
        }
        return false;
    }

    public static String add(UUID uuid, String name) {
        return pushAccessChanges(() -> addEntry(uuid, name));
    }

    private static synchronized String addEntry(UUID uuid, String name) {
        for (Entry e : FILE.players) {
            if (uuid != null && e.uuid != null && uuid.toString().equalsIgnoreCase(e.uuid)) {
                e.name = name == null ? e.name : name;
                save();
                return "已在名單中：" + display(e);
            }
        }
        Entry e = new Entry();
        e.uuid = uuid == null ? "" : uuid.toString();
        e.name = name == null ? "" : name;
        FILE.players.add(e);
        save();
        return "已加入：" + display(e);
    }

    public static String remove(String query) {
        return pushAccessChanges(() -> removeAndClose(query));
    }

    private static String removeAndClose(String query) {
        Entry removed = removeEntry(query);
        if (removed == null) return "名單裡找不到：" + query;
        // AskService checks the whitelist while holding its own lock: release ours first.
        // Close only players who really lost access (OPs and a disabled list still allow them).
        MinecraftServer server = ServerEvents.server();
        if (server != null) {
            for (ServerPlayer p : server.getPlayerList().getPlayers())
                if (!allows(p)) AskService.closeSession(p.getUUID());
        } else if (removed.uuid != null) {
            try { AskService.closeSession(UUID.fromString(removed.uuid)); } catch (IllegalArgumentException ignored) {}
        }
        return "已移除：" + display(removed);
    }

    private static <T> T pushAccessChanges(Supplier<T> update) {
        MinecraftServer server = ServerEvents.server();
        if (server == null || !AiConfig.get().serverAiEnabled) return update.get();
        List<AiPeer> online = server.getPlayerList().getPlayers().stream().<AiPeer>map(ServerPeer::of).toList();
        return pushAccessChanges(online, update);
    }

    static <T> T pushAccessChanges(List<? extends AiPeer> online, Supplier<T> update) {
        Map<AiPeer, Boolean> previous = new LinkedHashMap<>();
        for (AiPeer peer : online) previous.put(peer, peer.allowed());
        T result = update.get();
        previous.forEach((peer, wasAllowed) -> {
            boolean allowed = peer.allowed();
            if (wasAllowed == allowed) return;
            if (!allowed) AskService.closeSession(peer.uuid()); // on/reload revocations free the seat too (idempotent after remove)
            peer.send(AiS2C.status(StatusJson.of(peer, true)));
        });
        return result;
    }

    private static synchronized Entry removeEntry(String query) {
        Iterator<Entry> it = FILE.players.iterator();
        while (it.hasNext()) {
            Entry e = it.next();
            if (matches(e, query)) {
                it.remove();
                save();
                return e;
            }
        }
        return null;
    }

    public static synchronized List<Entry> entries() {
        return new ArrayList<>(FILE.players);
    }

    public static synchronized List<String> list() {
        List<String> out = new ArrayList<>();
        out.add("AI 白名單：" + (FILE.enabled ? "啟用中" : "已關閉（所有人可用）") + "，共 " + FILE.players.size() + " 人");
        for (Entry e : FILE.players) {
            out.add("- " + display(e));
        }
        return out;
    }

    private static boolean matches(Entry e, String query) {
        if (query == null) return false;
        if (e.name != null && e.name.equalsIgnoreCase(query)) return true;
        if (e.uuid != null && e.uuid.equalsIgnoreCase(query)) return true;
        try {
            UUID q = UUID.fromString(query);
            return e.uuid != null && q.equals(UUID.fromString(e.uuid));
        } catch (Exception ignored) {
            return false;
        }
    }

    private static String display(Entry e) {
        String n = e.name == null || e.name.isBlank() ? "?" : e.name;
        String u = e.uuid == null || e.uuid.isBlank() ? "?" : e.uuid;
        return n + " (" + u + ")";
    }
}
