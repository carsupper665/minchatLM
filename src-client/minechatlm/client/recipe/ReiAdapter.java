package minechatlm.client.recipe;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import me.shedaniel.math.Rectangle;
import me.shedaniel.rei.api.client.REIRuntime;
import me.shedaniel.rei.api.client.gui.screen.DisplayScreen;
import me.shedaniel.rei.api.client.gui.widgets.Slot;
import me.shedaniel.rei.api.client.gui.widgets.Widget;
import me.shedaniel.rei.api.client.gui.widgets.Widgets;
import me.shedaniel.rei.api.client.overlay.OverlayListWidget;
import me.shedaniel.rei.api.client.registry.category.CategoryRegistry;
import me.shedaniel.rei.api.client.registry.display.DisplayCategory;
import me.shedaniel.rei.api.client.registry.screen.ScreenRegistry;
import me.shedaniel.rei.api.client.view.ViewSearchBuilder;
import me.shedaniel.rei.api.common.category.CategoryIdentifier;
import me.shedaniel.rei.api.common.display.Display;
import me.shedaniel.rei.api.common.entry.EntryIngredient;
import me.shedaniel.rei.api.common.entry.EntryStack;
import me.shedaniel.rei.api.common.entry.type.VanillaEntryTypes;
import me.shedaniel.rei.api.common.util.EntryStacks;
import me.shedaniel.rei.impl.display.DisplaySpec;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;

public final class ReiAdapter implements RecipeAdapter {
    private static final int MAX = 20_000;

    @Override public String viewerId() { return "rei"; }
    @Override public String viewerVersion() { return RecipeAdapters.modVersion("roughlyenoughitems"); }

    @Override
    public ItemStack hoveredStack(double mx, double my) {
        var runtime = REIRuntime.getInstance();
        var screen = Minecraft.getInstance().screen;
        var overlay = runtime.getOverlay().orElse(null);
        if (overlay != null && runtime.isOverlayVisible() && ScreenRegistry.getInstance().getDeciders(screen)
                .stream().anyMatch(decider -> decider.getRendererProvider() != null)) {
            if (runtime.getSearchTextField().isFocused()) return null;
            var entry = overlay.getFavoritesList().map(OverlayListWidget::getFocusedStack)
                    .filter(stack -> !stack.isEmpty()).orElseGet(() -> overlay.getEntryList().getFocusedStack());
            if (entry.getType() == VanillaEntryTypes.ITEM) return entry.castValue();
        }
        if (screen instanceof DisplayScreen) {
            for (Slot slot : Widgets.<Slot>walk(screen.children(), widget -> widget instanceof Slot)) {
                var entry = slot.getCurrentEntry();
                if (slot.containsMouse(mx, my) && entry.getType() == VanillaEntryTypes.ITEM) return entry.castValue();
            }
        }
        return ItemStack.EMPTY;
    }

    @Override
    public boolean isReady() {
        try {
            return me.shedaniel.rei.api.client.registry.display.DisplayRegistry.getInstance() != null;
        } catch (Throwable t) {
            return false;
        }
    }

    @Override
    public UnifiedRecipeBook lookup(ItemStack stack, boolean usages) {
        UnifiedRecipeBook book = UnifiedRecipeBook.create("rei", viewerVersion(), stack, usages);
        if (stack == null || stack.isEmpty()) {
            book.warnings.add("沒有有效的物品焦點。");
            return book;
        }
        try {
            EntryStack<ItemStack> focus = EntryStacks.of(stack.copy());
            ViewSearchBuilder b = ViewSearchBuilder.builder();
            if (usages) b.addUsagesFor(focus);
            else b.addRecipesFor(focus);
            b.processingVisibilityHandlers(true);
            Map<String, UnifiedRecipeBook.UnifiedCategory> cats = new LinkedHashMap<>();
            int n = 0;
            var stream = b.streamDisplays();
            for (var it = stream.iterator(); it.hasNext(); ) {
                DisplaySpec spec = it.next();
                Display display = spec == null ? null : spec.provideInternalDisplay();
                if (display == null) continue;
                if (n >= MAX) {
                    book.warnings.add("結果超過 " + MAX + " 筆，已截斷。");
                    break;
                }
                UnifiedRecipeBook.UnifiedCategory uc = categoryOf(display, cats);
                book.recipes.add(convert(display, uc));
                n++;
            }
            book.categories.addAll(cats.values());
            book.finishLookup();
        } catch (Throwable t) {
            book.warnings.add("讀取 REI 配方時發生錯誤：" + t.getClass().getSimpleName()
                    + (t.getMessage() == null ? "" : ": " + t.getMessage()));
        }
        return book;
    }

