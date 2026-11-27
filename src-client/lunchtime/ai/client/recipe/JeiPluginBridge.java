package lunchtime.ai.client.recipe;

import mezz.jei.api.IModPlugin;
import mezz.jei.api.JeiPlugin;
import mezz.jei.api.runtime.IJeiRuntime;
import net.minecraft.resources.ResourceLocation;

/** Loaded only when JEI is present. Stores the runtime for JeiAdapter. */
@JeiPlugin
public final class JeiPluginBridge implements IModPlugin {
    static volatile IJeiRuntime runtime;

    @Override
    public ResourceLocation getPluginUid() {
        return ResourceLocation.fromNamespaceAndPath("lunchtime_ai", "jei_bridge");
    }

    @Override
    public void onRuntimeAvailable(IJeiRuntime jeiRuntime) {
        runtime = jeiRuntime;
        RecipeAdapters.reset();
    }

    @Override
    public void onRuntimeUnavailable() {
        runtime = null;
        RecipeAdapters.reset();
    }
}
