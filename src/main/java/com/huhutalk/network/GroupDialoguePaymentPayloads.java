package com.huhutalk.network;

import com.huhutalk.client.chat.GroupDialoguePaymentClient;
import com.huhutalk.core.social.GroupChatScheduler;
import com.huhutalk.core.social.groupdialogue.GroupPaymentService.CredentialStatus;
import com.huhutalk.core.social.groupdialogue.GroupPaymentService.Provider;
import com.huhutalk.core.social.groupdialogue.GroupPaymentService.RecognitionStatus;
import com.huhutalk.core.social.groupdialogue.GroupPaymentService.Slot;
import com.huhutalk.core.social.groupdialogue.GroupPaymentService.SponsorStatus;
import com.huhutalk.core.social.groupdialogue.GroupPaymentService.TextSource;
import com.huhutalk.core.social.groupdialogue.GroupPaymentService.TextState;
import net.minecraft.network.Connection;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.fml.loading.FMLEnvironment;
import net.neoforged.neoforge.network.registration.PayloadRegistrar;

import java.io.IOException;
import net.neoforged.neoforge.network.registration.NetworkRegistry;
import java.util.Map;
import java.util.UUID;
import java.util.WeakHashMap;

public final class GroupDialoguePaymentPayloads {
    public enum Action { READ, SET_LLM, CLEAR_LLM, SET_TTS, CLEAR_TTS, ENABLE, DISABLE, ENABLE_RECOGNITION, DISABLE_RECOGNITION, RESUME }
    public enum Result { OK, UNTRUSTED, FORBIDDEN, STALE, INVALID, SLOW_DOWN, UNAVAILABLE }
    private static final Map<Connection, Session> SESSIONS = new WeakHashMap<>();

    private GroupDialoguePaymentPayloads() {}

    static final class Session {
        final UUID token = UUID.randomUUID();
        private long counter;
        private long lastRequest;
        private boolean received;

        Result accept(Request request, long now) {
            if (request.action() != Action.READ) {
                if (!token.equals(request.token()) || request.counter() <= counter) return Result.STALE;
                counter = request.counter();
            }
            if (received && now - lastRequest < 100_000_000L) return Result.SLOW_DOWN;
            received = true;
            lastRequest = now;
            return Result.OK;
        }
    }

    public record Request(UUID exchange, UUID token, long counter, UUID group, Action action,
                          long version, int dailyLimit, String secret) implements CustomPacketPayload {
        public static final Type<Request> TYPE = paymentType("group_payment_request");
        public static final StreamCodec<FriendlyByteBuf, Request> CODEC = codec(false);
        private static StreamCodec<FriendlyByteBuf, Request> codec(boolean budget) {
            return StreamCodec.of((buf, value) -> {
                if (!budget && value.action() == Action.RESUME) throw new IllegalArgumentException("Budget channel required");
                buf.writeUUID(value.exchange());
                buf.writeNullable(value.token(), (output, uuid) -> output.writeUUID(uuid));
                buf.writeVarLong(value.counter());
                buf.writeNullable(value.group(), (output, uuid) -> output.writeUUID(uuid));
                buf.writeEnum(value.action());
                buf.writeVarLong(value.version());
                buf.writeVarInt(value.dailyLimit());
                if (isSave(value.action())) buf.writeUtf(value.secret(), 4096);
            }, buf -> {
                var exchange = buf.readUUID();
                var token = buf.readNullable(input -> input.readUUID());
                long counter = buf.readVarLong();
                var group = buf.readNullable(input -> input.readUUID());
                var action = buf.readEnum(Action.class);
                if (!budget && action == Action.RESUME) throw new IllegalArgumentException("Budget channel required");
                return new Request(exchange, token, counter, group, action, buf.readVarLong(), buf.readVarInt(),
                        isSave(action) ? buf.readUtf(4096) : null);
            });

        }

        @Override public Type<Request> type() { return TYPE; }
        @Override public String toString() { return "GroupPaymentRequest[" + action + "]"; }
    }

