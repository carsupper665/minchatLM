package lunchtime.ai.client;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.ItemStack;
import java.util.List;

/** Layout the overlay in framebuffer pixels so GUI scale cannot stretch/blur it. */
public final class UiPx {
    /** How many {@link #begin} frames are currently pushed. */
    private static int depth;

    private UiPx() {}

    public static double scale() {
        return Minecraft.getInstance().getWindow().getGuiScale();
    }

    public static int fbW() { return Minecraft.getInstance().getWindow().getWidth(); }
    public static int fbH() { return Minecraft.getInstance().getWindow().getHeight(); }

    public static int toFb(double gui) {
        return (int) Math.round(gui * scale());
    }

    public static void begin(GuiGraphics g) {
        float s = (float) scale();
        if (s <= 0) s = 1f;
        g.pose().pushPose();
        g.pose().scale(1f / s, 1f / s, 1f);
        depth++;
    }

    public static void end(GuiGraphics g) {
        if (depth <= 0) return;
        g.pose().popPose();
        depth--;
    }

    /**
     * Run {@code r} in vanilla GUI-scale space (identity pose relative to the
     * screen), then restore any framebuffer scale we popped. Vanilla
     * {@code renderTooltip} and font drawing must happen here or they inherit
     * our 1/guiScale pose and appear at half size.
     */
    public static void inGuiSpace(GuiGraphics g, Runnable r) {
        int n = depth;
        for (int i = 0; i < n; i++) end(g);
        try {
            r.run();
        } finally {
            for (int i = 0; i < n; i++) begin(g);
        }
    }

    /**
     * Native item tooltip at normal GUI scale. {@code guiMx/guiMy} are GUI
     * (not framebuffer) coordinates. When an avoid-rect is given, the tooltip
     * is anchored just above that rect so it does not sit on the hovered line.
     */
    public static void itemTooltip(GuiGraphics g, ItemStack stack, int guiMx, int guiMy,
            int avoidX, int avoidY, int avoidW, int avoidH) {
        if (stack == null || stack.isEmpty()) return;
        inGuiSpace(g, () -> {
            Font font = Minecraft.getInstance().font;
            // DefaultTooltipPositioner places the box at (x+12, y-12).
            // Feed it a point so the box sits fully above the avoid-rect
            // (or fully below if there is no room), never on the hovered line.
            int x = guiMx;
            int y = guiMy;
            if (avoidW > 0 && avoidH > 0) {
                int tipH = 8;
                try {
                    List<Component> lines = Screen.getTooltipFromItem(Minecraft.getInstance(), stack);
                    int line = Math.max(8, font.lineHeight + 2);
                    tipH = 6 + Math.max(1, lines.size()) * line;
                    if (stack.getTooltipImage().isPresent()) tipH += 20;
                } catch (Throwable ignored) {
                    tipH = 32;
                }
                int desiredTop = avoidY - tipH - 4;
                if (desiredTop < 4) desiredTop = avoidY + avoidH + 4;
                x = avoidX - 12;
                y = desiredTop + 12;
            }
            try {
                g.renderTooltip(font, stack, x, y);
            } catch (Throwable t) {
                lunchtime.ai.client.LunchtimeAiClient.LOGGER.warn("[lunchtime-ai-client] tooltip failed: {}", t.toString());
            }
        });
    }

    public static void itemTooltip(GuiGraphics g, ItemStack stack, int guiMx, int guiMy) {
        itemTooltip(g, stack, guiMx, guiMy, 0, 0, 0, 0);
    }

    /** enableScissor is in GUI-scaled coordinates. */
    public static void scissor(GuiGraphics g, int fbX, int fbY, int fbW, int fbH) {
        double s = scale();
        int x1 = (int) Math.floor(fbX / s);
        int y1 = (int) Math.floor(fbY / s);
        int x2 = (int) Math.ceil((fbX + fbW) / s);
        int y2 = (int) Math.ceil((fbY + fbH) / s);
        g.enableScissor(x1, y1, x2, y2);
    }

    /**
     * Flush, then pop every remaining {@link GuiGraphics} scissor. Safe to call
     * when the stack is already empty (disableScissor is ignored or caught).
     * Use before drawing a tooltip that must not be clipped by a panel.
     */
    public static void clearScissors(GuiGraphics g) {
        try { g.flush(); } catch (Throwable ignored) {}
        for (int i = 0; i < 16; i++) {
            try {
                g.disableScissor();
            } catch (Throwable t) {
                break;
            }
        }
        try { g.flush(); } catch (Throwable ignored) {}
    }
}
