package lunchtime.ai;

import java.util.UUID;
import lunchtime.ai.net.AiChannels;
import lunchtime.ai.net.AiS2C;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;

/** Server-side peer; resolves the online player again on every send. */
public final class ServerPeer implements AiPeer {
    private final MinecraftServer server;
    private final UUID id;
    private final String name;

    private ServerPeer(MinecraftServer server, UUID id, String name) {
        this.server = server;
        this.id = id;
        this.name = name;
    }

    public static ServerPeer of(ServerPlayer player) {
        return new ServerPeer(player.server, player.getUUID(), player.getGameProfile().getName());
    }

    public MinecraftServer server() { return server; }

    private ServerPlayer online() {
        return server == null ? null : server.getPlayerList().getPlayer(id);
    }

    @Override public UUID uuid() { return id; }
    @Override public String name() { return name; }

    @Override public void send(AiS2C payload) {
        ServerPlayer p = online();
        if (p != null) AiChannels.send(p, payload);
    }

    @Override public boolean allowed() {
        ServerPlayer p = online();
        return p != null && Whitelist.allows(p);
    }

    @Override public String denyMessage() { return Whitelist.denyMessage(); }

    @Override public boolean canEdit() {
        ServerPlayer p = online();
        return p != null && Whitelist.isManager(p);
    }

    @Override public boolean local() { return false; }

    @Override public boolean integrated() { return server != null && !server.isDedicatedServer(); }

    @Override public void runMain(Runnable task) {
        if (server != null) server.execute(task);
    }

    @Override public GameContext capture() { return GameContext.capture(online()); }

    @Override public void chatInfo(String text) { Chat.info(server, id, text); }
    @Override public void chatAnswer(String text) { Chat.answer(server, id, text); }
    @Override public void chatError(String text) { Chat.error(server, id, text); }
}
