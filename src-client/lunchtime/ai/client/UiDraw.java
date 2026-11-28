package lunchtime.ai.client;

import com.mojang.blaze3d.platform.GlStateManager;
import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.VertexSorting;
import org.joml.Matrix4f;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL12;
import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.geom.Ellipse2D;
import java.awt.geom.Line2D;
import java.awt.geom.Path2D;
import java.awt.geom.RoundRectangle2D;
import java.util.function.Consumer;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.util.LinkedHashMap;
import java.util.Map;
import javax.imageio.ImageIO;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;

/** Antialiased rounded rects, circles, and linearly-filtered images in framebuffer space. */
public final class UiDraw {
    private static int texSeq;
    private static final Map<String, Tex> CACHE = new LinkedHashMap<>(128, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, Tex> eldest) {
            if (size() > 256) {
                eldest.getValue().close();
                return true;
            }
            return false;
        }
    };

    public static final class Tex {
        public final ResourceLocation loc;
        public final int w, h;
        public final int sampleArgb;
        Tex(ResourceLocation loc, int w, int h) {
            this(loc, w, h, 0xFF888888);
        }
        Tex(ResourceLocation loc, int w, int h, int sampleArgb) {
            this.loc = loc;
            this.w = w;
            this.h = h;
            this.sampleArgb = sampleArgb;
        }
        public void close() {
            try { Minecraft.getInstance().getTextureManager().release(loc); } catch (Exception ignored) {}
        }
    }

    private UiDraw() {}

    public static NativeImage nativeFromArgb(BufferedImage img) {
        int w = img.getWidth();
        int h = img.getHeight();
        NativeImage ni = new NativeImage(w, h, true);
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                int argb = img.getRGB(x, y);
                int a = (argb >>> 24) & 0xFF;
                int r = (argb >>> 16) & 0xFF;
                int g = (argb >>> 8) & 0xFF;
                int b = argb & 0xFF;
                // NativeImage.setPixelRGBA stores little-endian RGBA memory (ABGR in the int).
                ni.setPixelRGBA(x, y, (a << 24) | (b << 16) | (g << 8) | r);
            }
        }
        return ni;
    }

    public static Tex register(BufferedImage img, boolean linear) {
        return register(nativeFromArgb(img), img.getWidth(), img.getHeight(), linear);
    }

    public static Tex register(NativeImage ni, int w, int h, boolean linear) {
        int sample = 0xFF888888;
        try {
            if (w > 0 && h > 0) sample = ni.getPixelRGBA(Math.min(w, ni.getWidth()) / 2, Math.min(h, ni.getHeight()) / 2);
            // NativeImage.setPixelRGBA / getPixelRGBA use FastColor.ABGR32 packing
            // (R in the low byte, A in the high byte) — convert to ARGB for UI fills.
            int a = (sample >>> 24) & 0xFF;
            int b = (sample >>> 16) & 0xFF;
            int g = (sample >>> 8) & 0xFF;
            int r = sample & 0xFF;
            sample = (a << 24) | (r << 16) | (g << 8) | b;
        } catch (Exception ignored) {}
        DynamicTexture tex = new DynamicTexture(ni);
        tex.setFilter(linear, false);
        // Official DynamicTexture registry (minecraft:dynamic/<name>_<n>). Iris /
        // ImmediatelyFast handle this path; a custom namespace can bind as missing.
        ResourceLocation loc = Minecraft.getInstance().getTextureManager().register("lunchtime_ai", tex);
        // Re-upload after TextureManager.assign so the GL id is the one blit will bind.
        tex.upload();
        return new Tex(loc, w, h, sample);
    }

    /** Blit a 1:1 dynamic image with a white ColorModulator (POSITION_TEX shader). */
    public static void blitImage(GuiGraphics g, ResourceLocation loc, int x, int y, int w, int h) {
        if (loc == null || w <= 0 || h <= 0) return;
        RenderSystem.setShaderColor(1f, 1f, 1f, 1f);
        RenderSystem.enableBlend();
        RenderSystem.defaultBlendFunc();
        var tm = Minecraft.getInstance().getTextureManager();
        var tex = tm.getTexture(loc);
        if (tex != null) {
            tex.setFilter(true, false);
            clampToEdge(tex);
        }
        RenderSystem.setShaderTexture(0, loc);
        g.blit(loc, x, y, 0, 0, w, h, w, h);
        RenderSystem.setShaderColor(1f, 1f, 1f, 1f);
    }

    /**
     * 1:1 nearest blit in framebuffer pixels. {@link UiPx#begin} applies a
     * 1/guiScale pose, so a normal blit at an fb coordinate that is not a
     * multiple of guiScale lands on a fractional GUI pixel and smears.
     */
    public static void blitNearestFb(GuiGraphics g, ResourceLocation loc, int x, int y, int w, int h) {
        if (loc == null || w <= 0 || h <= 0) return;
        g.flush();
        var tm = Minecraft.getInstance().getTextureManager();
        var tex = tm.getTexture(loc);
        if (tex != null) tex.setFilter(false, false);
        var win = Minecraft.getInstance().getWindow();
        int fbW = Math.max(1, win.getWidth());
        int fbH = Math.max(1, win.getHeight());
        // Vanilla GUI projection is setOrtho(0, guiW, guiH, 0, 1000, 21000) plus
        // a model-view translate of z=-11000. Reuse that z convention so glyphs
        // are not clipped, and only swap the x/y range to framebuffer pixels.
        RenderSystem.backupProjectionMatrix();
        Matrix4f ortho = new Matrix4f().setOrtho(0f, (float) fbW, (float) fbH, 0f, 1000f, 21000f);
        RenderSystem.setProjectionMatrix(ortho, VertexSorting.ORTHOGRAPHIC_Z);
        g.pose().pushPose();
        g.pose().last().pose().identity();
        g.pose().last().normal().identity();
        try {
            // GuiGraphics.flush() re-enables depth test. Boxes (g.blit of rounded
            // textures) may already have written depth, so a glyph at the same z
            // would be occluded — which is why labels inside buttons/fields
            // vanished after switching to a TTF family (vanilla drawString is
            // batched and flushed with depth test off).
            RenderSystem.disableDepthTest();
            RenderSystem.depthMask(false);
            RenderSystem.setShaderColor(1f, 1f, 1f, 1f);
            RenderSystem.enableBlend();
            RenderSystem.defaultBlendFunc();
            RenderSystem.setShaderTexture(0, loc);
            g.blit(loc, x, y, 0, 0, w, h, w, h);
        } finally {
            g.pose().popPose();
            RenderSystem.restoreProjectionMatrix();
            RenderSystem.depthMask(true);
            RenderSystem.disableDepthTest();
            RenderSystem.setShaderColor(1f, 1f, 1f, 1f);
        }
    }

    public static void rounded(GuiGraphics g, int x, int y, int w, int h, int r, int argb) {
        if (w <= 0 || h <= 0) return;
        r = Math.max(0, Math.min(r, Math.min(w, h) / 2));
        String key = "rr|" + w + "|" + h + "|" + r + "|" + Integer.toHexString(argb);
        Tex tex = CACHE.get(key);
        if (tex == null) {
            BufferedImage img = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
            Graphics2D gg = img.createGraphics();
            UiFonts.applyHints(gg);
            gg.setColor(color(argb));
            gg.fill(new RoundRectangle2D.Float(0.5f, 0.5f, w - 1f, h - 1f, r * 2f, r * 2f));
            gg.dispose();
            tex = register(img, true);
            CACHE.put(key, tex);
        }
        g.blit(tex.loc, x, y, 0, 0, w, h, w, h);
    }

    public static void roundedStroke(GuiGraphics g, int x, int y, int w, int h, int r, int argb, float stroke) {
        if (w <= 0 || h <= 0) return;
        r = Math.max(0, Math.min(r, Math.min(w, h) / 2));
        String key = "rs|" + w + "|" + h + "|" + r + "|" + Integer.toHexString(argb) + "|" + stroke;
        Tex tex = CACHE.get(key);
        if (tex == null) {
            BufferedImage img = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
            Graphics2D gg = img.createGraphics();
            UiFonts.applyHints(gg);
            gg.setColor(color(argb));
            gg.setStroke(new BasicStroke(stroke, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
            float inset = stroke / 2f;
            gg.draw(new RoundRectangle2D.Float(inset + 0.5f, inset + 0.5f, w - stroke - 1f, h - stroke - 1f, r * 2f, r * 2f));
            gg.dispose();
            tex = register(img, true);
            CACHE.put(key, tex);
        }
        g.blit(tex.loc, x, y, 0, 0, w, h, w, h);
    }

    public static void circle(GuiGraphics g, int x, int y, int d, int argb) {
        String key = "c|" + d + "|" + Integer.toHexString(argb);
        Tex tex = CACHE.get(key);
        if (tex == null) {
            BufferedImage img = new BufferedImage(d, d, BufferedImage.TYPE_INT_ARGB);
            Graphics2D gg = img.createGraphics();
            UiFonts.applyHints(gg);
            gg.setColor(color(argb));
            gg.fill(new Ellipse2D.Float(0.5f, 0.5f, d - 1f, d - 1f));
            gg.dispose();
            tex = register(img, true);
            CACHE.put(key, tex);
        }
        g.blit(tex.loc, x, y, 0, 0, d, d, d, d);
    }

    /** Draw the full texture scaled into dest (w,h), keeping UVs in 0..1 so it never tiles. */
    public static void blitLinear(GuiGraphics g, ResourceLocation loc, int x, int y, int w, int h, int texW, int texH) {
        if (w <= 0 || h <= 0 || texW <= 0 || texH <= 0) return;
        var tm = Minecraft.getInstance().getTextureManager();
        var tex = tm.getTexture(loc);
        if (tex != null) {
            tex.setFilter(true, false);
            clampToEdge(tex);
        }
        // 11-arg: dest size (w,h), source region = the whole texture.
        g.blit(loc, x, y, w, h, 0f, 0f, texW, texH, texW, texH);
    }

    public static void clampToEdge(net.minecraft.client.renderer.texture.AbstractTexture tex) {
        tex.bind();
        GlStateManager._texParameter(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_S, GL12.GL_CLAMP_TO_EDGE);
        GlStateManager._texParameter(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_T, GL12.GL_CLAMP_TO_EDGE);
    }

    public static void item(GuiGraphics g, ItemStack stack, int x, int y, int sizePx) {
        if (stack == null || stack.isEmpty()) return;
        // Parent pose is already 1/guiScale, so 1 unit = 1 framebuffer pixel.
        // renderItem draws a 16×16 box in the current pose; scale only by size/16.
        g.pose().pushPose();
        g.pose().translate(x, y, 0);
        float m = sizePx / 16.0f;
        g.pose().scale(m, m, 1f);
        g.renderItem(stack, 0, 0);
        g.pose().popPose();
    }

    public static Tex thumbnail(byte[] data, int maxW, int maxH) {
        if (data == null || data.length == 0) return null;
        try {
            BufferedImage src = ImageIO.read(new ByteArrayInputStream(data));
            if (src == null) {
                LunchtimeAiClient.LOGGER.warn("[lunchtime-ai-client] thumbnail ImageIO.read null ({} bytes)", data.length);
                return null;
            }
            int sw = src.getWidth(), sh = src.getHeight();
            float scale = Math.min(1f, Math.min(maxW / (float) sw, maxH / (float) sh));
            int dw = Math.max(1, Math.round(sw * scale));
            int dh = Math.max(1, Math.round(sh * scale));
            BufferedImage dst = new BufferedImage(dw, dh, BufferedImage.TYPE_INT_ARGB);
            Graphics2D gg = dst.createGraphics();
            gg.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
            gg.setColor(Color.WHITE);
            gg.fillRect(0, 0, dw, dh);
            gg.drawImage(src, 0, 0, dw, dh, null);
            gg.dispose();
            int sample = dst.getRGB(dw / 2, dh / 2);
            LunchtimeAiClient.LOGGER.info("[lunchtime-ai-client] thumbnail {}x{} from {} bytes, center=#{}",
                    dw, dh, data.length, Integer.toHexString(sample));
            Tex tex = register(dst, true);
            return new Tex(tex.loc, tex.w, tex.h, sample);
        } catch (Exception e) {
            LunchtimeAiClient.LOGGER.warn("[lunchtime-ai-client] thumbnail failed: {}", e.toString());
            return null;
        }
    }

    /** Rounded-square preview, baked the same way as chrome rounded() so the blit path matches. */
    public static Tex roundedImage(byte[] data, int size, int radius) {
        BufferedImage dst = roundedArgb(data, size, radius);
        return dst == null ? null : registerRounded(dst);
    }

    /** CPU-only part (decode + clip); safe on any thread. 2.6.3: run off the Render thread. */
    public static BufferedImage roundedArgb(byte[] data, int size, int radius) {
        if (data == null || data.length == 0 || size <= 0) return null;
        try {
            BufferedImage src = ImageIO.read(new ByteArrayInputStream(data));
            if (src == null) return null;
            BufferedImage dst = new BufferedImage(size, size, BufferedImage.TYPE_INT_ARGB);
            Graphics2D gg = dst.createGraphics();
            UiFonts.applyHints(gg);
            gg.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
            gg.setClip(new RoundRectangle2D.Float(0.5f, 0.5f, size - 1f, size - 1f, radius * 2f, radius * 2f));
            gg.drawImage(src, 0, 0, size, size, null);
            gg.dispose();
            return dst;
        } catch (Exception e) {
            LunchtimeAiClient.LOGGER.warn("[lunchtime-ai-client] roundedImage failed: {}", e.toString());
            return null;
        }
    }

    /** Render thread: upload a small prepared thumbnail. */
    public static Tex registerRounded(BufferedImage dst) {
        int size = dst.getWidth();
        int sample = dst.getRGB(size / 2, dst.getHeight() / 2);
        Tex tex = register(dst, true);
        return new Tex(tex.loc, size, dst.getHeight(), sample);
    }

    public static int[] fit(int srcW, int srcH, int maxW, int maxH) {
        if (srcW <= 0 || srcH <= 0) return new int[] {maxW, Math.max(1, maxH / 3)};
        float scale = Math.min(maxW / (float) srcW, maxH / (float) srcH);
        return new int[] {Math.max(1, Math.round(srcW * scale)), Math.max(1, Math.round(srcH * scale))};
    }


    public static void iconPlus(GuiGraphics g, int x, int y, int size, int argb) {
        icon(g, "plus", x, y, size, argb, gg -> {
            float s = size;
            gg.setStroke(new BasicStroke(Math.max(1.6f, s / 10f), BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
            float c = s / 2f, a = s * 0.26f;
            gg.draw(new Line2D.Float(c, c - a, c, c + a));
            gg.draw(new Line2D.Float(c - a, c, c + a, c));
        });
    }

    public static void iconShot(GuiGraphics g, int x, int y, int size, int argb) {
        // Two overlapping rounded squares (screenshot / ⧉), drawn so we do not
        // depend on a mathematical-symbol glyph being in the bundled subset.
        icon(g, "shot", x, y, size, argb, gg -> {
            float s = size;
            float sw = Math.max(1.4f, s / 12f);
            gg.setStroke(new BasicStroke(sw, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
            float a = s * 0.22f;
            float d = s * 0.42f;
            float r = 3.2f;
            gg.draw(new RoundRectangle2D.Float(a, a, d, d, r, r));
            gg.draw(new RoundRectangle2D.Float(a + s * 0.16f, a + s * 0.16f, d, d, r, r));
        });
    }

    public static void iconSend(GuiGraphics g, int x, int y, int size, int argb) {
        icon(g, "send", x, y, size, argb, gg -> {
            float s = size;
            float c = s / 2f;
            Path2D p = new Path2D.Float();
            // Filled paper-plane / arrow pointing right, inset inside the send circle.
            p.moveTo(c - s * 0.22f, c - s * 0.20f);
            p.lineTo(c + s * 0.24f, c);
            p.lineTo(c - s * 0.22f, c + s * 0.20f);
            p.lineTo(c - s * 0.14f, c + s * 0.04f);
            p.lineTo(c + s * 0.06f, c);
            p.lineTo(c - s * 0.14f, c - s * 0.04f);
            p.closePath();
            gg.fill(p);
        });
    }

    public static void iconClose(GuiGraphics g, int x, int y, int size, int argb) {
        icon(g, "close", x, y, size, argb, gg -> {
            float s = size;
            gg.setStroke(new BasicStroke(Math.max(1.5f, s / 9f), BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
            float m = s * 0.28f;
            gg.draw(new Line2D.Float(m, m, s - m, s - m));
            gg.draw(new Line2D.Float(s - m, m, m, s - m));
        });
    }

    private static void icon(GuiGraphics g, String name, int x, int y, int size, int argb, Consumer<Graphics2D> painter) {
        if (size <= 0) return;
        String key = "ic|" + name + "|" + size + "|" + Integer.toHexString(argb);
        Tex tex = CACHE.get(key);
        if (tex == null) {
            BufferedImage img = new BufferedImage(size, size, BufferedImage.TYPE_INT_ARGB);
            Graphics2D gg = img.createGraphics();
            UiFonts.applyHints(gg);
            gg.setColor(color(argb));
            painter.accept(gg);
            gg.dispose();
            tex = register(img, true);
            CACHE.put(key, tex);
        }
        g.blit(tex.loc, x, y, 0, 0, size, size, size, size);
    }

    private static Color color(int argb) {
        return new Color((argb >> 16) & 0xFF, (argb >> 8) & 0xFF, argb & 0xFF, (argb >>> 24) & 0xFF);
    }
}
