package com.huhutalk.network;

import com.huhutalk.core.contact.MaidContactBook;
import com.huhutalk.core.contact.MaidContactEntry;
import com.huhutalk.network.transport.CustomPacketPayload;
import com.huhutalk.network.transport.IPayloadContext;
import com.huhutalk.network.transport.PayloadRegistrar;
import com.huhutalk.network.transport.StreamCodec;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.ServerGamePacketListenerImpl;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.WeakHashMap;

public final class AskAiMaidDirectoryPayloads {
    static final int MAX_ENTRIES = 128;
    static final int MAX_ID_BYTES = 64;
    static final int MAX_NAME_BYTES = 128;
    static final long READ_INTERVAL_NANOS = 1_000_000_000L;

    private static final Map<ServerGamePacketListenerImpl, Session> SESSIONS = new WeakHashMap<>();

    private AskAiMaidDirectoryPayloads() {}

    public enum Status { OK, INVALID, INCOMPLETE, THROTTLED }

    public record Contact(String stableId, String name) {
        public Contact {
            name = cleanName(name);
            if (!valid(stableId, MAX_ID_BYTES) || stableId.chars().anyMatch(Character::isISOControl)
                    || !valid(name, MAX_NAME_BYTES)) {
                throw new IllegalArgumentException("Invalid maid directory contact");
            }
        }
    }

    public record Request(UUID session, long sequence) implements CustomPacketPayload {
        public static final Type<Request> TYPE = new Type<>(new ResourceLocation("huhutalk", "ask_ai_maid_directory_request"));
        public static final StreamCodec<FriendlyByteBuf, Request> CODEC = StreamCodec.of(
                (buf, request) -> {
                    buf.writeUUID(request.session());
                    buf.writeLong(request.sequence());
                }, buf -> new Request(buf.readUUID(), buf.readLong()));

        @Override public Type<Request> type() { return TYPE; }
    }

    public record Reply(Request request, Status status, List<Contact> contacts) implements CustomPacketPayload {
        public static final Type<Reply> TYPE = new Type<>(new ResourceLocation("huhutalk", "ask_ai_maid_directory_reply"));
        public static final StreamCodec<FriendlyByteBuf, Reply> CODEC = StreamCodec.of(Reply::write, Reply::read);

        public Reply {
            contacts = List.copyOf(contacts);
            if (!validCount(status, contacts.size())) {
                throw new IllegalArgumentException("Invalid maid directory count");
            }
            var seen = new HashSet<String>();
            for (var contact : contacts) {
                if (!seen.add(contact.stableId())) {
                    throw new IllegalArgumentException("Duplicate maid directory ID");
                }
            }
        }

        @Override public Type<Reply> type() { return TYPE; }

        private static void write(FriendlyByteBuf buf, Reply reply) {
            Request.CODEC.encode(buf, reply.request());
            buf.writeEnum(reply.status());
            buf.writeVarInt(reply.contacts().size());
            for (var contact : reply.contacts()) {
                buf.writeUtf(contact.stableId(), MAX_ID_BYTES);
                buf.writeUtf(contact.name(), MAX_NAME_BYTES);
            }
        }

        private static Reply read(FriendlyByteBuf buf) {
            var request = Request.CODEC.decode(buf);
            var status = buf.readEnum(Status.class);
            int count = buf.readVarInt();
            if (!validCount(status, count)) {
                throw new IllegalArgumentException("Invalid maid directory count");
            }
            var contacts = new ArrayList<Contact>(count);
            for (int i = 0; i < count; i++) {
                contacts.add(new Contact(buf.readUtf(MAX_ID_BYTES), buf.readUtf(MAX_NAME_BYTES)));
            }
            return new Reply(request, status, contacts);
        }

        private static boolean validCount(Status status, int count) {
            return count >= 0 && count <= MAX_ENTRIES && (status == Status.OK || count == 0);
        }
    }

    private static boolean isCurrent(ServerPlayer player) {
        var server = player.getServer();
        return server != null && server.getPlayerList().getPlayer(player.getUUID()) == player;
    }

    public static void openSession(ServerPlayer player, UUID nonce) {
        if (isCurrent(player)) {
            SESSIONS.putIfAbsent(player.connection, new Session(nonce));
        }
    }

    public static void register(PayloadRegistrar registrar) {
        registrar.playToServer(Request.TYPE, Request.CODEC, AskAiMaidDirectoryPayloads::handle);
        registrar.playToClient(Reply.TYPE, Reply.CODEC);
    }

    private static void handle(Request request, IPayloadContext context) {
        if (!(context.player() instanceof ServerPlayer player) || !isCurrent(player)) return;
        var session = SESSIONS.get(player.connection);
        if (session == null || !session.consume(request)) return;
        long now = System.nanoTime();
        if (session.lastRead != null && now - session.lastRead < READ_INTERVAL_NANOS) {
            context.reply(new Reply(request, Status.THROTTLED, List.of()));
            return;
        }
        session.lastRead = now;
        var entries = MaidContactBook.get(player.getServer()).getAllEntries().values();
        context.reply(build(request, player.getUUID().toString(), entries));
    }

    static Reply build(Request request, String owner, Iterable<MaidContactEntry> entries) {
        var contacts = new ArrayList<Contact>();
        var seen = new HashSet<String>();
        for (var entry : entries) {
            if (!owner.equals(entry.getOwnerUuid())) continue;
            if (contacts.size() == MAX_ENTRIES) return new Reply(request, Status.INCOMPLETE, List.of());
            Contact contact;
            try {
                contact = new Contact(entry.getStableId(), entry.getName());
            } catch (IllegalArgumentException invalidContact) {
                return new Reply(request, Status.INVALID, List.of());
            }
            if (!seen.add(contact.stableId())) return new Reply(request, Status.INVALID, List.of());
            contacts.add(contact);
        }
        contacts.sort(Comparator.comparing(Contact::name, String.CASE_INSENSITIVE_ORDER)
                .thenComparing(Contact::stableId));
        return new Reply(request, Status.OK, contacts);
    }

    private static String cleanName(String name) {
        return name == null ? "" : name.replaceAll("[\\p{javaISOControl}\\p{javaWhitespace}]+", " ").strip();
    }

    private static boolean valid(String value, int maxBytes) {
        return value != null && !value.isBlank() && value.length() <= maxBytes
                && StandardCharsets.UTF_8.newEncoder().canEncode(value)
                && value.getBytes(StandardCharsets.UTF_8).length <= maxBytes;
    }

    static final class Session {
        private final UUID nonce;
        private long lastSequence;
        private Long lastRead;

        Session(UUID nonce) {
            this.nonce = nonce;
        }

        boolean consume(Request request) {
            if (!nonce.equals(request.session()) || request.sequence() <= lastSequence) return false;
            lastSequence = request.sequence();
            return true;
        }
    }
}
