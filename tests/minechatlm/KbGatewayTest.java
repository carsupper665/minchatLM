package minechatlm;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;

/**
 * 【行為保護 + 問題重現測試】T-02 / REV-03：
 * 1. 認證與路由保護：/health 200、缺/錯 Token 401、PUT 405、缺工具名 /tool/ 400。
 * 2. 問題重現：連續呼叫 KbGateway.start() 5 次並呼叫 stop()，
 *    名稱為 "mine-chat-lm-kb-http" 的存活執行緒數不應累積超過 4 條，且 stop() 後應歸零。
 *
 * <p>執行條件：KbGateway 呼叫 AiConfig / KbTools / McpSupport / MineChatLm，需 testenv 環境編譯執行。
 * REV-03 修正前，執行緒洩漏斷言預期失敗（exit 1）；修正後應全部通過並納入 scripts/run-tests.sh。
 */
public final class KbGatewayTest {
    private static int fails = 0;

    public static void main(String[] args) throws Exception {
        Path tmp = Files.createTempDirectory("mine-chat-lm-kbgw");
        AiConfig.loadAt(tmp);
        HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();

        try {
            // 連續重啟 5 次，每次驗證 /health 200（讓 FixedThreadPool 實際建立 worker threads）
            for (int i = 0; i < 5; i++) {
                KbGateway.start();
                ok("start #" + (i + 1) + " isRunning", KbGateway.isRunning());
                HttpResponse<String> h = http.send(
                        HttpRequest.newBuilder(URI.create(KbGateway.url() + "/health")).GET().build(),
                        HttpResponse.BodyHandlers.ofString());
                eq("start #" + (i + 1) + " /health status", 200, h.statusCode());
            }

            // 認證與 HTTP 方法檢查
            HttpResponse<String> noAuth = http.send(
                    HttpRequest.newBuilder(URI.create(KbGateway.url() + "/tool/search_items"))
                            .POST(HttpRequest.BodyPublishers.ofString("{}"))
                            .build(),
                    HttpResponse.BodyHandlers.ofString());
            eq("無 Token 存取 /tool/search_items -> 401", 401, noAuth.statusCode());

            HttpResponse<String> badAuth = http.send(
                    HttpRequest.newBuilder(URI.create(KbGateway.url() + "/tool/search_items"))
                            .header("Authorization", "Bearer wrong-token")
                            .POST(HttpRequest.BodyPublishers.ofString("{}"))
                            .build(),
                    HttpResponse.BodyHandlers.ofString());
            eq("錯誤 Token 存取 /tool/search_items -> 401", 401, badAuth.statusCode());

            HttpResponse<String> putMethod = http.send(
                    HttpRequest.newBuilder(URI.create(KbGateway.url() + "/tool/search_items"))
                            .header("Authorization", "Bearer " + KbGateway.token())
                            .PUT(HttpRequest.BodyPublishers.ofString("{}"))
                            .build(),
                    HttpResponse.BodyHandlers.ofString());
            eq("PUT /tool/search_items -> 405", 405, putMethod.statusCode());

            HttpResponse<String> missingName = http.send(
                    HttpRequest.newBuilder(URI.create(KbGateway.url() + "/tool/"))
                            .header("Authorization", "Bearer " + KbGateway.token())
                            .POST(HttpRequest.BodyPublishers.ofString("{}"))
                            .build(),
                    HttpResponse.BodyHandlers.ofString());
            eq("缺少工具名 POST /tool/ -> 400", 400, missingName.statusCode());

            long during = countHttpThreads();
            ok("REV-03 連續重啟 5 次後存活執行緒不超過 4 條（實際=" + during + "）", during <= 4);

            KbGateway.stop();
            ok("stop() 後 isRunning 為 false", !KbGateway.isRunning());
            // 給予 executor 短暫時間完成 shutdown
            long deadline = System.currentTimeMillis() + 1500;
            while (countHttpThreads() > 0 && System.currentTimeMillis() < deadline) {
                Thread.sleep(50);
            }
            long after = countHttpThreads();
            eq("REV-03 stop() 後 mine-chat-lm-kb-http 執行緒應歸零", 0L, after);
        } finally {
            KbGateway.stop();
        }

        if (fails > 0) {
            System.err.println("KbGatewayTest FAILED " + fails + "（預期：REV-03 修正前會失敗）");
            System.exit(1);
        }
        System.out.println("KbGatewayTest ok");
    }

    static long countHttpThreads() {
        return Thread.getAllStackTraces().keySet().stream()
                .filter(t -> t.isAlive() && "mine-chat-lm-kb-http".equals(t.getName()))
                .count();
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
