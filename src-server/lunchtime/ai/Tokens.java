package lunchtime.ai;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

public final class Tokens {
    private Tokens() {}

    /**
     * Estimate tokens when the CLI does not report usage: ~1 per CJK ideograph,
     * ~1 per 4 other code points (common byte/word heuristic).
     */
    public static int estimate(String text) {
        if (text == null || text.isEmpty()) {
            return 0;
        }
        int cjk = 0;
        int other = 0;
        for (int i = 0; i < text.length(); ) {
            int cp = text.codePointAt(i);
            i += Character.charCount(cp);
            if (isCjk(cp)) {
                cjk++;
            } else {
                other++;
            }
        }
        return Math.max(1, cjk + (other + 3) / 4);
    }

    public static boolean isCjk(int cp) {
        Character.UnicodeBlock block = Character.UnicodeBlock.of(cp);
        return block == Character.UnicodeBlock.CJK_UNIFIED_IDEOGRAPHS
                || block == Character.UnicodeBlock.CJK_UNIFIED_IDEOGRAPHS_EXTENSION_A
                || block == Character.UnicodeBlock.CJK_COMPATIBILITY_IDEOGRAPHS
                || block == Character.UnicodeBlock.CJK_SYMBOLS_AND_PUNCTUATION;
    }

    /**
     * Prefer {@code usage.total_tokens} when present; otherwise sum the documented
     * input + cache + output fields. Returns 0 if nothing usable is in the object.
     */
    /**
     * Cumulative session tokens when the CLI reports them ({@code usage.session_tokens}).
     * Returns 0 if absent.
     */
    public static int parseSessionTokens(JsonObject root) {
        if (root == null) return 0;
        int direct = intField(root, "session_tokens");
        if (direct <= 0) direct = intField(root, "sessionTokens");
        JsonObject usage = obj(root, "usage");
        if (usage != null) {
            int s = intField(usage, "session_tokens");
            if (s <= 0) s = intField(usage, "sessionTokens");
            if (s > 0) return s;
        }
        return Math.max(0, direct);
    }

    public static int parseUsageTotal(JsonObject root) {
        if (root == null) {
            return 0;
        }
        JsonObject usage = obj(root, "usage");
        if (usage == null) {
            return 0;
        }
        int total = intField(usage, "total_tokens");
        if (total > 0) {
            return total;
        }
        return intField(usage, "input_tokens")
                + intField(usage, "cache_read_input_tokens")
                + intField(usage, "cache_creation_input_tokens")
                + intField(usage, "cached_input_tokens")
                + intField(usage, "output_tokens")
                + intField(usage, "reasoning_output_tokens");
    }

    private static JsonObject obj(JsonObject o, String key) {
        if (!o.has(key) || !o.get(key).isJsonObject()) {
            return null;
        }
        return o.getAsJsonObject(key);
    }

    private static int intField(JsonObject o, String key) {
        if (o == null || !o.has(key)) {
            return 0;
        }
        JsonElement el = o.get(key);
        if (!el.isJsonPrimitive() || !el.getAsJsonPrimitive().isNumber()) {
            return 0;
        }
        try {
            return Math.max(0, el.getAsInt());
        } catch (Exception e) {
            return 0;
        }
    }
}
