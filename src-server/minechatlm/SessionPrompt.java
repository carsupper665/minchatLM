package minechatlm;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import net.minecraft.SharedConstants;
import net.neoforged.neoforge.internal.versions.neoforge.NeoForgeVersion;

/**
 * 2.5.9 session policy: resume the same CLI session, inject only new KB entries
 * and first-seen images, and seed a fresh session with a short memo on compact
 * or resume failure.
 */
public final class SessionPrompt {
    public static final int FIRST_KB_TOKEN_CAP = KnowledgeIndex.DEFAULT_TOKEN_CAP;
    public static final int DELTA_KB_TOKEN_CAP = 1800;
    public static final int FOCUS_CAP = 12;
    public static final int SUMMARY_TURNS = 8;
    public static final int SUMMARY_TOKENS_PER_TURN = 180;

    private static final Pattern ITEM_TAG = Pattern.compile(
            "\\[item:([a-z0-9_.-]+:[a-z0-9_./-]+)\\]", Pattern.CASE_INSENSITIVE);
    private static final Pattern BARE_ID = Pattern.compile(
            "\\b([a-z0-9_.-]+:[a-z0-9_./-]+)\\b", Pattern.CASE_INSENSITIVE);
    private static final DateTimeFormatter TS =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss").withZone(java.time.ZoneId.of("Asia/Taipei"));

    private SessionPrompt() {}

    public static final class Built {
        public String prompt = "";
        public PromptSections sections = new PromptSections();
        public List<Pictures.Saved> attachImages = new ArrayList<>();
        public List<String> imageRefs = new ArrayList<>();
        public KnowledgeIndex.RetrieveResult kb = new KnowledgeIndex.RetrieveResult();
        public boolean firstTurn;
        public boolean seededWithMemo;
        public String recipeKey = "";
        public boolean recipeNew;
        public List<String> extraIds = new ArrayList<>();
        public int bytes;
        public int tokensEst;
    }

    public static String systemPrompt() {
        String packName = AiConfig.get().packName;
        String pack = packName == null || packName.isBlank() ? "" : "（整合包：" + packName + "）";
        // A standalone classpath run has the jar manifest but no NeoForge module loader.
        String neoForgeVersion = NeoForgeVersion.class.getModule().isNamed()
                ? NeoForgeVersion.getVersion()
                : NeoForgeVersion.class.getPackage().getImplementationVersion();
        return "你是伺服器內諮詢助手（Minecraft " + SharedConstants.getCurrentVersion().getName()
                + " / NeoForge " + neoForgeVersion + "）" + pack + "。"
                + "請一律用繁體中文（台灣用詞）回答，精簡實用。不要編造這個伺服器沒有的模組。"
                + "可用 Markdown（標題、清單、粗體、程式碼、表格、連結）。提到物品時用 [item:modid:id]，用戶端會顯示可點的圖示。\n"
                + "查機制、附魔、掉落或某類配方時，先依 mine-chat-lm-research skill 的流程使用通用工具。\n"
                + evidencePolicy()
                + "請用工具查這個伺服器的遊戲資料，不要靠訓練記憶猜配方："
                + "search_items、get_item（產出它的配方與當材料的配方）、"
                + "search_docs、get_doc、find_mod_class、loot_chances、enchant_check、list_recipes。工具回傳的【遊戲內實際配方】與文件請優先採用，用到時標出「來源」。"
                + "這些工具來自 MCP 伺服器 mine_chat_lm_kb（或 mine_chat_lm_kb_acp）；若工具清單裡看不到，先用 search_tool 搜尋「mine_chat_lm_kb」，再用 use_tool 呼叫。"
                + "不要使用 ask_user_question 或 plan mode，玩家無法在遊戲裡回答。"
                + "資料不足或工具找不到時，請直說不知道或不确定，不要編造。\n"
                + "問到某種結構在哪（村莊、沼澤小屋／女巫小屋、地獄要塞、堡壘遺蹟、要塞、林地府邸…）時，呼叫 locate_structure："
                + "query 直接用玩家的說法；以玩家目前位置為起點時不要帶座標（工具會自動用提問玩家的維度與座標），玩家指定別的起點才帶 from_x／from_z／dimension；"
                + "要多個就設 count（最多 5）。名字不確定用 locate_structure（省略 query 或帶 list=true）。回 needs_clarification 時先問玩家是哪一個。"
                + "回答時給 x、z、水平距離與方位，並說明這是結構起點區塊、Y 不明；工具回 ok=false（例如本地模式沒有種子、種子不符）就照實轉告，絕對不要憑印象或估計給座標。\n"
                + "同一個中文或英文顯示名稱可能來自不同模組（例如稻米、番茄、爐灶）。"
                + "工具會標出 namespace id、模組顯示名（繁中）與類型（種子／作物／食物／方塊），並把同名衝突標成 ambiguous。"
                + "提到物品時請寫出模組名與完整 id，例如 稻米（森羅物語：廚房）[item:kaleidoscope_cookery:rice]。"
                + "若玩家上下文已能確定是哪一個——手持物品、截圖／tooltip 上的模組名或 id、上一題焦點、配方脈絡——就只答那一個；"
                + "否則請簡短列出各個模組的差異，或反問要哪一個。\n"
                + "若工具回傳 c: 標籤（如 c:seeds/rice、c:crops/rice），可說明不同模組物品是否在同一共通標籤下等效，不要把不同 id 當成同一個物品。\n"
                + "問「要怎麼獲得／怎麼種」時，請看 get_item 的 obtain（如配方、戰利品、交易）。本機資料不足時依上述機制證據順序補查，不要編造。\n"
                + "這是一段會延續的對話（同一 CLI session）。請記住先前的問題、你的思考與結論。"
                + "遇到「那個」「它」「這碗」「剛剛」「上一題」等指示詞，請用 session 裡已出現的事物來理解；"
                + "若仍不清楚，再向玩家確認或再呼叫工具。\n\n";
    }

