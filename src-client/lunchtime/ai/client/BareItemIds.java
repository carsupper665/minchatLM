package lunchtime.ai.client;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Pure helper: finds candidate bare item ids (modid:path) in plain text. No Minecraft dependency. */
public final class BareItemIds {
    private BareItemIds() {}

    // Namespace starts with a lowercase letter; path starts with [a-z0-9_] so "http://" and "10:30" never match.
    private static final Pattern ID = Pattern.compile(
            "(?<![A-Za-z0-9_./:\\-])([a-z][a-z0-9_.\\-]*):([a-z0-9_][a-z0-9_./\\-]*)");

    /** Returns {start, end} ranges of candidate ids; caller must still confirm against the registry. */
    public static List<int[]> find(String text) {
        List<int[]> out = new ArrayList<>();
        if (text == null || text.isEmpty()) return out;
        Matcher m = ID.matcher(text);
        while (m.find()) {
            int end = m.end();
            while (end > m.start() && ".-/".indexOf(text.charAt(end - 1)) >= 0) end--;
            if (end <= m.end(1) + 1) continue;
            if (end < text.length() && text.charAt(end) == ':') continue;
            out.add(new int[] {m.start(), end});
        }
        return out;
    }
}