    public record Receipt(UUID exchange, Result result, UUID token, CredentialStatus llm,
                          CredentialStatus tts, SponsorStatus sponsor, RecognitionStatus recognition, TextSource textSource) implements CustomPacketPayload {
        public Receipt(UUID exchange, Result result, UUID token, CredentialStatus llm,
                       CredentialStatus tts, SponsorStatus sponsor) {
            this(exchange, result, token, llm, tts, sponsor, null, null);
        }
        public Receipt(UUID exchange, Result result, UUID token, CredentialStatus llm,
                       CredentialStatus tts, SponsorStatus sponsor, RecognitionStatus recognition) {
            this(exchange, result, token, llm, tts, sponsor, recognition, null);
        }
        public static final Type<Receipt> TYPE = paymentType("group_payment_receipt");
        public static final StreamCodec<FriendlyByteBuf, Receipt> CODEC = codec(false);
        private static StreamCodec<FriendlyByteBuf, Receipt> codec(boolean budget) {
            return StreamCodec.of((buf, value) -> {
                buf.writeUUID(value.exchange());
                buf.writeEnum(value.result());
                if (value.result() != Result.OK) return;
                buf.writeUUID(value.token());
                buf.writeBoolean(value.sponsor() != null);
                if (value.sponsor() != null) {
                    var status = value.sponsor();
                    buf.writeBoolean(status.enabled());
                    buf.writeVarInt(status.dailyLimit());
                    buf.writeVarLong(status.used());
                    buf.writeVarLong(status.version());
                    buf.writeBoolean(status.mayEnable());
                    buf.writeBoolean(status.mayDisable());
                    buf.writeBoolean(status.own());
                    writeSource(buf, status.textSource());
                    if (budget) {
                        buf.writeBoolean(status.paused());
                        buf.writeBoolean(status.unlimited());
                        buf.writeBoolean(status.mayResume());
                        buf.writeVarLong(status.confirmed());
                        buf.writeVarLong(status.unknown());
                        buf.writeVarLong(status.reserved());
                    }
                } else {
                    writeCredential(buf, value.llm());
                    writeCredential(buf, value.tts());
                    writeSource(buf, value.textSource());
                }
            }, buf -> {
                var exchange = buf.readUUID();
                var result = buf.readEnum(Result.class);
                if (result != Result.OK) return error(exchange, result);
                var token = buf.readUUID();
                if (buf.readBoolean()) {
                    var sponsor = new SponsorStatus(buf.readBoolean(), buf.readVarInt(), buf.readVarLong(),
                            buf.readVarLong(), buf.readBoolean(), buf.readBoolean(), buf.readBoolean(), readSource(buf));
                    if (budget) sponsor = new SponsorStatus(sponsor.enabled(), sponsor.dailyLimit(), sponsor.used(),
                            sponsor.version(), sponsor.mayEnable(), sponsor.mayDisable(), sponsor.own(), sponsor.textSource(),
                            buf.readBoolean(), buf.readBoolean(), buf.readBoolean(),
                            buf.readVarLong(), buf.readVarLong(), buf.readVarLong());
                    return new Receipt(exchange, result, token, null, null, sponsor);
                }
                return new Receipt(exchange, result, token, readCredential(buf), readCredential(buf), null, null, readSource(buf));
            });

        }

        @Override public Type<Receipt> type() { return TYPE; }
    }

    public record BudgetRequest(Request request) implements CustomPacketPayload {
        public static final Type<BudgetRequest> TYPE = paymentType("group_payment_budget_request");
        private static final StreamCodec<FriendlyByteBuf, Request> BODY = Request.codec(true);
        public static final StreamCodec<FriendlyByteBuf, BudgetRequest> CODEC = StreamCodec.of(
                (buf, value) -> BODY.encode(buf, value.request()), buf -> new BudgetRequest(BODY.decode(buf)));

        @Override public Type<BudgetRequest> type() { return TYPE; }
    }

