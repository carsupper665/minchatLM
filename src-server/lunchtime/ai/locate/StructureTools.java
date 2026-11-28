package lunchtime.ai.locate;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import java.util.*;
import java.util.concurrent.TimeUnit;
import lunchtime.ai.ActiveAsk;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.world.level.levelgen.structure.Structure;

/**
 * The AI-callable structure tools (KbTools style: JsonObject in/out, "ok", "source", namespace/mod fields).
 * <pre>
 *   locate_structure {query, dimension?, from_x?, from_z?, max_radius?, count?, all?}
 *   list_structures  {query?}
 * </pre>
 * Output never contains the world seed.
 */
public final class StructureTools {
    public static final int DEFAULT_RADIUS = 8000;
    public static final int MAX_RADIUS = 30000;
    public static final int MAX_COUNT = 5;

    private StructureTools() {}

    static JsonObject dispatch(String name, JsonObject args, StructureCatalog catalog, ShadowWorld world,
                               ActiveAsk.Info ask, JsonObject identity, long budgetMs) {
        if (args == null) args = new JsonObject();
        String raw = name == null ? "" : name.trim();
        int sep = raw.lastIndexOf("__");
        String n = sep >= 0 ? raw.substring(sep + 2) : raw;
        return switch (n) {
            case "locate_structure" -> locate(args, catalog, world, ask, identity, budgetMs);
            case "list_structures" -> list(args, catalog);
            default -> StructureService.err("unknown tool: " + name);
        };
    }

