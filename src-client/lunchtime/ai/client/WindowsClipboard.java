package lunchtime.ai.client;

import com.sun.jna.Native;
import com.sun.jna.Pointer;
import com.sun.jna.platform.win32.BaseTSD;
import com.sun.jna.platform.win32.WinDef;
import com.sun.jna.platform.win32.WinNT;
import com.sun.jna.win32.StdCallLibrary;
import com.sun.jna.win32.W32APIOptions;
import java.awt.image.BufferedImage;
import java.io.File;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeUnit;
import javax.imageio.ImageIO;

/**
 * Read the Windows clipboard without AWT. Minecraft launchers on Windows
 * often set {@code java.awt.headless=true}, so {@code Toolkit.getSystemClipboard()}
 * throws {@code HeadlessException} and must not be used for text or images.
 * <p>
 * Formats tried for images: registered {@code PNG}, {@code CF_DIBV5},
 * {@code CF_DIB}, then {@code CF_HDROP} file lists. Text uses
 * {@code CF_UNICODETEXT}. A PowerShell {@code Get-Clipboard -Format Image}
 * fallback runs only if Win32 returns nothing.
 * This class is never loaded on Linux except by tests of {@link WindowsDib}.
 */
public final class WindowsClipboard {
    public static final int CF_TEXT = 1;
    public static final int CF_BITMAP = 2;
    public static final int CF_UNICODETEXT = 13;
    public static final int CF_HDROP = 15;
    public static final int CF_DIB = 8;
    public static final int CF_DIBV5 = 17;

    private WindowsClipboard() {}

    public static boolean isWindows() {
        String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        return os.contains("win");
    }

    public static String getText() {
        if (!isWindows()) return null;
        try {
            return win32Text();
        } catch (Throwable t) {
            log("win32 text failed: " + t);
            return null;
        }
    }

    public static List<BufferedImage> getImages() {
        return getImages(true);
    }

    public static List<BufferedImage> getImages(boolean allowPowershell) {
        List<BufferedImage> out = new ArrayList<>();
        if (!isWindows()) return out;
        try {
            win32Images(out);
        } catch (Throwable t) {
            log("win32 images failed: " + t);
        }
        if (out.isEmpty() && allowPowershell) {
            try {
                BufferedImage ps = powershellImage();
                if (ps != null) out.add(ps);
            } catch (Throwable t) {
                log("powershell image failed: " + t);
            }
        }
        return out;
    }

    private static String win32Text() {
        if (!openClipboardRetry()) return null;
        try {
            WinNT.HANDLE h = User32Clip.INSTANCE.GetClipboardData(CF_UNICODETEXT);
            if (h == null) return null;
            Pointer p = Kernel32Clip.INSTANCE.GlobalLock(h);
            if (p == null) return null;
            try {
                String s = p.getWideString(0);
                if (s == null) return null;
                s = s.replace("\r\n", "\n").replace('\r', '\n');
                return s.isEmpty() ? null : s;
            } finally {
                Kernel32Clip.INSTANCE.GlobalUnlock(h);
            }
        } finally {
            User32Clip.INSTANCE.CloseClipboard();
        }
    }

    private static void win32Images(List<BufferedImage> out) {
        if (!openClipboardRetry()) return;
        try {
            int pngFmt = registeredPngFormat();
            if (pngFmt != 0) {
                BufferedImage img = imageFromHandle(User32Clip.INSTANCE.GetClipboardData(pngFmt), true);
                if (img != null) {
                    out.add(img);
                    return;
                }
            }
            for (int fmt : new int[] {CF_DIBV5, CF_DIB}) {
                BufferedImage img = imageFromHandle(User32Clip.INSTANCE.GetClipboardData(fmt), false);
                if (img != null) {
                    out.add(img);
                    return;
                }
            }
            imagesFromHdrop(User32Clip.INSTANCE.GetClipboardData(CF_HDROP), out);
        } finally {
            User32Clip.INSTANCE.CloseClipboard();
        }
    }


