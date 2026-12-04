package minechatlm;

import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import javax.imageio.ImageIO;
import minechatlm.net.AiS2C;

/**
 * 【問題重現測試】T-01（REV-01、REV-02）：
 * 1. REV-01：當玩家經由 F7（images 為空、圖片在 rawList）上傳圖片且已達 cfg.imagesPerDay 上限時，
 *    AskService.ask 必須拒絕請求且不遞增 asksToday / imagesToday。
 * 2. REV-01：RawImage 為 PNG bytes 時，寫入 ConversationStore 的圖片檔名副檔名應為 .png 而非硬編碼 .jpg。
 *
 * <p>執行條件：依賴 AskService / AiS2C（含 net.minecraft.*），需在具備 testenv 的環境下編譯執行。
 * 另驗證壓縮拒收與重試的記帳，以及配額拒收和 shutdown 的 busy 清理。
 */
public final class AskQuotaReproTest {
    private static int fails = 0;

    /** 最小假 AiPeer，用來隔離 Minecraft ServerPlayer 並蒐集 S2C 封包。 */
    static final class FakePeer implements AiPeer {
        final UUID id;
        final String name;
        final List<AiS2C> sent = new CopyOnWriteArrayList<>();
        Consumer<AiS2C> onSend = payload -> {};

        FakePeer(UUID id, String name) {
            this.id = id;
            this.name = name;
        }

        @Override public UUID uuid() { return id; }
        @Override public String name() { return name; }
        @Override public void send(AiS2C payload) {
            sent.add(payload);
            onSend.accept(payload);
        }
        @Override public boolean allowed() { return true; }
        @Override public String denyMessage() { return ""; }
        @Override public boolean canEdit() { return false; }
        @Override public boolean local() { return true; }
        @Override public boolean integrated() { return true; }
        @Override public void runMain(Runnable task) { task.run(); }
        @Override public GameContext capture() { return new GameContext(); }
    }

    public static void main(String[] args) throws Exception {
        Path tmp = Files.createTempDirectory("mine-chat-lm-ask-quota");
        AiConfig.loadAt(tmp);
        AiConfig.get().cliPath = Files.createFile(tmp.resolve("fake-cli")).toString();
        SessionStore.load();
        ConversationStore.resetCache();

        byte[] png = tinyPng();
        try {
            testCompactRejectionPreservesQuota(tmp, png);
            AskService.shutdown();
            testQuotaRejectionsReleaseBusy(tmp, png);
            testRawImagePngExtensionRecorded(tmp, png);
            testShutdownReleasesDiscardedCompact();
        } finally {
            AskService.shutdown();
        }

        if (fails > 0) {
            System.err.println("AskQuotaReproTest FAILED " + fails);
            System.exit(1);
        }
        System.out.println("AskQuotaReproTest ok");
    }

