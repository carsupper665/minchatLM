package minechatlm.client;

import minechatlm.MineChatLm;
import minechatlm.net.AiNetwork;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.ModLoadingContext;
import net.neoforged.neoforge.client.gui.IConfigScreenFactory;

/**
 * Physical-client entry. Only invoked from {@code MineChatLm} when
 * {@code FMLEnvironment.dist == Dist.CLIENT}. Must not be referenced
 * from any code path that a dedicated server can execute.
 */
public final class ClientBootstrap {
    private ClientBootstrap() {}

    public static void init(IEventBus modBus) {
        AiNetwork.setClientS2C(ClientNet::onS2C);
        modBus.addListener(ClientEvents::onRegisterKeys);
        ClientEvents.init();
        ClientDisplay.load();
        // An integrated server (singleplayer/LAN) must own the brain statics; stop the local brain first.
        minechatlm.ServerEvents.beforeServerStart = LocalBrain::stop;
        ModLoadingContext.get().registerExtensionPoint(
                IConfigScreenFactory.class,
                () -> (container, parent) -> new AdvisorScreen(parent, 2));
        MineChatLm.LOGGER.info("[mine-chat-lm] client UI {} ready (F7)", MineChatLm.VERSION);
    }
}
