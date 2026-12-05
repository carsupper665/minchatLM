package minechatlm.client;

import minechatlm.text.ZhConv;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.Map;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Regression test for Render-thread lag on AdvisorScreen.send() and tick()
 * when asking how-to questions against a modded item registry.
 */
public final class SendLagReproTest {
    private static int fails = 0;

    public static void main(String[] args) {
        testRawScan();
        testIndexedResolve();
        testAutoOpen();

        if (fails > 0) {
            System.err.println("SendLagReproTest FAILED " + fails);
            System.exit(1);
        }
        System.out.println("SendLagReproTest ok");
    }

    private static final String MISS = "請問自動刷鐵機怎麼做？";
    private static final String POT = "farmersdelight:cooking_pot";
    private static final String ANSWER_TAG = "[item:minecraft:stick]";

    private static void testRawScan() {
        List<Set<String>> aliases = buildModdedAliases(3000);
        String stripped = ItemNames.stripHowTo(MISS);
        String normalized = ItemNames.normalize(MISS);
        Runnable scan = () -> {
            if (scanRaw(aliases, stripped) != 0 || scanRaw(aliases, normalized) != 0) {
                throw new AssertionError("Expected both raw scans to miss");
            }
        };
        underBudget("3,000 raw items, two unresolved scans", 120, scan); // 40 ms flaked at 46-74 ms on slower machines
    }

    private static void testIndexedResolve() {
        List<Set<String>> aliases = buildModdedAliases(11_997);
        var entries = new ArrayList<ItemNames.Index.Entry<String>>(12_000);
        for (Set<String> names : aliases) {
            String id = names.iterator().next();
            entries.add(new ItemNames.Index.Entry<>(id, id, names));
        }
        entries.add(new ItemNames.Index.Entry<>(POT, POT, List.of("Cooking Pot", "料理鍋")));
        entries.add(new ItemNames.Index.Entry<>("minecraft:stick", "minecraft:stick", List.of("Stick")));
        entries.add(new ItemNames.Index.Entry<>("minecraft:string", "minecraft:string", List.of("Thread")));
        var index = new ItemNames.Index<>(entries);
        Map<String, String> tags = new HashMap<>();
        tags.put(POT, POT);
        tags.put("minecraft:stick", "minecraft:stick");
        tags.put("minecraft:string", "minecraft:string");

        ok("strong name beats the answer tag",
                POT.equals(index.resolve("How to craft a cooking pot?", ANSWER_TAG, tags::get)));
        ok("strong name beats the question tag",
                POT.equals(index.resolve("How to craft a cooking pot? [item:minecraft:stick]", null, tags::get)));
        String weak = "gizmo stick";
        var weakMatch = index.bestName(weak);
        ok("test query yields a weak name", weakMatch != null && weakMatch.score >= 40
                && weakMatch.score < ItemNames.STRONG);
        String taggedQuestion = weak + " [item:minecraft:string]";
        var taggedName = index.bestName(taggedQuestion);
        ok("tagged question still yields the competing weak name",
                taggedName != null && "minecraft:stick".equals(taggedName.entry.value)
                        && taggedName.score >= 40 && taggedName.score < ItemNames.STRONG);
        ok("question tag beats a weak name",
                "minecraft:string".equals(index.resolve(taggedQuestion, null, tags::get)));
        ok("weak name beats the answer tag",
                "minecraft:stick".equals(index.resolve(weak, "[item:minecraft:string]", tags::get)));
        ok("answer tag is the fallback",
                "minecraft:stick".equals(index.resolve(MISS, ANSWER_TAG, tags::get)));
        ok("simplified question matches the traditional alias",
                POT.equals(index.resolve("请问怎么做料理锅？", ANSWER_TAG, tags::get)));

        underBudget("12,000 indexed items, unresolved resolve", 15, () -> {
            if (index.resolve(MISS, null, tags::get) != null) throw new AssertionError("Expected indexed miss");
        });
    }

