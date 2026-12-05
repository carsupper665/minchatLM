package minechatlm;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;

public final class NativeCompactTest {
    public static void main(String[] args) throws Exception {
        // This runner has its own JVM and deliberately does not initialize the game version.
        Path tmp = Files.createTempDirectory("mine-chat-lm-native-compact");
        try {
            AiConfig.loadAt(tmp);
            AiConfig.get().backend = "claude";
            Path cli = Path.of(System.getProperty("minechatlm.root", "."), "scripts/mock-claude").toAbsolutePath();
            var first = CliBackend.ask(cli, "記住松果七。", null);
            require(first.ok() && first.sessionId != null, first.problem());
            var compact = CliBackend.compact(cli, first.sessionId);
            require(compact.ok() && !compact.usedCompactFallback, compact.problem());
            require(first.sessionId.equals(compact.sessionId), "native compact kept the session ID");

            var resolved = new CliResolver.Resolved(cli, false, cli.toString());
            var handle = CliProvider.open(resolved);
            handle.close();
            var lateAsk = handle.ask("晚到的提問", null, java.util.List.of(), null);
            var lateCompact = handle.compact(first.sessionId, "", "");
            require(!lateAsk.ok() && lateAsk.problem().contains("這段對話已結束"), "closed ask returns a failure");
            require(!lateCompact.ok() && lateCompact.problem().contains("這段對話已結束"), "closed compact returns a failure");
        } finally {
            try (var paths = Files.walk(tmp)) {
                for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(path);
            }
        }
        System.out.println("NativeCompactTest ok");
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
