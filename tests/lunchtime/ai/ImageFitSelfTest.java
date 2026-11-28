package lunchtime.ai;

import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.util.Random;
import javax.imageio.ImageIO;
import lunchtime.ai.net.ImageFit;

/**
 * T-03 / REV-05（亦供 REV-14 驗收）：ImageFit 自給自足測試，不需外部圖片參數檔。
 * 鎖定：格式嗅探 sniff / ext、超限雜訊大圖會被壓成 ≤ limit 的 JPEG、無效輸入拒絕。
 * 刪除 Pictures / ClientImages 中的重複 JPEG 死碼前後，此測試結果必須一致。
 *
 * <p>依賴：ImageFit 目前引用 AiC2S.MAX_CHUNK（AiC2S import net.minecraft.*），
 * 因此在 REV-14 完成「常數反轉」前，此測試編譯時仍需 testenv（或僅含 MAX_CHUNK 的替身類別）。
 */
public final class ImageFitSelfTest {
    private static int fails = 0;

    public static void main(String[] args) throws Exception {
        testSniffAndExt();
        testOversizeFit();
        testOversizeFitImage();
        testRejects();
        if (fails > 0) {
            System.err.println("ImageFitSelfTest FAILED " + fails);
            System.exit(1);
        }
        System.out.println("ImageFitSelfTest ok");
    }

    static void testSniffAndExt() {
        byte[] png = pad(new byte[] {(byte) 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A});
        byte[] jpg = pad(new byte[] {(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xE0});
        byte[] gif = pad(new byte[] {'G', 'I', 'F', '8', '9', 'a'});
        byte[] webp = new byte[] {'R', 'I', 'F', 'F', 0, 0, 0, 0, 'W', 'E', 'B', 'P', 0, 0};
        eq("sniff png", "image/png", ImageFit.sniff(png));
        eq("sniff jpeg", "image/jpeg", ImageFit.sniff(jpg));
        eq("sniff gif", "image/gif", ImageFit.sniff(gif));
        eq("sniff webp", "image/webp", ImageFit.sniff(webp));
        eq("sniff 未知格式", null, ImageFit.sniff(new byte[16]));
        eq("sniff 太短（<12 bytes）", null, ImageFit.sniff(new byte[] {(byte) 0x89, 'P', 'N', 'G'}));
        eq("sniff null", null, ImageFit.sniff(null));
        eq("ext jpeg", "jpg", ImageFit.ext("image/jpeg"));
        eq("ext gif", "gif", ImageFit.ext("image/gif"));
        eq("ext webp", "webp", ImageFit.ext("image/webp"));
        eq("ext png", "png", ImageFit.ext("image/png"));
        eq("ext null -> png", "png", ImageFit.ext(null));
        // REV-01 修正時建議用 ext(sniff(data)) 取得實際副檔名
        eq("ext(sniff(png)) == png", "png", ImageFit.ext(ImageFit.sniff(png)));
        eq("mb 格式", "7.2 MB", ImageFit.mb(7_168_000));
    }

    static void testOversizeFit() throws Exception {
        BufferedImage noise = noise(400, 400);
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        ImageIO.write(noise, "png", bos);
        byte[] png = bos.toByteArray();
        int limit = 20_000;
        ok("前提：雜訊 PNG 超過 limit（" + png.length + " bytes）", png.length > limit);
        ImageFit.Result r = ImageFit.fit(png, limit);
        ok("fit 超限 -> compressed", r.compressed);
        ok("fit 超限 -> data <= limit（" + r.data.length + "）", r.data.length <= limit);
        eq("fit 超限 -> image/jpeg", "image/jpeg", r.mime);
        eq("fit 超限 -> ext jpg", "jpg", r.ext);
        eq("fit 超限 -> originalBytes", png.length, r.originalBytes);
        ok("fit 超限 -> note 含「超過上限，已壓縮為」", r.note() != null && r.note().contains("超過上限，已壓縮為"));
        BufferedImage back = ImageIO.read(new ByteArrayInputStream(r.data));
        ok("fit 結果可解碼且尺寸與 Result 一致", back != null && back.getWidth() == r.width && back.getHeight() == r.height);
        ok("fit 結果尺寸不大於原圖", r.width <= 400 && r.height <= 400);
    }

    static void testOversizeFitImage() throws Exception {
        int limit = 20_000;
        ImageFit.Result r = ImageFit.fitImage(noise(400, 400), limit);
        ok("fitImage 超限 -> compressed", r.compressed);
        ok("fitImage 超限 -> data <= limit", r.data.length <= limit);
        eq("fitImage 超限 -> image/jpeg", "image/jpeg", r.mime);
        ok("fitImage 超限 -> note 非空", r.note() != null);
        // 小圖：無損 PNG、不壓縮、無 note
        ImageFit.Result small = ImageFit.fitImage(new BufferedImage(8, 8, BufferedImage.TYPE_INT_ARGB), limit);
        ok("fitImage 小圖 -> png 不壓縮", "image/png".equals(small.mime) && !small.compressed && small.note() == null);
    }

    static void testRejects() throws Exception {
        expectIae("fit null", () -> ImageFit.fit(null, 1000));
        expectIae("fit 空陣列", () -> ImageFit.fit(new byte[0], 1000));
        expectIae("fit 垃圾 bytes", () -> ImageFit.fit(new byte[100], 1000));
        // PNG magic 但內容損壞、且未超限 -> 無法解讀
        byte[] fakePng = pad(new byte[] {(byte) 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A});
        expectIae("fit 損壞 PNG", () -> ImageFit.fit(fakePng, 1000));
    }

    interface Body { void run() throws Exception; }

    static void expectIae(String name, Body b) {
        try {
            b.run();
            ok(name + " -> 應拋 IllegalArgumentException", false);
        } catch (IllegalArgumentException e) {
            ok(name + " -> IllegalArgumentException: " + e.getMessage(), true);
        } catch (Exception e) {
            ok(name + " -> 拋出非預期例外 " + e, false);
        }
    }

    static BufferedImage noise(int w, int h) {
        Random rnd = new Random(42);
        BufferedImage img = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
        for (int y = 0; y < h; y++) for (int x = 0; x < w; x++) img.setRGB(x, y, rnd.nextInt(0xFFFFFF));
        return img;
    }

    static byte[] pad(byte[] head) {
        byte[] b = new byte[32];
        System.arraycopy(head, 0, b, 0, head.length);
        return b;
    }

    private static void ok(String name, boolean cond) {
        System.out.println((cond ? "ok   " : "FAIL ") + name);
        if (!cond) fails++;
    }

    private static void eq(String name, Object expected, Object actual) {
        boolean ok = expected == null ? actual == null : expected.equals(actual);
        System.out.println((ok ? "ok   " : "FAIL ") + name + (ok ? "" : " expected=" + expected + " actual=" + actual));
        if (!ok) fails++;
    }
}
