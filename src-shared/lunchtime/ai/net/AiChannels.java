package lunchtime.ai.net;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import net.minecraft.network.Connection;
import net.minecraft.network.ConnectionProtocol;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.neoforge.network.PacketDistributor;
import net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent;
import net.neoforged.neoforge.network.handling.IPayloadHandler;
import net.neoforged.neoforge.network.registration.NetworkRegistry;
import net.neoforged.neoforge.network.registration.PayloadRegistrar;

public final class AiChannels {
    public static final String VERSION = "2.1";

    private AiChannels() {}

    public static void register(RegisterPayloadHandlersEvent event,
                                IPayloadHandler<AiC2S> c2s,
                                IPayloadHandler<AiS2C> s2c) {
        PayloadRegistrar registrar = event.registrar(VERSION).optional();
        registrar.playToServer(AiC2S.TYPE, AiC2S.CODEC, c2s);
        registrar.playToClient(AiS2C.TYPE, AiS2C.CODEC, s2c);
    }

    public static boolean hasPlayChannel(Object packetListener, ResourceLocation id) {
        if (packetListener == null || id == null) return false;
        try {
            Method m = packetListener.getClass().getMethod("hasChannel", ResourceLocation.class);
            Object r = m.invoke(packetListener, id);
            return Boolean.TRUE.equals(r);
        } catch (Exception ignored) {}
        try {
            Connection conn = connectionOf(packetListener);
            if (conn == null) return false;
            return NetworkRegistry.hasChannel(conn, ConnectionProtocol.PLAY, id);
        } catch (Exception e) {
            return false;
        }
    }

    public static Connection connectionOf(Object packetListener) {
        if (packetListener == null) return null;
        try {
            Method m = packetListener.getClass().getMethod("getConnection");
            Object c = m.invoke(packetListener);
            if (c instanceof Connection conn) return conn;
        } catch (Exception ignored) {}
        Class<?> c = packetListener.getClass();
        while (c != null && c != Object.class) {
            try {
                Field f = c.getDeclaredField("connection");
                f.setAccessible(true);
                Object v = f.get(packetListener);
                if (v instanceof Connection conn) return conn;
            } catch (Exception ignored) {}
            c = c.getSuperclass();
        }
        return null;
    }

    public static boolean clientHasUi(ServerPlayer player) {
        try {
            return hasPlayChannel(player.connection, AiS2C.TYPE.id());
        } catch (Exception e) {
            return false;
        }
    }

    public static void send(ServerPlayer player, AiS2C payload) {
        if (player == null || payload == null) return;
        if (!clientHasUi(player)) return;
        try {
            PacketDistributor.sendToPlayer(player, payload);
        } catch (Exception e) {
            // Must never kick a vanilla client; skip if the channel isn't actually sendable.
        }
    }
}
