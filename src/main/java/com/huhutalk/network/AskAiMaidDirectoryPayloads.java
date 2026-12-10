package com.huhutalk.network;

import com.huhutalk.client.assist.AskAiMaidDirectory;
import com.huhutalk.core.contact.MaidContactBook;
import com.huhutalk.core.contact.MaidContactEntry;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.fml.loading.FMLEnvironment;
import net.neoforged.neoforge.network.handling.IPayloadContext;
import net.neoforged.neoforge.network.registration.PayloadRegistrar;
import org.jetbrains.annotations.NotNull;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.WeakHashMap;

/**
 * 问问 AI 桌面入口的女仆名/稳定 ID 只读目录协议。
 *
 * <p>只新增两个可选只读包，不改动 {@code C2SRequestMaidListPacket}/{@code S2CMaidListPacket}
 * 和群聊 CONTACTS 的既有语义：请求只带一个请求 nonce（UUID），回执原样回显该 nonce，并只携带
 * 当前请求者本人名下联系人的 stableId 与显示名。离线、死亡、关机、被收进魂符等“未加载”联系人
 * 同样来自服务端 {@link MaidContactBook}，因此不依赖女仆实体是否加载，也不读取群聊已加载名单。
 *
 * <p>协议本身不含 owner UUID、联系人状态、死亡次数、维度、模型 ID、消息或任何玩家/服务器标识；
 * 服务端按 {@code MaidContactEntry.getOwnerUuid()} 与请求者 UUID 精确比较后才放入回执。回执最多
 * {@link #MAX_ENTRIES} 条，超过上限返回 {@link Status#INCOMPLETE} 而不是截断出看似完整的前缀；
 * 任何已拥有条目数据非法（ID/名称越界、空名、重复 ID）都返回 {@link Status#INVALID}。客户端
 * 据此失败关闭，绝不把部分目录当成完整事实。
 *
 * <p>服务端用与 {@code PlayerContactService} 相同的 per-player 只读节流形态（{@code WeakHashMap}
 * 记录上一次读取时间），限制同一玩家反复发起大请求；节流命中返回 {@link Status#THROTTLED}，
 * 客户端按可重试失败处理。目录只进入客户端本地状态，不在这里发送到 Minecraft 之外的任何服务。
 *
 * <p>本类不依赖车万女仆（TLM）类型；联系人簿是主模组自身的 SavedData，因此即使 TLM 未加载，
 * 注册与解码也不会因为缺失 TLM 而失败（只是目录为空）。
 */
public final class AskAiMaidDirectoryPayloads {

    /** 单次回执的最大联系人条数；超过即失败关闭，避免大目录被截断后误当完整。 */
    public static final int MAX_ENTRIES = 128;
    /** stableId 的 UTF-8 字节上限（稳定 ID 是 UUID 文本，64 字节足够）。 */
    public static final int MAX_STABLE_ID_BYTES = 64;
    /** 显示名的 UTF-8 字节上限；超出按非法数据处理，不做静默截断。 */
    public static final int MAX_NAME_BYTES = 128;

    /** 同一玩家两次目录读取之间的最小间隔；比既有联系人查询更保守，避免重复大请求。 */
    static final long READ_INTERVAL_NANOS = 1_000_000_000L;

    /** 服务端只读节流状态；仅在服务器线程访问，玩家键为弱引用。 */
    private static final Map<ServerPlayer, Long> LAST_READ = new WeakHashMap<>();

    private static final Comparator<Contact> ORDER = Comparator
            .comparing(Contact::name, String.CASE_INSENSITIVE_ORDER)
            .thenComparing(Contact::stableId);

    private AskAiMaidDirectoryPayloads() {
    }

    /** 回执状态；只有 {@link #OK} 携带完整目录。 */
    public enum Status {
        /** 完整目录（可能为空：该玩家当前没有任何联系人）。 */
        OK,
        /** 请求 nonce 或请求者身份不可用；不携带目录。 */
        INVALID,
        /** 本人联系人数量超过 {@link #MAX_ENTRIES}；失败关闭，不携带部分目录。 */
        INCOMPLETE,
        /** 同一玩家读取过于频繁；可稍后用新 nonce 重试。 */
        THROTTLED
    }