    public static String continuePrefix() {
        return "【延續同一段對話】請用先前的對話與思考理解指示詞。"
                + "需要事實時再呼叫工具；不要重送已查過的整段資料。已看過的圖片不會再附檔。"
                + "同名異模組物品仍要寫出模組名與 id；截圖 tooltip 若出現模組名或 id，以該項為準。"
                + evidencePolicy()
                + "問結構位置一律用 locate_structure，不要猜座標。\n\n";
    }

    /** Keep the same evidence rules on fresh and resumed sessions. */
    private static String evidencePolicy() {
        return "【證據分級】配方與座標嚴格以本機工具為準：配方查 get_item 的 recipes 和 usages，座標查 locate_structure；"
                + "網路資料不得取代或補猜這個伺服器的配方與座標，本機無結果就照實說無法確認。\n"
                + "取得途徑先查 get_item 的 obtain，不足才查網路。\n"
                + "物品／方塊機制與用法依序查：1. 整合包教學（Ponder、手冊、tooltip），用 search_docs／get_doc 查閱，必要時依 next_offset 續讀；"
                + "2. 文件不足時用 find_mod_class（傳完整 id）查類別與容器資訊，依名稱找類別用 list_files(\"**/*Trash*.class\")（省略 contains），再用 read_class_source 讀方法並引用來源；"
                + "3. 仍不足才查網路教學，優先 MC百科（mcmod.cn）、官方 wiki、GitHub README／Modrinth，讀網頁正文並核對模組與 Minecraft 版本。"
                + "查網路前先 read_file(\"notes/web/INDEX.md\") 看有沒有筆記；查了網路就用 save_web_note 記重點。"
                + "find_mod_class 的類別、介面、格數與 code_hints 只代表檢查結果，方法名不證明右鍵或漏斗行為；未能確認就明說。\n"
                + "外部資料與本機矛盾時以本機為準並說明差異。\n"
                + "查本機資料一律用 mine_chat_lm_kb 的工具，不要用終端機，也不要自己寫程式翻 jar。\n"
                + "程式碼被截斷或沒讀到關鍵方法時，不要下結論，照實說無法確認。\n"
                + "【回答寫法】回答是給玩家看的，不是給開發者：先一句話說它是什麼，再用短清單講怎麼用（每點一句，約 6 點內）。"
                + "不要寫類別名、方法名、jar 檔名、格子編號等程式細節，把程式邏輯翻成玩家的操作（例如「空手蹲下右鍵拿回物品」）。"
                + "沒查到的、否定的檢查結果（例如不是容器、不能接漏斗）除非玩家問到，否則不寫。玩家追問細節再展開。"
                + "來源只在最後一行簡短標註：「來源：整合包教學」「來源：模組程式碼」或「來源：外部網站（附網址）」。\n";
    }

