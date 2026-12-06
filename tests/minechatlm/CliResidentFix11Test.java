package minechatlm;

import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.function.Predicate;
import org.slf4j.ILoggerFactory;
import org.slf4j.IMarkerFactory;
import org.slf4j.Logger;
import org.slf4j.helpers.BasicMDCAdapter;
import org.slf4j.helpers.BasicMarkerFactory;
import org.slf4j.helpers.MessageFormatter;
import org.slf4j.spi.MDCAdapter;
import org.slf4j.spi.SLF4JServiceProvider;

public final class CliResidentFix11Test {
    private static final String MODEL = "grok-4.7-build-fast";
    private static final List<String> LOGS = new CopyOnWriteArrayList<>();
    private static CliResolver.Resolved cli;
    private static Path work;

    public static void main(String[] args) throws Exception {
        System.setProperty("slf4j.provider", LogCapture.class.getName());
        Path temp = Files.createTempDirectory("cli-resident-fix11-");
        try {
            AiConfig.loadAt(temp.resolve("config"));
            AiConfig.get().model = MODEL;
            work = Files.createDirectories(AiConfig.get().workDir());
            Path mock = Path.of(System.getProperty("minechatlm.root", "."), "scripts", "mock-grok-fix11");
            Path fixture = Files.copy(mock, temp.resolve("mock-grok-fix11"));
            check(fixture.toFile().setExecutable(true), "mock is executable");
            cli = new CliResolver.Resolved(fixture, false, fixture.toString());

            check(CliResident.probeAsync(cli, "grok").get(5, TimeUnit.SECONDS), "Grok probe succeeded");
            awaitLog(line -> line.contains("grok launch at=") && line.endsWith("agent --help"));
            modelOnNewAndLoad();
            modelFallback("reject-model");
            modelFallback("unavailable");
            loginHints();
            restartAfterExit();
            failedBackgroundLoad();
        } finally {
            CliResident.shutdown();
            try (var paths = Files.walk(temp)) {
                for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(path);
            }
        }
        System.out.println("CliResidentFix11Test ok");
    }

    private static void modelOnNewAndLoad() throws Exception {
        reset("normal");
        UUID player = UUID.randomUUID();
        var first = ask(player, "follow-up", null);
        CliResident.end(player);
        Thread.sleep(1_000);
        check(LOGS.stream().filter(line -> line.contains("agent stdio player=" + player)).count() == 1,
                "no background restart after the conversation ended");
        var loaded = ask(player, "follow-up", first.sessionId);
        CliResident.end(player);
        check(first.sessionId.equals(loaded.sessionId), "loaded the original session");
        check(first.text.endsWith(" " + MODEL) && loaded.text.endsWith(" " + MODEL), "prompts use the configured model");
        check(lines("models").equals(List.of(first.sessionId + " " + MODEL + " " + pid(first),
                first.sessionId + " " + MODEL + " " + pid(loaded))), "model parameters after new and load");
        check(lines("sessions").equals(List.of("session/new " + first.sessionId + " " + pid(first),
                "session/load " + first.sessionId + " " + pid(loaded))), "session setup precedes each prompt");
    }

    private static void modelFallback(String mode) throws Exception {
        reset(mode);
        UUID player = UUID.randomUUID();
        var result = ask(player, "follow-up", null);
        CliResident.end(player);
        check(result.text.contains(MODEL) && result.text.endsWith(" grok-4.7"), "answer identifies the fallback model");
        check(lines("models").size() == 1, "attempted session/set_model despite the fallback");
        awaitLog(line -> line.contains("session/set_model player=" + player) && line.contains("本對話使用 grok-4.7"));
    }

    private static void loginHints() throws Exception {
        reset("logged-out");
        for (String kind : List.of("codex", "claude")) {
            UUID player = UUID.randomUUID();
            var result = CliResident.ask(player, cli, kind, "login check", List.of(), null);
            String hint = result.problem();
            String command = kind.equals("codex") ? "codex login" : "claude auth login";
            check(!result.ok() && result.backendKind.equals(kind) && hint.contains(command)
                    && !hint.toLowerCase(java.util.Locale.ROOT).contains("grok"), "backend-specific login hint: " + hint);
        }
    }

