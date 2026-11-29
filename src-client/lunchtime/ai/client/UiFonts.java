package lunchtime.ai.client;

import com.mojang.blaze3d.platform.NativeImage;
import java.awt.Font;
import java.awt.FontFormatException;
import java.awt.FontMetrics;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.font.FontRenderContext;
import java.awt.font.TextAttribute;
import java.awt.font.TextLayout;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.io.InputStream;
import java.text.AttributedString;
import java.util.ArrayList;
import java.util.List;
import java.util.LinkedHashMap;
import java.util.Map;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.resources.ResourceLocation;

/**
 * Antialiased Java2D text (Noto Sans CJK TC + IBM Plex Mono), drawn 1:1 in
 * framebuffer pixels so Minecraft's bitmap font and GUI-scale upscaling never
 * make the chat look blocky. Verified: Java can load a bundled OTF via
 * Font.createFont; we do not use vanilla Font.
 *
 * IBM Plex Mono has no CJK; missing glyphs fall back to Noto, then to the
 * logical SansSerif, so code blocks and rare symbols never render as tofu.
 */
public final class UiFonts {
    public enum Style { REGULAR, BOLD, ITALIC, BOLD_ITALIC, MONO }

    private static Font noto;
    private static Font mono;
    private static Font lastResort;
    private static Font system;
    private static boolean loaded;
    private static int texSeq;
    private static double lastGui = -1;
    private static float lastWin = -1;
    private static int lastFont = -1;
    private static String lastFam = "";

