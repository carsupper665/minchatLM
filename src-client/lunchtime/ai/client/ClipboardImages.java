package lunchtime.ai.client;

import java.awt.GraphicsEnvironment;
import java.awt.Image;
import java.awt.Toolkit;
import java.awt.datatransfer.DataFlavor;
import java.awt.datatransfer.Transferable;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import javax.imageio.ImageIO;
import javax.swing.ImageIcon;

/**
 * Clipboard image + text paste.
 * <p>
 * Text paste must never depend on AWT: Minecraft's
 * {@code keyboardHandler.getClipboard()} / GLFW is the primary path (CJK
 * included). This class is only a fallback, and on Windows it uses Win32
 * {@code CF_UNICODETEXT} — not {@code Toolkit} — because AWT is usually
 * {@code headless=true} and would throw {@code HeadlessException}.
 * <p>
 * Images: Windows goes through {@link WindowsClipboard} (CF_DIBV5 / CF_DIB /
 * PNG / CF_HDROP, then PowerShell). Linux/macOS keep the AWT path when AWT is
 * not headless. Every entry point swallows failures so a missing image cannot
 * break text paste.
 */
public final class ClipboardImages {
    private ClipboardImages() {}

    public static boolean awtSafe() {
        try {
            if (Boolean.parseBoolean(System.getProperty("java.awt.headless", "false"))) return false;
            return !GraphicsEnvironment.isHeadless();
        } catch (Throwable t) {
            return false;
        }
    }

    public static BufferedImage getImage() {
        List<BufferedImage> all = getImages();
        return all.isEmpty() ? null : all.get(0);
    }

    public static List<BufferedImage> getImages() {
        return getImages(true);
    }

    /** Call off the Render thread. {@code allowPowershell}: spawn the Windows fallback (≤10 s). */
    public static List<BufferedImage> getImages(boolean allowPowershell) {
        List<BufferedImage> out = new ArrayList<>();
        try {
            if (WindowsClipboard.isWindows()) {
                out.addAll(WindowsClipboard.getImages(allowPowershell));
                if (!out.isEmpty()) return out;
            }
            if (awtSafe()) readAwtImages(out);
        } catch (Throwable t) {
            LunchtimeAiClient.LOGGER.info("[lunchtime-ai-client] clipboard image unavailable: {}", t.toString());
        }
        return out;
    }

    private static void readAwtImages(List<BufferedImage> out) {
        Transferable t = Toolkit.getDefaultToolkit().getSystemClipboard().getContents(null);
        if (t == null) return;
        BufferedImage img = fromImageFlavor(t);
        if (img != null) {
            out.add(img);
            return;
        }
        img = fromPngFlavor(t);
        if (img != null) {
            out.add(img);
            return;
        }
        fromFileList(t, out);
    }

