package minechatlm.client;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import minechatlm.ConfigDir;
import net.minecraft.client.Minecraft;

/**
 * Per-player local display preferences (window size, font size, font family).
 * Saved under the game directory and applied live; never sent to the server.
 */
public final class ClientDisplay {
    public static final String FAMILY_NOTO = "noto";
    public static final String FAMILY_PLEX = "plex";
    public static final String FAMILY_MINECRAFT = "minecraft";
    public static final String FAMILY_SYSTEM = "system";

    public static final float[] WINDOW_SCALES = {0.75f, 1.0f, 1.25f, 1.5f};
    public static final String[] WINDOW_LABELS = {"小", "中", "大", "更大"};
    public static final int[] FONT_SIZES = {12, 15, 18, 22};
    public static final String[] FONT_SIZE_LABELS = {"小", "標準", "大", "更大"};
    public static final String[] FAMILIES = {FAMILY_MINECRAFT, FAMILY_NOTO, FAMILY_PLEX, FAMILY_SYSTEM};
    public static final String[] FAMILY_LABELS = {"Minecraft 預設", "Noto Sans CJK TC", "IBM Plex Mono", "系統字型"};

    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();
    private static final ClientDisplay INSTANCE = new ClientDisplay();

    public float windowScale = 1.0f;
    public int fontSize = 15;
    public String fontFamily = FAMILY_MINECRAFT;
    /** Recipe column width in GUI pixels. 0 = auto (max of 176 and the open book's widest card). */
    public int recipePanelGuiW = 0;
    /** 2.6.0 AI 模式：auto（預設：伺服器沒提供就本地）／local（強制本地）／server（強制伺服器）。 */
    public String aiMode = "auto";

    public static final String[] AI_MODES = {"auto", "local", "server"};
    public static final String[] AI_MODE_LABELS = {"自動（預設）", "強制本地", "強制伺服器"};

    private ClientDisplay() {}

    public static String aiMode() { return INSTANCE.aiMode; }

    public static void setAiMode(String v) {
        INSTANCE.aiMode = v;
        save();
    }

    public static ClientDisplay get() { return INSTANCE; }

    public static Path path() {
        Minecraft mc = Minecraft.getInstance();
        Path root = mc != null && mc.gameDirectory != null
                ? mc.gameDirectory.toPath()
                : Path.of(".");
        return ConfigDir.resolve(root).resolve("client-display.json");
    }

    public static void load() {
        Path p = path();
        if (!Files.isRegularFile(p)) return;
        try {
            JsonObject o = JsonParser.parseString(Files.readString(p, StandardCharsets.UTF_8)).getAsJsonObject();
            if (o.has("windowScale")) INSTANCE.windowScale = o.get("windowScale").getAsFloat();
            if (o.has("fontSize")) INSTANCE.fontSize = o.get("fontSize").getAsInt();
            if (o.has("fontFamily")) INSTANCE.fontFamily = o.get("fontFamily").getAsString();
            if (o.has("recipePanelGuiW")) INSTANCE.recipePanelGuiW = o.get("recipePanelGuiW").getAsInt();
            if (o.has("aiMode")) INSTANCE.aiMode = o.get("aiMode").getAsString();
            INSTANCE.sanitize();
        } catch (Exception e) {
            MineChatLmClient.LOGGER.warn("[mine-chat-lm-client] display prefs load failed: {}", e.toString());
        }
    }

    public static void save() {
        INSTANCE.sanitize();
        Path p = path();
        try {
            Files.createDirectories(p.getParent());
            JsonObject o = new JsonObject();
            o.addProperty("windowScale", INSTANCE.windowScale);
            o.addProperty("fontSize", INSTANCE.fontSize);
            o.addProperty("fontFamily", INSTANCE.fontFamily);
            o.addProperty("recipePanelGuiW", INSTANCE.recipePanelGuiW);
            o.addProperty("aiMode", INSTANCE.aiMode);
            Files.writeString(p, GSON.toJson(o), StandardCharsets.UTF_8);
        } catch (Exception e) {
            MineChatLmClient.LOGGER.warn("[mine-chat-lm-client] display prefs save failed: {}", e.toString());
        }
    }

    public void sanitize() {
        float ws = windowScale;
        float best = 1.0f;
        float dist = Float.MAX_VALUE;
        for (float v : WINDOW_SCALES) {
            float d = Math.abs(v - ws);
            if (d < dist) { dist = d; best = v; }
        }
        windowScale = best;
        int fs = fontSize;
        int bestFs = 15;
        int dFs = Integer.MAX_VALUE;
        for (int v : FONT_SIZES) {
            int d = Math.abs(v - fs);
            if (d < dFs) { dFs = d; bestFs = v; }
        }
        fontSize = bestFs;
        String f = fontFamily == null ? FAMILY_MINECRAFT : fontFamily.trim().toLowerCase();
        boolean ok = false;
        for (String k : FAMILIES) if (k.equals(f)) { ok = true; break; }
        fontFamily = ok ? f : FAMILY_MINECRAFT;
        if (aiMode == null || !java.util.Arrays.asList(AI_MODES).contains(aiMode)) aiMode = "auto";
        if (recipePanelGuiW < 0) recipePanelGuiW = 0;
        if (recipePanelGuiW > 0 && recipePanelGuiW < 120) recipePanelGuiW = 120;
        if (recipePanelGuiW > 640) recipePanelGuiW = 640;
    }

    /**
     * Theme size in framebuffer pixels (UiPx space): typographic size ×
     * chosen font scale × window scale. GUI scale is not multiplied here
     * because drawing already cancels it via {@code UiPx.begin}.
     */
    public static int px(int themePx) {
        return Math.max(8, Math.round(themePx * (INSTANCE.fontSize / 15f) * INSTANCE.windowScale));
    }

    public static float windowScale() { return INSTANCE.windowScale; }

    public static String family() { return INSTANCE.fontFamily; }

    public static boolean isMinecraft() { return FAMILY_MINECRAFT.equals(INSTANCE.fontFamily); }

    /**
     * Integer multiplier for the vanilla 9px glyph, used only with the Minecraft font
     * so text stays on the pixel grid (no fractional pose scale).
     * 小/標準 → 1×, 大 → 2×, 更大 → 3×.
     */
    public static int mcIntegerScale() {
        int fs = INSTANCE.fontSize;
        if (fs >= 22) return 3;
        if (fs >= 18) return 2;
        return 1;
    }

    public static void setWindowScale(float v) {
        INSTANCE.windowScale = v;
        INSTANCE.sanitize();
        UiFonts.clearCache();
        save();
    }

    public static int recipePanelGuiW() { return INSTANCE.recipePanelGuiW; }

    public static void setRecipePanelGuiW(int v) {
        setRecipePanelGuiW(v, true);
    }

    public static void setRecipePanelGuiW(int v, boolean persist) {
        INSTANCE.recipePanelGuiW = v;
        INSTANCE.sanitize();
        if (persist) save();
    }

    public static void setFontSize(int v) {
        INSTANCE.fontSize = v;
        INSTANCE.sanitize();
        UiFonts.clearCache();
        save();
    }

    public static void setFamily(String v) {
        INSTANCE.fontFamily = v;
        INSTANCE.sanitize();
        UiFonts.clearCache();
        save();
    }
}