    public record BudgetReceipt(Receipt receipt) implements CustomPacketPayload {
        public static final Type<BudgetReceipt> TYPE = paymentType("group_payment_budget_receipt");
        private static final StreamCodec<FriendlyByteBuf, Receipt> BODY = Receipt.codec(true);
        public static final StreamCodec<FriendlyByteBuf, BudgetReceipt> CODEC = StreamCodec.of(
                (buf, value) -> BODY.encode(buf, value.receipt()), buf -> new BudgetReceipt(BODY.decode(buf)));

        @Override public Type<BudgetReceipt> type() { return TYPE; }
    }

    public record PersonalRequest(Request request, long credentialVersion) implements CustomPacketPayload {
        public static final Type<PersonalRequest> TYPE = paymentType("group_payment_personal_request");
        public static final StreamCodec<FriendlyByteBuf, PersonalRequest> CODEC = StreamCodec.of((buf, value) -> {
            Request.CODEC.encode(buf, value.request());
            buf.writeVarLong(value.credentialVersion());
        }, buf -> new PersonalRequest(Request.CODEC.decode(buf), buf.readVarLong()));

        @Override public Type<PersonalRequest> type() { return TYPE; }
    }

    /** Optional carrier for the personal DeepSeek SET_LLM credential; replies reuse {@link PersonalReceipt}. */
    public record DeepSeekRequest(Request request) implements CustomPacketPayload {
        public static final Type<DeepSeekRequest> TYPE = paymentType("group_payment_deepseek_request");
        private static final StreamCodec<FriendlyByteBuf, Request> BODY = Request.codec(false);
        public static final StreamCodec<FriendlyByteBuf, DeepSeekRequest> CODEC = StreamCodec.of(
                (buf, value) -> BODY.encode(buf, value.request()), buf -> new DeepSeekRequest(BODY.decode(buf)));

        @Override public Type<DeepSeekRequest> type() { return TYPE; }
    }

    public record PersonalReceipt(Receipt receipt) implements CustomPacketPayload {
        public static final Type<PersonalReceipt> TYPE = paymentType("group_payment_personal_receipt");
        public static final StreamCodec<FriendlyByteBuf, PersonalReceipt> CODEC = StreamCodec.of((buf, value) -> {
            Receipt.CODEC.encode(buf, value.receipt());
            var status = value.receipt().recognition();
            buf.writeBoolean(status != null);
            if (status != null) {
                buf.writeBoolean(status.enabled());
                buf.writeBoolean(status.mayEnable());
                buf.writeVarLong(status.version());
                buf.writeNullable(status.destination(), (out, host) -> out.writeUtf(host, 64));
            }
        }, buf -> {
            var receipt = Receipt.CODEC.decode(buf);
            if (buf.readBoolean()) {
                var status = new RecognitionStatus(buf.readBoolean(), buf.readBoolean(), buf.readVarLong(),
                        buf.readNullable(in -> in.readUtf(64)));
                receipt = new Receipt(receipt.exchange(), receipt.result(), receipt.token(), receipt.llm(),
                        receipt.tts(), receipt.sponsor(), status, receipt.textSource());
            }
            return new PersonalReceipt(receipt);
        });

        @Override public Type<PersonalReceipt> type() { return TYPE; }
    }

    private static void writeSource(FriendlyByteBuf buf, TextSource source) {
        buf.writeNullable(source, (out, value) -> {
            out.writeEnum(value.state());
            out.writeNullable(value.provider(), (target, provider) -> target.writeUtf(provider, 32));
            out.writeNullable(value.model(), (target, model) -> target.writeUtf(model, 64));
        });
    }

    private static TextSource readSource(FriendlyByteBuf buf) {
        return buf.readNullable(in -> new TextSource(in.readEnum(TextState.class),
                in.readNullable(source -> source.readUtf(32)), in.readNullable(source -> source.readUtf(64))));
    }

    private static void writeCredential(FriendlyByteBuf buf, CredentialStatus status) {
        buf.writeBoolean(status.present());
        if (status.present()) buf.writeUtf(status.provider(), 32);
        buf.writeVarLong(status.version());
    }

