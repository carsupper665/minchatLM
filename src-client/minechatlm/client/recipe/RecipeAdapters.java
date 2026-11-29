package minechatlm.client.recipe;

import net.neoforged.fml.ModList;
import minechatlm.client.MineChatLmClient;

public final class RecipeAdapters {
    private RecipeAdapters() {}

    private static RecipeAdapter cached;
    private static boolean resolved;

    public static synchronized void reset() {
        cached = null;
        resolved = false;
    }

    public static synchronized RecipeAdapter current() {
        if (resolved) return cached;
        resolved = true;
        cached = loadFirst();
        if (cached != null) {
            MineChatLmClient.LOGGER.info("[mine-chat-lm-client] recipe adapter: {} {}",
                    cached.viewerId(), cached.viewerVersion());
        } else {
            MineChatLmClient.LOGGER.info("[mine-chat-lm-client] no recipe viewer installed");
        }
        return cached;
    }

    public static boolean available() {
        RecipeAdapter a = current();
        return a != null && a.isReady();
    }

    public static String modVersion(String modId) {
        try {
            Object container = ModList.get().getModContainerById(modId).orElse(null);
            if (container == null) return "?";
            Object info = container.getClass().getMethod("getModInfo").invoke(container);
            Object v = info.getClass().getMethod("getVersion").invoke(info);
            return v == null ? "?" : String.valueOf(v);
        } catch (Throwable t) {
            return "?";
        }
    }

    public static boolean modLoaded(String modId) {
        try {
            return ModList.get().isLoaded(modId);
        } catch (Throwable t) {
            return false;
        }
    }

    private static RecipeAdapter loadFirst() {
        // Pack default: EMI first, then JEI, then REI.
        if (modLoaded("emi")) {
            RecipeAdapter a = construct("minechatlm.client.recipe.EmiAdapter");
            if (a != null) return a;
        }
        if (modLoaded("jei")) {
            RecipeAdapter a = construct("minechatlm.client.recipe.JeiAdapter");
            if (a != null) return a;
        }
        if (modLoaded("roughlyenoughitems")) {
            RecipeAdapter a = construct("minechatlm.client.recipe.ReiAdapter");
            if (a != null) return a;
        }
        return null;
    }

    private static RecipeAdapter construct(String className) {
        try {
            Class<?> c = Class.forName(className);
            return (RecipeAdapter) c.getDeclaredConstructor().newInstance();
        } catch (Throwable t) {
            MineChatLmClient.LOGGER.warn("[mine-chat-lm-client] recipe adapter {} failed: {}",
                    className, t.toString());
            return null;
        }
    }
}
