package lunchtime.ai;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;

public final class Chat {
    public static final String PREFIX = "[AI諮詢] ";

    private Chat() {}

    public static void info(MinecraftServer server, UUID player, String text) {
        send(server, player, text, ChatFormatting.YELLOW);
    }

    public static void answer(MinecraftServer server, UUID player, String text) {
        send(server, player, text, ChatFormatting.WHITE);
    }

    public static void error(MinecraftServer server, UUID player, String text) {
        send(server, player, text, ChatFormatting.RED);
    }

    public static void send(MinecraftServer server, UUID player, String text, ChatFormatting color) {
        if (server == null) {
            LunchtimeAi.LOGGER.info("[lunchtime-ai] {}", text);
            return;
        }
        server.execute(() -> {
            ServerPlayer p = server.getPlayerList().getPlayer(player);
            if (p == null) {
                LunchtimeAi.LOGGER.info("[lunchtime-ai] (offline {}) {}", player, text);
                return;
            }
            for (String line : wrap(text, 220)) {
                MutableComponent c = Component.literal(PREFIX).withStyle(ChatFormatting.GOLD)
                        .append(Component.literal(line).withStyle(color));
                p.sendSystemMessage(c);
            }
        });
    }

    public static List<String> wrap(String text, int max) {
        List<String> out = new ArrayList<>();
        if (text == null) return out;
        String normalized = text.replace("\r\n", "\n").replace('\r', '\n').strip();
        for (String para : normalized.split("\n", -1)) {
            if (para.isEmpty()) {
                out.add("");
                continue;
            }
            int i = 0;
            while (i < para.length()) {
                int end = Math.min(para.length(), i + max);
                out.add(para.substring(i, end).stripTrailing());
                i = end;
            }
        }
        if (out.size() > 45) {
            List<String> clipped = new ArrayList<>(out.subList(0, 44));
            clipped.add("…（回答過長，已截斷，完整內容在伺服器 latest.log）");
            return clipped;
        }
        return out;
    }
}
