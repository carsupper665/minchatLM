package lunchtime.ai;

import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.common.Mod;
import net.neoforged.fml.loading.FMLEnvironment;
import net.neoforged.neoforge.common.NeoForge;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

@Mod(LunchtimeAi.MOD_ID)
public class LunchtimeAi {
    public static final String MOD_ID = "lunchtime_ai";
    public static final String VERSION = "1.0.0-beta2.6r38";
    public static final Logger LOGGER = LoggerFactory.getLogger("lunchtime-ai");

    public LunchtimeAi(IEventBus modBus) {
        NeoForge.EVENT_BUS.register(ServerEvents.class);
        // Install client hooks before payload registration so one registrar
        // covers both C2S and S2C. The ClientBootstrap class is only resolved
        // when this branch runs (physical client). Dedicated servers never
        // enter it and therefore never classload screens, keybinds, or AWT clipboard.
        if (FMLEnvironment.dist == Dist.CLIENT) {
            lunchtime.ai.client.ClientBootstrap.init(modBus);
        }
        modBus.addListener(lunchtime.ai.net.AiNetwork::register);
        LOGGER.info("[lunchtime-ai] {} constructed (dist={})", VERSION, FMLEnvironment.dist);
    }
}
