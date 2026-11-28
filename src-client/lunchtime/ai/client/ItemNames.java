package lunchtime.ai.client;

import lunchtime.ai.text.ZhConv;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * How-to phrase stripping and multilingual name scoring, unit-testable
 * without Minecraft. {@link ItemQuery} feeds it live registry / lang names.
 */
public final class ItemNames {
    /**
     * How-to / recipe phrases, matched anywhere (not only at ^). Trailing
     * 「怎麼做」「怎麼合成」「怎麼拿」 etc. must be stripped.
     */
    private static final Pattern HOW_TO = Pattern.compile(
            "(?i)(?:please\\s+|pls\\s+|幫我|請問)?"
                    + "(?:"
                    + "how\\s*(?:do\\s+i|to)?\\s*(?:make|craft|cook|smelt|brew|forge|get|obtain)"
                    + "|how\\s*(?:can|could)\\s+i\\s*(?:make|craft|cook|get)"
                    + "|recipe\\s+for"
                    + "|crafts?\\s+of"
                    + "|crafting(?:\\s+recipe)?"
                    + "|怎麼(?:做(?:出|來|成)?|合成|製作|煮|燒|煉|拿|獲得|弄)"
                    + "|如何(?:做(?:出|來|成)?|合成|製作|拿|獲得|弄)"
                    + "|怎样(?:做(?:出|来|成)?|合成|制作|拿|获得)"
                    + "|怎么(?:做(?:出|来|成)?|合成|制作|拿|获得|弄)"
                    + "|的?(?:做法|合成|配方|作法|制作方法|製作方法)"
                    + "|合成一下"
                    + ")"
                    + "\\s*[:：]?\\s*");

    private static final Pattern ARTICLE = Pattern.compile("(?i)^(a|an|the|這個|那個|这个|那个)\\s+");
    private static final Pattern TAIL_PUNCT = Pattern.compile("[?？!！。．.、,，]+$");
    private static final Pattern ITEM_TAG = Pattern.compile("\\[item:([a-z0-9_./:-]+)]", Pattern.CASE_INSENSITIVE);

    /** Score at or above this is a "strong" name match and beats answer-text tags. */
    public static final int STRONG = 70;

    private ItemNames() {}

    public static boolean isHowTo(String question) {
        if (question == null || question.isBlank()) return false;
        String q = question.trim();
        if (HOW_TO.matcher(q).find()) return true;
        String n = q.toLowerCase(Locale.ROOT);
        return n.contains("how to make") || n.contains("how to craft") || n.contains("how do i make")
                || n.contains("recipe for") || n.contains("怎麼合成") || n.contains("怎麼做")
                || n.contains("怎么做") || n.contains("怎么合成")
                || n.contains("如何製作") || n.contains("如何合成") || n.contains("如何做")
                || n.contains("的配方") || n.contains("的做法") || n.contains("怎麼煮")
                || n.contains("怎麼燒") || n.contains("怎麼拿") || n.contains("怎麼獲得");
    }

    public static String stripHowTo(String question) {
        if (question == null) return "";
        String s = question.trim();
        // Repeat so stacked phrases (「請問怎麼做X的配方」) all go.
        for (int n = 0; n < 6; n++) {
            String next = HOW_TO.matcher(s).replaceAll(" ").replaceAll("\\s+", " ").trim();
            if (next.equals(s)) break;
            s = next;
        }
        s = s.replaceFirst("^(?i)(?:please|pls|幫我|請問)\s*", "").trim();
        Matcher art = ARTICLE.matcher(s);
        if (art.find()) s = s.substring(art.end()).trim();
        s = TAIL_PUNCT.matcher(s).replaceAll("").trim();
        return s;
    }

    public static String firstItemTag(String text) {
        if (text == null || text.isEmpty()) return null;
        Matcher m = ITEM_TAG.matcher(text);
        return m.find() ? m.group(1) : null;
    }

    public static String normalize(String s) {
        if (s == null) return "";
        String t = s.toLowerCase(Locale.ROOT).replace('\u00a0', ' ').trim();
        t = t.replaceAll("[\\[\\]【】()（）:：·•]+", " ");
        t = t.replace('_', ' ');
        t = t.replace("-", " ");
        t = t.replaceAll("\\s+", " ").trim();
        return t;
    }

