package minechatlm.client;

import minechatlm.client.AiMode.ServerStatus;
import minechatlm.client.AiMode.State;

public final class AiModeStatusTest {
    public static void main(String[] args) {
        ServerStatus denied = ServerStatus.parse("""
                {"serverAi":false,"serverAiReasonCode":"not_allowed","serverAiReason":"伺服器拒絕存取"}
                """);
        ServerStatus allowed = ServerStatus.parse("""
                {"serverAi":true,"serverAiReasonCode":"allowed"}
                """);
        ServerStatus disabled = ServerStatus.parse("""
                {"serverAi":false,"serverAiReasonCode":"disabled"}
                """);
        check(denied.nextState(State.PROBING, "auto") == State.UNAVAILABLE, "probe rejects denied access");
        check("伺服器拒絕存取".equals(denied.reason()), "preserves server denial message");
        check(disabled.nextState(State.PROBING, "auto") == State.LOCAL, "disabled server still falls back");
        check(ServerStatus.parse("{\"serverAi\":false}").nextState(State.PROBING, "auto") == State.LOCAL,
                "older negative STATUS still falls back");
        check(ServerStatus.parse("{}").nextState(State.PROBING, "auto") == State.SERVER,
                "older STATUS without serverAi still selects server");
        check(allowed.nextState(State.UNAVAILABLE, "auto") == State.SERVER, "grant lifts a denial");
        check(denied.nextState(State.SERVER, "auto") == State.UNAVAILABLE, "revocation denies a running server session");
        check(allowed.nextState(State.LOCAL, "auto") == State.SERVER, "late server grant replaces automatic fallback");
        check(allowed.nextState(State.LOCAL, "local") == State.LOCAL, "grant preserves forced local preference");
        check(denied.nextState(State.LOCAL, "local") == State.LOCAL, "denial preserves forced local preference");
        System.out.println("AiModeStatusTest ok");
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
