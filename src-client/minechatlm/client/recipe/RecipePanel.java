package minechatlm.client.recipe;

import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import minechatlm.client.UiPx;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.resources.language.I18n;
import net.minecraft.locale.Language;
import net.minecraft.world.item.ItemStack;

/**
 * Right-side recipe panel inside the F7 window, laid out in GUI-scale pixels so
 * the chrome matches native EMI/JEI: icon tab row, light-gray beveled panel,
 * category and page bars, stacked recipe cards, right-side buttons, and
 * workstation slots at the bottom left.
 */
public final class RecipePanel {
    private boolean open;
    private boolean openedAutomatically;
    private RecipeAdapter adapter;
    private UnifiedRecipeBook book;
    private UnifiedRecipeBook lastBook;
    private int lastX, lastY, lastW, lastH, lastCat, lastPage;
    private double lastScale;
    private boolean lastFallback;
    private boolean layoutValid;
    private ItemStack focus = ItemStack.EMPTY;
    private boolean usages;
    private boolean forceFallback;
    private int catIndex;
    private int pageIndex;
    private int tabPage;
    private String status = "";

    /** Allocated rectangle in framebuffer pixels (AdvisorScreen). */
    public int x, y, w, h;
    /** GUI-space geometry. */
    private int gx, gy, gw, gh;
    private int panelX, panelY, panelW, panelH;
    private int closeX, closeY;
    private int tabOff, tabPageSize;
    private int buttonOff, minW;
    private final List<Card> cards = new ArrayList<>();
    private final List<List<Integer>> pages = new ArrayList<>();
    private final Map<UnifiedRecipeBook.UnifiedRecipe, NativeRecipeView> viewCache = new IdentityHashMap<>();
    private UnifiedRecipeBook.UnifiedStack hoverStack;
    private String hoverTip = "";
    private ItemStack hoverItem = ItemStack.EMPTY;

    private static final class Card {
        final UnifiedRecipeBook.UnifiedRecipe rec;
        final NativeRecipeView view;
        final int cardX, cardY, cardW, cardH;
        final int viewX, viewY, viewW, viewH;
        final float scale;
        final int plusX, treeX, heartX, btnY0, btnY1, btnY2;
        Card(UnifiedRecipeBook.UnifiedRecipe rec, NativeRecipeView view,
             int cardX, int cardY, int cardW, int cardH,
             int viewX, int viewY, int viewW, int viewH,
             int plusX, int treeX, int heartX, int btnY0, int btnY1, int btnY2, float scale) {
            this.rec = rec; this.view = view;
            this.cardX = cardX; this.cardY = cardY; this.cardW = cardW; this.cardH = cardH;
            this.viewX = viewX; this.viewY = viewY; this.viewW = viewW; this.viewH = viewH;
            this.plusX = plusX; this.treeX = treeX; this.heartX = heartX;
            this.btnY0 = btnY0; this.btnY1 = btnY1; this.btnY2 = btnY2;
            this.scale = scale <= 0 ? 1f : scale;
        }

        int sx(int x) { return cardX + Math.round((x - cardX) * scale); }
        int sy(int y) { return cardY + Math.round((y - cardY) * scale); }
        int sw(int w) { return Math.max(1, Math.round(w * scale)); }
        int sh(int h) { return Math.max(1, Math.round(h * scale)); }
    }

    public boolean isOpen() { return open; }

    public UnifiedRecipeBook currentBook() { return open ? book : null; }

    public void close() {
        openedAutomatically = false;
        layoutValid = false;
        open = false;
        book = null;
        lastBook = null;
        cards.clear();
        pages.clear();
        viewCache.clear();
        hoverStack = null;
        hoverTip = "";
        hoverItem = ItemStack.EMPTY;
    }

    public boolean open(ItemStack stack, boolean usages) {
        return open(stack, usages, false);
    }

    public void openAutomatically(ItemStack stack) {
        openedAutomatically = open(stack, false);
    }

    public void closeIfAutomatic() {
        if (openedAutomatically) close();
    }

    public boolean open(ItemStack stack, boolean usages, boolean forceFallback) {
        openedAutomatically = false;
        layoutValid = false;
        hoverStack = null;
        hoverTip = "";
        hoverItem = ItemStack.EMPTY;
        if (stack == null || stack.isEmpty()) {
            status = "沒有有效的物品。";
            return false;
        }
        adapter = RecipeAdapters.current();
        if (adapter == null) {
            status = "沒有安裝配方檢視器（EMI／JEI／REI），請改問 AI。";
            this.open = false;
            return false;
        }
        if (!adapter.isReady()) {
            status = "配方檢視器尚未就緒，請稍後再試。";
            this.open = false;
            return false;
        }
        this.focus = stack.copy();
        this.usages = usages;
        this.forceFallback = forceFallback || Boolean.getBoolean("minechatlm.recipe.forceFallback");
        this.catIndex = 0;
        this.pageIndex = 0;
        this.tabPage = 0;
        this.book = safeLookup();
        this.catIndex = preferredCategoryIndex(this.book);
        this.tabPage = 0;
        this.open = true;
        viewCache.clear();
        cards.clear();
        pages.clear();
        return true;
    }

