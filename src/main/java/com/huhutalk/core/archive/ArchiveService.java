package com.huhutalk.core.archive;

import com.huhutalk.core.social.MaidLifeProfile.Kind;
import com.huhutalk.core.space.SpaceService;

import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import com.huhutalk.common.PhoneHelper;
import com.huhutalk.common.StableIdProvider;
import com.huhutalk.core.chat.PhoneMessageQuote;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.storage.LevelResource;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * 服务端归档适配层：只从当前存档目录取根路径，不持有静态 MinecraftServer，
 * 也不向模型暴露可传任意 ownerUuid 的查询入口。读写要求调用方在 server 线程执行。
 *
 * <p>本类提供在线文字/图片/物品事件、识图观察/失败、结构化事件追加和授权资产读取
 * 等可复用基础接口；物品库仍由现有 transfer 服务唯一持有，历史未覆盖部分继续标 partial。</p>
 */
public final class ArchiveService {
    private static final Logger LOG = Logger.getLogger("huhutalk.archive");
    private static final String ORIGIN_WORLD_ID_FILE = "origin_world_id.txt";
    private static final int MAX_CAPTION_LENGTH = 2_000;
    private static final int MAX_OBSERVATION_LENGTH = 8_000;
    private static final ArchiveCoverage ONLINE_PHONE_IMAGE_PARTIAL =
            new ArchiveCoverage(true, List.of("online_phone_text", "online_phone_image"));

    private ArchiveService() {
    }

    public static ArchiveStore store(MinecraftServer server) {
        requireServerThread(server);
        return new ArchiveStore(server.getWorldPath(LevelResource.ROOT).resolve(ArchiveStore.WORLD_DIRECTORY));
    }

    /** 与快照同根的内容寻址 PNG 存储；附件目录为 {@code assets/}。 */
    public static ArchiveAssetStore assetStore(MinecraftServer server) {
        requireServerThread(server);
        return new ArchiveAssetStore(store(server).root());
    }

    /** 所有接触 server 世界或存储的入口都先经过这里，禁止跨线程快照读写。 */
    private static void requireServerThread(MinecraftServer server) {
        if (server == null) {
            throw new ArchiveException(ArchiveException.Code.VALIDATION, "server must not be null");
        }
        if (!server.isSameThread()) {
            throw new ArchiveException(ArchiveException.Code.VALIDATION,
                    "archive access must run on the server thread");
        }
    }

    private static void requireServerLevel(MinecraftServer server, net.minecraft.world.entity.Entity entity,
                                           String what) {
        if (!(entity.level() instanceof ServerLevel level) || level.getServer() != server) {
            throw new ArchiveException(ArchiveException.Code.OWNERSHIP,
                    what + " does not belong to the target server");
        }
    }

    public static boolean recordMaidLifeMessage(MinecraftServer server, ServerPlayer owner, EntityMaid maid,
                                                String maidStableId, UUID message, String text) {
        requireServerThread(server);
        requirePlayerMaidScope(server, owner, maid, maidStableId);
        return recordMaidInitiated(server, owner.getUUID(), maidStableId, message, text,
                ArchiveSource.MAID_INITIATED_LIFE, "maid_initiated_life");
    }

    // Adapted from HuhuTalk 57cad05 (Apache-2.0, see NOTICE).
    public static boolean recordGroupPrivateReply(ServerPlayer owner, EntityMaid maid, String maidStableId,
                                                  UUID request, String text) {
        var server = owner.getServer();
        requireServerThread(server);
        requirePlayerMaidScope(server, owner, maid, maidStableId);
        if (server.getPlayerList().getPlayer(owner.getUUID()) != owner || !PhoneHelper.hasPhone(maid)) {
            throw new ArchiveException(ArchiveException.Code.OWNERSHIP, "Private group reply contact unavailable");
        }
        return recordMaidInitiated(server, owner.getUUID(), maidStableId, request, text,
                ArchiveSource.GROUP_PRIVATE_REPLY, "group_private_reply");
    }

    public static void recordMaidPicnic(MinecraftServer server, ServerPlayer owner,
                                        com.huhutalk.core.social.SocialPolicyStore.Scope scope, UUID receipt, String text) {
        requireServerThread(server);
        if (!scope.owner().equals(owner.getUUID()) || server.getPlayerList().getPlayer(scope.owner()) != owner) {
            throw new ArchiveException(ArchiveException.Code.OWNERSHIP, "Expected the online picnic archive owner");
        }
        recordMaidInitiated(server, scope.owner(), scope.maidId(), receipt, text,
                ArchiveSource.MAID_INITIATED_LIFE, "maid_initiated_life");
    }

    private static boolean recordMaidInitiated(MinecraftServer server, UUID owner, String maidStableId,
                                               UUID message, String text, ArchiveSource source, String coverage) {
        var archive = store(server);
        String id = message.toString();
        if (archive.findByMessageId(owner, maidStableId, id).isPresent()) return false;
        String worldId = originWorldId(server);
        var draft = new ArchiveRecord(id, id, null, source, ArchiveRole.MAID,
                text, System.currentTimeMillis(), worldId, server.overworld().getGameTime(),
                0L, List.of(), null);
        archive.appendOrCreate(owner, maidStableId, worldId,
                new ArchiveCoverage(true, List.of(coverage)), draft);
        return true;
    }

