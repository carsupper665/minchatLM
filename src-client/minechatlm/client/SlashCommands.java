package minechatlm.client;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Composer-only slash commands (not Minecraft commands, never sent to the model).
 * Typing {@code /} in the F7 input lists these; Enter runs the match.
 */
public final class SlashCommands {
    public enum Kind { NONE, COMPACT, NEW, UNDO, UNKNOWN }

    public record Cmd(Kind kind, String name, String hint, String... aliases) {
        boolean matches(String typed) {
            String t = typed.toLowerCase(Locale.ROOT);
            if (name.toLowerCase(Locale.ROOT).startsWith(t)) return true;
            for (String a : aliases) if (a.toLowerCase(Locale.ROOT).startsWith(t)) return true;
            return false;
        }
        boolean exact(String raw) {
            String t = norm(raw);
            if (t.equals(norm(name))) return true;
            for (String a : aliases) if (t.equals(norm(a))) return true;
            return false;
        }
    }

    public static final Cmd[] ALL = {
            new Cmd(Kind.COMPACT, "/compact", "壓縮目前的 CLI 對話（原生 compact，不行就改用摘要後開新 session）",
                    "/ai compact"),
            new Cmd(Kind.NEW, "/new", "清空這段對話並開新的（歷史＋CLI session；60 秒內可復原）",
                    "/清空", "/clear", "/ai 清空", "/ai clear", "/ai new", "/開新"),
            new Cmd(Kind.UNDO, "/復原", "復原剛才的清空（限 60 秒）",
                    "/undo", "/ai 復原", "/ai undo"),
    };

    private SlashCommands() {}

    /** Trim + fold a typed line into a comparable command token. */
    static String norm(String q) {
        if (q == null) return "";
        return q.trim().replaceAll("\\s+", " ").toLowerCase(Locale.ROOT);
    }

    /** True when the line looks like a single slash command (not a path like {@code /tmp/a} or a question). */
    public static boolean looksLikeCommand(String q) {
        String t = q == null ? "" : q.trim();
        if (!t.startsWith("/") || t.length() < 2) return false;
        if (t.contains("://") || t.indexOf('/', 1) >= 0 || t.contains(".")) return false;
        return t.matches("/[\\p{L}\\p{N}_ \\-]+");
    }

    public static Kind parse(String q) {
        if (!looksLikeCommand(q)) return Kind.NONE;
        for (Cmd c : ALL) if (c.exact(q)) return c.kind;
        return Kind.UNKNOWN;
    }

    /** Commands whose name/alias starts with the text so far (for the hint list). */
    public static List<Cmd> suggestions(String q) {
        String t = q == null ? "" : q.trim();
        List<Cmd> out = new ArrayList<>();
        if (!t.startsWith("/")) return out;
        for (Cmd c : ALL) if (c.matches(t)) out.add(c);
        return out;
    }

    /** Argument of {@code /ai seed ...}: "" shows the stored seed, "clear" clears it; null when not that command. */
    public static String seedArg(String q) {
        if (q == null || !q.trim().regionMatches(true, 0, "/ai", 0, 3)) return null;
        String r = q.trim().substring(3).trim();
        if (r.equalsIgnoreCase("seed")) return "";
        return r.length() > 4 && r.regionMatches(true, 0, "seed", 0, 4) && Character.isWhitespace(r.charAt(4)) ? r.substring(4).trim() : null;
    }
}
