package minechatlm;

import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.common.Mod;
import net.neoforged.fml.loading.FMLEnvironment;
import net.neoforged.neoforge.common.NeoForge;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

@Mod(MineChatLm.MOD_ID)
public class MineChatLm {
    public static final String MOD_ID = "mine_chat_lm";
    public static final String VERSION = "1.0.0-beta2.6r40";
    public static final Logger LOGGER = LoggerFactory.getLogger("mine-chat-lm");

    public MineChatLm(IEventBus modBus) {
        NeoForge.EVENT_BUS.register(ServerEvents.class);
        // Install client hooks before payload registration so one registrar
        // covers both C2S and S2C. The ClientBootstrap class is only resolved
        // when this branch runs (physical client). Dedicated servers never
        // enter it and therefore never classload screens, keybinds, or AWT clipboard.
        if (FMLEnvironment.dist == Dist.CLIENT) {
            minechatlm.client.ClientBootstrap.init(modBus);
        }
        modBus.addListener(minechatlm.net.AiNetwork::register);
        LOGGER.info("[mine-chat-lm] {} constructed (dist={})", VERSION, FMLEnvironment.dist);
    }
}