    public String lastStatus() { return status; }

    public void toggleMode() {
        if (!open || focus == null || focus.isEmpty()) return;
        open(focus, !usages, forceFallback);
    }

    /**
     * Preferred framebuffer width, including the close-button gutter, clamped
     * to {@code maxFb}. Uses the saved divider width if the user has dragged
     * it, otherwise the wider of EMI's 176 GUI px and the open book's widest
     * card, so cooking-pot / Create mixing layouts are not clipped.
     */
    public int preferredFbWidth(int maxFb) {
        int scale = Math.max(1, (int) Math.round(UiPx.scale()));
        int content = preferredGuiWidth();
        int saved = minechatlm.client.ClientDisplay.recipePanelGuiW();
        int wantGui = saved > 0 ? saved : content;
        wantGui = Math.max(120, wantGui);
        int want = (wantGui + ViewerChrome.CLOSE_GUTTER) * scale;
        if (maxFb <= 0) return 0;
        return Math.min(maxFb, Math.max(scale * (120 + ViewerChrome.CLOSE_GUTTER), want));
    }

    public int minFbWidth() {
        int scale = Math.max(1, (int) Math.round(UiPx.scale()));
        return (120 + ViewerChrome.CLOSE_GUTTER) * scale;
    }

    /** Apply a dragged width (framebuffer px including close gutter). */
    public void applyDragFbWidth(int fbIncludingGutter, boolean persist) {
        int scale = Math.max(1, (int) Math.round(UiPx.scale()));
        int gui = Math.max(120, (int) Math.round(fbIncludingGutter / (double) scale) - ViewerChrome.CLOSE_GUTTER);
        minechatlm.client.ClientDisplay.setRecipePanelGuiW(gui, persist);
    }

    private int preferredGuiWidth() {
        int need = ViewerChrome.MIN_WIDTH;
        if (book != null) {
            for (var c : book.categories) {
                int dw = Math.max(c.displayWidth, 16);
                // insets 8+8, card pad already in display, + right buttons 16
                need = Math.max(need, dw + ViewerChrome.CARD_PAD + 16 + 16);
            }
            for (var r : book.recipes) {
                if (r.displayWidth > 0) {
                    need = Math.max(need, r.displayWidth + ViewerChrome.CARD_PAD + 16 + 16);
                }
            }
        }
        if ((need & 1) == 1) need++;
        return need;
    }

    private UnifiedRecipeBook safeLookup() {
        try {
            UnifiedRecipeBook b = adapter.lookup(focus, usages);
            return b == null ? emptyBook("沒有結果。") : b;
        } catch (Throwable t) {
            return emptyBook("讀取配方時發生錯誤。");
        }
    }

    private UnifiedRecipeBook emptyBook(String warn) {
        UnifiedRecipeBook b = new UnifiedRecipeBook();
        b.warnings.add(warn);
        return b;
    }

    public void layout(int x, int y, int w, int h) {
        this.x = x; this.y = y; this.w = w; this.h = h;
        double s = UiPx.scale();
        if (s <= 0) s = 1;
        if (layoutValid && book == lastBook && x == lastX && y == lastY && w == lastW && h == lastH
                && catIndex == lastCat && pageIndex == lastPage && forceFallback == lastFallback && s == lastScale) {
            return;
        }
        gx = (int) Math.floor(x / s);
        gy = (int) Math.floor(y / s);
        gw = Math.max(1, (int) Math.floor(w / s));
        gh = Math.max(1, (int) Math.floor(h / s));
        // Tabs hang in the top 26 GUI px; close sits in the right gutter.
        panelX = gx;
        panelY = gy + 26;
        panelW = Math.max(56, gw - ViewerChrome.CLOSE_GUTTER);
        panelH = Math.max(64, gh - 26);
        if ((panelW & 1) == 1) panelW--;
        minW = Math.min(panelW, Math.max(56, ViewerChrome.MIN_WIDTH));
        if (panelW < ViewerChrome.MIN_WIDTH) minW = panelW;
        buttonOff = (panelW - minW) / 2;
        int tabExtra = (Math.max(0, minW - 32) % 24) / 2;
        tabOff = buttonOff + tabExtra;
        tabPageSize = Math.max(1, (minW - 32) / 24);
        closeX = panelX + panelW + 1;
        closeY = panelY - 18;
        rebuildPages();
        lastBook = book;
        lastX = x;
        lastY = y;
        lastW = w;
        lastH = h;
        lastCat = catIndex;
        lastPage = pageIndex;
        lastFallback = forceFallback;
        lastScale = s;
        layoutValid = true;
    }

