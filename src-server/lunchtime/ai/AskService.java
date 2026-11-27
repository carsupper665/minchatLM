package lunchtime.ai;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import com.google.gson.JsonObject;
import lunchtime.ai.net.AiChannels;
import lunchtime.ai.net.AiS2C;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;

public final class AskService {
    private static volatile ExecutorService WORKER;
    private static final AtomicInteger QUEUE = new AtomicInteger(0);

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
                Thread t = new Thread(r, "lunchtime-ai-worker");
                t.setDaemon(true);
                return t;
            });
            w = WORKER;
            LunchtimeAi.LOGGER.info("[lunchtime-ai] ask worker ready");
        }
        return w;
    }

    public static synchronized void shutdown() {
        ExecutorService w = WORKER;
        WORKER = null;
        if (w != null) w.shutdownNow();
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
        if (question == null || question.isBlank()) {
            if (images == null || images.isEmpty()) {
                fail(server, player, requestId, "請輸入問題。用法：/ai <問題>；/ai status 看用量；/ai reset 開新 session。", vanillaChat);
                return;
            }
            question = "請看我附上的圖片，並用繁體中文說明或回答。";
        }
        if (!Whitelist.allows(player)) {
            fail(server, player, requestId, Whitelist.denyMessage(), vanillaChat);
            return;
        }
        AiConfig cfg = AiConfig.get();
        List<Pictures.Saved> imgs = images == null ? List.of() : new ArrayList<>(images);
        if (imgs.size() > cfg.maxImagesPerAsk) {
            fail(server, player, requestId, "一次最多附上 " + cfg.maxImagesPerAsk + " 張圖片。", vanillaChat);
            return;
        }
        PlayerSession session;
        synchronized (SessionStore.class) {
            session = SessionStore.get(player);
            session.rollDaily(PlayerSession.today(cfg));
            long now = System.currentTimeMillis();
            if (cfg.cooldownSeconds > 0 && session.lastAskEpochMs > 0
                    && now - session.lastAskEpochMs < cfg.cooldownSeconds * 1000L) {
                long wait = (cfg.cooldownSeconds * 1000L - (now - session.lastAskEpochMs) + 999) / 1000;
                fail(server, player, requestId, "冷卻中，請再等 " + wait + " 秒。", vanillaChat);
                return;
            }
            if (cfg.dailyCap > 0 && session.asksToday >= cfg.dailyCap) {
                fail(server, player, requestId, "今天的提問次數已用完（" + cfg.dailyCap + " 次，時區 " + cfg.dailyCapZone + "）。", vanillaChat);
                return;
            }
            if (!imgs.isEmpty() && cfg.imagesPerDay > 0
                    && session.imagesToday + imgs.size() > cfg.imagesPerDay) {
                fail(server, player, requestId, "今天的圖片次數已用完（" + session.imagesToday + " / " + cfg.imagesPerDay + "）。", vanillaChat);
                return;
            }
            session.lastAskEpochMs = now;
            session.asksToday++;
            session.imagesToday += imgs.size();
            SessionStore.save();
        }
        final GameContext ctx = GameContext.capture(player);
        final String q = question.trim();
        final String recipeCtx = recipeContext == null ? "" : recipeContext;
        final UUID id = player.getUUID();
        List<String> imageNames = new ArrayList<>();
        for (Pictures.Saved s : imgs) imageNames.add(s.path.getFileName().toString());
        ConversationStore.add(id, "user", q, imageNames);
        int ahead = QUEUE.get();
        String thinking = "正在思考：「" + shorten(q, 40) + "」…"
                + (imgs.isEmpty() ? "" : "（" + imgs.size() + " 張圖片）")
                + (ahead > 0 ? "（前面還有 " + ahead + " 則在佇列）" : "（伺服器背景執行，不會卡 TPS）");
        if (vanillaChat) Chat.info(server, id, thinking);
        else pushProgress(player, requestId, "stage", thinking);
        pushStatus(player);
        QUEUE.incrementAndGet();
        List<Pictures.Saved> imgsFinal = imgs;
        int req = requestId;
        final boolean echoChat = vanillaChat;
        worker().execute(() -> {
            try {
                String[] out = new String[] {"", ""}; // answer, thinking
                String answer = run(q, ctx, id, imgsFinal, req, out, recipeCtx);
                LunchtimeAi.LOGGER.info("[lunchtime-ai] answer for {} ({} chars): {}", id, answer.length(), shorten(answer, 240));
                ConversationStore.add(id, "assistant", answer, List.of(), out[1]);
                if (echoChat) Chat.answer(server, id, answer);
                ServerPlayer online = server.getPlayerList().getPlayer(id);
                if (online != null) {
                    push(online, AiS2C.reply(req, answer));
                    pushStatus(online);
                }
            } catch (Exception e) {
                LunchtimeAi.LOGGER.warn("[lunchtime-ai] ask failed", e);
                if (echoChat) Chat.error(server, id, "詢問失敗：" + e.getMessage());
                ServerPlayer online = server.getPlayerList().getPlayer(id);
                if (online != null) push(online, AiS2C.error(req, "詢問失敗：" + e.getMessage()));
            } finally {
                QUEUE.decrementAndGet();
                SessionStore.save();
            }
        });
    }

    public static String statusOf(ServerPlayer player) {
        PlayerSession s = SessionStore.get(player);
        CliResolver.Resolved cli = CliResolver.resolveEx(AiConfig.get());
        String kind = CliResolver.kindOf(AiConfig.get(), cli);
        return s.statusLine(AiConfig.get())
                + "\n後端：" + CliResolver.labelOf(kind) + "（config=" + AiConfig.get().backend + "）"
                + "  CLI：" + (cli == null || !cli.usable() ? "（找不到）" : cli)
                + "\n知識庫：" + KnowledgeBase.status()
                + "\n佇列中：" + QUEUE.get()
                + "\n今日圖片：" + s.imagesToday + (AiConfig.get().imagesPerDay > 0 ? " / " + AiConfig.get().imagesPerDay : "");
    }

    public static String reset(ServerPlayer player) {
        PlayerSession s = SessionStore.get(player);
        String old = s.hasGrokSession() ? s.grokSessionId : "無";
        s.resetCliSession();
        SessionStore.save();
        ConversationStore.add(player.getUUID(), "system", "已重置 CLI session（舊的 " + old + " 不再續用）。", List.of());
        String msg = "已為你開一個新的 CLI session（舊的 " + old + " 不再續用）。下一次 /ai 會當成新對話。";
        pushStatus(player);
        return msg;
    }

    /**
     * Clears only this player's visible chat, the history we would inject into the
     * next prompt, and their CLI resume id. Does not touch other players or the KB.
     * A 60s in-memory snapshot can be restored with {@link #undoClear}.
     */
    public static String clearConversation(ServerPlayer player) {
        if (player == null) return "找不到玩家。";
        ConversationStore.snapshot(player.getUUID());
        ConversationStore.clear(player.getUUID());
        PlayerSession s = SessionStore.get(player);
        String old = s.hasGrokSession() ? s.grokSessionId : "無";
        s.resetCliSession();
        SessionStore.save();
        String msg = "已清空你目前的對話與 CLI session（舊的 " + old + " 已丟棄，不影響其他玩家或知識庫）。60 秒內可按「復原」或輸入 /ai undo。";
        push(player, AiS2C.history("[]"));
        pushStatus(player);
        push(player, AiS2C.info(0, msg));
        return msg;
    }

    public static String undoClear(ServerPlayer player) {
        if (player == null) return "找不到玩家。";
        if (!ConversationStore.restoreSnapshot(player.getUUID())) {
            return "沒有可復原的對話（可能已超過 60 秒，或尚未清空）。";
        }
        String msg = "已復原你剛才清空的對話。CLI session 仍會從新的一輪開始。";
        push(player, AiS2C.history(ConversationStore.historyJson(player.getUUID())));
        pushStatus(player);
        push(player, AiS2C.info(0, msg));
        return msg;
    }

    public static void pushStatusAndHistory(ServerPlayer player) {
        if (!Whitelist.allows(player)) {
            push(player, AiS2C.error(0, Whitelist.denyMessage()));
            return;
        }
        push(player, AiS2C.history(ConversationStore.historyJson(player.getUUID())));
        pushStatus(player);
    }

    public static void pushStatus(ServerPlayer player) {
        if (player == null) return;
        push(player, AiS2C.status(StatusJson.of(player)));
    }

    private static void pushProgress(ServerPlayer player, int requestId, String op, String text) {
        JsonObject o = new JsonObject();
        o.addProperty("op", op == null ? "" : op);
        o.addProperty("text", text == null ? "" : text);
        push(player, AiS2C.progress(requestId, o.toString()));
    }

    private static void push(ServerPlayer player, AiS2C payload) {
        if (player == null) return;
        AiChannels.send(player, payload);
    }

    private static void fail(MinecraftServer server, ServerPlayer player, int requestId, String msg, boolean vanillaChat) {
        if (vanillaChat) Chat.error(server, player.getUUID(), msg);
        push(player, AiS2C.error(requestId, msg));
        if (Whitelist.allows(player)) pushStatus(player);
    }

    private static String run(String question, GameContext ctx, UUID playerId, List<Pictures.Saved> images,
                                int requestId, String[] out, String recipeContext) {
        waitForKb(20000);
        AiConfig cfg = AiConfig.get();
        PlayerSession session = SessionStore.get(playerId);
        if (session == null) {
            return KnowledgeBase.localAnswer(question, ctx);
        }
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
                    + "。請在開服電腦安裝對應 CLI 並登入，或在 config/lunchtime-ai/config.json 設定 backend 與 cliPath。可選 wsl: 前綴。）";
        }

        String snippets = KnowledgeBase.retrieve(question, ctx.interestIds, cfg.topK);
        String prompt = buildPrompt(question, ctx, snippets, recipeContext, playerId, images);

        // Do not --resume a bloated CLI session: each ask is a fresh process with
        // only the last few truncated text turns. That is what keeps a typical
        // request under ~8K tokens and never resends past images.
        String resume = null;
        StringBuilder thinkingBuf = new StringBuilder();
        StreamEvents.Progress progress = new StreamEvents.Progress() {
            private void send(String op, String text) {
                MinecraftServer srv = playerServer();
                if (srv == null) return;
                ServerPlayer online = srv.getPlayerList().getPlayer(playerId);
                if (online != null) pushProgress(online, requestId, op, text);
            }
            @Override public void stage(String stage) { send("stage", stage); }
            @Override public void think(String delta) {
                thinkingBuf.append(delta);
                send("think+", delta);
            }
            @Override public void answer(String delta) { send("answer+", delta); }
            @Override public void tool(String line) {
                if (thinkingBuf.length() > 0) thinkingBuf.append('\n');
                thinkingBuf.append(line);
                send("tool", line);
            }
        };
        CliBackend.Result result = CliBackend.ask(cli, prompt, resume, images, progress);
        if (out != null) {
            out[0] = result.text == null ? "" : result.text;
            out[1] = thinkingBuf.toString();
        }
        int estimated = Tokens.estimate(prompt) + Tokens.estimate(result.text);
        if (result.ok()) {
            if (result.sessionId != null && !result.sessionId.isBlank()) {
                session.grokSessionId = result.sessionId;
            }
            session.turns++;
            session.lastUsedLocalFallback = false;
            if (result.usageTotal > 0) {
                session.lastCliUsage = result.usageTotal;
                session.tokensUsed += result.usageTotal;
            } else {
                session.lastCliUsage = 0;
                session.tokensUsed += estimated;
            }
            return result.text.trim();
        }
        session.lastUsedLocalFallback = true;
        String note = result.problem();
        LunchtimeAi.LOGGER.warn("[lunchtime-ai] CLI failed: {}", note);
        return note + "\n\n" + KnowledgeBase.localAnswer(question, ctx);
    }

    private static MinecraftServer playerServer() {
        return ServerEvents.server();
    }

    private static String buildPrompt(String question, GameContext ctx, String snippets,
                                      String recipeContext, UUID playerId, List<Pictures.Saved> images) {
        PromptSections sec = new PromptSections();
        sec.system = "你是「午餐時光 Trim Create & Delight」（Minecraft 1.21.1 / NeoForge 21.1.266）的伺服器內諮詢助手。"
                + "請一律用繁體中文（台灣用詞）回答，精簡實用。不要編造這個包沒有的模組。"
                + "可用 Markdown（標題、清單、粗體、程式碼、表格、連結）。提到遊戲物品時可用 [item:modid:id] 語法。"
                + "回覆時若用到知識庫片段，請點出「來源」。最近幾輪文字會附在下方；不要假設還有更早的對話。\n\n";
        sec.context = "【玩家狀態】\n" + (ctx == null ? "" : ctx.format()) + "\n";
        sec.knowledge = "【知識庫片段（請優先採用，並保留來源；已精選、已截斷）】\n"
                + (snippets == null ? "（沒有對到知識庫片段）\n" : snippets);
        sec.history = PromptSections.formatRecentHistory(playerId, question,
                PromptSections.HISTORY_TURNS, PromptSections.HISTORY_TOKENS_PER_TURN);
        if (recipeContext != null && !recipeContext.isBlank()) {
            sec.recipe = "【遊戲內實際配方（來自配方管理器 / EMI，請以此為準，勿編造材料）】\n"
                    + PromptSections.trimTokens(recipeContext.trim(), PromptSections.RECIPE_TOKEN_CAP) + "\n";
        }
        sec.question = "【玩家這次的問題】\n" + question + "\n";
        if (images != null && !images.isEmpty()) {
            StringBuilder note = new StringBuilder();
            note.append("\n【玩家這次附上的圖片】共 ").append(images.size()).append(" 張，請直接查看檔案後再回答。\n");
            for (Pictures.Saved img : images) {
                if (img == null || img.path == null) continue;
                note.append("- ").append(img.path.toAbsolutePath().normalize())
                        .append(" (").append(img.mime).append(", ")
                        .append(img.width).append("x").append(img.height).append(")\n");
            }
            sec.imageNote = note.toString();
        }
        sec.log(question == null ? "" : question.replace('\n', ' '));
        return sec.build();
    }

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