    /**
     * 一个可下发条目：稳定 ID 与已清洗显示名。构造时再次校验边界，作废越界数据。
     */
    public record Contact(String stableId, String name) {
        public Contact {
            Objects.requireNonNull(stableId, "stableId");
            if (!validStableId(stableId)) {
                throw new IllegalArgumentException("invalid contact stable id");
            }
            name = sanitizeName(name);
            if (!validName(name)) {
                throw new IllegalArgumentException("invalid contact name");
            }
        }
    }

    /** 服务端过滤前的合成行；ownerId 只用于比较，绝不进入回执。 */
    public record Row(String stableId, String name, String ownerId) {
    }

    /** 请求：一个请求 nonce，服务端会在回执中原样回显。 */
    public record Request(UUID request) implements CustomPacketPayload {
        public static final Type<Request> TYPE =
                new Type<>(ResourceLocation.fromNamespaceAndPath("huhutalk", "ask_ai_maid_directory_request"));
        public static final StreamCodec<RegistryFriendlyByteBuf, Request> CODEC = StreamCodec.of(
                (buf, packet) -> buf.writeUUID(packet.request),
                buf -> new Request(buf.readUUID()));

        public Request {
            Objects.requireNonNull(request, "request");
        }

        @Override
        public @NotNull Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    /**
     * 回执：请求 nonce、状态和（仅 {@link Status#OK} 时的）完整目录。非 OK 状态强制空列表，
     * 解码到非法组合按协议错误拒绝。
     */
    public record Reply(UUID request, Status status, List<Contact> contacts)
            implements CustomPacketPayload {
        public static final Type<Reply> TYPE =
                new Type<>(ResourceLocation.fromNamespaceAndPath("huhutalk", "ask_ai_maid_directory_reply"));
        public static final StreamCodec<RegistryFriendlyByteBuf, Reply> CODEC = StreamCodec.of(
                Reply::write, Reply::read);

        public Reply {
            Objects.requireNonNull(request, "request");
            Objects.requireNonNull(status, "status");
            contacts = contacts == null ? List.of() : List.copyOf(contacts);
            if (status != Status.OK && !contacts.isEmpty()) {
                throw new IllegalArgumentException("only OK replies carry contacts");
            }
            if (contacts.size() > MAX_ENTRIES) {
                throw new IllegalArgumentException("oversized contact list");
            }
        }

        @Override
        public @NotNull Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }

        private static void write(RegistryFriendlyByteBuf buf, Reply packet) {
            buf.writeUUID(packet.request);
            buf.writeEnum(packet.status);
            buf.writeVarInt(packet.contacts.size());
            for (Contact contact : packet.contacts) {
                buf.writeUtf(contact.stableId(), MAX_STABLE_ID_BYTES);
                buf.writeUtf(contact.name(), MAX_NAME_BYTES);
            }
        }

        private static Reply read(RegistryFriendlyByteBuf buf) {
            UUID request = buf.readUUID();
            Status status = buf.readEnum(Status.class);
            int size = buf.readVarInt();
            if (size < 0 || size > MAX_ENTRIES) {
                throw new IllegalArgumentException("invalid contact count");
            }
            List<Contact> contacts = new ArrayList<>(size);
            for (int index = 0; index < size; index++) {
                contacts.add(new Contact(buf.readUtf(MAX_STABLE_ID_BYTES), buf.readUtf(MAX_NAME_BYTES)));
            }
            return new Reply(request, status, contacts);
        }
    }

