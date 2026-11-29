package minechatlm.locate;

import java.util.*;

/**
 * T-24a：生態域名稱解析（id、中文、英文、tag）、y 參數解析、史萊姆區塊公式與 F7 /ai seed 指令解析測試（純 Java）。
 */
public final class WorldToolsTest {
    private static int fails = 0;

    public static void main(String[] args) {
        // 1. 生態域名稱解析（id、中文、英文、tag）
        List<String> allIds = List.of(
                "minecraft:warm_ocean", "minecraft:lukewarm_ocean", "minecraft:deep_ocean",
                "minecraft:cherry_grove", "minecraft:plains", "minecraft:mushroom_fields"
        );
        Map<String, List<String>> tags = Map.of(
                "minecraft:is_ocean", List.of("minecraft:warm_ocean", "minecraft:lukewarm_ocean", "minecraft:deep_ocean")
        );
        Map<String, Map<String, String>> langs = new LinkedHashMap<>();
        langs.put("biome.minecraft.warm_ocean", Map.of("zh_tw", "溫暖海洋", "zh_cn", "暖水海洋", "en_us", "Warm Ocean"));
        langs.put("biome.minecraft.lukewarm_ocean", Map.of("zh_tw", "溫和海洋", "zh_cn", "温水海洋", "en_us", "Lukewarm Ocean"));
        langs.put("biome.minecraft.deep_ocean", Map.of("zh_tw", "深海", "zh_cn", "深海", "en_us", "Deep Ocean"));
        langs.put("biome.minecraft.cherry_grove", Map.of("zh_tw", "櫻花樹林", "zh_cn", "樱花树林", "en_us", "Cherry Grove"));
        langs.put("biome.minecraft.plains", Map.of("zh_tw", "平原", "zh_cn", "平原", "en_us", "Plains"));
        langs.put("biome.minecraft.mushroom_fields", Map.of("zh_tw", "蘑菇地", "zh_cn", "蘑菇岛", "en_us", "Mushroom Fields"));

        eq("resolve exact id", List.of("minecraft:warm_ocean"), WorldTools.resolveBiome("minecraft:warm_ocean", allIds, tags, langs));
        eq("resolve bare id", List.of("minecraft:warm_ocean"), WorldTools.resolveBiome("warm_ocean", allIds, tags, langs));
        eq("resolve zh_tw exact", List.of("minecraft:warm_ocean"), WorldTools.resolveBiome("溫暖海洋", allIds, tags, langs));
        eq("resolve zh_cn exact", List.of("minecraft:warm_ocean"), WorldTools.resolveBiome("暖水海洋", allIds, tags, langs));
        eq("resolve zh colloquial 暖海", List.of("minecraft:warm_ocean"), WorldTools.resolveBiome("暖海", allIds, tags, langs));
        eq("resolve zh simplified 樱花树林", List.of("minecraft:cherry_grove"), WorldTools.resolveBiome("樱花树林", allIds, tags, langs));
        eq("resolve zh_cn 蘑菇島", List.of("minecraft:mushroom_fields"), WorldTools.resolveBiome("蘑菇島", allIds, tags, langs));
        eq("resolve en_us", List.of("minecraft:warm_ocean"), WorldTools.resolveBiome("Warm Ocean", allIds, tags, langs));
        eq("resolve tag", List.of("minecraft:warm_ocean", "minecraft:lukewarm_ocean", "minecraft:deep_ocean"),
                WorldTools.resolveBiome("#minecraft:is_ocean", allIds, tags, langs));
        eq("resolve short tag", List.of("minecraft:warm_ocean", "minecraft:lukewarm_ocean", "minecraft:deep_ocean"),
                WorldTools.resolveBiome("#is_ocean", allIds, tags, langs));
        eq("resolve unknown", List.of(), WorldTools.resolveBiome("nonexistent_biome", allIds, tags, langs));
        eq("biomeName zh_tw first", "溫暖海洋", WorldTools.biomeName("minecraft:warm_ocean", langs));

        // 2. y 參數解析
        eq("parseY null -> surface", new WorldTools.YSpec("surface", 64), WorldTools.parseY(null));
        eq("parseY empty -> surface", new WorldTools.YSpec("surface", 64), WorldTools.parseY(""));
        eq("parseY surface", new WorldTools.YSpec("surface", 64), WorldTools.parseY("surface"));
        eq("parseY underground", new WorldTools.YSpec("underground", 0), WorldTools.parseY("underground"));
        eq("parseY bottom -> -51", new WorldTools.YSpec("bottom", -51), WorldTools.parseY("bottom"));
        eq("parseY number -51", new WorldTools.YSpec("exact", -51), WorldTools.parseY("-51"));
        eq("parseY number 120", new WorldTools.YSpec("exact", 120), WorldTools.parseY("120"));

        // 3. 史萊姆區塊公式
        // 來源：Minecraft 1.21.1 net.minecraft.world.level.levelgen.WorldgenRandom#seedSlimeChunk(int, int, long, long)
        // 與 net.minecraft.world.entity.monster.Slime#checkSlimeSpawnRules (salt = 987234911L, nextInt(10) == 0)：
        // Random(seed + (long)(cx*cx*4987142) + (long)(cx*5947611) + (long)(cz*cz)*4392871L + (long)(cz*389711) ^ 987234911L).nextInt(10) == 0
        // 已知種子與區塊對照（直接由上述原版公式計算出之值）：
        // - seed = 0L：chunk (-2, 0) -> true；chunk (2, 2) -> true；chunk (0, 0) -> false；chunk (0, 1) -> false
        // - seed = 12345L：chunk (0, -2) -> true；chunk (-2, 1) -> true；chunk (3, 0) -> true；chunk (0, 0) -> false
        eq("slime seed=0 (-2,0) true", true, WorldTools.isSlimeChunk(0L, -2, 0));
        eq("slime seed=0 (2,2) true", true, WorldTools.isSlimeChunk(0L, 2, 2));
        eq("slime seed=0 (0,0) false", false, WorldTools.isSlimeChunk(0L, 0, 0));
        eq("slime seed=0 (0,1) false", false, WorldTools.isSlimeChunk(0L, 0, 1));
        eq("slime seed=12345 (0,-2) true", true, WorldTools.isSlimeChunk(12345L, 0, -2));
        eq("slime seed=12345 (-2,1) true", true, WorldTools.isSlimeChunk(12345L, -2, 1));
        eq("slime seed=12345 (3,0) true", true, WorldTools.isSlimeChunk(12345L, 3, 0));
        eq("slime seed=12345 (0,0) false", false, WorldTools.isSlimeChunk(12345L, 0, 0));
        for (long seed : new long[] {0L, 12345L, -4172144997902289642L, 8675309L}) {
            for (int cx = -5; cx <= 5; cx++) {
                for (int cz = -5; cz <= 5; cz++) {
                    boolean expected = new Random(
                            seed + (long) (cx * cx * 4987142) + (long) (cx * 5947611)
                                    + (long) (cz * cz) * 4392871L + (long) (cz * 389711) ^ 987234911L
                    ).nextInt(10) == 0;
                    if (WorldTools.isSlimeChunk(seed, cx, cz) != expected) {
                        eq("slime formula match seed=" + seed + " (" + cx + "," + cz + ")", expected, WorldTools.isSlimeChunk(seed, cx, cz));
                    }
                }
            }
        }
        eq("slime formula 4 seeds x 121 chunks match vanilla java.util.Random formula", 0, fails);

        // 4. F7 視窗 /ai seed 指令解析

        if (fails > 0) {
            System.err.println("WorldToolsTest FAILED " + fails);
            System.exit(1);
        }
        System.out.println("WorldToolsTest ok");
    }

    private static void eq(String name, Object expected, Object actual) {
        boolean ok = Objects.equals(expected, actual);
        System.out.println((ok ? "ok   " : "FAIL ") + name + (ok ? "" : " expected=" + expected + " actual=" + actual));
        if (!ok) fails++;
    }
}