    private static boolean openClipboardRetry() {
        for (int i = 0; i < 8; i++) {
            try {
                if (User32Clip.INSTANCE.OpenClipboard(null)) return true;
            } catch (Throwable t) {
                log("OpenClipboard " + i + ": " + t);
            }
            try { Thread.sleep(20L * (i + 1)); } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
                return false;
            }
        }
        return false;
    }

    private static int registeredPngFormat() {
        try {
            int a = User32Clip.INSTANCE.RegisterClipboardFormat("PNG");
            int b = User32Clip.INSTANCE.RegisterClipboardFormat("image/png");
            // Prefer a format that is actually present.
            if (a != 0 && User32Clip.INSTANCE.IsClipboardFormatAvailable(a)) return a;
            if (b != 0 && User32Clip.INSTANCE.IsClipboardFormatAvailable(b)) return b;
            return a != 0 ? a : b;
        } catch (Throwable t) {
            return 0;
        }
    }

    private static BufferedImage imageFromHandle(WinNT.HANDLE h, boolean png) {
        if (h == null) return null;
        Pointer p = Kernel32Clip.INSTANCE.GlobalLock(h);
        if (p == null) return null;
        try {
            int size = sizeOf(h);
            if (size <= 0) return null;
            byte[] data = p.getByteArray(0, size);
            return png ? WindowsDib.decode(data) : WindowsDib.decodeDib(data);
        } finally {
            Kernel32Clip.INSTANCE.GlobalUnlock(h);
        }
    }

    private static int sizeOf(WinNT.HANDLE h) {
        try {
            return Kernel32Clip.INSTANCE.GlobalSize(h).intValue();
        } catch (Throwable t) {
            return 0;
        }
    }

    private static void imagesFromHdrop(WinNT.HANDLE h, List<BufferedImage> out) {
        if (h == null) return;
        Pointer p = Kernel32Clip.INSTANCE.GlobalLock(h);
        if (p == null) return;
        try {
            int size = sizeOf(h);
            if (size <= 0) return;
            byte[] data = p.getByteArray(0, size);
            for (String path : WindowsDib.parseHdrop(data)) {
                if (!WindowsDib.isImagePath(path)) continue;
                File f = new File(path);
                if (!f.isFile()) continue;
                try {
                    BufferedImage img = ImageIO.read(f);
                    if (img != null) out.add(img);
                } catch (Exception ignored) {}
            }
        } finally {
            Kernel32Clip.INSTANCE.GlobalUnlock(h);
        }
    }

    /** Last-resort image read. Isolated process, short timeout, never throws out. */
    static BufferedImage powershellImage() {
        if (!isWindows()) return null;
        java.util.concurrent.atomic.AtomicReference<BufferedImage> ref =
                new java.util.concurrent.atomic.AtomicReference<>();
        java.util.concurrent.atomic.AtomicReference<Process> proc =
                new java.util.concurrent.atomic.AtomicReference<>();
        Thread t = new Thread(() -> {
            PathScratch scratch = PathScratch.create();
            if (scratch == null) return;
            try {
                String ps = "Get-Clipboard -Format Image | ForEach-Object { $_.Save('"
                        + scratch.pngEscaped() + "', [System.Drawing.Imaging.ImageFormat]::Png) }";
                ProcessBuilder pb = new ProcessBuilder(
                        "powershell.exe", "-NoProfile", "-STA", "-NonInteractive", "-Command", ps);
                pb.redirectErrorStream(true);
                Process p = pb.start();
                proc.set(p);
                boolean done = p.waitFor(10, TimeUnit.SECONDS);
                if (!done) {
                    p.destroyForcibly();
                    return;
                }
                if (!Files.isRegularFile(scratch.png) || Files.size(scratch.png) < 32) return;
                // Always go through ImageIO so the result matches our PNG decoder path.
                BufferedImage img = ImageIO.read(scratch.png.toFile());
                if (img != null) ref.set(img);
            } catch (Throwable ignored) {
            } finally {
                scratch.cleanup();
            }
        }, "lt-clip-ps");
        t.setDaemon(true);
        t.start();
        try {
            t.join(10_000L);
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
        }
        if (t.isAlive()) {
            Process p = proc.get();
            if (p != null) p.destroyForcibly();
            t.interrupt();
        }
        return ref.get();
    }

    /**
     * Clipboard and HGLOBAL helpers. The JNA 5.14 User32/Kernel32 interfaces
     * shipped with Minecraft 1.21 do not declare these methods, so we map them
     * ourselves. Only touched on Windows ({@link #isWindows()}).
     */
    private interface User32Clip extends StdCallLibrary {
        User32Clip INSTANCE = Native.load("user32", User32Clip.class, W32APIOptions.DEFAULT_OPTIONS);
        boolean OpenClipboard(WinDef.HWND hWnd);
        boolean CloseClipboard();
        WinNT.HANDLE GetClipboardData(int uFormat);
        boolean IsClipboardFormatAvailable(int format);
        int RegisterClipboardFormat(String format);
    }

    private interface Kernel32Clip extends StdCallLibrary {
        Kernel32Clip INSTANCE = Native.load("kernel32", Kernel32Clip.class, W32APIOptions.DEFAULT_OPTIONS);
        Pointer GlobalLock(WinNT.HANDLE hMem);
        boolean GlobalUnlock(WinNT.HANDLE hMem);
        BaseTSD.SIZE_T GlobalSize(WinNT.HANDLE hMem);
    }

    private static final class PathScratch {
        final java.nio.file.Path dir;
        final java.nio.file.Path png;
        static PathScratch create() {
            try {
                java.nio.file.Path dir = Files.createTempDirectory("lt-clip-");
                return new PathScratch(dir, dir.resolve("clip.png"));
            } catch (Exception e) {
                return null;
            }
        }
        PathScratch(java.nio.file.Path dir, java.nio.file.Path png) {
            this.dir = dir;
            this.png = png;
        }
        String pngEscaped() {
            return png.toAbsolutePath().toString().replace("'", "''");
        }
        void cleanup() {
            try { Files.deleteIfExists(png); } catch (Exception ignored) {}
            try { Files.deleteIfExists(dir); } catch (Exception ignored) {}
        }
    }

    private static void log(String msg) {
        try {
            LunchtimeAiClient.LOGGER.info("[lunchtime-ai-client] windows clipboard: {}", msg);
        } catch (Throwable ignored) {}
    }
}