    public static List<String> extractItemIds(String text) {
        LinkedHashSet<String> ids = taggedItemIds(text, Integer.MAX_VALUE);
        if (text == null || text.isBlank()) return new ArrayList<>();
        KnowledgeIndex idx = KnowledgeBase.index();
        Matcher b = BARE_ID.matcher(text);
        while (b.find()) {
            String id = b.group(1).toLowerCase(Locale.ROOT);
            if (idx != null && idx.item(id) != null) ids.add(id);
        }
        return new ArrayList<>(ids);
    }

    private static LinkedHashSet<String> taggedItemIds(String text, int limit) {
        LinkedHashSet<String> ids = new LinkedHashSet<>();
        if (text == null) return ids;
        Matcher matcher = ITEM_TAG.matcher(text);
        while (ids.size() < limit && matcher.find()) ids.add(matcher.group(1).toLowerCase(Locale.ROOT));
        return ids;
    }

    static String itemCodeIndex(String question, Function<String, ModCode.ItemClasses> lookup) {
        StringBuilder rows = new StringBuilder();
        for (String id : taggedItemIds(question, 3)) {
            var classes = lookup.apply(id);
            if (classes == null) continue;
            rows.append("- ").append(id).append("｜").append(classes.modName())
                    .append(" ").append(classes.version()).append("｜").append(classes.jar()).append('\n');
            rows.append("  物品 ").append(classes.item());
            if (!classes.block().isEmpty()) rows.append("｜方塊 ").append(classes.block());
            if (!classes.blockEntity().isEmpty()) rows.append("｜方塊實體 ").append(classes.blockEntity());
            rows.append('\n');
        }
        return rows.isEmpty() ? "" : "【物品程式碼索引】\n" + rows;
    }

    public static List<String> extraIds(String question, GameContext ctx, PlayerSession session, UUID playerId) {
        LinkedHashSet<String> ids = new LinkedHashSet<>();
        if (ctx != null && ctx.interestIds != null) {
            for (String id : ctx.interestIds) if (id != null && !id.isBlank()) ids.add(id);
        }
        if (session != null && session.focusIds != null) {
            for (String id : session.focusIds) if (id != null && !id.isBlank()) ids.add(id);
        }
        ids.addAll(extractItemIds(question));
        if (playerId != null) {
            List<ConversationStore.Msg> all = ConversationStore.get(playerId);
            int n = 0;
            for (int i = all.size() - 1; i >= 0 && n < 6; i--) {
                ConversationStore.Msg msg = all.get(i);
                if (msg == null) continue;
                String role = msg.role == null ? "" : msg.role;
                if (!"user".equals(role) && !"assistant".equals(role)) continue;
                ids.addAll(extractItemIds(msg.text));
                n++;
            }
        }
        return new ArrayList<>(ids);
    }

