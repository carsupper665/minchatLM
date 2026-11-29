package minechatlm.client.recipe;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import mezz.jei.api.constants.VanillaTypes;
import mezz.jei.api.gui.IRecipeLayoutDrawable;
import mezz.jei.api.gui.ingredient.IRecipeSlotDrawable;
import mezz.jei.api.gui.ingredient.IRecipeSlotView;
import mezz.jei.api.ingredients.ITypedIngredient;
import mezz.jei.api.neoforge.NeoForgeTypes;
import mezz.jei.api.recipe.IFocus;
import mezz.jei.api.recipe.IFocusFactory;
import mezz.jei.api.recipe.IFocusGroup;
import mezz.jei.api.recipe.IRecipeManager;
import mezz.jei.api.recipe.RecipeIngredientRole;
import mezz.jei.api.recipe.RecipeType;
import mezz.jei.api.recipe.category.IRecipeCategory;
import mezz.jei.api.runtime.IJeiRuntime;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.renderer.Rect2i;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.neoforged.neoforge.fluids.FluidStack;

public final class JeiAdapter implements RecipeAdapter {
    private static final int MAX = 20_000;

    @Override public String viewerId() { return "jei"; }
    @Override public String viewerVersion() { return RecipeAdapters.modVersion("jei"); }

    @Override
    public ItemStack hoveredStack(double mx, double my) {
        IJeiRuntime rt = JeiPluginBridge.runtime;
        if (rt == null) return ItemStack.EMPTY;
        var gui = rt.getGuiRuntime();
        var list = gui.getIngredientListOverlay();
        if (list.hasKeyboardFocus()) return null;
        return list.getIngredientUnderMouse().flatMap(ITypedIngredient::getItemStack)
                .or(() -> gui.getBookmarkOverlay().getIngredientUnderMouse().flatMap(ITypedIngredient::getItemStack))
                .or(() -> {
                    var recipes = gui.getRecipesGui();
                    return recipes.isOpen() ? recipes.getIngredientUnderMouse(VanillaTypes.ITEM_STACK) : Optional.empty();
                })
                .orElse(ItemStack.EMPTY);
    }

    @Override
    public boolean isReady() {
        return JeiPluginBridge.runtime != null;
    }

    @Override
    public UnifiedRecipeBook lookup(ItemStack stack, boolean usages) {
        UnifiedRecipeBook book = UnifiedRecipeBook.create("jei", viewerVersion(), stack, usages);
        IJeiRuntime rt = JeiPluginBridge.runtime;
        if (rt == null) {
            book.warnings.add("JEI 執行時尚未就緒。");
            return book;
        }
        if (stack == null || stack.isEmpty()) {
            book.warnings.add("沒有有效的物品焦點。");
            return book;
        }
        try {
            IRecipeManager rm = rt.getRecipeManager();
            IFocusFactory ff = rt.getJeiHelpers().getFocusFactory();
            List<IFocus<ItemStack>> focuses = usageFocuses(ff, stack, usages);
            IFocusGroup group = ff.createFocusGroup(focuses);
            List<IRecipeCategory<?>> categories = rm.createRecipeCategoryLookup()
                    .limitFocus(focuses)
                    .get()
                    .toList();
            Map<String, UnifiedRecipeBook.UnifiedCategory> cats = new LinkedHashMap<>();
            int n = 0;
            outer:
            for (IRecipeCategory<?> cat : categories) {
                UnifiedRecipeBook.UnifiedCategory uc = categoryOf(rm, cat, cats);
                List<?> recipes = lookupRecipes(rm, cat, focuses);
                for (Object rec : recipes) {
                    if (n >= MAX) {
                        book.warnings.add("結果超過 " + MAX + " 筆，已截斷。");
                        break outer;
                    }
                    book.recipes.add(convert(rm, cat, rec, group, uc));
                    n++;
                }
            }
            book.categories.addAll(cats.values());
            book.finishLookup();
        } catch (Throwable t) {
            book.warnings.add("讀取 JEI 配方時發生錯誤：" + t.getClass().getSimpleName()
                    + (t.getMessage() == null ? "" : ": " + t.getMessage()));
        }
        return book;
    }

    @SuppressWarnings({"rawtypes", "unchecked"})
    private static List<IFocus<ItemStack>> usageFocuses(IFocusFactory ff, ItemStack stack, boolean usages) {
        ItemStack copy = stack.copy();
        if (!usages) {
            return List.of(ff.createFocus(RecipeIngredientRole.OUTPUT, VanillaTypes.ITEM_STACK, copy));
        }
        // Native U includes recipes where the item is a catalyst / workstation,
        // not only an ingredient (cooking pot, cutting board, skillet, …).
        return List.of(
                ff.createFocus(RecipeIngredientRole.INPUT, VanillaTypes.ITEM_STACK, copy),
                ff.createFocus(RecipeIngredientRole.CATALYST, VanillaTypes.ITEM_STACK, copy));
    }

    private List<?> lookupRecipes(IRecipeManager rm, IRecipeCategory cat, List<IFocus<ItemStack>> focuses) {
        RecipeType type = cat.getRecipeType();
        return rm.createRecipeLookup(type).limitFocus(focuses).get().toList();
    }

