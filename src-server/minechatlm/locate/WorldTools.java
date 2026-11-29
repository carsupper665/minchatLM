package minechatlm.locate;

import java.util.*;
import minechatlm.text.ZhConv;

public final class WorldTools {
    public record YSpec(String mode, int y) {}
    private WorldTools() {}
    public static YSpec parseY(String raw) {
        String s = raw == null ? "" : raw.trim().toLowerCase(Locale.ROOT);
        return switch (s) {
            case "", "surface", "地表" -> new YSpec("surface", 64);
            case "underground", "地下" -> new YSpec("underground", 0);
            case "bottom", "底部" -> new YSpec("bottom", -51);
            default -> {
                try { yield new YSpec("exact", (int) Math.floor(Double.parseDouble(s))); }
                catch (NumberFormatException e) { yield new YSpec("surface", 64); }
            }
        };
    }
    /** Vanilla WorldgenRandom.seedSlimeChunk(cx, cz, seed, 987234911L).nextInt(10) == 0. */
    public static boolean isSlimeChunk(long seed, int cx, int cz) {
        long s = seed + (long) (cx * cx * 4987142) + (long) (cx * 5947611)
                + (long) (cz * cz) * 4392871L + (long) (cz * 389711) ^ 987234911L;
        long r = (s ^ 25214903917L) & 281474976710655L;
        for (int bits, val; ; ) {
            r = (r * 25214903917L + 11L) & 281474976710655L;
            if ((bits = (int) (r >>> 17)) - (val = bits % 10) + 9 >= 0) return val == 0;
        }
    }
    public static String norm(String s) {
        if (s == null) return "";
        StringBuilder sb = new StringBuilder();
        for (char ch : s.toLowerCase(Locale.ROOT).toCharArray()) if (" _-'#的・·　".indexOf(ch) < 0) sb.append(ch);
        return ZhConv.fold(sb.toString());
    }
    public static String biomeName(String id, Map<String, Map<String, String>> langs) {
        int c = id.indexOf(':');
        String ns = c > 0 ? id.substring(0, c) : "minecraft", path = c > 0 ? id.substring(c + 1) : id;
        Map<String, String> m = langs == null ? null : langs.get("biome." + ns + "." + path.replace('/', '.'));
        if (m != null) for (String loc : List.of("zh_tw", "zh_cn", "en_us")) if (m.get(loc) != null && !m.get(loc).isBlank()) return m.get(loc);
        return path;
    }
    public static List<String> resolveBiome(String query, Collection<String> allIds, Map<String, ? extends Collection<String>> tags,
                                            Map<String, Map<String, String>> langs) {
        String raw = query == null ? "" : query.trim();
        if (raw.isEmpty()) return List.of();
        if (raw.startsWith("#")) {
            String t = raw.substring(1).toLowerCase(Locale.ROOT);
            Collection<String> m = tags == null ? null : tags.get(t.contains(":") ? t : "minecraft:" + t);
            return m == null ? List.of() : List.copyOf(m);
        }
        String low = raw.toLowerCase(Locale.ROOT), full = low.contains(":") ? low : "minecraft:" + low;
        if (allIds.contains(full)) return List.of(full);
        String q = norm(raw);
        if (q.isEmpty()) return List.of();
        List<String> exact = new ArrayList<>(), sub = new ArrayList<>(), subseq = new ArrayList<>();
        for (String id : allIds) {
            int c = id.indexOf(':');
            String ns = c > 0 ? id.substring(0, c) : "minecraft", path = c > 0 ? id.substring(c + 1) : id;
            List<String> names = new ArrayList<>(List.of(norm(path)));
            Map<String, String> m = langs == null ? null : langs.get("biome." + ns + "." + path.replace('/', '.'));
            if (m != null) for (String v : m.values()) if (v != null && !v.isBlank()) names.add(norm(v));
            boolean ex = false, sb = false, sq = false;
            for (String n : names) if (!n.isEmpty()) {
                if (n.equals(q)) { ex = true; break; }
                if (n.contains(q) || (q.length() >= 2 && n.length() >= 2 && q.contains(n))) sb = true;
                else if (q.length() >= 2 && isSubseq(q, n)) sq = true;
            }
            if (ex) exact.add(id); else if (sb) sub.add(id); else if (sq) subseq.add(id);
        }
        return !exact.isEmpty() ? exact : !sub.isEmpty() ? sub : subseq;
    }
    private static boolean isSubseq(String q, String target) {
        int i = 0;
        for (int j = 0; j < target.length() && i < q.length(); j++) if (q.charAt(i) == target.charAt(j)) i++;
        return i == q.length();
    }
}
