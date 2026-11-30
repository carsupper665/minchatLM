package minechatlm.locate;

import com.google.gson.*;
import java.lang.reflect.Proxy;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import minechatlm.*;
import net.minecraft.core.*;
import net.minecraft.core.registries.*;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.*;
import net.minecraft.world.level.biome.FeatureSorter;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.levelgen.placement.*;

import static net.minecraft.world.level.levelgen.placement.PlacementModifierType.*;

final class FeatureTools {
    private static final Set<PlacementModifierType<?>> SUPPORTED = Set.of(COUNT, RARITY_FILTER, IN_SQUARE,
            HEIGHT_RANGE, HEIGHTMAP, BIOME_FILTER, ENVIRONMENT_SCAN, SURFACE_RELATIVE_THRESHOLD_FILTER,
            NOISE_BASED_COUNT, NOISE_THRESHOLD_COUNT, BLOCK_PREDICATE_FILTER);
    private record Hit(String id, BlockPos pos, double distance) {}
    private record Placement(String id, PlacedFeature feature, PlacementContext context, int index, int step) {}
    static JsonObject spawn(ShadowWorld world, long budgetMs) {
        BlockPos spawn = world.spawn(System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(budgetMs));
        if (spawn == null) return StructureService.err("推算世界出生點逾時。");
        JsonObject out = position(spawn);
        out.addProperty("ok", true);
        out.addProperty("dimension", "minecraft:overworld"); out.addProperty("world_source", world.live() ? "server" : "local");
        out.addProperty("estimated", !world.live());
        if (!world.live()) out.addProperty("note", "推算值（以原版出生點搜尋及種子地形取樣）；實際出生點可能不同。");
        return out;
    }

    static JsonObject locate(JsonObject args, ShadowWorld world, ActiveAsk.Info ask, JsonObject identity, long budgetMs) {
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(budgetMs);
        JsonObject a = args == null ? new JsonObject() : args;
        int[] xz = BiomeTools.origin(a, ask, identity);
        if (xz == null) return StructureService.err("缺少座標（請帶 x、z 或在遊戲內發問）。");
        String dim = BiomeTools.dim(a, ask);
        ShadowWorld.Dim d = world.dim(dim);
        if (d == null) return StructureService.err("這個維度（" + dim + "）無法模擬。");
        var registry = world.registries.registryOrThrow(Registries.PLACED_FEATURE);
        Set<String> ids = new HashSet<>(registry.keySet().stream().map(ResourceLocation::toString).toList());
        ids.add("minecraft:ore_vein");
        String query = StructureTools.str(a, "feature");
        var matched = FeaturePlacement.resolve(query, ids, KbTools.languages());
        if (matched.isEmpty()) return StructureService.err("找不到符合「" + query + "」的地物。");
        boolean veins = matched.contains("minecraft:ore_vein");
        if (veins && (!(d.gen() instanceof NoiseBasedChunkGenerator noise) || !noise.generatorSettings().value().oreVeinsEnabled()))
            return StructureService.err("這個維度沒有啟用雜訊礦脈生成。");
        List<Placement> placements = new ArrayList<>();
        int padding = 0;
        if (!veins) {
            var level = samplingLevel(world, d);
            var steps = FeatureSorter.buildFeaturesPerStep(List.copyOf(d.biomes().possibleBiomes()),
                    biome -> d.gen().getBiomeGenerationSettings(biome).features(), true);
            for (String id : matched) {
                var feature = registry.get(ResourceLocation.parse(id));
                for (var modifier : feature.placement())
                    if (!SUPPORTED.contains(modifier.type()))
                        return StructureService.err("無法模擬「" + id + "」的放置修飾：" + modifierName(modifier));
                long squares = feature.placement().stream().filter(modifier -> modifier.type() == IN_SQUARE).count();
                padding = Math.max(padding, ((int) squares - 1) * 15);
                for (int step = 0; step < steps.size(); step++) {
                    int index = steps.get(step).features().indexOf(feature);
                    if (index >= 0) placements.add(new Placement(id, feature, new PlacementContext(level, d.gen(), Optional.of(feature)), index, step));
                }
            }
            if (placements.isEmpty()) return StructureService.err("這些地物未排入這個維度的生成規則。");
        }
        int x = BiomeTools.coordinate(a, "x", xz[0]), z = BiomeTools.coordinate(a, "z", xz[1]);
        var from = new BlockPos(x, 0, z);
        int radius = Math.clamp(StructureTools.has(a, "radius") ? a.get("radius").getAsInt() : 2048, 1, 30000);
        int count = Math.clamp(StructureTools.has(a, "count") ? a.get("count").getAsInt() : 5, 1, 20);
        Comparator<Hit> nearest = Comparator.comparingDouble(Hit::distance);
        var hits = new PriorityQueue<>(nearest.reversed());
        Consumer<Hit> collect = hit -> {
            if (hit.distance() > radius) return;
            hits.add(hit);
            if (hits.size() > count) hits.poll();
        };
        boolean timedOut = false;
        var center = new ChunkPos(from);
        for (var offset : BlockPos.spiralAround(BlockPos.ZERO, (radius + padding + 15) / 16, Direction.EAST, Direction.SOUTH)) {
            int ring = Math.max(Math.abs(offset.getX()), Math.abs(offset.getZ()));
            if (ring * 16 - 15 - padding > (hits.size() == count ? hits.peek().distance() : radius)) break;
            if (System.nanoTime() >= deadline || Thread.currentThread().isInterrupted()) { timedOut = true; break; }
            var chunk = new ChunkPos(center.x + offset.getX(), center.z + offset.getZ());
            if (veins) { oreHits(world, d, chunk, from, collect); continue; }
            BlockPos origin = chunk.getWorldPosition().atY(SectionPos.sectionToBlockCoord(d.height().getMinSection()));
            for (Placement p : placements) {
                var random = world.featureRandom(origin, p.index(), p.step());
                try {
                    var positions = FeaturePlacement.positions(origin, p.feature().placement(), (modifier, pos) -> {
                        try { return modifier.getPositions(p.context(), random, pos); }
                        catch (UnsupportedOperationException e) {
                            throw new UnsupportedOperationException(modifierName(modifier) + "（" + e.getMessage() + "）", e);
                        }
                    }).map(BlockPos::immutable).toList();
                    if (!positions.isEmpty() && (padding == 0 && p.feature().placement().stream().anyMatch(m -> m.type() == BIOME_FILTER)
                            || scheduled(d, p.feature(), chunk)))
                        positions.forEach(pos -> collect.accept(new Hit(p.id(), pos, ShadowWorld.horiz(from, pos.getX(), pos.getZ()))));
                } catch (UnsupportedOperationException e) {
                    return StructureService.err("無法模擬「" + p.id() + "」的放置修飾：" + e.getMessage());
                }
            }
        }
        JsonObject out = new JsonObject();
        out.addProperty("ok", true); out.addProperty("dimension", dim);
        out.addProperty("world_source", world.live() ? "server" : "local");
        out.addProperty("timed_out", timedOut); out.addProperty("radius", radius);
        out.addProperty("note", "放置推算，可能不存在。"
                + (veins ? "礦脈依每個區塊的取樣點搜尋。" : "地形取樣未套用雕刻、地表層或其他地物的變更；未執行地物生成，後續嘗試的隨機序列可能不同。"));
        JsonArray results = new JsonArray();
        hits.stream().sorted(nearest).forEach(hit -> {
            JsonObject result = position(hit.pos());
            result.addProperty("id", hit.id());
            result.addProperty("distance", hit.distance());
            result.addProperty("direction", StructureTools.direction(hit.pos().getX() - x, hit.pos().getZ() - z));
            results.add(result);
        });
        out.add("hits", results); return out;
    }
    private static String modifierName(PlacementModifier modifier) {
        return String.valueOf(BuiltInRegistries.PLACEMENT_MODIFIER_TYPE.getKey(modifier.type()));
    }