    static JsonObject locate(JsonObject a, StructureCatalog catalog, ShadowWorld world, ActiveAsk.Info ask,
                             JsonObject identity, long budgetMs) {
        String q = str(a, "query");
        StructureCatalog.Resolution res = catalog.resolve(q);
        JsonObject out = new JsonObject();
        out.addProperty("ok", true);
        out.addProperty("query", q);
        out.addProperty("resolution", res.kind());
        if (res.groupTag() != null) out.addProperty("group", res.groupTag());
        out.add("resolved", entries(res.entries(), 12));
        if (res.entries().isEmpty()) {
            out.addProperty("ok", false);
            out.addProperty("error", "找不到符合「" + q + "」的結構；請呼叫 list_structures 看這個世界有哪些結構，或問玩家指的是哪個。");
            return out;
        }
        if (res.kind().equals("ambiguous") && !bool(a, "all")) {
            out.addProperty("needs_clarification", true);
            out.addProperty("hint", "多個結構符合這個名字：請先問玩家是哪一個（列出 name 與 mod），或用 all=true 全部一起找。");
            return out;
        }

        // ---- where from: explicit args win, else the in-flight ask's player (ActiveAsk) ----
        boolean hasX = has(a, "from_x"), hasZ = has(a, "from_z");
        String dim;
        int fx, fz;
        if (hasX && hasZ) {
            fx = (int) Math.floor(a.get("from_x").getAsDouble());
            fz = (int) Math.floor(a.get("from_z").getAsDouble());
            dim = has(a, "dimension") ? normDim(str(a, "dimension")) : ask != null && !ask.dimension().isBlank() ? ask.dimension() : "minecraft:overworld";
            identity.addProperty("from_source", "args");
        } else if (ask != null) {
            fx = ask.x(); fz = ask.z();
            dim = ask.dimension().isBlank() ? "minecraft:overworld" : ask.dimension();
            if (has(a, "dimension") && !normDim(str(a, "dimension")).equals(dim)) {
                // model asked for another dimension without coordinates: convert the player's position
                String want = normDim(str(a, "dimension"));
                double sc = scale(dim, want);
                fx = (int) Math.floor(fx * sc); fz = (int) Math.floor(fz * sc);
                dim = want;
            }
            identity.addProperty("from_source", "active_ask");
        } else {
            out.addProperty("ok", false);
            out.addProperty("error", "不知道是哪位玩家在問（目前沒有進行中的提問）。請帶 dimension、from_x、from_z（玩家座標在提示的【遊戲狀態】裡）。");
            return out;
        }
        out.add("identity", identity);
        int radius = Math.max(16, Math.min(MAX_RADIUS, has(a, "max_radius") ? a.get("max_radius").getAsInt() : DEFAULT_RADIUS));
        int count = Math.max(1, Math.min(MAX_COUNT, has(a, "count") ? a.get("count").getAsInt() : 1));
        JsonArray notes = new JsonArray();

        List<StructureCatalog.Entry> inDim = new ArrayList<>();
        for (var e : res.entries()) if (e.dimensions().contains(dim)) inDim.add(e);
        if (inDim.isEmpty()) {
            String other = null;
            for (var e : res.entries()) if (!e.dimensions().isEmpty()) { other = e.dimensions().get(0); break; }
            if (other == null) {
                out.addProperty("ok", false);
                out.addProperty("error", "「" + res.entries().get(0).zhName() + "」不會在這個世界的任何維度生成（可能需要別的模組的生態域或維度）。");
                return out;
            }
            double sc = scale(dim, other);
            int nx = (int) Math.floor(fx * sc), nz = (int) Math.floor(fz * sc);
            notes.add("玩家在 " + dim + "，但這個結構只在 " + other + " 生成；已換算座標從 (" + nx + ", " + nz + ") 搜尋"
                    + (sc == 1 ? "（這兩個維度沒有座標比例關係，僅以相同數字為起點）" : sc < 1 ? "（主世界 ÷8）" : "（地獄 ×8）") + "。");
            fx = nx; fz = nz; dim = other;
            for (var e : res.entries()) if (e.dimensions().contains(dim)) inDim.add(e);
        }
        ShadowWorld.Dim d = world.dim(dim);
        if (d == null) {
            out.addProperty("ok", false);
            out.addProperty("error", "這個維度（" + dim + "）無法模擬" + (world.live() ? "" : "：本地模式只支援主世界、地獄、終界") + "。");
            return out;
        }
        List<Holder<Structure>> targets = new ArrayList<>();
        Map<String, StructureCatalog.Entry> byId = new HashMap<>();
        for (var e : inDim) { targets.add(e.holder()); byId.put(e.id().toString(), e); }
        ShadowWorld.SearchResult sr = world.search(d, targets, new BlockPos(fx, 64, fz), radius, TimeUnit.MILLISECONDS.toNanos(budgetMs), count);
        out.addProperty("dimension", dim);
        JsonObject from = new JsonObject(); from.addProperty("x", fx); from.addProperty("z", fz); out.add("from", from);
        out.addProperty("searched_radius_blocks", radius);
        out.addProperty("timed_out", sr.timedOut() || sr.interrupted());
        out.addProperty("search_ms", sr.nanos() / 1_000_000);
        out.addProperty("source", world.live()
                ? "worldgen-simulation of this server's world (same placement + biome + terrain checks as /locate; seed not exposed)"
                : "worldgen-simulation on this client from the verified world seed + local mod data (seed not exposed)");
        JsonArray results = new JsonArray();
        int rank = 1;
        for (var h : sr.hits()) {
            var e = byId.get(h.structure().toString());
            JsonObject r = new JsonObject();
            r.addProperty("rank", rank++);
            r.addProperty("id", h.structure().toString());
            r.addProperty("name", e != null ? e.zhName() : h.structure().toString());
            r.addProperty("namespace", h.structure().getNamespace());
            if (e != null) r.addProperty("mod", e.modName());
            r.addProperty("x", h.locatePos().getX());
            r.addProperty("z", h.locatePos().getZ());
            double dx = h.locatePos().getX() - fx, dz = h.locatePos().getZ() - fz;
            r.addProperty("distance", (int) Math.floor(Math.sqrt(dx * dx + dz * dz)));   // same rounding as /locate
            r.addProperty("direction", direction(dx, dz));
            r.addProperty("accuracy", "exact_start_chunk");
            r.addProperty("source", "structure:" + h.structure());
            results.add(r);
        }
        out.add("results", results);
        if (results.isEmpty()) {
            notes.add(sr.timedOut() || sr.interrupted()
                    ? "搜尋時間用完（" + budgetMs + " ms）還沒找到；沒找到不代表不存在，可縮小 max_radius 或換個起點再試。"
                    : radius + " 格內沒有。");
        } else if (sr.timedOut()) {
            notes.add("搜尋時間用完，結果可能不是最近的。");
        }
        notes.add("distance 是水平距離；x/z 是結構起點區塊的角落（與 /locate 相同），實際建築可能延伸約 ±100 格；Y 無法從演算法得知。");
        out.add("notes", notes);
        return out;
    }