    public void tick() {
        for (Card c : cards) {
            if (c.view != null) {
                try { c.view.tick(); } catch (Throwable ignored) {}
            }
        }
    }

    public void render(GuiGraphics g, int fmx, int fmy, float partial) {
        if (!open) return;
        layout(x, y, w, h);
        int mx = gui(fmx);
        int my = gui(fmy);

        UiPx.end(g);
        try {
            hoverTip = "";
            hoverStack = null;
            hoverItem = ItemStack.EMPTY;
            ViewerChrome.prepare(g);
            ViewerChrome.panel(g, panelX, panelY, panelW, panelH);
            drawTabs(g, mx, my, partial);
            drawBars(g, mx, my);
            drawWorkstations(g, mx, my);
            drawCards(g, mx, my, partial);
            drawClose(g, mx, my);
            if (book != null && !book.warnings.isEmpty() && currentList().isEmpty()) {
                String warn = book.warnings.get(0);
                Font font = Minecraft.getInstance().font;
                g.drawString(font, ViewerChrome.ellipsize(warn, panelW - 20),
                        panelX + 8, panelY + ViewerChrome.HEADER, 0xFFAA2222, true);
            }
            // Tooltips are drawn later, after the panel scissor is flushed
            // and popped, so they are not clipped at min width.
        } finally {
            UiPx.begin(g);
        }
    }

    /**
     * Draw the hover tooltip in vanilla GUI space, with no scissor. Call after
     * the advisor has ended its framebuffer pose and flushed, so a min-width
     * panel cannot clip the name or the mod-source footer.
     */
    public void renderTooltip(GuiGraphics g, int fmx, int fmy) {
        if (!open) return;
        int mx = gui(fmx);
        int my = gui(fmy);
        g.flush();
        UiPx.clearScissors(g);
        drawTooltip(g, mx, my);
        g.flush();
    }

    private void drawTabs(GuiGraphics g, int mx, int my, float partial) {
        if (book == null || book.categories.isEmpty()) return;
        clampTabPage();
        boolean many = book.categories.size() > tabPageSize;
        int axL = panelX + 2 + buttonOff + (Math.max(0, minW - 32) % 24) / 2;
        int axR = panelX + minW - 14 + buttonOff - (Math.max(0, minW - 32) % 24) / 2;
        int ay = panelY - 18;
        ViewerChrome.button(g, axL, ay, ViewerChrome.BTN_LEFT,
                ViewerChrome.btnV(many, hit(mx, my, axL, ay, 12, 12) && many));
        ViewerChrome.button(g, axR, ay, ViewerChrome.BTN_RIGHT,
                ViewerChrome.btnV(many, hit(mx, my, axR, ay, 12, 12) && many));

        int tp = tabPage * tabPageSize;
        int off = 0;
        for (int i = tp; i < book.categories.size() && i < tp + tabPageSize; i++) {
            var c = book.categories.get(i);
            boolean on = i == catIndex;
            int tx = panelX + tabOff + off * 24 + 16;
            int ty = panelY - 24;
            ViewerChrome.tab(g, tx, ty, on);
            int ix = tx + 4;
            int iy = panelY - 20 - (on ? 2 : 0);
            if (adapter != null) {
                try { adapter.renderCategoryIcon(c, g, ix, iy, partial); }
                catch (Throwable t) { ViewerChrome.item(g, tabIcon(c), ix, iy); }
            } else {
                ViewerChrome.item(g, tabIcon(c), ix, iy);
            }
            // Stop the tab hit box at the panel top so the title tooltip doesn't
            // sit on top of the category bar (reviewer tooltip-overlap).
            int tabHitH = Math.max(1, panelY - (ty - 2));
            if (hit(mx, my, tx, ty - 2, 24, tabHitH) && !on) {
                String tip = c.title == null || c.title.isBlank() ? c.id : c.title;
                if (tip != null && !tip.isBlank()) hoverTip = tip;
            }
            off++;
        }
    }

