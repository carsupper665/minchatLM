package minechatlm;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import net.minecraft.core.Holder;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.tags.EnchantmentTags;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.enchantment.Enchantment;
import net.neoforged.neoforge.common.extensions.IItemStackExtension;

final class EnchantCheck {
    static JsonArray check(Registry<Enchantment> registry, String item, String enchantment) {
        var stack = IItemStackExtension.class.cast(itemStack(item)); // NeoForge adds this interface at runtime.
        var all = registry.holders().toList();
        var candidates = enchantment.isBlank() ? all : java.util.List.of(enchantment(registry, enchantment));
        var results = new JsonArray();
        for (var holder : candidates) {
            boolean supported = stack.supportsEnchantment(holder);
            if (enchantment.isBlank() && !supported) continue;
            var row = new JsonObject();
            row.addProperty("id", holder.key().location().toString());
            row.addProperty("supported", supported);
            row.addProperty("enchanting_table", stack.getEnchantmentValue() > 0
                    && stack.isPrimaryItemFor(holder) && holder.is(EnchantmentTags.IN_ENCHANTING_TABLE));
            row.addProperty("max_level", holder.value().getMaxLevel());
            var exclusive = new JsonArray();
            for (var other : all) {
                if (holder != other && !Enchantment.areCompatible(holder, other)) {
                    exclusive.add(other.key().location().toString());
                }
            }
            row.add("exclusive_with", exclusive);
            results.add(row);
        }
        return results;
    }

    static ItemStack itemStack(String item) {
        return new ItemStack(BuiltInRegistries.ITEM.getOptional(id(item))
                .orElseThrow(() -> new IllegalArgumentException("unknown item: " + item)));
    }

    static Holder.Reference<Enchantment> enchantment(Registry<Enchantment> registry, String enchantment) {
        return registry.getHolder(id(enchantment))
                .orElseThrow(() -> new IllegalArgumentException("unknown enchantment: " + enchantment));
    }

    static ResourceLocation id(String value) {
        var id = ResourceLocation.tryParse(value.strip());
        if (id == null || id.getPath().isEmpty()) throw new IllegalArgumentException("invalid id: " + value);
        return id;
    }
}
