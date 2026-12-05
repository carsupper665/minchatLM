package minechatlm;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/**
 * Headless provider test. Default: bundled mocks.
 * Run this main with --real <grok|claude|codex> <executable-path> for an installed, logged-in CLI.
 */
public final class CliProviderTest {
    private static final String SYSTEM_PROMPT = "請以繁體中文延續對話。\n";

    public static void main(String[] args) throws Exception {
        boolean real = args.length == 3 && "--real".equals(args[0])
                && Set.of("grok", "claude", "codex").contains(args[1]);
        if (args.length != 0 && !real) {
            throw new IllegalArgumentException("Usage: CliProviderTest [--real <grok|claude|codex> <executable-path>]");
        }
        Path scripts = Path.of(System.getProperty("minechatlm.root", "."), "scripts");
        Path tmp = Files.createTempDirectory("cli-provider-");
        try {
            AiConfig.loadAt(tmp.resolve("config"));
            AiConfig.get().timeoutSeconds = 30;
            if (real) {
                AiConfig.get().backend = args[1];
                exercise(Path.of(args[2]), null, false);
            } else {
                AiConfig.get().backend = "grok";
                byte[] png = Base64.getDecoder().decode(
                        "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+jhKkAAAAASUVORK5CYII=");
                Path image = Files.write(tmp.resolve("attachment.png"), png);
                var saved = new Pictures.Saved(image, "image/png", 1, 1, png.length);
                Path grok = scripts.resolve("mock-grok").toAbsolutePath();
                exercise(grok, saved, false);
                Path slow = Files.writeString(tmp.resolve("mock-grok-slow"), """
                        #!/bin/sh
                        export MOCK_ACP_IMAGE_DELAY=13
                        exec '%s' "$@"
                        """.formatted(grok.toString().replace("'", "'\"'\"'")));
                require(slow.toFile().setExecutable(true), "make the slow fixture executable");
                closesDuringAsk(slow, saved);
                closesAfterTimeout(slow, saved);
                // Use the mock Claude help probe to select the one-shot path.
                // Force native compact to fail so the headless summary fallback is exercised.
                Path claude = Files.copy(scripts.resolve("mock-claude"), tmp.resolve("claude"));
                require(claude.toFile().setExecutable(true), "make the copied fixture executable");
                AiConfig.get().backend = "custom";
                AiConfig.get().compactCommand = "/bin/false";
                exercise(claude, null, true);
                exitsOnOpen(tmp);
            }
        } finally {
            try (var paths = Files.walk(tmp)) {
                for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(path);
            }
        }
        System.out.println("CliProviderTest ok");
    }

    private static void exercise(Path executable, Pictures.Saved grokMockImage, boolean expectFallback) throws Exception {
        List<Pictures.Saved> images = grokMockImage == null ? List.of() : List.of(grokMockImage);
        StringBuffer streamed = new StringBuffer();
        StreamEvents.Progress progress = new StreamEvents.Progress() {
            public void stage(String text) {}
            public void think(String text) {}
            public void answer(String text) { streamed.append(text); }
            public void tool(String text) {}
        };

        int slots = CliResident.liveCount();
        String sessionId;
        try (var conversation = CliProvider.open(resolve(executable))) {
            String question = "記住代號松果七，然後回答「收到」。";
            var first = conversation.ask(question, null, List.of(), progress);
            require(first.ok(), "first turn: " + first.problem());
            sessionId = first.sessionId;
            require(sessionId != null && !sessionId.isBlank(), "first turn returned a session id");

            var followUp = conversation.ask("我剛才給你的代號是什麼？", sessionId, images, progress);
            require(followUp.ok(), "follow-up: " + followUp.problem());
            require(sessionId.equals(followUp.sessionId), "follow-up kept the session id");
            if (grokMockImage != null) {
                require(followUp.text.contains("第 2 問") && followUp.text.contains(question), "mock retained the first turn");
                require(followUp.text.contains("【ACP 附圖】1 張"), "attachment reached the CLI");
                require(streamed.toString().contains("第 2 問"), "follow-up was streamed");
                require(CliResident.liveCount() == slots + 1, "ACP slot stays open between turns");
            }

            var compact = conversation.compact(sessionId, SYSTEM_PROMPT, "");
            require(compact.ok(), "compact: " + compact.problem());
            require(compact.sessionId != null && !compact.sessionId.isBlank(), "compact returned a session id");
            if (grokMockImage != null) {
                require(!compact.usedCompactFallback && sessionId.equals(compact.sessionId)
                        && compact.text.contains("compactions=1"), "mock compact kept the original session");
            }
            if (expectFallback) {
                require(compact.usedCompactFallback && !sessionId.equals(compact.sessionId),
                        "summary fallback started a new session");
                Path prompt = AiConfig.get().workDir().resolve("mock-cli-prompt.txt");
                require(Files.readString(prompt).startsWith(SYSTEM_PROMPT), "fallback sent the caller's system prompt");
            }
        }
        require(CliResident.liveCount() == slots, "close released the resident slot");
    }

