package minechatlm.client;

import java.util.List;
import java.nio.charset.StandardCharsets;
import minechatlm.client.recipe.RecipePrompt;
import minechatlm.client.recipe.UnifiedRecipeBook;
import net.minecraft.world.item.ItemStack;
import minechatlm.net.AiC2S;
import minechatlm.net.AiChannels;
import minechatlm.net.AiS2C;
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

    /** true when asks can go somewhere: the local brain, or a server channel in SERVER/PROBING mode. */
    public static boolean available() {
        if (AiMode.isLocal()) return LocalBrain.running();
        AiMode.State st = AiMode.state();
        if (st == AiMode.State.UNAVAILABLE) return false;
        return serverHasUiChannel();
    }

    private static String unavailableText() {
        String r = AiMode.reason();
        return r == null || r.isBlank() ? "目前沒有可用的 AI（伺服器沒有 Mine Chat LM，本地模式也未啟動）。" : "目前沒有可用的 AI：" + r;
    }

    /** Route one request to the local brain or the server. */
    private static boolean dispatch(AiC2S p) {
        if (AiMode.isLocal()) {
            LocalBrain.handle(p);
            return true;
        }
        if (AiMode.state() != AiMode.State.UNAVAILABLE && serverHasUiChannel()) {
            PacketDistributor.sendToServer(p);
            return true;
        }
        ClientState.lastError = unavailableText();
        return false;
    }

    public static void refresh() {
        if (AiMode.state() == AiMode.State.OFF && Minecraft.getInstance().getConnection() != null) {
            AiMode.onLogin(); // first open before the login hook ran (should not happen)
            return;
        }
        if (AiMode.state() == AiMode.State.PROBING) return; // probe already asked for STATUS
        ClientState.serverHasChannel = serverHasUiChannel();
        MineChatLmClient.LOGGER.info("[mine-chat-lm-client] refresh via {}", AiMode.state());
        dispatch(AiC2S.refresh());
    }

    public static void sendAsk(String text, List<ClientState.Attachment> images) {
        boolean howTo = ItemQuery.isHowTo(text);
        ItemStack resolved = howTo && available() ? ItemQuery.resolve(text, null) : ItemStack.EMPTY;
        sendAsk(text, images, howTo, resolved, null);
    }

    public static int sendAsk(String text, List<ClientState.Attachment> images,
                              boolean howTo, ItemStack resolvedItem, UnifiedRecipeBook existingBook) {
        if (!available()) {
            ClientState.lastError = AiMode.state() == AiMode.State.PROBING
                    ? "正在偵測伺服器 AI，請稍候再送出。" : unavailableText();
            return 0;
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
                    if (!dispatch(AiC2S.chunk(req, slot, i, total, att.mime, part))) return 0;
                }
                MineChatLmClient.LOGGER.info("[mine-chat-lm-client] sent image slot={} name={} bytes={} chunks={}",
                        slot, att.name, data.length, total);
            }
        }
        byte[] recipeCtx = recipeContextBytes(howTo, resolvedItem, existingBook);
        ClientState.awaiting = true;
        ClientState.add("user", text + (count > 0 ? "\n（附上 " + count + " 張圖片）" : ""));
        if (!dispatch(new AiC2S(AiC2S.ASK, req, text == null ? "" : text, count, 0, 0, "", recipeCtx))) {
            ClientState.failReply(req, ClientState.lastError);
            return 0;
        }
        return req;
    }

    public static void requestConfig() {
        if (AiMode.state() == AiMode.State.PROBING) return;
        dispatch(AiC2S.configGet());
    }

    /** Ask the brain to re-read config.json from disk, then push a snapshot. */
    public static void requestConfigReload() {
        dispatch(AiC2S.configReload());
    }

    public static void saveConfig(String json) {
        dispatch(AiC2S.configSet(json));
    }

    public static void testConfig() {
        ClientState.configTestPending = true;
        if (!dispatch(AiC2S.configTest())) ClientState.configTestPending = false;
    }

    public static void requestModels(String json) {
        if (!available()) return;
        dispatch(AiC2S.models(json));
    }

    public static void clearSession() {
        dispatch(AiC2S.clear());
    }

    public static void undoClear() {
        dispatch(AiC2S.undo());
    }

    public static void compactSession() {
        dispatch(AiC2S.compact());
    }

    /** Payload from the server network channel. */
    public static void onS2C(AiS2C payload, IPayloadContext ctx) {
        ctx.enqueueWork(() -> {
            ClientState.serverHasChannel = true;
            // STATUS may be a probe answer or a pushed whitelist change (fix-09); singleplayer/LAN
            // host always stays on the integrated server, so it never re-decides from STATUS.
            if (payload.kind == AiS2C.STATUS && !Minecraft.getInstance().hasSingleplayerServer()) {
                AiMode.onProbeStatus(payload.text);
            } else if (payload.kind == AiS2C.ERROR && AiMode.state() == AiMode.State.PROBING) {
                AiMode.onProbeError(payload.text);
            }
            // In local mode (or before a decision) the server is not our AI source.
            if (AiMode.state() != AiMode.State.SERVER) return;
            apply(payload);
        });
    }

    /** Apply one payload to the UI state (server channel or local brain). Main thread. */
    public static void apply(AiS2C payload) {
        {
            switch (payload.kind) {
                case AiS2C.STATUS -> ClientState.statusJson = payload.text;
                case AiS2C.HISTORY -> ClientState.applyHistory(payload.text);
                case AiS2C.REPLY -> ClientState.finishReply(payload.requestId, payload.text);
                case AiS2C.PROGRESS -> ClientState.applyProgress(payload.requestId, payload.text);
                case AiS2C.MODELS -> {
                    ClientState.modelsJson = payload.text;
                    ClientState.modelsSeq++;
                }
                case AiS2C.ERROR -> ClientState.failReply(payload.requestId, payload.text);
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
                // 2.6.3: streaming deltas no longer trigger a full relayout per packet;
                // render() relayouts once per frame when the content hash changes.
                if (payload.kind == AiS2C.PROGRESS) screen.onStreamData();
                else screen.onData();
            }
        }
    }

    /** Live EMI/recipe-manager dump for how-to questions, or empty. */
    private static byte[] recipeContextBytes(boolean howTo, ItemStack stack, UnifiedRecipeBook existingBook) {
        try {
            if (!howTo || stack == null || stack.isEmpty()) return new byte[0];
            String text = RecipePrompt.describe(stack, existingBook);
            if (text == null || text.isBlank()) return new byte[0];
            byte[] raw = text.getBytes(StandardCharsets.UTF_8);
            if (raw.length > AiC2S.MAX_CHUNK) {
                String cut = text.substring(0, Math.min(text.length(), 4000)) + "\n…\n";
                raw = cut.getBytes(StandardCharsets.UTF_8);
            }
            return raw;
        } catch (Throwable t) {
            MineChatLmClient.LOGGER.warn("[mine-chat-lm-client] recipe context failed: {}", t.toString());
            return new byte[0];
        }
    }
}
