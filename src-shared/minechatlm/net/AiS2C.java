package minechatlm.net;

import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import minechatlm.ToolPolicy;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;

/** Server-to-client optional payload. Not sent unless the client negotiated the channel. */
public final class AiS2C implements CustomPacketPayload {
    public static final Type<AiS2C> TYPE = new Type<>(ResourceLocation.fromNamespaceAndPath("mine_chat_lm", "s2c"));
    public static final StreamCodec<RegistryFriendlyByteBuf, AiS2C> CODEC =
            CustomPacketPayload.codec(AiS2C::write, AiS2C::read);

    public static final byte STATUS = 1;
    public static final byte HISTORY = 2;
    public static final byte REPLY = 3;
    public static final byte ERROR = 4;
    public static final byte INFO = 5;
    public static final byte CONFIG = 6;
    public static final byte CONFIG_TEST = 7;
    public static final byte MODELS = 8;
    public static final byte PROGRESS = 9;

    public static final int MAX_TEXT = 30000;

    public final byte kind;
    public final int requestId;
    public final String text;

    public AiS2C(byte kind, int requestId, String text) {
        this.kind = kind;
        this.requestId = requestId;
        this.text = text == null ? "" : text;
    }

    public static AiS2C status(String json) {
        try {
            if (json != null && JsonParser.parseString(json) instanceof JsonObject status && status.has("tokensUsed")) {
                var blocked = ToolPolicy.blocked();
                status.addProperty("toolBlockedCount", blocked.count());
                status.addProperty("toolBlockedLatest", blocked.latest());
                json = status.toString();
            }
        } catch (JsonParseException ignored) {}
        return new AiS2C(STATUS, 0, json);
    }
    public static AiS2C history(String json) { return new AiS2C(HISTORY, 0, json); }
    public static AiS2C reply(int requestId, String markdown) { return new AiS2C(REPLY, requestId, markdown); }
    public static AiS2C error(int requestId, String msg) { return new AiS2C(ERROR, requestId, msg); }
    public static AiS2C info(int requestId, String msg) { return new AiS2C(INFO, requestId, msg); }
    public static AiS2C config(String json) { return new AiS2C(CONFIG, 0, json); }
    public static AiS2C configTest(String json) { return new AiS2C(CONFIG_TEST, 0, json); }
    public static AiS2C models(String json) { return new AiS2C(MODELS, 0, json); }
    public static AiS2C progress(int requestId, String json) { return new AiS2C(PROGRESS, requestId, json); }

    public void write(RegistryFriendlyByteBuf buf) {
        buf.writeByte(kind);
        buf.writeVarInt(requestId);
        buf.writeUtf(text, MAX_TEXT);
    }

    public static AiS2C read(RegistryFriendlyByteBuf buf) {
        return new AiS2C(buf.readByte(), buf.readVarInt(), buf.readUtf(MAX_TEXT));
    }

    @Override
    public Type<AiS2C> type() {
        return TYPE;
    }
}
