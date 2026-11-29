package minechatlm.net;

import java.nio.file.Path;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import minechatlm.AiConfig;
import minechatlm.AiDispatch;
import minechatlm.AskService;
import minechatlm.ServerPeer;
import minechatlm.ConfigService;
import minechatlm.ImageInbox;
import minechatlm.MineChatLm;
import minechatlm.ModelCatalog;
import minechatlm.Pictures;
import minechatlm.Whitelist;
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
        MineChatLm.LOGGER.info("[mine-chat-lm] registered optional play channels mine_chat_lm:c2s / mine_chat_lm:s2c (clientS2C={})",
                clientS2C != null && clientS2C.getClass().getName().contains("ClientNet"));
    }

    private static void onC2S(AiC2S payload, IPayloadContext ctx) {
        ctx.enqueueWork(() -> {
            if (!(ctx.player() instanceof ServerPlayer player)) return;
            try {
                handle(player, payload);
            } catch (Exception e) {
                MineChatLm.LOGGER.warn("[mine-chat-lm] c2s failed: {}", e.toString());
                AiChannels.send(player, AiS2C.error(payload.requestId, "處理失敗：" + e.getMessage()));
            }
        });
    }

    private static void handle(ServerPlayer player, AiC2S p) throws Exception {
        AiDispatch.handle(ServerPeer.of(player), p);
    }
}