    private static CredentialStatus readCredential(FriendlyByteBuf buf) {
        boolean present = buf.readBoolean();
        return new CredentialStatus(present, present ? buf.readUtf(32) : null, buf.readVarLong());
    }

    private static boolean isSave(Action action) {
        return action == Action.SET_LLM || action == Action.SET_TTS;
    }

    private static <T extends CustomPacketPayload> CustomPacketPayload.Type<T> paymentType(String path) {
        return new CustomPacketPayload.Type<>(ResourceLocation.fromNamespaceAndPath("huhutalk", path));
    }

    private static Receipt error(UUID exchange, Result result) {
        return new Receipt(exchange, result, null, null, null, null);
    }

    private static Receipt manage(ServerPlayer player, Request request, Long credentialVersion, boolean budget,
                                  boolean deepSeek) {
        if (!GroupChatScheduler.paymentConnection(player)) return error(request.exchange(), Result.UNTRUSTED);
        if (deepSeek && (budget || credentialVersion != null || request.group() != null
                || request.action() != Action.SET_LLM)) return error(request.exchange(), Result.INVALID);
        if ((credentialVersion != null && request.group() != null) || (budget && request.group() == null))
            return error(request.exchange(), Result.INVALID);
        var connection = player.connection.getConnection();
        Session session;
        synchronized (SESSIONS) {
            session = SESSIONS.computeIfAbsent(connection, ignored -> new Session());
        }
        var result = session.accept(request, System.nanoTime());
        if (result != Result.OK) return error(request.exchange(), result);
        var action = request.action();
        var group = request.group();
        try {
            var payments = GroupChatScheduler.payments(player.server);
            if (group != null) {
                boolean member = GroupChatScheduler.paymentGroupMember(player, group);
                if (!budget) {
                    var status = payments.legacySponsorStatus(player, group, member);
                    if (status == null) return error(request.exchange(), Result.UNAVAILABLE);
                    if (action != Action.READ) {
                        if ((action != Action.ENABLE && action != Action.DISABLE)
                                || (action == Action.ENABLE && request.dailyLimit() <= 0))
                            return error(request.exchange(), Result.INVALID);
                        if (!payments.changeLegacySponsor(player, group, member, request.version(),
                                action == Action.DISABLE ? 0 : request.dailyLimit()))
                            return error(request.exchange(), Result.STALE);
                        status = payments.legacySponsorStatus(player, group, member);
                        if (status == null) return error(request.exchange(), Result.UNAVAILABLE);
                    }
                    return new Receipt(request.exchange(), Result.OK, session.token, null, null, status);
                }
                if (action != Action.READ) {
                    if (action != Action.ENABLE && action != Action.DISABLE && action != Action.RESUME)
                        return error(request.exchange(), Result.INVALID);
                    boolean changed = switch (action) {
                        case ENABLE -> payments.configureSponsor(player, group, member, request.version(), request.dailyLimit());
                        case RESUME -> payments.resumeSponsor(player, group, member, request.version());
                        default -> payments.changeSponsor(player, group, member, request.version(), 0);
                    };
                    if (!changed)
                        return error(request.exchange(), Result.STALE);
                }
                return new Receipt(request.exchange(), Result.OK, session.token, null, null,
                        payments.sponsorStatus(player, group, member));
            }
            if (action == Action.ENABLE_RECOGNITION || action == Action.DISABLE_RECOGNITION) {
                if (credentialVersion == null) return error(request.exchange(), Result.INVALID);
                boolean enable = action == Action.ENABLE_RECOGNITION;
                if ((enable && payments.status(player, Slot.LLM).version() != credentialVersion)
                        || !payments.changeRecognition(player, request.version(), enable))
                    return error(request.exchange(), Result.STALE);
            } else if (action != Action.READ) {
                if (action == Action.ENABLE || action == Action.DISABLE || action == Action.RESUME)
                    return error(request.exchange(), Result.INVALID);
                var slot = action == Action.SET_LLM || action == Action.CLEAR_LLM ? Slot.LLM : Slot.TTS;
                var provider = slot == Slot.LLM
                        ? (deepSeek ? Provider.DEEPSEEK_LLM : Provider.DASHSCOPE_LLM) : Provider.DASHSCOPE_TTS;
                if (!payments.changeCredential(player, slot, request.version(), provider.id(), request.secret()))
                    return error(request.exchange(), Result.STALE);
            }
            return new Receipt(request.exchange(), Result.OK, session.token, payments.status(player, Slot.LLM),
                    payments.status(player, Slot.TTS), null,
                    credentialVersion == null ? null : payments.recognitionStatus(player), payments.personalTextSource(player));
        } catch (SecurityException | IllegalStateException failure) {
            return error(request.exchange(), Result.FORBIDDEN);
        } catch (IllegalArgumentException failure) {
            return error(request.exchange(), Result.INVALID);
        } catch (IOException failure) {
            return error(request.exchange(), Result.UNAVAILABLE);
        }
    }

