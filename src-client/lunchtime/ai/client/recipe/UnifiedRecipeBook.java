package lunchtime.ai.client.recipe;

import java.util.ArrayList;
import java.util.List;
import net.minecraft.world.item.ItemStack;

/** In-memory unified recipe book (schemaVersion 1). Not serialized. */
public final class UnifiedRecipeBook {
    public int schemaVersion = 1;
    public String viewerId = "";
    public String viewerVersion = "";
    public boolean usages;
    public UnifiedStack focus;
    public String preferredCategoryId = "";
    public final List<String> warnings = new ArrayList<>();
    public final List<UnifiedCategory> categories = new ArrayList<>();
    public final List<UnifiedRecipe> recipes = new ArrayList<>();

    /** Shared setup for EMI / JEI / REI lookups. */
    public static UnifiedRecipeBook create(String viewerId, String version, ItemStack focus, boolean usages) {
        UnifiedRecipeBook book = new UnifiedRecipeBook();
        book.viewerId = viewerId == null ? "" : viewerId;
        book.viewerVersion = version == null ? "" : version;
        book.usages = usages;
        book.focus = Stacks.fromItem(focus);
        return book;
    }

    /** Preferred category and the empty-result warning, after the viewer filled recipes. */
    public void finishLookup() {
        if ((preferredCategoryId == null || preferredCategoryId.isBlank()) && !categories.isEmpty()) {
            preferredCategoryId = categories.get(0).id;
        }
        if (recipes.isEmpty()) warnings.add(usages ? "沒有找到用途。" : "沒有找到配方。");
    }

    public static final class UnifiedStack {
        public String type = "item"; // item, fluid, custom
        public String id = "";
        public long amount = 1;
        public String unit = "";
        public String displayName = "";
        public String tag = "";
        public String customType = "";
        /** Client-only stack for drawing. Null until a viewer fills it; treated as empty. */
        public ItemStack item;

        public boolean isEmpty() {
            return (item == null || item.isEmpty()) && (id == null || id.isBlank()) && (displayName == null || displayName.isBlank());
        }

        public String label() {
            if (displayName != null && !displayName.isBlank()) return displayName;
            if (id != null && !id.isBlank()) return id;
            if (item != null && !item.isEmpty()) return item.getHoverName().getString();
            return "未知物品";
        }
    }

    public static final class UnifiedSlot {
        public String role = "input"; // input, output, catalyst, render
        public int x, y, width = 18, height = 18;
        public boolean hasPos;
        public String tag = "";
        public Float chance;
        public boolean cycle = true;
        public final List<UnifiedStack> alternatives = new ArrayList<>();

        public UnifiedStack current(int tickIndex) {
            if (alternatives.isEmpty()) return null;
            if (!cycle || alternatives.size() == 1) return alternatives.get(0);
            int i = Math.floorMod(tickIndex, alternatives.size());
            return alternatives.get(i);
        }
    }

    public static final class UnifiedCategory {
        public String id = "";
        public String title = "";
        public UnifiedStack icon;
        public final List<UnifiedStack> workstations = new ArrayList<>();
        public boolean unknown;
        public int displayWidth = 120;
        public int displayHeight = 60;
        /** Viewer-native category (EmiRecipeCategory / JEI IRecipeCategory). Do not persist. */
        public transient Object nativeHandle;
    }

    public static final class UnifiedMetadata {
        public Integer timeTicks;
        public String energy;
        public String heat;
        public String extraText = "";
    }

    public static final class UnifiedRecipe {
        public String id = "";
        public String categoryId = "";
        public final List<UnifiedSlot> slots = new ArrayList<>();
        public final UnifiedMetadata metadata = new UnifiedMetadata();
        public boolean shapeless;
        public boolean unknownLayout;
        public String adapterError = "";
        public int displayWidth = 0;
        public int displayHeight = 0;
        /** Viewer-native object (EmiRecipe / drawable handle / REI Display). Do not persist. */
        public transient Object nativeHandle;
    }

    public List<UnifiedRecipe> recipesIn(String categoryId) {
        List<UnifiedRecipe> out = new ArrayList<>();
        for (UnifiedRecipe r : recipes) {
            if (categoryId == null || categoryId.equals(r.categoryId)) out.add(r);
        }
        return out;
    }

    public UnifiedCategory category(String id) {
        for (UnifiedCategory c : categories) if (c.id.equals(id)) return c;
        return null;
    }
}