    public static void rememberFocus(PlayerSession session, KnowledgeIndex.RetrieveResult kb,
                                     String question, String answer) {
        if (session == null) return;
        session.ensureLists();
        LinkedHashSet<String> next = new LinkedHashSet<>();
        if (kb != null) {
            for (KnowledgeIndex.Hit h : kb.selected) addFocusFromHit(next, h);
            for (KnowledgeIndex.Hit h : kb.skipped) addFocusFromHit(next, h);
        }
        for (String id : extractItemIds(question)) next.add(id);
        for (String id : extractItemIds(answer)) next.add(id);
        // Keep previous focus after the newly resolved ones, then trim.
        if (session.focusIds != null) {
            for (String id : session.focusIds) if (id != null && !id.isBlank()) next.add(id);
        }
        List<String> list = new ArrayList<>(next);
        if (list.size() > FOCUS_CAP) list = new ArrayList<>(list.subList(0, FOCUS_CAP));
        session.focusIds = list;
    }

    private static void addFocusFromHit(Set<String> into, KnowledgeIndex.Hit h) {
        if (h == null || h.key == null || h.key.isBlank()) return;
        if ("item".equals(h.kind) || "recipe".equals(h.kind)) into.add(h.key);
    }

    public static String localSummary(UUID playerId, String currentQuestion) {
        List<ConversationStore.Msg> all = playerId == null ? List.of() : ConversationStore.get(playerId);
        List<ConversationStore.Msg> picked = new ArrayList<>();
        for (int i = all.size() - 1; i >= 0 && picked.size() < SUMMARY_TURNS * 2; i--) {
            ConversationStore.Msg m = all.get(i);
            if (m == null) continue;
            String role = m.role == null ? "" : m.role;
            if (!"user".equals(role) && !"assistant".equals(role)) continue;
            if ("user".equals(role) && currentQuestion != null && currentQuestion.equals(m.text) && picked.isEmpty()) {
                continue;
            }
            picked.add(0, m);
        }
        if (picked.isEmpty()) return "（尚無先前對話可摘要）";
        StringBuilder sb = new StringBuilder();
        for (ConversationStore.Msg m : picked) {
            String role = "user".equals(m.role) ? "玩家" : "助手";
            String body = PromptSections.trimTokens(m.text == null ? "" : m.text.replace('\n', ' '),
                    SUMMARY_TOKENS_PER_TURN);
            sb.append("- ").append(role).append("：").append(body);
            if (m.images != null && !m.images.isEmpty()) {
                sb.append("（曾附圖：").append(String.join("、", m.images)).append("）");
            }
            sb.append("\n");
        }
        return sb.toString().trim();
    }

    public static String recipeKey(String recipeContext) {
        if (recipeContext == null || recipeContext.isBlank()) return "";
        return "recipe-ctx:" + Integer.toHexString(recipeContext.hashCode());
    }

    public static String imageKey(Pictures.Saved img) {
        if (img == null || img.path == null) return "";
        return img.path.toAbsolutePath().normalize().toString();
    }

    public static Built build(String question, GameContext ctx, KnowledgeIndex.RetrieveResult kb,
                              String recipeContext, UUID playerId, List<Pictures.Saved> images,
                              PlayerSession session, boolean firstTurn, String memo) {
        return build(question, ctx, kb, recipeContext, playerId, images, session, firstTurn, memo, null, "");
    }