    public static boolean hasMaidLifeMessage(MinecraftServer server, ServerPlayer owner, EntityMaid maid,
                                             String maidStableId, UUID message) {
        requireServerThread(server);
        requirePlayerMaidScope(server, owner, maid, maidStableId);
        return store(server).findByMessageId(owner.getUUID(), maidStableId, message.toString())
                .filter(record -> record.source() == ArchiveSource.MAID_INITIATED_LIFE
                        && record.role() == ArchiveRole.MAID).isPresent();
    }

    private static void requirePlayerMaidScope(MinecraftServer server, ServerPlayer player,
                                               EntityMaid maid, String maidStableId) {
        if (player == null || maid == null) {
            throw new ArchiveException(ArchiveException.Code.VALIDATION,
                    "player and maid must not be null");
        }
        if (player.serverLevel().getServer() != server) {
            throw new ArchiveException(ArchiveException.Code.OWNERSHIP,
                    "player does not belong to the target server");
        }
        requireServerLevel(server, maid, "maid");
        String stableId = ArchiveIds.requireStableId(maidStableId, "maidStableId");
        if (!(maid instanceof StableIdProvider provider) || !stableId.equals(provider.getStableId())) {
            throw new ArchiveException(ArchiveException.Code.OWNERSHIP,
                    "maid stable id does not match archive scope");
        }
        if (maid.getOwnerUUID() == null || !maid.getOwnerUUID().equals(player.getUUID())) {
            throw new ArchiveException(ArchiveException.Code.OWNERSHIP,
                    "maid ownership changed before archiving player message");
        }
    }

    private static void requireMaidTurn(MinecraftServer server, EntityMaid maid,
                                        ArchiveTurnContext turn) {
        if (maid == null || turn == null) {
            throw new ArchiveException(ArchiveException.Code.VALIDATION,
                    "maid and archive turn must not be null");
        }
        requireServerLevel(server, maid, "maid");
        if (!(maid instanceof StableIdProvider provider)
                || !turn.maidStableId().equals(provider.getStableId())
                || !turn.ownerUuid().equals(maid.getOwnerUUID())) {
            throw new ArchiveException(ArchiveException.Code.OWNERSHIP,
                    "maid ownership changed before archiving reply");
        }
    }

