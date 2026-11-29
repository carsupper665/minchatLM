package lunchtime.ai.client;

import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.UUID;
import lunchtime.ai.AiConfig;
import lunchtime.ai.AiDispatch;
import lunchtime.ai.AiPeer;
import lunchtime.ai.AskService;
import lunchtime.ai.ConversationStore;
import lunchtime.ai.GameContext;
import lunchtime.ai.KbGateway;
import lunchtime.ai.KnowledgeBase;
import lunchtime.ai.KnowledgeIndex;
import lunchtime.ai.SessionStore;
import lunchtime.ai.net.AiC2S;
import lunchtime.ai.net.AiS2C;
import net.minecraft.client.Minecraft;

/**
 * 2.6.0 本地模式：the same brain the server runs (CLI + KB gateway/MCP + BM25 + session
 * resume/compaction + 清空/復原), hosted inside this client JVM.
 * Storage: &lt;gameDir&gt;/config/lunchtime-ai/local/ (config.json seeded from the singleplayer
 * config one level up on first run). Never runs while an integrated server owns the statics.
 */
public final class LocalBrain {
    private static volatile boolean running;
    private static volatile Peer PEER;
    private static volatile int kbGeneration;

    private LocalBrain() {}

    public static boolean running() { return running; }

    public static Path root() {
        Minecraft mc = Minecraft.getInstance();
        Path game = mc.gameDirectory.toPath().toAbsolutePath().normalize();
        return game.resolve("config").resolve("lunchtime-ai").resolve("local");
    }

    /** Main thread. */
    public static synchronized void start() {
        if (running) return;
        Minecraft mc = Minecraft.getInstance();
        if (mc.hasSingleplayerServer()) {
            LunchtimeAiClient.LOGGER.warn("[lunchtime-ai-client] local brain not started: integrated server owns the AI");
            return;
        }
        Path r = root();
        seed(r);
        AiConfig.loadAt(r);
        SessionStore.load();
        ConversationStore.resetCache();
        AskService.start();
        UUID id = mc.player != null ? mc.player.getUUID() : mc.getUser().getProfileId();
        String name = mc.getUser().getName();
        PEER = new Peer(id == null ? UUID.nameUUIDFromBytes(name.getBytes()) : id, name);
        ConversationStore.warmAsync(PEER.uuid());
        running = true;
        LunchtimeAiClient.LOGGER.info("[lunchtime-ai-client] local brain started root={} backend={} cliPath={}",
                r, AiConfig.get().backend, AiConfig.get().cliPath);
        rebuildKb(8000);
        try { LocalStructures.onBrainStart(); } catch (Throwable t) {
            LunchtimeAiClient.LOGGER.warn("[lunchtime-ai-client] structure search init failed: {}", t.toString());
        }
    }

    /** Safe from any thread. */
    public static synchronized void stop() {
        if (!running) return;
        running = false;
        kbGeneration++;
        try { SessionStore.save(); } catch (Exception ignored) {}
        AskService.shutdown();
        ConversationStore.flushDisk();
        KbGateway.stop();
        try { LocalStructures.onBrainStop(); } catch (Throwable ignored) {}
        PEER = null;
        LunchtimeAiClient.LOGGER.info("[lunchtime-ai-client] local brain stopped");
    }

    /** Main thread: run one request against the local brain. */
    public static void handle(AiC2S p) {
        Peer peer = PEER;
        if (!running || peer == null) {
            ClientNet.apply(AiS2C.error(p.requestId, "本地 AI 尚未啟動。"));
            return;
        }
        try {
            AiDispatch.handle(peer, p);
        } catch (Exception e) {
            LunchtimeAiClient.LOGGER.warn("[lunchtime-ai-client] local request failed: {}", e.toString());
            peer.send(AiS2C.error(p.requestId, "本地處理失敗：" + e.getMessage()));
        }
    }

    /** Server re-synced recipes (e.g. /reload): rebuild the local index with the new list. */
    public static void onRecipesUpdated() {
        if (running) rebuildKb(0);
    }