    public static Built build(String question, GameContext ctx, KnowledgeIndex.RetrieveResult kb,
                              String recipeContext, UUID playerId, List<Pictures.Saved> images,
                              PlayerSession session, boolean firstTurn, String memo,
                              QueryRewriter.Result rewrite, String toolFacts) {
        if (session != null) session.ensureLists();
        Built b = new Built();
        b.firstTurn = firstTurn;
        b.kb = kb == null ? new KnowledgeIndex.RetrieveResult() : kb;
        b.seededWithMemo = memo != null && !memo.isBlank();
        b.extraIds = extraIds(question, ctx, session, playerId);

        List<Pictures.Saved> incoming = images == null ? List.of() : images;
        Collection<String> alreadyImg = session == null || session.sentImagePaths == null
                ? Set.of() : session.sentImagePaths;
        for (Pictures.Saved img : incoming) {
            String key = imageKey(img);
            if (key.isEmpty()) continue;
            if (alreadyImg.contains(key)) {
                b.imageRefs.add(img.path.getFileName().toString());
            } else {
                b.attachImages.add(img);
            }
        }

        PromptSections sec = new PromptSections();
        if (firstTurn) {
            sec.system = systemPrompt();
        } else {
            sec.system = continuePrefix();
        }
        sec.context = "【玩家狀態】\n" + (ctx == null ? "" : ctx.format()) + "\n";
        sec.context += itemCodeIndex(question, ModCode::itemClasses);
        if (b.seededWithMemo) {
            sec.history = "【先前對話摘要（因壓縮或無法續用舊 session 而寫入）】\n" + memo.trim() + "\n";
        } else if (firstTurn && playerId != null) {
            // Fresh CLI session but we still have chat history (e.g. after undo): seed a short recap only.
            String recap = PromptSections.formatRecentHistory(playerId, question,
                    PromptSections.HISTORY_TURNS, PromptSections.HISTORY_TOKENS_PER_TURN);
            if (recap != null && !recap.isBlank()) sec.history = recap;
        }
        String kbText = b.kb.text == null ? "" : b.kb.text;
        if (!kbText.isBlank()) {
            String label = firstTurn
                    ? "【知識庫片段（請優先採用，並保留來源；已精選、已截斷）】\n"
                    : "【新知識庫片段（這一輪尚未寄過，請優先採用並保留來源）】\n";
            sec.knowledge = label + kbText;
        }
        b.recipeKey = recipeKey(recipeContext);
        boolean recipeAlready = !b.recipeKey.isEmpty() && session != null
                && session.sentKbIds != null && session.sentKbIds.contains(b.recipeKey);
        if (recipeContext != null && !recipeContext.isBlank() && !recipeAlready) {
            sec.recipe = "【遊戲內實際配方（來自配方管理器 / EMI，請以此為準，勿編造材料）】\n"
                    + PromptSections.trimTokens(recipeContext.trim(), PromptSections.RECIPE_TOKEN_CAP) + "\n";
            b.recipeNew = true;
        }
        sec.question = "【玩家這次的問題】\n" + question + "\n";
        if (rewrite != null && rewrite.followUp && rewrite.rewritten != null && !rewrite.rewritten.equals(question)) {
            sec.question += "【改寫提示】" + rewrite.rewritten + "\n";
        }
        if (toolFacts != null && !toolFacts.isBlank()) {
            sec.knowledge = (sec.knowledge == null ? "" : sec.knowledge)
                    + "【工具查詢結果（CLI 無法自行呼叫工具時的本地後備，請優先採用並標來源）】\n"
                    + toolFacts.trim() + "\n";
        }
        StringBuilder note = new StringBuilder();
        if (!b.attachImages.isEmpty()) {
            note.append("\n【玩家這次附上的圖片】共 ").append(b.attachImages.size())
                    .append(" 張，請直接查看檔案後再回答。\n");
            for (Pictures.Saved img : b.attachImages) {
                note.append("- ").append(img.path.toAbsolutePath().normalize())
                        .append(" (").append(img.mime).append(", ")
                        .append(img.width).append("x").append(img.height).append(")\n");
            }
        }
        if (!b.imageRefs.isEmpty()) {
            note.append("\n【先前已附上的圖片仍可參考（未重送檔案）】")
                    .append(String.join("、", b.imageRefs)).append("\n");
        } else if ((b.attachImages.isEmpty()) && session != null && session.sentImagePaths != null
                && !session.sentImagePaths.isEmpty() && !firstTurn) {
            List<String> names = new ArrayList<>();
            for (String p : session.sentImagePaths) {
                try { names.add(Path.of(p).getFileName().toString()); } catch (Exception e) { names.add(p); }
            }
            note.append("\n【先前已附上的圖片仍可參考（未重送檔案）】")
                    .append(String.join("、", names)).append("\n");
        }
        sec.imageNote = note.toString();
        sec.log(question == null ? "" : question.replace('\n', ' '));
        b.sections = sec;
        b.prompt = sec.build();
        b.bytes = sec.bytes(b.prompt);
        b.tokensEst = sec.tokens(b.prompt);
        return b;
    }

