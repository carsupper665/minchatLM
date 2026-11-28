package lunchtime.ai;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 2.6.3 freeze repro: measures how long the *calling* ("main") thread is blocked by
 * the operations the game performs on its main thread around an image ask:
 *   1. Pictures.compressAndSave of a 2–5 MB screenshot (AiDispatch ASK runs it on the main thread)
 *   2. CliResident.end() (/new, 清空, logout, local brain stop) while an image prompt is in flight
 *   3. an agent->client ACP request (session/request_permission) during the prompt
 *   4. progress callback flood (one S2C packet each)
 * Prints timings; does not assert (used for before/after evidence). Mock knobs come from env.
 */
public final class FreezeRepro {
    public static void main(String[] args) throws Exception {
        Path mock = Path.of(args[0]).toAbsolutePath();
        Path shots = Path.of(args[1]).toAbsolutePath();
        Path tmp = Files.createTempDirectory("lt-freeze-");
        AiConfig.loadAt(tmp.resolve("config").resolve("lunchtime-ai"));
        AiConfig.get().timeoutSeconds = 45;
        CliResolver.Resolved cli = new CliResolver.Resolved(mock, false, mock.toString());

        // 1. image decode/compress cost on the calling thread
        Pictures.Saved saved = null;
        for (String name : new String[] {"shot-1920.png", "shot-2560.png", "shot-noise-4mb.png"}) {
            byte[] raw = Files.readAllBytes(shots.resolve(name));
            long t0 = System.nanoTime();
            Pictures.Saved s = Pictures.compressAndSave(raw, "image/png", tmp.resolve("up-" + name));
            long ms = (System.nanoTime() - t0) / 1_000_000;
            System.out.println("compressAndSave " + name + " raw=" + raw.length + " -> " + s.bytes + " bytes "
                    + s.width + "x" + s.height + " in " + ms + " ms (2.6.2: game main thread in AiDispatch.ASK; 2.6.3: AI worker)");
            if (saved == null || s.bytes > saved.bytes) saved = s;
        }

        UUID player = UUID.randomUUID();
        AtomicInteger progressCalls = new AtomicInteger();
        StreamEvents.Progress progress = new StreamEvents.Progress() {
            public void stage(String s) { progressCalls.incrementAndGet(); }
            public void think(String d) { progressCalls.incrementAndGet(); }
            public void answer(String d) { progressCalls.incrementAndGet(); }
            public void tool(String l) { progressCalls.incrementAndGet(); }
        };
        // warm: first text ask opens the process
        long t0 = System.nanoTime();
        CliBackend.Result first = CliResident.ask(player, cli, "grok", "第一問", List.of(), progress);
        System.out.println("first ask ok=" + first.ok() + " in " + (System.nanoTime() - t0) / 1_000_000 + " ms, progress calls="
                + progressCalls.get());

        // 2+3. image ask on a worker; main thread then calls end() as /new would
        progressCalls.set(0);
        final Pictures.Saved img = saved;
        long[] askMs = new long[1];
        CliBackend.Result[] res = new CliBackend.Result[1];
        Thread worker = new Thread(() -> {
            long a = System.nanoTime();
            res[0] = CliResident.ask(player, cli, "grok", "第二問：看圖", List.of(img), progress);
            askMs[0] = (System.nanoTime() - a) / 1_000_000;
        }, "lunchtime-ai-worker");
        worker.start();
        Thread.sleep(Long.getLong("repro.endAfterMs", 1500));
        long e0 = System.nanoTime();
        if (Boolean.parseBoolean(System.getProperty("repro.callEnd", "true"))) {
            CliResident.end(player);
            System.out.println("CliResident.end() during image prompt blocked the calling thread for "
                    + (System.nanoTime() - e0) / 1_000_000 + " ms");
        }
        worker.join(120_000);
        System.out.println("image ask finished ok=" + (res[0] != null && res[0].ok()) + " in " + askMs[0]
                + " ms; progress callbacks=" + progressCalls.get()
                + (res[0] != null && !res[0].ok() ? " problem=" + res[0].problem() : ""));
        CliResident.shutdown();
        System.exit(0);
    }
}
