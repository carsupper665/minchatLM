package minechatlm;

import java.util.Map;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.npc.VillagerData;
import net.minecraft.world.entity.npc.VillagerTrades;
import net.minecraft.world.item.ItemStack;

final class MinecraftTradeSnapshot {
    static void start(ServerLevel world) {
        TradeSnapshot.start(2000, snapshot -> {
            var villager = EntityType.VILLAGER.create(world);
            for (var profession : VillagerTrades.TRADES.entrySet()) {
                String source = BuiltInRegistries.VILLAGER_PROFESSION.getKey(profession.getKey()).toString();
                for (var level : profession.getValue().entrySet()) {
                    villager.setVillagerData(new VillagerData(villager.getVillagerData().getType(), profession.getKey(), level.getKey()));
                    if (!sample(snapshot, source, villager, level)) return;
                }
            }
            var wanderer = EntityType.WANDERING_TRADER.create(world);
            for (var pool : VillagerTrades.WANDERING_TRADER_TRADES.entrySet()) {
                if (!sample(snapshot, "wandering_trader", wanderer, pool)) return;
            }
        });
    }
    private static boolean sample(TradeSnapshot snapshot, String source, Entity merchant,
                                  Map.Entry<Integer, VillagerTrades.ItemListing[]> pool) {
        for (var listing : pool.getValue()) {
            if (!snapshot.sample(source, pool.getKey(), () -> {
                if (listing.getClass().getName().equals(VillagerTrades.class.getName() + "$TreasureMapForEmeralds")) return null;
                var offer = listing.getOffer(merchant, merchant.getRandom());
                if (offer == null || offer.getResult().isEmpty()) return null;
                String price = payment(offer.getBaseCostA());
                var second = offer.getCostB();
                if (!second.isEmpty()) price += " + " + payment(second);
                return new TradeSnapshot.Offer(BuiltInRegistries.ITEM.getKey(offer.getResult().getItem()).toString(), price);
            })) return false;
        }
        return true;
    }
    private static String payment(ItemStack stack) {
        return stack.getCount() + " " + BuiltInRegistries.ITEM.getKey(stack.getItem());
    }
}
