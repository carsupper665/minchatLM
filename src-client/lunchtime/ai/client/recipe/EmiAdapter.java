package lunchtime.ai.client.recipe;

import dev.emi.emi.api.EmiApi;
import dev.emi.emi.api.recipe.EmiRecipe;
import dev.emi.emi.api.recipe.handler.EmiCraftContext;
import dev.emi.emi.api.recipe.handler.EmiRecipeHandler;
import dev.emi.emi.registry.EmiRecipeFiller;
import dev.emi.emi.api.recipe.EmiRecipeCategory;
import dev.emi.emi.api.recipe.EmiRecipeManager;
import dev.emi.emi.api.stack.EmiIngredient;
import dev.emi.emi.api.stack.EmiStack;
import dev.emi.emi.api.stack.FluidEmiStack;
import dev.emi.emi.api.stack.ItemEmiStack;
import dev.emi.emi.api.stack.ListEmiIngredient;
import dev.emi.emi.api.stack.TagEmiIngredient;
import dev.emi.emi.api.widget.AnimatedTextureWidget;
import dev.emi.emi.api.widget.Bounds;
import dev.emi.emi.api.widget.RecipeFillButtonWidget;
import dev.emi.emi.api.widget.SlotWidget;
import dev.emi.emi.api.widget.TankWidget;
import dev.emi.emi.api.widget.TextWidget;
import dev.emi.emi.api.widget.Widget;
import dev.emi.emi.api.widget.WidgetHolder;
import dev.emi.emi.bom.BoM;
import dev.emi.emi.registry.EmiRecipes;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.client.resources.language.I18n;
import net.minecraft.locale.Language;
import net.minecraft.client.gui.GuiGraphics;
import lunchtime.ai.client.AdvisorScreen;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.material.Fluid;

public final class EmiAdapter implements RecipeAdapter {
    private static final int MAX = 20_000;

    @Override public String viewerId() { return "emi"; }
    @Override public String viewerVersion() { return RecipeAdapters.modVersion("emi"); }

    @Override
    public boolean isReady() {
        try {
            return EmiApi.getRecipeManager() != null;
        } catch (Throwable t) {
            return false;
        }
    }

    @Override
    public UnifiedRecipeBook lookup(ItemStack stack, boolean usages) {
        UnifiedRecipeBook book = new UnifiedRecipeBook();
        book.viewerId = "emi";
        book.viewerVersion = viewerVersion();
        book.usages = usages;
        book.focus = Stacks.fromItem(stack);
        if (stack == null || stack.isEmpty()) {
            book.warnings.add("沒有有效的物品焦點。");
            return book;
        }
        try {
            EmiRecipeManager mgr = EmiApi.getRecipeManager();
            if (mgr == null) {
                book.warnings.add("配方索引尚未就緒。");
                return book;
            }
            EmiStack focus = EmiStack.of(stack);
            List<EmiRecipe> found = collectRecipes(mgr, focus, usages);
            Map<String, UnifiedRecipeBook.UnifiedCategory> cats = new LinkedHashMap<>();
            int n = 0;
            for (EmiRecipe recipe : found) {
                if (recipe == null) continue;
                if (n >= MAX) {
                    book.warnings.add("結果超過 " + MAX + " 筆，已截斷。");
                    break;
                }
                UnifiedRecipeBook.UnifiedCategory cat = categoryOf(mgr, recipe.getCategory(), cats);
                UnifiedRecipeBook.UnifiedRecipe ur = convert(recipe, cat);
                book.recipes.add(ur);
                n++;
            }
            book.categories.addAll(orderCategories(mgr, cats));
            if (!book.categories.isEmpty()) {
                book.preferredCategoryId = book.categories.get(0).id;
            }
            if (book.recipes.isEmpty()) book.warnings.add(usages ? "沒有找到用途。" : "沒有找到配方。");
        } catch (Throwable t) {
            book.warnings.add("讀取 EMI 配方時發生錯誤：" + shortErr(t));
        }
        return book;
    }

    @Override
    public NativeRecipeView nativeView(UnifiedRecipeBook.UnifiedRecipe recipe) {
        if (recipe == null || !(recipe.nativeHandle instanceof EmiRecipe emi)) return null;
        try {
            CollectingHolder holder = new CollectingHolder(emi.getDisplayWidth(), emi.getDisplayHeight());
            emi.addWidgets(holder);
            List<Widget> widgets = new ArrayList<>();
            for (Widget w : holder.widgets) {
                if (w instanceof RecipeFillButtonWidget) continue; // needs a container screen
                // We draw the beveled card ourselves; skip EMI's inner RecipeBackground.
                if (w.getClass().getName().endsWith(".RecipeBackground")) continue;
                widgets.add(w);
            }
            if (widgets.isEmpty()) return null;
            return new EmiNativeView(emi.getDisplayWidth(), emi.getDisplayHeight(), widgets);
        } catch (Throwable t) {
            return null;
        }
    }

