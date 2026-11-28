package lunchtime.ai;

import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import javax.imageio.ImageIO;
import lunchtime.ai.net.AiS2C;

/**
 * 【問題重現測試】T-01（REV-01、REV-02）：
 * 1. REV-01：當玩家經由 F7（images 為空、圖片在 rawList）上傳圖片且已達 cfg.imagesPerDay 上限時，
 *    AskService.ask 必須拒絕請求且不遞增 asksToday / imagesToday。
 * 2. REV-01：RawImage 為 PNG bytes 時，寫入 ConversationStore 的圖片檔名副檔名應為 .png 而非硬編碼 .jpg。
 *
 * <p>執行條件：依賴 AskService / AiS2C（含 net.minecraft.*），需在具備 testenv 的環境下編譯執行。
 * REV-01 修正前本測試預期失敗（exit 1）；修正後應通過並納入 scripts/run-tests.sh。
 */
public final class AskQuotaReproTest {
    private static int fails = 0;

    /** 最小假 AiPeer，用來隔離 Minecraft ServerPlayer 並蒐集 S2C 封包。 */
    static final class FakePeer implements AiPeer {
        final UUID id;
        final String name;
        final List<AiS2C> sent = new ArrayList<>();

        FakePeer(UUID id, String name) {
            this.id = id;
            this.name = name;
        }

        @Override public UUID uuid() { return id; }
        @Override public String name() { return name; }
        @Override public void send(AiS2C payload) { sent.add(payload); }
        @Override public boolean allowed() { return true; }
        @Override public String denyMessage() { return ""; }
        @Override public boolean canEdit() { return false; }
        @Override public boolean local() { return true; }
        @Override public boolean integrated() { return true; }
        @Override public void runMain(Runnable task) { task.run(); }
        @Override public GameContext capture() { return new GameContext(); }
    }

    public static void main(String[] args) throws Exception {
        Path tmp = Files.createTempDirectory("lunchtime-ask-quota");
        AiConfig.loadAt(tmp);
        SessionStore.load();
        ConversationStore.resetCache();

        byte[] png = tinyPng();
        try {
            testRawListQuotaEnforced(tmp, png);
            testRawImagePngExtensionRecorded(tmp, png);
            testShutdownReleasesDiscardedCompact();
        } finally {
            AskService.shutdown();
        }

        if (fails > 0) {
            System.err.println("AskQuotaReproTest FAILED " + fails + "（預期：REV-01 修正前會失敗）");
            System.exit(1);
        }
        System.out.println("AskQuotaReproTest ok");
    }

    static void testRawListQuotaEnforced(Path tmp, byte[] png) {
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
