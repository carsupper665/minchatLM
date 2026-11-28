package lunchtime.ai;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;
import java.util.function.Function;
import net.neoforged.fml.loading.FMLPaths;

/**
 * Pack knowledge base facade. Extraction lives in {@link KnowledgeIndex}.
 * Re-extracts when the mods folder fingerprint changes; never overwrites existing FAQ files.
 */
public final class KnowledgeBase {
    public static final class ItemInfo {
        // Kept as a compile-compatible name for older call sites if any; prefer KnowledgeIndex.ItemInfo.
    }

    private static volatile KnowledgeIndex INDEX = new KnowledgeIndex();
    private static final AtomicBoolean READY = new AtomicBoolean(false);
    private static volatile String status = "尚未建立";
    /** One extract at a time so a local-brain rebuild cannot overwrite a server rebuild. */
    private static final Object EXTRACT_LOCK = new Object();

    private KnowledgeBase() {}

    public static boolean isReady() { return READY.get(); }
    public static String status() { return status; }
    public static KnowledgeIndex index() { return INDEX; }

    public static void ensureExtracted() {
        ensureExtracted(null);
    }

    /**
     * @param augment optional hook run on the freshly built index before it is published
     *                (client local mode merges the server-synced recipes here); returns a note for the status line.
     */
    public static void ensureExtracted(Function<KnowledgeIndex, String> augment) {
        ensureExtracted(augment, null);
    }

    /**
     * @param cancelled when it returns true the caller has been superseded (local brain stopped
     *                  or a newer rebuild started). The index, snapshot, and gateway are left untouched.
     */
    public static void ensureExtracted(Function<KnowledgeIndex, String> augment, BooleanSupplier cancelled) {
        synchronized (EXTRACT_LOCK) {
            if (cancelled != null && cancelled.getAsBoolean()) return;
            long t0 = System.currentTimeMillis();
            boolean publish = true;
            READY.set(false);
            try {
                seedFaq();
                Path mods = FMLPaths.GAMEDIR.get().resolve("mods");
                String fingerprint = fingerprint(mods);
                Path marker = AiConfig.root().resolve("kb").resolve("fingerprint.txt");
                boolean same = Files.isRegularFile(marker)
                        && fingerprint.equals(Files.readString(marker, StandardCharsets.UTF_8).trim());
                KnowledgeIndex built = KnowledgeIndex.load(mods, AiConfig.root().resolve("faq"), augment);
                if (cancelled != null && cancelled.getAsBoolean()) {
                    publish = false;
                    return;
                }
                String extra = built.augmentNote;
                INDEX = built;
                writeFingerprint(marker, fingerprint);
                status = "完成：" + built.status() + (extra == null || extra.isBlank() ? "" : "；" + extra)
                        + (same ? "（模組指紋相同，仍已重建記憶體索引）" : "（已依目前模組重新抽取）")
                        + "  " + (System.currentTimeMillis() - t0) + " ms";
                built.setStatus(status);
                LunchtimeAi.LOGGER.info("[lunchtime-ai] KB {}", status);
                if (cancelled != null && cancelled.getAsBoolean()) {
                    publish = false;
                    return;
                }
                try {
                    KbTools.writeSnapshot(AiConfig.root().resolve("kb").resolve("snapshot"));
                    KbGateway.start();
                } catch (Exception hook) {
                    LunchtimeAi.LOGGER.warn("[lunchtime-ai] KB snapshot/gateway hook: {}", hook.toString());
                }
            } catch (Exception e) {
                if (cancelled != null && cancelled.getAsBoolean()) {
                    publish = false;
                } else {
                    status = "抽取失敗：" + e;
                    LunchtimeAi.LOGGER.warn("[lunchtime-ai] KB extract failed", e);
                }
            } finally {
                if (publish && (cancelled == null || !cancelled.getAsBoolean())) READY.set(true);
            }
        }
    }

    public static String displayName(String id) { return INDEX.displayName(id); }

