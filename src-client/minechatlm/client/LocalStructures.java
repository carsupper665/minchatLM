package minechatlm.client;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;
import com.mojang.brigadier.arguments.StringArgumentType;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Random;
import minechatlm.locate.ShadowWorld;
import minechatlm.locate.StructureService;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.multiplayer.ServerData;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;
import net.minecraft.world.level.biome.BiomeManager;
import net.minecraft.world.level.chunk.LevelChunk;
import net.neoforged.fml.ModList;
import net.neoforged.neoforge.client.event.RegisterClientCommandsEvent;

/**
 * 2.6.1 structure search in LOCAL mode (a server without this mod). The client cannot learn the seed
 * (the login packet only carries BiomeManager.obfuscateSeed(seed), a SHA-256 prefix), so the player types it
 * with {@code /ai seed <seed>}; we keep one per server address, accept it only if its hash equals the
 * level's hashed seed, then build a ShadowWorld from vanilla + the loaded mod jars and compare raw biomes in
 * loaded chunks: below 95% agreement the tools are disabled (server-side datapack / mod we do not have).
 * Without a seed the tools say so; nothing is ever estimated.
 */
public final class LocalStructures {
    public static final double MIN_AGREEMENT = 0.95;
    public static final int MIN_SAMPLES = 64;
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();

    private static volatile int generation;
    private static volatile ShadowWorld pending;
    private static volatile String checkedDim = "";
    private static long clientTicks;
    private static int retryAt = -1;
    private static int retries;

    private LocalStructures() {}

    public static long ticks() { return clientTicks; }

    // ---------------------------------------------------------------- lifecycle

    /** Main thread, right after the local brain started. */
    public static void onBrainStart() {
        generation++;
        checkedDim = "";
        String seed = storedSeed();
        if (seed == null) {
            StructureService.unavailable(StructureService.State.NEED_SEED, needSeedMessage());
            return;
        }
        begin(Long.parseLong(seed), false);
    }

    public static void onBrainStop() {
        generation++;
        pending = null;
        checkedDim = "";
        retryAt = -1;
        StructureService.clear();
    }

