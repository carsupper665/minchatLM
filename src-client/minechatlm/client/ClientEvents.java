package minechatlm.client;

import com.mojang.blaze3d.platform.InputConstants;
import minechatlm.client.recipe.RecipeAdapters;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.MultiLineEditBox;
import net.minecraft.client.gui.components.events.ContainerEventHandler;
import net.minecraft.client.gui.components.events.GuiEventListener;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;
import net.neoforged.fml.util.ObfuscationReflectionHelper;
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
    private static boolean legacyKeyChecked;

    private ClientEvents() {}

    public static void init() {
        if (inited) return;
        inited = true;
        // 2.6.3: loading the bundled CJK fonts took ~1.3 s on the Render thread at the first F7.
        Thread fonts = new Thread(UiFonts::ensure, "mine-chat-lm-fonts");
        fonts.setDaemon(true);
        fonts.start();
        NeoForge.EVENT_BUS.addListener(ClientEvents::onTick);
        NeoForge.EVENT_BUS.addListener(ClientEvents::onKey);
        NeoForge.EVENT_BUS.addListener(ClientEvents::onLoggingIn);
        NeoForge.EVENT_BUS.addListener(ClientEvents::onLoggingOut);
        NeoForge.EVENT_BUS.addListener(ClientEvents::onRecipes);
        NeoForge.EVENT_BUS.addListener(LocalStructures::register);
        if (minechatlm.Watchdog.enabled()) {
            minechatlm.Watchdog.setOutput(Minecraft.getInstance().gameDirectory.toPath());
            NeoForge.EVENT_BUS.addListener((net.neoforged.neoforge.client.event.RenderFrameEvent.Pre e) ->
                    minechatlm.Watchdog.beat("Render thread"));
        }
    }

    public static void onLoggingIn(ClientPlayerNetworkEvent.LoggingIn event) {
        try { ItemQuery.warmAsync(); } catch (Throwable t) {
            MineChatLmClient.LOGGER.warn("[mine-chat-lm-client] item index warmup failed: {}", t.toString());
        }
        try { AiMode.onLogin(); } catch (Throwable t) {
            MineChatLmClient.LOGGER.warn("[mine-chat-lm-client] mode detection failed: {}", t.toString());
        }
    }

    public static void onLoggingOut(ClientPlayerNetworkEvent.LoggingOut event) {
        try { AiMode.onLogout(); } catch (Throwable t) {
            MineChatLmClient.LOGGER.warn("[mine-chat-lm-client] local brain stop failed: {}", t.toString());
        }
    }

    public static void onRecipes(RecipesUpdatedEvent event) {
        try {
            ItemQuery.invalidate();
            ItemQuery.warmAsync();
        } catch (Throwable t) {
            MineChatLmClient.LOGGER.warn("[mine-chat-lm-client] item index refresh failed: {}", t.toString());
        }
        try {
            ClientRecipes.capture(event.getRecipeManager());
            LocalBrain.onRecipesUpdated();
        } catch (Throwable t) {
            MineChatLmClient.LOGGER.warn("[mine-chat-lm-client] recipe snapshot failed: {}", t.toString());
        }
    }

    public static void onRegisterKeys(RegisterKeyMappingsEvent event) {
        OPEN = new KeyMapping(
                "key.mine_chat_lm.open",
                InputConstants.Type.KEYSYM,
                InputConstants.KEY_F7,
                "key.categories.mine_chat_lm");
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
        if (!legacyKeyChecked && OPEN != null) {
            legacyKeyChecked = true; // first tick: Options.load(true) has already read the new key line
            migrateLegacyKey(Minecraft.getInstance());
        }
        AiMode.tick();
        try { LocalStructures.tick(); } catch (Throwable t) {
            MineChatLmClient.LOGGER.warn("[mine-chat-lm-client] structure tick failed: {}", t.toString());
        }
    }

    /** Old installs saved the F7 rebind under key_key.lunchtime_ai.open; adopt it unless the new key was changed. */
    private static void migrateLegacyKey(Minecraft mc) {
        if (!OPEN.isDefault()) return;
        try {
            java.io.File file = new java.io.File(mc.gameDirectory, "options.txt");
            if (!file.isFile()) return;
            String key = LegacyKeyOption.find(java.nio.file.Files.readAllLines(file.toPath()));
            if (key == null) return;
            OPEN.setKey(InputConstants.getKey(key));
            KeyMapping.resetMapping();
            mc.options.save();
        } catch (Exception e) {
            MineChatLmClient.LOGGER.warn("[mine-chat-lm-client] legacy key migration failed: {}", e.toString());
        }
    }

    private static void toggle(Minecraft mc) {
        Screen prev = mc.screen;
        if (prev instanceof AdvisorScreen) {
            mc.setScreen(null);
            return;
        }
        ItemStack stack = ItemStack.EMPTY;
        if (prev != null) {
            if (hasFocusedTextInput(prev)) return;
            var adapter = RecipeAdapters.current();
            if (adapter != null) {
                var window = mc.getWindow();
                double mx = mc.mouseHandler.xpos() * window.getGuiScaledWidth() / window.getScreenWidth();
                double my = mc.mouseHandler.ypos() * window.getGuiScaledHeight() / window.getScreenHeight();
                stack = adapter.hoveredStack(mx, my);
                if (stack == null) return;
            }
            if (stack.isEmpty() && prev instanceof AbstractContainerScreen<?> container) {
                // The NeoForge slot getter is absent from the vanilla client jar used at compile time.
                Slot slot = ObfuscationReflectionHelper.getPrivateValue(
                        AbstractContainerScreen.class, container, "hoveredSlot");
                if (slot != null) stack = slot.getItem();
            }
        }
        AdvisorScreen advisor = new AdvisorScreen(prev, 0);
        if (!stack.isEmpty()) advisor.insertAtCaret("[item:" + BuiltInRegistries.ITEM.getKey(stack.getItem()) + "] ");
        mc.setScreen(advisor);
    }

    private static boolean hasFocusedTextInput(Screen screen) {
        GuiEventListener focused = screen.getFocused();
        while (focused instanceof ContainerEventHandler container) focused = container.getFocused();
        return focused instanceof EditBox || focused instanceof MultiLineEditBox;
    }
}