    /** Normalize + traditional-fold + English plural trim, for comparison. */
    public static String fold(String s) {
        String t = ZhConv.fold(normalize(s));
        // lightweight English plural: cakes -> cake, tomatoes -> tomato (not ss/us)
        t = t.replaceAll("(?<=[a-z])ies\\b", "y");
        t = t.replaceAll("(?<=[a-z]{2})s\\b", "");
        return t.replaceAll("\\s+", " ").trim();
    }

    /**
     * Best score of {@code query} against any alias in {@code names}.
     * Higher is better. 100+ is exact.
     */
    public static int score(String query, Collection<String> names) {
        if (query == null || query.isBlank() || names == null || names.isEmpty()) return 0;
        String q = fold(query);
        if (q.isEmpty()) return 0;
        int best = 0;
        for (String raw : names) {
            if (raw == null || raw.isBlank()) continue;
            int s = scoreOne(q, fold(raw), raw);
            if (s > best) best = s;
        }
        return best;
    }

    static int scoreOne(String qFold, String nFold, String rawName) {
        if (qFold.isEmpty() || nFold.isEmpty()) return 0;
        if (qFold.equals(nFold)) return 100 + Math.max(0, 40 - qFold.length());
        String qSp = qFold;
        String nSp = nFold;
        if (nSp.startsWith(qSp) || qSp.startsWith(nSp)) {
            int base = 80 + overlapLen(qSp, nSp);
            // penalise a much longer name a little
            return base - Math.max(0, nSp.length() - qSp.length()) / 8;
        }
        if (nSp.contains(qSp) && qSp.length() >= 2) {
            return 60 + overlapLen(qSp, nSp) - Math.max(0, nSp.length() - qSp.length()) / 6;
        }
        if (qSp.contains(nSp) && nSp.length() >= 2) {
            return 55 + nSp.length();
        }
        // English token coverage
        int tok = tokenCoverage(qSp, nSp);
        if (tok > 0) return tok;
        // CJK character coverage
        int cjk = charCoverage(qSp, nSp);
        if (cjk > 0) return cjk;
        return 0;
    }

    private static int overlapLen(String a, String b) {
        return Math.min(a.length(), b.length());
    }

    private static int tokenCoverage(String q, String n) {
        String[] qt = q.split(" ");
        String[] nt = n.split(" ");
        if (qt.length < 2 && !q.matches(".*[a-z].*")) return 0;
        int qWords = 0, hit = 0;
        for (String t : qt) {
            if (t.length() < 2) continue;
            if (t.matches("^(of|the|and|a|an|with|in)$")) continue;
            qWords++;
            boolean ok = false;
            for (String u : nt) {
                if (u.equals(t) || u.contains(t) || t.contains(u) && u.length() >= 3) { ok = true; break; }
            }
            if (ok) hit++;
        }
        if (qWords == 0 || hit == 0) return 0;
        if (hit == qWords) return 75 + hit;
        if (hit * 2 >= qWords && hit >= 2) return 50 + hit * 4;
        return 0;
    }

    /** All query CJK chars present in the name → strong-ish; 盘/盤 style already folded. */
    private static int charCoverage(String q, String n) {
        List<Integer> qChars = new ArrayList<>();
        q.codePoints().forEach(cp -> {
            if (isCjk(cp)) qChars.add(cp);
        });
        if (qChars.size() < 2) return 0;
        Set<Integer> nSet = new LinkedHashSet<>();
        n.codePoints().forEach(cp -> { if (isCjk(cp)) nSet.add(cp); });
        if (nSet.isEmpty()) return 0;
        int hit = 0;
        for (int cp : qChars) if (nSet.contains(cp)) hit++;
        if (hit == 0) return 0;
        if (hit == qChars.size()) {
            // every query char is in the name. Prefer names that are not huge.
            int extra = Math.max(0, nSet.size() - qChars.size());
            return 80 + hit * 2 - extra * 3;
        }
        if (hit * 3 >= qChars.size() * 2 && hit >= 2) {
            // ≥ 2/3 of query chars
            return 45 + hit * 4 - Math.max(0, nSet.size() - hit);
        }
        return 0;
    }

    public static boolean isCjk(int cp) {
        return (cp >= 0x3400 && cp <= 0x9FFF) || (cp >= 0xF900 && cp <= 0xFAFF)
                || (cp >= 0x20000 && cp <= 0x2FA1F);
    }

    public static Pattern howToPattern() { return HOW_TO; }
}
