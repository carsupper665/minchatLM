package lunchtime.ai;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;

public final class GameContext {
    public String playerName = "";
    public String dimension = "";
    public String biome = "";
    public BlockPos pos = BlockPos.ZERO;
    public String held = "";
    public String heldId = "";
    public String offhand = "";
    public String looking = "";
    public final List<String> nearby = new ArrayList<>();
    public final List<String> interestIds = new ArrayList<>();

    /** Works for a ServerPlayer and, in local mode, for the client's LocalPlayer (client level). */
    public static GameContext capture(Player player) {
        GameContext ctx = new GameContext();
        if (player == null) return ctx;
        Level level = player.level();
        ctx.playerName = player.getGameProfile().getName();
        ctx.pos = player.blockPosition();
        ctx.dimension = level.dimension().location().toString();
        try {
            ctx.biome = level.getBiome(ctx.pos).unwrapKey().map(k -> k.location().toString()).orElse("unknown");
        } catch (Exception e) {
            ctx.biome = "unknown";
        }
        ItemStack main = player.getMainHandItem();
        if (!main.isEmpty()) {
            ctx.heldId = id(main);
            ctx.held = main.getHoverName().getString() + " (" + ctx.heldId + " x" + main.getCount() + ")";
            ctx.interestIds.add(ctx.heldId);
        } else {
            ctx.held = "空手";
        }
        ItemStack off = player.getOffhandItem();
        ctx.offhand = off.isEmpty() ? "空" : off.getHoverName().getString() + " (" + id(off) + ")";
        try {
            HitResult hit = player.pick(player.blockInteractionRange(), 0.0F, false);
            if (hit instanceof BlockHitResult blockHit && hit.getType() == HitResult.Type.BLOCK) {
                BlockState state = level.getBlockState(blockHit.getBlockPos());
                String bid = id(state.getBlock());
                ctx.looking = state.getBlock().getName().getString() + " (" + bid + ")";
                ctx.interestIds.add(bid);
            } else {
                ctx.looking = "無";
            }
        } catch (Exception e) {
            ctx.looking = "無";
        }
        Map<String, Integer> counts = new LinkedHashMap<>();
        int r = 4;
        BlockPos origin = ctx.pos;
        for (int dx = -r; dx <= r; dx++) {
            for (int dy = -2; dy <= 3; dy++) {
                for (int dz = -r; dz <= r; dz++) {
                    BlockState state = level.getBlockState(origin.offset(dx, dy, dz));
                    if (state.isAir()) continue;
                    counts.merge(id(state.getBlock()), 1, Integer::sum);
                }
            }
        }
        counts.entrySet().stream()
                .sorted((a, b) -> Integer.compare(b.getValue(), a.getValue()))
                .limit(10)
                .forEach(e -> ctx.nearby.add(e.getKey() + " x" + e.getValue()));
        return ctx;
    }

    private static String id(ItemStack stack) {
        ResourceLocation loc = BuiltInRegistries.ITEM.getKey(stack.getItem());
        return loc != null ? loc.toString() : "unknown";
    }

    private static String id(Block block) {
        ResourceLocation loc = BuiltInRegistries.BLOCK.getKey(block);
        return loc != null ? loc.toString() : "unknown";
    }

    public String format() {
        return "玩家：" + playerName
                + "  座標：" + pos.getX() + " " + pos.getY() + " " + pos.getZ()
                + "  維度：" + dimension + "  生態域：" + biome + "\n"
                + "主手：" + held + "  副手：" + offhand + "  準心：" + looking + "\n"
                + (nearby.isEmpty() ? "" : "附近方塊：" + String.join("、", nearby) + "\n");
    }
}
