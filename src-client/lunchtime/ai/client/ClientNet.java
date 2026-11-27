package lunchtime.ai.client;

import java.util.List;
import java.nio.charset.StandardCharsets;
import lunchtime.ai.client.recipe.RecipePrompt;
import lunchtime.ai.net.AiC2S;
import lunchtime.ai.net.AiChannels;
import lunchtime.ai.net.AiS2C;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.neoforged.neoforge.network.PacketDistributor;
import net.neoforged.neoforge.network.handling.IPayloadContext;

public final class ClientNet {
    private ClientNet() {}

    public static boolean serverHasUiChannel() {
        Minecraft mc = Minecraft.getInstance();
        ClientPacketListener conn = mc.getConnection();
        if (conn == null) return false;
        return AiChannels.hasPlayChannel(conn, AiC2S.TYPE.id());
    }

    public static void refresh() {
        if (!serverHasUiChannel()) {
            ClientState.serverHasChannel = false;
            ClientState.lastError = "這個伺服器沒有 Lunchtime AI，或頻道未協商。你仍可用原版 /ai（若伺服器有裝）。";
            LunchtimeAiClient.LOGGER.warn("[lunchtime-ai-client] refresh skipped: no play channel");
            ClientState.ensureSampleIfEmpty();
            return;
        }
        ClientState.serverHasChannel = true;
        LunchtimeAiClient.LOGGER.info("[lunchtime-ai-client] sending refresh");
        PacketDistributor.sendToServer(AiC2S.refresh());
    }

    public static void sendAsk(String text, List<ClientState.Attachment> images) {
        if (!serverHasUiChannel()) {
            ClientState.lastError = "沒有與伺服器的 AI 頻道，無法從視窗送出。";
            return;
        }
        int req = ClientState.nextRequestId++;
        int count = images == null ? 0 : images.size();
        if (images != null) {
            for (int slot = 0; slot < images.size(); slot++) {
                ClientState.Attachment att = images.get(slot);
                byte[] data = att.data;
                int total = Math.max(1, (data.length + AiC2S.MAX_CHUNK - 1) / AiC2S.MAX_CHUNK);
                for (int i = 0; i < total; i++) {
                    int from = i * AiC2S.MAX_CHUNK;
                    int to = Math.min(data.length, from + AiC2S.MAX_CHUNK);
                    byte[] part = new byte[to - from];
                    System.arraycopy(data, from, part, 0, part.length);
                    PacketDistributor.sendToServer(AiC2S.chunk(req, slot, i, total, att.mime, part));
                }
                LunchtimeAiClient.LOGGER.info("[lunchtime-ai-client] sent image slot={} name={} bytes={} chunks={}",
                        slot, att.name, data.length, total);
            }
        }
        byte[] recipeCtx = recipeContextBytes(text);
        PacketDistributor.sendToServer(new AiC2S(AiC2S.ASK, req, text == null ? "" : text, count, 0, 0, "", recipeCtx));
        ClientState.awaiting = true;
        ClientState.add("user", text + (count > 0 ? "\n（附上 " + count + " 張圖片）" : ""));
    }

    public static void requestConfig() {
        if (!serverHasUiChannel()) {
            ClientState.lastError = "這個伺服器沒有 Lunchtime AI，無法讀取設定。";
            return;
        }
        PacketDistributor.sendToServer(AiC2S.configGet());
    }

    /** Ask the server to re-read config.json from disk, then push a snapshot. */
    public static void requestConfigReload() {
        if (!serverHasUiChannel()) {
            ClientState.lastError = "這個伺服器沒有 Lunchtime AI，無法讀取設定。";
            return;
        }
        PacketDistributor.sendToServer(AiC2S.configReload());
    }

    public static void saveConfig(String json) {
        if (!serverHasUiChannel()) {
            ClientState.lastError = "沒有與伺服器的 AI 頻道，無法儲存設定。";
            return;
        }
        PacketDistributor.sendToServer(AiC2S.configSet(json));
    }

    public static void testConfig() {
        if (!serverHasUiChannel()) {
            ClientState.lastError = "沒有與伺服器的 AI 頻道，無法測試連線。";
            return;
        }
        ClientState.configTestPending = true;
        PacketDistributor.sendToServer(AiC2S.configTest());
    }

    public static void requestModels(String json) {
        if (!serverHasUiChannel()) return;
        PacketDistributor.sendToServer(AiC2S.models(json));
    }

    public static void clearSession() {
        if (!serverHasUiChannel()) {
            ClientState.lastError = "沒有與伺服器的 AI 頻道，無法清空對話。";
            return;
        }
        PacketDistributor.sendToServer(AiC2S.clear());
    }

    public static void undoClear() {
        if (!serverHasUiChannel()) {
            ClientState.lastError = "沒有與伺服器的 AI 頻道，無法復原對話。";
            return;
        }
        PacketDistributor.sendToServer(AiC2S.undo());
    }

    public static void onS2C(AiS2C payload, IPayloadContext ctx) {
        ctx.enqueueWork(() -> {
            ClientState.serverHasChannel = true;
            switch (payload.kind) {
                case AiS2C.STATUS -> ClientState.statusJson = payload.text;
                case AiS2C.HISTORY -> ClientState.applyHistory(payload.text);
                case AiS2C.REPLY -> ClientState.finishReply(payload.requestId, payload.text);
                case AiS2C.PROGRESS -> ClientState.applyProgress(payload.requestId, payload.text);
                case AiS2C.MODELS -> {
                    ClientState.modelsJson = payload.text;
                    ClientState.modelsSeq++;
                }
                case AiS2C.ERROR -> {
                    boolean waiting = ClientState.awaiting;
                    ClientState.awaiting = false;
                    ClientState.lastError = payload.text;
                    if (waiting) ClientState.add("assistant", "**錯誤：** " + payload.text);
                }
                case AiS2C.INFO -> {
                    ClientState.add("system", payload.text);
                    ClientState.noteSessionInfo(payload.text);
                }
                case AiS2C.CONFIG -> {
                    ClientState.configJson = payload.text;
                    ClientState.configSeq++;
                }
                case AiS2C.CONFIG_TEST -> {
                    ClientState.configTestJson = payload.text;
                    ClientState.configTestPending = false;
                    ClientState.configTestSeq++;
                }
                default -> {}
            }
            if (Minecraft.getInstance().screen instanceof AdvisorScreen screen) {
                screen.onData();
            }
        });
    }

    /** Live EMI/recipe-manager dump for how-to questions, or empty. */
    private static byte[] recipeContextBytes(String question) {
        try {
            if (!ItemQuery.isHowTo(question)) return new byte[0];
            var stack = ItemQuery.resolve(question, null);
            if (stack == null || stack.isEmpty()) return new byte[0];
            String text = RecipePrompt.describe(stack);
            if (text == null || text.isBlank()) return new byte[0];
            byte[] raw = text.getBytes(StandardCharsets.UTF_8);
            if (raw.length > AiC2S.MAX_CHUNK) {
                String cut = text.substring(0, Math.min(text.length(), 4000)) + "\n…\n";
                raw = cut.getBytes(StandardCharsets.UTF_8);
            }
            return raw;
        } catch (Throwable t) {
            LunchtimeAiClient.LOGGER.warn("[lunchtime-ai-client] recipe context failed: {}", t.toString());
            return new byte[0];
        }
    }
}
