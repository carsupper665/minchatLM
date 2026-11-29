package lunchtime.ai;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.Container;
import net.minecraft.world.MenuProvider;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.level.block.EntityBlock;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.neoforged.neoforge.items.IItemHandler;

/** Inspects registered types and a detached default-state BE; never accesses or changes a world. */
public final class BlockInspector {
    private BlockInspector() {}

    public static JsonObject inspect(String id) {
        try {
            ResourceLocation key = ResourceLocation.tryParse(id == null ? "" : id);
            if (key == null || (!BuiltInRegistries.ITEM.containsKey(key) && !BuiltInRegistries.BLOCK.containsKey(key)))
                return error("unknown block/item id: " + id);
            JsonObject out = new JsonObject();
            out.addProperty("ok", true);
            out.addProperty("id", id);
            out.addProperty("source", "遊戲內實測機制（registry／類別與未放置的預設狀態實體）");
            var item = BuiltInRegistries.ITEM.containsKey(key) ? BuiltInRegistries.ITEM.get(key) : null;
            out.addProperty("item_class", item == null ? null : item.getClass().getName());
            var block = item instanceof BlockItem bi ? bi.getBlock()
                    : BuiltInRegistries.BLOCK.containsKey(key) ? BuiltInRegistries.BLOCK.get(key) : null;
            if (block == null) {
                out.addProperty("has_block_entity", false);
                return out;
            }
            var state = block.defaultBlockState();
            out.addProperty("block_class", block.getClass().getName());
            out.add("block_class_chain", strings(InspectionFacts.classChain(block.getClass())));
            out.addProperty("has_block_entity", state.hasBlockEntity());
            BlockEntity be = null;
            String beError = null;
            if (block instanceof EntityBlock eb) {
                try {
                    be = eb.newBlockEntity(BlockPos.ZERO, state);
                    if (be == null && state.hasBlockEntity()) beError = "newBlockEntity returned null";
                } catch (Throwable e) {
                    beError = "newBlockEntity failed: " + e.getClass().getSimpleName();
                }
            } else if (state.hasBlockEntity()) {
                beError = "block does not implement EntityBlock";
            }
            if (beError != null) out.addProperty("block_entity_error", beError);
            Class<?> beClass = be == null ? null : be.getClass();
            out.addProperty("block_entity_class", beClass == null ? null : beClass.getName());
            out.addProperty("block_entity_type", be == null ? null : BuiltInRegistries.BLOCK_ENTITY_TYPE.getKey(be.getType()).toString());
            out.add("block_entity_class_chain", strings(InspectionFacts.classChain(beClass)));
            out.addProperty("container", beError == null ? InspectionFacts.isContainer(beClass) : null);
            out.addProperty("worldly_container", beError == null ? InspectionFacts.isWorldlyContainer(beClass) : null);
            // Registered capability providers require a Level. A detached BE can only
            // establish that it implements IItemHandler directly.
            IItemHandler handler = be instanceof IItemHandler h ? h : null;
            out.addProperty("item_handler", handler == null ? null : Boolean.TRUE);
            Integer containerSlots = be instanceof Container container ? container.getContainerSize() : null;
            Integer slots = InspectionFacts.inventorySlots(containerSlots, handler == null ? null : handler.getSlots());
            if (slots != null) out.addProperty("slots", slots);
            boolean menuProvider = block instanceof MenuProvider || be instanceof MenuProvider;
            out.addProperty("menu_provider", menuProvider || beError == null ? menuProvider : null);
            JsonObject hints = new JsonObject();
            hints.add("block", strings(InspectionFacts.codeHints(block.getClass())));
            hints.add("block_entity", strings(InspectionFacts.codeHints(beClass)));
            out.add("code_hints", hints);
            out.addProperty("limitations", "只檢查未放置的預設狀態。未查世界中的 capability 或可存取面；item_handler 為 null 表示未知。");
            return out;
        } catch (Throwable e) {
            return error("inspection failed: " + e.getClass().getSimpleName());
        }
    }

    private static JsonArray strings(java.util.List<String> values) {
        JsonArray array = new JsonArray();
        values.forEach(array::add);
        return array;
    }

    private static JsonObject error(String message) {
        JsonObject out = new JsonObject();
        out.addProperty("ok", false);
        out.addProperty("error", message);
        return out;
    }
}