    private void drawBars(GuiGraphics g, int mx, int my) {
        int barX = panelX + 19 + buttonOff;
        int barW = Math.max(12, minW - 38);
        ViewerChrome.insetBar(g, barX, panelY + 5, barW, 12);
        ViewerChrome.insetBar(g, barX, panelY + 19, barW, 12);

        boolean manyCats = book != null && book.categories.size() > 1;
        boolean manyPages = pageCount() > 1;
        int lx = panelX + 5 + buttonOff;
        int rx = panelX + minW - 17 + buttonOff;
        ViewerChrome.button(g, lx, panelY + 5, ViewerChrome.BTN_LEFT,
                ViewerChrome.btnV(manyCats, hit(mx, my, lx, panelY + 5, 12, 12) && manyCats));
        ViewerChrome.button(g, rx, panelY + 5, ViewerChrome.BTN_RIGHT,
                ViewerChrome.btnV(manyCats, hit(mx, my, rx, panelY + 5, 12, 12) && manyCats));
        ViewerChrome.button(g, lx, panelY + 19, ViewerChrome.BTN_LEFT,
                ViewerChrome.btnV(manyPages, hit(mx, my, lx, panelY + 19, 12, 12) && manyPages));
        ViewerChrome.button(g, rx, panelY + 19, ViewerChrome.BTN_RIGHT,
                ViewerChrome.btnV(manyPages, hit(mx, my, rx, panelY + 19, 12, 12) && manyPages));

        UnifiedRecipeBook.UnifiedCategory cat = currentCategory();
        String title = cat == null ? (usages ? "用途" : "配方")
                : (cat.title == null || cat.title.isBlank() ? cat.id : cat.title);
        title = ViewerChrome.ellipsize(title, Math.max(8, minW - 40));
        boolean catHover = hit(mx, my, barX, panelY + 5, barW, 12);
        ViewerChrome.centeredShadow(g, title, panelX + panelW / 2, panelY + 7,
                catHover ? 0x22FFFF : 0xFFFFFF);
        if (catHover && cat != null) {
            String full = cat.title == null || cat.title.isBlank() ? cat.id : cat.title;
            if (full != null && !full.isBlank()) hoverTip = full;
        }

        int total = pageCount();
        if (total > 0) {
            int shown = pageIndex + 1;
            String page = pageLabel(shown, total, Math.max(8, minW - 40));
            ViewerChrome.centeredShadow(g, page, panelX + panelW / 2, panelY + 21, 0xFFFFFF);
        }
    }

    /** EMI lang keys {@code emi.page} / {@code emi.page.short}; never "第0頁，共0頁". */
    private static String pageLabel(int page, int total, int maxWidth) {
        String full = translatePage("emi.page", page, total);
        Font font = Minecraft.getInstance().font;
        if (full != null && (maxWidth <= 0 || font.width(full) <= maxWidth)) return full;
        String shortForm = translatePage("emi.page.short", page, total);
        if (shortForm != null) return shortForm;
        return full != null ? full : ("Page " + page + " of " + total);
    }

    private static String translatePage(String key, int page, int total) {
        try {
            if (!Language.getInstance().has(key)) return null;
            String s = I18n.get(key, Integer.toString(page), Integer.toString(total));
            if (s == null || s.isBlank() || s.equals(key)) return null;
            return s;
        } catch (Throwable t) {
            return null;
        }
    }

    private void drawWorkstations(GuiGraphics g, int mx, int my) {
        UnifiedRecipeBook.UnifiedCategory c = currentCategory();
        if (c == null || c.workstations.isEmpty()) return;
        int n = Math.min(c.workstations.size(), maxWorkstations());
        if (n <= 0) return;
        int slotX = panelX + 5;
        int slotY = panelY + panelH - ViewerChrome.WS_TRAY + 5;
        ViewerChrome.workstationTray(g, slotX - 5, slotY - 5, 10 + 18 * n, ViewerChrome.WS_TRAY);
        for (int i = 0; i < n; i++) {
            var st = c.workstations.get(i);
            int sx = slotX + i * 18;
            int sy = slotY;
            ViewerChrome.slot(g, sx, sy);
            if (st.item != null && !st.item.isEmpty()) {
                ViewerChrome.item(g, st.item, sx + 1, sy + 1);
            }
            if (hit(mx, my, sx, sy, 18, 18)) {
                hoverTip = st.label();
                if (st.tag != null && !st.tag.isBlank()) hoverTip += "  [" + st.tag + "]";
                if (st.item != null && !st.item.isEmpty()) hoverItem = st.item;
            }
        }
    }

    private boolean hitC(Card c, int mx, int my, int x, int y, int w, int h) {
        return hit(mx, my, c.sx(x), c.sy(y), c.sw(w), c.sh(h));
    }

    /** View-local X, inverting the card pose {@code translate(card); scale; translate(view-card)}. */
    private double viewLocalX(Card c, int mx) {
        float s = c.scale <= 0 ? 1f : c.scale;
        return (mx - c.cardX) / (double) s - (c.viewX - c.cardX);
    }

    private double viewLocalY(Card c, int my) {
        float s = c.scale <= 0 ? 1f : c.scale;
        return (my - c.cardY) / (double) s - (c.viewY - c.cardY);
    }

    /**
     * Hit-test the scaled native view, inflated by 2 GUI px so a rounded scale
     * at GUI scale 3 does not miss the output slot on the right edge.
     */
    private boolean hitView(Card c, int mx, int my) {
        int x = c.sx(c.viewX) - 2;
        int y = c.sy(c.viewY) - 2;
        int w = c.sw(c.viewW) + 4;
        int h = c.sh(c.viewH) + 4;
        return hit(mx, my, x, y, w, h);
    }

