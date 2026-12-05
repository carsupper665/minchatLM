package minechatlm;

import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/** Immutable position snapshots of the asks currently running. */
public final class ActiveAsk {
    public record Info(String id, UUID player, String name, String dimension, int x, int y, int z, long startedMs) {}

    private static final ConcurrentHashMap<String, Info> ACTIVE = new ConcurrentHashMap<>();

    private ActiveAsk() {}

    static Info capture(UUID player, String name, GameContext ctx) {
        if (ctx == null || ctx.dimension.isBlank()) return null;
        return new Info(UUID.randomUUID().toString(), player, name,
                ctx.dimension, ctx.pos.getX(), ctx.pos.getY(), ctx.pos.getZ(),
                System.currentTimeMillis());
    }

    static void begin(Info ask) {
        if (ask != null) ACTIVE.put(ask.id(), ask);
    }

    static void end(Info ask) {
        if (ask != null) ACTIVE.remove(ask.id(), ask);
    }

    public static Info find(String header) {
        if (header == null || header.isBlank()) return null;
        String id = header.startsWith("slot:") ? CliResident.askIdForKey(header.substring(5)) : header;
        return findById(id);
    }

    static Info findById(String id) {
        return id == null ? null : ACTIVE.get(id);
    }
}
