package lunchtime.ai.net;

import java.nio.file.Path;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import lunchtime.ai.AiConfig;
import lunchtime.ai.AiDispatch;
import lunchtime.ai.AskService;
import lunchtime.ai.ServerPeer;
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
        AiDispatch.handle(ServerPeer.of(player), p);
    }

    private static int estimate(ImageInbox.Assembly a) {
        int n = 0;
        for (byte[] p : a.parts) if (p != null) n += p.length;
        return n;
    }
}