    @SuppressWarnings({"rawtypes", "unchecked"})
    private UnifiedRecipeBook.UnifiedCategory categoryOf(IRecipeManager rm, IRecipeCategory cat,
            Map<String, UnifiedRecipeBook.UnifiedCategory> cats) {
        String id = "unknown";
        try {
            RecipeType type = cat.getRecipeType();
            if (type != null && type.getUid() != null) id = type.getUid().toString();
        } catch (Throwable ignored) {}
        if (cats.containsKey(id)) return cats.get(id);
        UnifiedRecipeBook.UnifiedCategory c = new UnifiedRecipeBook.UnifiedCategory();
        c.id = id;
        try { c.title = cat.getTitle() == null ? id : cat.getTitle().getString(); }
        catch (Throwable t) { c.title = id; }
        try {
            c.displayWidth = Math.max(16, cat.getWidth());
            c.displayHeight = Math.max(16, cat.getHeight());
        } catch (Throwable ignored) {}
        try {
            rm.createRecipeCatalystLookup(cat.getRecipeType()).getItemStack().forEach(is -> {
                if (is != null && !is.isEmpty()) c.workstations.add(Stacks.fromItem(is));
            });
        } catch (Throwable ignored) {}
        if (c.icon == null && !c.workstations.isEmpty()) c.icon = c.workstations.get(0);
        cats.put(id, c);
        return c;
    }

    @SuppressWarnings({"rawtypes", "unchecked"})
    private UnifiedRecipeBook.UnifiedRecipe convert(IRecipeManager rm, IRecipeCategory cat, Object rec,
            IFocusGroup group, UnifiedRecipeBook.UnifiedCategory uc) {
        UnifiedRecipeBook.UnifiedRecipe ur = new UnifiedRecipeBook.UnifiedRecipe();
        ur.categoryId = uc.id;
        try {
            ResourceLocation id = cat.getRegistryName(rec);
            if (id != null) ur.id = id.toString();
        } catch (Throwable ignored) {}
        IRecipeLayoutDrawable drawable = null;
        try {
            Optional opt = rm.createRecipeLayoutDrawable(cat, rec, group);
            if (opt != null && opt.isPresent()) drawable = (IRecipeLayoutDrawable) opt.get();
        } catch (Throwable t) {
            ur.adapterError = t.getClass().getSimpleName();
            ur.unknownLayout = true;
        }
        if (drawable != null) {
            ur.nativeHandle = new JeiHandle(rm, cat, rec, group, drawable);
            try {
                for (Object slotObj : drawable.getRecipeSlotsView().getSlotViews()) {
                    IRecipeSlotView slot = (IRecipeSlotView) slotObj;
                    ur.slots.add(fromJeiSlot(slot));
                }
                try { ur.shapeless = drawable.isShapeless(); } catch (Throwable ignored) {}
                Rect2i rect = drawable.getRect();
                if (rect != null) {
                    ur.displayWidth = rect.getWidth();
                    ur.displayHeight = rect.getHeight();
                    uc.displayWidth = Math.max(uc.displayWidth, rect.getWidth());
                    uc.displayHeight = Math.max(uc.displayHeight, rect.getHeight());
                }
            } catch (Throwable t) {
                ur.unknownLayout = ur.slots.isEmpty();
                ur.adapterError = t.getClass().getSimpleName();
            }
        }
        if (ur.slots.isEmpty()) {
            ur.unknownLayout = true;
            uc.unknown = true;
            try {
                var supplier = rm.getRecipeIngredients(cat, rec);
                addRole(ur, supplier.getIngredients(RecipeIngredientRole.INPUT), "input");
                addRole(ur, supplier.getIngredients(RecipeIngredientRole.OUTPUT), "output");
                addRole(ur, supplier.getIngredients(RecipeIngredientRole.CATALYST), "catalyst");
            } catch (Throwable ignored) {}
        }
        return ur;
    }

    private void addRole(UnifiedRecipeBook.UnifiedRecipe ur, List<ITypedIngredient<?>> list, String role) {
        if (list == null) return;
        UnifiedRecipeBook.UnifiedSlot slot = new UnifiedRecipeBook.UnifiedSlot();
        slot.role = role;
        for (ITypedIngredient<?> ing : list) {
            UnifiedRecipeBook.UnifiedStack s = fromTyped(ing);
            if (s != null && !s.isEmpty()) slot.alternatives.add(s);
        }
        if (!slot.alternatives.isEmpty()) {
            slot.cycle = slot.alternatives.size() > 1;
            ur.slots.add(slot);
        }
    }

