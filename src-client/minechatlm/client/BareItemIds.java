package minechatlm.client;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/** Finds candidate item IDs in inline text. The renderer handles fenced blocks. */
final class BareItemIds {
    private static final Pattern INLINE = Pattern.compile(
            "(?<!`)(`+)(?!`).*?(?<!`)\\1(?!`)"
            + "|(?i:(?<![a-z0-9_.+-])(?:[a-z][a-z0-9+.-]*://|www\\."
            + "|(?:[a-z0-9-]+\\.)+[a-z]{2,}(?::[0-9]+)?(?=[/?#])))[^\\s<>`，。；！？、（）「」]+"
            + "|(?<![A-Za-z0-9_./:-])(?<id>[a-z0-9_.-]+:[a-z0-9_./-]+)(?![A-Za-z0-9_./:-])");
    private static final Pattern TIME = Pattern.compile("[0-9]+:[0-9]+");

    record Match(int start, int end, int endWithoutPeriods) {}

    static List<Match> find(String text) {
        List<Match> ids = new ArrayList<>();
        var matcher = INLINE.matcher(text);
        while (matcher.find()) {
            String id = matcher.group("id");
            if (id == null) continue;
            int trimmed = id.length();
            while (id.charAt(trimmed - 1) == '.') trimmed--;
            if (id.charAt(trimmed - 1) == ':') trimmed = id.length();
            if (!TIME.matcher(id.substring(0, trimmed)).matches()) {
                ids.add(new Match(matcher.start(), matcher.end(), matcher.start() + trimmed));
            }
        }
        return ids;
    }
}
