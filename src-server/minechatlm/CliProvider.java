package minechatlm;

import java.util.List;
import java.util.UUID;

/**
 * A conversation handle for the resident and one-shot CLI backends.
 * Callers retain the session ID returned by each successful turn or compact.
 */
public final class CliProvider implements AutoCloseable {
    private final CliResolver.Resolved cli;
    private final UUID conversationId;
    private final UUID player;
    private volatile boolean closed;

    private CliProvider(CliResolver.Resolved cli, UUID conversationId, UUID player) {
        this.cli = cli;
        this.conversationId = conversationId;
        this.player = player;
    }

    /** Allocate a standalone handle. The first turn starts the CLI on demand. */
    public static CliProvider open(CliResolver.Resolved cli) {
        return bind(cli, UUID.randomUUID());
    }

    static CliProvider open(CliResolver.Resolved cli, UUID player) {
        return new CliProvider(cli, UUID.randomUUID(), player);
    }

    boolean isLive() { return !closed && CliResident.isLive(conversationId); }

    /** Bind to an existing conversation key whose resident lifecycle is managed by the caller. */
    static CliProvider bind(CliResolver.Resolved cli, UUID conversationId) {
        return new CliProvider(cli, conversationId, conversationId);
    }

    public CliBackend.Result ask(String prompt, String resumeSessionId,
                                 List<Pictures.Saved> images, StreamEvents.Progress progress) {
        return ask(prompt, resumeSessionId, images, progress, "");
    }

    public CliBackend.Result ask(String prompt, String resumeSessionId,
                                 List<Pictures.Saved> images, StreamEvents.Progress progress, String askId) {
        if (closed) return closedConversation();
        if (cli == null || !cli.usable()) return CliBackend.missing();
        String kind = CliResolver.kindOf(AiConfig.get(), cli);
        ActiveAsk.Info active = ActiveAsk.findById(askId);
        String id = active != null && active.player().equals(player) ? active.id() : "";
        if (usesResident(kind)) {
            return CliResident.ask(conversationId, player, cli, kind, prompt, images, progress, resumeSessionId, id, () -> closed);
        }
        if (closed) return closedConversation();
        return CliBackend.invoke(cli, kind, prompt, resumeSessionId, images, false, progress, player, id);
    }

    /** Pass null for the default system prompt when a new session needs to be seeded. */
    public CliBackend.Result compact(String resumeSessionId, String systemPrompt, String extraSeed) {
        if (closed) return closedConversation();
        if (cli == null || !cli.usable()) return CliBackend.missing();
        String kind = CliResolver.kindOf(AiConfig.get(), cli);
        if (usesResident(kind)) {
            var result = CliResident.compact(conversationId, player, cli, kind, resumeSessionId, () -> closed);
            if (closed || "codex".equals(kind) || result.ok() || result.exitCode == 0) return result;
            MineChatLm.LOGGER.warn("[mine-chat-lm] resident compact failed: {}", result.problem());
        }
        if (resumeSessionId == null || resumeSessionId.isBlank()) {
            return new CliBackend.Result(false, false, 1, "", "沒有 session 可 compact。", "", null, 0, false);
        }
        if (closed) return closedConversation();
        var slash = CliBackend.invoke(cli, kind, "/compact", resumeSessionId, List.of(), true, null, player, "");
        if (!slash.ok() && CliBackend.isResumeMiss(slash)) return slash;
        if (slash.ok() || slash.exitCode == 0) {
            String sid = slash.sessionId != null && !slash.sessionId.isBlank()
                    ? slash.sessionId : resumeSessionId;
            return new CliBackend.Result(slash.missing, slash.timedOut, slash.exitCode, slash.stdout, slash.stderr,
                    slash.text.isBlank() ? "（已 compact）" : slash.text,
                    sid, slash.usageTotal, slash.json, kind, false)
                    .withSessionUsage(slash.usageSession > 0 ? slash.usageSession : slash.usageTotal);
        }
        MineChatLm.LOGGER.warn("[mine-chat-lm] native /compact failed for {}: {}", kind, slash.problem());
        if (closed) return closedConversation();
        return CliBackend.compactFallback(cli, kind, resumeSessionId, extraSeed, player, systemPrompt);
    }

    private boolean usesResident(String kind) {
        return "codex".equals(kind) || (conversationId != null && CliResident.supported(cli, kind));
    }

    private static CliBackend.Result closedConversation() {
        return new CliBackend.Result(false, false, 1, "", "這段對話已結束（/new、清空或離線）。", "", null, 0, false);
    }

    /** Close the conversation and stop its resident CLI without waiting for the current turn. */
    @Override
    public void close() {
        if (closed) return;
        closed = true;
        CliResident.end(conversationId);
    }
}
