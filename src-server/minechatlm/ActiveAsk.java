package minechatlm;

import java.util.UUID;

/**
 * 2.6.1: who the knowledge tools are answering for (DESIGN §4.4).
 * AskService runs every CLI turn on ONE worker thread, so at most one ask is in flight per JVM and its
 * context is unambiguous even if the CLI does not pass environment variables down to MCP servers.
 * The id is also exported to the CLI as MINE_CHAT_LM_ASK_ID; mine-chat-lm-kb-mcp forwards it as
 * X-Mine-Chat-LM-Ask so the gateway can tell a matching header from a missing or stale one.
 */
public final class ActiveAsk {
    public record Info(String id, UUID player, String name, String dimension, int x, int y, int z, long startedMs) {}

    private static volatile Info current;

    private ActiveAsk() {}

    public static Info begin(UUID player, String name, GameContext ctx) {
        Info i = new Info(UUID.randomUUID().toString(), player, name,
                ctx == null ? "" : ctx.dimension,
                ctx == null ? 0 : ctx.pos.getX(), ctx == null ? 0 : ctx.pos.getY(), ctx == null ? 0 : ctx.pos.getZ(),
                System.currentTimeMillis());
        current = i;
        return i;
    }

    public static void end(Info i) {
        if (i != null && current == i) current = null;
    }

    public static Info current() { return current; }

    public static String currentId() {
        Info i = current;
        return i == null ? "" : i.id();
    }
}