    private void drawCards(GuiGraphics g, int mx, int my, float partial) {
        int bodyLeft = panelX + 8;
        int bodyTop = panelY + ViewerChrome.HEADER;
        int bodyW = panelW - 16;
        int bodyH = recipeSpaceH();
        g.enableScissor(bodyLeft, bodyTop, bodyLeft + bodyW, bodyTop + Math.max(1, bodyH));
        try {
            for (Card c : cards) {
                g.pose().pushPose();
                g.pose().translate(c.cardX, c.cardY, 0);
                g.pose().scale(c.scale, c.scale, 1f);
                ViewerChrome.recipeCard(g, 0, 0, c.cardW, c.cardH);
                if (c.view != null) {
                    g.pose().pushPose();
                    g.pose().translate(c.viewX - c.cardX, c.viewY - c.cardY, 0);
                    try {
                        // Off-screen mouse: native widgets must not draw tooltips
                        // inside the card scissor (they get their footer clipped).
                        c.view.render(g, -10000, -10000, partial);
                    } catch (Throwable ignored) {}
                    g.pose().popPose();
                    if (hitView(c, mx, my)) {
                        try {
                            var hit = c.view.hit(viewLocalX(c, mx), viewLocalY(c, my));
                            if (hit != null) {
                                hoverStack = hit;
                                hoverTip = hit.label();
                                if (hit.amount > 1) hoverTip += " ×" + hit.amount;
                                if (hit.tag != null && !hit.tag.isBlank()) hoverTip += "  [" + hit.tag + "]";
                                if (hit.item != null && !hit.item.isEmpty()) hoverItem = hit.item;
                            }
                        } catch (Throwable ignored) {}
                    }
                } else {
                    renderFallback(g, c, mx, my);
                }
                g.pose().popPose();
                drawRecipeButtons(g, c, mx, my);
            }
        } finally {
            g.disableScissor();
        }
    }

    private void drawRecipeButtons(GuiGraphics g, Card c, int mx, int my) {
        // Top to bottom: heart, tree, +  (matches JEI / EMI default, tree, fill)
        boolean hH = hitC(c, mx, my, c.heartX, c.btnY0, 12, 12);
        boolean tH = hitC(c, mx, my, c.treeX, c.btnY1, 12, 12);
        boolean pH = hitC(c, mx, my, c.plusX, c.btnY2, 12, 12);
        int heartState = adapter == null ? 0 : adapter.bookmarkState(c.rec);
        ViewerChrome.button(g, c.sx(c.heartX), c.sy(c.btnY0), ViewerChrome.BTN_HEART, ViewerChrome.heartV(heartState, hH));
        ViewerChrome.button(g, c.sx(c.treeX),  c.sy(c.btnY1), ViewerChrome.BTN_TREE,  ViewerChrome.btnV(true, tH));
        boolean canFill = adapter != null && adapter.canFill(c.rec);
        ViewerChrome.button(g, c.sx(c.plusX),  c.sy(c.btnY2), ViewerChrome.BTN_PLUS,  ViewerChrome.btnV(canFill, pH && canFill));
        if (hH) {
            String tip = adapter == null ? "" : adapter.bookmarkTooltip(c.rec);
            hoverTip = (tip == null || tip.isBlank()) ? "Set Default" : tip;
        }
        if (tH) hoverTip = "配方樹（在檢視器中開啟）";
        if (pH) {
            String tip = adapter == null ? "" : adapter.fillTooltip(c.rec);
            hoverTip = (tip == null || tip.isBlank()) ? (canFill ? "Fill recipe" : "Inapplicable") : tip;
        }
    }

    private void drawClose(GuiGraphics g, int mx, int my) {
        boolean hover = hit(mx, my, closeX, closeY, 12, 12);
        ViewerChrome.bevel(g, closeX, closeY, 12, 12,
                hover ? 0xFFE0E0E0 : 0xFFA0A0A0, 0xFFFFFFFF, 0xFF373737, 1);
        Font font = Minecraft.getInstance().font;
        g.drawString(font, "×", closeX + 3, closeY + 2, hover ? 0xFF202020 : 0xFF202020, false);
        if (hover) hoverTip = "關閉";
    }

    private void drawTooltip(GuiGraphics g, int mx, int my) {
        if (hoverItem != null && !hoverItem.isEmpty()) {
            // mx/my are already GUI coords; draw outside any leftover scaled pose.
            UiPx.itemTooltip(g, hoverItem, mx, my, mx - 8, my - 8, 16, 16);
            return;
        }
        if (hoverTip == null || hoverTip.isBlank()) return;
        UiPx.inGuiSpace(g, () -> {
            Font font = Minecraft.getInstance().font;
            var win = Minecraft.getInstance().getWindow();
            int screenW = win.getGuiScaledWidth();
            int screenH = win.getGuiScaledHeight();
            int tw = font.width(hoverTip) + 6;
            int th = 12;
            int tx = mx + 12;
            int ty = my - 16;
            if (tx + tw > screenW - 2) tx = Math.max(2, screenW - 2 - tw);
            if (tx < 2) tx = 2;
            if (ty < 2) ty = my + 12;
            if (ty + th > screenH - 2) ty = Math.max(2, screenH - 2 - th);
            g.fill(tx, ty, tx + tw, ty + th, 0xF0100010);
            g.renderOutline(tx, ty, tw, th, 0xFF5000FF);
            g.drawString(font, hoverTip, tx + 3, ty + 2, 0xFFFFFF, false);
        });
    }

