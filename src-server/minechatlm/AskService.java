package minechatlm;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import com.google.gson.JsonObject;
import minechatlm.net.AiChannels;
import minechatlm.net.AiS2C;
import minechatlm.net.ImageFit;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;

public final class AskService {
    private static final SessionManager SESSIONS = new SessionManager();
    private static final ConcurrentHashMap<UUID, PlayerPipeline> PIPELINES = new ConcurrentHashMap<>();

    private AskService() {}

    public static int queueSize() { return PIPELINES.values().stream().mapToInt(PlayerPipeline::pendingCount).sum(); }

    public static void start() { /* Pipelines start on demand. */ }

    public static synchronized void shutdown() {
        ImageInbox.clearAll();
        SESSIONS.shutdown();
        PIPELINES.values().forEach(pipeline -> pipeline.close(false));
        PIPELINES.clear();
        try { CliResident.shutdown(); } catch (Exception ignored) {}
    }

    static synchronized void closeSession(UUID player) {
        SESSIONS.close(player);
        retirePipeline(player, true);
    }

    private static void retirePipeline(UUID player, boolean notify) {
        PlayerPipeline pipeline = PIPELINES.remove(player);
        if (pipeline != null) pipeline.close(notify);
    }

    private static PlayerPipeline pipeline(UUID player) {
        return PIPELINES.computeIfAbsent(player, PlayerPipeline::new);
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
        SessionManager.Seat seat;
        PlayerPipeline pipeline;
        synchronized (AskService.class) {
            seat = serverMode ? SESSIONS.reserve(id, cfg.maxSessions) : null;
            pipeline = serverMode && seat == null ? null : pipeline(id);
        }
        if (pipeline == null) {
            sendAskError(player, requestId, "AI session 名額已滿，請稍後再試。", vanillaChat);
            return;
        }
        boolean queued = false;
        Runnable cancel = () -> sendAskError(player, requestId, "這段對話已結束。", vanillaChat);
        try {
            synchronized (pipeline.admission) {
                if (!pipeline.beginAsk(cancel)) {
                    if (!pipeline.isClosed()) fail(player, requestId, "目前正在壓縮對話，請等它結束再提問。", vanillaChat);
                    return;
                }
                try {
                    queued = submitAsk(player, question, imgs, rawList, requestId, vanillaChat,
                            recipeContext, cfg, pipeline, cancel);
                } finally {
                    if (!queued) pipeline.endAsk(cancel);
                }
            }
        } finally {
            if (seat != null) SESSIONS.finish(seat, queued);
        }
        if (queued) pipeline.whileOpen(() -> pushStatus(player));
    }

