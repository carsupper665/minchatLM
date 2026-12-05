package minechatlm;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import com.google.gson.JsonObject;
import minechatlm.net.AiChannels;
import minechatlm.net.AiS2C;
import minechatlm.net.ImageFit;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;

public final class AskService {
    private static final SessionManager SESSIONS = new SessionManager();
    private static volatile ExecutorService WORKER;
    private static final AtomicInteger QUEUE = new AtomicInteger(0);
    /**
     * Bumped in {@link #shutdown()} before queued tasks are discarded. A task captures
     * the value when it takes a busy hold and only releases that hold if the generation
     * is still current, so a discarded task does not stick and a late {@code finally}
     * from the old worker cannot clear a hold taken after restart.
     */
    private static final AtomicInteger WORKER_EPOCH = new AtomicInteger(0);
    /**
     * Players with an in-flight ask or compact. Per-player, so one player's ask
     * does not block another's compact. Depth tracks queued asks for the same player;
     * {@link #COMPACTING} is the exclusive compact hold.
     */
    private static final Set<UUID> BUSY_PLAYERS = ConcurrentHashMap.newKeySet();
    private static final Set<UUID> COMPACTING = ConcurrentHashMap.newKeySet();
    private static final ConcurrentHashMap<UUID, AtomicInteger> BUSY_DEPTH = new ConcurrentHashMap<>();

    private AskService() {}

    public static int queueSize() { return QUEUE.get(); }

    /** Recreate the worker if it was shut down with the previous (integrated) server. */
    public static synchronized void start() {
        worker();
    }

    private static synchronized ExecutorService worker() {
        ExecutorService w = WORKER;
        if (w == null || w.isShutdown() || w.isTerminated()) {
            WORKER = Executors.newSingleThreadExecutor(r -> {
                Thread t = new Thread(r, "mine-chat-lm-worker");
                t.setDaemon(true);
                return t;
            });
            w = WORKER;
            MineChatLm.LOGGER.info("[mine-chat-lm] ask worker ready");
        }
        return w;
    }

    public static synchronized void shutdown() {
        SESSIONS.shutdown();
        // Drop holds for tasks shutdownNow() will discard (their finally never runs),
        // and invalidate holds already taken so a finishing old task cannot release
        // a hold created for the next server or local brain in this JVM.
        synchronized (BUSY_PLAYERS) {
            WORKER_EPOCH.incrementAndGet();
            BUSY_PLAYERS.clear();
            COMPACTING.clear();
            BUSY_DEPTH.clear();
            QUEUE.set(0);
        }
        ExecutorService w = WORKER;
        WORKER = null;
        if (w != null) w.shutdownNow();
        try { CliResident.shutdown(); } catch (Exception ignored) {}
    }

    static void closeSession(UUID player) {
        SESSIONS.close(player);
        try { CliResident.end(player); } catch (Exception ignored) {}
    }

    public static void ask(MinecraftServer server, ServerPlayer player, String question) {
        ask(server, player, question, List.of(), 0, true);
    }

    public static void ask(MinecraftServer server, ServerPlayer player, String question,
                           List<Pictures.Saved> images, int requestId) {
        ask(server, player, question, images, requestId, false, "");
    }

    /**
     * @param vanillaChat if true (the /ai command path), also post to the vanilla chat HUD.
     *        F7 UI asks must pass false so questions/replies stay in the advisor window only.
     */
    public static void ask(MinecraftServer server, ServerPlayer player, String question,
                           List<Pictures.Saved> images, int requestId, boolean vanillaChat) {
        ask(server, player, question, images, requestId, vanillaChat, "");
    }

    public static void ask(MinecraftServer server, ServerPlayer player, String question,
                           List<Pictures.Saved> images, int requestId, boolean vanillaChat,
                           String recipeContext) {
        ask(ServerPeer.of(player), question, images, requestId, vanillaChat, recipeContext);
    }

    /** Image bytes as received, joined and compressed on the AI worker. */
    public static final class RawImage {
        private final byte[][] parts;
        public final String mime;
        public final Path destNoExt;

        public RawImage(byte[] data, String mime, Path destNoExt) {
            this(new byte[][] {data}, mime, destNoExt);
        }

        RawImage(ImageInbox.ReceivedImage image, Path destNoExt) {
            this(image.parts(), image.mime(), destNoExt);
        }

        private RawImage(byte[][] parts, String mime, Path destNoExt) {
            this.parts = parts;
            this.mime = mime;
            this.destNoExt = destNoExt;
        }

