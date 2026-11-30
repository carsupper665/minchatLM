package minechatlm.locate;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import java.util.Comparator;
import java.util.HashSet;
import java.util.Locale;
import java.util.PriorityQueue;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.function.Function;
import minechatlm.ActiveAsk;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.Holder;
import net.minecraft.core.QuartPos;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.chunk.CarvingMask;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.levelgen.*;
import net.minecraft.world.level.levelgen.carver.*;

final class CarverTools {
    private static final int RADIUS = 2048;
    private record Start(BlockPos pos, float yaw, float probability) {}
    private record Hit(Start start, String id, double distance) {}

    private CarverTools() {}

    static JsonObject locate(JsonObject args, ShadowWorld world, ActiveAsk.Info ask, JsonObject identity, long budgetMs) {
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(budgetMs);
        JsonObject a = args == null ? new JsonObject() : args;
        String kind = switch (StructureTools.str(a, "kind").strip().toLowerCase(Locale.ROOT)) {
            case "cave" -> "cave";
            case "ravine", "canyon" -> "ravine";
            default -> "";
        };
        if (kind.isEmpty()) return StructureService.err("kind 必須是 cave 或 ravine（canyon）。");
        boolean ravine = kind.equals("ravine");
        int[] xz = BiomeTools.origin(a, ask, identity);
        if (xz == null) return StructureService.err("缺少座標（請帶 x、z 或在遊戲內發問）。");
        String dim = BiomeTools.dim(a, ask);
        ShadowWorld.Dim d = world.dim(dim);
        if (d == null) return StructureService.err("這個維度（" + dim + "）無法模擬。");

        var from = new BlockPos(BiomeTools.coordinate(a, "x", xz[0]), 0, BiomeTools.coordinate(a, "z", xz[1]));
        int count = Math.clamp(StructureTools.has(a, "count") ? a.get("count").getAsInt() : 5, 1, 20);
        Comparator<Hit> nearest = Comparator.comparingDouble(Hit::distance);
        var hits = new PriorityQueue<>(nearest.reversed());
        boolean timedOut = false;
        if (d.gen() instanceof NoiseBasedChunkGenerator noise) {
            var context = new CarvingContext(noise, world.registries, d.height(), null, d.random(),
                    noise.generatorSettings().value().surfaceRule());
            var random = new WorldgenRandom(new LegacyRandomSource(0L));
            long seed = d.state().getLevelSeed();
            var center = new ChunkPos(from);
            for (var offset : BlockPos.spiralAround(BlockPos.ZERO, (RADIUS + 15) / 16, Direction.EAST, Direction.SOUTH)) {
                int ring = Math.max(Math.abs(offset.getX()), Math.abs(offset.getZ()));
                // Every start lies inside its source chunk.
                if (ring * 16 - 15 > (hits.size() == count ? hits.peek().distance() : RADIUS)) break;
                if (System.nanoTime() >= deadline || Thread.currentThread().isInterrupted()) {
                    timedOut = true;
                    break;
                }
                var chunk = new ChunkPos(center.x + offset.getX(), center.z + offset.getZ());
                var biome = d.biomes().getNoiseBiome(QuartPos.fromBlock(chunk.getMinBlockX()), 0,
                        QuartPos.fromBlock(chunk.getMinBlockZ()), d.random().sampler());
                int index = 0;
                for (var holder : d.gen().getBiomeGenerationSettings(biome).getCarvers(GenerationStep.Carving.AIR)) {
                    var carver = holder.value();
                    int carverIndex = index++;
                    var type = carver.worldCarver();
                    if (ravine ? type != WorldCarver.CANYON : type != WorldCarver.CAVE && type != WorldCarver.NETHER_CAVE) continue;
                    random.setLargeFeatureSeed(seed + carverIndex, chunk.x, chunk.z);
                    String id = holder.unwrapKey().map(key -> key.location().toString()).orElse(kind);
                    starts(carver, context, random, chunk, start -> {
                        double distance = ShadowWorld.horiz(from, start.pos().getX(), start.pos().getZ());
                        if (distance > RADIUS || world.baseBlock(d, start.pos()).isAir()) return;
                        hits.add(new Hit(start, id, distance));
                        if (hits.size() > count) hits.poll();
                    });
                }
            }
        }

        JsonObject out = new JsonObject();
        out.addProperty("ok", true);
        out.addProperty("kind", kind);
        out.addProperty("dimension", dim);
        out.addProperty("world_source", world.live() ? "server" : "local");
        out.addProperty("timed_out", timedOut);
        out.addProperty("radius", RADIUS);
        out.addProperty("note", "起點位置（依生態域雕刻規則及機率推算）。走向為第一條通道的初始方向。");
        JsonArray results = new JsonArray();
        hits.stream().sorted(nearest).forEach(hit -> {
            Start start = hit.start();
            JsonObject result = new JsonObject();
            result.addProperty("x", start.pos().getX());
            result.addProperty("y", start.pos().getY());
            result.addProperty("z", start.pos().getZ());
            result.addProperty("id", hit.id());
            result.addProperty("probability", start.probability());
            result.addProperty("distance", hit.distance());
            // Direction treats displacements shorter than one block on both axes as the origin.
            result.addProperty("heading", StructureTools.direction(16 * Math.cos(start.yaw()), 16 * Math.sin(start.yaw())));
            results.add(result);
        });
        out.add("hits", results);
        return out;
    }

