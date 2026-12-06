package minechatlm.client;

import java.util.Objects;

public final class AdvisorFlowTest {
    public static void main(String[] args) {
        String refusal = ClientState.askRejection(true, false, false, "你沒有 AI 使用權限。");
        expect("denied question", "目前沒有可用的 AI：你沒有 AI 使用權限。", refusal);
        expect("available AI", null, ClientState.askRejection(true, true, false, ""));
        expect("empty composer", "請先輸入問題或附上圖片。", ClientState.askRejection(false, false, false, ""));
        expect("probe pending", "正在偵測伺服器 AI，請稍候再送出。",
                ClientState.askRejection(true, false, true, ""));
        expect("no AI without a specific reason", "目前沒有可用的 AI。",
                ClientState.askRejection(true, false, false, ""));

        expect("Esc discards the draft", "", ClientState.draftAfterClose("/ne", true));
        expect("F7 preserves the draft", "/ne", ClientState.draftAfterClose("/ne", false));

        System.out.println("AdvisorFlowTest ok");
    }

    private static void expect(String detail, String expected, String actual) {
        if (!Objects.equals(expected, actual)) {
            throw new AssertionError(detail + ": expected " + expected + ", got " + actual);
        }
    }
}
