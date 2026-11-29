package minechatlm;

import com.google.gson.JsonObject;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.regex.Pattern;

/** Web notes: one Markdown file per mod topic plus a rebuilt INDEX.md, read back through list_files/read_file. */
final class WebNotes {
    static final int MAX_POINTS_CHARS = 2000;
    private static final Pattern MODID = Pattern.compile("[a-z0-9_.-]+");
    private static final Pattern TOPIC = Pattern.compile("[a-z0-9_.\\u4e00-\\u9fff\\u3400-\\u4dbf\\uf900-\\ufaff-]+");
    private static final Object LOCK = new Object();

    record Entry(String modid, String topic, String date, String version, String url) {}

    private WebNotes() {}

    static JsonObject save(Path root, String modid, String topic, String url, String modVersion, List<String> points) {
        if (root == null) return err("config root is not initialized");
        String mid = clean(modid), top = clean(topic), link = cleanLine(url);
        if (!validModid(mid)) return err("invalid modid: " + modid);
        if (!validTopic(top)) return err("invalid topic: " + topic);
        if (link.isEmpty()) return err("url is required");
        List<String> items = normalizePoints(points);
        if (items.isEmpty()) return err("points are required");
        int totalChars = items.stream().mapToInt(String::length).sum();
        if (totalChars > MAX_POINTS_CHARS) return err("points length " + totalChars + " exceeds limit " + MAX_POINTS_CHARS);
        String ver = cleanLine(modVersion);
        if (ver.isEmpty()) ver = "unknown";
        String date = LocalDate.now(ZoneId.of("Asia/Taipei")).toString();
        Path webDir = root.toAbsolutePath().normalize().resolve("notes").resolve("web").normalize();
        Path modDir = webDir.resolve(mid).normalize();
        Path noteFile = modDir.resolve(top + ".md").normalize();
        if (!modDir.getParent().equals(webDir) || !noteFile.getParent().equals(modDir) || !noteFile.startsWith(webDir)) {
            return err("invalid note path");
        }
        StringBuilder body = new StringBuilder("# ").append(mid).append('/').append(top).append('\n')
                .append("- 網址：").append(link).append('\n')
                .append("- 日期：").append(date).append('\n')
                .append("- 模組版本：").append(ver).append("\n\n## 重點\n");
        for (String pt : items) body.append("- ").append(pt).append('\n');
        synchronized (LOCK) {
            try { writeAtomic(noteFile, body.toString()); rebuildIndex(webDir); }
            catch (IOException e) { return err(e.toString()); }
        }
        JsonObject out = new JsonObject();
        out.addProperty("ok", true);
        out.addProperty("path", "notes/web/" + mid + "/" + top + ".md");
        out.addProperty("index", "notes/web/INDEX.md");
        out.addProperty("date", date);
        out.addProperty("mod_version", ver);
        return out;
    }

    static void rebuildIndex(Path webDir) throws IOException {
        synchronized (LOCK) {
            Files.createDirectories(webDir);
            List<Entry> entries = new ArrayList<>();
            try (var modDirs = Files.list(webDir)) {
                for (Path modDir : modDirs.filter(Files::isDirectory).toList()) {
                    String mid = modDir.getFileName().toString();
                    if (!validModid(mid)) continue;
                    try (var files = Files.list(modDir)) {
                        for (Path f : files.filter(Files::isRegularFile).toList()) {
                            String name = f.getFileName().toString();
                            if (!name.endsWith(".md") || name.endsWith(".tmp")) continue;
                            String top = name.substring(0, name.length() - 3);
                            if (validTopic(top)) entries.add(parseHeader(mid, top, f));
                        }
                    }
                }
            }
            entries.sort(Comparator.comparing(Entry::modid).thenComparing(Entry::topic));
            StringBuilder idx = new StringBuilder("# Web Notes Index\n");
            for (Entry e : entries) {
                idx.append("- ").append(e.modid()).append('/').append(e.topic()).append(" | ").append(e.date())
                        .append(" | ").append(e.version()).append(" | ").append(e.url()).append('\n');
            }
            writeAtomic(webDir.resolve("INDEX.md"), idx.toString());
        }
    }

    private static Entry parseHeader(String modid, String topic, Path file) throws IOException {
        String url = "", date = "", ver = "unknown";
        for (String line : Files.readAllLines(file, StandardCharsets.UTF_8)) {
            if (line.startsWith("## ")) break;
            if (line.startsWith("- 網址：")) url = cleanLine(line.substring("- 網址：".length()));
            else if (line.startsWith("- 日期：")) date = cleanLine(line.substring("- 日期：".length()));
            else if (line.startsWith("- 模組版本：")) ver = cleanLine(line.substring("- 模組版本：".length()));
        }
        return new Entry(modid, topic, date, ver.isEmpty() ? "unknown" : ver, url);
    }

    private static void writeAtomic(Path target, String content) throws IOException {
        Files.createDirectories(target.getParent());
        Path tmp = Files.createTempFile(target.getParent(), target.getFileName().toString() + ".", ".tmp");
        try {
            Files.writeString(tmp, content, StandardCharsets.UTF_8);
            try { Files.move(tmp, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING); }
            catch (IOException e) { Files.move(tmp, target, StandardCopyOption.ATOMIC_MOVE); }
        } finally { Files.deleteIfExists(tmp); }
    }

    static boolean validModid(String s) { return s != null && !s.isEmpty() && !s.equals(".") && !s.contains("..") && MODID.matcher(s).matches(); }
    static boolean validTopic(String s) { return s != null && !s.isEmpty() && !s.equals(".") && !s.contains("..") && TOPIC.matcher(s).matches(); }

    private static List<String> normalizePoints(List<String> points) {
        List<String> out = new ArrayList<>();
        if (points == null) return out;
        for (String p : points) if (p != null) for (String line : p.split("\r?\n")) {
            String t = line.strip();
            if (t.startsWith("- ") || t.startsWith("* ")) t = t.substring(2).strip();
            if (!t.isEmpty()) out.add(t);
        }
        return out;
    }

    private static String clean(String s) { return s == null ? "" : s.strip(); }
    private static String cleanLine(String s) { return s == null ? "" : s.replace('\r', ' ').replace('\n', ' ').replace('|', '｜').strip(); }

    private static JsonObject err(String msg) {
        JsonObject o = new JsonObject();
        o.addProperty("ok", false);
        o.addProperty("error", msg);
        return o;
    }
}