    static JsonObject list(JsonObject a, StructureCatalog catalog) {
        String q = str(a, "query");
        List<StructureCatalog.Entry> es = new ArrayList<>();
        String kind = "all";
        if (q.isBlank()) es.addAll(catalog.all());
        else { var r = catalog.resolve(q); es.addAll(r.entries()); kind = r.kind(); }
        JsonObject out = new JsonObject();
        out.addProperty("ok", true);
        if (!q.isBlank()) { out.addProperty("query", q); out.addProperty("resolution", kind); }
        out.addProperty("count", es.size());
        out.add("structures", entries(es, 80));
        out.addProperty("note", "dimensions 為空 = 這個世界不會生成。名稱：原版沒有官方結構語言鍵，中文名部分取自地圖／進度譯名，部分為手寫；模組結構顯示為「模組名：Path」。");
        return out;
    }

    static JsonArray entries(List<StructureCatalog.Entry> es, int cap) {
        JsonArray arr = new JsonArray();
        int n = 0;
        for (var e : es) {
            if (n++ >= cap) break;
            JsonObject o = new JsonObject();
            o.addProperty("id", e.id().toString());
            o.addProperty("name", e.zhName());
            o.addProperty("namespace", e.modId());
            o.addProperty("mod", e.modName());
            JsonArray dims = new JsonArray(); e.dimensions().forEach(dims::add); o.add("dimensions", dims);
            arr.add(o);
        }
        return arr;
    }

    static String normDim(String d) {
        String s = d == null ? "" : d.trim().toLowerCase(Locale.ROOT);
        return switch (s) {
            case "", "overworld", "主世界" -> "minecraft:overworld";
            case "nether", "the_nether", "地獄", "下界" -> "minecraft:the_nether";
            case "end", "the_end", "終界", "末地" -> "minecraft:the_end";
            default -> s.contains(":") ? s : "minecraft:" + s;
        };
    }

    static double scale(String fromDim, String toDim) {
        boolean fo = fromDim.endsWith(":overworld"), fn = fromDim.endsWith(":the_nether");
        boolean to = toDim.endsWith(":overworld"), tn = toDim.endsWith(":the_nether");
        if (fo && tn) return 0.125;
        if (fn && to) return 8;
        return 1;
    }

    static String direction(double dx, double dz) {
        if (Math.abs(dx) < 1 && Math.abs(dz) < 1) return "就在這裡";
        double ang = Math.toDegrees(Math.atan2(dx, -dz));      // 0 = north (-Z), 90 = east (+X)
        if (ang < 0) ang += 360;
        String[] names = {"北", "東北", "東", "東南", "南", "西南", "西", "西北"};
        return names[(int) Math.round(ang / 45.0) % 8];
    }

    static boolean has(JsonObject o, String k) { return o.has(k) && !o.get(k).isJsonNull() && !(o.get(k).isJsonPrimitive() && o.get(k).getAsString().isBlank()); }
    static String str(JsonObject o, String k) { return has(o, k) ? o.get(k).getAsString() : ""; }
    static boolean bool(JsonObject o, String k) { try { return has(o, k) && o.get(k).getAsBoolean(); } catch (Exception e) { return false; } }
}
