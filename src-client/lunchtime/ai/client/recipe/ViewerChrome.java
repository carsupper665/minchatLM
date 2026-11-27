package lunchtime.ai.client.recipe;

import com.mojang.blaze3d.systems.RenderSystem;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;

/**
 * Vanilla / EMI-style light-gray beveled chrome (9-patch + 12×12 buttons).
 * Uses EMI's own textures when the viewer is installed so the panel matches
 * native RecipeScreen pixel-for-pixel; otherwise draws a procedural bevel.
 */
final class ViewerChrome {
    static final int TEX = 256;
    static final int TAB_W = 24;
    static final int TAB_H = 27;
    static final int BTN = 12;
    static final int SLOT = 18;
    static final int CARD_PAD = 8;
    static final int RECIPE_GAP = 10;
    static final int HEADER = 37; // category bar + page bar + gap
    static final int WS_ROW = 26;
    /** Height of the bottom workstation tray, including slot frame and insets. */
    static final int WS_TRAY = 28;
    static final int CLOSE_GUTTER = 14;
    static final int MIN_WIDTH = 176;

    static final int BTN_LEFT = 0;
    static final int BTN_RIGHT = 12;
    static final int BTN_PLUS = 24;
    static final int BTN_TREE = 36;
    static final int BTN_HEART = 48;
    static final int V_NORMAL = 0;
    static final int V_HOVER = 12;
    static final int V_DISABLED = 24;

    private static final ResourceLocation EMI_BG =
            ResourceLocation.fromNamespaceAndPath("emi", "textures/gui/background.png");
    private static final ResourceLocation EMI_BTN =
            ResourceLocation.fromNamespaceAndPath("emi", "textures/gui/buttons.png");
    private static final ResourceLocation EMI_WID =
            ResourceLocation.fromNamespaceAndPath("emi", "textures/gui/widgets.png");

    private ViewerChrome() {}

    static boolean hasEmiTex() {
        return present(EMI_BG) && present(EMI_BTN);
    }

    static boolean present(ResourceLocation loc) {
        try {
            return Minecraft.getInstance().getResourceManager().getResource(loc).isPresent();
        } catch (Throwable t) {
            return false;
        }
    }

    static void prepare(GuiGraphics g) {
        RenderSystem.setShaderColor(1f, 1f, 1f, 1f);
        RenderSystem.enableBlend();
        RenderSystem.defaultBlendFunc();
    }

    /** Panel background: EMI uv 0,0 corner 4 center 1. */
    static void panel(GuiGraphics g, int x, int y, int w, int h) {
        if (hasEmiTex()) nine(g, EMI_BG, x, y, w, h, 0, 0, 4, 1);
        else bevel(g, x, y, w, h, 0xFFC6C6C6, 0xFFFFFFFF, 0xFF555555, 4);
    }

    /** Raised (selected=true) category icon tab hanging above the panel. */
    static void tab(GuiGraphics g, int x, int y, boolean selected) {
        int sOff = selected ? 2 : 0;
        int ty = y - sOff;
        int th = TAB_H + sOff;
        if (hasEmiTex()) nine(g, EMI_BG, x, ty, TAB_W, th, selected ? 9 : 18, 0, 4, 1);
        else bevel(g, x, ty, TAB_W, th, selected ? 0xFFD0D0D0 : 0xFFBDBDBD, 0xFFFFFFFF, 0xFF555555, 3);
    }

    /** 12-high inset bar used for the category name and the page label. */
    static void insetBar(GuiGraphics g, int x, int y, int w, int h) {
        if (hasEmiTex()) nine(g, EMI_BG, x, y, w, h, 0, 16, 3, 6);
        else bevel(g, x, y, w, h, 0xFF8B8B8B, 0xFF555555, 0xFFC6C6C6, 2);
    }

    /** Per-recipe beveled card (EMI RecipeBackground: uv 27,0). */
    static void recipeCard(GuiGraphics g, int x, int y, int w, int h) {
        if (hasEmiTex()) nine(g, EMI_BG, x, y, w, h, 27, 0, 4, 1);
        else bevel(g, x, y, w, h, 0xFFC6C6C6, 0xFFFFFFFF, 0xFF555555, 4);
    }

    /** Bottom-left workstation tray (EMI BOTTOM style: uv 58,0). */
    static void workstationTray(GuiGraphics g, int x, int y, int w, int h) {
        if (hasEmiTex()) nine(g, EMI_BG, x, y, w, h, 58, 0, 5, 1);
        else bevel(g, x, y, w, h, 0xFFC6C6C6, 0xFFFFFFFF, 0xFF555555, 4);
    }

    static void slot(GuiGraphics g, int x, int y) {
        if (present(EMI_WID)) blit(g, EMI_WID, x, y, SLOT, SLOT, 0, 0, SLOT, SLOT);
        else bevel(g, x, y, SLOT, SLOT, 0xFF8B8B8B, 0xFF373737, 0xFFFFFFFF, 1);
    }