    private static boolean submitAsk(AiPeer player, String question, List<Pictures.Saved> imgs,
                                     List<RawImage> rawList, int requestId, boolean vanillaChat,
                                     String recipeContext, AiConfig cfg, PlayerPipeline pipeline, Runnable cancel) {
        UUID id = player.uuid();
        int imageCount = imgs.size() + rawList.size();
        PlayerSession session;
        String rejection = "";
        synchronized (SessionStore.class) {
            if (pipeline.isClosed()) return false;
            session = SessionStore.get(id, player.name());
            session.rollDaily(PlayerSession.today(cfg));
            long now = System.currentTimeMillis();
            if (cfg.cooldownSeconds > 0 && session.lastAskEpochMs > 0
                    && now - session.lastAskEpochMs < cfg.cooldownSeconds * 1000L) {
                long wait = (cfg.cooldownSeconds * 1000L - (now - session.lastAskEpochMs) + 999) / 1000;
                rejection = "冷卻中，請再等 " + wait + " 秒。";
            } else if (cfg.dailyCap > 0 && session.asksToday >= cfg.dailyCap) {
                rejection = "今天的提問次數已用完（" + cfg.dailyCap + " 次，時區 " + cfg.dailyCapZone + "）。";
            } else if (imageCount > 0 && cfg.imagesPerDay > 0
                    && session.imagesToday + imageCount > cfg.imagesPerDay) {
                rejection = "今天的圖片次數已用完（" + session.imagesToday + " / " + cfg.imagesPerDay + "）。";
            }
        }
        if (!rejection.isEmpty()) {
            fail(player, requestId, rejection, vanillaChat);
            return false;
        }
        GameContext ctx = player.capture();
        ActiveAsk.Info active = ActiveAsk.capture(id, player.name(), ctx);
        final String q = question.trim();
        final String recipeCtx = recipeContext == null ? "" : recipeContext;
        List<String> imageNames = new ArrayList<>();
        for (Pictures.Saved s : imgs) imageNames.add(s.path.getFileName().toString());
        for (RawImage r : rawList) imageNames.add(rawImageFileName(r));
        if (pipeline.isClosed()) return false;
        String thinking = "正在思考：「" + shorten(q, 40) + "」…"
                + (imageCount == 0 ? "" : "（" + imageCount + " 張圖片）")
                + "（" + (player.local() ? "本機背景執行（本地模式）" : "伺服器背景執行") + "，不會卡 TPS）";
        if (vanillaChat) player.chatInfo(thinking);
        else pushProgress(player, requestId, "stage", thinking);
        int req = requestId;
        final boolean echoChat = vanillaChat;
        Runnable turn = () -> {
            try {
                if (pipeline.isClosed()) return;
                String[] out = new String[] {"", ""}; // recovery notice, thinking
                ActiveAsk.begin(active);
                String answer;
                try {
                    List<Pictures.Saved> all = new ArrayList<>(imgs);
                    if (!rawList.isEmpty()) {
                        pipeline.whileOpen(() -> pushProgress(player, req, "stage", "正在處理圖片…"));
                        for (RawImage r : rawList) {
                            long t0 = System.nanoTime();
                            Pictures.Saved one = Pictures.compressAndSave(r.join(), r.mime, r.destNoExt);
                            MineChatLm.LOGGER.info("[mine-chat-lm] saved image {} ({} bytes, {}x{}, {}) in {} ms on {}",
                                    one.path, one.bytes, one.width, one.height, one.mime,
                                    (System.nanoTime() - t0) / 1_000_000, Thread.currentThread().getName());
                            if (one.note != null) pipeline.whileOpen(() -> pushProgress(player, req, "stage", one.note));
                            all.add(one);
                        }
                    }
                    answer = run(q, ctx, player, all, req, out, recipeCtx, active == null ? "" : active.id(), pipeline);
                } finally {
                    ActiveAsk.end(active);
                }
                pipeline.finishAsk(cancel, () -> {
                    MineChatLm.LOGGER.info("[mine-chat-lm] answer for {} ({} chars): {}", id, answer.length(), shorten(answer, 240));
                    if (!out[0].isEmpty()) {
                        if (echoChat) player.chatInfo(out[0]);
                        push(player, AiS2C.info(req, out[0]));
                    }
                    ConversationStore.add(id, "assistant", answer, List.of(), out[1]);
                    if (echoChat) player.chatAnswer(answer);
                    push(player, AiS2C.reply(req, answer));
                    pushStatus(player);
                });
            } catch (Exception e) {
                MineChatLm.LOGGER.warn("[mine-chat-lm] ask failed", e);
                pipeline.finishAsk(cancel, () -> sendAskError(player, req, "詢問失敗：" + e.getMessage(), echoChat));
            } finally {
                pipeline.endAsk(cancel);
                pipeline.whileOpen(AskService::saveLater);
            }
        };
        synchronized (AskService.class) {
            if (pipeline.isClosed()) return false;
            synchronized (SessionStore.class) {
                session.rollDaily(PlayerSession.today(cfg));
                session.lastAskEpochMs = System.currentTimeMillis();
                session.asksToday++;
                session.imagesToday += imageCount;
            }
            saveLater();
            ConversationStore.addAsyncOnMain(id, "user", q, imageNames);
            pipeline.execute(turn);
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

    public static String statusOf(AiPeer player) {
        PlayerSession s = SessionStore.get(player.uuid(), player.name());
        CliResolver.Resolved cli = CliResolver.cached(AiConfig.get());
        String kind = CliResolver.kindOf(AiConfig.get(), cli);
        return s.statusLine(AiConfig.get())
                + "\n後端：" + CliResolver.labelOf(kind) + "（config=" + AiConfig.get().backend + "）"
                + "  CLI：" + (cli == null || !cli.usable() ? "（找不到）" : cli)
                + "\n知識庫：" + KnowledgeBase.status()
                + "\n結構搜尋：" + minechatlm.locate.StructureService.statusLine()
                + "\n今日圖片：" + s.imagesToday + (AiConfig.get().imagesPerDay > 0 ? " / " + AiConfig.get().imagesPerDay : "");
    }

    public static synchronized String reset(AiPeer player) {
        retirePipeline(player.uuid(), true);
        PlayerSession s = SessionStore.get(player.uuid(), player.name());
        String old = s.hasGrokSession() ? "（舊的 " + s.grokSessionId + " 不再續用）" : "";
        s.resetCliSession();
        saveLater();
        ConversationStore.addAsyncOnMain(player.uuid(), "system", "已重置 CLI session" + old + "。", List.of());
        String msg = "已為你開一個新的 CLI session" + old + "。下一次 /ai 會當成新對話。";
        pushStatus(player);
        return msg;
    }

    /**
     * Clears only this player's visible chat, the history we would inject into the
     * next prompt, and their CLI resume id. Does not touch other players or the KB.
     * A 60s in-memory snapshot can be restored with {@link #undoClear}.
     */
    public static synchronized String clearConversation(AiPeer player) {
        if (player == null) return "找不到玩家。";
        retirePipeline(player.uuid(), true);
        ConversationStore.snapshot(player.uuid());
        ConversationStore.clear(player.uuid());
        PlayerSession s = SessionStore.get(player.uuid(), player.name());
        String old = s.hasGrokSession() ? "舊的 " + s.grokSessionId + " 已丟棄，" : "";
        s.resetCliSession();
        saveLater();
        String msg = "已清空你目前的對話與 CLI session（" + old + "不影響其他玩家或知識庫）。60 秒內可按「復原」" + (player.local() ? "。" : "或輸入 /ai undo。");
        push(player, AiS2C.history("[]"));
        pushStatus(player);
        push(player, AiS2C.info(0, msg));
        return msg;
    }

    public static synchronized String undoClear(AiPeer player) {
        if (player == null) return "找不到玩家。";
        PlayerPipeline pipeline = pipeline(player.uuid());
        synchronized (pipeline) {
            if (!ConversationStore.restoreSnapshot(player.uuid())) {
                return "沒有可復原的對話（可能已超過 60 秒，或尚未清空）。";
            }
            retirePipeline(player.uuid(), true);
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
    public static synchronized String compactConversation(AiPeer player) {
        if (player == null) return "找不到玩家。";
        if (!player.allowed()) return player.denyMessage();
        PlayerSession session = SessionStore.get(player.uuid(), player.name());
        PlayerPipeline pipeline = pipeline(player.uuid());
        if (!session.hasGrokSession() && !pipeline.hasLiveConversation()) {
            String msg = "還沒有 CLI session 可以 compact。請先問一個問題，之後再使用 /compact。";
            push(player, AiS2C.info(0, msg));
            return msg;
        }
        String denied = pipeline.beginCompact();
        if (!denied.isEmpty()) {
            push(player, AiS2C.info(0, denied));
            return denied;
        }
        push(player, AiS2C.info(0, "正在壓縮 CLI 對話，請稍候…"));
        try {
            pipeline.execute(() -> {
            try {
                if (pipeline.isClosed()) return;
                CliResolver.Resolved cli = CliResolver.resolveEx(AiConfig.get());
                if (cli == null || !cli.usable()) {
                    pipeline.whileOpen(() -> push(player, AiS2C.info(0, "找不到可用的 CLI，無法 compact。")));
                    return;
                }
                CliBackend.Result compact = compactNow(pipeline, cli, session, "");
                if (compact == null) return;
                pipeline.whileOpen(AskService::saveLater);
                String note = session.lastCompactNote == null ? "" : session.lastCompactNote;
                String msg;
                if (!compact.ok()) {
                    msg = "CLI compact 失敗：" + compact.problem() + "。下次提問會帶入本地摘要並開新 session。";
                } else if (note.startsWith("原生")) {
                    msg = "已用 CLI 原生 /compact 壓縮目前的對話。聊天畫面裡的紀錄還在，之後的提問會接在壓縮後的 session。";
                } else if (note.startsWith("摘要後")) {
                    msg = "這個後端沒有可用的 headless 原生 compact，已改用「摘要後開新 session」（2.5.8 後備）。聊天畫面裡的紀錄還在，之後的提問會帶上摘要。";
                } else {
                    msg = "已完成 compact。" + (note.isBlank() ? "" : "（" + note + "）");
                }
                pipeline.whileOpen(() -> {
                    pushStatus(player);
                    push(player, AiS2C.info(0, msg));
                });
            } catch (Exception e) {
                MineChatLm.LOGGER.warn("[mine-chat-lm] manual compact failed", e);
                pipeline.whileOpen(() -> push(player, AiS2C.info(0, "compact 失敗：" + e.getClass().getSimpleName())));
            } finally {
                pipeline.endCompact();
            }
            });
        } catch (RuntimeException submitFailed) {
            pipeline.endCompact();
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
                player.runMain(() -> {
                    if (!AiDispatch.notProvidedReason(player).isEmpty()) return;
                    push(player, AiS2C.history(history));
                    pushStatus(player);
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
                                int requestId, String[] out, String recipeContext, String askId, PlayerPipeline pipeline) {
        UUID playerId = peer.uuid();
        waitForKb(20000);
        if (pipeline.isClosed()) return "";
        AiConfig cfg = AiConfig.get();
        PlayerSession session = SessionStore.get(playerId);
        if (session == null) {
            return KnowledgeBase.localAnswer(question, ctx);
        }
        if ("local".equalsIgnoreCase(cfg.backend)) {
            pipeline.whileOpen(() -> session.lastUsedLocalFallback = true);
            return KnowledgeBase.localAnswer(question, ctx);
        }
        CliResolver.Resolved cli = CliResolver.resolveEx(cfg);
        String kind = CliResolver.kindOf(cfg, cli);
        if (cli == null || !cli.usable()) {
            pipeline.whileOpen(() -> session.lastUsedLocalFallback = true);
            return KnowledgeBase.localAnswer(question, ctx)
                    + "\n\n（找不到 " + CliResolver.labelOf(kind)
                    + "。請在開服電腦安裝對應 CLI 並登入，或在 config/mine-chat-lm/config.json 設定 backend 與 cliPath。可選 wsl: 前綴。）";
        }

        try { McpSupport.writeProjectConfig(cfg.workDir()); } catch (Exception ignored) {}

        StringBuilder thinkingBuf = new StringBuilder();
        ProgressBatcher progress = new ProgressBatcher(thinkingBuf,
                (op, text) -> pipeline.whileOpen(() -> pushProgress(peer, requestId, op, text)));
        try {
            return runWith(question, ctx, images, out, recipeContext, cfg, session, cli, progress, thinkingBuf, askId, pipeline);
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
        private final java.util.function.BiConsumer<String, String> send;
        private final StringBuilder thinkingBuf;
        private final StringBuilder pending = new StringBuilder();
        private String pendingOp = "";
        private boolean scheduled;
        private boolean closed;
        int packets;

        ProgressBatcher(StringBuilder thinkingBuf, java.util.function.BiConsumer<String, String> send) {
            this.thinkingBuf = thinkingBuf;
            this.send = send;
        }

        private synchronized void flushLocked() {
            if (pending.length() == 0) return;
            String text = pending.toString();
            pending.setLength(0);
            packets++;
            send.accept(pendingOp, text);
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
            flushLocked(); packets++; send.accept("stage", stage);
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
            flushLocked(); packets++; send.accept("tool", line);
        }
        @Override public synchronized void answerReset() {
            if (closed) return;
            if ("answer+".equals(pendingOp)) pending.setLength(0); else flushLocked();
            packets++; send.accept("answer-reset", "");
        }
        /** Flush the tail before the final REPLY packet is pushed. */
        synchronized void close() { flushLocked(); closed = true; }
    }

    private static String runWith(String question, GameContext ctx, List<Pictures.Saved> images,
                                  String[] out, String recipeContext, AiConfig cfg, PlayerSession session,
                                  CliResolver.Resolved cli, StreamEvents.Progress progress,
                                  StringBuilder thinkingBuf, String askId, PlayerPipeline pipeline) {
        UUID playerId = session.uuid();
        CliBackend.Result compact = null;
        if (session.hasGrokSession() && session.tokensUsed >= cfg.compactThresholdTokens()) {
            progress.stage("正在壓縮對話以騰出上下文…");
            compact = compactNow(pipeline, cli, session, question);
            if (compact != null && !compact.ok()) saveLater();
        }

        CliProvider conversation;
        QueryRewriter.Result rw;
        SessionPrompt.Built built;
        String resume;
        synchronized (pipeline) {
            conversation = pipeline.conversation(cli);
            if (conversation == null) return "";
            resume = session.hasGrokSession() ? session.grokSessionId : null;
            rw = QueryRewriter.rewrite(question, SessionPrompt.extraIds(question, ctx, session, playerId));
            built = SessionPrompt.build(question, ctx, new KnowledgeIndex.RetrieveResult(), recipeContext,
                    playerId, images, session, resume == null, resume == null ? session.lastMemo : "", rw, "");
        }

        CliBackend.Result result = conversation.ask(built.prompt, resume, built.attachImages, progress, askId);
        boolean resumeFail = !result.ok() && resume != null && CliBackend.isResumeMiss(result);
        if (resumeFail) {
            synchronized (pipeline) {
                if (pipeline.isClosed()) return "";
                MineChatLm.LOGGER.warn("[mine-chat-lm] resume miss on {}: {}", resume, result.problem());
                String seedMemo = SessionPrompt.localSummary(playerId, question);
                synchronized (SessionStore.class) {
                    session.beginFreshCliSession();
                    session.lastMemo = seedMemo;
                }
                saveLater();
                built = SessionPrompt.build(question, ctx, new KnowledgeIndex.RetrieveResult(), recipeContext,
                        playerId, images, session, true, seedMemo, rw, "");
            }
            progress.answerReset();
            thinkingBuf.setLength(0);
            result = conversation.ask(built.prompt, null, built.attachImages, progress, askId);
        }
        synchronized (pipeline) {
            if (pipeline.isClosed()) return "";
            if (resumeFail || (compact != null && !compact.ok())) {
                String problem = compact != null && !compact.ok()
                        ? "CLI compact 失敗：" + compact.problem() + "。"
                        : "舊對話已無法接續。";
                out[0] = problem + (result.ok() ? "已開新 session 並帶入摘要。" : "已清除失效的 session ID，稍後重試時會帶入摘要。");
            }
            out[1] = thinkingBuf.toString();
            synchronized (SessionStore.class) {
                return recordTurn(session, built, result, rw, question, resume, compact != null, resumeFail);
            }
        }
    }

    private static String recordTurn(PlayerSession session, SessionPrompt.Built built, CliBackend.Result result,
                                     QueryRewriter.Result rw, String question, String resume,
                                     boolean compactBefore, boolean resumeFail) {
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

    private static CliBackend.Result compactNow(PlayerPipeline pipeline, CliResolver.Resolved cli, PlayerSession session, String question) {
        CliProvider conversation;
        String old, extra;
        synchronized (pipeline) {
            conversation = pipeline.conversation(cli);
            if (conversation == null) return null;
            old = session.grokSessionId;
            extra = session.focusIds == null || session.focusIds.isEmpty() ? ""
                    : "焦點物品（請用 get_item 自行查詢，不必等我們重貼全文）：" + String.join("、", session.focusIds);
        }
        CliBackend.Result c = conversation.compact(old, null, extra);
        pipeline.whileOpen(() -> {
            synchronized (SessionStore.class) { recordCompact(session, question, old, c); }
        });
        return pipeline.isClosed() ? null : c;
    }

    private static void recordCompact(PlayerSession session, String question, String old, CliBackend.Result c) {
        session.ensureLists();
        session.compactCount++;
        session.lastCompactEpochMs = System.currentTimeMillis();
        if (!c.ok()) {
            // Local memo + new session seed.
            String memo = SessionPrompt.localSummary(session.uuid(), question);
            session.beginFreshCliSession();
            session.lastMemo = memo;
            session.lastCompactNote = "本地摘要後開新 session（CLI compact 失敗：" + c.problem() + "）";
            MineChatLm.LOGGER.warn("[mine-chat-lm] compact failed, will seed next ask: {}", c.problem());
            return;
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
