package minechatlm.locate;

import com.google.gson.*;
import java.util.*;
import java.util.concurrent.TimeUnit;
import minechatlm.*;
import net.minecraft.core.*;
import net.minecraft.core.registries.Registries;
import net.minecraft.tags.TagKey;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.biome.Biome;

final class BiomeTools {
    private BiomeTools() {}
    static JsonObject dispatch(String tool, JsonObject args, ShadowWorld world, ActiveAsk.Info ask, JsonObject identity, long budgetMs) {
        JsonObject a = args == null ? new JsonObject() : args;
        return switch (tool) {
            case "locate_biome" -> locateBiome(a, world, ask, identity, budgetMs);
            case "world_info" -> worldInfo(a, world, ask, identity);
            case "slime_chunks" -> slimeChunks(a, world, ask, identity);
            default -> StructureService.err("unknown tool: " + tool);
        };
    }
    static int[] origin(JsonObject a, ActiveAsk.Info ask, JsonObject identity) {
        String kx = StructureTools.has(a, "x") ? "x" : "from_x", kz = StructureTools.has(a, "z") ? "z" : "from_z";
        if (StructureTools.has(a, kx) && StructureTools.has(a, kz)) {
            identity.addProperty("from_source", "args");
            return new int[] {coordinate(a, kx, 0), coordinate(a, kz, 0)};
        }
        if (ask == null) return null;
        identity.addProperty("from_source", "active_ask");
        return new int[] {ask.x(), ask.z()};
    }
    static int coordinate(JsonObject a, String key, int fallback) {
        return StructureTools.has(a, key) ? (int) Math.floor(a.get(key).getAsDouble()) : fallback;
    }
    static String dim(JsonObject a, ActiveAsk.Info ask) {
        return StructureTools.has(a, "dimension") ? StructureTools.normDim(StructureTools.str(a, "dimension"))
                : ask != null && !ask.dimension().isBlank() ? ask.dimension() : "minecraft:overworld";
    }
    private static JsonObject locateBiome(JsonObject a, ShadowWorld world, ActiveAsk.Info ask, JsonObject id, long budgetMs) {
        String q = StructureTools.str(a, "biome").isBlank() ? StructureTools.str(a, "query") : StructureTools.str(a, "biome");
        int[] xz = origin(a, ask, id);
        if (xz == null) return StructureService.err("缺少座標（請帶 x、z 或在遊戲內發問）。");
        Registry<Biome> reg = world.registries.registryOrThrow(Registries.BIOME);
        List<String> allIds = new ArrayList<>();
        Map<String, Holder<Biome>> holders = new LinkedHashMap<>();
        Map<String, List<String>> tags = new HashMap<>();
        for (var h : reg.holders().toList()) {
            String bid = h.key().location().toString();
            allIds.add(bid); holders.put(bid, h);
            h.tags().map(TagKey::location).forEach(t -> tags.computeIfAbsent(t.toString(), k -> new ArrayList<>()).add(bid));
        }
        List<String> matched = WorldTools.resolveBiome(q, allIds, tags, KbTools.languages());
        if (matched.isEmpty()) return StructureService.err("找不到符合「" + q + "」的生態域。");
        String dim = dim(a, ask);
        ShadowWorld.Dim d = world.dim(dim);
        if (d == null) return StructureService.err("這個維度（" + dim + "）無法模擬。");
        Set<Holder<Biome>> targets = new LinkedHashSet<>();
        for (String m : matched) if (holders.containsKey(m)) targets.add(holders.get(m));
        WorldTools.YSpec ys = WorldTools.parseY(StructureTools.str(a, "y"));
        int startY = "surface".equals(ys.mode()) ? world.surfaceY(d, xz[0], xz[1]) : "underground".equals(ys.mode()) ? (ask != null ? ask.y() : 0) : ys.y();
        int radius = Math.max(32, Math.min(30000, StructureTools.has(a, "radius") ? a.get("radius").getAsInt() : 6400));
        var hit = world.findBiome(d, targets, new BlockPos(xz[0], startY, xz[1]), radius, "underground".equals(ys.mode()) ? 64 : 0, TimeUnit.MILLISECONDS.toNanos(budgetMs));
        JsonObject out = new JsonObject();
        out.addProperty("ok", true); out.addProperty("query", q); out.addProperty("dimension", dim);
        out.addProperty("y_mode", ys.mode()); out.addProperty("y", hit.pos() != null ? hit.pos().getY() : startY);
        out.addProperty("world_source", world.live() ? "server" : "local"); out.addProperty("timed_out", hit.timedOut());
        if (hit.pos() == null) { out.addProperty("found", false); return out; }
        String bid = hit.biome().toString();
        double dx = hit.pos().getX() - xz[0], dz = hit.pos().getZ() - xz[1];
        out.addProperty("found", true); out.addProperty("id", bid); out.addProperty("name", WorldTools.biomeName(bid, KbTools.languages()));
        out.addProperty("x", hit.pos().getX()); out.addProperty("z", hit.pos().getZ());
        out.addProperty("distance", (int) Math.floor(Math.sqrt(dx * dx + dz * dz))); out.addProperty("direction", StructureTools.direction(dx, dz));
        return out;
    }
    private static JsonObject worldInfo(JsonObject a, ShadowWorld world, ActiveAsk.Info ask, JsonObject id) {
        int[] xz = origin(a, ask, id);
        if (xz == null) return StructureService.err("缺少 x、z 座標。");
        String dim = dim(a, ask);
        ShadowWorld.Dim d = world.dim(dim);
        if (d == null) return StructureService.err("這個維度（" + dim + "）無法模擬。");
        int surfY = world.surfaceY(d, xz[0], xz[1]);
        WorldTools.YSpec ys = WorldTools.parseY(StructureTools.str(a, "y"));
        int y = "surface".equals(ys.mode()) ? surfY : "underground".equals(ys.mode()) ? (ask != null ? ask.y() : 0) : ys.y();
        var biome = d.biomes().getNoiseBiome(QuartPos.fromBlock(xz[0]), QuartPos.fromBlock(y),
                QuartPos.fromBlock(xz[1]), d.random().sampler());
        String bid = biome.unwrapKey().map(key -> key.location().toString()).orElse("?");
        float[] c = world.climate(d, xz[0], y, xz[1]);
        JsonObject out = new JsonObject(), cl = new JsonObject();
        out.addProperty("ok", true); out.addProperty("dimension", dim); out.addProperty("x", xz[0]); out.addProperty("y", y); out.addProperty("z", xz[1]);
        out.addProperty("surface_y", surfY); out.addProperty("biome_id", bid); out.addProperty("biome_name", WorldTools.biomeName(bid, KbTools.languages()));
        cl.addProperty("temperature", biome.value().getBaseTemperature()); cl.addProperty("humidity", c[1]); cl.addProperty("continentalness", c[2]);
        cl.addProperty("erosion", c[3]); cl.addProperty("weirdness", c[4]); cl.addProperty("depth", c[5]);
        out.add("climate", cl); out.addProperty("world_source", world.live() ? "server" : "local");
        return out;
    }
    private static JsonObject slimeChunks(JsonObject a, ShadowWorld world, ActiveAsk.Info ask, JsonObject id) {
        int[] xz = origin(a, ask, id);
        if (xz == null) return StructureService.err("缺少座標（請帶 x、z 或在遊戲內發問）。");
        int count = Math.max(1, Math.min(20, StructureTools.has(a, "count") ? a.get("count").getAsInt() : 5));
        int cx0 = SectionPos.blockToSectionCoord(xz[0]), cz0 = SectionPos.blockToSectionCoord(xz[1]);
        JsonObject out = new JsonObject();
        out.addProperty("ok", true); out.addProperty("dimension", "minecraft:overworld");
        out.addProperty("x", xz[0]); out.addProperty("z", xz[1]); out.addProperty("chunk_x", cx0); out.addProperty("chunk_z", cz0);
        out.addProperty("is_slime_chunk", world.isSlimeChunk(cx0, cz0)); out.addProperty("world_source", world.live() ? "server" : "local");
        List<ChunkPos> found = new ArrayList<>();
        for (int r = 0; r <= 32 && found.size() < count * 3; r++)
            for (int dx = -r; dx <= r; dx++) for (int dz = -r; dz <= r; dz++)
                if ((Math.abs(dx) == r || Math.abs(dz) == r) && world.isSlimeChunk(cx0 + dx, cz0 + dz)) found.add(new ChunkPos(cx0 + dx, cz0 + dz));
        found.sort(Comparator.comparingDouble(cp -> ShadowWorld.horiz(new BlockPos(xz[0], 0, xz[1]), cp.getMiddleBlockX(), cp.getMiddleBlockZ())));
        JsonArray arr = new JsonArray();
        for (int i = 0; i < Math.min(count, found.size()); i++) {
            ChunkPos cp = found.get(i);
            JsonObject c = new JsonObject();
            double dx = cp.getMiddleBlockX() - xz[0], dz = cp.getMiddleBlockZ() - xz[1];
            c.addProperty("chunk_x", cp.x); c.addProperty("chunk_z", cp.z); c.addProperty("x", cp.getMiddleBlockX()); c.addProperty("z", cp.getMiddleBlockZ());
            c.addProperty("distance", (int) Math.floor(Math.sqrt(dx * dx + dz * dz))); c.addProperty("direction", StructureTools.direction(dx, dz));
            arr.add(c);
        }
        out.add("chunks", arr);
        return out;
    }
}
