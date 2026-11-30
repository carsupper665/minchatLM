package minechatlm.locate;

import java.nio.file.FileSystem;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.core.*;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.RegistryDataLoader;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.RegistryLayer;
import net.minecraft.server.packs.PackLocationInfo;
import net.minecraft.server.packs.PackResources;
import net.minecraft.server.packs.PackType;
import net.minecraft.server.packs.PathPackResources;
import net.minecraft.server.packs.repository.PackSource;
import net.minecraft.server.packs.repository.ServerPacksSource;
import net.minecraft.server.packs.resources.MultiPackResourceManager;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.tags.TagKey;
import net.minecraft.tags.TagLoader;
import net.minecraft.util.datafix.DataFixers;
import net.minecraft.world.level.*;
import net.minecraft.world.level.biome.BiomeManager;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.XoroshiroRandomSource;
import net.minecraft.world.level.biome.BiomeSource;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.chunk.ChunkGeneratorStructureState;
import net.minecraft.world.level.dimension.LevelStem;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.LegacyRandomSource;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.levelgen.NoiseGeneratorSettings;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.WorldgenRandom;
import net.minecraft.world.level.levelgen.presets.WorldPresets;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.StructureSet;
import net.minecraft.world.level.levelgen.structure.placement.ConcentricRingsStructurePlacement;
import net.minecraft.world.level.levelgen.structure.placement.RandomSpreadStructurePlacement;
import net.minecraft.world.level.levelgen.structure.placement.StructurePlacement;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplateManager;
import net.minecraft.world.level.storage.LevelStorageSource;

/**
 * 2.6.1 "seed map" done with the game's own worldgen classes (ported from locate-proto, where it matched
 * vanilla /locate 92/92). Answers "where is the nearest X" from seed + worldgen data only:
 * no chunk loading, no world writes, no StructureCheck, no OP, safe on a background thread.
 *
 * <ul>
 *   <li>{@link #fromServer}: live registries / generators / template manager of a running server
 *       (singleplayer integrated server or a dedicated server with this mod), private RandomState.</li>
 *   <li>{@link #create}: client local mode on a server without this mod: registries rebuilt from the
 *       vanilla data pack + loaded mod jars, seed typed by the player and verified by hash.</li>
 * </ul>
 * The seed never leaves this class except via {@link #matchesHashedSeed}.
 */
public final class ShadowWorld implements AutoCloseable {
    public final RegistryAccess registries;
    private final ResourceManager resources;
    private final StructureTemplateManager templates;
    private final long seed;
    private final MinecraftServer server;
    private final List<FileSystem> fileSystems = new ArrayList<>();
    private final Path tmp;
    private final LevelStorageSource.LevelStorageAccess access;
    private final Map<String, Optional<Dim>> dims = new ConcurrentHashMap<>();

    public record Dim(String id, ChunkGenerator gen, BiomeSource biomes, RandomState random,
                      ChunkGeneratorStructureState state, LevelHeightAccessor height) {}

    private ShadowWorld(long seed, RegistryAccess reg, ResourceManager rm, StructureTemplateManager tm,
                        MinecraftServer server, Path tmp, LevelStorageSource.LevelStorageAccess access) {
        this.seed = seed; this.registries = reg; this.resources = rm; this.templates = tm;
        this.server = server; this.tmp = tmp; this.access = access;
    }

    public static ShadowWorld fromServer(MinecraftServer server) {
        return new ShadowWorld(server.overworld().getSeed(), server.registryAccess(), server.getResourceManager(),
                server.getStructureManager(), server, null, null);
    }

