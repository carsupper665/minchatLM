package lunchtime.ai;

import java.nio.file.Path;
import java.util.List;
import lunchtime.ai.net.ImageFit;

/**
 * T-05 / T-07 / T-08（REV-08、REV-09、REV-14）：
 * AiConfig.sanitize()、PlayerSession 與 WslSupport 純工具方法的行為保護測試。
 *
 * <p>依賴：AiConfig 使用 Gson、ImageFit.MAX_BYTES 與 LunchtimeAi.LOGGER，
 * WslSupport 僅依賴 JDK 與 AiConfig。待 REV-14 解耦常數與 LOGGER 後可完全脫離 testenv 獨立執行。
 */
public final class AiConfigAndWslTest {
    private static int fails = 0;

    public static void main(String[] args) {
        testConfigDefaultsAndSanitize();
        testPlayerSession();
        testWslSupport();
        if (fails > 0) {
            System.err.println("AiConfigAndWslTest FAILED " + fails);
            System.exit(1);
        }
        System.out.println("AiConfigAndWslTest ok");
    }

    static void testConfigDefaultsAndSanitize() {
        // 鎖定 AiConfig 預設值（REV-08：SettingsView 預設值應與此對齊）
        AiConfig def = new AiConfig();
        eq("default cooldownSeconds", 10, def.cooldownSeconds);
        eq("default timeoutSeconds", 120, def.timeoutSeconds);
        eq("default maxImageBytes", ImageFit.MAX_BYTES, def.maxImageBytes);
        eq("default backend", "auto", def.backend);
        eq("default useWsl", "auto", def.useWsl);

        // sanitize 下限裁切與舊版遷移
        AiConfig low = new AiConfig();
        low.timeoutSeconds = 5;
        low.modelContextWindow = 100;
        low.compactThresholdPercent = 0;
        low.compactRemainderPercent = 0;
        low.compactMaxTokens = 50;
        low.cooldownSeconds = -3;
        low.dailyCap = -1;
        low.topK = 0;
        low.dailyCapZone = "  ";
        low.maxImageBytes = 1_500_000; // pre-2.6.3 舊預設值，應自動升級
        low.maxImageDimension = 64;
        low.imagesPerDay = -2;
        low.maxImagesPerAsk = 0;
        low.backend = "not_a_backend";
        low.useWsl = "always";
        low.command = "grok\r\n--help";
        low.sanitize();

        eq("timeout lower clamp", 15, low.timeoutSeconds);
        eq("contextWindow lower clamp", 1000, low.modelContextWindow);
        eq("compactThreshold lower clamp", 1, low.compactThresholdPercent);
        eq("compactRemainder lower clamp", 1, low.compactRemainderPercent);
        eq("compactMaxTokens lower clamp", 200, low.compactMaxTokens);
        eq("cooldown lower clamp", 0, low.cooldownSeconds);
        eq("dailyCap lower clamp", 0, low.dailyCap);
        eq("topK lower clamp", 1, low.topK);
        eq("dailyCapZone fallback", "Asia/Taipei", low.dailyCapZone);
        eq("legacy 1.5MB migrated to MAX_BYTES", ImageFit.MAX_BYTES, low.maxImageBytes);
        eq("maxImageDimension lower clamp", 256, low.maxImageDimension);
        eq("imagesPerDay lower clamp", 0, low.imagesPerDay);
        eq("maxImagesPerAsk lower clamp", 1, low.maxImagesPerAsk);
        eq("invalid backend -> auto", "auto", low.backend);
        eq("useWsl always -> on", "on", low.useWsl);
        eq("command strip CR", "grok\n--help", low.command);

        // sanitize 上限裁切與其他 enum 值
        AiConfig high = new AiConfig();
        high.timeoutSeconds = 999;
        high.compactThresholdPercent = 150;
        high.compactRemainderPercent = 99;
        high.topK = 99;
        high.maxImageBytes = ImageFit.MAX_BYTES + 1000;
        high.maxImageDimension = 9999;
        high.maxImagesPerAsk = 20;
        high.backend = "CLAUDE";
        high.useWsl = "never";
        high.sanitize();

        eq("timeout upper clamp", 300, high.timeoutSeconds);
        eq("compactThreshold upper clamp", 99, high.compactThresholdPercent);
        eq("compactRemainder upper clamp", 90, high.compactRemainderPercent);
        eq("topK upper clamp", 20, high.topK);
        eq("maxImageBytes upper clamp", ImageFit.MAX_BYTES, high.maxImageBytes);
        eq("maxImageDimension upper clamp", 2048, high.maxImageDimension);
        eq("maxImagesPerAsk upper clamp", 8, high.maxImagesPerAsk);
        eq("backend lowercased", "claude", high.backend);
        eq("useWsl never -> off", "off", high.useWsl);
    }

