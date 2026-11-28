package lunchtime.ai;

import java.util.List;

/**
 * 【問題重現測試】T-06 / REV-11：KnowledgeIndex.tokenize 不應把全形標點（、，。）黏進 CJK 詞彙。
 *
 * <p>現況（修正前）：Tokens.isCjk 把 CJK_SYMBOLS_AND_PUNCTUATION 視為 CJK，
 * 「稻米、番茄，高麗菜。」會被當成一整串並產生「米、」「、番」等跨標點 n-gram → 本測試預期「失敗」（exit 1）。
 * 修正後：本測試應通過，屆時請把它加入 scripts/run-tests.sh 與 tests/run-pure-tests.sh 的必跑清單。
 */
public final class TokenizePunctuationReproTest {
    private static int fails = 0;

    public static void main(String[] args) {
        List<String> t = KnowledgeIndex.tokenize("稻米、番茄，高麗菜。");
        System.out.println("tokens = " + t);
        for (String tok : t) {
            boolean bad = tok.contains("、") || tok.contains("，") || tok.contains("。");
            if (bad) {
                System.out.println("FAIL token 含全形標點: " + tok);
                fails++;
            }
        }
        ok("含 稻米", t.contains("稻米"));
        ok("含 番茄", t.contains("番茄"));
        ok("含 高麗菜", t.contains("高麗菜"));
        ok("含 2-gram 高麗", t.contains("高麗"));

        // 全形括號 / 書名號也屬 CJK 標點區塊，同樣不應黏詞
        List<String> t2 = KnowledgeIndex.tokenize("「烹飪鍋」（農夫樂事）");
        System.out.println("tokens2 = " + t2);
        ok("「」（）不入 token", t2.stream().noneMatch(s -> s.contains("「") || s.contains("」")
                || s.contains("（") || s.contains("）")));
        ok("含 烹飪鍋", t2.contains("烹飪鍋"));
        ok("含 農夫樂事", t2.contains("農夫樂事"));

        if (fails > 0) {
            System.err.println("TokenizePunctuationReproTest FAILED " + fails + "（預期：REV-11 修正前會失敗）");
            System.exit(1);
        }
        System.out.println("TokenizePunctuationReproTest ok");
    }

    private static void ok(String name, boolean cond) {
        System.out.println((cond ? "ok   " : "FAIL ") + name);
        if (!cond) fails++;
    }
}