    /**
     * Client local mode. {@code dataRoots} are mod jar roots (data/ inside), in load order; the vanilla data pack
     * is always first. Heavy (registry load): call off the render thread.
     */
    public static ShadowWorld create(long seed, List<Path> dataRoots) throws Exception {
        List<PackResources> packs = new ArrayList<>();
        packs.add(ServerPacksSource.createVanillaPackSource());
        int i = 0;
        for (Path root : dataRoots) {
            String name = "mine_chat_lm_shadow_" + (i++) + "_" + root.getFileName();
            packs.add(new PathPackResources(new PackLocationInfo(name, Component.literal(name), PackSource.BUILT_IN, Optional.empty()), root));
        }
        MultiPackResourceManager rm = new MultiPackResourceManager(PackType.SERVER_DATA, packs);
        RegistryAccess.Frozen base = RegistryLayer.createRegistryAccess().getAccessForLoading(RegistryLayer.WORLDGEN);
        RegistryAccess.Frozen wg = RegistryDataLoader.load(rm, base, RegistryDataLoader.WORLDGEN_REGISTRIES);
        for (RegistryDataLoader.RegistryData<?> rd : RegistryDataLoader.WORLDGEN_REGISTRIES) bindTags(rm, wg, rd.key());
        Path tmp = Files.createTempDirectory("mine-chat-lm-shadow");
        LevelStorageSource.LevelStorageAccess acc = LevelStorageSource.createDefault(tmp).createAccess("shadow");
        StructureTemplateManager tm = new StructureTemplateManager(rm, acc, DataFixers.getDataFixer(), BuiltInRegistries.BLOCK.asLookup());
        return new ShadowWorld(seed, wg, rm, tm, null, tmp, acc);
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static void bindTags(MultiPackResourceManager rm, RegistryAccess wg, ResourceKey key) {
        Registry reg = wg.registryOrThrow(key);
        java.util.function.Function look = id -> reg.getHolder(ResourceKey.create(key, (ResourceLocation) id));
        TagLoader loader = new TagLoader(look, Registries.tagsDirPath(key));
        Map<ResourceLocation, Collection<Holder>> tags = loader.loadAndBuild(rm);
        Map<TagKey, List<Holder>> bound = new HashMap<>();
        tags.forEach((id, c) -> bound.put(TagKey.create(key, id), List.copyOf(c)));
        reg.bindTags((Map) bound);
    }

    public boolean live() { return server != null; }

    /** BiomeManager.obfuscateSeed(seed) == hashed; the only way callers learn anything about the seed. */
    public boolean matchesHashedSeed(long hashed) {
        return net.minecraft.world.level.biome.BiomeManager.obfuscateSeed(seed) == hashed;
    }

    /** Dimensions this shadow can simulate. */
    public List<String> dimensionIds() {
        List<String> out = new ArrayList<>();
        if (server != null) {
            for (var lvl : server.getAllLevels()) out.add(lvl.dimension().location().toString());
        } else {
            out.add("minecraft:overworld"); out.add("minecraft:the_nether"); out.add("minecraft:the_end");
        }
        return out;
    }

    /** @return null if the dimension does not exist here. */
    public Dim dim(String id) {
        return dims.computeIfAbsent(id, k -> Optional.ofNullable(buildDim(k))).orElse(null);
    }

    private Dim buildDim(String id) {
        ResourceLocation rl = ResourceLocation.tryParse(id);
        if (rl == null) return null;
        ChunkGenerator gen;
        LevelHeightAccessor h;
        if (server != null) {
            var level = server.getLevel(ResourceKey.create(Registries.DIMENSION, rl));
            if (level == null) return null;
            gen = level.getChunkSource().getGenerator();
            h = LevelHeightAccessor.create(level.getMinBuildHeight(), level.getHeight());
        } else {
            var presets = registries.registryOrThrow(Registries.WORLD_PRESET);
            var dimensions = presets.getOrThrow(WorldPresets.NORMAL).createWorldDimensions().dimensions();
            LevelStem stem = dimensions.get(ResourceKey.create(Registries.LEVEL_STEM, rl));
            if (stem == null) return null;
            gen = stem.generator();
            var dt = stem.type().value();
            h = LevelHeightAccessor.create(dt.minY(), dt.height());
        }
        RandomState rs = gen instanceof NoiseBasedChunkGenerator nb
                ? RandomState.create(nb.generatorSettings().value(), registries.lookupOrThrow(Registries.NOISE), seed)
                : RandomState.create(NoiseGeneratorSettings.dummy(), registries.lookupOrThrow(Registries.NOISE), seed);
        ChunkGeneratorStructureState st = gen.createState(registries.lookupOrThrow(Registries.STRUCTURE_SET), rs, seed);
        return new Dim(id, gen, gen.getBiomeSource(), rs, st, h);
    }

    /** Raw quart biome the generator would place (for the client-side consistency check). */
    public String noiseBiome(Dim d, int qx, int qy, int qz) {
        return d.biomes().getNoiseBiome(qx, qy, qz, d.random().sampler()).unwrapKey().map(k -> k.location().toString()).orElse("?");
    }

    public int surfaceY(Dim d, int x, int z) {
        return d.gen().getFirstOccupiedHeight(x, z, Heightmap.Types.WORLD_SURFACE_WG, d.height(), d.random());
    }

    int heightAt(Dim d, Heightmap.Types type, int x, int z) {
        return d.gen().getBaseHeight(x, z, type, d.height(), d.random());
    }

    NoiseColumn column(Dim d, int x, int z) { return d.gen().getBaseColumn(x, z, d.height(), d.random()); }
    BlockState baseBlock(Dim d, BlockPos p) { return column(d, p.getX(), p.getZ()).getBlock(p.getY()); }
    BiomeManager biomeManager(Dim d) {
        return new BiomeManager((x, y, z) -> d.biomes().getNoiseBiome(x, y, z, d.random().sampler()),
                BiomeManager.obfuscateSeed(seed));
    }

    WorldgenRandom featureRandom(BlockPos origin, int index, int step) {
        var random = new WorldgenRandom(new XoroshiroRandomSource(0L));
        long decorationSeed = random.setDecorationSeed(seed, origin.getX(), origin.getZ());
        random.setFeatureSeed(decorationSeed, index, step);
        return random;
    }

    BlockPos spawn(long deadline) {
        if (server != null) return server.getWorldData().overworldData().getSpawnPos();
        Dim d = dim("minecraft:overworld");
        ChunkPos center = new ChunkPos(d.random().sampler().findSpawnPosition());
        int x = center.getMiddleBlockX(), z = center.getMiddleBlockZ();
        int y = d.gen().getSpawnHeight(d.height());
        if (y < d.height().getMinBuildHeight()) y = heightAt(d, Heightmap.Types.WORLD_SURFACE_WG, x, z);
        // Match setInitialSpawn's chunk order and PlayerRespawnLogic's column order on base terrain.
        for (var p : BlockPos.spiralAround(new BlockPos(center.x, 0, center.z), 5, Direction.EAST, Direction.SOUTH)) {
            var chunk = new ChunkPos(p.getX(), p.getZ());
            for (int bx = chunk.getMinBlockX(); bx <= chunk.getMaxBlockX(); bx++)
                for (int bz = chunk.getMinBlockZ(); bz <= chunk.getMaxBlockZ(); bz++) {
                    if (System.nanoTime() >= deadline || Thread.currentThread().isInterrupted()) return null;
                    BlockPos pos = spawnInColumn(d, bx, bz);
                    if (pos != null) return pos;
                }
        }
        return new BlockPos(x, y, z);
    }

    private BlockPos spawnInColumn(Dim d, int x, int z) {
        int motion = heightAt(d, Heightmap.Types.MOTION_BLOCKING, x, z) - 1;
        if (motion < d.height().getMinBuildHeight()) return null;
        int surface = surfaceY(d, x, z);
        if (surface <= motion && surface > heightAt(d, Heightmap.Types.OCEAN_FLOOR_WG, x, z) - 1) return null;
        NoiseColumn terrain = column(d, x, z);
        for (int y = motion + 1; y >= d.height().getMinBuildHeight(); y--) {
            var state = terrain.getBlock(y);
            if (!state.getFluidState().isEmpty()) break;
            BlockPos pos = new BlockPos(x, y, z);
            if (Block.isFaceFull(state.getCollisionShape(EmptyBlockGetter.INSTANCE, pos), Direction.UP)) return pos.above();
        }
        return null;
    }
    public float[] climate(Dim d, int x, int y, int z) {
        var tp = d.random().sampler().sample(QuartPos.fromBlock(x), QuartPos.fromBlock(y), QuartPos.fromBlock(z));
        return new float[] {tp.temperature() / 10000f, tp.humidity() / 10000f, tp.continentalness() / 10000f,
                tp.erosion() / 10000f, tp.weirdness() / 10000f, tp.depth() / 10000f};
    }
    public boolean isSlimeChunk(int cx, int cz) { return WorldTools.isSlimeChunk(seed, cx, cz); }
    public record BiomeHit(BlockPos pos, ResourceLocation biome, boolean timedOut) {}
    public BiomeHit findBiome(Dim d, Set<Holder<net.minecraft.world.level.biome.Biome>> targets, BlockPos from, int radius, int vStep, long budgetNanos) {
        long deadline = budgetNanos <= 0 ? Long.MAX_VALUE : System.nanoTime() + budgetNanos;
        Set<Holder<net.minecraft.world.level.biome.Biome>> want = new HashSet<>();
        for (var h : d.biomes().possibleBiomes()) if (targets.contains(h)) want.add(h);
        if (want.isEmpty()) return new BiomeHit(null, null, false);
        int[] ys = vStep <= 0 ? new int[] {from.getY()}
                : net.minecraft.util.Mth.outFromOrigin(from.getY(), d.height().getMinBuildHeight() + 1, d.height().getMaxBuildHeight(), vStep).toArray();
        for (var p : BlockPos.spiralAround(BlockPos.ZERO, Math.floorDiv(radius, 32), Direction.EAST, Direction.SOUTH)) {
            if (Thread.currentThread().isInterrupted() || System.nanoTime() > deadline) return new BiomeHit(null, null, true);
            int x = from.getX() + p.getX() * 32, z = from.getZ() + p.getZ() * 32, qx = QuartPos.fromBlock(x), qz = QuartPos.fromBlock(z);
            for (int y : ys) {
                var b = d.biomes().getNoiseBiome(qx, QuartPos.fromBlock(y), qz, d.random().sampler());
                if (want.contains(b)) return new BiomeHit(new BlockPos(x, y, z), b.unwrapKey().map(ResourceKey::location).orElse(null), false);
            }
        }
        return new BiomeHit(null, null, false);
    }

    // ---- validity: exactly StructureCheck#canCreateStructure ----
    private boolean canCreate(Dim d, Structure s, ChunkPos cp) {
        return s.findValidGenerationPoint(new Structure.GenerationContext(registries, d.gen, d.biomes, d.random, templates, seed, cp, d.height, s.biomes()::contains)).isPresent();
    }

    /** ChunkGenerator#createStructures for one structure set at a chunk: which structure of the set is generated (or null). */
    private Holder<Structure> pickedStructure(Dim d, StructureSet set, ChunkPos cp) {
        var entries = set.structures();
        if (entries.size() == 1) {
            Structure s = entries.get(0).structure().value();
            return canCreate(d, s, cp) ? entries.get(0).structure() : null;
        }
        List<StructureSet.StructureSelectionEntry> list = new ArrayList<>(entries);
        WorldgenRandom r = new WorldgenRandom(new LegacyRandomSource(0L));
        r.setLargeFeatureSeed(seed, cp.x, cp.z);
        int total = 0;
        for (var e : list) total += e.weight();
        while (!list.isEmpty()) {
            int v = r.nextInt(total);
            int k = 0;
            for (var e : list) { v -= e.weight(); if (v < 0) break; k++; }
            var chosen = list.get(k);
            if (canCreate(d, chosen.structure().value(), cp)) return chosen.structure();
            list.remove(k);
            total -= chosen.weight();
        }
        return null;
    }

    private Holder<Structure> tryChunk(Dim d, StructurePlacement pl, Set<Holder<Structure>> targets, ChunkPos cp, int[] cnt) {
        cnt[0]++;
        if (!pl.isStructureChunk(d.state, cp.x, cp.z)) return null;   // frequency + exclusion zone (+ ring membership)
        for (Holder<StructureSet> hs : d.state.possibleStructureSets()) {
            if (hs.value().placement() != pl) continue;
            Holder<Structure> picked = pickedStructure(d, hs.value(), cp);
            if (picked != null && targets.contains(picked)) return picked;
        }
        return null;
    }

    public record Hit(BlockPos locatePos, ResourceLocation structure, ChunkPos chunk, double distance) {}
    public record SearchResult(List<Hit> hits, boolean timedOut, boolean interrupted, int candidates, long nanos, int radiusBlocks) {}

    static double horiz(BlockPos from, int x, int z) {
        double dx = x - from.getX(), dz = z - from.getZ();
        return Math.sqrt(dx * dx + dz * dz);
    }

    private record SeenKey(StructurePlacement placement, long chunk) {}

    /**
     * Truly nearest N (horizontal distance) within a block radius, wall-clock budget checked per candidate,
     * interruptible. Rings are scanned until no unvisited cell can beat the N-th best.
     */
    public SearchResult search(Dim d, Collection<Holder<Structure>> targets, BlockPos from, int maxRadiusBlocks, long budgetNanos, int limit) {
        long t0 = System.nanoTime();
        long deadline = budgetNanos <= 0 ? Long.MAX_VALUE : t0 + budgetNanos;
        Map<StructurePlacement, Set<Holder<Structure>>> by = new LinkedHashMap<>();
        for (Holder<Structure> h : targets) for (StructurePlacement p : d.state.getPlacementsForStructure(h)) by.computeIfAbsent(p, k -> new LinkedHashSet<>()).add(h);
        List<Hit> hits = new ArrayList<>();
        int[] cnt = {0};
        boolean timedOut = false, interrupted = false;
        Comparator<Hit> byDist = Comparator.comparingDouble(Hit::distance);
        rings:
        for (var e : by.entrySet()) {
            if (e.getKey() instanceof ConcentricRingsStructurePlacement cr) {
                List<ChunkPos> ring0 = d.state.getRingPositionsFor(cr);
                if (ring0 == null) continue;
                List<ChunkPos> ring = new ArrayList<>(ring0);
                ring.sort(Comparator.comparingDouble(cp -> horiz(from, cp.getMinBlockX() + 8, cp.getMinBlockZ() + 8)));
                int local = 0;
                double lastLocal = 0;
                for (ChunkPos cp : ring) {
                    double dist = horiz(from, cp.getMinBlockX() + 8, cp.getMinBlockZ() + 8);
                    if (local >= limit && dist - 24 > lastLocal) break;   // sorted by distance; 24 > center/corner offset
                    if (maxRadiusBlocks > 0 && dist > maxRadiusBlocks) continue;
                    if (Thread.currentThread().isInterrupted()) { interrupted = true; break rings; }
                    if (System.nanoTime() > deadline) { timedOut = true; break rings; }
                    Holder<Structure> f = tryChunk(d, cr, e.getValue(), cp, cnt);
                    if (f != null) {
                        BlockPos lp = cr.getLocatePos(cp);
                        hits.add(new Hit(lp, f.unwrapKey().get().location(), cp, horiz(from, lp.getX(), lp.getZ())));
                        local++;
                        if (local <= limit) lastLocal = dist;
                    }
                }
            }
        }
        int cx = SectionPos.blockToSectionCoord(from.getX()), cz = SectionPos.blockToSectionCoord(from.getZ());
        int maxRing = 0;
        for (var e : by.entrySet()) if (e.getKey() instanceof RandomSpreadStructurePlacement p)
            maxRing = Math.max(maxRing, maxRadiusBlocks <= 0 ? 100 : (int) Math.ceil(maxRadiusBlocks / (double) (p.spacing() * 16)) + 1);
        maxRing = Math.min(maxRing, 100);
        Set<SeenKey> seen = new HashSet<>();
        outer:
        for (int r = 0; r <= maxRing && !timedOut && !interrupted; r++) {
            boolean active = false;
            hits.sort(byDist);
            double cutoff = hits.size() >= limit ? hits.get(limit - 1).distance : Double.MAX_VALUE;
            for (var e : by.entrySet()) {
                if (!(e.getKey() instanceof RandomSpreadStructurePlacement p)) continue;
                int sp = p.spacing();
                if ((r - 1) * sp * 16.0 >= cutoff) continue;       // nothing in this ring can beat the current top-N
                if (maxRadiusBlocks > 0 && (r - 1) * sp * 16.0 > maxRadiusBlocks) continue;
                active = true;
                for (int dx = -r; dx <= r; dx++) {
                    boolean ex = dx == -r || dx == r;
                    for (int dz = -r; dz <= r; dz++) {
                        boolean ez = dz == -r || dz == r;
                        if (!ex && !ez) continue;
                        if (Thread.currentThread().isInterrupted()) { interrupted = true; break outer; }
                        if (System.nanoTime() > deadline) { timedOut = true; break outer; }
                        ChunkPos cand = p.getPotentialStructureChunk(seed, cx + sp * dx, cz + sp * dz);
                        BlockPos lp = p.getLocatePos(cand);
                        double dc = horiz(from, lp.getX(), lp.getZ());
                        if (dc >= cutoff) continue;                  // cheap prune: position is known before validity
                        if (maxRadiusBlocks > 0 && dc > maxRadiusBlocks) continue;
                        if (!seen.add(new SeenKey(p, cand.toLong()))) continue;
                        Holder<Structure> f = tryChunk(d, p, e.getValue(), cand, cnt);
                        if (f != null) {
                            hits.add(new Hit(lp, f.unwrapKey().get().location(), cand, dc));
                            hits.sort(byDist);
                            cutoff = hits.size() >= limit ? hits.get(limit - 1).distance : Double.MAX_VALUE;
                        }
                    }
                }
            }
            if (!active) break;
        }
        hits.sort(byDist);
        List<Hit> top = hits.size() > limit ? new ArrayList<>(hits.subList(0, limit)) : hits;
        return new SearchResult(top, timedOut, interrupted, cnt[0], System.nanoTime() - t0, maxRadiusBlocks);
    }

    @Override public void close() {
        if (server != null) return;
        try { if (resources instanceof AutoCloseable c) c.close(); } catch (Exception ignored) {}
        try { if (access != null) access.close(); } catch (Exception ignored) {}
        for (FileSystem fs : fileSystems) try { fs.close(); } catch (Exception ignored) {}
        if (tmp != null) {
            try (var walk = Files.walk(tmp)) {
                walk.sorted(Comparator.reverseOrder()).forEach(p -> { try { Files.deleteIfExists(p); } catch (Exception ignored) {} });
            } catch (Exception ignored) {}
        }
    }
}
