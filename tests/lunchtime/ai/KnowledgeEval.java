package lunchtime.ai;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** Offline before/after retrieval eval (~20 questions) plus section size report. */
public final class KnowledgeEval {
    public static void main(String[] args) throws Exception {
        Path mods = Path.of(args.length > 0 ? args[0] : "/workspace/lunchtime-trim/testenv/client/mods");
        Path faq = Path.of(args.length > 1 ? args[1] : "/workspace/lunchtime-trim/testenv/client/config/lunchtime-ai/faq");
        Path out = Path.of(args.length > 2 ? args[2] : "/workspace/lunchtime-trim/testenv/logs/ai259/kb-eval.txt");
        System.out.println("loading index from " + mods);
        long t0 = System.currentTimeMillis();
        KnowledgeIndex idx = KnowledgeIndex.load(mods, faq);
        System.out.println("index " + idx.status() + " in " + (System.currentTimeMillis() - t0) + "ms");
        KnowledgeBase.setIndexForTests(idx);

        Case[] cases = cases();
        int newHit = 0, oldHit = 0, n = cases.length;
        StringBuilder report = new StringBuilder();
        report.append("KnowledgeEval 2.5.9 (tools vs 2.5.7 retrieve vs legacy)\n");
        report.append(idx.status()).append('\n');
        report.append("questions=").append(n).append('\n');

        String sys = "你是「午餐時光 Trim Create & Delight」（Minecraft 1.21.1 / NeoForge 21.1.266）的伺服器內諮詢助手。"
                + "請一律用繁體中文（台灣用詞）回答，精簡實用。不要編造這個包沒有的模組。"
                + "可用 Markdown（標題、清單、粗體、程式碼、表格、連結）。提到遊戲物品時可用 [item:modid:id] 語法。"
                + "回覆時若用到知識庫片段，請點出「來源」。最近幾輪文字會附在下方；不要假設還有更早的對話。\n\n";
        String ctx = "【玩家狀態】\n名稱：Player\n維度：minecraft:overworld\n座標：100 64 20\n手持：minecraft:air\n附近：create:mechanical_press, farmersdelight:cooking_pot\n";

        String[] typical = {
                "糍粑盤怎麼做",
                "機械壓機怎麼用",
                "Farmer's Delight 烹飪鍋怎麼用",
                "這個包還能做什麼",
                "看圖這是什麼機器"
        };

        report.append("\n=== typical section sizes (new vs legacy KB) ===\n");
        for (String q : typical) {
            KnowledgeIndex.RetrieveResult nw = idx.retrieve(q, List.of(), KnowledgeIndex.DEFAULT_TOP_K, KnowledgeIndex.DEFAULT_TOKEN_CAP);
            KnowledgeIndex.RetrieveResult old = idx.retrieveLegacy(q, List.of(), KnowledgeIndex.DEFAULT_TOP_K);
            PromptSections a = sections(sys, ctx, nw.text, q, q.contains("看圖"));
            PromptSections b = sections(sys, ctx, old.text, q, q.contains("看圖"));
            // Legacy also typically resent a long history + maybe --resume. Model a fat history.
            b.history = fatHistory();
            report.append("Q: ").append(q).append('\n');
            report.append("  NEW  ").append(a.report()).append('\n');
            report.append("  OLD  ").append(b.report()).append('\n');
            report.append("  new-keys: ").append(keys(nw)).append('\n');
            System.out.println("typical " + q + " new~" + a.tokens(a.build()) + " old~" + b.tokens(b.build()));
        }

        report.append("\n=== eval set hit rate (TOOLS / 2.5.7-NEW / LEGACY) ===\n");
        int toolHit = 0;
        for (Case c : cases) {
            KnowledgeIndex.RetrieveResult nw = idx.retrieve(c.q, List.of(), KnowledgeIndex.DEFAULT_TOP_K, KnowledgeIndex.DEFAULT_TOKEN_CAP);
            KnowledgeIndex.RetrieveResult old = idx.retrieveLegacy(c.q, List.of(), KnowledgeIndex.DEFAULT_TOP_K);
            String tools = KbTools.gatherText(c.q, List.of());
            boolean th = c.requireAll ? containsAll(tools, c.needles) : containsAny(tools, c.needles);
            boolean nh = c.requireAll ? containsAll(nw.text, c.needles) : containsAny(nw.text, c.needles);
            boolean oh = c.requireAll ? containsAll(old.text, c.needles) : containsAny(old.text, c.needles);
            if (c.expectMiss) {
                th = !containsStrong(tools, c.needles);
                nh = !containsStrong(nw.text, c.needles);
                oh = !containsStrong(old.text, c.needles);
            }
            if (c.expectMiss) {
                // negative case: success is NOT finding a made-up item as if it existed? we still score presence of honesty later.
                // For retrieval, a miss on needles is a HIT for "does not invent".
                th = !containsStrong(tools, c.needles);
                nh = !containsStrong(nw.text, c.needles);
                oh = !containsStrong(old.text, c.needles);
            }
            if (th) toolHit++;
            if (nh) newHit++;
            if (oh) oldHit++;
            report.append(th ? "T-HIT " : "T-MISS")
                    .append(" ").append(nh ? "N-HIT " : "N-MISS")
                    .append(" ").append(oh ? "L-HIT " : "L-MISS")
                    .append("  tools=").append(Tokens.estimate(tools)).append("t")
                    .append("  new=").append(nw.tokens).append("t/").append(nw.bytes).append("B")
                    .append("  old=").append(old.tokens).append("t/").append(old.bytes).append("B")
                    .append("  ").append(c.q)
                    .append("  needles=").append(String.join("|", c.needles))
                    .append("  keys=").append(keys(nw))
                    .append('\n');
        }
        // Multi-turn follow-ups: rewrite with focus from turn 1, then gather.
        report.append("\n=== multi-turn pronoun follow-ups ===\n");
        int followN = 0, followHit = 0;
        String[][] follows = new String[][] {
                {"糍粑盤怎麼做", "那碗從哪來", "bowl|碗|ciba|糍粑|sticky_rice"},
                {"機械壓機怎麼用", "它要怎麼放", "mechanical_press|機械壓機"},
                {"安山合金怎麼做", "那個要什麼材料", "andesite_alloy|安山合金"},
                {"番茄湯怎麼煮", "它在哪個鍋做", "tomato_soup|番茄|cooking_pot|烹飪鍋"},
                {"鐵板怎麼壓", "那是什麼機器壓的", "iron_sheet|鐵板|pressing|mechanical_press|壓機"},
        };
        for (String[] row : follows) {
            followN++;
            com.google.gson.JsonObject g = KbTools.gather(row[0], List.of());
            java.util.List<String> focus = KbTools.focusIdsFrom(g);
            QueryRewriter.Result rw = QueryRewriter.rewrite(row[1], focus);
            String facts = KbTools.gatherText(rw.rewritten, rw.resolvedIds);
            boolean hit = containsAny(facts, row[2].split("\\|")) && rw.followUp;
            if (hit) followHit++;
            report.append(hit ? "HIT " : "MISS")
                    .append("  t1=").append(row[0])
                    .append("  t2=").append(row[1])
                    .append("  rewritten=").append(rw.rewritten)
                    .append("  focus=").append(String.join(",", focus))
                    .append("  followUp=").append(rw.followUp)
                    .append('\n');
        }
        String summary = "hit-rate TOOLS " + toolHit + "/" + n + " (" + pct(toolHit, n) + "%)"
                + "  2.5.7-NEW " + newHit + "/" + n + " (" + pct(newHit, n) + "%)"
                + "  LEGACY " + oldHit + "/" + n + " (" + pct(oldHit, n) + "%)"
                + "  FOLLOW-UP " + followHit + "/" + followN + " (" + pct(followHit, followN) + "%)";
        report.append('\n').append(summary).append('\n');
        Files.createDirectories(out.getParent());
        Files.writeString(out, report.toString(), StandardCharsets.UTF_8);
        System.out.println(summary);
        System.out.println("wrote " + out);
        // eval is a measurement, not a hard fail on miss rate
    }

