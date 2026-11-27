package lunchtime.ai.client.recipe;

import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.item.ItemStack;

final class Stacks {
    private Stacks() {}

    static UnifiedRecipeBook.UnifiedStack fromItem(ItemStack stack) {
        UnifiedRecipeBook.UnifiedStack s = new UnifiedRecipeBook.UnifiedStack();
        if (stack == null || stack.isEmpty()) return s;
        s.type = "item";
        s.item = stack.copy();
        s.amount = stack.getCount();
        try {
            s.id = BuiltInRegistries.ITEM.getKey(stack.getItem()).toString();
        } catch (Throwable ignored) {}
        try {
            s.displayName = stack.getHoverName().getString();
        } catch (Throwable ignored) {}
        return s;
    }
}
