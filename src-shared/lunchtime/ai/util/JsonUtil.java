package lunchtime.ai.util;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

/** Null-safe JSON field reads and single-line shortening shared by server and client. */
public final class JsonUtil {
    private JsonUtil() {}

    public static String str(JsonObject o, String key, String def) {
        if (o == null || key == null || !o.has(key) || o.get(key) == null || o.get(key).isJsonNull()) return def;
        JsonElement el = o.get(key);
        if (!el.isJsonPrimitive()) return def;
        return el.getAsString();
    }

    public static int intOf(JsonObject o, String key, int def) {
        if (o == null || key == null || !o.has(key) || o.get(key) == null || o.get(key).isJsonNull()) return def;
        JsonElement el = o.get(key);
        if (!el.isJsonPrimitive() || !el.getAsJsonPrimitive().isNumber()) return def;
        try {
            return el.getAsInt();
        } catch (Exception e) {
            return def;
        }
    }

    public static boolean bool(JsonObject o, String key, boolean def) {
        if (o == null || key == null || !o.has(key) || o.get(key) == null || o.get(key).isJsonNull()) return def;
        JsonElement el = o.get(key);
        if (!el.isJsonPrimitive() || !el.getAsJsonPrimitive().isBoolean()) return def;
        return el.getAsBoolean();
    }

    /** One line, trimmed, ellipsis when longer than {@code max}. Null becomes {@code ""}. */
    public static String shorten(String s, int max) {
        if (s == null) return "";
        String one = s.replace('\n', ' ').trim();
        if (max < 0) max = 0;
        return one.length() <= max ? one : one.substring(0, max) + "…";
    }
}
