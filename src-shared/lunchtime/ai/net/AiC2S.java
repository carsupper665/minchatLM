package lunchtime.ai.net;

import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;

/** Client-to-server optional payload. Vanilla clients never send this. */
public final class AiC2S implements CustomPacketPayload {
    public static final Type<AiC2S> TYPE = new Type<>(ResourceLocation.fromNamespaceAndPath("lunchtime_ai", "c2s"));
    public static final StreamCodec<RegistryFriendlyByteBuf, AiC2S> CODEC =
            CustomPacketPayload.codec(AiC2S::write, AiC2S::read);

    public static final byte REFRESH = 1;
    public static final byte ASK = 2;
    public static final byte IMAGE_CHUNK = 3;
    public static final byte CONFIG_GET = 4;
    public static final byte CONFIG_SET = 5;
    public static final byte CONFIG_TEST = 6;
    public static final byte MODELS = 7;
    public static final byte CLEAR = 8;
    public static final byte UNDO = 9;
    public static final byte COMPACT = 10;

    public static final int MAX_TEXT = 8000;
    public static final int MAX_CHUNK = ImageFit.MAX_CHUNK;

    public final byte kind;
    public final int requestId;
    public final String text;
    public final int chunkIndex;
    public final int chunkTotal;
    public final int imageSlot;
    public final String mime;
    public final byte[] data;

    public AiC2S(byte kind, int requestId, String text, int chunkIndex, int chunkTotal, int imageSlot, String mime, byte[] data) {
        this.kind = kind;
        this.requestId = requestId;
        this.text = text == null ? "" : text;
        this.chunkIndex = chunkIndex;
        this.chunkTotal = chunkTotal;
        this.imageSlot = imageSlot;
        this.mime = mime == null ? "" : mime;
        this.data = data == null ? new byte[0] : data;
    }

    public static AiC2S refresh() {
        return new AiC2S(REFRESH, 0, "", 0, 0, 0, "", new byte[0]);
    }

    public static AiC2S ask(int requestId, String text, int imageCount) {
        return new AiC2S(ASK, requestId, text == null ? "" : text, imageCount, 0, 0, "", new byte[0]);
    }

    public static AiC2S chunk(int requestId, int imageSlot, int index, int total, String mime, byte[] data) {
        return new AiC2S(IMAGE_CHUNK, requestId, "", index, total, imageSlot, mime, data);
    }

    public static AiC2S configGet() {
        return new AiC2S(CONFIG_GET, 0, "", 0, 0, 0, "", new byte[0]);
    }

    /** CONFIG_GET with text "reload": server re-reads config.json from disk first. */
    public static AiC2S configReload() {
        return new AiC2S(CONFIG_GET, 0, "reload", 0, 0, 0, "", new byte[0]);
    }

    public static AiC2S configSet(String json) {
        return new AiC2S(CONFIG_SET, 0, json == null ? "" : json, 0, 0, 0, "", new byte[0]);
    }

    public static AiC2S configTest() {
        return new AiC2S(CONFIG_TEST, 0, "", 0, 0, 0, "", new byte[0]);
    }

    /** text is a JSON overlay (backend, cliPath, …) so the unsaved form can be queried. */
    public static AiC2S models(String json) {
        return new AiC2S(MODELS, 0, json == null ? "" : json, 0, 0, 0, "", new byte[0]);
    }

    public static AiC2S clear() {
        return new AiC2S(CLEAR, 0, "", 0, 0, 0, "", new byte[0]);
    }

    public static AiC2S undo() {
        return new AiC2S(UNDO, 0, "", 0, 0, 0, "", new byte[0]);
    }

    public static AiC2S compact() {
        return new AiC2S(COMPACT, 0, "", 0, 0, 0, "", new byte[0]);
    }

    public void write(RegistryFriendlyByteBuf buf) {
        buf.writeByte(kind);
        buf.writeVarInt(requestId);
        buf.writeUtf(text, MAX_TEXT);
        buf.writeVarInt(chunkIndex);
        buf.writeVarInt(chunkTotal);
        buf.writeVarInt(imageSlot);
        buf.writeUtf(mime, 80);
        buf.writeByteArray(data);
    }

    public static AiC2S read(RegistryFriendlyByteBuf buf) {
        return new AiC2S(
                buf.readByte(),
                buf.readVarInt(),
                buf.readUtf(MAX_TEXT),
                buf.readVarInt(),
                buf.readVarInt(),
                buf.readVarInt(),
                buf.readUtf(80),
                buf.readByteArray(MAX_CHUNK));
    }

    @Override
    public Type<AiC2S> type() {
        return TYPE;
    }
}