    private static JsonObject position(BlockPos pos) {
        JsonObject out = new JsonObject();
        out.addProperty("x", pos.getX()); out.addProperty("y", pos.getY()); out.addProperty("z", pos.getZ());
        return out;
    }
    private static boolean scheduled(ShadowWorld.Dim d, PlacedFeature feature, ChunkPos chunk) {
        for (int x = QuartPos.fromBlock(chunk.getMinBlockX() - 16); x < QuartPos.fromBlock(chunk.getMinBlockX() + 32); x++)
            for (int z = QuartPos.fromBlock(chunk.getMinBlockZ() - 16); z < QuartPos.fromBlock(chunk.getMinBlockZ() + 32); z++)
                for (int y = QuartPos.fromBlock(d.height().getMinBuildHeight()); y < QuartPos.fromBlock(d.height().getMaxBuildHeight()); y++)
                    if (d.gen().getBiomeGenerationSettings(d.biomes().getNoiseBiome(x, y, z, d.random().sampler())).hasFeature(feature))
                        return true;
        return false;
    }

    private static WorldGenLevel samplingLevel(ShadowWorld world, ShadowWorld.Dim d) {
        var biomes = world.biomeManager(d);
        return (WorldGenLevel) Proxy.newProxyInstance(WorldGenLevel.class.getClassLoader(), new Class<?>[] {WorldGenLevel.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getHeight" -> args == null ? d.height().getHeight()
                            : world.heightAt(d, (Heightmap.Types) args[0], (int) args[1], (int) args[2]);
                    case "getMinBuildHeight" -> d.height().getMinBuildHeight();
                    case "getBiome" -> biomes.getBiome((BlockPos) args[0]);
                    case "getBlockState" -> world.baseBlock(d, (BlockPos) args[0]);
                    case "isOutsideBuildHeight" -> d.height().isOutsideBuildHeight(args[0] instanceof BlockPos pos ? pos.getY() : (int) args[0]);
                    default -> throw new UnsupportedOperationException(method.getName());
                });
    }

    private static void oreHits(ShadowWorld world, ShadowWorld.Dim d, ChunkPos chunk, BlockPos from, Consumer<Hit> collect) {
        Map<String, Hit> nearest = new LinkedHashMap<>();
        for (int dx = 0; dx < 16; dx += 8) for (int dz = 0; dz < 16; dz += 8) {
            int x = chunk.getMinBlockX() + dx, z = chunk.getMinBlockZ() + dz;
            var column = world.column(d, x, z);
            for (int y = -60; y <= 50; y++) {
                var state = column.getBlock(y);
                String id = state.is(Blocks.COPPER_ORE) || state.is(Blocks.RAW_COPPER_BLOCK) ? "copper"
                        : state.is(Blocks.DEEPSLATE_IRON_ORE) || state.is(Blocks.RAW_IRON_BLOCK) ? "iron" : null;
                if (id == null) continue;
                Hit hit = new Hit(id, new BlockPos(x, y, z), ShadowWorld.horiz(from, x, z));
                nearest.merge(id, hit, (first, second) -> first.distance() <= second.distance() ? first : second);
            }
        }
        nearest.values().forEach(collect);
    }
}