    public static void register(PayloadRegistrar registrar) {
        var optional = registrar.versioned("huhutalk-group-payment-v2").optional();
        var budget = registrar.versioned("huhutalk-group-payment-budget-v1").optional();
        var deepSeek = registrar.versioned("huhutalk-group-payment-deepseek-v1").optional();
        budget.playToServer(BudgetRequest.TYPE, BudgetRequest.CODEC, (packet, context) ->
                context.enqueueWork(() -> {
                    if (context.player() instanceof ServerPlayer player
                            && NetworkRegistry.hasChannel(player.connection, BudgetRequest.TYPE.id())
                            && NetworkRegistry.hasChannel(player.connection, BudgetReceipt.TYPE.id())) {
                        context.reply(new BudgetReceipt(manage(player, packet.request(), null, true, false)));
                    }
                }));
        budget.playToClient(BudgetReceipt.TYPE, BudgetReceipt.CODEC, (packet, context) -> {
            if (FMLEnvironment.dist == Dist.CLIENT) {
                var player = context.player();
                context.enqueueWork(() -> GroupDialoguePaymentClient.receiveBudget(packet.receipt(), player));
            }
        });
        deepSeek.playToServer(DeepSeekRequest.TYPE, DeepSeekRequest.CODEC, (packet, context) ->
                context.enqueueWork(() -> {
                    if (context.player() instanceof ServerPlayer player
                            && NetworkRegistry.hasChannel(player.connection, PersonalReceipt.TYPE.id())) {
                        context.reply(new PersonalReceipt(manage(player, packet.request(), null, false, true)));
                    }
                }));
        optional.playToServer(Request.TYPE, Request.CODEC, (packet, context) -> context.enqueueWork(() -> {
            if (context.player() instanceof ServerPlayer player) context.reply(manage(player, packet, null, false, false));
        }));
        optional.playToServer(PersonalRequest.TYPE, PersonalRequest.CODEC, (packet, context) ->
                context.enqueueWork(() -> {
                    if (context.player() instanceof ServerPlayer player
                            && net.neoforged.neoforge.network.registration.NetworkRegistry.hasChannel(
                                    player.connection, PersonalReceipt.TYPE.id())) {
                        context.reply(new PersonalReceipt(manage(player, packet.request(), packet.credentialVersion(), false, false)));
                    }
                }));
        optional.playToClient(PersonalReceipt.TYPE, PersonalReceipt.CODEC, (packet, context) -> {
            if (FMLEnvironment.dist == Dist.CLIENT) {
                var player = context.player();
                context.enqueueWork(() -> GroupDialoguePaymentClient.receive(packet.receipt(), player));
            }
        });
        optional.playToClient(Receipt.TYPE, Receipt.CODEC, (packet, context) -> {
            if (FMLEnvironment.dist == Dist.CLIENT) {
                var player = context.player();
                context.enqueueWork(() -> GroupDialoguePaymentClient.receive(packet, player));
            }
        });
    }
}
