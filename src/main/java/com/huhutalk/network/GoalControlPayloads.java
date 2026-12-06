package com.huhutalk.network;

import com.huhutalk.HuhuTalk;
import com.huhutalk.common.chat.GroupChat;
import com.huhutalk.core.agent.AgentGoalService;
import com.huhutalk.core.social.GroupTeamDelegation;
import com.huhutalk.integration.maid.MaidModPresence;
import com.huhutalk.phone.pages.PhoneGoalControls;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.fml.loading.FMLEnvironment;
import net.neoforged.neoforge.network.PacketDistributor;
import net.neoforged.neoforge.network.registration.NetworkRegistry;
import net.neoforged.neoforge.network.registration.PayloadRegistrar;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

public final class GoalControlPayloads {
    private static final int GOAL_LIMIT = 256;
    private static final int LABEL_LIMIT = 240;

    private GoalControlPayloads() {}

    public enum Operation { READ, PAUSE, RESUME, CLEAR, RECALL }
    public enum Result { STATE, PAUSED, RESUMED, CLEARED, RECALLING, UNAVAILABLE, UNSUPPORTED, BUSY, EXPIRED }

    public record Request(UUID id, UUID group, String stableId, Operation operation, UUID order, UUID worker, String goal)
            implements CustomPacketPayload {
        public static final Type<Request> TYPE = new Type<>(key("goal_control"));
        public static final StreamCodec<RegistryFriendlyByteBuf, Request> CODEC = StreamCodec.of((b, p) -> {
            b.writeUUID(p.id);
            writeId(b, p.group);
            if (p.group == null) b.writeUtf(p.stableId, 64);
            b.writeEnum(p.operation);
            writeId(b, p.order);
            writeId(b, p.worker);
            b.writeUtf(p.goal, GOAL_LIMIT);
        }, b -> {
            UUID id = b.readUUID();
            UUID group = readId(b);
            String stableId = group == null ? b.readUtf(64) : "";
            return new Request(id, group, stableId, b.readEnum(Operation.class), readId(b), readId(b), b.readUtf(GOAL_LIMIT));
        });

        @Override public Type<Request> type() { return TYPE; }
    }

    public record Worker(UUID entity, String goal, String name, boolean paused) {}

    public record State(UUID order, String goal, String label, List<Worker> workers) {}

    public record Response(UUID id, Result result, State state) implements CustomPacketPayload {
        public static final Type<Response> TYPE = new Type<>(key("goal_control_state"));
        public static final StreamCodec<RegistryFriendlyByteBuf, Response> CODEC = StreamCodec.of((b, p) -> {
            b.writeUUID(p.id);
            b.writeEnum(p.result);
            b.writeBoolean(p.state != null);
            if (p.state == null) return;
            writeId(b, p.state.order);
            b.writeUtf(p.state.goal, GOAL_LIMIT);
            b.writeUtf(p.state.label, LABEL_LIMIT);
            b.writeCollection(p.state.workers, (buf, w) -> {
                buf.writeUUID(w.entity);
                buf.writeUtf(w.goal, GOAL_LIMIT);
                buf.writeUtf(w.name, LABEL_LIMIT);
                buf.writeBoolean(w.paused);
            });
        }, b -> {
            UUID id = b.readUUID();
            Result result = b.readEnum(Result.class);
            if (!b.readBoolean()) return new Response(id, result, null);
            UUID order = readId(b);
            String goal = b.readUtf(GOAL_LIMIT);
            String label = b.readUtf(LABEL_LIMIT);
            int count = b.readVarInt();
            if (count < 0 || count > GroupChat.MAX_MEMBERS) throw new IllegalArgumentException("Invalid task member count");
            List<Worker> workers = new ArrayList<>(count);
            for (int i = 0; i < count; i++) {
                workers.add(new Worker(b.readUUID(), b.readUtf(GOAL_LIMIT), b.readUtf(LABEL_LIMIT), b.readBoolean()));
            }
            return new Response(id, result, new State(order, goal, label, List.copyOf(workers)));
        });

        @Override public Type<Response> type() { return TYPE; }
    }

    static void register(PayloadRegistrar optional) {
        optional.playToServer(Request.TYPE, Request.CODEC, (packet, context) -> context.enqueueWork(() -> {
            if (context.player() instanceof ServerPlayer player
                    && NetworkRegistry.hasChannel(player.connection, Response.TYPE.id())) {
                PacketDistributor.sendToPlayer(player, handle(player, packet));
            }
        }));
        optional.playToClient(Response.TYPE, Response.CODEC, (packet, context) -> {
            if (FMLEnvironment.dist == Dist.CLIENT) context.enqueueWork(() -> PhoneGoalControls.receive(packet));
        });
    }

