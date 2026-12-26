package com.huhutalk.network;

import com.huhutalk.HuhuTalk;
import com.huhutalk.core.event.PhonePoseRelay;
import io.netty.handler.codec.DecoderException;
import java.util.UUID;
import java.util.function.Consumer;
import net.minecraft.network.Connection;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraftforge.network.NetworkDirection;
import net.minecraftforge.network.NetworkHooks;
import net.minecraftforge.network.NetworkRegistry;
import net.minecraftforge.network.PacketDistributor;
import net.minecraftforge.network.simple.SimpleChannel;

public final class PhonePosePayloads {
    private static final String VERSION = "1";
    private static final ResourceLocation ID = new ResourceLocation(HuhuTalk.MOD_ID, "phone_pose");
    private static SimpleChannel channel;
    private static Consumer<Update> clientReceiver;

    private PhonePosePayloads() {}

    static boolean accepts(String version) {
        return matches(version) || NetworkRegistry.ABSENT.version().equals(version)
                || NetworkRegistry.ACCEPTVANILLA.equals(version);
    }

    static boolean matches(String version) {
        return VERSION.equals(version);
    }

    public static boolean supports(Connection connection) {
        if (!connection.isConnected()) return false;
        // An integrated server shares the channel registration in this JVM.
        if (connection.isMemoryConnection()) return true;
        var data = NetworkHooks.getConnectionData(connection);
        return data != null && matches(data.getChannels().get(ID));
    }

    public static void register() {
        channel = NetworkRegistry.newSimpleChannel(
                ID, () -> VERSION, PhonePosePayloads::accepts, PhonePosePayloads::accepts);
        channel.messageBuilder(Request.class, 0, NetworkDirection.PLAY_TO_SERVER)
                .encoder(Request::encode).decoder(Request::decode)
                .consumerMainThread((packet, context) -> {
                    var sender = context.get().getSender();
                    if (sender != null) PhonePoseRelay.receive(sender, packet.code());
                }).add();
        channel.messageBuilder(Update.class, 1, NetworkDirection.PLAY_TO_CLIENT)
                .encoder(Update::encode).decoder(Update::decode)
                .consumerMainThread((packet, context) -> {
                    if (clientReceiver != null && supports(context.get().getNetworkManager())) {
                        clientReceiver.accept(packet);
                    }
                }).add();
    }

    public static void registerClient(Consumer<Update> receiver) {
        clientReceiver = receiver;
    }

    public static void send(Connection connection, int code) {
        if (supports(connection)) channel.sendTo(new Request(code), connection, NetworkDirection.PLAY_TO_SERVER);
    }

    public static void send(ServerPlayer recipient, UUID player, int code) {
        if (supports(recipient.connection.connection)) {
            channel.send(PacketDistributor.PLAYER.with(() -> recipient), new Update(player, code));
        }
    }

    public static boolean valid(int code) {
        return code >= 0 && code <= 4;
    }

    public static boolean expired(long now, long last, long lifetime) {
        return now < last || now - last >= lifetime;
    }

    private static int decodeCode(FriendlyByteBuf buffer) {
        if (buffer.readableBytes() != 1) throw new DecoderException("Invalid phone pose length");
        int code = buffer.readUnsignedByte();
        if (!valid(code)) throw new DecoderException("Invalid phone pose code: " + code);
        return code;
    }

    public record Pending(int code, long lastApplied) {
        public Pending latest(int code) {
            return new Pending(code, lastApplied);
        }

        public boolean due(long now) {
            return expired(now, lastApplied, 2);
        }
    }

    record Request(int code) {
        void encode(FriendlyByteBuf buffer) {
            buffer.writeByte(code);
        }

        static Request decode(FriendlyByteBuf buffer) {
            return new Request(decodeCode(buffer));
        }
    }

    public record Update(UUID player, int code) {
        void encode(FriendlyByteBuf buffer) {
            buffer.writeUUID(player);
            buffer.writeByte(code);
        }

        static Update decode(FriendlyByteBuf buffer) {
            if (buffer.readableBytes() != 17) throw new DecoderException("Invalid phone pose update length");
            return new Update(buffer.readUUID(), decodeCode(buffer));
        }
    }
}
