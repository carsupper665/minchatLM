package minechatlm;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import java.util.HashMap;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.CompletionException;
import java.util.concurrent.TimeUnit;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.util.RandomSource;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.enchantment.Enchantment;
import net.minecraft.world.level.storage.loot.LootParams;
import net.minecraft.world.level.storage.loot.LootTable;
import net.minecraft.world.level.storage.loot.parameters.LootContextParam;
import net.minecraft.world.level.storage.loot.parameters.LootContextParamSet;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.common.util.FakePlayer;
import net.neoforged.neoforge.common.util.FakePlayerFactory;

import static net.minecraft.world.level.storage.loot.parameters.LootContextParams.*;

final class LootChances {
    private static final Object FAKE_PLAYER_LOCK = new Object();

    static void estimate(JsonObject out, MinecraftServer server, Registry<Enchantment> registry,
                         String table, String tool, JsonElement enchantments, int samples) {
        var id = EnchantCheck.id(table);
        var tables = server.reloadableRegistries();
        if (!tables.getKeys(Registries.LOOT_TABLE).contains(id)) {
            throw new IllegalArgumentException("unknown loot table: " + id);
        }
        var key = ResourceKey.create(Registries.LOOT_TABLE, id);
        var loot = tables.getLootTable(key);
        var stack = tool.isBlank() ? ItemStack.EMPTY : EnchantCheck.itemStack(tool);
        var applied = new JsonObject();
        if (enchantments != null && !enchantments.isJsonNull()) {
            if (tool.isBlank()) throw new IllegalArgumentException("enchantments require a tool");
            if (!enchantments.isJsonObject()) throw new IllegalArgumentException("enchantments must be an object");
            for (var entry : enchantments.getAsJsonObject().entrySet()) {
                var holder = EnchantCheck.enchantment(registry, entry.getKey());
                int level = entry.getValue().getAsInt();
                stack.enchant(holder, level);
                applied.addProperty(holder.key().location().toString(), stack.getEnchantments().getLevel(holder));
            }
        }

        var world = server.overworld();
        var set = loot.getParamSet();
        var params = new LootParams.Builder(world);
        var origin = Vec3.atCenterOf(world.getSharedSpawnPos());
        supply(params, set, ORIGIN, origin);
        supply(params, set, TOOL, stack);
        if (set.getAllowed().contains(BLOCK_STATE)) {
            BuiltInRegistries.BLOCK.stream().filter(block -> key.equals(block.getLootTable())).findFirst()
                    .ifPresent(block -> params.withParameter(BLOCK_STATE, block.defaultBlockState()));
        }
        EntityType<?> victim = set.getAllowed().contains(THIS_ENTITY) ? BuiltInRegistries.ENTITY_TYPE.stream()
                .filter(type -> key.equals(type.getDefaultLootTable())).findFirst().orElse(null) : null;
        var stats = victim == null ? sample(loot, params.create(set), samples)
                : sampleEntity(server, loot, params, origin, victim, stack, samples);
        out.addProperty("table", id.toString());
        out.addProperty("samples", stats.draws);
        out.addProperty("timed_out", stats.draws < samples);
        out.addProperty("tool", tool.isBlank() ? null : EnchantCheck.id(tool).toString());
        out.add("enchantments", applied);
        out.add("items", stats.results());
        out.addProperty("note", "統計估計值");
    }

    private static Statistics sampleEntity(MinecraftServer server, LootTable loot, LootParams.Builder params,
                                           Vec3 origin, EntityType<?> victim, ItemStack tool, int samples) {
        // The factory shares this player between calls, so keep its hand set for one sample run at a time.
        synchronized (FAKE_PLAYER_LOCK) {
            EntityContext context;
            try {
                context = server.submit(() -> {
                    var world = server.overworld();
                    var entity = victim.create(world);
                    if (entity != null) entity.setPos(origin);
                    var player = FakePlayerFactory.getMinecraft(world);
                    var set = loot.getParamSet();
                    supply(params, set, THIS_ENTITY, entity);
                    supply(params, set, LAST_DAMAGE_PLAYER, player);
                    supply(params, set, ATTACKING_ENTITY, player);
                    supply(params, set, DAMAGE_SOURCE, world.damageSources().playerAttack(player));
                    var built = params.create(set);
                    var previous = player.getMainHandItem();
                    player.setItemInHand(InteractionHand.MAIN_HAND, tool);
                    return new EntityContext(built, player, previous);
                }).join();
            } catch (CompletionException e) {
                if (e.getCause() instanceof IllegalArgumentException invalid) throw invalid;
                throw e;
            }
            try {
                return sample(loot, context.params(), samples);
            } finally {
                server.submit(() -> context.player().setItemInHand(InteractionHand.MAIN_HAND, context.previous())).join();
            }
        }
    }

    private static <T> void supply(LootParams.Builder params, LootContextParamSet set,
                                   LootContextParam<T> param, T value) {
        if (set.getAllowed().contains(param)) params.withOptionalParameter(param, value);
    }

    private static Statistics sample(LootTable loot, LootParams params, int samples) {
        var random = RandomSource.create();
        var stats = new Statistics();
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2);
        while (stats.draws < samples && System.nanoTime() - deadline < 0) {
            var counts = new HashMap<String, Integer>();
            for (var stack : loot.getRandomItems(params, random)) {
                if (!stack.isEmpty()) counts.merge(BuiltInRegistries.ITEM.getKey(stack.getItem()).toString(),
                        stack.getCount(), Integer::sum);
            }
            stats.record(counts);
        }
        return stats;
    }

    private record EntityContext(LootParams params, FakePlayer player, ItemStack previous) {}

    static final class Statistics {
        private final Map<String, ItemCounts> items = new TreeMap<>();
        private int draws;

        void record(Map<String, Integer> counts) {
            draws++;
            counts.forEach((id, count) -> items.computeIfAbsent(id, ignored -> new ItemCounts()).record(count));
        }

        JsonArray results() {
            var results = new JsonArray();
            items.forEach((id, counts) -> {
                var row = new JsonObject();
                row.addProperty("id", id);
                row.addProperty("probability", (double) counts.hits / draws);
                row.addProperty("average", (double) counts.total / draws);
                row.addProperty("min", counts.hits == draws ? counts.min : 0);
                row.addProperty("max", counts.max);
                results.add(row);
            });
            return results;
        }
    }

    private static final class ItemCounts {
        private int hits;
        private long total;
        private int min = Integer.MAX_VALUE;
        private int max;

        void record(int count) {
            hits++;
            total += count;
            min = Math.min(min, count);
            max = Math.max(max, count);
        }
    }
}