        /** Test hook: sees the part count of every join, on the thread doing it. */
        static volatile java.util.function.IntConsumer joinObserver;

        private byte[] join() {
            var observer = joinObserver;
            if (observer != null) observer.accept(parts.length);
            if (parts.length == 1) return parts[0];
            int size = 0;
            for (byte[] part : parts) size += part.length;
            byte[] data = new byte[size];
            int offset = 0;
            for (byte[] part : parts) {
                System.arraycopy(part, 0, data, offset, part.length);
                offset += part.length;
            }
            return data;
        }

        private String sniffMime() {
            // History needs the filename before the worker runs. Only copy a split header.
            byte[] first = parts[0];
            if (parts.length == 1 || first.length >= 12) return ImageFit.sniff(first);
            byte[] header = new byte[12];
            int offset = 0;
            for (byte[] part : parts) {
                int length = Math.min(part.length, header.length - offset);
                System.arraycopy(part, 0, header, offset, length);
                offset += length;
                if (offset == header.length) return ImageFit.sniff(header);
            }
            return null;
        }
    }

    private static final ExecutorService IO = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "mine-chat-lm-io");
        t.setDaemon(true);
        return t;
    });

    /** Session file writes from main-thread paths go here (SessionStore.save is synchronized). */
    static void saveLater() {
        try { IO.execute(SessionStore::save); } catch (Exception e) { SessionStore.save(); }
    }

    /** Core ask path shared by the server (ServerPeer) and the client local brain. */
    public static void ask(AiPeer player, String question,
                           List<Pictures.Saved> images, int requestId, boolean vanillaChat,
                           String recipeContext) {
        ask(player, question, images, List.of(), requestId, vanillaChat, recipeContext);
    }

    /**
     * Main-thread part: validation, quota, GameContext capture only. {@code raws} are compressed
     * on the worker before the CLI runs.
     */
    public static void ask(AiPeer player, String question,
                           List<Pictures.Saved> images, List<RawImage> raws, int requestId, boolean vanillaChat,
                           String recipeContext) {
        final List<RawImage> rawList = raws == null ? List.of() : List.copyOf(raws);
        if (question == null || question.isBlank()) {
            if ((images == null || images.isEmpty()) && rawList.isEmpty()) {
                fail(player, requestId, "請輸入問題。用法：/ai <問題>；/ai status 看用量；/ai reset 開新 session。", vanillaChat);
                return;
            }
            question = "請看我附上的圖片，並用繁體中文說明或回答。";
        }
        String denied = AiDispatch.notProvidedReason(player);
        if (!denied.isEmpty()) {
            sendAskError(player, requestId, denied, vanillaChat);
            return;
        }
        AiConfig cfg = AiConfig.get();
        List<Pictures.Saved> imgs = images == null ? List.of() : new ArrayList<>(images);
        final int imageCount = imgs.size() + rawList.size();
        if (imageCount > cfg.maxImagesPerAsk) {
            fail(player, requestId, "一次最多附上 " + cfg.maxImagesPerAsk + " 張圖片。", vanillaChat);
            return;
        }
        final UUID id = player.uuid();
        boolean serverMode = !player.local();
        SessionManager.Seat seat = serverMode ? SESSIONS.reserve(id, cfg.maxSessions) : null;
        if (serverMode && seat == null) {
            sendAskError(player, requestId, "AI session 名額已滿，請稍後再試。", vanillaChat);
            return;
        }
        final int epoch = beginAsk(id);
        boolean queued = false;
        try {
            if (epoch < 0) {
                fail(player, requestId, "目前正在壓縮對話，請等它結束再提問。", vanillaChat);
                return;
            }
            queued = submitAsk(player, question, imgs, rawList, requestId, vanillaChat,
                    recipeContext, cfg, epoch);
        } finally {
            if (!queued && epoch >= 0) endBusy(id, epoch);
            if (seat != null) SESSIONS.finish(seat, queued);
        }
    }

    private static boolean submitAsk(AiPeer player, String question, List<Pictures.Saved> imgs,
                                     List<RawImage> rawList, int requestId, boolean vanillaChat,
                                     String recipeContext, AiConfig cfg, int epoch) {
        UUID id = player.uuid();
        int imageCount = imgs.size() + rawList.size();
        synchronized (SessionStore.class) {
            PlayerSession session = SessionStore.get(id, player.name());
            session.rollDaily(PlayerSession.today(cfg));
            long now = System.currentTimeMillis();
            if (cfg.cooldownSeconds > 0 && session.lastAskEpochMs > 0
                    && now - session.lastAskEpochMs < cfg.cooldownSeconds * 1000L) {
                long wait = (cfg.cooldownSeconds * 1000L - (now - session.lastAskEpochMs) + 999) / 1000;
                fail(player, requestId, "冷卻中，請再等 " + wait + " 秒。", vanillaChat);
                return false;
            }
            if (cfg.dailyCap > 0 && session.asksToday >= cfg.dailyCap) {
                fail(player, requestId, "今天的提問次數已用完（" + cfg.dailyCap + " 次，時區 " + cfg.dailyCapZone + "）。", vanillaChat);
                return false;
            }
            if (imageCount > 0 && cfg.imagesPerDay > 0
                    && session.imagesToday + imageCount > cfg.imagesPerDay) {
                fail(player, requestId, "今天的圖片次數已用完（" + session.imagesToday + " / " + cfg.imagesPerDay + "）。", vanillaChat);
                return false;
            }
            session.lastAskEpochMs = now;
            session.asksToday++;
            session.imagesToday += imageCount;
        }
        saveLater();
        GameContext ctx = player.capture();
        ActiveAsk.Info active = ActiveAsk.capture(id, player.name(), ctx);
        final String q = question.trim();
        final String recipeCtx = recipeContext == null ? "" : recipeContext;
        List<String> imageNames = new ArrayList<>();
        for (Pictures.Saved s : imgs) imageNames.add(s.path.getFileName().toString());
        for (RawImage r : rawList) imageNames.add(rawImageFileName(r));
        ConversationStore.addAsyncOnMain(id, "user", q, imageNames);
        int ahead = QUEUE.get();
        String thinking = "正在思考：「" + shorten(q, 40) + "」…"
                + (imageCount == 0 ? "" : "（" + imageCount + " 張圖片）")
                + (ahead > 0 ? "（前面還有 " + ahead + " 則在佇列）" : "（" + (player.local() ? "本機背景執行（本地模式）" : "伺服器背景執行") + "，不會卡 TPS）");
        if (vanillaChat) player.chatInfo(thinking);
        else pushProgress(player, requestId, "stage", thinking);
        pushStatus(player);
        QUEUE.incrementAndGet();
        List<Pictures.Saved> imgsFinal = imgs;
        int req = requestId;
        final boolean echoChat = vanillaChat;
        try {
            worker().execute(() -> {
            try {
                String[] out = new String[] {"", ""}; // answer, thinking
                ActiveAsk.begin(active);
                String answer;
                try {
                    List<Pictures.Saved> all = new ArrayList<>(imgsFinal);
                    if (!rawList.isEmpty()) {
                        pushProgress(player, req, "stage", "正在處理圖片…");
                        for (RawImage r : rawList) {
                            long t0 = System.nanoTime();
                            Pictures.Saved one = Pictures.compressAndSave(r.join(), r.mime, r.destNoExt);
                            MineChatLm.LOGGER.info("[mine-chat-lm] saved image {} ({} bytes, {}x{}, {}) in {} ms on {}",
                                    one.path, one.bytes, one.width, one.height, one.mime,
                                    (System.nanoTime() - t0) / 1_000_000, Thread.currentThread().getName());
                            if (one.note != null) pushProgress(player, req, "stage", one.note);
                            all.add(one);
                        }
                    }
                    answer = run(q, ctx, player, all, req, out, recipeCtx, active == null ? "" : active.id());
                } finally {
                    ActiveAsk.end(active);
                }
                MineChatLm.LOGGER.info("[mine-chat-lm] answer for {} ({} chars): {}", id, answer.length(), shorten(answer, 240));
                ConversationStore.add(id, "assistant", answer, List.of(), out[1]);
                if (echoChat) player.chatAnswer(answer);
                push(player, AiS2C.reply(req, answer));
                pushStatus(player);
            } catch (Exception e) {
                MineChatLm.LOGGER.warn("[mine-chat-lm] ask failed", e);
                if (echoChat) player.chatError("詢問失敗：" + e.getMessage());
                push(player, AiS2C.error(req, "詢問失敗：" + e.getMessage()));
            } finally {
                releaseQueue(epoch);
                endBusy(id, epoch);
                SessionStore.save();
            }
            });
        } catch (RuntimeException submitFailed) {
            releaseQueue(epoch);
            MineChatLm.LOGGER.warn("[mine-chat-lm] ask queue rejected", submitFailed);
            fail(player, requestId, "無法排入提問佇列：" + submitFailed.getMessage(), vanillaChat);
            return false;
        }
        return true;
    }

    /** Extension matches {@link Pictures#compressAndSave} (magic bytes, mime as fallback). */
    private static String rawImageFileName(RawImage r) {
        String mime = r.sniffMime();
        if (mime == null || mime.isBlank()) mime = r.mime;
        String name = r.destNoExt.getFileName().toString();
        return name + "." + ImageFit.ext(mime);
    }

    /** Queue an ask for this player. Returns the worker epoch, or {@code -1} when that player is compacting. */
    private static int beginAsk(UUID id) {
        synchronized (BUSY_PLAYERS) {
            if (COMPACTING.contains(id)) return -1;
            BUSY_DEPTH.computeIfAbsent(id, k -> new AtomicInteger()).incrementAndGet();
            BUSY_PLAYERS.add(id);
            return WORKER_EPOCH.get();
        }
    }

    /** Exclusive compact for this player. Returns the worker epoch, or {@code -1} when they are already busy. */
    private static int beginCompact(UUID id) {
        synchronized (BUSY_PLAYERS) {
            if (BUSY_PLAYERS.contains(id)) return -1;
            COMPACTING.add(id);
            BUSY_PLAYERS.add(id);
            BUSY_DEPTH.computeIfAbsent(id, k -> new AtomicInteger()).incrementAndGet();
            return WORKER_EPOCH.get();
        }
    }

    private static void endBusy(UUID id, int epoch) {
        synchronized (BUSY_PLAYERS) {
            if (epoch != WORKER_EPOCH.get()) return;
            AtomicInteger n = BUSY_DEPTH.get(id);
            int left = n == null ? 0 : n.decrementAndGet();
            if (left <= 0) {
                BUSY_DEPTH.remove(id);
                BUSY_PLAYERS.remove(id);
                COMPACTING.remove(id);
            }
        }
    }

    private static void releaseQueue(int epoch) {
        synchronized (BUSY_PLAYERS) {
            if (epoch != WORKER_EPOCH.get()) return;
            QUEUE.decrementAndGet();
        }
    }

    public static String statusOf(AiPeer player) {
        PlayerSession s = SessionStore.get(player.uuid(), player.name());
        CliResolver.Resolved cli = CliResolver.cached(AiConfig.get());
        String kind = CliResolver.kindOf(AiConfig.get(), cli);
        return s.statusLine(AiConfig.get())
                + "\n後端：" + CliResolver.labelOf(kind) + "（config=" + AiConfig.get().backend + "）"
                + "  CLI：" + (cli == null || !cli.usable() ? "（找不到）" : cli)
                + "\n知識庫：" + KnowledgeBase.status()
                + "\n結構搜尋：" + minechatlm.locate.StructureService.statusLine()
                + "\n佇列中：" + QUEUE.get()
                + "\n今日圖片：" + s.imagesToday + (AiConfig.get().imagesPerDay > 0 ? " / " + AiConfig.get().imagesPerDay : "");
    }

    public static String reset(AiPeer player) {
        PlayerSession s = SessionStore.get(player.uuid(), player.name());
        String old = s.hasGrokSession() ? s.grokSessionId : "無";
        s.resetCliSession();
        try { CliResident.end(player.uuid()); } catch (Exception ignored) {}
        saveLater();
        ConversationStore.addAsyncOnMain(player.uuid(), "system", "已重置 CLI session（舊的 " + old + " 不再續用）。", List.of());
        String msg = "已為你開一個新的 CLI session（舊的 " + old + " 不再續用）。下一次 /ai 會當成新對話。";
        pushStatus(player);
        return msg;
    }

    /**
     * Clears only this player's visible chat, the history we would inject into the
     * next prompt, and their CLI resume id. Does not touch other players or the KB.
     * A 60s in-memory snapshot can be restored with {@link #undoClear}.
     */
    public static String clearConversation(AiPeer player) {
        if (player == null) return "找不到玩家。";
        ConversationStore.snapshot(player.uuid());
        ConversationStore.clear(player.uuid());
        PlayerSession s = SessionStore.get(player.uuid(), player.name());
        String old = s.hasGrokSession() ? s.grokSessionId : "無";
        s.resetCliSession();
        try { CliResident.end(player.uuid()); } catch (Exception ignored) {}
        saveLater();
        String msg = "已清空你目前的對話與 CLI session（舊的 " + old + " 已丟棄，不影響其他玩家或知識庫）。60 秒內可按「復原」" + (player.local() ? "。" : "或輸入 /ai undo。");
        push(player, AiS2C.history("[]"));
        pushStatus(player);
        push(player, AiS2C.info(0, msg));
        return msg;
    }

    public static String undoClear(AiPeer player) {
        if (player == null) return "找不到玩家。";
        if (!ConversationStore.restoreSnapshot(player.uuid())) {
            return "沒有可復原的對話（可能已超過 60 秒，或尚未清空）。";
        }
        String msg = "已復原你剛才清空的對話。CLI session 仍會從新的一輪開始。";
        push(player, AiS2C.history(ConversationStore.historyJson(player.uuid())));
        pushStatus(player);
        push(player, AiS2C.info(0, msg));
        return msg;
    }

    /**
     * Manual /compact: run the CLI's native compact if it has a headless path,
     * otherwise the 2.5.8 summarize-and-new-session fallback. Visible chat is kept.
     * Only this player's session is touched.
     */
    public static String compactConversation(AiPeer player) {
        if (player == null) return "找不到玩家。";
        if (!player.allowed()) return player.denyMessage();
        PlayerSession session = SessionStore.get(player.uuid(), player.name());
        if (!session.hasGrokSession() && !CliResident.isLive(player.uuid())) {
            String msg = "還沒有 CLI session 可以 compact。請先問一個問題，之後再使用 /compact。";
            push(player, AiS2C.info(0, msg));
            return msg;
        }
        final int epoch = beginCompact(player.uuid());
        if (epoch < 0) {
            String msg = COMPACTING.contains(player.uuid())
                    ? "正在 compact，請等它結束。"
                    : "目前還有提問在處理，請等它結束再 compact。";
            push(player, AiS2C.info(0, msg));
            return msg;
        }
        push(player, AiS2C.info(0, "正在壓縮 CLI 對話，請稍候…"));
        try {
            worker().execute(() -> {
            try {
                CliResolver.Resolved cli = CliResolver.resolveEx(AiConfig.get());
                if (cli == null || !cli.usable()) {
                    push(player, AiS2C.info(0, "找不到可用的 CLI，無法 compact。"));
                    return;
                }
                compactNow(cli, session, "", null);
                SessionStore.save();
                String note = session.lastCompactNote == null ? "" : session.lastCompactNote;
                String msg;
                if (note.startsWith("原生")) {
                    msg = "已用 CLI 原生 /compact 壓縮目前的對話。聊天畫面裡的紀錄還在，之後的提問會接在壓縮後的 session。";
                } else if (note.startsWith("摘要後") || note.startsWith("本地摘要")) {
                    msg = "這個後端沒有可用的 headless 原生 compact，已改用「摘要後開新 session」（2.5.8 後備）。聊天畫面裡的紀錄還在，之後的提問會帶上摘要。";
                } else {
                    msg = "已完成 compact。" + (note.isBlank() ? "" : "（" + note + "）");
                }
                pushStatus(player);
                push(player, AiS2C.info(0, msg));
            } catch (Exception e) {
                MineChatLm.LOGGER.warn("[mine-chat-lm] manual compact failed", e);
                push(player, AiS2C.info(0, "compact 失敗：" + e.getClass().getSimpleName()));
            } finally {
                endBusy(player.uuid(), epoch);
            }
            });
        } catch (RuntimeException submitFailed) {
            endBusy(player.uuid(), epoch);
            String msg = "無法排入 compact：" + submitFailed.getMessage();
            push(player, AiS2C.info(0, msg));
            return msg;
        }
        return "正在 compact…";
    }

    public static void pushStatusAndHistory(AiPeer player) {
        if (!player.allowed()) {
            push(player, AiS2C.error(0, player.denyMessage()));
            return;
        }
        // 2.6.3: reading + serializing a long history took >2 s on the server thread (watchdog).
        IO.execute(() -> {
            try {
                String history = ConversationStore.historyJson(player.uuid());
                String status = StatusJson.of(player);
                player.runMain(() -> {
                    push(player, AiS2C.history(history));
                    push(player, AiS2C.status(status));
                });
            } catch (Exception e) {
                MineChatLm.LOGGER.warn("[mine-chat-lm] history push failed: {}", e.toString());
            }
        });
    }

    public static void pushStatus(AiPeer player) {
        if (player == null) return;
        push(player, AiS2C.status(StatusJson.of(player)));
    }

    private static void pushProgress(AiPeer player, int requestId, String op, String text) {
        JsonObject o = new JsonObject();
        o.addProperty("op", op == null ? "" : op);
        o.addProperty("text", text == null ? "" : text);
        push(player, AiS2C.progress(requestId, o.toString()));
    }

    private static void push(AiPeer player, AiS2C payload) {
        if (player == null) return;
        player.send(payload);
    }

    private static void fail(AiPeer player, int requestId, String msg, boolean vanillaChat) {
        sendAskError(player, requestId, msg, vanillaChat);
        if (player.allowed()) pushStatus(player);
    }

    private static void sendAskError(AiPeer player, int requestId, String msg, boolean vanillaChat) {
        if (vanillaChat) player.chatError(msg);
        push(player, AiS2C.error(requestId, msg));
    }

    private static String run(String question, GameContext ctx, AiPeer peer, List<Pictures.Saved> images,
                                int requestId, String[] out, String recipeContext, String askId) {
        UUID playerId = peer.uuid();
        waitForKb(20000);
        AiConfig cfg = AiConfig.get();
        PlayerSession session = SessionStore.get(playerId);
        if (session == null) {
            return KnowledgeBase.localAnswer(question, ctx);
        }
        session.ensureLists();
        if ("local".equalsIgnoreCase(cfg.backend)) {
            session.lastUsedLocalFallback = true;
            return KnowledgeBase.localAnswer(question, ctx);
        }
        CliResolver.Resolved cli = CliResolver.resolveEx(cfg);
        String kind = CliResolver.kindOf(cfg, cli);
        if (cli == null || !cli.usable()) {
            session.lastUsedLocalFallback = true;
            return KnowledgeBase.localAnswer(question, ctx)
                    + "\n\n（找不到 " + CliResolver.labelOf(kind)
                    + "。請在開服電腦安裝對應 CLI 並登入，或在 config/mine-chat-lm/config.json 設定 backend 與 cliPath。可選 wsl: 前綴。）";
        }

        try { McpSupport.writeProjectConfig(cfg.workDir()); } catch (Exception ignored) {}

        StringBuilder thinkingBuf = new StringBuilder();
        ProgressBatcher progress = new ProgressBatcher(peer, requestId, thinkingBuf);
        try {
            return runWith(question, ctx, peer, images, requestId, out, recipeContext, cfg, session, cli, kind, progress, thinkingBuf, askId);
        } finally {
            progress.close();
        }
    }

    /**
     * 2.6.3: token-level ACP chunks used to become one packet (and one client relayout) each.
     * Deltas are coalesced and flushed at most every {@link #FLUSH_MS} ms; stage/tool flush first.
     */
    static final long FLUSH_MS = 100;
    private static final java.util.concurrent.ScheduledExecutorService FLUSHER =
            Executors.newSingleThreadScheduledExecutor(r -> {
                Thread t = new Thread(r, "mine-chat-lm-progress");
                t.setDaemon(true);
                return t;
            });

    static final class ProgressBatcher implements StreamEvents.Progress {
        private final AiPeer peer;
        private final int requestId;
        private final StringBuilder thinkingBuf;
        private final StringBuilder pending = new StringBuilder();
        private String pendingOp = "";
        private boolean scheduled;
        private boolean closed;
        int packets;

        ProgressBatcher(AiPeer peer, int requestId, StringBuilder thinkingBuf) {
            this.peer = peer; this.requestId = requestId; this.thinkingBuf = thinkingBuf;
        }

        private synchronized void flushLocked() {
            if (pending.length() == 0) return;
            String text = pending.toString();
            pending.setLength(0);
            packets++;
            pushProgress(peer, requestId, pendingOp, text);
        }

        public synchronized void flush() { scheduled = false; flushLocked(); }

        private synchronized void delta(String op, String d) {
            if (closed || d == null || d.isEmpty()) return;
            if (!op.equals(pendingOp)) { flushLocked(); pendingOp = op; }
            pending.append(d);
            if (pending.length() >= 4000) { flushLocked(); return; }
            if (!scheduled) {
                scheduled = true;
                try { FLUSHER.schedule(this::flush, FLUSH_MS, java.util.concurrent.TimeUnit.MILLISECONDS); }
                catch (Exception e) { flushLocked(); }
            }
        }

        @Override public synchronized void stage(String stage) {
            if (closed) return;
            flushLocked(); packets++; pushProgress(peer, requestId, "stage", stage);
        }
        @Override public void think(String d) {
            synchronized (this) { if (d != null) thinkingBuf.append(d); }
            delta("think+", d);
        }
        @Override public void answer(String d) { delta("answer+", d); }
        @Override public synchronized void tool(String line) {
            if (closed) return;
            if (thinkingBuf.length() > 0) thinkingBuf.append('\n');
            thinkingBuf.append(line);
            flushLocked(); packets++; pushProgress(peer, requestId, "tool", line);
        }
        @Override public synchronized void answerReset() {
            if (closed) return;
            if ("answer+".equals(pendingOp)) pending.setLength(0); else flushLocked();
            packets++; pushProgress(peer, requestId, "answer-reset", "");
        }
        /** Flush the tail before the final REPLY packet is pushed. */
        synchronized void close() { flushLocked(); closed = true; }
    }

    private static String runWith(String question, GameContext ctx, AiPeer peer, List<Pictures.Saved> images,
                                  int requestId, String[] out, String recipeContext, AiConfig cfg,
                                  PlayerSession session, CliResolver.Resolved cli, String kind,
                                  StreamEvents.Progress progress, StringBuilder thinkingBuf, String askId) {
        UUID playerId = peer.uuid();

        boolean compactBefore = false;
        if (session.hasGrokSession() && session.tokensUsed >= cfg.compactThresholdTokens()) {
            progress.stage("正在壓縮對話以騰出上下文…");
            compactBefore = compactNow(cli, session, question, ctx);
        }

        QueryRewriter.Result rw = QueryRewriter.rewrite(question, SessionPrompt.extraIds(question, ctx, session, playerId));
        boolean first = !session.hasGrokSession();
        String memo = first && session.lastMemo != null && !session.lastMemo.isBlank() ? session.lastMemo : "";
        // Real CLIs get MCP; the mock CLI calls tools itself. Do not dump KB into the prompt.
        String toolFacts = "";
        SessionPrompt.Built built = SessionPrompt.build(
                question, ctx, new KnowledgeIndex.RetrieveResult(), recipeContext, playerId,
                images, session, first, memo, rw, toolFacts);

        String resume = first ? null : session.grokSessionId;
        CliProvider conversation = CliProvider.bind(cli, playerId);
        CliBackend.Result result = conversation.ask(built.prompt, resume, built.attachImages, progress, askId);
        boolean resumeFail = false;
        if (!result.ok() && resume != null && CliBackend.isResumeMiss(result)) {
            resumeFail = true;
            MineChatLm.LOGGER.warn("[mine-chat-lm] resume miss on {}: {}", resume, result.problem());
            String seedMemo = SessionPrompt.localSummary(playerId, question);
            session.beginFreshCliSession();
            session.lastMemo = seedMemo;
            session.ensureLists();
            first = true;
            built = SessionPrompt.build(question, ctx, new KnowledgeIndex.RetrieveResult(), recipeContext,
                    playerId, images, session, true, seedMemo, rw, toolFacts);
            result = conversation.ask(built.prompt, null, built.attachImages, progress, askId);
        }
        if (out != null) {
            out[0] = result.text == null ? "" : result.text;
            out[1] = thinkingBuf.toString();
        }
        int estimated = Tokens.estimate(built.prompt) + Tokens.estimate(result.text);
        if (result.ok()) {
            if (result.sessionId != null && !result.sessionId.isBlank()) {
                session.grokSessionId = result.sessionId;
            }
            session.turns++;
            session.lastUsedLocalFallback = false;
            if (result.usageSession > 0) {
                session.tokensUsed = result.usageSession;
                session.lastCliUsage = result.usageTotal > 0 ? result.usageTotal : result.usageSession;
            } else if (result.usageTotal > 0) {
                session.lastCliUsage = result.usageTotal;
                session.tokensUsed += result.usageTotal;
            } else {
                session.lastCliUsage = 0;
                session.tokensUsed += estimated;
            }
            SessionPrompt.markSent(session, built);
            SessionPrompt.rememberFocus(session, built.kb, question, result.text);
            for (String id : rw.resolvedIds) {
                if (id != null && !id.isBlank() && !session.focusIds.contains(id)) session.focusIds.add(0, id);
            }
            SessionPrompt.logTurn(session, built,
                    resume == null ? "" : resume,
                    resume != null && !resumeFail,
                    compactBefore, resumeFail,
                    result.usageTotal, result.usageSession, session.tokensUsed,
                    shorten(result.text, 120));
            return result.text.trim();
        }
        session.lastUsedLocalFallback = true;
        String note = result.problem();
        MineChatLm.LOGGER.warn("[mine-chat-lm] CLI failed: {}", note);
        SessionPrompt.logTurn(session, built, resume == null ? "" : resume, false, compactBefore, resumeFail,
                result.usageTotal, result.usageSession, session.tokensUsed, note);
        return "這次沒有得到模型回答（" + note + "）。我不會用猜的，也不會把原始錯誤或工具輸出貼上來。請稍後再試，或檢查 CLI 是否已登入。";
    }

    private static boolean compactNow(CliResolver.Resolved cli, PlayerSession session, String question, GameContext ctx) {
        String old = session.grokSessionId;
        String extra = "";
        if (session.focusIds != null && !session.focusIds.isEmpty()) {
            extra = "焦點物品（請用 get_item 自行查詢，不必等我們重貼全文）："
                    + String.join("、", session.focusIds);
        }
        CliBackend.Result c = CliProvider.bind(cli, session.uuid()).compact(old, SessionPrompt.systemPrompt(), extra);
        session.compactCount++;
        session.lastCompactEpochMs = System.currentTimeMillis();
        if (!c.ok()) {
            // Local memo + new session seed.
            String memo = SessionPrompt.localSummary(session.uuid(), question);
            session.beginFreshCliSession();
            session.lastMemo = memo;
            session.lastCompactNote = "本地摘要後開新 session（CLI compact 失敗：" + c.problem() + "）";
            MineChatLm.LOGGER.warn("[mine-chat-lm] compact failed, will seed next ask: {}", c.problem());
            return true;
        }
        boolean fresh = c.usedCompactFallback
                || (c.sessionId != null && !c.sessionId.isBlank() && !c.sessionId.equals(old));
        if (c.sessionId != null && !c.sessionId.isBlank()) session.grokSessionId = c.sessionId;
        if (fresh) {
            session.sentKbIds.clear();
            session.sentImagePaths.clear();
            session.lastMemo = SessionPrompt.localSummary(session.uuid(), question);
        }
        if (c.usageSession > 0) session.tokensUsed = c.usageSession;
        else if (c.usageTotal > 0 && !c.usedCompactFallback) session.tokensUsed = c.usageTotal;
        else session.tokensUsed = Math.min(session.tokensUsed, AiConfig.get().compactRemainderTokens());
        session.lastCliUsage = c.usageTotal;
        session.lastCompactNote = (c.usedCompactFallback ? "摘要後新 session " : "原生 /compact ")
                + (session.grokSessionId == null ? "" : session.grokSessionId)
                + " tokensUsed=" + session.tokensUsed;
        MineChatLm.LOGGER.info("[mine-chat-lm] compact {}", session.lastCompactNote);
        return true;
    }

    // ServerPlayer entry points kept for /ai commands and the network handler.
    public static String statusOf(ServerPlayer p) { return statusOf(ServerPeer.of(p)); }
    public static String reset(ServerPlayer p) { return reset(ServerPeer.of(p)); }
    public static String clearConversation(ServerPlayer p) { return p == null ? "找不到玩家。" : clearConversation(ServerPeer.of(p)); }
    public static String undoClear(ServerPlayer p) { return p == null ? "找不到玩家。" : undoClear(ServerPeer.of(p)); }
    public static String compactConversation(ServerPlayer p) { return p == null ? "找不到玩家。" : compactConversation(ServerPeer.of(p)); }
    public static void pushStatusAndHistory(ServerPlayer p) { if (p != null) pushStatusAndHistory(ServerPeer.of(p)); }
    public static void pushStatus(ServerPlayer p) { if (p != null) pushStatus(ServerPeer.of(p)); }

    private static void waitForKb(long timeoutMs) {
        long end = System.currentTimeMillis() + timeoutMs;
        while (!KnowledgeBase.isReady() && System.currentTimeMillis() < end) {
            try { Thread.sleep(150); } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
        }
    }

    private static String shorten(String s, int max) {
        if (s == null) return "";
        String one = s.replace('\n', ' ').trim();
        return one.length() <= max ? one : one.substring(0, max) + "…";
    }
}