    static void testPlayerSession() {
        PlayerSession s = new PlayerSession();
        s.playerUuid = "00000000-0000-0000-0000-000000000001";
        s.playerName = "Steve";
        s.asksDay = "2026-11-28";
        s.asksToday = 5;
        s.imagesToday = 3;
        s.grokSessionId = "sid-1";
        s.focusIds.add("minecraft:apple");

        // 同日 rollDaily 不清零
        s.rollDaily("2026-11-28");
        eq("same day asksToday kept", 5, s.asksToday);
        eq("same day imagesToday kept", 3, s.imagesToday);

        // resetCliSession 不影響每日額度
        s.resetCliSession();
        ok("reset clears grokSessionId", !s.hasGrokSession());
        ok("reset clears focusIds", s.focusIds.isEmpty());
        eq("reset keeps asksToday", 5, s.asksToday);
        eq("reset keeps imagesToday", 3, s.imagesToday);

        // 換日 rollDaily 清零每日額度
        s.rollDaily("2026-11-29");
        eq("new day asksToday reset", 0, s.asksToday);
        eq("new day imagesToday reset", 0, s.imagesToday);
        eq("new day asksDay updated", "2026-11-29", s.asksDay);
    }

    static void testWslSupport() {
        // windowsToWsl
        eq("win C backslash", "/mnt/c/Users/car/a.txt", WslSupport.windowsToWsl("C:\\Users\\car\\a.txt"));
        eq("win D forward slash", "/mnt/d/work/file", WslSupport.windowsToWsl("D:/work/file"));
        eq("already unix path", "/home/car/bin/grok", WslSupport.windowsToWsl("/home/car/bin/grok"));
        eq("windowsToWsl null", null, WslSupport.windowsToWsl(null));

        // maybeToWslArg：只轉真正路徑，不誤傷 prompt 或 JSON
        eq("maybe path", "/mnt/c/foo/bar", WslSupport.maybeToWslArg("C:\\foo\\bar"));
        eq("maybe prompt untouched", "請檢查 C:\\foo\\bar 的內容",
                WslSupport.maybeToWslArg("請檢查 C:\\foo\\bar 的內容"));
        eq("maybe json untouched", "{\"p\":\"C:\\\\a\"}", WslSupport.maybeToWslArg("{\"p\":\"C:\\\\a\"}"));
        eq("maybe null", "", WslSupport.maybeToWslArg(null));

        // shellQuote
        eq("shellQuote simple", "'hello'", WslSupport.shellQuote("hello"));
        eq("shellQuote single quote", "'it'\"'\"'s'", WslSupport.shellQuote("it's"));
        eq("shellQuote null", "''", WslSupport.shellQuote(null));

        // stripCr
        eq("stripCr", "a\nbc", WslSupport.stripCr("a\r\nb\rc"));
        eq("stripCr null", null, WslSupport.stripCr(null));

        // looksLikeWsl
        ok("looksLikeWsl microsoft", WslSupport.looksLikeWsl("5.15.153.1-microsoft-standard-WSL2"));
        ok("looksLikeWsl wsl", WslSupport.looksLikeWsl("Linux WSL"));
        ok("!looksLikeWsl generic linux", !WslSupport.looksLikeWsl("6.8.0-generic"));
        ok("!looksLikeWsl null", !WslSupport.looksLikeWsl(null));

        // toCliPath(null)
        eq("toCliPath null", "", WslSupport.toCliPath(null, true));
        ok("toCliPath non-null non-blank", !WslSupport.toCliPath(Path.of("README.md"), false).isBlank());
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
