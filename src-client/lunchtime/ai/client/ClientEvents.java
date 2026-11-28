package lunchtime.ai.client;

import com.mojang.blaze3d.platform.InputConstants;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.RecipesUpdatedEvent;
import net.neoforged.neoforge.client.event.InputEvent;
import net.neoforged.neoforge.client.event.RegisterKeyMappingsEvent;
import net.neoforged.neoforge.common.NeoForge;
import org.lwjgl.glfw.GLFW;

public final class ClientEvents {
    public static KeyMapping OPEN;
    private static boolean inited;

    private ClientEvents() {}

    public static void init() {
        if (inited) return;
        inited = true;
        NeoForge.EVENT_BUS.addListener(ClientEvents::onTick);
        NeoForge.EVENT_BUS.addListener(ClientEvents::onKey);
        NeoForge.EVENT_BUS.addListener(ClientEvents::onLoggingIn);
        NeoForge.EVENT_BUS.addListener(ClientEvents::onLoggingOut);
        NeoForge.EVENT_BUS.addListener(ClientEvents::onRecipes);
        NeoForge.EVENT_BUS.addListener(LocalStructures::register);
    }

    public static void onLoggingIn(ClientPlayerNetworkEvent.LoggingIn event) {
        try { AiMode.onLogin(); } catch (Throwable t) {
            LunchtimeAiClient.LOGGER.warn("[lunchtime-ai-client] mode detection failed: {}", t.toString());
        }
    }

    public static void onLoggingOut(ClientPlayerNetworkEvent.LoggingOut event) {
        try { AiMode.onLogout(); } catch (Throwable t) {
            LunchtimeAiClient.LOGGER.warn("[lunchtime-ai-client] local brain stop failed: {}", t.toString());
        }
    }

    public static void onRecipes(RecipesUpdatedEvent event) {
        try {
            ClientRecipes.capture(event.getRecipeManager());
            LocalBrain.onRecipesUpdated();
        } catch (Throwable t) {
            LunchtimeAiClient.LOGGER.warn("[lunchtime-ai-client] recipe snapshot failed: {}", t.toString());
        }
    }

    public static void onRegisterKeys(RegisterKeyMappingsEvent event) {
        OPEN = new KeyMapping(
                "key.lunchtime_ai.open",
                InputConstants.Type.KEYSYM,
                InputConstants.KEY_F7,
                "key.categories.lunchtime_ai");
        event.register(OPEN);
    }

    /**
     * Open or close only on a keyboard press of the bound key (F7 by default).
     * A leftover {@link KeyMapping#consumeClick()} once opened this screen when
     * right-clicking an item in EMI's inventory list instead of showing uses.
     */
    public static void onKey(InputEvent.Key event) {
        if (OPEN == null) return;
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null) return;
        if (event.getAction() != GLFW.GLFW_PRESS) return;
        // Keyboard only: KeyMapping.matches is key+scancode, never a mouse button.
        if (!OPEN.matches(event.getKey(), event.getScanCode())) return;
        toggle(mc);
    }

    public static void onTick(ClientTickEvent.Post event) {
        // Drain the KeyMapping click counter so a stale or mouse-triggered
        // consumeClick cannot open or close the advisor.
        if (OPEN != null) {
            while (OPEN.consumeClick()) { /* ignore */ }
        }
        AiMode.tick();
        try { LocalStructures.tick(); } catch (Throwable t) {
            LunchtimeAiClient.LOGGER.warn("[lunchtime-ai-client] structure tick failed: {}", t.toString());
        }
    }

    private static void toggle(Minecraft mc) {
        if (mc.screen instanceof AdvisorScreen) {
            mc.setScreen(null);
        } else {
            Screen prev = mc.screen;
            mc.setScreen(new AdvisorScreen(prev, 0));
        }
    }
}
