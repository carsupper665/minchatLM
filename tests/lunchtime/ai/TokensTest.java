package lunchtime.ai;

import com.google.gson.JsonParser;

/**
 * REV-14：Tokens 估算與 usage 解析的行為保護測試（僅依賴 JDK + Gson）。
 * 注意：全形標點是否算 CJK 的問題屬 T-06（REV-11），由 TokenizePunctuationReproTest 負責，這裡不鎖定。
 */
public final class TokensTest {
    private static int fails = 0;

    public static void main(String[] args) {
        // estimate：~1 token / CJK 表意文字，~1 token / 4 個其他字元，最少 1
        eq("estimate null", 0, Tokens.estimate(null));
        eq("estimate empty", 0, Tokens.estimate(""));
        eq("estimate 1 latin -> min 1", 1, Tokens.estimate("a"));
        eq("estimate 4 latin", 1, Tokens.estimate("abcd"));
        eq("estimate 5 latin", 2, Tokens.estimate("abcde"));
        eq("estimate 2 CJK", 2, Tokens.estimate("稻米"));
        eq("estimate mixed 稻米abcd", 3, Tokens.estimate("稻米abcd"));
        ok("isCjk 稻", Tokens.isCjk('稻'));
        ok("isCjk ext-A 㐀", Tokens.isCjk(0x3400));
        ok("!isCjk a", !Tokens.isCjk('a'));

        // parseUsageTotal：優先 total_tokens，否則加總各欄位
        eq("usage null root", 0, Tokens.parseUsageTotal(null));
        eq("usage missing", 0, Tokens.parseUsageTotal(obj("{\"text\":\"hi\"}")));
        eq("usage total_tokens", 99, Tokens.parseUsageTotal(obj("{\"usage\":{\"total_tokens\":99,\"input_tokens\":1}}")));
        eq("usage codex sum 120+10+40+5", 175, Tokens.parseUsageTotal(obj(
                "{\"usage\":{\"input_tokens\":120,\"cached_input_tokens\":10,\"output_tokens\":40,\"reasoning_output_tokens\":5}}")));
        eq("usage claude sum 110+0+20+45", 175, Tokens.parseUsageTotal(obj(
                "{\"usage\":{\"input_tokens\":110,\"cache_creation_input_tokens\":0,\"cache_read_input_tokens\":20,\"output_tokens\":45}}")));
        eq("usage negative clamped", 5, Tokens.parseUsageTotal(obj("{\"usage\":{\"input_tokens\":-3,\"output_tokens\":5}}")));
        eq("usage string ignored", 0, Tokens.parseUsageTotal(obj("{\"usage\":{\"total_tokens\":\"12\"}}")));
        eq("usage not object", 0, Tokens.parseUsageTotal(obj("{\"usage\":5}")));

        // parseSessionTokens：usage.session_tokens > root.session_tokens；camelCase 亦可
        eq("session null", 0, Tokens.parseSessionTokens(null));
        eq("session in usage", 500, Tokens.parseSessionTokens(obj("{\"session_tokens\":7,\"usage\":{\"session_tokens\":500}}")));
        eq("session root", 7, Tokens.parseSessionTokens(obj("{\"session_tokens\":7}")));
        eq("session camel", 42, Tokens.parseSessionTokens(obj("{\"usage\":{\"sessionTokens\":42}}")));
        eq("session absent", 0, Tokens.parseSessionTokens(obj("{\"usage\":{\"total_tokens\":1}}")));

        if (fails > 0) {
            System.err.println("TokensTest FAILED " + fails);
            System.exit(1);
        }
        System.out.println("TokensTest ok");
    }

    private static com.google.gson.JsonObject obj(String s) {
        return JsonParser.parseString(s).getAsJsonObject();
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