    /**
     * 持久化当前世界独有的归档 originWorldId。文件缺失时生成一次；内容非法时
     * 显式失败而不是重新生成覆盖。
     */
    public static String originWorldId(MinecraftServer server) {
        ArchiveStore store = store(server);
        Path file = store.root().resolve(ORIGIN_WORLD_ID_FILE);
        try {
            if (Files.exists(file)) {
                return ArchiveIds.requireCanonicalUuid(
                        Files.readString(file, StandardCharsets.UTF_8).trim(), "originWorldId");
            }
            String created = UUID.randomUUID().toString();
            Files.createDirectories(store.root());
            Path temp = Files.createTempFile(store.root(), ".origin-world-", ".tmp");
            try {
                Files.writeString(temp, created + "\n", StandardCharsets.UTF_8,
                        StandardOpenOption.TRUNCATE_EXISTING);
                try {
                    Files.move(temp, file, StandardCopyOption.ATOMIC_MOVE,
                            StandardCopyOption.REPLACE_EXISTING);
                } catch (AtomicMoveNotSupportedException exception) {
                    LOG.log(Level.WARNING,
                            "Atomic originWorldId move unsupported; falling back to regular replace: " + file,
                            exception);
                    Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING);
                }
            } finally {
                Files.deleteIfExists(temp);
            }
            return created;
        } catch (IOException exception) {
            throw new ArchiveException(ArchiveException.Code.IO,
                    "cannot persist archive originWorldId: " + file, exception);
        }
    }

    /**
     * 记录一条通过现有手机/归属/长度/AI 校验的在线纯文本玩家原话。
     * 归档失败抛出异常，由聊天接通点限捕获并记录日志。
     */
    public static ArchiveTurnContext recordPlayerText(MinecraftServer server, ServerPlayer player,
                                                       EntityMaid maid, String maidStableId, String text) {
        return recordText(server, player, maid, maidStableId, text,
                ArchiveSource.ONLINE_PHONE_TEXT, ArchiveCoverage.ONLINE_PHONE_TEXT_PARTIAL);
    }

    public static Optional<ArchiveTurnContext> recordPrivatePhoneText(MinecraftServer server, ServerPlayer player,
            EntityMaid maid, String stableId, String text, UUID requestId, String quoteId) {
        requireServerThread(server);
        requirePlayerMaidScope(server, player, maid, stableId);
        var archive = store(server);
        UUID episode = SpaceService.pendingOutingReply(player, maid, stableId).orElse(null);
        var receipt = recordPhoneText(archive, player.getUUID(), stableId, text, requestId,
                originWorldId(server), player.serverLevel().getGameTime(), quoteId, true, episode);
        if (!receipt.created()) return Optional.empty();
        if (receipt.original().relatedMessageId() != null) {
            SpaceService.onOwnerOutingReply(player, maid, stableId, episode);
        }
        SpaceService.recordMaidLifeEvent(server, maid, player.getUUID(), stableId,
                Kind.OWNER_MESSAGE, receipt.turn().playerMessageId());
        return Optional.of(receipt.turn());
    }

    public static VideoCallTextReceipt recordQueuedPlayerText(MinecraftServer server, ServerPlayer player,
            String stableId, String text, UUID requestId, String quoteId) {
        requireServerThread(server);
        if (!ArchiveAccess.mayRead(server, player, stableId)) {
            throw new ArchiveException(ArchiveException.Code.OWNERSHIP, "Expected the archive owner");
        }
        return recordPhoneText(store(server), player.getUUID(), stableId, text, requestId,
                originWorldId(server), player.serverLevel().getGameTime(), quoteId, true, null);
    }

    private static final ArchiveCoverage VIDEO_CALL_COVERAGE = new ArchiveCoverage(true, List.of("video_call"));

    public static ArchiveTurnContext recordVideoCallTranscript(MinecraftServer server, ServerPlayer player,
            EntityMaid maid, String maidStableId, String text) {
        return recordText(server, player, maid, maidStableId, text, ArchiveSource.VIDEO_CALL_TRANSCRIPT,
                VIDEO_CALL_COVERAGE);
    }

    public static ArchiveRecord recordVideoCallSummary(MinecraftServer server, UUID owner, String maidStableId,
            UUID callId, long durationSeconds, boolean maidInitiated) {
        requireServerThread(server);
        String id = com.huhutalk.common.chat.ConversationArchive.VIDEO_CALL_SUMMARY_PREFIX + callId;
        String duration = String.format(java.util.Locale.ROOT, "%d:%02d", durationSeconds / 60, durationSeconds % 60);
        String worldId = originWorldId(server);
        ArchiveRole initiator = maidInitiated ? ArchiveRole.MAID : ArchiveRole.PLAYER;
        var draft = new ArchiveRecord(id, id, null, ArchiveSource.VIDEO_CALL_SUMMARY, initiator,
                duration, System.currentTimeMillis(), worldId, server.overworld().getGameTime(), 0L, List.of(), null);
        return store(server).appendOrCreate(owner, maidStableId, worldId, VIDEO_CALL_COVERAGE, draft);
    }

    public record VideoCallTextReceipt(ArchiveTurnContext turn, boolean created, ArchiveRecord original, PhoneMessageQuote quote) {}

    public static VideoCallTextReceipt recordVideoCallText(MinecraftServer server, ServerPlayer player,
            EntityMaid maid, String maidId, String text, UUID requestId, String quoteId, boolean allowCreate) {
        requireServerThread(server);
        requirePlayerMaidScope(server, player, maid, maidId);
        var receipt = recordVideoCallText(store(server), player.getUUID(), maidId, text, requestId,
                originWorldId(server), player.serverLevel().getGameTime(), quoteId, allowCreate);
        if (receipt != null && receipt.created()) {
            SpaceService.recordMaidLifeEvent(server, maid, player.getUUID(), maidId,
                    Kind.OWNER_MESSAGE, receipt.turn().playerMessageId());
        }
        return receipt;
    }

    static VideoCallTextReceipt recordVideoCallText(ArchiveStore archive, UUID owner, String maidId,
            String text, UUID requestId, String worldId, long gameTime) {
        return recordVideoCallText(archive, owner, maidId, text, requestId, worldId, gameTime, null, true);
    }

    static VideoCallTextReceipt recordVideoCallText(ArchiveStore archive, UUID owner, String maidId,
            String text, UUID requestId, String worldId, long gameTime, String quoteId, boolean allowCreate) {
        return recordPhoneText(archive, owner, maidId, text, requestId, worldId, gameTime, quoteId, allowCreate, null);
    }

    private static VideoCallTextReceipt recordPhoneText(ArchiveStore archive, UUID owner, String maidId,
            String text, UUID requestId, String worldId, long gameTime, String quoteId, boolean allowCreate,
            UUID outingEpisode) {
        // The same phone request can be replayed across a call boundary.
        String messageId = com.huhutalk.common.chat.ConversationArchive.VIDEO_CALL_TEXT_PREFIX
                + (requestId == null ? UUID.randomUUID() : requestId);
        if (requestId != null) {
            var prior = archive.findByMessageId(owner, maidId, messageId);
            if (prior.isPresent()) {
                ArchiveRecord saved = prior.get();
                if (saved.role() != ArchiveRole.PLAYER || saved.source() != ArchiveSource.ONLINE_PHONE_TEXT
                        || !saved.text().equals(text) || !java.util.Objects.equals(saved.quotedMessageId(), quoteId)) {
                    throw new ArchiveException(ArchiveException.Code.CONFLICT, "Video text request differs from archive");
                }
                return new VideoCallTextReceipt(new ArchiveTurnContext(owner, maidId,
                        saved.turnId(), messageId, saved.originWorldId(), saved.source()), false, saved, null);
            }
        }
        if (!allowCreate) return null;
        PhoneMessageQuote quote = null;
        if (quoteId != null) {
            ArchiveRecord target = archive.findByMessageId(owner, maidId, ArchiveIds.requireToken(quoteId, "quoteId"))
                    .filter(record -> record.source() != ArchiveSource.VIDEO_CALL_SUMMARY)
                    .filter(record -> !record.text().isBlank() || !record.attachmentRefs().isEmpty()
                            || record.event() != null)
                    .filter(record -> record.event() == null || !record.event().kind().isItemEvent()
                            || record.event().kind() == ArchiveEventKind.ITEMS_SENT)
                    .orElseThrow(() -> new ArchiveException(ArchiveException.Code.VALIDATION, "Unknown private quote"));
            quote = PhoneMessageQuote.fromRecord(target);
        }
        String turnId = UUID.randomUUID().toString();
        var source = ArchiveSource.ONLINE_PHONE_TEXT;
        String invitation = outingEpisode == null ? null
                : archive.findByMessageId(owner, maidId, outingEpisode.toString())
                        .filter(row -> row.source() == ArchiveSource.MAID_INITIATED_OUTING
                                && row.role() == ArchiveRole.MAID)
                        .map(ArchiveRecord::messageId).orElse(null);
        var record = new ArchiveRecord(messageId, turnId, invitation, source, ArchiveRole.PLAYER, text,
                System.currentTimeMillis(), worldId, gameTime, 0L, List.of(), null, null, quoteId);
        archive.appendOrCreate(owner, maidId, worldId, ArchiveCoverage.ONLINE_PHONE_TEXT_PARTIAL, record);
        return new VideoCallTextReceipt(new ArchiveTurnContext(owner, maidId, turnId, messageId, worldId, source), true, record, quote);
    }

    public static Optional<ArchiveTurnContext> recordForwardedPost(MinecraftServer server, ServerPlayer player,
            EntityMaid maid, String stableId, UUID requestId, UUID postId) {
        requireServerThread(server);
        requirePlayerMaidScope(server, player, maid, stableId);
        var receipt = recordForwardedPost(store(server), player.getUUID(), stableId, requestId, postId,
                originWorldId(server), player.serverLevel().getGameTime());
        receipt.ifPresent(turn -> SpaceService.recordMaidLifeEvent(server, maid, player.getUUID(),
                stableId, Kind.SPACE_FORWARD, turn.playerMessageId()));
        return receipt;
    }

    static Optional<ArchiveTurnContext> recordForwardedPost(ArchiveStore archive, UUID owner, String stableId,
            UUID requestId, UUID postId, String worldId, long gameTime) {
        String id = requestId.toString();
        var source = ArchiveSource.ONLINE_PHONE_SPACE_FORWARD;
        var saved = archive.findByMessageId(owner, stableId, id);
        if (saved.isPresent()) {
            var row = saved.get();
            if (row.role() != ArchiveRole.PLAYER || row.source() != source || row.event() == null
                    || !postId.equals(row.event().postId())) {
                throw new IllegalStateException("Request ID conflicts with an existing archive message");
            }
            return Optional.empty();
        }
        var draft = new ArchiveRecord(id, id, null, source, ArchiveRole.PLAYER, "", System.currentTimeMillis(),
                worldId, gameTime, 0L, List.of(), null, ArchiveEvent.spacePostForwarded(postId));
        archive.appendOrCreate(owner, stableId, worldId,
                new ArchiveCoverage(true, List.of("online_phone_space_forward")), draft);
        return Optional.of(new ArchiveTurnContext(owner, stableId, id, id, worldId, source));
    }

    private static ArchiveTurnContext recordText(MinecraftServer server, ServerPlayer player, EntityMaid maid,
            String maidStableId, String text, ArchiveSource source, ArchiveCoverage coverage) {
        requireServerThread(server);
        requirePlayerMaidScope(server, player, maid, maidStableId);

        String worldId = originWorldId(server);
        String turnId = UUID.randomUUID().toString();
        String playerMessageId = UUID.randomUUID().toString();
        ArchiveRecord draft = new ArchiveRecord(playerMessageId, turnId, null,
                source, ArchiveRole.PLAYER, text,
                System.currentTimeMillis(), worldId, player.serverLevel().getGameTime(),
                0L, List.of(), null);
        store(server).appendOrCreate(player.getUUID(), maidStableId, worldId,
                coverage, draft);
        if (source == ArchiveSource.ONLINE_PHONE_TEXT) {
            SpaceService.recordMaidLifeEvent(server, maid, player.getUUID(), maidStableId,
                    Kind.OWNER_MESSAGE, playerMessageId);
        }
        return new ArchiveTurnContext(player.getUUID(), maidStableId, turnId, playerMessageId,
                worldId, source);
    }

    /**
     * 开始一个图片 turn：先保存内容寻址 PNG，再以 image_sent 事件和 attachmentRefs
     * 创建玩家消息。caption 可为 null/空。资产先落盘而消息写失败时会留下未被引用
     * 的孤立资产，由后续迁移/清理处理，不把失败图标记为成功。
     */
    public static ArchiveTurnContext recordPlayerImage(MinecraftServer server, ServerPlayer player,
                                                        EntityMaid maid, String maidStableId,
                                                        byte[] pngBytes, String caption) {
        requireServerThread(server);
        requirePlayerMaidScope(server, player, maid, maidStableId);
        String safeCaption = caption == null ? "" : caption;
        if (safeCaption.length() > MAX_CAPTION_LENGTH) {
            throw new ArchiveException(ArchiveException.Code.VALIDATION,
                    "image caption exceeds " + MAX_CAPTION_LENGTH + " characters");
        }

        String worldId = originWorldId(server);
        String hash = new ArchiveAssetStore(store(server).root()).store(pngBytes);
        String turnId = UUID.randomUUID().toString();
        String playerMessageId = UUID.randomUUID().toString();
        ArchiveRecord draft = new ArchiveRecord(playerMessageId, turnId, null,
                ArchiveSource.ONLINE_PHONE_IMAGE, ArchiveRole.PLAYER, safeCaption,
                System.currentTimeMillis(), worldId, player.serverLevel().getGameTime(),
                0L, List.of(hash), null, ArchiveEvent.imageSent());
        store(server).appendOrCreate(player.getUUID(), maidStableId, worldId,
                ONLINE_PHONE_IMAGE_PARTIAL, draft);
        SpaceService.recordMaidLifeEvent(server, maid, player.getUUID(), maidStableId, Kind.OWNER_MESSAGE, playerMessageId);
        SpaceService.recordMaidArchiveImage(server, maid, player.getUUID(), maidStableId, playerMessageId, hash);
        return new ArchiveTurnContext(player.getUUID(), maidStableId, turnId, playerMessageId,
                worldId, ArchiveSource.ONLINE_PHONE_IMAGE);
    }

    /**
     * 记录一次已实际执行的 P→M 物品转移：玩家消息原文只保存一次（可为空），
     * 主事件只列实际接收数量。部分失败时另追加 SYSTEM 失败事件关联该玩家消息；
     * 全部失败时主事件直接标 FAILED 且数量表示未送达部分。
     */
    public static ArchiveTurnContext recordPlayerTransfer(MinecraftServer server, ServerPlayer player,
                                                           EntityMaid maid, String maidStableId,
                                                           String caption,
                                                           List<ArchiveItemSummary> receivedItems,
                                                           List<ArchiveItemSummary> failedItems,
                                                           String transferId) {
        requireServerThread(server);
        requirePlayerMaidScope(server, player, maid, maidStableId);
        String safeCaption = caption == null ? "" : caption;
        if (safeCaption.length() > MAX_CAPTION_LENGTH) {
            throw new ArchiveException(ArchiveException.Code.VALIDATION,
                    "item caption exceeds " + MAX_CAPTION_LENGTH + " characters");
        }
        List<ArchiveItemSummary> received = copySummaries(receivedItems, "receivedItems");
        List<ArchiveItemSummary> failed = copySummaries(failedItems, "failedItems");
        if (received.isEmpty() && failed.isEmpty()) {
            throw new ArchiveException(ArchiveException.Code.VALIDATION,
                    "player transfer needs at least one item fact");
        }

        ArchiveTransferOutcome outcome;
        List<ArchiveItemSummary> mainItems;
        List<ArchiveItemSummary> failureItems;
        if (received.isEmpty()) {
            outcome = ArchiveTransferOutcome.FAILED;
            mainItems = failed;
            failureItems = List.of();
        } else if (failed.isEmpty()) {
            outcome = ArchiveTransferOutcome.SUCCESS;
            mainItems = received;
            failureItems = List.of();
        } else {
            outcome = ArchiveTransferOutcome.PARTIAL;
            mainItems = received;
            failureItems = failed;
        }

        String worldId = originWorldId(server);
        String turnId = UUID.randomUUID().toString();
        String playerMessageId = UUID.randomUUID().toString();
        long gameTime = player.serverLevel().getGameTime();
        ArchiveEvent event = ArchiveEvent.itemEvent(ArchiveEventKind.ITEMS_SENT,
                ArchiveTransferDirection.PLAYER_TO_MAID, outcome, mainItems, transferId);
        ArchiveRecord draft = new ArchiveRecord(playerMessageId, turnId, null,
                ArchiveSource.ONLINE_PHONE_ITEMS, ArchiveRole.PLAYER, safeCaption,
                System.currentTimeMillis(), worldId, gameTime, 0L, List.of(), null, event);
        store(server).appendOrCreate(player.getUUID(), maidStableId, worldId,
                ArchiveCoverage.ONLINE_PHONE_ITEMS_PARTIAL, draft);
        SpaceService.recordMaidLifeEvent(server, maid, player.getUUID(), maidStableId, Kind.OWNER_MESSAGE, playerMessageId);

        if (!failureItems.isEmpty()) {
            ArchiveEvent failureEvent = ArchiveEvent.itemEvent(ArchiveEventKind.ITEMS_SENT,
                    ArchiveTransferDirection.PLAYER_TO_MAID, ArchiveTransferOutcome.FAILED,
                    failureItems, transferId);
            ArchiveRecord failureDraft = new ArchiveRecord(UUID.randomUUID().toString(), turnId,
                    playerMessageId, ArchiveSource.ONLINE_PHONE_ITEMS, ArchiveRole.SYSTEM,
                    "transfer_not_delivered", System.currentTimeMillis(), worldId, gameTime,
                    0L, List.of(), null, failureEvent);
            try {
                store(server).append(player.getUUID(), maidStableId, failureDraft);
            } catch (ArchiveException exception) {
                // 主玩家消息已经落盘；失败补充事件失败只记日志，不能回头重复玩家原话。
                LOG.log(Level.WARNING,
                        "Cannot append transfer failure event; main player message kept", exception);
            }
        }
        return new ArchiveTurnContext(player.getUUID(), maidStableId, turnId, playerMessageId,
                worldId, ArchiveSource.ONLINE_PHONE_ITEMS);
    }

    /**
     * 物品动作完成后的独立结构化事件入口（M→P 入箱/领取/丢地）。
     * 女仆可能已卸载或死亡，所以只按当前玩家 + ArchiveAccess 归属守卫，不依赖 EntityMaid；
     * 旧批次没有归档时 appendOrCreate 并声明 partial，不伪造玩家文字。
     */
    public static ArchiveRecord recordTransferEvent(MinecraftServer server, ServerPlayer player,
                                                     String maidStableId, ArchiveTurnContext turn,
                                                     ArchiveRole role, ArchiveSource source,
                                                     String text, String relatedMessageId,
                                                     ArchiveEvent event) {
        requireServerThread(server);
        if (player == null || player.serverLevel().getServer() != server) {
            throw new ArchiveException(ArchiveException.Code.OWNERSHIP,
                    "player does not belong to the target server");
        }
        String stableId = ArchiveIds.requireStableId(maidStableId, "maidStableId");
        if (!ArchiveAccess.mayRead(server, player, stableId)) {
            throw new ArchiveException(ArchiveException.Code.OWNERSHIP,
                    "player does not currently own the transfer archive scope");
        }
        if (role == null || source == null || text == null || event == null) {
            throw new ArchiveException(ArchiveException.Code.VALIDATION,
                    "transfer event role/source/text/event must not be null");
        }

        String turnId;
        String worldId;
        if (turn != null) {
            if (!player.getUUID().equals(turn.ownerUuid())
                    || !stableId.equals(turn.maidStableId())) {
                throw new ArchiveException(ArchiveException.Code.OWNERSHIP,
                        "transfer event turn does not match player/maid scope");
            }
            turnId = turn.turnId();
            worldId = turn.originWorldId();
        } else {
            turnId = UUID.randomUUID().toString();
            worldId = originWorldId(server);
        }
        if (relatedMessageId != null) {
            ArchiveRecord related = store(server)
                    .findByMessageId(player.getUUID(), stableId, relatedMessageId)
                    .orElseThrow(() -> new ArchiveException(ArchiveException.Code.NOT_FOUND,
                            "related transfer message does not exist: " + relatedMessageId));
            if (!turnId.equals(related.turnId())) {
                throw new ArchiveException(ArchiveException.Code.OWNERSHIP,
                        "related transfer message does not belong to the archive turn");
            }
        }

        ArchiveRecord draft = new ArchiveRecord(UUID.randomUUID().toString(), turnId,
                relatedMessageId, source, role, text, System.currentTimeMillis(), worldId,
                player.serverLevel().getGameTime(), 0L, List.of(), null, event);
        return store(server).appendOrCreate(player.getUUID(), stableId, worldId,
                ArchiveCoverage.ONLINE_PHONE_ITEMS_PARTIAL, draft);
    }

    private static List<ArchiveItemSummary> copySummaries(List<ArchiveItemSummary> items, String field) {
        if (items == null) {
            throw new ArchiveException(ArchiveException.Code.VALIDATION,
                    field + " must not be null");
        }
        List<ArchiveItemSummary> copy = new java.util.ArrayList<>(items.size());
        for (ArchiveItemSummary item : items) {
            if (item == null) {
                throw new ArchiveException(ArchiveException.Code.VALIDATION,
                        field + " must not contain null");
            }
            copy.add(item);
        }
        return List.copyOf(copy);
    }

    /**
     * 记录本轮回调最终文本回复。即使 sender 已离线/死亡也保留已经得到的回复，
     * 但女仆当前归属必须仍然是本轮主人。来源沿用 turn.source。
     */
    public static void recordMaidReply(MinecraftServer server, EntityMaid maid,
                                       ArchiveTurnContext turn, String maidMessageId, String replyText) {
        recordMaidReply(server, maid, turn, maidMessageId, replyText, null, null);
    }

    /**
     * 记录本轮回调最终文本回复，可选附带本次回复选中的表情资源。
     * 表情只保存资源名文本，不复制图片、不请求模型；空/null 与旧行为一致。
     */
    public static void recordMaidReply(MinecraftServer server, EntityMaid maid,
                                       ArchiveTurnContext turn, String maidMessageId, String replyText,
                                       String emoteResource) {
        recordMaidReply(server, maid, turn, maidMessageId, replyText, emoteResource, null);
    }

    /**
     * 记录最终文本回复，可选附带表情与本轮显式引用的归档消息 ID。
     * 引用只保存稳定 messageId，必须已存在于同一 owner/stable 归档，且通过
     * {@link PhoneMessageQuote#fromRecord} 的统一资格校验（真实成功物品发送事件可由
     * TOOL/SYSTEM 记录派生作者；普通工具/系统文字仍不可引用）。
     * 缺失或不可引用时显式失败，不重建归档、不跨会话查找。原 relatedMessageId 仍是本轮玩家消息。
     */
    public static void recordMaidReply(MinecraftServer server, EntityMaid maid,
                                       ArchiveTurnContext turn, String maidMessageId, String replyText,
                                       String emoteResource, String quotedMessageId) {
        requireServerThread(server);
        if (maid == null || turn == null) {
            throw new ArchiveException(ArchiveException.Code.VALIDATION,
                    "maid and archive turn must not be null");
        }
        requireMaidTurn(server, maid, turn);
        if (replyText == null || replyText.isBlank()) {
            throw new ArchiveException(ArchiveException.Code.VALIDATION,
                    "maid reply text must not be blank");
        }
        String quoteId = quotedMessageId == null ? null
                : ArchiveIds.requireToken(quotedMessageId, "quotedMessageId");
        if (quoteId != null) {
            ArchiveRecord quoted = store(server)
                    .findByMessageId(turn.ownerUuid(), turn.maidStableId(), quoteId)
                    .orElseThrow(() -> new ArchiveException(ArchiveException.Code.NOT_FOUND,
                            "quoted phone memory message does not exist: " + quoteId));
            // 唯一资格/作者派生入口：只验证，不把 DTO 内容写进归档。
            PhoneMessageQuote.fromRecord(quoted);
        }
        ArchiveEvent event = null;
        if (emoteResource != null && !emoteResource.isBlank()) {
            event = ArchiveEvent.emote(emoteResource.trim());
        }

        ArchiveRecord draft = new ArchiveRecord(maidMessageId, turn.turnId(),
                turn.playerMessageId(), turn.source(), ArchiveRole.MAID,
                replyText, System.currentTimeMillis(), turn.originWorldId(),
                maid.level().getGameTime(), 0L, List.of(), null, event, quoteId);
        store(server).append(turn.ownerUuid(), turn.maidStableId(), draft);
    }

    /**
     * 记录一次成功的识图观察。必须存在同一 turn/owner/stableId 的图片玩家消息，
     * 观察本身使用 OBSERVATION 角色和来源，不额外调用 LLM。
     */
    public static ArchiveRecord recordVisionObservation(MinecraftServer server, EntityMaid maid,
                                                         ArchiveTurnContext turn, String messageId,
                                                         String description, String site, String model) {
        requireServerThread(server);
        requireMaidTurn(server, maid, turn);
        if (description == null || description.isBlank()) {
            throw new ArchiveException(ArchiveException.Code.VALIDATION,
                    "vision observation text must not be blank");
        }
        if (description.length() > MAX_OBSERVATION_LENGTH) {
            throw new ArchiveException(ArchiveException.Code.VALIDATION,
                    "vision observation exceeds " + MAX_OBSERVATION_LENGTH + " characters");
        }
        ArchiveRecord parent = requireImageTurnParent(server, turn);
        ArchiveRecord draft = new ArchiveRecord(messageId, turn.turnId(), parent.messageId(),
                ArchiveSource.OBSERVATION, ArchiveRole.OBSERVATION, description,
                System.currentTimeMillis(), turn.originWorldId(), maid.level().getGameTime(),
                0L, List.of(), null, ArchiveEvent.visionObservation(site, model));
        return store(server).append(turn.ownerUuid(), turn.maidStableId(), draft);
    }

    /**
     * 记录识图失败。失败是 SYSTEM 状态，不写成成功观察描述，也不会触发模型调用。
     */
    public static ArchiveRecord recordVisionFailure(MinecraftServer server, EntityMaid maid,
                                                     ArchiveTurnContext turn, String messageId,
                                                     String reason, String site, String model) {
        requireServerThread(server);
        requireMaidTurn(server, maid, turn);
        if (reason == null || reason.isBlank()) {
            throw new ArchiveException(ArchiveException.Code.VALIDATION,
                    "vision failure reason must not be blank");
        }
        if (reason.length() > MAX_OBSERVATION_LENGTH) {
            throw new ArchiveException(ArchiveException.Code.VALIDATION,
                    "vision failure reason exceeds " + MAX_OBSERVATION_LENGTH + " characters");
        }
        ArchiveRecord parent = requireImageTurnParent(server, turn);
        ArchiveRecord draft = new ArchiveRecord(messageId, turn.turnId(), parent.messageId(),
                ArchiveSource.OBSERVATION, ArchiveRole.SYSTEM, reason,
                System.currentTimeMillis(), turn.originWorldId(), maid.level().getGameTime(),
                0L, List.of(), null, ArchiveEvent.visionFailed(site, model));
        return store(server).append(turn.ownerUuid(), turn.maidStableId(), draft);
    }

    /**
     * 共用的结构化事件追加路径。图片与物品事件现已接通；旧 system 注入等入口仍可能
     * 传 null turn，本轮没有做到全调用点覆盖。relatedMessageId 若存在必须属于同一 turn。
     */
    public static ArchiveRecord recordEvent(MinecraftServer server, EntityMaid maid,
                                            ArchiveTurnContext turn, String messageId,
                                            ArchiveRole role, ArchiveSource source, String text,
                                            String relatedMessageId, ArchiveEvent event) {
        requireServerThread(server);
        requireMaidTurn(server, maid, turn);
        if (role == null || source == null) {
            throw new ArchiveException(ArchiveException.Code.VALIDATION,
                    "event role and source must not be null");
        }
        if (text == null) {
            throw new ArchiveException(ArchiveException.Code.VALIDATION,
                    "event text must not be null");
        }
        if (event == null) {
            throw new ArchiveException(ArchiveException.Code.VALIDATION,
                    "structured event must not be null");
        }
        if (relatedMessageId != null) {
            ArchiveRecord related = store(server)
                    .findByMessageId(turn.ownerUuid(), turn.maidStableId(), relatedMessageId)
                    .orElseThrow(() -> new ArchiveException(ArchiveException.Code.NOT_FOUND,
                            "related archive message does not exist: " + relatedMessageId));
            if (!turn.turnId().equals(related.turnId())) {
                throw new ArchiveException(ArchiveException.Code.OWNERSHIP,
                        "related message does not belong to the archive turn");
            }
        }
        ArchiveRecord draft = new ArchiveRecord(messageId, turn.turnId(), relatedMessageId,
                source, role, text, System.currentTimeMillis(), turn.originWorldId(),
                maid.level().getGameTime(), 0L, List.of(), null, event);
        return store(server).append(turn.ownerUuid(), turn.maidStableId(), draft);
    }

    /**
     * 授权读取：hash 必须由当前 owner+stableId 会话的某条记录 attachmentRefs 引用。
     * 仅猜中 hash 不能读取其他会话的资产。
     */
    public static byte[] readAsset(MinecraftServer server, ServerPlayer player, EntityMaid maid,
                                   String maidStableId, String assetHash) {
        requireServerThread(server);
        requirePlayerMaidScope(server, player, maid, maidStableId);
        return readAsset(server, player.getUUID(), maidStableId, assetHash);
    }

    public static byte[] readAsset(MinecraftServer server, UUID ownerUuid, String maidStableId,
                                   String assetHash) {
        requireServerThread(server);
        if (ownerUuid == null) {
            throw new ArchiveException(ArchiveException.Code.VALIDATION, "ownerUuid must not be null");
        }
        String owner = ArchiveIds.requireCanonicalUuid(ownerUuid.toString(), "ownerUuid");
        String stableId = ArchiveIds.requireStableId(maidStableId, "maidStableId");
        String hash = ArchiveAssetStore.requireHash(assetHash);
        ArchiveSnapshot snapshot = store(server).load(ownerUuid, stableId)
                .orElseThrow(() -> new ArchiveException(ArchiveException.Code.NOT_FOUND,
                        "archive does not exist for asset read: owner=" + owner + ", maid=" + stableId));
        boolean referenced = snapshot.records().stream()
                .anyMatch(record -> record.attachmentRefs().contains(hash));
        if (!referenced) {
            throw new ArchiveException(ArchiveException.Code.OWNERSHIP,
                    "asset is not referenced by the current archive scope: " + hash);
        }
        return new ArchiveAssetStore(store(server).root()).read(hash);
    }

    /** 列出当前会话快照引用的资产 hash，供后续迁移打包；缺档返回空列表。 */
    public static List<String> referencedAssets(MinecraftServer server, UUID ownerUuid,
                                                 String maidStableId) {
        requireServerThread(server);
        return store(server).load(ownerUuid, maidStableId)
                .map(ArchiveAssetStore::referencedHashes)
                .orElse(List.of());
    }

    private static ArchiveRecord requireImageTurnParent(MinecraftServer server,
                                                        ArchiveTurnContext turn) {
        ArchiveRecord parent = store(server)
                .findByMessageId(turn.ownerUuid(), turn.maidStableId(), turn.playerMessageId())
                .orElseThrow(() -> new ArchiveException(ArchiveException.Code.NOT_FOUND,
                        "image archive turn has no player message"));
        if (!turn.turnId().equals(parent.turnId())
                || parent.role() != ArchiveRole.PLAYER
                || parent.source() != ArchiveSource.ONLINE_PHONE_IMAGE
                || turn.source() != ArchiveSource.ONLINE_PHONE_IMAGE
                || !turn.originWorldId().equals(parent.originWorldId())
                || parent.event() == null
                || parent.event().kind() != ArchiveEventKind.IMAGE_SENT
                || parent.attachmentRefs().isEmpty()) {
            throw new ArchiveException(ArchiveException.Code.OWNERSHIP,
                    "vision event parent does not belong to the expected image turn");
        }
        return parent;
    }

    public static ArchivePage query(MinecraftServer server, UUID ownerUuid, String maidStableId,
                                    int offset, int limit, ArchiveRole role, String keyword) {
        return store(server).query(ownerUuid, maidStableId, offset, limit, role, keyword);
    }

    /**
     * 手机回忆检索：与 {@link #query} 同一套 store/分页，但关键词可命中正文、
     * 真实物品/媒体结构化事实和标签别名；不改旧 query 的纯文本语义。
     */
    public static ArchivePage queryMemory(MinecraftServer server, UUID ownerUuid, String maidStableId,
                                          int offset, int limit, ArchiveRole role, String keyword) {
        return store(server).queryMemory(ownerUuid, maidStableId, offset, limit, role, keyword);
    }

    public static Optional<ArchiveRecord> findByMessageId(MinecraftServer server, UUID ownerUuid,
                                                          String maidStableId, String messageId) {
        return store(server).findByMessageId(ownerUuid, maidStableId, messageId);
    }

    public static Optional<ArchiveSnapshot> snapshot(MinecraftServer server, UUID ownerUuid,
                                                     String maidStableId) {
        return store(server).load(ownerUuid, maidStableId);
    }

    public static Optional<String> exportSnapshotJson(MinecraftServer server, UUID ownerUuid,
                                                      String maidStableId) {
        return snapshot(server, ownerUuid, maidStableId).map(ArchiveSnapshot::toJson);
    }

    public static ArchiveImportResult importSnapshotJson(MinecraftServer server, String snapshotJson,
                                                         UUID targetOwnerUuid, String targetMaidStableId) {
        requireServerThread(server);
        return store(server).importSnapshot(ArchiveSnapshot.fromJson(snapshotJson),
                targetOwnerUuid, targetMaidStableId);
    }

    public static ArchiveImportResult importSnapshot(MinecraftServer server, ArchiveSnapshot snapshot,
                                                     UUID targetOwnerUuid, String targetMaidStableId) {
        return store(server).importSnapshot(snapshot, targetOwnerUuid, targetMaidStableId);
    }
}