    private static final Map<String, Entry> CACHE = new LinkedHashMap<>(256, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, Entry> eldest) {
            if (size() > 384) {
                eldest.getValue().close();
                return true;
            }
            return false;
        }
    };

    private static final Map<String, FontMetrics> METRICS = new LinkedHashMap<>(32, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, FontMetrics> eldest) {
            return size() > 32;
        }
    };

    private static final Map<String, Integer> WIDTHS = new LinkedHashMap<>(256, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, Integer> eldest) {
            return size() > 768;
        }
    };

    private static final class Entry {
        final ResourceLocation loc;
        final int w, h, ascent;
        Entry(ResourceLocation loc, int w, int h, int ascent) {
            this.loc = loc;
            this.w = w;
            this.h = h;
            this.ascent = ascent;
        }
        void close() {
            try {
                Minecraft.getInstance().getTextureManager().release(loc);
            } catch (Exception ignored) {}
        }
    }

    private UiFonts() {}

    public static synchronized void ensure() {
        if (loaded) return;
        loaded = true;
        lastResort = new Font("SansSerif", Font.PLAIN, 15);
        noto = load("/assets/lunchtime_ai_client/fonts/NotoSansCJKtc-Regular.otf", Font.PLAIN, 15f);
        mono = load("/assets/lunchtime_ai_client/fonts/IBMPlexMono-Regular.ttf", Font.PLAIN, 13f);
        if (noto == null) {
            noto = lastResort;
            LunchtimeAiClient.LOGGER.warn("[lunchtime-ai-client] bundled Noto missing, using logical SansSerif");
        }
        if (mono == null) {
            mono = new Font("Monospaced", Font.PLAIN, 13);
        }
        system = findSystemFont();
        LunchtimeAiClient.LOGGER.info("[lunchtime-ai-client] HD fonts ready (Noto / Plex / system={}, CJK fallback)",
                system.getFamily());
    }

    private static Font load(String path, int style, float size) {
        try (InputStream in = UiFonts.class.getResourceAsStream(path)) {
            if (in == null) {
                LunchtimeAiClient.LOGGER.warn("[lunchtime-ai-client] font not in jar: {}", path);
                return null;
            }
            Font f = Font.createFont(Font.TRUETYPE_FONT, in);
            return f.deriveFont(style, size);
        } catch (IOException | FontFormatException e) {
            LunchtimeAiClient.LOGGER.warn("[lunchtime-ai-client] font load failed {}: {}", path, e.toString());
            return null;
        }
    }

    public static Font awt(Style style, int px) {
        ensure();
        float size = px;
        if (style == Style.MONO && !ClientDisplay.FAMILY_PLEX.equals(ClientDisplay.family())
                && !ClientDisplay.FAMILY_MINECRAFT.equals(ClientDisplay.family())) {
            // Code blocks stay on Plex (with CJK fallback) unless the whole UI is Plex/MC.
            return mono.deriveFont(Font.PLAIN, size);
        }
        Font base = bodyFont();
        int awtStyle = switch (style) {
            case BOLD -> Font.BOLD;
            case ITALIC -> Font.ITALIC;
            case BOLD_ITALIC -> Font.BOLD | Font.ITALIC;
            default -> Font.PLAIN;
        };
        return base.deriveFont(awtStyle, size);
    }

    private static Font bodyFont() {
        ensure();
        return switch (ClientDisplay.family()) {
            case ClientDisplay.FAMILY_PLEX -> mono;
            case ClientDisplay.FAMILY_SYSTEM -> system != null ? system : lastResort;
            default -> noto;
        };
    }

    private static Font findSystemFont() {
        String[] names = {
                "Noto Sans CJK TC", "Noto Sans CJK TW", "Noto Sans CJK",
                "Source Han Sans TW", "Source Han Sans TC",
                "Microsoft JhengHei", "Microsoft JhengHei UI",
                "PingFang TC", "PingFang HK",
                "WenQuanYi Micro Hei", "WenQuanYi Zen Hei",
                "Dialog", "SansSerif"
        };
        java.util.Set<String> avail = new java.util.HashSet<>();
        for (String n : java.awt.GraphicsEnvironment.getLocalGraphicsEnvironment().getAvailableFontFamilyNames()) {
            avail.add(n);
        }
        for (String n : names) {
            if (avail.contains(n)) return new Font(n, Font.PLAIN, 15);
        }
        return lastResort != null ? lastResort : new Font("SansSerif", Font.PLAIN, 15);
    }

    public static synchronized void clearCache() {
        for (Entry e : new java.util.ArrayList<>(CACHE.values())) e.close();
        CACHE.clear();
        WIDTHS.clear();
        METRICS.clear();
    }

    /** Rebuild glyph bitmaps when GUI scale, window scale, font size or family change. */
    public static void tickEnv() {
        ensure();
        double g = 1;
        try { g = UiPx.scale(); } catch (Throwable ignored) {}
        float w = ClientDisplay.windowScale();
        int f = ClientDisplay.get().fontSize;
        String fam = ClientDisplay.family();
        if (g != lastGui || w != lastWin || f != lastFont || !fam.equals(lastFam)) {
            clearCache();
            lastGui = g;
            lastWin = w;
            lastFont = f;
            lastFam = fam == null ? "" : fam;
        }
    }

    private static int sized(int themePx) {
        return ClientDisplay.px(themePx);
    }

    private static Font fontFor(Font primary, int cp) {
        if (primary != null && primary.canDisplay(cp)) return primary;
        if (noto != null && noto.canDisplay(cp)) {
            return noto.deriveFont(primary.getStyle(), primary.getSize2D());
        }
        return lastResort.deriveFont(primary.getStyle(), primary.getSize2D());
    }

    private static AttributedString attributed(String text, Font primary) {
        AttributedString as = new AttributedString(text);
        int i = 0;
        int n = text.length();
        while (i < n) {
            int cp = text.codePointAt(i);
            Font f = fontFor(primary, cp);
            int start = i;
            i += Character.charCount(cp);
            while (i < n) {
                int cp2 = text.codePointAt(i);
                Font f2 = fontFor(primary, cp2);
                if (f != f2 && !f.equals(f2)) break;
                i += Character.charCount(cp2);
            }
            as.addAttribute(TextAttribute.FONT, f, start, i);
        }
        return as;
    }

    private static FontRenderContext frc() {
        return new FontRenderContext(null, RenderingHints.VALUE_TEXT_ANTIALIAS_ON,
                RenderingHints.VALUE_FRACTIONALMETRICS_OFF);
    }

    private static TextLayout layout(String text, Style style, int px) {
        ensure();
        Font font = awt(style, px);
        return new TextLayout(attributed(text, font).getIterator(), frc());
    }

    public static synchronized FontMetrics metrics(Style style, int px) {
        String key = ClientDisplay.family() + "|" + style + "|" + px;
        FontMetrics cached = METRICS.get(key);
        if (cached != null) return cached;
        Font f = awt(style, px);
        BufferedImage dummy = new BufferedImage(2, 2, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = dummy.createGraphics();
        applyHints(g);
        g.setFont(f);
        FontMetrics fm = g.getFontMetrics();
        g.dispose();
        METRICS.put(key, fm);
        return fm;
    }

    public static int width(String text, Style style, int px) {
        if (text == null || text.isEmpty()) return 0;
        tickEnv();
        int spx = sized(px);
        if (ClientDisplay.isMinecraft()) return mcWidth(text, spx);
        String key = ClientDisplay.family() + "|" + style + "|" + spx + "|" + text;
        Integer cached = WIDTHS.get(key);
        if (cached != null) return cached;
        int w = Math.max(0, (int) Math.ceil(layout(text, style, spx).getAdvance()));
        WIDTHS.put(key, w);
        return w;
    }

    public static int lineHeight(Style style, int px) {
        tickEnv();
        int spx = sized(px);
        if (ClientDisplay.isMinecraft()) return mcLineHeight();
        FontMetrics fm = metrics(style, spx);
        return Math.max(spx + 6, Math.round(fm.getHeight() * 1.15f));
    }

    public static int ascent(Style style, int px) {
        tickEnv();
        int spx = sized(px);
        if (ClientDisplay.isMinecraft()) return Math.max(1, mcDrawScale() * 7);
        return metrics(style, spx).getAscent();
    }

    public static void draw(GuiGraphics gg, String text, int x, int y, Style style, int px, int argb) {
        if (text == null || text.isEmpty()) return;
        tickEnv();
        int spx = sized(px);
        x = Math.round(x);
        y = Math.round(y);
        if (ClientDisplay.isMinecraft()) {
            drawMinecraft(gg, text, x, y, spx, argb);
            return;
        }
        Entry e = bake(text, style, spx, argb);
        if (e == null) return;
        UiDraw.blitNearestFb(gg, e.loc, x, y, e.w, e.h);
    }

    /** Baseline-style helper: y is the top of the line box, not the baseline. */
    public static int drawLine(GuiGraphics gg, String text, int x, int y, Style style, int px, int argb) {
        draw(gg, text, x, y, style, px, argb);
        return lineHeight(style, px);
    }

    private static Entry bake(String text, Style style, int px, int argb) {
        ensure();
        tickEnv();
        // Key includes the actual raster px (already font×window) and env.
        String key = ClientDisplay.family() + "|" + style + "|" + px + "|"
                + lastGui + "|" + lastWin + "|" + Integer.toHexString(argb) + "|" + text;
        Entry cached = CACHE.get(key);
        if (cached != null) return cached;
        TextLayout tl = layout(text, style, px);
        int w = Math.max(1, (int) Math.ceil(tl.getAdvance()) + 2);
        int h = Math.max(1, (int) Math.ceil(tl.getAscent() + tl.getDescent() + Math.max(0, tl.getLeading())) + 2);
        int ascent = Math.max(1, Math.round(tl.getAscent()));
        // Oversample, then area-downsample so the 1:1 nearest fb blit is sharp.
        int over = px <= 48 ? 4 : 2;
        BufferedImage img = raster(text, style, px, argb, w, h, ascent, over);
        NativeImage ni = UiDraw.nativeFromArgb(img);
        DynamicTexture tex = new DynamicTexture(ni);
        // 1:1 framebuffer blit: nearest. Linear would smear a correctly sized atlas.
        tex.setFilter(false, false);
        ResourceLocation loc = ResourceLocation.fromNamespaceAndPath(
                LunchtimeAiClient.MOD_ID, "dyn/text_" + (++texSeq));
        Minecraft.getInstance().getTextureManager().register(loc, tex);
        Entry e = new Entry(loc, w, h, ascent);
        CACHE.put(key, e);
        return e;
    }

    private static BufferedImage raster(String text, Style style, int px, int argb,
                                        int w, int h, int ascent, int over) {
        java.awt.Color col = new java.awt.Color((argb >> 16) & 0xFF, (argb >> 8) & 0xFF,
                argb & 0xFF, (argb >> 24) & 0xFF);
        if (over <= 1) {
            BufferedImage img = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
            Graphics2D g = img.createGraphics();
            applyHints(g);
            g.setTransform(new java.awt.geom.AffineTransform());
            g.setColor(col);
            layout(text, style, px).draw(g, 1, ascent);
            g.dispose();
            return img;
        }
        BufferedImage hi = new BufferedImage(w * over, h * over, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = hi.createGraphics();
        applyHints(g);
        g.setTransform(new java.awt.geom.AffineTransform());
        g.scale(over, over);
        g.setColor(col);
        layout(text, style, px).draw(g, 1, ascent);
        g.dispose();
        return areaDownsample(hi, w, h, over);
    }

    /** Premultiplied box filter so oversampled glyphs land on integer pixels. */
    private static BufferedImage areaDownsample(BufferedImage src, int w, int h, int over) {
        BufferedImage out = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
        int sw = src.getWidth();
        int sh = src.getHeight();
        int[] sp = src.getRGB(0, 0, sw, sh, null, 0, sw);
        int[] dp = new int[w * h];
        float inv = 1f / (over * over);
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                int sa = 0, sr = 0, sg = 0, sb = 0;
                int x0 = x * over, y0 = y * over;
                for (int oy = 0; oy < over; oy++) {
                    int row = (y0 + oy) * sw;
                    for (int ox = 0; ox < over; ox++) {
                        int p = sp[row + x0 + ox];
                        int a = (p >>> 24) & 0xFF;
                        sa += a;
                        sr += a * ((p >>> 16) & 0xFF);
                        sg += a * ((p >>> 8) & 0xFF);
                        sb += a * (p & 0xFF);
                    }
                }
                int a = Math.round(sa * inv);
                // Mild contrast so oversampled AA doesn't read as a half-pixel smear
                // next to the vanilla bitmap font. Keep a little coverage AA.
                if (a > 0 && a < 255) {
                    a = Math.max(0, Math.min(255, Math.round((a - 24) * 255f / (232 - 24))));
                }
                int r = 0, gch = 0, b = 0;
                if (sa > 0 && a > 0) {
                    r = Math.min(255, Math.round(sr / (float) sa));
                    gch = Math.min(255, Math.round(sg / (float) sa));
                    b = Math.min(255, Math.round(sb / (float) sa));
                }
                dp[y * w + x] = (a << 24) | (r << 16) | (gch << 8) | b;
            }
        }
        out.setRGB(0, 0, w, h, dp, 0, w);
        return out;
    }

    /** Integer framebuffer scale for vanilla glyphs (guiScale × user 1/2/3). Always ≥ 1. */
    private static int mcDrawScale() {
        double gui = UiPx.scale();
        if (gui <= 0) gui = 1;
        int user = Math.max(1, ClientDisplay.mcIntegerScale());
        // Prefer a whole number of framebuffer pixels per glyph pixel.
        int k = (int) Math.round(gui * user);
        return Math.max(1, k);
    }

    private static int mcLineHeight() {
        int k = mcDrawScale();
        int lh = Minecraft.getInstance().font.lineHeight; // 9 in vanilla
        return Math.max(k + 2, lh * k);
    }

    private static int mcWidth(String text, int px) {
        return Math.max(0, Minecraft.getInstance().font.width(text) * mcDrawScale());
    }

    private static void drawMinecraft(GuiGraphics gg, String text, int x, int y, int px, int argb) {
        int k = mcDrawScale();
        // Under UiPx.begin a 1/guiScale pose is active. Snap to the GUI pixel
        // grid so vanilla glyphs (drawn at integer k) stay crisp.
        int gui = Math.max(1, (int) Math.round(UiPx.scale()));
        x = Math.round(x / (float) gui) * gui;
        y = Math.round(y / (float) gui) * gui;
        gg.pose().pushPose();
        gg.pose().translate(x, y, 0);
        gg.pose().scale(k, k, 1f);
        gg.drawString(Minecraft.getInstance().font, text, 0, 0, argb, false);
        gg.pose().popPose();
    }

    static void applyHints(Graphics2D g) {
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
        // Pixel-snapped advances so 1:1 nearest blits stay on integer fragments.
        g.setRenderingHint(RenderingHints.KEY_FRACTIONALMETRICS, RenderingHints.VALUE_FRACTIONALMETRICS_OFF);
        g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
        g.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE);
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
    }

    /** True for ASCII letters, digits, and word punctuation that should stay together. */
    public static boolean isAsciiWordChar(int cp) {
        return (cp >= 'A' && cp <= 'Z') || (cp >= 'a' && cp <= 'z')
                || (cp >= '0' && cp <= '9') || cp == '_' || cp == '.' || cp == '-';
    }

    /**
     * If {@code fit} would split an ASCII word, back up to the last non-word char.
     * Overlong tokens (no break in the chunk) are hard-split at {@code fit}.
     */
    public static int backUpAsciiWord(String s, int fit) {
        if (s == null || fit <= 0 || fit >= s.length()) return fit;
        int at = s.codePointAt(fit);
        int prev = s.codePointBefore(fit);
        if (isAsciiWordChar(at) && isAsciiWordChar(prev)) {
            int i = fit;
            while (i > 0) {
                int cp = s.codePointBefore(i);
                int n = Character.charCount(cp);
                if (!isAsciiWordChar(cp)) return i;
                i -= n;
            }
            return 0; // first ASCII word does not fit this budget; caller wraps or hard-splits
        }
        return fit;
    }

    /** Word-aware wrap: break on spaces; CJK may split per character; hard-split only overlong tokens. */
    public static java.util.List<String> wrapLines(String text, Style style, int px, int maxW) {
        java.util.List<String> lines = new java.util.ArrayList<>();
        if (text == null || text.isEmpty()) return lines;
        for (String para : text.replace("\r", "").split("\n", -1)) {
            if (para.isEmpty()) { lines.add(""); continue; }
            int i = 0;
            while (i < para.length()) {
                String remain = para.substring(i);
                if (width(remain, style, px) <= maxW) {
                    lines.add(remain);
                    break;
                }
                int lo = 1, hi = remain.length();
                while (lo < hi) {
                    int mid = (lo + hi + 1) >>> 1;
                    if (width(remain.substring(0, mid), style, px) <= maxW) lo = mid;
                    else hi = mid - 1;
                }
                int fit = lo;
                if (fit < 1) fit = Math.max(1, Character.charCount(remain.codePointAt(0)));
                if (width(remain.substring(0, Math.min(fit, remain.length())), style, px) > maxW && fit > 1) {
                    // still too wide (e.g. lo==1 too wide): keep 1 code point
                    fit = Math.max(1, Character.charCount(remain.codePointAt(0)));
                } else {
                    int backed = backUpAsciiWord(remain, fit);
                    if (backed > 0) fit = backed;
                    // backed==0: first word longer than the line — hard-split at lo
                }
                if (fit <= 0) fit = Math.max(1, Character.charCount(remain.codePointAt(0)));
                fit = pullKinsoku(remain, fit);
                String line = remain.substring(0, fit);
                // drop trailing spaces on the line
                int end = line.length();
                while (end > 0 && line.charAt(end - 1) == ' ') end--;
                lines.add(end == 0 ? line : line.substring(0, end));
                i += fit;
                while (i < para.length() && para.charAt(i) == ' ') i++;
            }
        }
        return lines;
    }

    /**
     * Maximum leading characters that fit in {@code maxPx}, ignoring word
     * boundaries. Used only when a whole ASCII word does not fit on an empty
     * line — keep as many characters as will fit, not one letter per line.
     */
    public static int fitMaxChars(Style style, int px, String s, int maxPx) {
        if (s == null || s.isEmpty() || maxPx <= 0) return 0;
        if (width(s, style, px) <= maxPx) return s.length();
        int lo = 0, hi = s.length();
        while (lo < hi) {
            int mid = (lo + hi + 1) >>> 1;
            if (width(s.substring(0, mid), style, px) <= maxPx) lo = mid;
            else hi = mid - 1;
        }
        if (lo < 1) return Math.max(1, Character.charCount(s.codePointAt(0)));
        return lo;
    }

    /** How many leading chars of {@code s} fit in {@code maxPx}, word-aware. */
    public static int fitWordAware(Style style, int px, String s, int maxPx) {
        if (s == null || s.isEmpty() || maxPx <= 0) return 0;
        if (width(s, style, px) <= maxPx) return s.length();
        int lo = 1, hi = s.length();
        while (lo < hi) {
            int mid = (lo + hi + 1) >>> 1;
            if (width(s.substring(0, mid), style, px) <= maxPx) lo = mid;
            else hi = mid - 1;
        }
        int fit = lo;
        if (fit < 1) return 0;
        if (width(s.substring(0, fit), style, px) > maxPx) return 0;
        int backed = backUpAsciiWord(s, fit);
        if (backed <= 0) return backed;
        return pullKinsoku(s, backed);
    }

    /**
     * CJK kinsoku: punctuation must not start a line. Pull 。，、！？)」 etc. onto
     * the current line even if it overflows the budget slightly.
     */
    public static int pullKinsoku(String s, int fit) {
        if (s == null || fit <= 0 || fit >= s.length()) return fit;
        int i = fit;
        while (i < s.length()) {
            int cp = s.codePointAt(i);
            if (!isLineStartKinsoku(cp)) break;
            i += Character.charCount(cp);
        }
        return i;
    }

    /** Characters forbidden at the start of a line (行頭禁則). */
    public static boolean isLineStartKinsoku(int cp) {
        if ("。，、．.?!,!？！;:；：)」』》】〉〕］｝’”′″%％°…‥–—·・ヽヾゝゞ々ー)".indexOf(cp) >= 0) return true;
        return cp == 0xFF0C || cp == 0xFF0E || cp == 0xFF01 || cp == 0xFF1F
                || cp == 0xFF09 || cp == 0xFF3D || cp == 0xFF5D
                || cp == 0xFE10 || cp == 0xFE11 || cp == 0xFE12
                || cp == 0xFE13 || cp == 0xFE14 || cp == 0xFE15;
    }
}