    static String keys(KnowledgeIndex.RetrieveResult r) {
        StringBuilder sb = new StringBuilder();
        int i = 0;
        for (KnowledgeIndex.Hit h : r.selected) {
            if (i++ > 0) sb.append(", ");
            sb.append(h.kind).append(':').append(h.key);
            if (i >= 6) break;
        }
        return sb.toString();
    }

    static PromptSections sections(String sys, String ctx, String kb, String q, boolean image) {
        PromptSections s = new PromptSections();
        s.system = sys;
        s.context = ctx;
        s.knowledge = "【知識庫片段（請優先採用，並保留來源；已精選、已截斷）】\n" + kb;
        s.history = ""; // first turn; after 2.5.7 we also cap later turns
        s.question = "【玩家這次的問題】\n" + q + "\n";
        if (image) {
            s.imageNote = "\n【玩家這次附上的圖片】共 1 張，請直接查看檔案後再回答。\n- /tmp/shot.png (image/png, 640x360)\n";
        }
        return s;
    }

    /** Rough stand-in for 2.5.6: last many turns plus leftover KB dumps in the resume/history. */
    static String fatHistory() {
        StringBuilder sb = new StringBuilder();
        sb.append("\n【先前對話】\n");
        for (int i = 0; i < 8; i++) {
            sb.append("玩家：上一題 ").append(i).append(" 怎麼做機械壓機和烹飪鍋還有很多材料清單……\n");
            sb.append("助手：").append("A".repeat(800)).append('\n');
        }
        return sb.toString();
    }