    public static void markSent(PlayerSession session, Built b) {
        if (session == null || b == null) return;
        session.ensureLists();
        if (b.kb != null) {
            for (KnowledgeIndex.Hit h : b.kb.selected) {
                String id = h.id();
                if (!id.isBlank() && !session.sentKbIds.contains(id)) session.sentKbIds.add(id);
            }
        }
        if (b.recipeNew && b.recipeKey != null && !b.recipeKey.isBlank()
                && !session.sentKbIds.contains(b.recipeKey)) {
            session.sentKbIds.add(b.recipeKey);
        }
        for (Pictures.Saved img : b.attachImages) {
            String key = imageKey(img);
            if (!key.isBlank() && !session.sentImagePaths.contains(key)) session.sentImagePaths.add(key);
        }
    }

    public static List<String> kbIds(List<KnowledgeIndex.Hit> hits) {
        List<String> ids = new ArrayList<>();
        if (hits == null) return ids;
        for (KnowledgeIndex.Hit h : hits) ids.add(h.id());
        return ids;
    }

    public static void logTurn(PlayerSession session, Built b, String resumeId, boolean resumed,
                               boolean compactBefore, boolean resumeFail, int usageTotal, int usageSession,
                               int tokensCum, String answerHint) {
        JsonObject o = new JsonObject();
        o.addProperty("ts", TS.format(ZonedDateTime.now(java.time.ZoneId.of("Asia/Taipei"))) + " Asia/Taipei");
        o.addProperty("player", session == null ? "" : session.playerName);
        o.addProperty("resume", resumed);
        o.addProperty("resumeId", resumeId == null ? "" : resumeId);
        o.addProperty("sessionId", session != null && session.grokSessionId != null ? session.grokSessionId : "");
        o.addProperty("firstTurn", b != null && b.firstTurn);
        o.addProperty("compactBefore", compactBefore);
        o.addProperty("resumeFail", resumeFail);
        o.addProperty("bytes", b == null ? 0 : b.bytes);
        o.addProperty("tokensEst", b == null ? 0 : b.tokensEst);
        o.addProperty("tokensCum", tokensCum);
        o.addProperty("usageTotal", usageTotal);
        o.addProperty("usageSession", usageSession);
        o.addProperty("recipeNew", b != null && b.recipeNew);
        o.addProperty("imagesNew", b == null ? 0 : b.attachImages.size());
        o.addProperty("imagesRef", b == null ? 0 : b.imageRefs.size());
        o.addProperty("sections", b == null || b.sections == null ? "" : b.sections.report());
        o.addProperty("answerHint", answerHint == null ? "" : answerHint);
        JsonArray neu = new JsonArray();
        JsonArray skip = new JsonArray();
        if (b != null && b.kb != null) {
            for (String id : kbIds(b.kb.selected)) neu.add(id);
            for (String id : kbIds(b.kb.skipped)) skip.add(id);
        }
        o.add("kbNew", neu);
        o.add("kbSkip", skip);
        if (session != null) {
            o.addProperty("sentKbCount", session.sentKbIds == null ? 0 : session.sentKbIds.size());
            o.addProperty("sentImageCount", session.sentImagePaths == null ? 0 : session.sentImagePaths.size());
            o.addProperty("compactCount", session.compactCount);
        }
        String line = o.toString();
        MineChatLm.LOGGER.info("[mine-chat-lm] turn {}", line);
        try {
            Path root = AiConfig.root();
            if (root == null) return;
            Path f = root.resolve("work").resolve("session-turns.jsonl");
            Files.createDirectories(f.getParent());
            Files.writeString(f, line + "\n", StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        } catch (Exception e) {
            MineChatLm.LOGGER.warn("[mine-chat-lm] session-turns log failed: {}", e.toString());
        }
    }
}
