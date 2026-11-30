package minechatlm;

import com.google.gson.JsonObject;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import java.util.stream.IntStream;

public final class KbLookupTest {
    private static final String LITERAL = "T-17b literal fixture";

    public static void main(String[] args) throws Exception {
        check(KbLookup.registryId("item").equals("minecraft:item"), "short registry id");
        check(KbLookup.registryId("minecraft:enchantment").equals("minecraft:enchantment"), "dynamic registry id");
        check(KbLookup.registryId("custom:path/registry").equals("custom:path/registry"), "custom registry id");
        check(KbLookup.registryId(" #minecraft:logs ").equals(KbLookup.registryId("minecraft:logs")), "namespaced tag with #");
        check(KbLookup.registryId("#logs").equals(KbLookup.registryId("logs")), "short tag with #");
        check(KbLookup.registryId("bad:Registry") == null, "invalid registry id");
        var ids = IntStream.range(0, 301).mapToObj(i -> "example:value_" + i).toList();
        var tag = KbLookup.tagResult("minecraft:item", "example:tag", ids);
        check(tag.get("ok").getAsBoolean() && tag.get("registry").getAsString().equals("minecraft:item")
                && tag.get("tag").getAsString().equals("example:tag"), "tag identity");
        check(tag.getAsJsonArray("ids").size() == 300 && tag.get("truncated").getAsBoolean(), "tag cap");
        check(!KbLookup.tagResult("minecraft:item", "example:tag", List.of()).has("truncated"), "empty tag");

        Path jar = Files.createTempFile("mcl-lookup", ".jar");
        try {
            try (var out = new JarOutputStream(Files.newOutputStream(jar))) {
                entry(out, "assets/example/lang/zh_tw.json", """
                        {"fixture.all":"番茄種子"}
                        """.getBytes(java.nio.charset.StandardCharsets.UTF_8));
                entry(out, "assets/example/lang/zh_cn.json", """
                        {"fixture.all":"番茄种子","fixture.cn":"种子"}
                        """.getBytes(java.nio.charset.StandardCharsets.UTF_8));
                entry(out, "assets/example/lang/en_us.json", """
                        {"fixture.all":"Tomato Seeds","fixture.cn":"Seeds","fixture.en":"Seed Bag"}
                        """.getBytes(java.nio.charset.StandardCharsets.UTF_8));
                String path = KbLookupTest.class.getName().replace('.', '/') + ".class";
                try (var in = KbLookupTest.class.getResourceAsStream("/" + path)) {
                    entry(out, path, in.readAllBytes());
                }
            }
            var idx = new KnowledgeIndex();
            idx.indexJar(jar);
            idx.finish();
            checkLanguage(idx, "fixture.all", "zh_tw", "番茄種子");
            checkLanguage(idx, "fixture.cn", "zh_cn", "种子");
            checkLanguage(idx, "fixture.en", "en_us", "Seed Bag");
            var hits = KbLookup.language(idx.languages(), "SEED").getAsJsonArray("results");
            check(hits.size() == 3, "reverse lookup deduplicates across locales");
            var many = new java.util.LinkedHashMap<String, Map<String, String>>();
            ids.forEach(id -> many.put(id, Map.of("en_us", "Seed")));
            var capped = KbLookup.language(many, "seed");
            check(capped.getAsJsonArray("results").size() == 20, "reverse lookup cap");
            checkReference(jar, LITERAL);
            String target = JarOutputStream.class.getName();
            checkReference(jar, target);
            checkReference(jar, target.replace('.', '/'));
            check(KbLookup.references(() -> Map.of(jar, "example"), String.join(" ", "missing", "fixture"))
                    .getAsJsonArray("results").isEmpty(), "missing reference");
        } finally {
            Files.delete(jar);
        }
        System.out.println("KbLookupTest ok");
    }

    private static void checkLanguage(KnowledgeIndex idx, String key, String locale, String value) {
        JsonObject row = KbLookup.language(idx.languages(), key).getAsJsonArray("results").get(0).getAsJsonObject();
        check(row.get("key").getAsString().equals(key), "language key");
        check(row.get("effective_locale").getAsString().equals(locale), "language fallback");
        var values = row.getAsJsonObject("values");
        check(values.keySet().stream().toList().equals(List.of("zh_tw", "zh_cn", "en_us")), "language order");
        check(values.get(locale).getAsString().equals(value), "effective value");
        if (!locale.equals("zh_tw")) check(values.get("zh_tw").isJsonNull(), "missing locale");
    }

    private static void checkReference(Path jar, String query) throws Exception {
        var rows = KbLookup.references(() -> Map.of(jar, "example"), query).getAsJsonArray("results");
        check(rows.size() == 1, "reference hit for " + query);
        JsonObject hit = rows.get(0).getAsJsonObject();
        check(hit.get("modid").getAsString().equals("example")
                && hit.get("class").getAsString().equals(KbLookupTest.class.getName()), "reference identity");
    }

    private static void entry(JarOutputStream out, String path, byte[] bytes) throws Exception {
        out.putNextEntry(new JarEntry(path));
        out.write(bytes);
        out.closeEntry();
    }

    private static void check(boolean condition, String label) {
        if (!condition) throw new AssertionError(label);
    }
}