    @Override
    public void openInViewer(ItemStack stack, boolean usages) {
        try {
            EmiStack s = EmiStack.of(stack);
            if (usages) EmiApi.displayUses(s);
            else EmiApi.displayRecipes(s);
        } catch (Throwable ignored) {}
    }

    @Override
    public void renderCategoryIcon(UnifiedRecipeBook.UnifiedCategory c, GuiGraphics g, int x, int y, float partial) {
        if (c != null && c.nativeHandle instanceof EmiRecipeCategory raw) {
            try {
                raw.render(g, x, y, partial);
                return;
            } catch (Throwable ignored) {}
        }
        RecipeAdapter.super.renderCategoryIcon(c, g, x, y, partial);
    }

    @Override
    public int bookmarkState(UnifiedRecipeBook.UnifiedRecipe recipe) {
        if (recipe == null || !(recipe.nativeHandle instanceof EmiRecipe emi)) return 0;
        try {
            BoM.DefaultStatus st = BoM.getRecipeStatus(emi);
            if (st == BoM.DefaultStatus.FULL) return 2;
            if (st == BoM.DefaultStatus.PARTIAL) return 1;
        } catch (Throwable ignored) {}
        return 0;
    }

    @Override
    public void toggleBookmark(UnifiedRecipeBook.UnifiedRecipe recipe) {
        if (recipe == null || !(recipe.nativeHandle instanceof EmiRecipe emi)) return;
        try {
            if (BoM.getRecipeStatus(emi) == BoM.DefaultStatus.FULL) BoM.removeRecipe(emi);
            else BoM.addRecipe(emi);
        } catch (Throwable ignored) {}
    }

    @Override
    public String bookmarkTooltip(UnifiedRecipeBook.UnifiedRecipe recipe) {
        int st = bookmarkState(recipe);
        String key = st == 2 ? "tooltip.emi.unset_default" : "tooltip.emi.set_default";
        try {
            if (Language.getInstance().has(key)) return I18n.get(key);
        } catch (Throwable ignored) {}
        return st == 2 ? "Unset Default" : "Set Default";
    }

    @Override
    public boolean canFill(UnifiedRecipeBook.UnifiedRecipe recipe) {
        return fillState(recipe).canFill;
    }

    @Override
    public boolean fill(UnifiedRecipeBook.UnifiedRecipe recipe) {
        FillState st = fillState(recipe);
        if (!st.canFill || st.recipe == null || st.screen == null) return false;
        try {
            int amount = 1;
            return EmiRecipeFiller.performFill(st.recipe, st.screen,
                    EmiCraftContext.Type.FILL_BUTTON, EmiCraftContext.Destination.NONE, amount);
        } catch (Throwable t) {
            return false;
        }
    }

    @Override
    public String fillTooltip(UnifiedRecipeBook.UnifiedRecipe recipe) {
        FillState st = fillState(recipe);
        String key = st.canFill ? "tooltip.emi.fill_recipe"
                : (st.applicable ? "emi.not_enough_ingredients" : "emi.inapplicable");
        try {
            if (Language.getInstance().has(key)) return I18n.get(key);
        } catch (Throwable ignored) {}
        if (st.canFill) return "Fill recipe";
        return st.applicable ? "Not enough ingredients" : "Inapplicable";
    }

    private static final class FillState {
        final boolean canFill, applicable;
        final EmiRecipe recipe;
        final AbstractContainerScreen<?> screen;
        FillState(boolean canFill, boolean applicable, EmiRecipe recipe, AbstractContainerScreen<?> screen) {
            this.canFill = canFill; this.applicable = applicable;
            this.recipe = recipe; this.screen = screen;
        }
    }