    private static void testAutoOpen() {
        var tracker = new ItemNames.AutoOpenTracker();
        tracker.start(21, MISS, 1);
        ok("tracker retains request and question", tracker.isActive() && tracker.requestId() == 21
                && MISS.equals(tracker.question()));
        underBudget("20 streaming ticks after an initial miss", 2, () -> {
            String extra = "";
            tracker.nextExtraTag(extra);
            for (int i = 0; i < 20; i++) {
                extra += "請等待回答。";
                if (tracker.needsQuestionLookup(1) || tracker.nextExtraTag(extra) != null
                        || tracker.nextExtraTag(extra) != null) {
                    throw new AssertionError("Unexpected lookup or tag");
                }
            }
        });

        tracker.start(22, MISS, -1);
        ok("warming index does not request a lookup", !tracker.needsQuestionLookup(0));
        ok("first ready generation requests a lookup", tracker.needsQuestionLookup(1));
        tracker.markQuestionChecked(1);
        ok("ready generation is checked once", !tracker.needsQuestionLookup(1));
        ok("a rebuilt index requests a lookup", tracker.needsQuestionLookup(2));
        String chunk = "請使用 [item:farmers";
        ok("partial tag is ignored", tracker.nextExtraTag(chunk) == null);
        String full = chunk + "delight:cooking_pot] 來製作料理。";
        ok("split tag is found", POT.equals(tracker.nextExtraTag(full)));
        ok("unchanged answer is not scanned again", tracker.nextExtraTag(full) == null);
        ok("new tag wins over an already scanned tag in the overlap",
                "minecraft:stick".equals(tracker.nextExtraTag(full + ANSWER_TAG)));
        ok("shorter answer is scanned from the beginning",
                "minecraft:stick".equals(tracker.nextExtraTag(ANSWER_TAG)));
        ok("empty reset clears the scan position", tracker.nextExtraTag("") == null
                && "minecraft:stick".equals(tracker.nextExtraTag(ANSWER_TAG)));
        tracker.clear();
        ok("cleared tracker ignores later updates", !tracker.isActive() && !tracker.needsQuestionLookup(2)
                && tracker.nextExtraTag(full) == null);
    }

    private static void underBudget(String name, int budgetMs, Runnable action) {
        for (int i = 0; i < 5; i++) action.run();
        long fastest = Long.MAX_VALUE;
        // Up to 3 rounds with a pause between them, so a short burst of machine
        // load does not fail the budget; a real slowdown fails every round.
        for (int round = 0; round < 3 && fastest / 1_000_000.0 >= budgetMs; round++) {
            if (round > 0) {
                try { Thread.sleep(200); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
            }
            for (int i = 0; i < 3; i++) {
                long start = System.nanoTime();
                action.run();
                fastest = Math.min(fastest, System.nanoTime() - start);
            }
        }
        double fastestMs = fastest / 1_000_000.0;
        ok(String.format("%s took %.3f ms (< %d ms)", name, fastestMs, budgetMs), fastestMs < budgetMs);
    }

    private static int scanRaw(List<Set<String>> index, String query) {
        int best = 0;
        for (Set<String> names : index) {
            int s = ItemNames.score(query, names);
            if (s > best) best = s;
        }
        return best;
    }

    static List<Set<String>> buildModdedAliases(int count) {
        String[] mods = {"minecraft", "create", "farmersdelight", "kaleidoscope_cookery", "everycomp", "handcrafted"};
        String[] zhRoots = {"橡木", "雲杉木", "樺木", "櫻花木", "竹製", "銅製", "黃銅", "安山", "鐵製", "深板岩"};
        String[] zhTypes = {"廚櫃", "餐桌", "長椅", "料理碗", "燉鍋", "派餅", "濃湯", "茶杯", "齒輪箱", "外殼"};
        List<Set<String>> out = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            String mod = mods[i % mods.length];
            String zr = zhRoots[i % zhRoots.length];
            String zt = zhTypes[(i / zhRoots.length) % zhTypes.length];
            String path = "variant_" + (i % 97) + "_" + (i / 97) + "_block";
            String id = mod + ":" + path;
            String en = "Polished " + path.replace('_', ' ') + " " + i;
            String zhTw = zr + zt + (i / 100);
            String zhCn = zr.replace('雲', '云').replace('樺', '桦').replace('櫻', '樱').replace('製', '制')
                    .replace('銅', '铜').replace('黃', '黄').replace('鐵', '铁')
                    + zt.replace('廚', '厨').replace('櫃', '柜').replace('鍋', '锅').replace('餅', '饼')
                    .replace('濃', '浓').replace('湯', '汤').replace('齒', '齿').replace('輪', '轮').replace('殼', '壳')
                    + (i / 100);
            Set<String> set = new LinkedHashSet<>();
            set.add(id);
            set.add(path);
            set.add(path.replace('_', ' '));
            set.add(en);
            set.add(zhTw);
            set.add(ZhConv.s2t(zhCn));
            set.add(zhCn);
            out.add(set);
        }
        return out;
    }

    private static void ok(String name, boolean cond) {
        System.out.println((cond ? "ok   " : "FAIL ") + name);
        if (!cond) fails++;
    }
}