    private static Response handle(ServerPlayer player, Request request) {
        var server = player.getServer();
        if (!MaidModPresence.isLoaded() || server == null || !server.isSameThread() || player.isSpectator()
                || !player.isAlive() || server.getPlayerList().getPlayer(player.getUUID()) != player) {
            return new Response(request.id, Result.UNAVAILABLE, null);
        }
        Result result = Result.UNAVAILABLE;
        try {
            result = apply(player, request);
            return new Response(request.id, result, snapshot(player, request));
        } catch (IOException failure) {
            HuhuTalk.LOGGER.warn("Could not read task controls for group {}", request.group, failure);
            return new Response(request.id, result, null);
        }
    }

    private static Result apply(ServerPlayer player, Request request) throws IOException {
        if (request.operation == Operation.READ) return Result.STATE;
        if (request.group == null) {
            return applyPrivate(player, request.stableId, request.goal, request.operation);
        }
        if (request.order == null) return Result.UNAVAILABLE;
        return switch (request.operation) {
            case CLEAR -> GroupTeamDelegation.endChatOrder(player, request.group, request.order, false)
                    ? Result.CLEARED : Result.UNAVAILABLE;
            case RECALL -> GroupTeamDelegation.endChatOrder(player, request.group, request.order, true)
                    ? Result.RECALLING : Result.UNAVAILABLE;
            case PAUSE, RESUME -> {
                if (request.worker == null || request.goal.isBlank()) yield Result.UNAVAILABLE;
                yield switch (AgentGoalService.controlTeamWorker(player, request.group, request.order, request.worker,
                        request.goal, request.operation == Operation.PAUSE)) {
                    case PAUSED -> Result.PAUSED;
                    case RESUMED -> Result.RESUMED;
                    case DENIED -> Result.UNAVAILABLE;
                    case UNSUPPORTED -> Result.UNSUPPORTED;
                    case BUSY -> Result.BUSY;
                    case EXPIRED -> Result.EXPIRED;
                };
            }
            case READ -> Result.STATE;
        };
    }

    public static Result applyPrivate(ServerPlayer owner, String stableId, String goal, Operation operation) {
        if (operation == Operation.READ) return Result.STATE;
        if (operation == Operation.CLEAR) {
            return AgentGoalService.clearPrivateChatGoal(owner, stableId, goal) ? Result.CLEARED : Result.UNAVAILABLE;
        }
        return switch (AgentGoalService.controlPrivateChatGoal(owner, stableId, goal,
                operation != Operation.RESUME, operation == Operation.RECALL)) {
            case PAUSED -> operation == Operation.RECALL ? Result.RECALLING : Result.PAUSED;
            case RESUMED -> Result.RESUMED;
            case DENIED -> Result.UNAVAILABLE;
            case UNSUPPORTED -> Result.UNSUPPORTED;
            case BUSY -> Result.BUSY;
            case EXPIRED -> Result.EXPIRED;
        };
    }

    public static String feedbackKey(Result result, boolean privateChat) {
        String prefix = privateChat && switch (result) {
            case PAUSED, RESUMED, RECALLING, BUSY -> true;
            default -> false;
        } ? "private_" : "";
        return "gui.huhutalk.goal_control." + prefix + result.name().toLowerCase(java.util.Locale.ROOT);
    }

    private static State snapshot(ServerPlayer player, Request request) throws IOException {
        if (request.group == null) {
            var goal = AgentGoalService.privateChatGoal(player, request.stableId);
            return goal == null ? null : new State(null, goal.id(), label(goal.request()),
                    List.of(new Worker(goal.maid(), goal.id(), "", goal.paused())));
        }
        var order = GroupTeamDelegation.chatOrder(player, request.group);
        return order == null ? null : new State(order.id(), "", "", order.workers().stream()
                .map(worker -> new Worker(worker.entity(), worker.goal(), label(worker.name()), worker.paused())).toList());
    }

    private static String label(String value) {
        String line = value.replace('\n', ' ').replace('\r', ' ');
        return line.length() <= LABEL_LIMIT ? line : line.substring(0, LABEL_LIMIT - 1) + "…";
    }

    private static ResourceLocation key(String name) {
        return ResourceLocation.fromNamespaceAndPath(HuhuTalk.MOD_ID, name);
    }

    private static void writeId(RegistryFriendlyByteBuf buf, UUID id) {
        buf.writeBoolean(id != null);
        if (id != null) buf.writeUUID(id);
    }

    private static UUID readId(RegistryFriendlyByteBuf buf) {
        return buf.readBoolean() ? buf.readUUID() : null;
    }
}
