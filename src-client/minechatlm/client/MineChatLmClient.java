package minechatlm.client;

import minechatlm.MineChatLm;
import org.slf4j.Logger;

/** Compatibility facade. The client UI is bootstrapped by {@link ClientBootstrap}. */
public final class MineChatLmClient {
    public static final String MOD_ID = MineChatLm.MOD_ID;
    public static final String VERSION = MineChatLm.VERSION;
    public static final Logger LOGGER = MineChatLm.LOGGER;

    private MineChatLmClient() {}
}