    static void testCompactRejectionPreservesQuota(Path tmp, byte[] png) throws Exception {
        AiConfig cfg = AiConfig.get();
        cfg.backend = "local";
        cfg.cooldownSeconds = 60;
        cfg.dailyCap = 5;
        cfg.imagesPerDay = 5;
        cfg.maxImagesPerAsk = 3;

        FakePeer peer = new FakePeer(UUID.randomUUID(), "CompactTester");
        PlayerSession session = SessionStore.get(peer.id, peer.name);
        session.grokSessionId = "sess-compact";
        long previousAsk = System.currentTimeMillis() - TimeUnit.MINUTES.toMillis(2);
        session.lastAskEpochMs = previousAsk;
        session.asksToday = 2;
        session.imagesToday = 1;
        AskService.RawImage raw = new AskService.RawImage(png, "image/png", tmp.resolve("compact-retry"));

        CountDownLatch compactFinishing = new CountDownLatch(1);
        CountDownLatch releaseCompact = new CountDownLatch(1);
        Thread caller = Thread.currentThread();
        // Pause the worker at its final INFO packet, while it still holds the compact lock.
        peer.onSend = payload -> {
            if (payload.kind == AiS2C.INFO && Thread.currentThread() != caller) {
                compactFinishing.countDown();
                try {
                    if (!releaseCompact.await(10, TimeUnit.SECONDS)) {
                        throw new AssertionError("等待測試放行壓縮逾時");
                    }
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
        };
        eq("壓縮已受理", "正在 compact…", AskService.compactConversation(peer));
        try {
            if (!compactFinishing.await(10, TimeUnit.SECONDS)) {
                throw new AssertionError("等待壓縮通知逾時");
            }
            AskService.ask(peer, "幫我看這張圖", List.of(), List.of(raw), 301, false, "");
            ok("壓縮期間拒收有圖提問", peer.sent.stream().anyMatch(
                    p -> p.kind == AiS2C.ERROR && p.text.contains("目前正在壓縮對話")));
            eq("壓縮拒收保留原時間戳", previousAsk, session.lastAskEpochMs);
            eq("壓縮拒收保留原提問數", 2, session.asksToday);
            eq("壓縮拒收保留原圖片數", 1, session.imagesToday);
        } finally {
            releaseCompact.countDown();
        }
        awaitWorkerBarrier();

        peer.sent.clear();
        long retryStarted = System.currentTimeMillis();
        AskService.ask(peer, "幫我看這張圖", List.of(), List.of(raw), 302, false, "");
        ok("壓縮結束後可立即重試", peer.sent.stream().noneMatch(p -> p.kind == AiS2C.ERROR));
        ok("受理後更新冷卻時間戳", session.lastAskEpochMs >= retryStarted);
        eq("重試只增加一次提問數", 3, session.asksToday);
        eq("重試只增加一次圖片數", 2, session.imagesToday);
    }

    static void testQuotaRejectionsReleaseBusy(Path tmp, byte[] png) throws Exception {
        AiConfig cfg = AiConfig.get();
        cfg.imagesPerDay = 2;
        cfg.maxImagesPerAsk = 3;
        cfg.cooldownSeconds = 0;
        cfg.dailyCap = 40;
        cfg.backend = "local";

        UUID uid = UUID.randomUUID();
        FakePeer peer = new FakePeer(uid, "QuotaTester");
        PlayerSession session = SessionStore.get(uid, "QuotaTester");
        session.rollDaily(PlayerSession.today(cfg));
        session.imagesToday = 2;
        session.asksToday = 1;

        AskService.RawImage raw = new AskService.RawImage(png, "image/png", tmp.resolve("img1"));
        AskService.ask(peer, "幫我看這張圖", List.of(), List.of(raw), 101, false, "");

        boolean gotQuotaErr = peer.sent.stream().anyMatch(
                p -> p.kind == AiS2C.ERROR && p.text.contains("今天的圖片次數已用完（2 / 2）"));
        ok("REV-01 rawList 應觸發 imagesPerDay 上限拒絕", gotQuotaErr);
        eq("REV-01 被拒絕後 imagesToday 不應遞增", 2, session.imagesToday);
        eq("REV-01 被拒絕後 asksToday 不應遞增", 1, session.asksToday);
        assertCanCompactAfterRejection(peer, session, "圖片上限");

        FakePeer capped = new FakePeer(UUID.randomUUID(), "DailyCapTester");
        PlayerSession cappedSession = SessionStore.get(capped.id, capped.name);
        cappedSession.asksToday = cfg.dailyCap;
        AskService.ask(capped, "再次提問", List.of(), 103, false, "");
        ok("每日提問上限拒收", capped.sent.stream().anyMatch(
                p -> p.kind == AiS2C.ERROR && p.text.contains("今天的提問次數已用完")));
        assertCanCompactAfterRejection(capped, cappedSession, "每日提問上限");

        cfg.cooldownSeconds = 60;
        FakePeer coolingDown = new FakePeer(UUID.randomUUID(), "CooldownTester");
        PlayerSession cooldownSession = SessionStore.get(coolingDown.id, coolingDown.name);
        cooldownSession.lastAskEpochMs = System.currentTimeMillis();
        AskService.ask(coolingDown, "再次提問", List.of(), 104, false, "");
        ok("冷卻期間拒收", coolingDown.sent.stream().anyMatch(
                p -> p.kind == AiS2C.ERROR && p.text.contains("冷卻中")));
        assertCanCompactAfterRejection(coolingDown, cooldownSession, "冷卻");
    }

    private static void assertCanCompactAfterRejection(FakePeer peer, PlayerSession session, String rejection)
            throws Exception {
        session.grokSessionId = "sess-quota-rejection";
        eq(rejection + "拒收後可壓縮", "正在 compact…", AskService.compactConversation(peer));
        awaitWorkerBarrier();
    }

    private static void awaitWorkerBarrier() throws Exception {
        // The barrier runs after compact's finally has released the hold.
        var workerField = AskService.class.getDeclaredField("WORKER");
        workerField.setAccessible(true);
        var worker = (ExecutorService) workerField.get(null);
        ok("壓縮工作已送進 worker", worker != null);
        if (worker == null) return;
        worker.submit(() -> {}).get(10, TimeUnit.SECONDS);
    }

    static void testRawImagePngExtensionRecorded(Path tmp, byte[] png) {
        AiConfig cfg = AiConfig.get();
        cfg.imagesPerDay = 10;
        cfg.cooldownSeconds = 0;
        cfg.backend = "local";

        UUID uid = UUID.randomUUID();
        FakePeer peer = new FakePeer(uid, "ExtTester");
        AskService.RawImage raw = new AskService.RawImage(png, "image/png", tmp.resolve("shot_01"));
        AskService.ask(peer, "這是什麼方塊", List.of(), List.of(raw), 102, false, "");

        List<ConversationStore.Msg> msgs = ConversationStore.get(uid);
        ok("ConversationStore 已記錄使用者訊息", !msgs.isEmpty());
        if (!msgs.isEmpty()) {
            List<String> names = msgs.get(0).images;
            ok("REV-01 PNG RawImage 應記錄為 .png 而非 .jpg（實際=" + names + "）",
                    names.size() == 1 && names.get(0).endsWith(".png"));
        }
    }

    /**
     * A compact queued behind a blocked ask is discarded by shutdownNow() and never
     * runs its finally. After the next start, that player must be able to ask, and a
     * late finally from the old worker must not drop the new ask's busy hold.
     */
    static void testShutdownReleasesDiscardedCompact() throws Exception {
        Thread.sleep(300); // the previous ask is inside waitForKb, so the worker is occupied
        UUID uid = UUID.randomUUID();
        FakePeer peer = new FakePeer(uid, "RestartTester");
        PlayerSession session = SessionStore.get(uid, "RestartTester");
        session.grokSessionId = "sess-restart";

        String queued = AskService.compactConversation(peer);
        ok("compact 排在卡住的提問後面", queued.contains("正在 compact"));

        AskService.shutdown();
        AskService.start();
        peer.sent.clear();
        AskService.ask(peer, "重新連線後的提問", List.of(), List.of(), 201, false, "");
        boolean stuckCompacting = peer.sent.stream().anyMatch(
                p -> p.kind == AiS2C.ERROR && p.text.contains("壓縮"));
        ok("shutdown 丟掉的 compact 不會把玩家永久卡在 compacting", !stuckCompacting);

        Thread.sleep(400); // old worker's finally must not clear the new ask's hold
        String again = AskService.compactConversation(peer);
        ok("舊 worker 結束時不會放開新提問的 busy（實際=" + again + "）",
                again.contains("請等它結束再 compact"));
    }

    static byte[] tinyPng() throws Exception {
        BufferedImage img = new BufferedImage(8, 8, BufferedImage.TYPE_INT_ARGB);
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        ImageIO.write(img, "png", bos);
        return bos.toByteArray();
    }

    private static void ok(String name, boolean cond) {
        System.out.println((cond ? "ok   " : "FAIL ") + name);
        if (!cond) fails++;
    }

    private static void eq(String name, Object expected, Object actual) {
        boolean ok = expected == null ? actual == null : expected.equals(actual);
        System.out.println((ok ? "ok   " : "FAIL ") + name + (ok ? "" : " expected=" + expected + " actual=" + actual));
        if (!ok) fails++;
    }
}
