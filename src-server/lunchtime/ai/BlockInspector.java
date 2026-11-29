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
import net.minecraft.core.Direction;
import net.minecraft.world.level.block.state.BlockState;
import net.neoforged.neoforge.capabilities.Capabilities;
import net.neoforged.neoforge.items.IItemHandler;
import net.neoforged.neoforge.server.ServerLifecycleHooks;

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
            out.addProperty("block_entity_type", be == null ? null : BuiltInRegistries.BLOCK_ENTITY_TYPE.getKey(be.getType()).toString());
            out.add("block_entity_class_chain", strings(InspectionFacts.classChain(beClass)));
            out.addProperty("container", beError == null ? InspectionFacts.isContainer(beClass) : null);
            out.addProperty("worldly_container", beError == null ? InspectionFacts.isWorldlyContainer(beClass) : null);
            JsonObject handlerSides = beError == null ? itemHandlerSides(state, be) : null;
            if (handlerSides != null) out.add("item_handler_sides", handlerSides);
            boolean itemHandler = handlerSides != null && handlerSides.size() > 0;
            out.addProperty("item_handler", handlerSides == null ? null : itemHandler);
            Integer handlerSlots = null;
            if (handlerSides != null) for (var e : handlerSides.entrySet())
                if (e.getValue().isJsonPrimitive() && e.getValue().getAsJsonPrimitive().isNumber()) {
                    handlerSlots = e.getValue().getAsInt();
                    break;
                }
            Integer containerSlots = be instanceof Container container ? container.getContainerSize() : null;
            Integer slots = InspectionFacts.inventorySlots(containerSlots, handlerSlots);
            if (slots != null) out.addProperty("slots", slots);
            boolean menuProvider = block instanceof MenuProvider || be instanceof MenuProvider;
            out.addProperty("menu_provider", menuProvider || beError == null ? menuProvider : null);
            JsonObject hints = new JsonObject();
            hints.add("block", strings(InspectionFacts.codeHints(block.getClass())));
            hints.add("block_entity", strings(InspectionFacts.codeHints(beClass)));
            out.add("code_hints", hints);
            String handlerLimit = handlerSides == null ? "未能查 NeoForge item handler capability。"
                    : itemHandler ? "item_handler_sides 列出有註冊 NeoForge item handler capability 的面（none＝無方向），漏斗通常從上方插入、從下方抽出。"
                    : "沒有任何面註冊 NeoForge item handler capability，漏斗應無法存取。";
            out.addProperty("limitations", "只檢查預設狀態。Container／WorldlyContainer 表示容器介面。"
                    + handlerLimit + "插入限制（哪些物品能放）、放入後的處理及右鍵行為仍需文件或實機確認，方法名不是行為證明。");
            return out;
        } catch (Throwable e) {
            return error("inspection failed: " + e.getClass().getSimpleName());
        }
    }

    private static final Direction[] SIDES = {null, Direction.UP, Direction.DOWN,
            Direction.NORTH, Direction.SOUTH, Direction.EAST, Direction.WEST};

    /**
     * Queries the registered NeoForge item handler capability per side (how hoppers find inventories),
     * using the given state/BE so no world block is read. Returns null when no server level exists here
     * (multiplayer client in local mode).
     */
    private static JsonObject itemHandlerSides(BlockState state, BlockEntity be) {
        var server = ServerLifecycleHooks.getCurrentServer();
        if (server == null) return null;
        var level = server.overworld();
        JsonObject sides = new JsonObject();
        for (Direction d : SIDES) {
            String key = d == null ? "none" : d.getSerializedName();
            try {
                IItemHandler h = level.getCapability(Capabilities.ItemHandler.BLOCK, BlockPos.ZERO, state, be, d);
                if (h != null) sides.addProperty(key, h.getSlots());
            } catch (Throwable e) {
                sides.addProperty(key, "error: " + e.getClass().getSimpleName());
            }
        }
        return sides;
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
