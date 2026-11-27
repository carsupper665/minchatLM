package lunchtime.ai.client.recipe;

import net.minecraft.client.gui.GuiGraphics;

/** Viewer-native widgets drawn in GUI-scale coordinates. Clicks are NOT forwarded. */
public interface NativeRecipeView {
    int displayWidth();
    int displayHeight();
    void render(GuiGraphics g, int localMouseX, int localMouseY, float partial);
    /** Widget-local GUI coords. */
    UnifiedRecipeBook.UnifiedStack hit(double localX, double localY);
    default void tick() {}
}