    private static void closesDuringAsk(Path slow, Pictures.Saved image) throws Exception {
        Path log = AiConfig.get().workDir().resolve("mock-cli.log");
        Files.deleteIfExists(log);
        try (var conversation = CliProvider.open(resolve(slow))) {
            var ask = CompletableFuture.supplyAsync(() -> conversation.ask("看圖", null, List.of(image), null));
            // The mock logs receipt before sleeping, so close races a pending CLI request.
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            while (!Files.exists(log) || !Files.readString(log).contains("images=1")) {
                require(!ask.isDone() && System.nanoTime() < deadline, "mock received the pending ask");
                Thread.sleep(20);
            }
            CompletableFuture.runAsync(conversation::close).get(2, TimeUnit.SECONDS);
            var result = ask.get(2, TimeUnit.SECONDS);
            require(!result.ok() && result.problem().contains("這段對話已結束"), "close stopped the pending ask");
            require(CliResident.liveCount() == 0, "close during ask released the resident slot");
        }
    }

    private static void closesAfterTimeout(Path slow, Pictures.Saved image) {
        int previousTimeout = AiConfig.get().timeoutSeconds;
        AiConfig.get().timeoutSeconds = 10; // Resident idle timeout has a 10-second minimum.
        try (var conversation = CliProvider.open(resolve(slow))) {
            var result = conversation.ask("看圖", null, List.of(image), null);
            require(!result.ok() && result.problem().contains("秒沒有任何回應"), "resident idle timeout: " + result.problem());
            require(CliResident.liveCount() == 1, "timed-out turn kept the resident slot for close");
        } finally {
            AiConfig.get().timeoutSeconds = previousTimeout;
        }
        require(CliResident.liveCount() == 0, "close after timeout released the resident slot");
    }

    private static void exitsOnOpen(Path tmp) throws Exception {
        Path exiting = Files.writeString(tmp.resolve("grok-mock-exit"), "#!/bin/sh\nexit 7\n");
        require(exiting.toFile().setExecutable(true), "make the failure fixture executable");
        AiConfig.get().backend = "grok";
        int slots = CliResident.liveCount();
        var conversation = CliProvider.open(resolve(exiting));
        try (conversation) {
            var failure = conversation.ask("第一問", null, List.of(), null);
            require(!failure.ok(), "CLI exit was reported as a failure");
        }
        conversation.close();
        require(CliResident.liveCount() == slots, "close after CLI exit left no resident slot");
        // A closed handle may not launch another CLI process; it reports a failure instead of throwing.
        require(!conversation.ask("第二問", null, List.of(), null).ok(), "closed handle rejects a new ask");
        require(CliResident.liveCount() == slots, "closed handle launched no resident slot");
    }

    private static CliResolver.Resolved resolve(Path executable) {
        Path absolute = executable.toAbsolutePath().normalize();
        require(Files.isExecutable(absolute), "CLI executable: " + absolute);
        return new CliResolver.Resolved(absolute, false, absolute.toString());
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