    /**
     * Build the KB from this client's mods folder (jar data: lang, recipes, tags, loot, ponder,
     * FAQ) and merge the server-synced recipe list. Waits up to {@code waitMs} for the first
     * recipe sync after joining.
     */
    private static void rebuildKb(long waitMs) {
        final int gen = ++kbGeneration;
        Thread t = new Thread(() -> {
            long end = System.currentTimeMillis() + waitMs;
            while (ClientRecipes.last() == null && System.currentTimeMillis() < end && gen == kbGeneration) {
                try { Thread.sleep(200); } catch (InterruptedException e) { return; }
            }
            if (gen != kbGeneration || !running) return;
            Map<String, KnowledgeIndex.RecipeInfo> synced = ClientRecipes.last();
            KnowledgeBase.ensureExtracted(idx -> {
                if (synced == null || synced.isEmpty()) {
                    return "本地模式：尚未收到伺服器同步的配方，只用模組檔內配方";
                }
                return "本地模式：" + idx.mergeSyncedRecipes(synced);
            }, () -> !running || kbGeneration != gen);
            if (!running && !Minecraft.getInstance().hasSingleplayerServer()) {
                KbGateway.stop(); // disconnected while building: do not leave the gateway running
                return;
            }
            LunchtimeAiClient.LOGGER.info("[lunchtime-ai-client] local KB: {}", KnowledgeBase.status());
            Peer peer = PEER;
            if (peer != null && running) {
                Minecraft.getInstance().execute(() -> {
                    if (running && PEER == peer) {
                        try { AiDispatch.handle(peer, AiC2S.refresh()); } catch (Exception ignored) {}
                    }
                });
            }
        }, "lunchtime-ai-local-kb");
        t.setDaemon(true);
        t.start();
    }

    /** First run: copy the singleplayer config.json and any custom FAQ files into the local root. */
    private static void seed(Path r) {
        try {
            Files.createDirectories(r);
            Path parent = r.getParent();
            Path cfg = r.resolve("config.json");
            Path parentCfg = parent.resolve("config.json");
            if (!Files.exists(cfg) && Files.isRegularFile(parentCfg)) {
                Files.copy(parentCfg, cfg);
                LunchtimeAiClient.LOGGER.info("[lunchtime-ai-client] seeded local config from {}", parentCfg);
            }
            Path faq = r.resolve("faq");
            Path parentFaq = parent.resolve("faq");
            if (Files.isDirectory(parentFaq)) {
                Files.createDirectories(faq);
                try (DirectoryStream<Path> ds = Files.newDirectoryStream(parentFaq, "*.md")) {
                    for (Path f : ds) {
                        Path dst = faq.resolve(f.getFileName().toString());
                        if (!Files.exists(dst)) Files.copy(f, dst);
                    }
                }
            }
        } catch (Exception e) {
            LunchtimeAiClient.LOGGER.warn("[lunchtime-ai-client] local seed failed: {}", e.toString());
        }
    }

    /** The local player as an AI peer: always allowed, may edit its own (local) settings. */
    static final class Peer implements AiPeer {
        private final UUID id;
        private final String name;

        Peer(UUID id, String name) {
            this.id = id;
            this.name = name;
        }

        @Override public UUID uuid() { return id; }
        @Override public String name() { return name; }

        @Override public void send(AiS2C payload) {
            // Always queue so UI updates happen on the render thread, after the current handler returns.
            Minecraft.getInstance().tell(() -> {
                if (running && PEER == this) ClientNet.apply(payload);
            });
        }

        @Override public boolean allowed() { return true; }
        @Override public String denyMessage() { return ""; }
        @Override public boolean canEdit() { return true; }
        @Override public boolean local() { return true; }
        @Override public boolean integrated() { return false; }
        @Override public void runMain(Runnable task) { Minecraft.getInstance().execute(task); }
        @Override public GameContext capture() { return GameContext.capture(Minecraft.getInstance().player); }
    }
}
