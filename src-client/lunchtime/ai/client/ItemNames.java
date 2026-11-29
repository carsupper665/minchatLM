package lunchtime.ai.client;

import lunchtime.ai.text.ZhConv;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.function.Function;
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

    private static final Pattern LEADING_PLEASE = Pattern.compile("(?i)^(?:please|pls|幫我|請問)\\s*");
    private static final Pattern PLURAL_IES = Pattern.compile("(?<=[a-z])ies\\b");
    private static final Pattern PLURAL_S = Pattern.compile("(?<=[a-z]{2})s\\b");
    private static final Pattern SPACES = Pattern.compile("\\s+");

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
            String next = SPACES.matcher(HOW_TO.matcher(s).replaceAll(" ")).replaceAll(" ").trim();
            if (next.equals(s)) break;
            s = next;
        }
        s = LEADING_PLEASE.matcher(s).replaceFirst("").trim();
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
        StringBuilder out = new StringBuilder(s.length());
        boolean space = false;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (Character.isWhitespace(c) || "\u00a0_-[]【】()（）:：·•".indexOf(c) >= 0) {
                space = out.length() > 0;
                continue;
            }
            if (space) out.append(' ');
            out.append(c >= 'A' && c <= 'Z' ? (char) (c + ('a' - 'A')) : c);
            space = false;
        }
        return out.toString();
    }

    /** Normalize + traditional-fold + English plural trim, for comparison. */
    public static String fold(String s) {
        String t = ZhConv.fold(normalize(s));
        // Both English plural endings contain an ASCII lowercase s.
        if (t.indexOf('s') >= 0) {
            t = PLURAL_IES.matcher(t).replaceAll("y");
            t = PLURAL_S.matcher(t).replaceAll("");
        }
        return t.contains("  ") ? normalize(t) : t;
    }

    private static boolean hasAsciiLower(String s) {
        for (int i = 0; i < s.length(); i++) {
            if (s.charAt(i) >= 'a' && s.charAt(i) <= 'z') return true;
        }
        return false;
    }

    private record Prepared(String folded, String[] tokens, boolean hasAsciiLower, int[] cjkChars,
                            int[] cjkCounts, int cjkTotal, long latinChars, long otherChars) {}
    private static final int[] NO_CJK = new int[0];

    private static Prepared prepare(String raw) {
        return prepareFolded(fold(raw));
    }

    private static Prepared prepareFolded(String folded) {
        int[] chars = NO_CJK;
        int[] counts = null;
        int count = 0, total = 0;
        long latin = 0, other = 0;
        for (int i = 0; i < folded.length(); i++) {
            char c = folded.charAt(i);
            if (c <= 255) latin |= 1L << c;
            else other |= 1L << c;
            int cp = folded.codePointAt(i);
            if (!isCjk(cp)) continue;
            total++;
            int existing = indexOf(chars, count, cp);
            if (existing >= 0) {
                if (counts == null) {
                    counts = new int[chars.length];
                    Arrays.fill(counts, 0, count, 1);
                }
                counts[existing]++;
                continue;
            }
            if (count == chars.length) {
                chars = Arrays.copyOf(chars, Math.max(4, count * 2));
                if (counts != null) counts = Arrays.copyOf(counts, chars.length);
            }
            chars[count] = cp;
            if (counts != null) counts[count] = 1;
            count++;
        }
        return new Prepared(folded, folded.split(" "), hasAsciiLower(folded),
                count == chars.length ? chars : Arrays.copyOf(chars, count),
                counts, total, latin, other);
    }

    private static int indexOf(int[] chars, int count, int cp) {
        for (int i = 0; i < count; i++) if (chars[i] == cp) return i;
        return -1;
    }

    /**
     * Best score of {@code query} against any alias in {@code names}.
     * Higher is better. 100+ is exact.
     */
    public static int score(String query, Collection<String> names) {
        if (query == null || query.isBlank() || names == null || names.isEmpty()) return 0;
        Prepared q = prepare(query);
        if (q.folded.isEmpty()) return 0;
        int best = 0;
        for (String raw : names) {
            if (raw == null || raw.isBlank()) continue;
            int s = scoreOne(q, prepare(raw));
            if (s > best) best = s;
        }
        return best;
    }

    static int scoreOne(String qFold, String nFold, String rawName) {
        return scoreOne(prepareFolded(qFold), prepareFolded(nFold));
    }

    private static int scoreOne(Prepared q, Prepared n) {
        String qFold = q.folded;
        String nFold = n.folded;
        // A match needs at least one shared character. Mask collisions only cause extra comparisons.
        if (((q.latinChars & n.latinChars) | (q.otherChars & n.otherChars)) == 0) return 0;
        if (qFold.equals(nFold)) return 100 + Math.max(0, 40 - qFold.length());
        if (nFold.startsWith(qFold) || qFold.startsWith(nFold)) {
            int base = 80 + overlapLen(qFold, nFold);
            // penalise a much longer name a little
            return base - Math.max(0, nFold.length() - qFold.length()) / 8;
        }
        if (nFold.contains(qFold) && qFold.length() >= 2) {
            return 60 + overlapLen(qFold, nFold) - Math.max(0, nFold.length() - qFold.length()) / 6;
        }
        if (qFold.contains(nFold) && nFold.length() >= 2) {
            return 55 + nFold.length();
        }
        // English token coverage
        int tok = tokenCoverage(q, n);
        if (tok > 0) return tok;
        // CJK character coverage
        int cjk = charCoverage(q, n);
        if (cjk > 0) return cjk;
        return 0;
    }

    private static int overlapLen(String a, String b) {
        return Math.min(a.length(), b.length());
    }

    private static int tokenCoverage(Prepared q, Prepared n) {
        String[] qt = q.tokens;
        String[] nt = n.tokens;
        if (qt.length < 2 && !q.hasAsciiLower) return 0;
        int qWords = 0, hit = 0;
        for (String t : qt) {
            if (t.length() < 2) continue;
            switch (t) {
                case "of", "the", "and", "an", "with", "in" -> { continue; }
            }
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
    private static int charCoverage(Prepared q, Prepared n) {
        int qCount = q.cjkTotal, nCount = n.cjkChars.length;
        if (qCount < 2 || nCount == 0) return 0;
        int hit = 0;
        for (int i = 0; i < q.cjkChars.length; i++) {
            if (indexOf(n.cjkChars, nCount, q.cjkChars[i]) >= 0) {
                hit += q.cjkCounts == null ? 1 : q.cjkCounts[i];
            }
        }
        if (hit == qCount) return 80 + hit * 2 - Math.max(0, nCount - qCount) * 3;
        if (hit >= 2 && hit * 3 >= qCount * 2) return 45 + hit * 4 - Math.max(0, nCount - hit);
        return 0;
    }

    public static final class Index<T> {
        public static final class Entry<T> {
            public final T value;
            public final String id;
            private final Prepared[] aliases;

            public Entry(T value, String id, Collection<String> rawAliases) {
                this.value = value;
                this.id = id;
                var folded = new LinkedHashSet<String>();
                for (String raw : rawAliases) {
                    String alias = fold(raw);
                    if (!alias.isEmpty()) folded.add(alias);
                }
                var prepared = new ArrayList<Prepared>(folded.size());
                for (String alias : folded) prepared.add(prepareFolded(alias));
                aliases = prepared.toArray(Prepared[]::new);
            }
        }

        public static final class Hit<T> {
            public final Entry<T> entry;
            public final int score;

            private Hit(Entry<T> entry, int score) {
                this.entry = entry;
                this.score = score;
            }
        }

        private final List<Entry<T>> entries;

        public Index(Collection<Entry<T>> entries) {
            this.entries = List.copyOf(entries);
        }

        public Hit<T> bestName(String query) {
            Prepared q = prepare(query);
            if (q.folded.isEmpty()) return null;
            Entry<T> best = null;
            int bestScore = 0;
            for (Entry<T> entry : entries) {
                for (Prepared alias : entry.aliases) {
                    int score = scoreOne(q, alias);
                    if (score > bestScore) {
                        best = entry;
                        bestScore = score;
                    }
                }
            }
            return best == null ? null : new Hit<>(best, bestScore);
        }

        public T resolve(String question, String extra, Function<String, T> byTagId) {
            String stripped = stripHowTo(question);
            Hit<T> named = bestName(stripped);
            if (named == null || named.score < 40) {
                String norm = normalize(question);
                if (!norm.equals(stripped)) {
                    Hit<T> raw = bestName(norm);
                    if (raw != null && (named == null || raw.score > named.score)) named = raw;
                }
            }
            if (named != null && named.score >= STRONG) return named.entry.value;
            String tag = firstItemTag(question);
            T tagged = tag == null ? null : byTagId.apply(tag);
            if (tagged != null) return tagged;
            if (named != null && named.score >= 40) return named.entry.value;
            tag = firstItemTag(extra);
            return tag == null ? null : byTagId.apply(tag);
        }
    }

    public static final class AutoOpenTracker {
        private int requestId, checkedIndexGen, scannedExtraLen;
        private String question;

        public void start(int requestId, String question, int checkedIndexGen) {
            this.requestId = requestId;
            this.question = question;
            this.checkedIndexGen = checkedIndexGen;
            this.scannedExtraLen = 0;
        }

        public void clear() { start(0, null, -1); }
        public boolean isActive() { return requestId > 0; }
        public int requestId() { return requestId; }
        public String question() { return question; }

        public boolean needsQuestionLookup(int currentIndexGen) {
            return isActive() && currentIndexGen > 0 && checkedIndexGen != currentIndexGen;
        }

        public void markQuestionChecked(int currentIndexGen) { checkedIndexGen = currentIndexGen; }

        public String nextExtraTag(String extra) {
            if (!isActive() || extra == null || extra.isEmpty()) {
                if (extra != null && extra.isEmpty()) scannedExtraLen = 0;
                return null;
            }
            if (extra.length() < scannedExtraLen) scannedExtraLen = 0;
            if (extra.length() == scannedExtraLen) return null;
            int previousLen = scannedExtraLen;
            Matcher matcher = ITEM_TAG.matcher(extra);
            matcher.region(Math.max(0, previousLen - 64), extra.length());
            scannedExtraLen = extra.length();
            while (matcher.find()) {
                if (matcher.end() > previousLen) return matcher.group(1);
            }
            return null;
        }
    }

    public static boolean isCjk(int cp) {
        return lunchtime.ai.text.ZhConv.isCjkIdeograph(cp);
    }

    public static Pattern howToPattern() { return HOW_TO; }
}