    /**
     * Same availability check as EMI's {@code RecipeFillButtonWidget}: a valid
     * handler for the current handled screen, {@code supportsRecipe}, and
     * {@code canCraft} with a FILL_BUTTON context.
     */
    @SuppressWarnings({"rawtypes", "unchecked"})
    private static FillState fillState(UnifiedRecipeBook.UnifiedRecipe recipe) {
        if (recipe == null || !(recipe.nativeHandle instanceof EmiRecipe emi)) {
            return new FillState(false, false, null, null);
        }
        try {
            AbstractContainerScreen<?> hs = handledScreen();
            if (hs == null) return new FillState(false, false, emi, null);
            EmiRecipeHandler handler = EmiRecipeFiller.getFirstValidHandler(emi, hs);
            if (handler == null) return new FillState(false, false, emi, hs);
            var inv = handler.getInventory(hs);
            boolean applicable = handler.supportsRecipe(emi);
            EmiCraftContext context = new EmiCraftContext(hs, inv, EmiCraftContext.Type.FILL_BUTTON);
            boolean can = applicable && handler.canCraft(emi, context);
            return new FillState(can, applicable, emi, hs);
        } catch (Throwable t) {
            return new FillState(false, false, emi, null);
        }
    }

    private static AbstractContainerScreen<?> handledScreen() {
        try {
            AbstractContainerScreen<?> hs = EmiApi.getHandledScreen();
            if (hs != null) return hs;
        } catch (Throwable ignored) {}
        try {
            Screen s = Minecraft.getInstance().screen;
            if (s instanceof AdvisorScreen adv) s = adv.previousScreen();
            if (s instanceof AbstractContainerScreen<?> hs) return hs;
        } catch (Throwable ignored) {}
        return null;
    }

    /**
     * Same recipe set EMI uses for R / U: pruned sources, or pruned inputs plus
     * {@code EmiRecipes.byWorkstation}, then categories in {@code getCategories()} order.
     */
    private static List<EmiRecipe> collectRecipes(EmiRecipeManager mgr, EmiStack focus, boolean usages) {
        List<EmiRecipe> found = new ArrayList<>();
        if (usages) {
            List<EmiRecipe> byInput = mgr.getRecipesByInput(focus);
            found.addAll(pruneUses(byInput, focus));
            for (EmiStack es : focus.getEmiStacks()) {
                found.addAll(workstationRecipes(es));
            }
            return distinctRecipes(found);
        }
        List<EmiRecipe> byOut = mgr.getRecipesByOutput(focus);
        return pruneSources(byOut, focus);
    }

    @SuppressWarnings("unchecked")
    private static List<EmiRecipe> workstationRecipes(EmiStack zero) {
        if (zero == null) return List.of();
        try {
            List<EmiRecipe> list = EmiRecipes.byWorkstation.getOrDefault(zero, List.of());
            return list == null ? List.of() : list;
        } catch (Throwable t) {
            return List.of();
        }
    }

    private static List<EmiRecipe> pruneSources(List<EmiRecipe> list, EmiStack context) {
        if (list == null || list.isEmpty()) return List.of();
        List<EmiRecipe> out = new ArrayList<>();
        for (EmiRecipe r : list) {
            if (r == null) continue;
            try {
                boolean ok = false;
                for (EmiStack i : r.getOutputs()) {
                    if (i != null && i.isEqual(context)) { ok = true; break; }
                }
                if (ok) out.add(r);
            } catch (Throwable t) {
                out.add(r);
            }
        }
        return out;
    }

    private static List<EmiRecipe> pruneUses(List<EmiRecipe> list, EmiIngredient context) {
        if (list == null || list.isEmpty()) return List.of();
        List<EmiRecipe> out = new ArrayList<>();
        for (EmiRecipe r : list) {
            if (r == null) continue;
            try {
                boolean ok = false;
                for (EmiIngredient i : r.getInputs()) {
                    if (containsAll(i, context)) { ok = true; break; }
                }
                if (!ok) {
                    for (EmiIngredient i : r.getCatalysts()) {
                        if (containsAll(i, context)) { ok = true; break; }
                    }
                }
                if (ok) out.add(r);
            } catch (Throwable t) {
                out.add(r);
            }
        }
        out.sort((a, b) -> Integer.compare(smallestPresence(a, context), smallestPresence(b, context)));
        return out;
    }

    private static int smallestPresence(EmiRecipe recipe, EmiIngredient context) {
        int ideal = context.getEmiStacks().size();
        int smallest = Integer.MAX_VALUE;
        try {
            for (EmiIngredient i : recipe.getInputs()) {
                if (containsAll(i, context)) {
                    smallest = Math.min(smallest, i.getEmiStacks().size());
                    if (smallest <= ideal) break;
                }
            }
        } catch (Throwable ignored) {}
        return smallest;
    }

