package lunchtime.ai.client;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import lunchtime.ai.net.AiC2S;
import net.minecraft.client.Minecraft;
import net.neoforged.neoforge.network.PacketDistributor;

/**
 * 2.6.0: decides per connection whether the advisor talks to the server's AI or to the
 * client-side local brain.
 *
 * Detection (auto):
 *  1. No negotiated lunchtime_ai:c2s play channel (server without the mod; NeoForge drops
 *     optional channels the other side lacks instead of disconnecting) → LOCAL at once.
 *  2. Channel present → send REFRESH and wait up to {@link #PROBE_MS} for STATUS.
 *     STATUS with serverAi=false (server disabled AI, or this player is not allowed) or an
 *     ERROR → LOCAL; any other STATUS (including pre-2.6 servers without the field) → SERVER;
 *     no answer before the deadline → LOCAL.
 * Singleplayer / LAN host: always the integrated server (same machine, cheats-off safe).
 */
public final class AiMode {
    public enum State { OFF, PROBING, SERVER, LOCAL, UNAVAILABLE }

    public static final long PROBE_MS = 5000;

    private static volatile State state = State.OFF;
    private static volatile String reason = "";
    private static volatile long probeDeadline;
    private static volatile long probeStartedMs;

    private AiMode() {}

    public static State state() { return state; }
    public static String reason() { return reason; }
    public static boolean isLocal() { return state == State.LOCAL; }

    public static String label() {
        return switch (state) {
            case LOCAL -> "本地";
            case SERVER -> "伺服器";
            case PROBING -> "偵測中…";
            case UNAVAILABLE -> "無 AI";
            default -> "未連線";
        };
    }

    /** ClientPlayerNetworkEvent.LoggingIn (main thread). */
    public static void onLogin() {
        decide("login");
    }

    /** ClientPlayerNetworkEvent.LoggingOut. */
    public static void onLogout() {
        LocalBrain.stop();
        set(State.OFF, "");
        ClientRecipes.clear();
        ClientState.resetForNewSource();
    }

    /** Settings changed the preference while connected: re-run detection. */
    public static void preferenceChanged() {
        Minecraft mc = Minecraft.getInstance();
        if (mc.getConnection() == null || mc.player == null) return;
        decide("pref");
    }

    private static void decide(String why) {
        Minecraft mc = Minecraft.getInstance();
        String pref = ClientDisplay.aiMode();
        boolean channel = ClientNet.serverHasUiChannel();
        boolean wasLocal = LocalBrain.running();
        LunchtimeAiClient.LOGGER.info("[lunchtime-ai-client] mode decide ({}) pref={} channel={} integrated={}",
                why, pref, channel, mc.hasSingleplayerServer());
        if (mc.hasSingleplayerServer()) {
            LocalBrain.stop();
            ClientState.resetForNewSource();
            String note = "單人世界／區網主機：直接用內建伺服器的 AI（就在這台電腦上）";
            if ("local".equals(pref)) note += "；「強制本地」在單人世界等同此模式";
            if (channel) { set(State.SERVER, note); sendRefresh(); }
            else set(State.UNAVAILABLE, "內建伺服器沒有 AI 頻道");
            return;
        }
        if ("server".equals(pref)) {
            LocalBrain.stop();
            ClientState.resetForNewSource();
            if (channel) { set(State.SERVER, "強制伺服器模式"); sendRefresh(); }
            else set(State.UNAVAILABLE, "強制伺服器模式，但這個伺服器沒有 Lunchtime AI（可改回「自動」使用本地）");
            return;
        }
        if ("local".equals(pref)) {
            goLocal("強制本地模式");
            return;
        }
        if (!channel) {
            goLocal("伺服器沒有 Lunchtime AI 頻道（未安裝或未協商）");
            return;
        }
        if (wasLocal) {
            LocalBrain.stop();
        }
        ClientState.resetForNewSource();
        probeStartedMs = System.currentTimeMillis();
        probeDeadline = probeStartedMs + PROBE_MS;
        set(State.PROBING, "正在詢問伺服器 AI（最多 " + (PROBE_MS / 1000) + " 秒）");
        sendRefresh();
    }

    private static void sendRefresh() {
        try {
            PacketDistributor.sendToServer(AiC2S.refresh());
        } catch (Exception e) {
            LunchtimeAiClient.LOGGER.warn("[lunchtime-ai-client] probe send failed: {}", e.toString());
            if (state == State.PROBING) goLocal("無法送出探測：" + e.getMessage());
        }
    }

    /** STATUS from the network while probing. */
    static void onProbeStatus(String json) {
        if (state != State.PROBING) return;
        boolean provided = true;
        String why = "";
        try {
            JsonObject o = JsonParser.parseString(json).getAsJsonObject();
            if (o.has("serverAi") && !o.get("serverAi").getAsBoolean()) {
                provided = false;
                why = o.has("serverAiReason") ? o.get("serverAiReason").getAsString() : "";
            }
        } catch (Exception ignored) {}
        long ms = System.currentTimeMillis() - probeStartedMs;
        if (provided) {
            set(State.SERVER, "伺服器提供 AI（" + ms + " ms 內回應）");
            sendRefresh(); // history arrived before the STATUS we were waiting for
        } else {
            goLocal("伺服器未提供 AI：" + why);
        }
    }

    /** ERROR from the network while probing (pre-2.6 servers deny with a bare ERROR). */
    static void onProbeError(String text) {
        if (state != State.PROBING) return;
        goLocal("伺服器拒絕 AI 請求：" + text);
    }

    /** Client tick: probe timeout. */
    public static void tick() {
        if (state == State.PROBING && System.currentTimeMillis() > probeDeadline) {
            goLocal("伺服器 " + (PROBE_MS / 1000) + " 秒內沒有回應 AI 探測");
        }
    }

    private static void goLocal(String why) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.hasSingleplayerServer()) return;
        boolean already = LocalBrain.running();
        if (!already) ClientState.resetForNewSource();
        LocalBrain.start();
        if (!LocalBrain.running()) {
            set(State.UNAVAILABLE, "本地 AI 無法啟動");
            return;
        }
        set(State.LOCAL, why); // brain is up, so the screen can reload settings from it right away
        LocalBrain.handle(AiC2S.refresh());
    }

    private static void set(State s, String why) {
        state = s;
        reason = why == null ? "" : why;
        LunchtimeAiClient.LOGGER.info("[lunchtime-ai-client] AI mode -> {} ({})", s, reason);
        Minecraft mc = Minecraft.getInstance();
        if (mc.screen instanceof AdvisorScreen screen) screen.onModeChanged();
    }
}