    private void renderFallback(GuiGraphics g, Card c, int mx, int my) {
        if (c.rec == null) return;
        int size = 16, gap = 2, col = 0, row = 0;
        int originX = c.viewX - c.cardX;
        int originY = c.viewY - c.cardY;
        for (var slot : c.rec.slots) {
            int sx, sy, absX, absY;
            if (slot.hasPos) {
                sx = originX + slot.x;
                sy = originY + slot.y;
                absX = c.viewX + slot.x;
                absY = c.viewY + slot.y;
            } else {
                sx = originX + col * (size + gap);
                sy = originY + row * (size + gap);
                absX = c.viewX + col * (size + gap);
                absY = c.viewY + row * (size + gap);
                col++;
                if (col >= 3) { col = 0; row++; }
            }
            ViewerChrome.slot(g, sx, sy);
            var st = slot.current((int) (System.currentTimeMillis() / 1000L));
            if (st != null && st.item != null && !st.item.isEmpty()) {
                ViewerChrome.item(g, st.item, sx + 1, sy + 1);
            }
            if (hitC(c, mx, my, absX, absY, 18, 18) && st != null) {
                hoverStack = st;
                hoverTip = st.label();
                if (st.item != null && !st.item.isEmpty()) hoverItem = st.item;
            }
        }
    }

    public boolean contains(int fmx, int fmy) {
        return open && fmx >= x && fmy >= y && fmx < x + w && fmy < y + h;
    }

    public boolean mouseClicked(int fmx, int fmy, int button) {
        if (!open || !contains(fmx, fmy)) return false;
        int mx = gui(fmx);
        int my = gui(fmy);
        if (hit(mx, my, closeX, closeY, 12, 12) && button == 0) {
            close();
            return true;
        }
        // Tab page arrows
        if (book != null && !book.categories.isEmpty()) {
            int axL = panelX + 2 + buttonOff + (Math.max(0, minW - 32) % 24) / 2;
            int axR = panelX + minW - 14 + buttonOff - (Math.max(0, minW - 32) % 24) / 2;
            int ay = panelY - 18;
            int tabPages = tabPageCount();
            if (hit(mx, my, axL, ay, 12, 12) && button == 0) {
                if (tabPages > 1) { tabPage = Math.floorMod(tabPage - 1, tabPages); }
                return true;
            }
            if (hit(mx, my, axR, ay, 12, 12) && button == 0) {
                if (tabPages > 1) { tabPage = Math.floorMod(tabPage + 1, tabPages); }
                return true;
            }
            int tp = tabPage * tabPageSize;
            int off = 0;
            for (int i = tp; i < book.categories.size() && i < tp + tabPageSize; i++) {
                int tx = panelX + tabOff + off * 24 + 16;
                int ty = panelY - 24;
                if (hit(mx, my, tx, ty - 2, 24, 27 + 2) && button == 0) {
                    catIndex = i;
                    pageIndex = 0;
                    tabPage = i / Math.max(1, tabPageSize);
                    layoutValid = false;
                    layout(x, y, w, h);
                    return true;
                }
                off++;
            }
        }
        // Category / page bars
        int lx = panelX + 5 + buttonOff;
        int rx = panelX + minW - 17 + buttonOff;
        if (hit(mx, my, lx, panelY + 5, 12, 12) && button == 0) {
            shiftCategory(-1);
            return true;
        }
        if (hit(mx, my, rx, panelY + 5, 12, 12) && button == 0) {
            shiftCategory(1);
            return true;
        }
        if (hit(mx, my, lx, panelY + 19, 12, 12) && button == 0) {
            shiftPage(-1);
            return true;
        }
        if (hit(mx, my, rx, panelY + 19, 12, 12) && button == 0) {
            shiftPage(1);
            return true;
        }
        // Workstations: drill into that item
        UnifiedRecipeBook.UnifiedCategory cat = currentCategory();
        if (cat != null && !cat.workstations.isEmpty()) {
            int n = Math.min(cat.workstations.size(), maxWorkstations());
            int slotX = panelX + 5;
            int slotY = panelY + panelH - ViewerChrome.WS_TRAY + 5;
            for (int i = 0; i < n; i++) {
                if (hit(mx, my, slotX + i * 18, slotY, 18, 18)) {
                    var st = cat.workstations.get(i);
                    if (st.item != null && !st.item.isEmpty()) {
                        open(st.item, button == 1, false);
                    }
                    return true;
                }
            }
        }
        // Recipe buttons + slot drill-down
        for (Card c : cards) {
            if (hitC(c, mx, my, c.plusX, c.btnY2, 12, 12) && button == 0) {
                if (adapter != null && adapter.canFill(c.rec)) adapter.fill(c.rec);
                return true;
            }
            if (hitC(c, mx, my, c.treeX, c.btnY1, 12, 12) && button == 0) {
                openViewer();
                return true;
            }
            if (hitC(c, mx, my, c.heartX, c.btnY0, 12, 12) && button == 0) {
                if (adapter != null) adapter.toggleBookmark(c.rec);
                return true;
            }
            if (c.view != null && hitView(c, mx, my)) {
                try {
                    var hit = c.view.hit(viewLocalX(c, mx), viewLocalY(c, my));
                    if (hit != null && hit.item != null && !hit.item.isEmpty()) {
                        open(hit.item, button == 1, false);
                        return true;
                    }
                } catch (Throwable ignored) {}
                return true;
            }
            if (hitC(c, mx, my, c.cardX, c.cardY, c.cardW, c.cardH)) return true;
        }
        return true;
    }

