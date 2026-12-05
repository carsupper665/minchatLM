package minechatlm;

import java.lang.reflect.Field;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import org.slf4j.ILoggerFactory;
import org.slf4j.IMarkerFactory;
import org.slf4j.Logger;
import org.slf4j.helpers.BasicMDCAdapter;
import org.slf4j.helpers.BasicMarkerFactory;
import org.slf4j.helpers.MessageFormatter;
import org.slf4j.spi.MDCAdapter;
import org.slf4j.spi.SLF4JServiceProvider;

public final class CliResidentExitTest {
    private static final LinkedBlockingQueue<String> LOGS = new LinkedBlockingQueue<>();

    public static void main(String[] args) throws Exception {
        System.setProperty("slf4j.provider", LogCapture.class.getName());
        Path tmp = Files.createTempDirectory("cli-resident-exit-");
        try {
            AiConfig.loadAt(tmp.resolve("config"));
            var cli = fixture(tmp);
            retryStormDuringTurn(cli);
            lateRetryAfterReply(cli);
            selfExitAndReload(cli);
        } finally {
            CliResident.shutdown();
            try (var paths = Files.walk(tmp)) {
                for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(path);
            }
        }
        System.out.println("CliResidentExitTest ok");
    }

    private static void lateRetryAfterReply(CliResolver.Resolved cli) throws Exception {
        UUID player = UUID.randomUUID();
        var chunk = new CompletableFuture<StringBuilder>();
        var allowReply = new CountDownLatch(1);
        var progress = new StreamEvents.Progress() {
            public void stage(String text) {}
            public void think(String text) {}
            public void tool(String name) {}
            public void answer(String text) {
                try {
                    chunk.complete(answerBuffer(player));
                    check(allowReply.await(5, TimeUnit.SECONDS), "released stdout reader");
                } catch (Exception e) {
                    chunk.completeExceptionally(e);
                    throw new AssertionError(e);
                }
            }
        };
        var ask = CompletableFuture.supplyAsync(() -> CliResident.ask(player, cli, "grok", "late-retry", List.of(), progress));
        // Hold the worker at final answer assembly while stdout consumes the result and late retry.
        Path marker = AiConfig.get().workDir().resolve("reader-ack");
        synchronized (chunk.get(5, TimeUnit.SECONDS)) {
            allowReply.countDown();
            await(() -> Files.exists(marker), "mock saw the acknowledgement after the late retry");
        }
        var first = ask.get(5, TimeUnit.SECONDS);
        check(first.ok(), "first turn succeeded");
        long pid = Long.parseLong(first.text);
        CliResident.reapOnce(System.currentTimeMillis() + 60_000);
        check(!Files.exists(marker.resolveSibling("cancel-received"))
                && ProcessHandle.of(pid).filter(ProcessHandle::isAlive).isPresent() && CliResident.isLive(player),
                "late retry must not cancel the completed turn and kill its CLI");
        var second = CliResident.ask(player, cli, "grok", "follow-up", List.of(), null, first.sessionId);
        check(second.ok() && second.text.equals(pid + " continued"), "follow-up reused the same process");
        CliResident.end(player);
    }

    private static void retryStormDuringTurn(CliResolver.Resolved cli) throws Exception {
        UUID player = UUID.randomUUID();
        var first = CliResident.ask(player, cli, "grok", "retry-storm", List.of(), null);
        check(!first.ok() && first.text.contains("重試過多"), "retry storm during a turn still cancels it: " + first.text);
        check(CliResident.isLive(player), "cancelled turn keeps the process");
        CliResident.end(player);
    }

    private static StringBuilder answerBuffer(UUID player) throws ReflectiveOperationException {
        Field slots = CliResident.class.getDeclaredField("SLOTS");
        slots.setAccessible(true);
        Object slot = ((Map<?, ?>) slots.get(null)).get(player);
        Field answer = slot.getClass().getDeclaredField("answer");
        answer.setAccessible(true);
        return (StringBuilder) answer.get(slot);
    }

    private static void selfExitAndReload(CliResolver.Resolved cli) throws Exception {
        UUID player = UUID.randomUUID();
        var first = CliResident.ask(player, cli, "grok", "self-exit", List.of(), null);
        check(first.ok(), "turn succeeded before exit");
        long pid = Long.parseLong(first.text);
        await(() -> ProcessHandle.of(pid).filter(ProcessHandle::isAlive).isEmpty(), "mock exited on its own");
        // Pause the next ask after it selects the dead slot, while the reaper removes that slot.
        var selected = new CountDownLatch(1);
        var reaped = new CountDownLatch(1);
        var checks = new AtomicInteger();
        var followUp = CompletableFuture.supplyAsync(() -> CliResident.ask(player, player, cli, "grok",
                "follow-up", List.of(), null, first.sessionId, "", () -> {
                    if (checks.incrementAndGet() == 2) {
                        selected.countDown();
                        awaitLatch(reaped);
                    }
                    return false;
                }));
        try {
            check(selected.await(5, TimeUnit.SECONDS), "follow-up selected the old slot");
            CliResident.reapOnce(System.currentTimeMillis());
        } finally {
            reaped.countDown();
        }
        String log = null;
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (System.nanoTime() < deadline) {
            String line = LOGS.poll(100, TimeUnit.MILLISECONDS);
            if (line != null && line.contains("resident CLI died player=" + player)) {
                log = line;
                break;
            }
        }
        check(log != null && log.contains("exitCode=37") && log.matches("(?s).*uptimeSeconds=\\d+.*")
                && log.contains("worker ended unexpectedly"), "exit details include stderr tail: " + log);
        check(!log.contains("early diagnostic") && log.contains("[redacted]") && !log.contains("q7J4s2"), "tail is bounded and redacted");
        var second = followUp.get(5, TimeUnit.SECONDS);
        check(second.ok() && second.sessionId.equals(first.sessionId) && second.text.endsWith(" loaded")
                && !second.text.startsWith(pid + " "), "first follow-up started a new process and loaded the prior session");
        CliResident.end(player);
    }

    private static CliResolver.Resolved fixture(Path tmp) throws Exception {
        Path fixture = Path.of(System.getProperty("minechatlm.root", "."), "scripts", "mock-grok-exit");
        Path path = Files.copy(fixture, tmp.resolve("mock-grok-exit")).toAbsolutePath();
        check(path.toFile().setExecutable(true), "mock is executable");
        return new CliResolver.Resolved(path, false, path.toString());
    }

    private static void awaitLatch(CountDownLatch latch) {
        try {
            check(latch.await(5, TimeUnit.SECONDS), "reaper completed");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new AssertionError(e);
        }
    }

    private static void await(BooleanSupplier condition, String message) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (!condition.getAsBoolean() && System.nanoTime() < deadline) Thread.sleep(10);
        check(condition.getAsBoolean(), message);
    }

    private static void check(boolean passed, String message) {
        if (!passed) throw new AssertionError(message);
    }

    public static final class LogCapture implements SLF4JServiceProvider {
        public ILoggerFactory getLoggerFactory() {
            return name -> (Logger) Proxy.newProxyInstance(Logger.class.getClassLoader(), new Class<?>[]{Logger.class},
                    (proxy, method, args) -> {
                        if (method.getName().equals("info") && name.equals("mine-chat-lm")) {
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