    private static void starts(ConfiguredWorldCarver<?> carver, CarvingContext context, WorldgenRandom random,
                               ChunkPos chunk, Consumer<Start> collect) {
        var config = carver.config();
        if (!CarverStarts.passes(config.probability, random.nextFloat())) return;
        if (config instanceof CaveCarverConfiguration cave) {
            var sampler = new CaveStartSampler(carver.worldCarver() == WorldCarver.NETHER_CAVE, collect);
            sampler.carve(context, cave, null, null, random, null, chunk, null);
        } else {
            var offset = CarverStarts.offset(random::nextInt, () -> config.y.sample(random, context));
            var pos = new BlockPos(chunk.getBlockX(offset.x()), offset.y(), chunk.getBlockZ(offset.z()));
            collect.accept(new Start(pos, random.nextFloat() * (float) (2 * Math.PI), config.probability));
        }
    }

    // Let vanilla draw the cave origins. Intercept both shape routines before they access terrain.
    private static final class CaveStartSampler extends CaveWorldCarver {
        private final boolean nether;
        private final Consumer<Start> collect;
        private final Set<BlockPos> seen = new HashSet<>();

        CaveStartSampler(boolean nether, Consumer<Start> collect) {
            super(CaveCarverConfiguration.CODEC);
            this.nether = nether;
            this.collect = collect;
        }

        @Override protected int getCaveBound() {
            return nether ? 10 : super.getCaveBound();
        }

        @Override protected float getThickness(RandomSource random) {
            return nether ? (random.nextFloat() * 2 + random.nextFloat()) * 2 : super.getThickness(random);
        }

        @Override protected void createRoom(CarvingContext context, CaveCarverConfiguration config, ChunkAccess chunk,
                                            Function<BlockPos, Holder<Biome>> biomes, Aquifer aquifer, double x, double y,
                                            double z, float thickness, double yScale, CarvingMask mask, CarveSkipChecker skip) {
        }

        @Override protected void createTunnel(CarvingContext context, CaveCarverConfiguration config, ChunkAccess chunk,
                                              Function<BlockPos, Holder<Biome>> biomes, long seed, Aquifer aquifer,
                                              double x, double y, double z, double horizontalRadius, double verticalRadius,
                                              float thickness, float yaw, float pitch, int start, int end, double yScale,
                                              CarvingMask mask, CarveSkipChecker skip) {
            var pos = new BlockPos((int) x, (int) y, (int) z);
            if (seen.add(pos)) collect.accept(new Start(pos, yaw, config.probability));
        }
    }
}
