package minechatlm;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/** Archive queries and text pagination independent of the game runtime. */
final class KbFileTools {
    private static final int FILE_LIMIT = 200;

    /** {@code prefix} is prepended to resource paths, e.g. {@code notes/} for the web notes folder. */
    record Source(Path path, String modid, String prefix) {
        Source(Path path, String modid) { this(path, modid, ""); }

        JsonObject describe() {
            JsonObject row = new JsonObject();
            row.addProperty("modid", modid);
            row.addProperty("jar", java.util.Objects.toString(path.getFileName(), null));
            return row;
        }
    }

    private KbFileTools() {}

    static JsonObject listFiles(List<Source> sources, String glob, String contains) throws IOException {
        Pattern pattern = glob(glob);
        JsonArray files = new JsonArray();
        int[] total = {0};
        for (Source source : sources) {
            KbResources.at(source.path()).forEach((name, open) -> {
                String path = source.prefix() + name;
                if (!pattern.matcher(path).matches()) return;
                if (!contains.isEmpty() && (!isText(path) || !KbResources.readText(open).contains(contains))) return;
                total[0]++;
                if (files.size() < FILE_LIMIT) {
                    JsonObject row = source.describe();
                    row.addProperty("path", path);
                    files.add(row);
                }
            });
        }
        JsonObject out = new JsonObject();
        out.addProperty("ok", true);
        out.add("files", files);
        out.addProperty("total", total[0]);
        out.addProperty("truncated", total[0] > FILE_LIMIT);
        return out;
    }

    static JsonObject readFile(List<Source> sources, String path, int offset, int cap, KbResources.Opener live)
            throws IOException {
        JsonObject out = new JsonObject();
        if (!isText(path)) {
            out.addProperty("ok", false);
            out.addProperty("error", "expected a .json, .mcmeta, .txt, .lang or .md resource path");
            return out;
        }
        JsonArray matches = new JsonArray();
        String[] text = {live == null ? null : KbResources.readText(live)};
        for (Source source : sources) {
            KbResources.at(source.path()).forEach((name, open) -> {
                if (!path.equals(source.prefix() + name)) return;
                matches.add(source.describe());
                if (text[0] == null) text[0] = KbResources.readText(open);
            });
        }
        out.addProperty("ok", text[0] != null);
        if (text[0] == null) {
            out.addProperty("error", "resource not found: " + path);
            return out;
        }
        out.addProperty("path", path);
        out.add("sources", matches);
        Page page = page(text[0], offset, cap);
        out.addProperty("text", page.text());
        if (page.next() >= 0) out.addProperty("next_offset", page.next());
        return out;
    }

    private static boolean isText(String path) {
        String lower = path.toLowerCase(Locale.ROOT);
        return lower.endsWith(".json") || lower.endsWith(".mcmeta") || lower.endsWith(".txt")
                || lower.endsWith(".lang") || lower.endsWith(".md");
    }

    private static Pattern glob(String glob) {
        StringBuilder regex = new StringBuilder();
        int start = 0;
        for (int star = glob.indexOf('*'); star >= 0; star = glob.indexOf('*', start)) {
            regex.append(Pattern.quote(glob.substring(start, star)));
            boolean recursive = star + 1 < glob.length() && glob.charAt(star + 1) == '*';
            regex.append(recursive ? ".*" : "[^/]*");
            start = star + (recursive ? 2 : 1);
        }
        return Pattern.compile(regex.append(Pattern.quote(glob.substring(start))).toString(), Pattern.DOTALL);
    }

    /** One page of text by code points; {@code next} is -1 when the page reaches the end. */
    record Page(String text, int next) {}

    static Page page(String text, int offset, int cap) {
        int length = text.codePointCount(0, text.length());
        int start = Math.clamp(offset, 0, length);
        int index = text.offsetByCodePoints(0, start);
        int low = 0;
        int high = Math.min(length - start, cap * 4);
        while (low < high) {
            int mid = low + (high - low + 1) / 2;
            String candidate = text.substring(index, text.offsetByCodePoints(index, mid));
            if (Tokens.estimate(new JsonPrimitive(candidate).toString()) <= cap) low = mid;
            else high = mid - 1;
        }
        return new Page(text.substring(index, text.offsetByCodePoints(index, low)), start + low < length ? start + low : -1);
    }
}