    private UnifiedRecipeBook.UnifiedCategory categoryOf(Display display,
            Map<String, UnifiedRecipeBook.UnifiedCategory> cats) {
        CategoryIdentifier<?> ident = display.getCategoryIdentifier();
        String id = identToString(ident);
        if (cats.containsKey(id)) return cats.get(id);
        UnifiedRecipeBook.UnifiedCategory c = new UnifiedRecipeBook.UnifiedCategory();
        c.id = id;
        try {
            var conf = CategoryRegistry.getInstance().tryGet(ident);
            if (conf.isPresent()) {
                DisplayCategory<?> cat = conf.get().getCategory();
                c.title = cat.getTitle() == null ? id : cat.getTitle().getString();
                c.displayHeight = Math.max(16, cat.getDisplayHeight());
                try { c.displayWidth = Math.max(16, cat.getDisplayWidth(cast(display))); }
                catch (Throwable t) { c.displayWidth = 150; }
                for (EntryIngredient ws : conf.get().getWorkstations()) {
                    if (ws == null || ws.isEmpty()) continue;
                    UnifiedRecipeBook.UnifiedStack st = fromEntry(ws.get(0));
                    if (st != null) c.workstations.add(st);
                }
                if (c.icon == null && !c.workstations.isEmpty()) c.icon = c.workstations.get(0);
            } else {
                c.title = id;
            }
        } catch (Throwable t) {
            c.title = id;
        }
        cats.put(id, c);
        return c;
    }

    @SuppressWarnings("unchecked")
    private static <T extends Display> T cast(Display d) { return (T) d; }

    private static String identToString(CategoryIdentifier<?> ident) {
        if (ident == null) return "unknown";
        try {
            ResourceLocation loc = ident.getIdentifier();
            if (loc != null) return loc.toString();
        } catch (Throwable ignored) {}
        try { return ident.getNamespace() + ":" + ident.getPath(); }
        catch (Throwable t) { return String.valueOf(ident); }
    }

    @SuppressWarnings({"rawtypes", "unchecked"})
    private UnifiedRecipeBook.UnifiedRecipe convert(Display display, UnifiedRecipeBook.UnifiedCategory uc) {
        UnifiedRecipeBook.UnifiedRecipe ur = new UnifiedRecipeBook.UnifiedRecipe();
        ur.categoryId = uc.id;
        ur.nativeHandle = display;
        try {
            display.getDisplayLocation().ifPresent(loc -> ur.id = loc.toString());
        } catch (Throwable ignored) {}
        List<Widget> widgets = null;
        try {
            var conf = CategoryRegistry.getInstance().tryGet(display.getCategoryIdentifier());
            if (conf.isPresent()) {
                DisplayCategory cat = conf.get().getCategory();
                int w = Math.max(16, cat.getDisplayWidth(display));
                int h = Math.max(16, cat.getDisplayHeight());
                ur.displayWidth = w;
                ur.displayHeight = h;
                uc.displayWidth = Math.max(uc.displayWidth, w);
                uc.displayHeight = Math.max(uc.displayHeight, h);
                widgets = cat.setupDisplay(display, new Rectangle(0, 0, w, h));
            }
        } catch (Throwable t) {
            ur.adapterError = t.getClass().getSimpleName();
            ur.unknownLayout = true;
        }
        if (widgets != null) {
            for (Widget w : widgets) {
                if (!(w instanceof Slot slot)) continue;
                ur.slots.add(fromReiSlot(slot));
            }
        }
        if (ur.slots.isEmpty()) {
            ur.unknownLayout = true;
            uc.unknown = true;
            addEntries(ur, display.getInputEntries(), "input");
            addEntries(ur, display.getOutputEntries(), "output");
        }
        return ur;
    }

    private void addEntries(UnifiedRecipeBook.UnifiedRecipe ur, List<EntryIngredient> list, String role) {
        if (list == null) return;
        for (EntryIngredient ing : list) {
            UnifiedRecipeBook.UnifiedSlot s = new UnifiedRecipeBook.UnifiedSlot();
            s.role = role;
            fillIngredient(s, ing);
            if (!s.alternatives.isEmpty()) ur.slots.add(s);
        }
    }

    private UnifiedRecipeBook.UnifiedSlot fromReiSlot(Slot slot) {
        UnifiedRecipeBook.UnifiedSlot s = new UnifiedRecipeBook.UnifiedSlot();
        byte mark = 0;
        try { mark = slot.getNoticeMark(); } catch (Throwable ignored) {}
        if (mark == Slot.OUTPUT) s.role = "output";
        else if (mark == Slot.INPUT) s.role = "input";
        else s.role = "input";
        try {
            Rectangle b = slot.getInnerBounds();
            if (b == null) b = slot.getBounds();
            if (b != null) {
                s.x = b.x;
                s.y = b.y;
                s.width = Math.max(8, b.width);
                s.height = Math.max(8, b.height);
                s.hasPos = true;
            }
        } catch (Throwable ignored) {}
        try { fillStacks(s, slot.getEntries()); }
        catch (Throwable ignored) {}
        return s;
    }