    public boolean mouseScrolled(int fmx, int fmy, double sy) {
        if (!open || !contains(fmx, fmy)) return false;
        int mx = gui(fmx);
        int my = gui(fmy);
        if (my < panelY && book != null && book.categories.size() > tabPageSize) {
            int n = tabPageCount();
            if (n > 1) tabPage = Math.floorMod(tabPage + (sy > 0 ? -1 : 1), n);
            return true;
        }
        if (sy > 0) shiftPage(-1);
        else if (sy < 0) shiftPage(1);
        return true;
    }

    private void openViewer() {
        if (adapter != null && focus != null && !focus.isEmpty()) {
            adapter.openInViewer(focus, usages);
        }
    }

    private void shiftCategory(int delta) {
        if (book == null || book.categories.isEmpty()) return;
        catIndex = Math.floorMod(catIndex + delta, book.categories.size());
        pageIndex = 0;
        tabPage = catIndex / Math.max(1, tabPageSize);
        layoutValid = false;
        layout(x, y, w, h);
    }

    private void shiftPage(int delta) {
        int n = pageCount();
        if (n <= 0) return;
        pageIndex = Math.floorMod(pageIndex + delta, n);
        layoutValid = false;
        layout(x, y, w, h);
    }

    private void rebuildPages() {
        cards.clear();
        pages.clear();
        if (book == null) return;
        List<UnifiedRecipeBook.UnifiedRecipe> list = currentList();
        int space = recipeSpaceH();
        List<Integer> cur = new ArrayList<>();
        int hAcc = 0;
        for (int i = 0; i < list.size(); i++) {
            // EMI RecipeTab.bakePages uses RecipeDisplay.getHeight() == displayHeight
            // (no card padding) and fits the next recipe whenever it still goes in.
            int rh = recHeight(list.get(i), viewCache.get(list.get(i)));
            if (!cur.isEmpty() && hAcc + rh > space) {
                pages.add(cur);
                cur = new ArrayList<>();
                hAcc = 0;
            }
            hAcc += rh + ViewerChrome.RECIPE_GAP;
            cur.add(i);
        }
        if (!cur.isEmpty()) pages.add(cur);
        if (pages.isEmpty()) {
            pageIndex = 0;
            return;
        }
        pageIndex = Math.floorMod(pageIndex, pages.size());
        int off = 0;
        int availW = panelW - 16;
        int bodyX = panelX + 8;
        int bodyY = panelY + ViewerChrome.HEADER;
        for (int idx : pages.get(pageIndex)) {
            var rec = list.get(idx);
            NativeRecipeView view = bind(rec);
            int dw = recWidth(rec, view);
            int dh = recHeight(rec, view);
            int cardW = dw + ViewerChrome.CARD_PAD;
            int cardH = dh + ViewerChrome.CARD_PAD;
            int rightW = 16;
            int need = cardW + rightW;
            float scale = need > availW ? (availW / (float) need) : 1f;
            int drawnW = Math.max(1, Math.round(need * scale));
            int wx = bodyX + Math.max(0, (availW - drawnW) / 2);
            int wy = bodyY + off;
            int viewX = wx + 4;
            int viewY = wy + 4;
            // Button column, top→bottom heart / tree / +  (EMI RecipeDisplay.addButtons)
            int rows = Math.max(1, (dh + ViewerChrome.CARD_PAD + 2) / 14);
            int spaceBtn = Math.min(8, dh + 8 - (Math.min(rows, 3) * 14 - 2));
            int bottom = dh + ViewerChrome.CARD_PAD / 2 - 12 - spaceBtn / 2;
            int heartY = viewY + bottom - 28;
            int treeY  = viewY + bottom - 14;
            int plusY  = viewY + bottom;
            int btnX = viewX + dw + 5;
            cards.add(new Card(rec, view, wx, wy, cardW, cardH,
                    viewX, viewY, dw, dh,
                    btnX, btnX, btnX, heartY, treeY, plusY, scale));
            // EMI: off += displayHeight + RECIPE_PADDING (10), not card padding.
            off += Math.max(1, Math.round((dh + ViewerChrome.RECIPE_GAP) * scale));
        }
    }