    public static String retrieve(String question, List<String> extraIds, int topK) {
        int cap = KnowledgeIndex.DEFAULT_TOKEN_CAP;
        KnowledgeIndex.RetrieveResult r = INDEX.retrieve(question, extraIds, topK, cap);
        LunchtimeAi.LOGGER.info("[lunchtime-ai] KB retrieve q='{}' hits={} bytes={} ~{} tokens (cap {})",
                shorten(question, 40), r.hits, r.bytes, r.tokens, cap);
        return r.text;
    }

    public static KnowledgeIndex.RetrieveResult retrieveMeasured(String question, List<String> extraIds, int topK) {
        return INDEX.retrieve(question, extraIds, topK, KnowledgeIndex.DEFAULT_TOKEN_CAP);
    }

    public static KnowledgeIndex.RetrieveResult retrieveDelta(String question, List<String> extraIds, int topK,
                                                              int tokenCap, java.util.Collection<String> alreadySent) {
        KnowledgeIndex.RetrieveResult r = INDEX.retrieveDelta(question, extraIds, topK, tokenCap, alreadySent);
        LunchtimeAi.LOGGER.info("[lunchtime-ai] KB delta q='{}' new={} skip={} bytes={} ~{} tokens (cap {})",
                shorten(question, 40), r.hits, r.skipped.size(), r.bytes, r.tokens, tokenCap);
        return r;
    }

    public static void setIndexForTests(KnowledgeIndex idx) {
        INDEX = idx == null ? new KnowledgeIndex() : idx;
        READY.set(true);
    }

    public static String localAnswer(String question, GameContext ctx) {
        java.util.List<String> extra = ctx == null || ctx.interestIds == null ? java.util.List.of() : ctx.interestIds;
        QueryRewriter.Result rw = QueryRewriter.rewrite(question, extra);
        String facts = KbTools.gatherText(rw.rewritten, rw.resolvedIds);
        StringBuilder sb = new StringBuilder();
        sb.append("【本地知識庫】CLI 不可用時，只根據工具查到的物品／配方／文件回答，不編造。\n\n");
        sb.append(facts);
        sb.append("\n索引：").append(status);
        return sb.toString().trim();
    }

    static List<String> tokenize(String question) {
        return KnowledgeIndex.tokenize(question);
    }

    private static void seedFaq() {
        Path dest = AiConfig.root().resolve("faq");
        try {
            Files.createDirectories(dest);
            String[] names = {
                    "00-overview.md", "tea-teapot.md", "flutter.md",
                    "bocchud-light.md", "wok-spatula.md", "wyvern-stone.md"
            };
            for (String name : names) {
                Path out = dest.resolve(name);
                if (Files.exists(out)) continue; // never overwrite curated FAQ
                try (InputStream in = KnowledgeBase.class.getResourceAsStream("/assets/lunchtime_ai/faq/" + name)) {
                    if (in == null) continue;
                    Files.write(out, in.readAllBytes());
                }
            }
        } catch (Exception e) {
            LunchtimeAi.LOGGER.warn("[lunchtime-ai] FAQ seed failed: {}", e.toString());
        }
    }

    private static String fingerprint(Path mods) throws Exception {
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        if (!Files.isDirectory(mods)) return "none";
        List<Path> jars = new java.util.ArrayList<>();
        try (DirectoryStream<Path> stream = Files.newDirectoryStream(mods, "*.jar")) {
            for (Path p : stream) jars.add(p);
        }
        jars.sort(Path::compareTo);
        for (Path p : jars) {
            md.update(p.getFileName().toString().getBytes(StandardCharsets.UTF_8));
            md.update(Long.toString(Files.size(p)).getBytes(StandardCharsets.UTF_8));
            md.update(Long.toString(Files.getLastModifiedTime(p).toMillis()).getBytes(StandardCharsets.UTF_8));
        }
        byte[] d = md.digest();
        StringBuilder sb = new StringBuilder();
        for (byte b : d) sb.append(String.format("%02x", b));
        return sb.toString();
    }

    private static void writeFingerprint(Path marker, String fp) {
        try {
            Files.createDirectories(marker.getParent());
            Files.writeString(marker, fp + "\n", StandardCharsets.UTF_8);
        } catch (Exception ignored) {}
    }

    private static String shorten(String s, int max) {
        if (s == null) return "";
        String one = s.replace('\n', ' ').trim();
        return one.length() <= max ? one : one.substring(0, max) + "…";
    }
}
