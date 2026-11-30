package minechatlm;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import java.io.IOException;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Supplier;

final class KbLookup {
    static final List<String> LANGUAGES = List.of("zh_tw", "zh_cn", "en_us");
    private static final int REFERENCE_LIMIT = 50;

    private KbLookup() {}

    static String stripTagMarker(String name) {
        String id = name.strip();
        return id.startsWith("#") ? id.substring(1) : id;
    }

    static String registryId(String name) {
        String id = stripTagMarker(name);
        if (!id.contains(":")) id = "minecraft:" + id;
        return id.matches("[a-z0-9_.-]+:[a-z0-9_./-]+") ? id : null;
    }

    static JsonObject tagResult(String registry, String tag, Iterable<String> values) {
        JsonObject out = result("ids");
        out.addProperty("registry", registry);
        out.addProperty("tag", tag);
        var ids = out.getAsJsonArray("ids");
        for (String id : values) {
            if (ids.size() == 300) {
                out.addProperty("truncated", true);
                break;
            }
            ids.add(id);
        }
        return out;
    }

    static JsonObject language(Map<String, Map<String, String>> languages, String query) {
        var out = result("results");
        var rows = out.getAsJsonArray("results");
        if (languages.containsKey(query)) {
            rows.add(translation(query, languages.get(query)));
            return out;
        }
        String needle = query.toLowerCase(Locale.ROOT);
        languages.entrySet().stream()
                .filter(e -> e.getValue().values().stream().anyMatch(value -> value.toLowerCase(Locale.ROOT).contains(needle)))
                .limit(20).forEach(e -> rows.add(translation(e.getKey(), e.getValue())));
        return out;
    }

    private static JsonObject translation(String key, Map<String, String> translations) {
        var row = new JsonObject();
        row.addProperty("key", key);
        var values = new JsonObject();
        for (String locale : LANGUAGES) {
            String value = translations.get(locale);
            values.addProperty(locale, value);
            if (value != null && !row.has("effective_locale")) row.addProperty("effective_locale", locale);
        }
        row.add("values", values);
        return row;
    }

    static JsonObject references(Supplier<Map<Path, String>> jars, String query) {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        var matches = new CopyOnWriteArrayList<JsonObject>();
        var scan = new FutureTask<Void>(() -> { scanReferences(jars.get(), query, matches); return null; });
        Thread.startVirtualThread(scan);
        var out = result("results");
        try {
            scan.get(deadline - System.nanoTime(), TimeUnit.NANOSECONDS);
        } catch (TimeoutException | InterruptedException e) {
            if (e instanceof InterruptedException) Thread.currentThread().interrupt();
            out.addProperty("truncated", true);
        } catch (ExecutionException e) {
            throw new IllegalStateException(e.getCause());
        } finally {
            scan.cancel(true);
        }
        var rows = out.getAsJsonArray("results");
        matches.stream().limit(REFERENCE_LIMIT).forEach(rows::add);
        if (matches.size() > REFERENCE_LIMIT) out.addProperty("truncated", true);
        return out;
    }

    private static void scanReferences(Map<Path, String> jars, String query, List<JsonObject> matches) {
        for (var jar : jars.entrySet()) {
            Path source = jar.getKey();
            try (var zip = Files.isDirectory(source) ? null : FileSystems.newFileSystem(source)) {
                Path root = zip == null ? source : zip.getPath("/");
                try (var entries = Files.walk(root)) {
                    for (var it = entries.iterator(); it.hasNext(); ) {
                        if (Thread.currentThread().isInterrupted()) return;
                        Path entry = it.next();
                        String name = ModCodeFacts.modClassName(root.relativize(entry).toString());
                        if (name == null) continue;
                        try {
                            if (!ModCodeFacts.matchesReference(Files.readAllBytes(entry), name, query)) continue;
                        } catch (IOException | IllegalArgumentException e) { continue; }
                        var row = new JsonObject();
                        row.addProperty("class", name);
                        row.addProperty("modid", jar.getValue());
                        matches.add(row);
                        if (matches.size() > REFERENCE_LIMIT) return;
                    }
                }
            } catch (IOException ignored) {}
        }
    }

    private static JsonObject result(String field) {
        var out = new JsonObject();
        out.addProperty("ok", true);
        out.add(field, new JsonArray());
        return out;
    }
}