    /**
     * 纯过滤/校验：只保留 ownerId 精确匹配的行，按名称排序后返回。超出上限整体失败关闭，
     * 任一已拥有行非法也整体失败关闭；绝不返回部分目录。
     */
    public static Reply build(UUID request, String ownerId, List<Row> rows) {
        if (request == null) {
            throw new IllegalArgumentException("request nonce is required");
        }
        if (ownerId == null || ownerId.isBlank()) {
            return new Reply(request, Status.INVALID, List.of());
        }
        List<Contact> contacts = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        if (rows != null) {
            for (Row row : rows) {
                if (row == null || row.ownerId() == null || !ownerId.equals(row.ownerId())) {
                    // 不是请求者本人的条目：既不校验也不下发，避免他人数据影响本次结果。
                    continue;
                }
                if (contacts.size() >= MAX_ENTRIES) {
                    return new Reply(request, Status.INCOMPLETE, List.of());
                }
                if (!validStableId(row.stableId()) || !seen.add(row.stableId())) {
                    return new Reply(request, Status.INVALID, List.of());
                }
                String name = sanitizeName(row.name());
                if (!validName(name)) {
                    return new Reply(request, Status.INVALID, List.of());
                }
                contacts.add(new Contact(row.stableId(), name));
            }
        }
        contacts.sort(ORDER);
        return new Reply(request, Status.OK, contacts);
    }

    /** 服务端入口：先做 per-player 只读节流，再按联系人簿构造回执。 */
    public static Reply respond(ServerPlayer player, UUID request) {
        long now = System.nanoTime();
        Long last = LAST_READ.get(player);
        if (last != null && now - last < READ_INTERVAL_NANOS) {
            return new Reply(request, Status.THROTTLED, List.of());
        }
        LAST_READ.put(player, now);
        List<Row> rows = new ArrayList<>();
        for (MaidContactEntry entry : MaidContactBook.get(player.getServer()).getAllEntries().values()) {
            rows.add(new Row(entry.getStableId(), entry.getName(), entry.getOwnerUuid()));
        }
        return build(request, player.getUUID().toString(), rows);
    }

    /** 服务端请求处理；只读、无写路径，回执通过同一 nonce 返回。 */
    public static void handle(Request packet, IPayloadContext context) {
        context.enqueueWork(() -> {
            if (context.player() instanceof ServerPlayer player) {
                context.reply(respond(player, packet.request()));
            }
        });
    }

    /** 注册请求/回执两个可选频道；客户端处理器按 Dist 守卫。 */
    public static void register(PayloadRegistrar registrar) {
        var optional = registrar.optional();
        optional.playToServer(Request.TYPE, Request.CODEC, AskAiMaidDirectoryPayloads::handle);
        optional.playToClient(Reply.TYPE, Reply.CODEC, (packet, context) -> {
            if (FMLEnvironment.dist == Dist.CLIENT) {
                var player = context.player();
                context.enqueueWork(() -> AskAiMaidDirectory.receive(player, packet, null));
            }
        });
    }

    /** 去掉控制字符、折叠空白并去掉首尾空白；不做截断。 */
    public static String sanitizeName(String raw) {
        if (raw == null) {
            return "";
        }
        StringBuilder out = new StringBuilder(Math.min(raw.length(), MAX_NAME_BYTES));
        boolean pendingSpace = false;
        for (int index = 0; index < raw.length(); index++) {
            char value = raw.charAt(index);
            if (Character.isISOControl(value) || Character.isWhitespace(value)) {
                pendingSpace = out.length() > 0;
                continue;
            }
            if (pendingSpace) {
                out.append(' ');
                pendingSpace = false;
            }
            out.append(value);
        }
        return out.toString();
    }

    /** stableId 必须非空、无控制字符且不超过字节上限。 */
    public static boolean validStableId(String stableId) {
        if (stableId == null || stableId.isBlank()) {
            return false;
        }
        for (int index = 0; index < stableId.length(); index++) {
            if (Character.isISOControl(stableId.charAt(index))) {
                return false;
            }
        }
        return utf8Length(stableId) <= MAX_STABLE_ID_BYTES;
    }

    /** 已清洗的显示名必须非空且不超过字节上限。 */
    public static boolean validName(String sanitized) {
        return sanitized != null && !sanitized.isBlank()
                && utf8Length(sanitized) <= MAX_NAME_BYTES;
    }

    static int utf8Length(String value) {
        return value.getBytes(StandardCharsets.UTF_8).length;
    }
}
