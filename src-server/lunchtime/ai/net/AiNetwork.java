package lunchtime.ai.net;

import java.nio.file.Path;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import lunchtime.ai.AiConfig;
import lunchtime.ai.AskService;
import lunchtime.ai.ConfigService;
import lunchtime.ai.ImageInbox;
import lunchtime.ai.LunchtimeAi;
import lunchtime.ai.ModelCatalog;
import lunchtime.ai.Pictures;
import lunchtime.ai.Whitelist;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent;
import net.neoforged.neoforge.network.handling.IPayloadContext;
import net.neoforged.neoforge.network.handling.IPayloadHandler;

public final class AiNetwork {
    private static IPayloadHandler<AiS2C> clientS2C = (payload, ctx) -> { /* no UI on this JVM */ };

    private AiNetwork() {}

    /**
     * Called only from physical-client bootstrap. Must not be invoked on a
     * dedicated server (that would classload the UI).
     */
    public static void setClientS2C(IPayloadHandler<AiS2C> handler) {
        if (handler != null) clientS2C = handler;
    }

    public static void register(RegisterPayloadHandlersEvent event) {
        // Always register the C2S handler: it is required on dedicated and on
        // an integrated client (singleplayer). A remote client will not receive
        // playToServer payloads, so the method is never invoked there.
        AiChannels.register(event, AiNetwork::onC2S, clientS2C);
        LunchtimeAi.LOGGER.info("[lunchtime-ai] registered optional play channels lunchtime_ai:c2s / lunchtime_ai:s2c (clientS2C={})",
                clientS2C != null && clientS2C.getClass().getName().contains("ClientNet"));
    }

    private static void onC2S(AiC2S payload, IPayloadContext ctx) {
        ctx.enqueueWork(() -> {
            if (!(ctx.player() instanceof ServerPlayer player)) return;
            try {
                handle(player, payload);
            } catch (Exception e) {
                LunchtimeAi.LOGGER.warn("[lunchtime-ai] c2s failed: {}", e.toString());
                AiChannels.send(player, AiS2C.error(payload.requestId, "處理失敗：" + e.getMessage()));
            }
        });
    }

    private static void handle(ServerPlayer player, AiC2S p) throws Exception {
        ImageInbox.evictOld();
        if (p.kind == AiC2S.REFRESH) {
            LunchtimeAi.LOGGER.info("[lunchtime-ai] refresh from {}", player.getGameProfile().getName());
            AskService.pushStatusAndHistory(player);
            return;
        }
        if (p.kind == AiC2S.CONFIG_GET) {
            if ("reload".equals(p.text)) {
                AiConfig.reloadFromDisk();
                AiChannels.send(player, AiS2C.info(0, "已從 config.json 重新載入設定。"));
            }
            AiChannels.send(player, AiS2C.config(ConfigService.snapshotJson(player)));
            return;
        }
        if (p.kind == AiC2S.CONFIG_SET) {
            String result = ConfigService.apply(player, p.text);
            if ("ok".equals(result)) {
                AiChannels.send(player, AiS2C.info(0, "設定已儲存並立即生效。"));
            } else {
                AiChannels.send(player, AiS2C.error(0, result));
            }
            AiChannels.send(player, AiS2C.config(ConfigService.snapshotJson(player)));
            AskService.pushStatusAndHistory(player);
            return;
        }
        if (p.kind == AiC2S.CONFIG_TEST) {
            ConfigService.testAsync(player);
            return;
        }
        if (p.kind == AiC2S.MODELS) {
            ModelCatalog.fetchAsync(player, p.text);
            return;
        }
        if (p.kind == AiC2S.CLEAR) {
            if (!Whitelist.allows(player)) {
                AiChannels.send(player, AiS2C.error(0, Whitelist.denyMessage()));
                return;
            }
            AskService.clearConversation(player);
            return;
        }
        if (p.kind == AiC2S.UNDO) {
            if (!Whitelist.allows(player)) {
                AiChannels.send(player, AiS2C.error(0, Whitelist.denyMessage()));
                return;
            }
            AskService.undoClear(player);
            return;
        }
        if (!Whitelist.allows(player)) {
            AiChannels.send(player, AiS2C.error(p.requestId, Whitelist.denyMessage()));
            return;
        }
        if (p.kind == AiC2S.IMAGE_CHUNK) {
            ImageInbox.Assembly a = ImageInbox.put(
                    player.getUUID(), p.requestId, p.imageSlot,
                    p.chunkIndex, p.chunkTotal, p.mime, p.data);
            if (a.complete()) {
                LunchtimeAi.LOGGER.info("[lunchtime-ai] image complete player={} req={} slot={} bytes~{}",
                        player.getGameProfile().getName(), p.requestId, p.imageSlot, estimate(a));
            }
            return;
        }
        if (p.kind == AiC2S.ASK) {
            int imageCount = Math.max(0, p.chunkIndex); // ask() stores imageCount in chunkIndex
            List<Pictures.Saved> saved = new ArrayList<>();
            UUID id = player.getUUID();
            Path dir = AiConfig.get().workDir().resolve("uploads").resolve(id.toString());
            for (int slot = 0; slot < imageCount; slot++) {
                ImageInbox.Assembly a = ImageInbox.get(id, p.requestId, slot);
                if (a == null || !a.complete()) {
                    AiChannels.send(player, AiS2C.error(p.requestId, "圖片尚未傳完（第 " + (slot + 1) + " 張）。"));
                    return;
                }
                byte[] raw = a.concat();
                Pictures.Saved one = Pictures.compressAndSave(raw, a.mime,
                        dir.resolve("r" + p.requestId + "-i" + slot + "-" + System.currentTimeMillis()));
                LunchtimeAi.LOGGER.info("[lunchtime-ai] saved image {} ({} bytes, {}x{}, {})",
                        one.path, one.bytes, one.width, one.height, one.mime);
                saved.add(one);
            }
            ImageInbox.clear(id, p.requestId);
            String recipeCtx = "";
            if (p.data != null && p.data.length > 0) {
                recipeCtx = new String(p.data, StandardCharsets.UTF_8);
            }
            AskService.ask(player.server, player, p.text, saved, p.requestId, false, recipeCtx);
        }
    }

    private static int estimate(ImageInbox.Assembly a) {
        int n = 0;
        for (byte[] p : a.parts) if (p != null) n += p.length;
        return n;
    }
}