    private static boolean containsAll(EmiIngredient collection, EmiIngredient ingredient) {
        if (collection == null || ingredient == null) return false;
        try {
            outer:
            for (EmiStack ing : ingredient.getEmiStacks()) {
                for (EmiStack col : collection.getEmiStacks()) {
                    if (col.isEqual(ing)) continue outer;
                }
                return false;
            }
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    private static List<EmiRecipe> distinctRecipes(List<EmiRecipe> list) {
        List<EmiRecipe> out = new ArrayList<>();
        Set<EmiRecipe> seen = java.util.Collections.newSetFromMap(new IdentityHashMap<>());
        for (EmiRecipe r : list) {
            if (r != null && seen.add(r)) out.add(r);
        }
        return out;
    }

    private static List<UnifiedRecipeBook.UnifiedCategory> orderCategories(
            EmiRecipeManager mgr, Map<String, UnifiedRecipeBook.UnifiedCategory> cats) {
        List<UnifiedRecipeBook.UnifiedCategory> sorted = new ArrayList<>();
        LinkedHashSet<String> used = new LinkedHashSet<>();
        try {
            List<EmiRecipeCategory> order = mgr.getCategories();
            if (order != null) {
                for (EmiRecipeCategory raw : order) {
                    String id = raw == null || raw.getId() == null ? "unknown" : raw.getId().toString();
                    UnifiedRecipeBook.UnifiedCategory c = cats.get(id);
                    if (c != null && used.add(id)) sorted.add(c);
                }
            }
        } catch (Throwable ignored) {}
        for (UnifiedRecipeBook.UnifiedCategory c : cats.values()) {
            if (used.add(c.id)) sorted.add(c);
        }
        return sorted;
    }

    private UnifiedRecipeBook.UnifiedCategory categoryOf(EmiRecipeManager mgr, EmiRecipeCategory raw,
            Map<String, UnifiedRecipeBook.UnifiedCategory> cats) {
        String id = raw == null || raw.getId() == null ? "unknown" : raw.getId().toString();
        UnifiedRecipeBook.UnifiedCategory existing = cats.get(id);
        if (existing != null) return existing;
        UnifiedRecipeBook.UnifiedCategory c = new UnifiedRecipeBook.UnifiedCategory();
        c.id = id;
        c.nativeHandle = raw;
        try {
            Component name = raw == null ? null : raw.getName();
            c.title = name == null ? id : name.getString();
        } catch (Throwable t) {
            c.title = id;
        }
        if (raw != null && raw.icon instanceof EmiStack es) c.icon = fromEmiStack(es);
        try {
            if (raw != null) {
                for (EmiIngredient ws : mgr.getWorkstations(raw)) {
                    UnifiedRecipeBook.UnifiedSlot tmp = new UnifiedRecipeBook.UnifiedSlot();
                    fillFromIngredient(tmp, ws, "catalyst");
                    if (!tmp.alternatives.isEmpty()) c.workstations.add(tmp.alternatives.get(0));
                }
            }
        } catch (Throwable ignored) {}
        if (c.icon == null && !c.workstations.isEmpty()) c.icon = c.workstations.get(0);
        cats.put(id, c);
        return c;
    }

    private UnifiedRecipeBook.UnifiedRecipe convert(EmiRecipe recipe, UnifiedRecipeBook.UnifiedCategory cat) {
        UnifiedRecipeBook.UnifiedRecipe ur = new UnifiedRecipeBook.UnifiedRecipe();
        ur.nativeHandle = recipe;
        ur.categoryId = cat.id;
        try {
            ur.displayWidth = recipe.getDisplayWidth();
            ur.displayHeight = recipe.getDisplayHeight();
        } catch (Throwable ignored) {}
        try {
            ResourceLocation id = recipe.getId();
            if (id != null) ur.id = id.toString();
        } catch (Throwable ignored) {}
        cat.displayWidth = Math.max(cat.displayWidth, recipe.getDisplayWidth());
        cat.displayHeight = Math.max(cat.displayHeight, recipe.getDisplayHeight());
        // Fill slots from EMI I/O lists (cheap; do not call addWidgets here —
        // that is too expensive for a 100+ page workstation lookup). The native
        // view still builds widgets when a page is shown. RecipePrompt needs
        // these slots so it can list ingredients instead of 「無法讀出材料清單」.
        try { addList(ur, recipe.getInputs(), "input"); } catch (Throwable ignored) {}
        try { addList(ur, recipe.getCatalysts(), "catalyst"); } catch (Throwable ignored) {}
        try {
            List<EmiStack> outs = recipe.getOutputs();
            if (outs != null) {
                for (EmiStack out : outs) {
                    UnifiedRecipeBook.UnifiedSlot s = new UnifiedRecipeBook.UnifiedSlot();
                    fillFromIngredient(s, out, "output");
                    ur.slots.add(s);
                }
            }
        } catch (Throwable ignored) {}
        return ur;
    }

    private void addList(UnifiedRecipeBook.UnifiedRecipe ur, List<? extends EmiIngredient> list, String role) {
        if (list == null) return;
        for (EmiIngredient ing : list) {
            UnifiedRecipeBook.UnifiedSlot s = new UnifiedRecipeBook.UnifiedSlot();
            s.role = role;
            fillFromIngredient(s, ing, role);
            ur.slots.add(s);
        }
    }

    private UnifiedRecipeBook.UnifiedSlot fromSlotWidget(SlotWidget slot, EmiRecipe recipe) {
        UnifiedRecipeBook.UnifiedSlot s = new UnifiedRecipeBook.UnifiedSlot();
        Bounds b = slot.getBounds();
        if (b != null) {
            s.x = b.x();
            s.y = b.y();
            s.width = Math.max(8, b.width());
            s.height = Math.max(8, b.height());
            s.hasPos = true;
        }
        boolean catalyst = boolField(slot, "catalyst");
        boolean output = boolField(slot, "output");
        if (slot instanceof TankWidget) s.role = output ? "output" : "input";
        else if (catalyst) s.role = "catalyst";
        else if (output) s.role = "output";
        else s.role = "input";
        // Confirm against recipe IO lists when the flag is unset.
        if (!catalyst && !output) {
            EmiIngredient st = slot.getStack();
            if (containsIng(recipe.getCatalysts(), st)) s.role = "catalyst";
            else if (containsStack(recipe.getOutputs(), st)) s.role = "output";
        }
        fillFromIngredient(s, slot.getStack(), s.role);
        return s;
    }

    private static boolean containsIng(List<EmiIngredient> list, EmiIngredient ing) {
        if (list == null || ing == null) return false;
        for (EmiIngredient x : list) {
            if (x == ing || EmiIngredient.areEqual(x, ing)) return true;
        }
        return false;
    }

    private static boolean containsStack(List<EmiStack> list, EmiIngredient ing) {
        if (list == null || ing == null) return false;
        for (EmiStack x : list) {
            if (x == ing || EmiIngredient.areEqual(x, ing)) return true;
        }
        return false;
    }

    private void fillFromIngredient(UnifiedRecipeBook.UnifiedSlot slot, EmiIngredient ing, String role) {
        slot.role = role;
        if (ing == null) return;
        try {
            float chance = ing.getChance();
            if (chance > 0 && chance < 1) slot.chance = chance;
        } catch (Throwable ignored) {}
        if (ing instanceof TagEmiIngredient tag) {
            try {
                slot.tag = tag.key.location().toString();
            } catch (Throwable ignored) {}
        }
        List<EmiStack> stacks;
        try {
            stacks = ing.getEmiStacks();
        } catch (Throwable t) {
            stacks = List.of();
        }
        if (stacks == null || stacks.isEmpty()) {
            if (ing instanceof EmiStack es) slot.alternatives.add(fromEmiStack(es));
            return;
        }
        int cap = Math.min(stacks.size(), 64);
        for (int i = 0; i < cap; i++) {
            slot.alternatives.add(fromEmiStack(stacks.get(i)));
        }
        slot.cycle = slot.alternatives.size() > 1;
        if (slot.tag.isEmpty() && ing instanceof ListEmiIngredient) {
            // keep tag empty; alternatives already filled
        }
    }

    static UnifiedRecipeBook.UnifiedStack fromEmiStack(EmiStack es) {
        UnifiedRecipeBook.UnifiedStack s = new UnifiedRecipeBook.UnifiedStack();
        if (es == null || es.isEmpty()) return s;
        try { s.amount = es.getAmount(); } catch (Throwable ignored) {}
        try {
            Component name = es.getName();
            if (name != null) s.displayName = name.getString();
        } catch (Throwable ignored) {}
        try {
            ResourceLocation id = es.getId();
            if (id != null) s.id = id.toString();
        } catch (Throwable ignored) {}
        if (es instanceof FluidEmiStack || es.getKey() instanceof Fluid) {
            s.type = "fluid";
            s.unit = "drop";
        } else if (es instanceof ItemEmiStack || !es.getItemStack().isEmpty()) {
            s.type = "item";
            try {
                ItemStack is = es.getItemStack();
                if (is != null && !is.isEmpty()) {
                    s.item = is.copy();
                    if (s.amount > 0 && s.amount <= 64) s.item.setCount((int) Math.min(64, s.amount));
                }
            } catch (Throwable ignored) {}
        } else {
            s.type = "custom";
        }
        return s;
    }

    private static String textOf(Widget w) {
        try {
            for (Field f : w.getClass().getDeclaredFields()) {
                f.setAccessible(true);
                Object v = f.get(w);
                if (v instanceof Component c) return c.getString();
                if (v instanceof net.minecraft.util.FormattedCharSequence) {
                    StringBuilder sb = new StringBuilder();
                    ((net.minecraft.util.FormattedCharSequence) v).accept((i, style, cp) -> {
                        sb.appendCodePoint(cp);
                        return true;
                    });
                    return sb.toString();
                }
            }
        } catch (Throwable ignored) {}
        return null;
    }

    private static boolean boolField(Object o, String name) {
        try {
            Field f = findField(o.getClass(), name);
            if (f == null) return false;
            f.setAccessible(true);
            return f.getBoolean(o);
        } catch (Throwable t) {
            return false;
        }
    }

    private static Integer intField(Object o, String name) {
        try {
            Field f = findField(o.getClass(), name);
            if (f == null) return null;
            f.setAccessible(true);
            return f.getInt(o);
        } catch (Throwable t) {
            return null;
        }
    }

    private static Field findField(Class<?> c, String name) {
        while (c != null && c != Object.class) {
            try { return c.getDeclaredField(name); }
            catch (NoSuchFieldException e) { c = c.getSuperclass(); }
        }
        return null;
    }

    private static String shortErr(Throwable t) {
        String m = t.getClass().getSimpleName();
        if (t.getMessage() != null && !t.getMessage().isBlank()) m += ": " + t.getMessage();
        if (m.length() > 160) m = m.substring(0, 157) + "…";
        return m;
    }

    static final class CollectingHolder implements WidgetHolder {
        final int width, height;
        final List<Widget> widgets = new ArrayList<>();
        CollectingHolder(int width, int height) {
            this.width = Math.max(1, width);
            this.height = Math.max(1, height);
        }
        @Override public int getWidth() { return width; }
        @Override public int getHeight() { return height; }
        @Override public <T extends Widget> T add(T widget) {
            if (widget != null) widgets.add(widget);
            return widget;
        }
    }

    static final class EmiNativeView implements NativeRecipeView {
        final int w, h;
        final List<Widget> widgets;
        EmiNativeView(int w, int h, List<Widget> widgets) {
            this.w = Math.max(1, w);
            this.h = Math.max(1, h);
            this.widgets = widgets;
        }
        @Override public int displayWidth() { return w; }
        @Override public int displayHeight() { return h; }
        @Override
        public void render(GuiGraphics g, int localMouseX, int localMouseY, float partial) {
            for (Widget wgt : widgets) {
                try { wgt.render(g, localMouseX, localMouseY, partial); }
                catch (Throwable ignored) {}
            }
        }
        @Override
        public UnifiedRecipeBook.UnifiedStack hit(double localX, double localY) {
            int x = (int) Math.floor(localX);
            int y = (int) Math.floor(localY);
            // Top-most slot wins (later widgets are usually overlays).
            for (int i = widgets.size() - 1; i >= 0; i--) {
                Widget wgt = widgets.get(i);
                if (!(wgt instanceof SlotWidget slot)) continue;
                Bounds b = slot.getBounds();
                if (b == null) continue;
                // 1 px slack: at a non-1 card scale the cursor can land on a
                // rounded edge that floor() puts just outside the bounds.
                boolean inside = b.contains(x, y)
                        || b.contains(x - 1, y) || b.contains(x + 1, y)
                        || b.contains(x, y - 1) || b.contains(x, y + 1);
                if (!inside) continue;
                EmiIngredient ing = slot.getStack();
                if (ing == null) continue;
                List<EmiStack> stacks;
                try { stacks = ing.getEmiStacks(); }
                catch (Throwable t) { continue; }
                if (stacks == null || stacks.isEmpty()) continue;
                int idx = Math.floorMod((int) (System.currentTimeMillis() / 1000L), stacks.size());
                return fromEmiStack(stacks.get(idx));
            }
            return null;
        }
    }
}