    private UnifiedRecipeBook.UnifiedSlot fromJeiSlot(IRecipeSlotView slot) {
        UnifiedRecipeBook.UnifiedSlot s = new UnifiedRecipeBook.UnifiedSlot();
        RecipeIngredientRole role = slot.getRole();
        if (role == RecipeIngredientRole.OUTPUT) s.role = "output";
        else if (role == RecipeIngredientRole.CATALYST) s.role = "catalyst";
        else if (role == RecipeIngredientRole.RENDER_ONLY) s.role = "render";
        else s.role = "input";
        if (slot instanceof IRecipeSlotDrawable drawn) {
            Rect2i r = drawn.getRect();
            if (r != null) {
                s.x = r.getX();
                s.y = r.getY();
                s.width = Math.max(8, r.getWidth());
                s.height = Math.max(8, r.getHeight());
                s.hasPos = true;
            }
        }
        try {
            slot.getTagKey().ifPresent(tag -> s.tag = tag.location().toString());
        } catch (Throwable ignored) {}
        List<ITypedIngredient<?>> all;
        try { all = slot.getAllIngredientsList(); }
        catch (Throwable t) { all = List.of(); }
        if (all != null) {
            int cap = Math.min(all.size(), 64);
            for (int i = 0; i < cap; i++) {
                UnifiedRecipeBook.UnifiedStack st = fromTyped(all.get(i));
                if (st != null) s.alternatives.add(st);
            }
        }
        s.cycle = s.alternatives.size() > 1;
        return s;
    }

    static UnifiedRecipeBook.UnifiedStack fromTyped(ITypedIngredient<?> ing) {
        if (ing == null) return null;
        UnifiedRecipeBook.UnifiedStack s = new UnifiedRecipeBook.UnifiedStack();
        Optional<ItemStack> item = ing.getItemStack();
        if (item != null && item.isPresent() && !item.get().isEmpty()) {
            return Stacks.fromItem(item.get());
        }
        try {
            Optional<FluidStack> fluid = ing.getIngredient(NeoForgeTypes.FLUID_STACK);
            if (fluid != null && fluid.isPresent()) {
                FluidStack fs = fluid.get();
                s.type = "fluid";
                s.unit = "mB";
                s.amount = fs.getAmount();
                s.id = BuiltInRegistries.FLUID.getKey(fs.getFluid()).toString();
                s.displayName = fs.getHoverName().getString();
                return s;
            }
        } catch (Throwable ignored) {}
        s.type = "custom";
        try {
            Object v = ing.getIngredient();
            s.customType = ing.getType() == null ? "" : String.valueOf(ing.getType());
            s.displayName = v == null ? "未知" : String.valueOf(v);
        } catch (Throwable t) {
            s.displayName = "未知";
        }
        return s;
    }

    @Override
    public NativeRecipeView nativeView(UnifiedRecipeBook.UnifiedRecipe recipe) {
        if (recipe == null || !(recipe.nativeHandle instanceof JeiHandle handle)) return null;
        if (handle.drawable == null) return null;
        Rect2i rect = handle.drawable.getRectWithBorder();
        if (rect == null) rect = handle.drawable.getRect();
        int w = rect == null ? 120 : Math.max(16, rect.getWidth());
        int h = rect == null ? 60 : Math.max(16, rect.getHeight());
        return new JeiNativeView(handle, w, h);
    }

    @Override
    public void openInViewer(ItemStack stack, boolean usages) {
        IJeiRuntime rt = JeiPluginBridge.runtime;
        if (rt == null || stack == null || stack.isEmpty()) return;
        try {
            IFocusFactory ff = rt.getJeiHelpers().getFocusFactory();
            List<IFocus<?>> focuses = new ArrayList<>(usageFocuses(ff, stack, usages));
            rt.getRecipesGui().show(focuses);
        } catch (Throwable ignored) {}
    }

    static final class JeiHandle {
        final IRecipeManager rm;
        final IRecipeCategory<?> cat;
        final Object rec;
        final IFocusGroup group;
        final IRecipeLayoutDrawable<?> drawable;
        JeiHandle(IRecipeManager rm, IRecipeCategory<?> cat, Object rec, IFocusGroup group, IRecipeLayoutDrawable<?> drawable) {
            this.rm = rm; this.cat = cat; this.rec = rec; this.group = group; this.drawable = drawable;
        }
    }

    static final class JeiNativeView implements NativeRecipeView {
        final JeiHandle handle;
        final int w, h;
        JeiNativeView(JeiHandle handle, int w, int h) { this.handle = handle; this.w = w; this.h = h; }
        @Override public int displayWidth() { return w; }
        @Override public int displayHeight() { return h; }
        @Override public void tick() {
            try { handle.drawable.tick(); } catch (Throwable ignored) {}
        }
        @Override
        public void render(GuiGraphics g, int localMouseX, int localMouseY, float partial) {
            try {
                handle.drawable.setPosition(0, 0);
                handle.drawable.drawRecipe(g, localMouseX, localMouseY);
                handle.drawable.drawOverlays(g, localMouseX, localMouseY);
            } catch (Throwable ignored) {}
        }
        @Override
        public UnifiedRecipeBook.UnifiedStack hit(double localX, double localY) {
            try {
                var slot = handle.drawable.getRecipeSlotUnderMouse(localX, localY);
                if (slot != null && slot.isPresent()) {
                    var ing = slot.get().getDisplayedIngredient();
                    if (ing != null && ing.isPresent()) return fromTyped(ing.get());
                }
            } catch (Throwable ignored) {}
            return null;
        }
    }
}
