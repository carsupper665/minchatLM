package lunchtime.ai;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import lunchtime.ai.net.AiC2S;
import lunchtime.ai.net.AiS2C;

/**
 * One C2S request → brain. Used by the server network handler (ServerPeer) and by the
 * client local brain (LocalPeer), so both paths run the exact same ask/clear/undo/config code.
 * Must be called on the peer's main thread.
 */
public final class AiDispatch {
    private AiDispatch() {}

    /** Reason this server will not answer this peer, or "" when it will. Local peers always get "". */
    public static String notProvidedReason(AiPeer peer) {
        if (peer.local()) return "";
        if (!AiConfig.get().serverAiEnabled) return "伺服器已停用 Lunchtime AI（serverAiEnabled=false）";
        if (!peer.allowed()) return peer.denyMessage();
        return "";
    }

    public static void handle(AiPeer peer, AiC2S p) throws Exception {
        ImageInbox.evictOld();
        if (p.kind == AiC2S.REFRESH) {
            LunchtimeAi.LOGGER.info("[lunchtime-ai] refresh from {} ({})", peer.name(), peer.local() ? "local" : "server");
            String why = notProvidedReason(peer);
            if (!why.isEmpty()) {
                // 2.6.0+ clients switch to their local brain on serverAi=false; older clients show the error.
                peer.send(AiS2C.status(StatusJson.notProvided(why)));
                peer.send(AiS2C.error(0, why));
                return;
            }
            AskService.pushStatusAndHistory(peer);
            return;
        }
        if (p.kind == AiC2S.CONFIG_GET) {
            if ("reload".equals(p.text)) {
                AiConfig.reloadFromDisk();
                peer.send(AiS2C.info(0, "已從 config.json 重新載入設定。"));
            }
            peer.send(AiS2C.config(ConfigService.snapshotJson(peer)));
            return;
        }
        if (p.kind == AiC2S.CONFIG_SET) {
            String result = ConfigService.apply(peer, p.text);
            if ("ok".equals(result)) {
                peer.send(AiS2C.info(0, "設定已儲存並立即生效。"));
            } else {
                peer.send(AiS2C.error(0, result));
            }
            peer.send(AiS2C.config(ConfigService.snapshotJson(peer)));
            if (notProvidedReason(peer).isEmpty()) AskService.pushStatusAndHistory(peer);
            return;
        }
        if (p.kind == AiC2S.CONFIG_TEST) {
            ConfigService.testAsync(peer);
            return;
        }
        if (p.kind == AiC2S.MODELS) {
            ModelCatalog.fetchAsync(peer, p.text);
            return;
        }
        String why = notProvidedReason(peer);
        if (!why.isEmpty()) {
            peer.send(AiS2C.error(p.requestId, why));
            return;
        }
        if (p.kind == AiC2S.CLEAR) {
            AskService.clearConversation(peer);
            return;
        }
        if (p.kind == AiC2S.UNDO) {
            AskService.undoClear(peer);
            return;
        }
        if (p.kind == AiC2S.COMPACT) {
            AskService.compactConversation(peer);
            return;
        }
        if (p.kind == AiC2S.IMAGE_CHUNK) {
            ImageInbox.Assembly a;
            try {
                a = ImageInbox.put(peer.uuid(), p.requestId, p.imageSlot,
                        p.chunkIndex, p.chunkTotal, p.mime, p.data);
            } catch (IllegalArgumentException e) {
                // 2.6.3 review D: tell the player which request failed instead of throwing.
                ImageInbox.clear(peer.uuid(), p.requestId);
                String msg = "too many images in flight".equals(e.getMessage()) ? "同時上傳的圖片太多，請等前一則送完再試。"
                        : "chunk too large".equals(e.getMessage()) ? "圖片分段太大（版本不符？）。" : "圖片上傳失敗：" + e.getMessage();
                peer.send(AiS2C.error(p.requestId, msg));
                return;
            }
            if (a.complete()) {
                LunchtimeAi.LOGGER.info("[lunchtime-ai] image complete player={} req={} slot={}",
                        peer.name(), p.requestId, p.imageSlot);
            }
            return;
        }
        if (p.kind == AiC2S.ASK) {
            int imageCount = Math.max(0, p.chunkIndex); // ask() stores imageCount in chunkIndex
            // 2.6.3: this runs on the Render thread (local mode) or the server thread. Only collect
            // the received bytes here; decoding/scaling/JPEG/file writes happen on the AI worker.
            List<AskService.RawImage> raws = new ArrayList<>();
            UUID id = peer.uuid();
            Path dir = AiConfig.get().workDir().resolve("uploads").resolve(id.toString());
            for (int slot = 0; slot < imageCount; slot++) {
                ImageInbox.Assembly a = ImageInbox.get(id, p.requestId, slot);
                if (a == null || !a.complete()) {
                    peer.send(AiS2C.error(p.requestId, "圖片尚未傳完（第 " + (slot + 1) + " 張）。"));
                    ImageInbox.clear(id, p.requestId);
                    return;
                }
                raws.add(new AskService.RawImage(a.concat(), a.mime,
                        dir.resolve("r" + p.requestId + "-i" + slot + "-" + System.currentTimeMillis())));
            }
            ImageInbox.clear(id, p.requestId);
            String recipeCtx = "";
            if (p.data != null && p.data.length > 0) {
                recipeCtx = new String(p.data, StandardCharsets.UTF_8);
            }
            AskService.ask(peer, p.text, List.of(), raws, p.requestId, false, recipeCtx);
        }
    }
}
