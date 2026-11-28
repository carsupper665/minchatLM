package lunchtime.ai;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.LocalTime;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Opt-in main-thread stall detector (test builds / bug reports).
 * Enable with {@code -Dlunchtime.ai.watchdog=200} (threshold in ms). Each watched
 * thread calls {@link #beat} once per frame / tick. A sampler thread checks every
 * 25 ms; when a thread has not beaten for longer than the threshold it samples that
 * thread's stack (keeping the deepest {@code lunchtime.ai} frame seen) and, once the
 * thread beats again, writes one entry with the stall length to
 * {@code logs/lunchtime-watchdog.log}. Off by default: no thread, no cost.
 */
public final class Watchdog {
    private static final int THRESHOLD = Integer.getInteger("lunchtime.ai.watchdog", 0);
    private static final Map<String, Slot> SLOTS = new ConcurrentHashMap<>();
    private static volatile Path out;
    private static volatile boolean started;
    public static final AtomicInteger STALLS = new AtomicInteger();
    public static final AtomicInteger OUR_STALLS = new AtomicInteger();

    private static final class Slot {
        final Thread thread;
        volatile long last = System.nanoTime();
        long stallStart;
        String sample;
        boolean ours;
        int samples;
        long ongoingAt;
        Slot(Thread t) { thread = t; }
    }

    private Watchdog() {}

    public static boolean enabled() { return THRESHOLD > 0; }

    public static void setOutput(Path gameDir) {
        if (!enabled() || gameDir == null) return;
        out = gameDir.resolve("logs").resolve("lunchtime-watchdog.log");
    }

    /** Call from the watched thread once per frame / tick. */
    public static void beat(String name) {
        if (THRESHOLD <= 0) return;
        Slot s = SLOTS.get(name);
        if (s == null || s.thread != Thread.currentThread()) {
            s = new Slot(Thread.currentThread());
            SLOTS.put(name, s);
        }
        long now = System.nanoTime();
        if (s.stallStart != 0) {
            long ms = (now - s.stallStart) / 1_000_000L + THRESHOLD;
            report(name, ms, s);
            s.stallStart = 0;
            s.sample = null;
            s.ours = false;
            s.samples = 0;
            s.ongoingAt = 0;
        }
        s.last = now;
        start();
    }

    private static synchronized void start() {
        if (started) return;
        started = true;
        Thread t = new Thread(Watchdog::loop, "lunchtime-ai-watchdog");
        t.setDaemon(true);
        t.start();
        write("watchdog on, threshold " + THRESHOLD + " ms");
    }

    private static void loop() {
        while (true) {
            try { Thread.sleep(25); } catch (InterruptedException e) { return; }
            long now = System.nanoTime();
            for (Map.Entry<String, Slot> e : SLOTS.entrySet()) {
                Slot s = e.getValue();
                long idle = (now - s.last) / 1_000_000L;
                if (idle < THRESHOLD || !s.thread.isAlive()) continue;
                if (s.stallStart == 0) s.stallStart = s.last + THRESHOLD * 1_000_000L;
                StackTraceElement[] st = s.thread.getStackTrace();
                boolean ours = false;
                for (StackTraceElement el : st) {
                    if (el.getClassName().startsWith("lunchtime.ai") && !el.getClassName().endsWith("Watchdog")) { ours = true; break; }
                }
                s.samples++;
                // keep the first sample that shows our code; otherwise the latest
                if (s.sample == null || (ours && !s.ours) || !s.ours) {
                    s.sample = format(st);
                    s.ours = ours;
                }
                // A thread that never comes back would otherwise never be reported: log it while it is stuck.
                if (idle >= 2000 && now - s.ongoingAt >= 10_000_000_000L) {
                    s.ongoingAt = now;
                    write("STALL-ONGOING thread=" + e.getKey() + " ms=" + idle + " ours=" + ours + "\n" + format(st));
                }
            }
        }
    }

    private static void report(String name, long ms, Slot s) {
        STALLS.incrementAndGet();
        if (s.ours) OUR_STALLS.incrementAndGet();
        write("STALL thread=" + name + " ms=" + ms + " ours=" + s.ours + " samples=" + s.samples
                + "\n" + (s.sample == null ? "  (no sample)" : s.sample));
    }

    private static String format(StackTraceElement[] st) {
        StringBuilder sb = new StringBuilder();
        int n = Math.min(st.length, 40);
        for (int i = 0; i < n; i++) sb.append("    at ").append(st[i]).append('\n');
        if (st.length > n) sb.append("    ... ").append(st.length - n).append(" more\n");
        return sb.toString();
    }

    private static void write(String line) {
        String msg = LocalTime.now() + " " + line;
        LunchtimeAi.LOGGER.warn("[lunchtime-ai] watchdog: {}", line.lines().findFirst().orElse(line));
        Path p = out;
        if (p == null) return;
        try {
            Files.createDirectories(p.getParent());
            Files.writeString(p, msg + "\n", StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        } catch (IOException ignored) {}
    }
}
