package lunchtime.ai.client;

import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import net.minecraft.client.Minecraft;
import org.lwjgl.glfw.GLFW;

/**
 * Clipboard and F2 screenshot reads. Image bytes are decoded off the Render thread;
 * the screen is only touched again on the client thread.
 */
final class ClipboardController {
    interface Host {
        boolean isShowing();
        void toast(String msg, long ms);
        void addAttachments(List<ClientState.Attachment> incoming);
        boolean inputFocused();
        void insertAtCaret(String clip);
        Minecraft minecraft();
        int chipW();
        int chipRadius();
        int maxAttachments();
        Path gameDir();
    }

    private final Host host;
    private final ExecutorService clip = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "lunchtime-ai-clipboard");
        t.setDaemon(true);
        return t;
    });
    private final AtomicBoolean pasting = new AtomicBoolean();
    private final AtomicInteger pasteGen = new AtomicInteger();

    ClipboardController(Host host) { this.host = host; }

    void execute(Runnable task) { clip.execute(task); }

    void setClipboard(String text) {
        if (text == null) return;
        boolean ok = false;
        try {
            Minecraft mc = host.minecraft();
            if (mc != null) {
                GLFW.glfwSetClipboardString(mc.getWindow().getWindow(), text);
                ok = true;
            }
        } catch (Exception e) {
            LunchtimeAiClient.LOGGER.warn("[lunchtime-ai-client] glfw clipboard failed: {}", e.toString());
        }
        if (ClipboardImages.setText(text)) ok = true;
        if (!ok) host.toast("無法寫入剪貼簿。", 2000);
        else LunchtimeAiClient.LOGGER.info("[lunchtime-ai-client] copied {} chars to clipboard", text.length());
    }

    String clipboardText() {
        Minecraft mc = host.minecraft();
        try {
            if (mc != null && mc.keyboardHandler != null) {
                String t = mc.keyboardHandler.getClipboard();
                if (t != null && !t.isEmpty()) return t;
            }
        } catch (Throwable ignored) {}
        try {
            if (mc != null) {
                String t = GLFW.glfwGetClipboardString(mc.getWindow().getWindow());
                if (t != null && !t.isEmpty()) return t;
            }
        } catch (Throwable ignored) {}
        try {
            String t = WindowsClipboard.getText();
            if (t != null && !t.isEmpty()) return t;
        } catch (Throwable ignored) {}
        return "";
    }

    void pasteImageAsync(boolean fromButton, boolean textFallback) {
        if (!pasting.compareAndSet(false, true)) {
            if (textFallback && (WindowsClipboard.isWindows() || !ClipboardImages.awtSafe())) {
                pasteGen.incrementAndGet();
                pasteClipboardText(null, false);
            } else {
                host.toast("正在讀取剪貼簿…", 1500);
            }
            return;
        }
        final int gen = pasteGen.get();
        if (fromButton) host.toast("正在讀取剪貼簿圖片…", 1500);
        clip.execute(() -> {
            List<ClientState.Attachment> incoming = List.of();
            String bgText = null;
            boolean awtFinal = false;
            long t0 = System.nanoTime();
            try {
                incoming = ClipboardImages.asAttachments("clipboard.png", fromButton);
                if (incoming.isEmpty() && textFallback) {
                    bgText = ClipboardImages.getText();
                    awtFinal = !WindowsClipboard.isWindows() && ClipboardImages.awtSafe();
                }
                for (ClientState.Attachment a : incoming) {
                    a.thumb = UiDraw.roundedArgb(a.data, host.chipW(), host.chipRadius());
                    a.thumbDone = true;
                }
            } catch (Throwable t) {
                LunchtimeAiClient.LOGGER.info("[lunchtime-ai-client] clipboard read failed: {}", t.toString());
            }
            long tookMs = (System.nanoTime() - t0) / 1_000_000L;
            if (tookMs > 200) {
                LunchtimeAiClient.LOGGER.info("[lunchtime-ai-client] clipboard read took {} ms off the Render thread (images={})",
                        tookMs, incoming.size());
            }
            List<ClientState.Attachment> got = incoming;
            String text = bgText;
            boolean noGlfw = awtFinal;
            Minecraft.getInstance().execute(() -> {
                pasting.set(false);
                if (!host.isShowing()) return;
                if (!got.isEmpty()) host.addAttachments(got);
                else if (textFallback && gen == pasteGen.get()) pasteClipboardText(text, noGlfw);
                else host.toast("剪貼簿裡沒有圖片。可先複製一張圖再 Ctrl+V。", 2500);
            });
        });
    }

    void pasteClipboardText(String fromBackground, boolean skipGlfw) {
        String clipText = fromBackground;
        if ((clipText == null || clipText.isEmpty()) && !skipGlfw) {
            try {
                Minecraft mc = host.minecraft();
                if (mc != null && mc.keyboardHandler != null) clipText = mc.keyboardHandler.getClipboard();
            } catch (Throwable ignored) {}
        }
        if (clipText != null && !clipText.isEmpty() && host.inputFocused()) {
            host.insertAtCaret(clipText);
            return;
        }
        host.toast("剪貼簿裡沒有可貼上的文字或圖片。", 2500);
    }

    void attachShot() {
        if (ClientState.attachments.size() >= host.maxAttachments()) {
            host.toast("一次最多附上 " + host.maxAttachments() + " 張圖片。", 2500);
            return;
        }
        Path dir = host.gameDir();
        clip.execute(() -> {
            Path latest = ClientImages.latestScreenshot(dir);
            ClientState.Attachment att = latest == null ? null : ClientImages.fromFile(latest);
            if (att != null) {
                att.thumb = UiDraw.roundedArgb(att.data, host.chipW(), host.chipRadius());
                att.thumbDone = true;
            }
            Minecraft.getInstance().execute(() -> {
                if (!host.isShowing()) return;
                if (latest == null) host.toast("找不到 F2 截圖（saves 旁的 screenshots/）。", 2500);
                else if (att == null) host.toast("讀取截圖失敗：" + latest.getFileName(), 2500);
                else host.addAttachments(List.of(att));
            });
        });
    }
}