    private NativeRecipeView bind(UnifiedRecipeBook.UnifiedRecipe rec) {
        if (rec == null || adapter == null || forceFallback) {
            if (rec != null) rec.unknownLayout = true;
            return null;
        }
        if (viewCache.containsKey(rec)) return viewCache.get(rec);
        try {
            NativeRecipeView v = adapter.nativeView(rec);
            if (v == null) rec.unknownLayout = true;
            viewCache.put(rec, v);
            return v;
        } catch (Throwable t) {
            rec.unknownLayout = true;
            viewCache.put(rec, null);
            return null;
        }
    }

    private int recWidth(UnifiedRecipeBook.UnifiedRecipe rec, NativeRecipeView view) {
        if (view != null) return Math.max(1, view.displayWidth());
        if (rec != null && rec.displayWidth > 0) return rec.displayWidth;
        UnifiedRecipeBook.UnifiedCategory c = currentCategory();
        if (c != null) return Math.max(16, c.displayWidth);
        return 120;
    }

    private int recHeight(UnifiedRecipeBook.UnifiedRecipe rec, NativeRecipeView view) {
        if (view != null) return Math.max(1, view.displayHeight());
        if (rec != null && rec.displayHeight > 0) return rec.displayHeight;
        UnifiedRecipeBook.UnifiedCategory c = currentCategory();
        if (c != null) return Math.max(16, c.displayHeight);
        return 60;
    }

    private int recipeSpaceH() {
        // EMI RecipeTab.getVerticalRecipeSpace: backgroundHeight - 46, minus the
        // workstation tray (EMI uses 23; our tray is WS_TRAY so the slot frame
        // stays fully inside the panel and does not overlap the composer).
        int h = panelH - 46;
        UnifiedRecipeBook.UnifiedCategory c = currentCategory();
        if (c != null && !c.workstations.isEmpty() && maxWorkstations() > 0) h -= ViewerChrome.WS_TRAY;
        return Math.max(16, h);
    }

    private int maxWorkstations() {
        return Math.max(0, (panelW - 18) / 18);
    }

    private int pageCount() { return pages.size(); }

    private int tabPageCount() {
        if (book == null || book.categories.isEmpty()) return 1;
        return (book.categories.size() - 1) / Math.max(1, tabPageSize) + 1;
    }

    private void clampTabPage() {
        int n = tabPageCount();
        if (tabPage < 0) tabPage = 0;
        if (tabPage >= n) tabPage = n - 1;
    }

    private static int preferredCategoryIndex(UnifiedRecipeBook book) {
        if (book == null || book.categories.isEmpty()) return 0;
        if (book.preferredCategoryId != null && !book.preferredCategoryId.isBlank()) {
            for (int i = 0; i < book.categories.size(); i++) {
                if (book.preferredCategoryId.equals(book.categories.get(i).id)) return i;
            }
        }
        return 0;
    }

    private UnifiedRecipeBook.UnifiedCategory currentCategory() {
        if (book == null || book.categories.isEmpty()) return null;
        if (catIndex < 0 || catIndex >= book.categories.size()) catIndex = 0;
        return book.categories.get(catIndex);
    }

    private List<UnifiedRecipeBook.UnifiedRecipe> currentList() {
        UnifiedRecipeBook.UnifiedCategory c = currentCategory();
        if (book == null) return List.of();
        if (c == null) return book.recipes;
        return book.recipesIn(c.id);
    }

    private ItemStack tabIcon(UnifiedRecipeBook.UnifiedCategory c) {
        if (c == null) return ItemStack.EMPTY;
        if (c.icon != null && c.icon.item != null && !c.icon.item.isEmpty()) return c.icon.item;
        if (!c.workstations.isEmpty() && c.workstations.get(0).item != null
                && !c.workstations.get(0).item.isEmpty()) {
            return c.workstations.get(0).item;
        }
        return ItemStack.EMPTY;
    }

    private static int gui(int fb) {
        double s = UiPx.scale();
        if (s <= 0) s = 1;
        return (int) Math.floor(fb / s);
    }

    private static boolean hit(int mx, int my, int x, int y, int w, int h) {
        return mx >= x && my >= y && mx < x + w && my < y + h;
    }
}
