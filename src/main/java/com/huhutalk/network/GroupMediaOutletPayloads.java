package com.huhutalk.network;

import com.huhutalk.network.GroupChatPayloads.Status;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;

import java.util.UUID;

public final class GroupMediaOutletPayloads {
    private GroupMediaOutletPayloads() {}

    public enum Kind { PRIVATE, VIDEO, SPACE }

    public record Policy(boolean enabled, int intervalSeconds) {
        public boolean valid() {
            return intervalSeconds >= 0 && intervalSeconds <= 3600;
        }
    }

    public record Profile(Policy privateOutlet, Policy videoOutlet, Policy spaceOutlet) {
        public Policy policy(Kind kind) {
            return switch (kind) {
                case PRIVATE -> privateOutlet;
                case VIDEO -> videoOutlet;
                case SPACE -> spaceOutlet;
            };
        }

        public boolean valid() {
            for (var kind : Kind.values()) {
                var policy = policy(kind);
                if (policy == null || !policy.valid()) return false;
            }
            return true;
        }
    }

    // Version zero denotes inherited settings. Space enabled means the group permits existing opt-ins.
    public record Snapshot(long version, Profile profile) {}

    // Posted on the client game thread for the phone settings consumer.
    public static final class Received extends net.neoforged.bus.api.Event {
        private final Result result;

        public Received(Result result) {
            this.result = result;
        }

        public Result result() {
            return result;
        }
    }

    public record Request(UUID id, UUID group, Long expectedVersion, Profile next)
            implements CustomPacketPayload {
        public static final Type<Request> TYPE =
                new Type<>(ResourceLocation.fromNamespaceAndPath("huhutalk", "group_media_outlet_request"));
        public static final StreamCodec<RegistryFriendlyByteBuf, Request> CODEC = StreamCodec.of((buf, packet) -> {
            buf.writeUUID(packet.id());
            buf.writeUUID(packet.group());
            buf.writeNullable(packet.expectedVersion(), (out, version) -> out.writeVarLong(version));
            buf.writeNullable(packet.next(), GroupMediaOutletPayloads::writeProfile);
        }, buf -> new Request(buf.readUUID(), buf.readUUID(),
                buf.readNullable(in -> in.readVarLong()), buf.readNullable(GroupMediaOutletPayloads::readProfile)));

        @Override public Type<Request> type() { return TYPE; }
    }

    public record Result(UUID id, UUID group, Status status, Snapshot snapshot, boolean canEdit)
            implements CustomPacketPayload {
        public static final Type<Result> TYPE =
                new Type<>(ResourceLocation.fromNamespaceAndPath("huhutalk", "group_media_outlet_result"));
        public static final StreamCodec<RegistryFriendlyByteBuf, Result> CODEC = StreamCodec.of((buf, packet) -> {
            buf.writeUUID(packet.id());
            buf.writeUUID(packet.group());
            buf.writeEnum(packet.status());
            buf.writeNullable(packet.snapshot(), (out, snapshot) -> {
                out.writeVarLong(snapshot.version());
                writeProfile(out, snapshot.profile());
            });
            buf.writeBoolean(packet.canEdit());
        }, buf -> new Result(buf.readUUID(), buf.readUUID(), buf.readEnum(Status.class),
                buf.readNullable(in -> new Snapshot(in.readVarLong(), readProfile(in))), buf.readBoolean()));

        @Override public Type<Result> type() { return TYPE; }
    }

    private static void writeProfile(net.minecraft.network.FriendlyByteBuf buf, Profile profile) {
        for (var kind : Kind.values()) {
            var policy = profile.policy(kind);
            buf.writeBoolean(policy.enabled());
            buf.writeVarInt(policy.intervalSeconds());
        }
    }

    private static Profile readProfile(net.minecraft.network.FriendlyByteBuf buf) {
        return new Profile(readPolicy(buf), readPolicy(buf), readPolicy(buf));
    }

    private static Policy readPolicy(net.minecraft.network.FriendlyByteBuf buf) {
        return new Policy(buf.readBoolean(), buf.readVarInt());
    }
}
