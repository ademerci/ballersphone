package blockphone.mod;

import blockphone.common.Proto;
import com.google.gson.JsonObject;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.Identifier;

import java.nio.charset.StandardCharsets;

/** Eigener Kanal in der normalen Minecraft-Verbindung. */
public final class Net {
    public record Frame(byte[] data) implements CustomPacketPayload {
        public static final Type<Frame> TYPE =
                new Type<>(Identifier.fromNamespaceAndPath(Proto.NAMESPACE, Proto.PATH));
        public static final StreamCodec<FriendlyByteBuf, Frame> CODEC =
                CustomPacketPayload.codec((f, buf) -> buf.writeBytes(f.data), buf -> {
                    byte[] data = new byte[buf.readableBytes()];
                    buf.readBytes(data);
                    return new Frame(data);
                });

        @Override
        public Type<Frame> type() {
            return TYPE;
        }
    }

    private Net() {}

    static void init() {
        PayloadTypeRegistry.serverboundPlay().register(Frame.TYPE, Frame.CODEC);
        PayloadTypeRegistry.clientboundPlay().register(Frame.TYPE, Frame.CODEC);
        ClientPlayNetworking.registerGlobalReceiver(Frame.TYPE, (f, ctx) -> Phone.receive(f.data));
    }

    static boolean available() {
        return ClientPlayNetworking.canSend(Frame.TYPE);
    }

    static void send(byte type, byte[] body) {
        if (available()) ClientPlayNetworking.send(new Frame(Proto.frame(type, body)));
    }

    /** send("msg", "to", id, "text", text) */
    static void send(String op, Object... pairs) {
        JsonObject o = new JsonObject();
        o.addProperty("op", op);
        for (int i = 0; i < pairs.length; i += 2) {
            if (pairs[i + 1] instanceof Boolean b) o.addProperty((String) pairs[i], b);
            else o.addProperty((String) pairs[i], (String) pairs[i + 1]);
        }
        send(Proto.JSON, o.toString().getBytes(StandardCharsets.UTF_8));
    }
}
