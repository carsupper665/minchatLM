package lunchtime.ai.client;

import lunchtime.ai.LunchtimeAi;
import org.slf4j.Logger;

/** Compatibility facade. The client UI is bootstrapped by {@link ClientBootstrap}. */
public final class LunchtimeAiClient {
    public static final String MOD_ID = LunchtimeAi.MOD_ID;
    public static final String VERSION = LunchtimeAi.VERSION;
    public static final Logger LOGGER = LunchtimeAi.LOGGER;

    private LunchtimeAiClient() {}
}