    private static void restartAfterExit() throws Exception {
        reset("normal");
        UUID player = UUID.randomUUID();
        var answer = ask(player, "die", null);
        String session = answer.sessionId;
        for (int starts = 1; starts <= 4; starts++) {
            int expected = starts;
            String log = awaitLog(line -> line.contains("resident CLI died player=" + player)
                    && line.contains("starts=" + expected + " "));
            check(log.contains("exitCode=143") && log.contains("secondsSinceTurn=") && log.contains("cancelSent=false")
                    && log.contains("session/update:agent_message_chunk") && log.contains("response"), "exit metadata: " + log);
            check(log.contains("worker ended near https://example.test/path token=[redacted]; duration=1s after reply")
                    && log.contains("https://[redacted]@example.test/path?[redacted]#anchor")
                    && log.contains("https://example.test/path#anchor?keep=yes")
                    && !log.contains("toy-") && !log.contains("suffix") && !log.contains("MDEyMz"), "stderr redacts secrets and preserves diagnostics: " + log);
            if (starts == 4) break;
            awaitLog(line -> line.contains("resident session/load " + session + " player=" + player)
                    && LOGS.stream().filter(entry -> entry.contains("resident session/load " + session + " player=" + player)).count() == expected);
            check(lines("starts").size() == starts + 1, "background process already loaded");
            String warmedPid = lines("starts").get(starts);
            var next = ask(player, "die", session);
            check(pid(next).equals(warmedPid) && !pid(next).equals(pid(answer)), "next turn used the background process");
            answer = next;
        }
        awaitLog(line -> line.contains("grok background restart paused player=" + player) && line.contains("deaths=4"));
        check(!CliResident.isLive(player) && lines("starts").size() == 4, "fourth death stops background restarts");
        var retry = ask(player, "follow-up", session);
        check(lines("starts").size() == 5 && retry.sessionId.equals(session), "a foreground turn can still reload");
        CliResident.end(player);
    }

    private static void failedBackgroundLoad() throws Exception {
        reset("normal");
        UUID player = UUID.randomUUID();
        Files.createFile(work.resolve("fail-load-once"));
        var first = ask(player, "die", null);
        awaitLog(line -> line.contains("grok background reload failed player=" + player));
        var next = ask(player, "follow-up", first.sessionId);
        check(lines("starts").size() == 3 && next.sessionId.equals(first.sessionId), "foreground retries after failed background load");
        check(lines("sessions").size() == 2, "failed background load did not create a new session");
        CliResident.end(player);
    }

    private static void reset(String mode) throws Exception {
        for (String trace : List.of("starts", "sessions", "models")) Files.deleteIfExists(work.resolve(trace));
        Files.writeString(work.resolve("mode"), mode);
    }

    private static List<String> lines(String name) throws Exception {
        return Files.readAllLines(work.resolve(name));
    }

    private static CliBackend.Result ask(UUID player, String prompt, String session) {
        var result = CliResident.ask(player, cli, "grok", prompt, List.of(), null, session);
        check(result.ok(), "turn succeeded: " + result.problem());
        return result;
    }

    private static String pid(CliBackend.Result result) {
        return result.text.substring(result.text.lastIndexOf('\n') + 1).split(" ", 2)[0];
    }

    private static String awaitLog(Predicate<String> matches) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        do {
            for (String line : LOGS) if (matches.test(line)) return line;
            Thread.sleep(10);
        } while (System.nanoTime() < deadline);
        throw new AssertionError("expected log missing: " + LOGS);
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    public static final class LogCapture implements SLF4JServiceProvider {
        public ILoggerFactory getLoggerFactory() {
            return name -> (Logger) Proxy.newProxyInstance(Logger.class.getClassLoader(), new Class<?>[]{Logger.class},
                    (proxy, method, args) -> {
                        if (name.equals("mine-chat-lm") && List.of("info", "warn").contains(method.getName())) {
                            Object[] parameters = args.length == 2 && args[1] instanceof Object[] values
                                    ? values : Arrays.copyOfRange(args, 1, args.length);
                            LOGS.add(MessageFormatter.arrayFormat((String) args[0], parameters).getMessage());
                        }
                        if (method.getReturnType() == boolean.class) return false;
                        return null;
                    });
        }
        public IMarkerFactory getMarkerFactory() { return new BasicMarkerFactory(); }
        public MDCAdapter getMDCAdapter() { return new BasicMDCAdapter(); }
        public String getRequestedApiVersion() { return "2.0.99"; }
        public void initialize() {}
    }
}