    private void fillIngredient(UnifiedRecipeBook.UnifiedSlot s, EntryIngredient ing) {
        if (ing == null) return;
        fillStacks(s, ing);
    }

    private void fillStacks(UnifiedRecipeBook.UnifiedSlot s, List<EntryStack<?>> entries) {
        if (entries == null) return;
        int cap = Math.min(entries.size(), 64);
        for (int i = 0; i < cap; i++) {
            UnifiedRecipeBook.UnifiedStack st = fromEntry(entries.get(i));
            if (st != null) s.alternatives.add(st);
        }
        s.cycle = s.alternatives.size() > 1;
    }

    static UnifiedRecipeBook.UnifiedStack fromEntry(EntryStack<?> es) {
        if (es == null) return null;
        UnifiedRecipeBook.UnifiedStack s = new UnifiedRecipeBook.UnifiedStack();
        try {
            if (es.getType() == VanillaEntryTypes.ITEM) {
                ItemStack is = es.castValue();
                return Stacks.fromItem(is);
            }
        } catch (Throwable ignored) {}
        try {
            Object val = es.getValue();
            if (val instanceof ItemStack is) return Stacks.fromItem(is);
            s.type = "fluid";
            ResourceLocation id = es.getIdentifier();
            if (id != null) s.id = id.toString();
            try { s.displayName = es.asFormattedText().getString(); }
            catch (Throwable t) { s.displayName = s.id; }
            try {
                var m = val.getClass().getMethod("getAmount");
                Object a = m.invoke(val);
                if (a instanceof Number n) s.amount = n.longValue();
            } catch (Throwable ignored) {}
            // Architectury FluidStack is typical here.
            if (es.getType() != null && String.valueOf(es.getType()).toLowerCase().contains("fluid")) {
                s.type = "fluid";
                s.unit = "drop";
            } else if (!(val instanceof ItemStack)) {
                s.type = "custom";
            }
            return s;
        } catch (Throwable t) {
            s.type = "custom";
            s.displayName = "未知";
            return s;
        }
    }

    @Override
    public NativeRecipeView nativeView(UnifiedRecipeBook.UnifiedRecipe recipe) {
        if (recipe == null || !(recipe.nativeHandle instanceof Display display)) return null;
        try {
            var conf = CategoryRegistry.getInstance().tryGet(display.getCategoryIdentifier());
            if (conf.isEmpty()) return null;
            DisplayCategory<?> cat = conf.get().getCategory();
            int w = Math.max(16, cat.getDisplayWidth(cast(display)));
            int h = Math.max(16, cat.getDisplayHeight());
            List<Widget> widgets = cat.setupDisplay(cast(display), new Rectangle(0, 0, w, h));
            if (widgets == null || widgets.isEmpty()) return null;
            return new ReiNativeView(w, h, widgets);
        } catch (Throwable t) {
            return null;
        }
    }

    @Override
    public void openInViewer(ItemStack stack, boolean usages) {
        if (stack == null || stack.isEmpty()) return;
        try {
            ViewSearchBuilder b = ViewSearchBuilder.builder();
            EntryStack<ItemStack> focus = EntryStacks.of(stack.copy());
            if (usages) b.addUsagesFor(focus);
            else b.addRecipesFor(focus);
            b.open();
        } catch (Throwable ignored) {}
    }

    static final class ReiNativeView implements NativeRecipeView {
        final int w, h;
        final List<Widget> widgets;
        ReiNativeView(int w, int h, List<Widget> widgets) {
            this.w = w; this.h = h; this.widgets = widgets;
        }
        @Override public int displayWidth() { return w; }
        @Override public int displayHeight() { return h; }
        @Override
        public void render(GuiGraphics g, int localMouseX, int localMouseY, float partial) {
            for (Widget widget : widgets) {
                try { widget.render(g, localMouseX, localMouseY, partial); }
                catch (Throwable ignored) {}
            }
        }
        @Override
        public UnifiedRecipeBook.UnifiedStack hit(double localX, double localY) {
            for (int i = widgets.size() - 1; i >= 0; i--) {
                Widget widget = widgets.get(i);
                if (!(widget instanceof Slot slot)) continue;
                try {
                    if (!slot.containsMouse(localX, localY) && !inBounds(slot, localX, localY)) continue;
                    EntryStack<?> cur = slot.getCurrentEntry();
                    return fromEntry(cur);
                } catch (Throwable ignored) {}
            }
            return null;
        }
        private static boolean inBounds(Slot slot, double x, double y) {
            try {
                Rectangle b = slot.getInnerBounds();
                if (b == null) b = slot.getBounds();
                return b != null && b.contains(x, y);
            } catch (Throwable t) {
                return false;
            }
        }
    }
}
