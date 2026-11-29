package minechatlm.client.recipe;

import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.world.item.ItemStack;

public interface RecipeAdapter {
    String viewerId();
    String viewerVersion();
    boolean isReady();
    UnifiedRecipeBook lookup(ItemStack stack, boolean usages);
    /** Native widgets/drawable for this recipe, or null to use the fallback renderer. */
    NativeRecipeView nativeView(UnifiedRecipeBook.UnifiedRecipe recipe);
    void openInViewer(ItemStack stack, boolean usages);

    /** At GUI-scaled coordinates: EMPTY for no item, or null while the viewer's search field has focus. */
    default ItemStack hoveredStack(double mx, double my) { return ItemStack.EMPTY; }

    /**
     * EMI default-recipe (heart) state for this recipe: 0 empty, 1 partial, 2 full.
     * Adapters that have no equivalent may leave this at 0.
     */
    default int bookmarkState(UnifiedRecipeBook.UnifiedRecipe recipe) { return 0; }

    /** Toggle the heart: EMI BoM default recipe, or the viewer’s closest equivalent. */
    default void toggleBookmark(UnifiedRecipeBook.UnifiedRecipe recipe) {}

    /** Hover label for the heart, already translated when the viewer provides keys. */
    default String bookmarkTooltip(UnifiedRecipeBook.UnifiedRecipe recipe) { return ""; }

    /**
     * Whether the viewer's recipe-fill / transfer (+) action is available for this
     * recipe in the current container, matching native EMI's RecipeFillButtonWidget.
     */
    default boolean canFill(UnifiedRecipeBook.UnifiedRecipe recipe) { return false; }

    /** Perform the fill / transfer, or no-op if {@link #canFill} is false. */
    default boolean fill(UnifiedRecipeBook.UnifiedRecipe recipe) { return false; }

    /** Hover label for the + button, already translated when the viewer provides keys. */
    default String fillTooltip(UnifiedRecipeBook.UnifiedRecipe recipe) { return ""; }

    /** Draw the 16×16 category tab icon in GUI-scale coordinates. */
    default void renderCategoryIcon(UnifiedRecipeBook.UnifiedCategory c, GuiGraphics g, int x, int y, float partial) {
        ItemStack st = null;
        if (c != null) {
            if (c.icon != null && c.icon.item != null && !c.icon.item.isEmpty()) st = c.icon.item;
            else if (!c.workstations.isEmpty() && c.workstations.get(0).item != null
                    && !c.workstations.get(0).item.isEmpty()) st = c.workstations.get(0).item;
        }
        if (st != null && !st.isEmpty()) g.renderItem(st, x, y);
    }
}
