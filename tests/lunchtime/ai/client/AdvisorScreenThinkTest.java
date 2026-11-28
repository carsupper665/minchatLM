package lunchtime.ai.client;

import java.lang.reflect.Method;

/**
 * T-07 / REV-07：AdvisorScreen 思考區塊預覽邏輯（lastThinkLine、thinkBody）的行為保護測試。
 * 透過反射呼叫 private static 方法，確保切分 AdvisorScreen 時收合預覽行為不變。
 *
 * <p>執行條件：AdvisorScreen 繼承 net.minecraft.client.gui.screens.Screen，需在具備 testenv 的環境下編譯執行。
 */
public final class AdvisorScreenThinkTest {
    private static int fails = 0;

    public static void main(String[] args) throws Exception {
        Method lastThinkLine = AdvisorScreen.class.getDeclaredMethod("lastThinkLine", String.class);
        lastThinkLine.setAccessible(true);
        Method thinkBody = AdvisorScreen.class.getDeclaredMethod("thinkBody", ClientState.Msg.class);
        thinkBody.setAccessible(true);

        // lastThinkLine：取最後一行非空白文字，處理 \n 與 \r\n 與尾端空白
        eq("lastThinkLine null", "", lastThinkLine.invoke(null, new Object[] {null}));
        eq("lastThinkLine blank", "", lastThinkLine.invoke(null, "   \n  "));
        eq("lastThinkLine single", "查詢配方", lastThinkLine.invoke(null, "  查詢配方  "));
        eq("lastThinkLine multi LF", "確認材料", lastThinkLine.invoke(null, "第一步\n第二步\n確認材料\n\n"));
        eq("lastThinkLine multi CRLF", "完成判斷", lastThinkLine.invoke(null, "一行\r\n完成判斷\r\n"));

        // thinkBody：thinking 非空時優先回傳 trimmed thinking；thinking 為空且 streaming==true 時回退 stage
        ClientState.Msg m1 = new ClientState.Msg("assistant", "");
        m1.thinking = "  先查知識庫  ";
        m1.streaming = true;
        m1.stage = "思考中";
        eq("thinkBody 有 thinking 時優先回傳", "先查知識庫", thinkBody.invoke(null, m1));

        ClientState.Msg m2 = new ClientState.Msg("assistant", "");
        m2.thinking = "   ";
        m2.streaming = true;
        m2.stage = "呼叫工具";
        eq("thinkBody 無 thinking 且 streaming=true 回退 stage", "呼叫工具", thinkBody.invoke(null, m2));

        ClientState.Msg m3 = new ClientState.Msg("assistant", "");
        m3.thinking = "";
        m3.streaming = false;
        m3.stage = "完成";
        eq("thinkBody 無 thinking 且 streaming=false 回傳空字串", "", thinkBody.invoke(null, m3));

        if (fails > 0) {
            System.err.println("AdvisorScreenThinkTest FAILED " + fails);
            System.exit(1);
        }
        System.out.println("AdvisorScreenThinkTest ok");
    }

    private static void eq(String name, Object expected, Object actual) {
        boolean ok = expected == null ? actual == null : expected.equals(actual);
        System.out.println((ok ? "ok   " : "FAIL ") + name + (ok ? "" : " expected=" + expected + " actual=" + actual));
        if (!ok) fails++;
    }
}
