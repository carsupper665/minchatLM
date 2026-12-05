package minechatlm;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import minechatlm.net.AiC2S;
import minechatlm.net.AiS2C;

public final class WhitelistStatusTest {
    public static void main(String[] args) throws Exception {
        Path config = Files.createTempDirectory("whitelist-status-");
        try {
            AiConfig.loadAt(config);
            AiConfig.get().serverAiEnabled = true;
            Whitelist.loadOrCreate();
            Peer player = new Peer("Player");
            Peer other = new Peer("Other");

            AiDispatch.handle(player, AiC2S.refresh());
            checkStatus(player.packets.getFirst(), false, "not_allowed");
            check(json(player.packets.getFirst()).get("serverAiReason").getAsString().equals(Whitelist.denyMessage()),
                    "REFRESH delivers the exact server denial");
            player.packets.clear();

            AiConfig.get().serverAiEnabled = false;
            AiDispatch.handle(player, AiC2S.refresh());
            checkStatus(player.packets.getFirst(), false, "disabled");
            player.packets.clear();
            AiConfig.get().serverAiEnabled = true;

            List<Peer> online = List.of(player, other);
            Whitelist.pushAccessChanges(online, () -> Whitelist.add(player.id, player.name));
            checkPush(player, true, "allowed");
            check(other.packets.isEmpty(), "add only pushes to the affected online player");

            Whitelist.pushAccessChanges(online, () -> Whitelist.remove(player.name));
            checkPush(player, false, "not_allowed");
            check(other.packets.isEmpty(), "remove only pushes to the affected online player");

            Whitelist.pushAccessChanges(online, () -> { Whitelist.setEnabled(false); return null; });
            checkPush(player, true, "allowed");
            checkPush(other, true, "allowed");
            Whitelist.pushAccessChanges(online, () -> { Whitelist.setEnabled(true); return null; });
            checkPush(player, false, "not_allowed");
            checkPush(other, false, "not_allowed");

            Files.writeString(Whitelist.path(), """
                    {"enabled":true,"players":[{"name":"Player"}]}
                    """);
            Whitelist.pushAccessChanges(online, () -> { Whitelist.loadOrCreate(); return null; });
            checkPush(player, true, "allowed");
            check(other.packets.isEmpty(), "reload only pushes to the affected online player");
        } finally {
            try (var paths = Files.walk(config)) {
                for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(path);
            }
        }
        System.out.println("WhitelistStatusTest ok");
    }

    private static void checkPush(Peer player, boolean available, String code) {
        check(player.packets.size() == 1, "one push to " + player.name);
        checkStatus(player.packets.removeFirst(), available, code);
    }

    private static void checkStatus(AiS2C packet, boolean available, String code) {
        check(packet.kind == AiS2C.STATUS, "expected a STATUS packet");
        JsonObject status = json(packet);
        check(status.get("serverAi").getAsBoolean() == available, "serverAi=" + available);
        check(status.get("serverAiReasonCode").getAsString().equals(code), "expected reason " + code);
    }

    private static JsonObject json(AiS2C packet) { return JsonParser.parseString(packet.text).getAsJsonObject(); }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    private static final class Peer implements AiPeer {
        private final UUID id = UUID.randomUUID();
        private final String name;
        private final List<AiS2C> packets = new ArrayList<>();

        Peer(String name) { this.name = name; }
        @Override public UUID uuid() { return id; }
        @Override public String name() { return name; }
        @Override public boolean allowed() {
            return !Whitelist.isEnabled() || Whitelist.contains(id)
                    || Whitelist.entries().stream().anyMatch(e -> name.equalsIgnoreCase(e.name));
        }
        @Override public String denyMessage() { return Whitelist.denyMessage(); }
        @Override public boolean canEdit() { return false; }
        @Override public boolean local() { return false; }
        @Override public boolean integrated() { return false; }
        @Override public void runMain(Runnable task) { task.run(); }
        @Override public void send(AiS2C packet) { packets.add(packet); }
        @Override public GameContext capture() { return null; }
    }
}