    private static BufferedImage fromImageFlavor(Transferable t) {
        try {
            if (!t.isDataFlavorSupported(DataFlavor.imageFlavor)) return null;
            Image img = (Image) t.getTransferData(DataFlavor.imageFlavor);
            return toBuffered(img);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static BufferedImage fromPngFlavor(Transferable t) {
        try {
            DataFlavor png = new DataFlavor("image/png");
            if (!t.isDataFlavorSupported(png)) return null;
            Object d = t.getTransferData(png);
            if (d instanceof BufferedImage bi) return bi;
            if (d instanceof Image img) return toBuffered(img);
            if (d instanceof InputStream in) return ImageIO.read(in);
            if (d instanceof byte[] b) return ImageIO.read(new ByteArrayInputStream(b));
            return null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static void fromFileList(Transferable t, List<BufferedImage> out) {
        try {
            if (!t.isDataFlavorSupported(DataFlavor.javaFileListFlavor)) return;
            Object raw = t.getTransferData(DataFlavor.javaFileListFlavor);
            if (!(raw instanceof List<?> files)) return;
            for (Object o : files) {
                if (!(o instanceof File f) || !isImageFile(f)) continue;
                BufferedImage img = ImageIO.read(f);
                if (img != null) out.add(img);
            }
        } catch (Throwable ignored) {
        }
    }

    private static boolean isImageFile(File f) {
        return f != null && f.isFile() && WindowsDib.isImagePath(f.getName());
    }

    private static BufferedImage toBuffered(Image img) {
        if (img == null) return null;
        if (img instanceof BufferedImage bi) return bi;
        try {
            new ImageIcon(img).getImage();
        } catch (Throwable ignored) {}
        int w = img.getWidth(null);
        int h = img.getHeight(null);
        if (w <= 0 || h <= 0) return null;
        BufferedImage bi = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
        java.awt.Graphics2D g = bi.createGraphics();
        g.drawImage(img, 0, 0, null);
        g.dispose();
        return bi;
    }

    /**
     * Fallback text when GLFW / {@code keyboardHandler.getClipboard()} is empty.
     * Windows: Win32 unicode. Elsewhere: AWT only if it is safe.
     */
    public static String getText() {
        try {
            if (WindowsClipboard.isWindows()) {
                String w = WindowsClipboard.getText();
                if (w != null && !w.isEmpty()) return w;
            }
            if (!awtSafe()) return null;
            Transferable t = Toolkit.getDefaultToolkit().getSystemClipboard().getContents(null);
            if (t == null || !t.isDataFlavorSupported(DataFlavor.stringFlavor)) return null;
            Object v = t.getTransferData(DataFlavor.stringFlavor);
            if (v == null) return null;
            String s = String.valueOf(v);
            return s.isEmpty() ? null : s;
        } catch (Throwable t) {
            return null;
        }
    }

    public static ClientState.Attachment asAttachment(String name) {
        BufferedImage img = getImage();
        if (img == null) return null;
        return ClientImages.compress(img, name == null ? "clipboard.png" : name);
    }

    public static List<ClientState.Attachment> asAttachments(String baseName) {
        return asAttachments(baseName, true);
    }

    public static List<ClientState.Attachment> asAttachments(String baseName, boolean allowPowershell) {
        List<ClientState.Attachment> out = new ArrayList<>();
        String base = baseName == null || baseName.isBlank() ? "clipboard.png" : baseName;
        if (!base.toLowerCase(Locale.ROOT).endsWith(".png")) base = base + ".png";
        int i = 0;
        for (BufferedImage img : getImages(allowPowershell)) {
            i++;
            String name = i == 1 ? base : base.substring(0, base.length() - 4) + "-" + i + ".png";
            ClientState.Attachment a = ClientImages.compress(img, name);
            if (a != null) out.add(a);
        }
        return out;
    }

    /** AWT write is a best-effort dual-write for X11; never required for success. */
    public static boolean setText(String text) {
        if (text == null) return false;
        if (!awtSafe()) return false;
        try {
            Toolkit.getDefaultToolkit().getSystemClipboard()
                    .setContents(new java.awt.datatransfer.StringSelection(text), null);
            return true;
        } catch (Throwable t) {
            LunchtimeAiClient.LOGGER.info("[lunchtime-ai-client] set clipboard text skipped: {}", t.toString());
            return false;
        }
    }

    public static boolean setImage(BufferedImage img) {
        if (!awtSafe()) return false;
        try {
            Toolkit.getDefaultToolkit().getSystemClipboard().setContents(new Transferable() {
                @Override public DataFlavor[] getTransferDataFlavors() {
                    try {
                        return new DataFlavor[] { DataFlavor.imageFlavor, new DataFlavor("image/png") };
                    } catch (Exception e) {
                        return new DataFlavor[] { DataFlavor.imageFlavor };
                    }
                }
                @Override public boolean isDataFlavorSupported(DataFlavor flavor) {
                    if (flavor == null) return false;
                    return DataFlavor.imageFlavor.equals(flavor) || flavor.isMimeTypeEqual("image/png");
                }
                @Override public Object getTransferData(DataFlavor flavor) {
                    if (flavor != null && flavor.isMimeTypeEqual("image/png")) {
                        try {
                            var bos = new java.io.ByteArrayOutputStream();
                            ImageIO.write(img, "png", bos);
                            return new java.io.ByteArrayInputStream(bos.toByteArray());
                        } catch (Exception e) {
                            return img;
                        }
                    }
                    return img;
                }
            }, null);
            return true;
        } catch (Throwable t) {
            LunchtimeAiClient.LOGGER.info("[lunchtime-ai-client] set clipboard image skipped: {}", t.toString());
            return false;
        }
    }
}