    public static void tick() {
        clientTicks++;
        if (!LocalBrain.running()) return;
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null || mc.player == null) return;
        if (retryAt >= 0 && clientTicks >= retryAt) {
            retryAt = -1;
            ShadowWorld w = pending;
            if (w != null) checkBiomes(w, generation);
            return;
        }
        // dimension change while READY: re-validate against the new dimension's loaded chunks
        if (StructureService.state() == StructureService.State.READY && "local".equals(StructureService.kind())) {
            String dim = mc.level.dimension().location().toString();
            if (!checkedDim.isEmpty() && !dim.equals(checkedDim) && pending != null && retryAt < 0) {
                checkedDim = dim;
                retries = 0;
                retryAt = (int) (clientTicks + 100);   // let chunks arrive first
            }
        }
    }

    static String needSeedMessage() {
        return "這個伺服器沒有安裝 Mine Chat LM，本地模式算結構位置需要世界種子，目前沒有。"
                + "請向房主取得種子（他可在伺服器輸入 /seed）後，在這個視窗或原版聊天欄輸入 /ai seed <種子>。在那之前我無法推算位置，也不會用猜的。";
    }

    static void handleSeedCommand(String arg) {
        String a = arg == null ? "" : arg.trim();
        if (a.isEmpty()) show();
        else if (a.equalsIgnoreCase("clear")) clearSeed();
        else setSeed(a);
    }

    // ---------------------------------------------------------------- command

    public static void register(RegisterClientCommandsEvent event) {
        event.getDispatcher().register(Commands.literal("ai")
                .then(Commands.literal("seed")
                        .executes(ctx -> { show(); return 1; })
                        .then(Commands.literal("clear").executes(ctx -> { clearSeed(); return 1; }))
                        .then(Commands.argument("seed", StringArgumentType.greedyString())
                                .executes(ctx -> { setSeed(StringArgumentType.getString(ctx, "seed")); return 1; }))));
    }

    private static void say(String msg) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player != null) mc.player.displayClientMessage(Component.literal("[Mine Chat LM] " + msg), false);
        if (mc.screen instanceof AdvisorScreen advisor) advisor.toast(msg, 4000);
    }

    private static boolean modeAllowsSeed() {
        Minecraft mc = Minecraft.getInstance();
        if (mc.hasSingleplayerServer()) { say("單人世界由內建伺服器直接計算結構位置，不需要種子。"); return false; }
        if (!LocalBrain.running()) { say("這個伺服器已提供 Mine Chat LM，結構位置由伺服器計算，不需要種子。"); return false; }
        return true;
    }

    static void show() {
        if (!modeAllowsSeed()) return;
        say("結構搜尋：" + StructureService.statusLine() + (storedSeed() != null ? "（此伺服器已存種子）" : ""));
    }

    static void clearSeed() {
        if (!modeAllowsSeed()) return;
        JsonObject all = readSeeds();
        all.remove(serverKey());
        writeSeeds(all);
        onBrainStart();
        say("已刪除這個伺服器的種子；結構搜尋停用。");
    }

    static void setSeed(String raw) {
        if (!modeAllowsSeed()) return;
        long seed = parseSeed(raw);
        Long hashed = levelHashedSeed();
        if (hashed == null) { say("讀不到這個世界的種子雜湊，無法驗證，所以不使用這個種子。"); return; }
        boolean skip = Boolean.getBoolean("minechatlm.debug.skipSeedHash");
        if (BiomeManager.obfuscateSeed(seed) != hashed && !skip) {
            say("種子不對：和這個世界的種子雜湊不符，沒有儲存。請確認是 /seed 顯示的完整數字（含負號）。");
            MineChatLmClient.LOGGER.info("[mine-chat-lm-client] /ai seed rejected: hash mismatch");
            return;
        }
        if (skip && BiomeManager.obfuscateSeed(seed) != hashed) {
            MineChatLmClient.LOGGER.warn("[mine-chat-lm-client] DEBUG skipSeedHash: accepting a seed whose hash does not match");
        }
        JsonObject all = readSeeds();
        all.addProperty(serverKey(), Long.toString(seed));
        writeSeeds(all);
        say("種子雜湊驗證通過，已存給這個伺服器（" + serverKey() + "）。正在建立結構模擬並抽樣比對生態域…");
        generation++;
        begin(seed, true);
    }

    /** Vanilla WorldOptions.parseSeed: a long if it parses, else String.hashCode(). */
    static long parseSeed(String raw) {
        String s = raw == null ? "" : raw.trim();
        try { return Long.parseLong(s); } catch (NumberFormatException e) { return s.hashCode(); }
    }

    // ---------------------------------------------------------------- build + verify

    private static void begin(long seed, boolean announce) {
        int gen = generation;
        Long hashed = levelHashedSeed();
        boolean skip = Boolean.getBoolean("minechatlm.debug.skipSeedHash");
        if (hashed != null && BiomeManager.obfuscateSeed(seed) != hashed && !skip) {
            StructureService.unavailable(StructureService.State.WRONG_SEED,
                    "已存的種子和這個世界不符（雜湊驗證失敗），結構搜尋停用。請用 /ai seed <種子> 重新輸入正確種子。");
            return;
        }
        StructureService.unavailable(StructureService.State.BUILDING, "正在依種子建立結構模擬，請稍候再問。");
        List<Path> roots = modDataRoots();
        Thread t = new Thread(() -> {
            long t0 = System.nanoTime();
            try {
                ShadowWorld w = ShadowWorld.create(seed, roots);
                if (gen != generation) { w.close(); return; }
                // warm the player's dimension so the biome check below is cheap
                String dim = currentDim();
                if (w.dim(dim) == null) w.dim("minecraft:overworld");
                MineChatLmClient.LOGGER.info("[mine-chat-lm-client] shadow world built from vanilla + {} mod data roots in {} ms",
                        roots.size(), (System.nanoTime() - t0) / 1_000_000);
                pending = w;
                retries = 0;
                Minecraft.getInstance().execute(() -> { if (gen == generation) checkBiomes(w, gen); });
            } catch (Throwable e) {
                MineChatLmClient.LOGGER.warn("[mine-chat-lm-client] shadow world build failed", e);
                if (gen == generation) StructureService.unavailable(StructureService.State.ERROR,
                        "本地結構模擬建立失敗（" + e.getClass().getSimpleName() + "），結構搜尋停用。");
            }
        }, "mine-chat-lm-shadow-build");
        t.setDaemon(true);
        t.setPriority(Thread.NORM_PRIORITY - 1);
        t.start();
    }

    private record Sample(int qx, int qy, int qz, String biome) {}

    /** Main thread: copy raw quart biomes out of loaded chunks, then compare off-thread. */
    private static void checkBiomes(ShadowWorld w, int gen) {
        Minecraft mc = Minecraft.getInstance();
        ClientLevel level = mc.level;
        if (level == null || mc.player == null || gen != generation) return;
        String dim = level.dimension().location().toString();
        List<Sample> samples = new ArrayList<>();
        int pcx = mc.player.chunkPosition().x, pcz = mc.player.chunkPosition().z;
        Random rnd = new Random(pcx * 31L + pcz);
        int minQy = level.getMinBuildHeight() >> 2, spanQy = Math.max(1, level.getHeight() >> 2);
        for (int i = 0; i < 2000 && samples.size() < 400; i++) {
            int cx = pcx + rnd.nextInt(17) - 8, cz = pcz + rnd.nextInt(17) - 8;
            // Only chunks the server actually sent: level.hasChunk/getChunk can hand back the client's
            // EmptyLevelChunk (all plains), which made a correct seed look like a 78-87 % "mismatch".
            LevelChunk ch = level.getChunkSource().getChunk(cx, cz, net.minecraft.world.level.chunk.status.ChunkStatus.FULL, false);
            if (ch == null || ch.isEmpty() || ch instanceof net.minecraft.world.level.chunk.EmptyLevelChunk) continue;
            int qx = (cx << 2) + rnd.nextInt(4), qz = (cz << 2) + rnd.nextInt(4), qy = minQy + rnd.nextInt(spanQy);
            String b = ch.getNoiseBiome(qx, qy, qz).unwrapKey().map(k -> k.location().toString()).orElse("?");
            samples.add(new Sample(qx, qy, qz, b));
        }
        if (samples.size() < MIN_SAMPLES && retries < 6) {
            retries++;
            retryAt = (int) (clientTicks + 60);
            StructureService.unavailable(StructureService.State.BUILDING, "正在等待附近區塊載入以驗證種子，請稍候再問。");
            return;
        }
        Thread t = new Thread(() -> {
            ShadowWorld.Dim d = w.dim(dim);
            if (d == null) {
                finish(w, gen, dim, -1, 0, "這個維度（" + dim + "）本地無法模擬，未抽樣");
                return;
            }
            int match = 0;
            java.util.Map<String, Integer> diffs = new java.util.TreeMap<>();
            for (Sample s : samples) {
                String sb = w.noiseBiome(d, s.qx, s.qy, s.qz);
                if (s.biome.equals(sb)) match++;
                else diffs.merge(s.biome + "->" + sb, 1, Integer::sum);
            }
            if (!diffs.isEmpty())
                MineChatLmClient.LOGGER.info("[mine-chat-lm-client] shadow biome diffs (chunk->shadow): {}", diffs);
            finish(w, gen, dim, match, samples.size(), "");
        }, "mine-chat-lm-shadow-check");
        t.setDaemon(true);
        t.start();
    }

    private static void finish(ShadowWorld w, int gen, String dim, int match, int total, String note) {
        Minecraft.getInstance().execute(() -> {
            if (gen != generation) return;
            checkedDim = dim;
            if (match < 0) {
                StructureService.useLocal(w, LocalStructures::ticks, note);
                say("結構搜尋可用（" + note + "）。");
                return;
            }
            double pct = total == 0 ? 0 : match / (double) total;
            String pctS = String.format(Locale.ROOT, "%d/%d（%.0f%%）", match, total, pct * 100);
            MineChatLmClient.LOGGER.info("[mine-chat-lm-client] shadow biome check {} in {}: {}", pctS, dim, pct >= MIN_AGREEMENT ? "OK" : "MISMATCH");
            if (total < MIN_SAMPLES) {
                StructureService.useLocal(w, LocalStructures::ticks, "生態域抽樣只有 " + total + " 點，驗證不足");
                say("結構搜尋可用，但附近已載入區塊太少，只抽樣 " + pctS + "。");
            } else if (pct >= MIN_AGREEMENT) {
                StructureService.useLocal(w, LocalStructures::ticks, "生態域抽樣 " + pctS + " 一致");
                say("結構搜尋可用：生態域抽樣 " + pctS + " 一致。");
            } else {
                pending = null;
                StructureService.unavailable(StructureService.State.MISMATCH,
                        "這個世界的生成和本機的模組資料不一致（已載入區塊生態域抽樣只有 " + pctS + " 相符，低於 95%；"
                                + "可能是伺服器有額外的資料包／模組，或世界類型不同），本地結構搜尋已停用。");
                say("結構搜尋停用：生態域抽樣只有 " + pctS + " 相符（低於 95%）。");
                w.close();
            }
        });
    }

    // ---------------------------------------------------------------- helpers

    static String currentDim() {
        ClientLevel l = Minecraft.getInstance().level;
        return l == null ? "minecraft:overworld" : l.dimension().location().toString();
    }

    /** BiomeManager.biomeZoomSeed of the client level = obfuscateSeed(real seed), from the login packet. */
    static Long levelHashedSeed() {
        ClientLevel l = Minecraft.getInstance().level;
        if (l == null) return null;
        BiomeManager bm = l.getBiomeManager();
        try {
            Field f = BiomeManager.class.getDeclaredField("biomeZoomSeed");
            f.setAccessible(true);
            return f.getLong(bm);
        } catch (Exception e) {
            for (Field f : BiomeManager.class.getDeclaredFields()) {
                if (f.getType() == long.class && !Modifier.isStatic(f.getModifiers())) {
                    try { f.setAccessible(true); return f.getLong(bm); } catch (Exception ignored) {}
                }
            }
        }
        return null;
    }

    static String serverKey() {
        ServerData sd = Minecraft.getInstance().getCurrentServer();
        String ip = sd == null || sd.ip == null || sd.ip.isBlank() ? "unknown" : sd.ip.trim().toLowerCase(Locale.ROOT);
        return ip.contains(":") ? ip : ip + ":25565";
    }

    private static Path seedsFile() { return LocalBrain.root().resolve("structure-seeds.json"); }

    static JsonObject readSeeds() {
        try {
            Path f = seedsFile();
            if (Files.isRegularFile(f)) return GSON.fromJson(Files.readString(f, StandardCharsets.UTF_8), JsonObject.class);
        } catch (Exception e) {
            MineChatLmClient.LOGGER.warn("[mine-chat-lm-client] seeds file unreadable: {}", e.toString());
        }
        return new JsonObject();
    }

    static void writeSeeds(JsonObject o) {
        try {
            Path f = seedsFile();
            Files.createDirectories(f.getParent());
            Files.writeString(f, GSON.toJson(o), StandardCharsets.UTF_8);
        } catch (Exception e) {
            MineChatLmClient.LOGGER.warn("[mine-chat-lm-client] seeds file write failed: {}", e.toString());
        }
    }

    static String storedSeed() {
        JsonObject all = readSeeds();
        String k = serverKey();
        if (!all.has(k)) return null;
        try { return Long.toString(Long.parseLong(all.get(k).getAsString())); } catch (Exception e) { return null; }
    }

    /** data/ roots of every loaded mod file except Minecraft itself (the vanilla pack is added separately). */
    static List<Path> modDataRoots() {
        List<Path> out = new ArrayList<>();
        try {
            for (var info : ModList.get().getModFiles()) {
                boolean vanilla = info.getMods().stream().anyMatch(m -> "minecraft".equals(m.getModId()));
                if (vanilla) continue;
                try {
                    Path data = info.getFile().findResource("data");
                    if (data != null && Files.isDirectory(data) && data.getParent() != null) out.add(data.getParent());
                } catch (Exception ignored) {}
            }
        } catch (Exception e) {
            MineChatLmClient.LOGGER.warn("[mine-chat-lm-client] mod list unavailable: {}", e.toString());
        }
        return out;
    }
}
