package lunchtime.ai;

import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.RandomSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.npc.Villager;
import net.minecraft.world.entity.npc.VillagerData;
import net.minecraft.world.entity.npc.VillagerTrades;
import net.minecraft.world.entity.npc.WanderingTrader;
import net.minecraft.world.flag.FeatureFlags;
import net.minecraft.world.item.ItemStack;

/** Snapshot of offers sampled from the server's effective listing factories. */
final class KbTradeRoutes {
    private static volatile Map<String, List<KbObtain.Route>> routes = Map.of();

    private KbTradeRoutes() {}

    static List<KbObtain.Route> forItem(String id) {
        return routes.getOrDefault(id, List.of());
    }

    static void clear() {
        routes = Map.of();
    }

    static void read(ServerLevel level) {
        Map<String, Set<KbObtain.Route>> found = new HashMap<>();
        RandomSource random = RandomSource.create(0);
        Villager villager = EntityType.VILLAGER.create(level);
        if (villager != null) {
            boolean rebalance = level.enabledFeatures().contains(FeatureFlags.TRADE_REBALANCE);
            VillagerTrades.TRADES.forEach((profession, regular) -> {
                var tiers = rebalance ? VillagerTrades.EXPERIMENTAL_TRADES.getOrDefault(profession, regular) : regular;
                String source = BuiltInRegistries.VILLAGER_PROFESSION.getKey(profession).toString();
                tiers.forEach((tier, listings) -> {
                    villager.setVillagerData(new VillagerData(villager.getVillagerData().getType(), profession, tier));
                    sample(found, villager, listings, source, "村民等級 " + tier, random);
                });
            });
        }
        WanderingTrader trader = EntityType.WANDERING_TRADER.create(level);
        if (trader != null) {
            if (level.enabledFeatures().contains(FeatureFlags.TRADE_REBALANCE)) {
                var pools = VillagerTrades.EXPERIMENTAL_WANDERING_TRADER_TRADES;
                for (int pool = 0; pool < pools.size(); pool++)
                    sample(found, trader, pools.get(pool).getLeft(), "minecraft:wandering_trader", "實驗交易池 " + (pool + 1), random);
            } else VillagerTrades.WANDERING_TRADER_TRADES.forEach((pool, listings) ->
                    sample(found, trader, listings, "minecraft:wandering_trader", "交易池 " + pool, random));
        }
        Map<String, List<KbObtain.Route>> snapshot = new HashMap<>();
        found.forEach((id, offers) -> snapshot.put(id, offers.stream().sorted(KbObtain.Route.ORDER).toList()));
        routes = Map.copyOf(snapshot);
    }

    private static void sample(Map<String, Set<KbObtain.Route>> found, Entity merchant,
                               VillagerTrades.ItemListing[] listings, String source, String tier, RandomSource random) {
        for (VillagerTrades.ItemListing listing : listings) {
            try {
                // Vanilla exploration-map factories locate structures and allocate persistent map IDs.
                if (listing.getClass().getEnclosingClass() == VillagerTrades.class
                        && List.of("TreasureMapForEmeralds", "C_1133_").contains(listing.getClass().getSimpleName())) continue;
                var offer = listing.getOffer(merchant, random);
                if (offer == null || offer.getResult().isEmpty()) continue;
                String cost = stack(offer.getBaseCostA());
                if (!offer.getCostB().isEmpty()) cost += " + " + stack(offer.getCostB());
                KbObtain.Route route = new KbObtain.Route("trade", source, null,
                        List.of(tier, "樣本基礎價格 " + cost, "換得 " + stack(offer.getResult())));
                found.computeIfAbsent(itemId(offer.getResult()), key -> new LinkedHashSet<>()).add(route);
            } catch (RuntimeException e) {
                LunchtimeAi.LOGGER.debug("[lunchtime-ai] could not sample a trade for {}", source, e);
            }
        }
    }

    private static String stack(ItemStack stack) {
        return stack.getCount() + " × " + itemId(stack);
    }

    private static String itemId(ItemStack stack) {
        return BuiltInRegistries.ITEM.getKey(stack.getItem()).toString();
    }
}