    /**
     * 12×12 EMI button. {@code u} is one of BTN_LEFT/RIGHT/PLUS/TREE/HEART.
     * {@code v} is V_NORMAL / V_HOVER / V_DISABLED.
     */
    static void button(GuiGraphics g, int x, int y, int u, int v) {
        if (hasEmiTex()) blit(g, EMI_BTN, x, y, BTN, BTN, u, v, BTN, BTN);
        else {
            boolean dis = v == V_DISABLED;
            boolean hover = v == V_HOVER;
            int face = dis ? 0xFF6B6B6B : (hover ? 0xFFE0E0E0 : 0xFFA0A0A0);
            bevel(g, x, y, BTN, BTN, face, 0xFFFFFFFF, 0xFF373737, 1);
            int ink = dis ? 0xFF888888 : 0xFFFFFFFF;
            String glyph = switch (u) {
                case BTN_LEFT -> "◀";
                case BTN_RIGHT -> "▶";
                case BTN_PLUS -> "+";
                case BTN_TREE -> "≡";
                case BTN_HEART -> "❤";
                default -> "";
            };
            Font font = Minecraft.getInstance().font;
            int tw = font.width(glyph);
            g.drawString(font, glyph, x + (BTN - tw) / 2, y + 2, ink, false);
        }
    }

    static int btnV(boolean enabled, boolean hover) {
        if (!enabled) return V_DISABLED;
        return hover ? V_HOVER : V_NORMAL;
    }

    /** EMI RecipeDefaultButtonWidget: EMPTY = base, FULL = +36, PARTIAL = +60. */
    static int heartV(int state, boolean hover) {
        int v = btnV(true, hover);
        if (state == 2) return v + 36;
        if (state == 1) return v + 60;
        return v;
    }

    static void item(GuiGraphics g, ItemStack stack, int x, int y) {
        if (stack == null || stack.isEmpty()) return;
        g.renderItem(stack, x, y);
        g.renderItemDecorations(Minecraft.getInstance().font, stack, x, y);
    }

    static void centeredShadow(GuiGraphics g, String text, int cx, int y, int color) {
        Font font = Minecraft.getInstance().font;
        if (text == null) text = "";
        int tw = font.width(text);
        g.drawString(font, text, cx - tw / 2, y, color, true);
    }

    static String ellipsize(String text, int maxPx) {
        Font font = Minecraft.getInstance().font;
        if (text == null) return "";
        if (font.width(text) <= maxPx) return text;
        String dots = "...";
        int extra = font.width(dots);
        String cur = text;
        while (cur.length() > 0 && font.width(cur) + extra > maxPx) {
            cur = cur.substring(0, cur.length() - 1);
        }
        return cur + dots;
    }

    static void nine(GuiGraphics g, ResourceLocation tex,
                     int x, int y, int w, int h,
                     int u, int v, int cor, int cen) {
        if (w <= 0 || h <= 0) return;
        int corcen = cor + cen;
        int innerW = Math.max(0, w - cor * 2);
        int innerH = Math.max(0, h - cor * 2);
        int coriw = cor + innerW;
        int corih = cor + innerH;
        blit(g, tex, x,          y,          cor,    cor,    u,          v,          cor, cor);
        blit(g, tex, x + cor,    y,          innerW, cor,    u + cor,    v,          cen, cor);
        blit(g, tex, x + coriw,  y,          cor,    cor,    u + corcen, v,          cor, cor);
        blit(g, tex, x,          y + cor,    cor,    innerH, u,          v + cor,    cor, cen);
        blit(g, tex, x + cor,    y + cor,    innerW, innerH, u + cor,    v + cor,    cen, cen);
        blit(g, tex, x + coriw,  y + cor,    cor,    innerH, u + corcen, v + cor,    cor, cen);
        blit(g, tex, x,          y + corih,  cor,    cor,    u,          v + corcen, cor, cor);
        blit(g, tex, x + cor,    y + corih,  innerW, cor,    u + cor,    v + corcen, cen, cor);
        blit(g, tex, x + coriw,  y + corih,  cor,    cor,    u + corcen, v + corcen, cor, cor);
    }

    static void blit(GuiGraphics g, ResourceLocation loc,
                     int x, int y, int dw, int dh,
                     int u, int v, int sw, int sh) {
        if (loc == null || dw <= 0 || dh <= 0 || sw <= 0 || sh <= 0) return;
        prepare(g);
        g.blit(loc, x, y, dw, dh, (float) u, (float) v, sw, sh, TEX, TEX);
        RenderSystem.setShaderColor(1f, 1f, 1f, 1f);
    }

    /** Classic vanilla container bevel (light top/left, dark bottom/right). */
    static void bevel(GuiGraphics g, int x, int y, int w, int h,
                      int face, int hi, int lo, int t) {
        if (w <= 0 || h <= 0) return;
        g.fill(x, y, x + w, y + h, face);
        int n = Math.max(1, t);
        for (int i = 0; i < n; i++) {
            g.fill(x + i, y + i, x + w - i, y + i + 1, hi);
            g.fill(x + i, y + i, x + i + 1, y + h - i, hi);
            g.fill(x + i, y + h - 1 - i, x + w - i, y + h - i, lo);
            g.fill(x + w - 1 - i, y + i, x + w - i, y + h - i, lo);
        }
    }
}