    static boolean containsAny(String text, String[] needles) {
        if (text == null) return false;
        String t = text.toLowerCase(Locale.ROOT);
        for (String n : needles) {
            if (n != null && !n.isBlank() && t.contains(n.toLowerCase(Locale.ROOT))) return true;
        }
        return false;
    }

    static int pct(int a, int b) { return b == 0 ? 0 : (int) Math.round(a * 100.0 / b); }

    static boolean containsStrong(String text, String[] needles) {
        if (text == null) return false;
        String t = text.toLowerCase(Locale.ROOT);
        int n = 0;
        for (String nd : needles) {
            if (nd != null && !nd.isBlank() && t.contains(nd.toLowerCase(Locale.ROOT))) n++;
        }
        return n >= Math.min(2, needles.length);
    }

    static final class Case {
        final String q;
        final String[] needles;
        final boolean expectMiss;
        final boolean requireAll;
        Case(String q, String... needles) { this(q, false, false, needles); }
        Case(String q, boolean expectMiss, String... needles) { this(q, expectMiss, false, needles); }
        Case(String q, boolean expectMiss, boolean requireAll, String... needles) {
            this.q = q; this.needles = needles; this.expectMiss = expectMiss; this.requireAll = requireAll;
        }
    }

    static Case[] cases() {
        return new Case[] {
                q("糍粑盤怎麼做", "糍粑", "sticky_rice", "ci_ba", "ciba"),
                q("機械壓機怎麼用", "mechanical_press", "機械壓機", "Mechanical Press"),
                q("Farmer's Delight 烹飪鍋怎麼用", "cooking_pot", "烹飪鍋", "Cooking Pot"),
                q("砧板做什麼用", "cutting_board", "砧板", "Cutting Board"),
                q("安山合金怎麼做", "andesite_alloy", "安山合金", "Andesite Alloy"),
                q("機械攪拌機怎麼用", "mechanical_mixer", "攪拌機", "Mechanical Mixer"),
                q("怎麼做炒飯", "cooked_rice", "炒飯", "rice"),
                q("怎樣種高麗菜", "cabbage", "高麗菜", "Cabbage"),
                q("農夫樂事的爐子怎麼用", "farmersdelight:stove", "爐灶", "Stove"),
                q("平底鍋怎麼用", "skillet", "平底鍋", "Skillet"),
                q("麵團怎麼做", "create:dough", "麵團", "Dough"),
                q("鐵板怎麼壓", "iron_sheet", "鐵板", "Iron Sheet"),
                q("傳動桿是什麼", "create:shaft", "傳動桿", "Shaft"),
                q("輸送帶怎麼鋪", "create:belt", "輸送帶", "Belt"),
                q("小火爐怎麼做", "blaze_burner", "小火爐", "Blaze Burner"),
                q("西瓜汁怎麼做", "melon_juice", "西瓜汁", "Melon Juice"),
                q("flint knife 是哪一把刀", "flint_knife", "燧石刀", "Flint Knife"),
                q("番茄湯怎麼煮", "tomato_soup", "番茄", "Tomato"),
                q("怎樣自動做麵包", "bread", "麵包", "mechanical_press"),
                q("這個包還能做什麼好玩的", "create", "farmersdelight", "提示", "tip"),
                q("看圖這是什麼機器", "mechanical", "cooking_pot", "機器"),
                q("風力發電機怎麼做", "windmill", "風車", "Windmill"),
                q("水輪機怎麼用", "water_wheel", "水輪", "Water Wheel"),
                q("電子管怎麼做", "electron_tube", "電子管", "Electron Tube"),
                q("齒輪怎麼合成", "cogwheel", "齒輪", "Cogwheel"),
                q("黃銅怎麼做", "brass", "黃銅", "Brass"),
                q("精煉器是什麼", "refinery?no", "精煉", "spout", "basin"),
                q("緊湊型合成是什麼", "create", "mechanical_crafter", "機械合成"),
                q("廚鍋要放哪", "cooking_pot", "烹飪鍋"),
                q("稻米怎麼種", "rice", "稻", "Rice"),
                q("洋蔥在哪裡", "onion", "洋蔥", "Onion"),
                q("甜麵包怎麼做", "sweet_berry", "麵包", "pie", "cookie"),
                q("刀具台怎麼用", "cutting_board", "砧板"),
                q("烈焰人燃燒室怎麼做", "blaze_burner", "小火爐"),
                q("安山輪組是什麼", "andesite", "casing", "機殼"),
                q("輸送管道怎麼接", "pipe", "管道", "fluid"),
                q("攪拌盆怎麼用", "basin", "攪拌盆", "Basin"),
                q("這個包有沒有熱力膨脹", "thermal", "熱力膨脹"),
                miss("這個包怎麼做機制礦機", "mekanism", "digital_miner", "機制礦機"),
                miss("原版附魔台在哪個維度", "the_nether", "end_gateway"),
                // 2.5.9: same-name collisions and obtain/plant
                all("稻米是哪個模組的", "kaleidoscope_cookery:rice", "farmersdelight:rice"),
                all("稻米要怎麼獲得", "kaleidoscope_cookery:rice", "farmersdelight:rice"),
                all("森羅物語的稻米要怎麼種", "kaleidoscope_cookery:rice"),
                all("農夫樂事的稻米怎麼種", "farmersdelight:rice"),
                all("kaleidoscope_cookery:rice 怎麼獲得", "kaleidoscope_cookery:rice", "rice_panicle"),
                all("野稻米和野生水稻有什麼差別", "kaleidoscope_cookery:wild_rice", "farmersdelight:wild_rice"),
                all("番茄是哪個模組的", "kaleidoscope_cookery:tomato", "farmersdelight:tomato"),
                all("爐灶是哪個模組的", "kaleidoscope_cookery:stove", "farmersdelight:stove"),
                all("鐵刀和鐵菜刀有什麼不同", "farmersdelight:iron_knife", "kaleidoscope_cookery:iron_kitchen_knife"),
                q("生菜是哪個模組的", "kaleidoscope_cookery:lettuce"),
                q("高麗菜是哪個模組的", "farmersdelight:cabbage"),
                all("生菜和高麗菜是同一個東西嗎", "kaleidoscope_cookery:lettuce", "farmersdelight:cabbage"),
                q("兩個模組的稻米是不是同一種標籤", "c:seeds/rice", "c:crops/rice", "c:seeds"),
        };
    }

    static Case miss(String q, String... needles) { return new Case(q, true, needles); }

    static Case q(String q, String... needles) { return new Case(q, needles); }

    static Case all(String q, String... needles) { return new Case(q, false, true, needles); }

    static boolean containsAll(String text, String[] needles) {
        if (text == null) return false;
        String t = text.toLowerCase(Locale.ROOT);
        for (String n : needles) {
            if (n == null || n.isBlank()) continue;
            if (!t.contains(n.toLowerCase(Locale.ROOT))) return false;
        }
        return true;
    }
}
