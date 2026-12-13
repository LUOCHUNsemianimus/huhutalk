package com.huhutalk.core.chat;

import com.huhutalk.common.chat.ChatReplyUnits;

import com.github.tartaricacid.touhoulittlemaid.ai.manager.entity.LLMCallback;
import com.github.tartaricacid.touhoulittlemaid.ai.manager.entity.MaidAIChatManager;
import com.github.tartaricacid.touhoulittlemaid.ai.manager.response.ResponseChat;
import com.github.tartaricacid.touhoulittlemaid.ai.service.llm.LLMMessage;
import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import com.huhutalk.common.SystemText;
import com.huhutalk.common.PhoneHelper;
import com.huhutalk.network.S2CMaidChatResponsePacket;
import com.huhutalk.core.voice.VoiceSendIntent;
import com.huhutalk.core.voice.VoiceMessageService;
import com.huhutalk.network.S2CPhoneVoiceMessagePacket;
import com.huhutalk.core.archive.ArchiveException;
import com.huhutalk.core.archive.ArchiveService;
import com.huhutalk.core.archive.ArchiveTurnContext;
import com.huhutalk.core.archive.ArchiveSource;
import com.huhutalk.core.social.MaidAgreementDecision;
import com.huhutalk.core.social.MaidAgreementStore.Agreement;
import com.huhutalk.core.social.SocialPolicyStore.Status;
import com.huhutalk.core.social.MaidLifeProfile.Kind;
import com.huhutalk.core.space.SpaceService;
import com.huhutalk.integration.maid.MaidSocialModel;
import java.io.IOException;
import com.huhutalk.network.S2CMaidChatErrorPacket;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import com.huhutalk.network.transport.PacketDistributor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.net.http.HttpRequest;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.WeakHashMap;
import java.util.function.Supplier;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

public class HuhuTalkChatCallback extends LLMCallback {
    private static final Map<MinecraftServer, Map<UUID, Object>> AGENT_SESSIONS = new WeakHashMap<>();
    private final Object agentSessionToken = new Object();
    private boolean agentGoalEnabled;
    private boolean agentSessionActive;
    private boolean agentSessionClosed;
    private MinecraftServer agentSessionServer;
    private UUID agentSessionMaidId;
    private String agentGoalRequestText = "";

    private static final Logger LOGGER = LoggerFactory.getLogger("huhutalk.archive");

    private static final Occupancy PHONE_CHAT = new Occupancy();
    private static final long PENDING_TTL = TimeUnit.SECONDS.toNanos(120);
    private static final long ACTIVE_TTL = TimeUnit.MINUTES.toNanos(3);

    private final PendingReservation activity;
    private final ServerPlayer sender;
    private final String stableId;
    /** 是否「女仆悄悄话」（沉浸手机聊天）：开启时临时关闭女仆气泡，女仆回复不出现在聊天栏/头顶气泡 */
    private final boolean immersive;
    private final boolean privateOwnerText;
    private final MaidAgreementDecision agreementDecision = new MaidAgreementDecision();
    private final AtomicBoolean agreementReplyStarted = new AtomicBoolean();
    private Agreement agreementDraft;
    private MaidSocialModel.DirectDecision agreementModel;
    private UUID forwardedPostId;

    void recheckForwardedPost(UUID postId) {
        this.forwardedPostId = postId;
    }
    private final VoiceSendIntent voiceIntent = new VoiceSendIntent();

    public VoiceSendIntent.AttachResult attachVoiceIntent(String text, String instruction) {
        return sender == null || archiveTurn == null ? VoiceSendIntent.AttachResult.REJECTED
                : voiceIntent.attach(text, instruction);
    }
    /** 在线手机归档 turn（文本或图片）；null = 旧构造入口/系统注入，不写归档。 */
    private final ArchiveTurnContext archiveTurn;
    /** 女仆回复归档 messageId 在构造时生成并复用，避免重复 onSuccess 写多份。 */
    private final String archiveReplyMessageId;
    private final AtomicBoolean archiveReplySubmitted = new AtomicBoolean(false);
    /** 本次回复待附带的表情资源路径（空串=无）。由 {@link SendEmoteTool} 调用 {@link #attachEmote} 设置 */
    private String pendingEmote = "";
    /**
     * 本次回复可选附带的只读归档引用。仅本回调持有，不跨回调共享；发送/归档接线在后续步骤。
     */
    private volatile PhoneMessageQuote pendingQuote;

    public HuhuTalkChatCallback(MaidAIChatManager chatManager, List<LLMMessage> messages,
                                ServerPlayer sender, String stableId) {
        this(chatManager, messages, sender, stableId, false);
    }

    public HuhuTalkChatCallback(MaidAIChatManager chatManager, List<LLMMessage> messages,
                                ServerPlayer sender, String stableId, boolean immersive) {
        this(chatManager, messages, sender, stableId, immersive, null);
    }

    /**
     * 兼容重载：archiveTurn 非空时才把本回调最终文本回复写入会话归档。
     * 原构造器保持委托 archiveTurn=null，系统注入仍走原调用。
     */
    public HuhuTalkChatCallback(MaidAIChatManager chatManager, List<LLMMessage> messages,
                                ServerPlayer sender, String stableId, boolean immersive,
                                ArchiveTurnContext archiveTurn) {
        this(chatManager, messages, sender, stableId, immersive, archiveTurn, false);
    }

    HuhuTalkChatCallback(MaidAIChatManager chatManager, List<LLMMessage> messages,
                         ServerPlayer sender, String stableId, boolean immersive,
                         ArchiveTurnContext archiveTurn, boolean privateOwnerText) {
        super(chatManager, messages);
        this.privateOwnerText = privateOwnerText;
        this.sender = sender;
        this.stableId = stableId;
        this.immersive = immersive;
        this.archiveTurn = archiveTurn;
        this.archiveReplyMessageId = archiveTurn == null ? "" : UUID.randomUUID().toString();
        this.needAddTools = true;
        this.activity = getClass() == HuhuTalkChatCallback.class
                ? PHONE_CHAT.reserve(chatManager.getMaid().getUUID(), System.nanoTime(), ACTIVE_TTL)
                : null;
    }

    private static final java.util.regex.Pattern SELFIE_REQUEST = java.util.regex.Pattern.compile(
            "(?iu)(?:^(?:please\\s+)?(?:take|send|snap|show)\\b.{0,40}\\b(?:selfie|photo|picture)\\b"
                    + "|\\b(?:could|can|would|will) you\\s+(?:please\\s+)?(?:take|send|snap|show)\\b"
                    + ".{0,40}\\b(?:selfie|photo|picture)\\b"
                    + "|(?:\\u8bf7|\\u5e2e\\u6211|\\u7ed9\\u6211|\\u6765|\\u53ef\\u4ee5|\\u80fd\\u4e0d\\u80fd|\\u4e00\\u8d77)"
                    + ".{0,10}(?:\\u62cd\\u7167|\\u5408\\u5f71|\\u81ea\\u62cd)|^(?:\\u62cd|\\u53d1)"
                    + ".{0,8}(?:\\u81ea\\u62cd|\\u5f20\\u7167)|^\\u5408\\u5f71)");
    private static final java.util.regex.Pattern SELFIE_NEGATION = java.util.regex.Pattern.compile(
            "(?iu)\\b(?:don['’]t|do not|never|no need to)\\b|\\u4e0d\\u8981|\\u4e0d\\u7528|\\u4e0d\\u5fc5|\\u522b\\u62cd|\\u522b\\u53d1");

    private boolean selfieAllowed;
    private SelfieIntent selfieIntent;
    private ServerLevel selfieLevel;
    private long selfieDeadline;

    synchronized void allowSelfie(String text) {
        selfieAllowed = text != null && SELFIE_REQUEST.matcher(text.strip()).find()
                && !SELFIE_NEGATION.matcher(text).find();
        if (selfieAllowed) {
            selfieLevel = sender.serverLevel();
            selfieDeadline = System.nanoTime() + ACTIVE_TTL;
        }
    }

    synchronized boolean queueSelfie(com.huhutalk.common.voice.MaidSelfieFraming framing, int roll) {
        if (!selfieAllowed || selfieIntent != null || !privateOwnerText || archiveTurn == null
                || System.nanoTime() - selfieDeadline >= 0) return false;
        selfieIntent = new SelfieIntent(framing, roll);
        return true;
    }

    private synchronized SelfieIntent closeSelfie() {
        selfieAllowed = false;
        var intent = selfieIntent;
        selfieIntent = null;
        return intent;
    }

    private record SelfieIntent(com.huhutalk.common.voice.MaidSelfieFraming framing, int roll) {}

    private java.util.UUID publicationRequestId;

    void setPublicationRequestId(java.util.UUID requestId) {
        publicationRequestId = requestId;
    }

    java.util.UUID publicationRequestId() {
        return publicationRequestId;
    }

    boolean isPrivateOwnerText() {
        return privateOwnerText;
    }

    boolean canUseAgreement() {
        return isAuthenticatedOwnerText();
    }

    boolean isAuthenticatedOwnerText() {
        var server = sender.getServer();
        return privateOwnerText && archiveTurn != null && archiveTurn.source() == ArchiveSource.ONLINE_PHONE_TEXT
                && sender.getUUID().equals(archiveTurn.ownerUuid()) && stableId.equals(archiveTurn.maidStableId())
                && server != null && server.isSameThread() && CommentMaidSpaceTool.eligible(this);
    }

    Agreement agreementDraft() {
        return agreementDraft;
    }

    boolean claimAgreementDecision() {
        return agreementDecision.claim();
    }

    void prepareAgreementDecision(List<LLMMessage> messages) {
        runWithActiveAgentSession(() -> {
            if (!canUseAgreement()) return false;
            try {
                var agreements = SpaceService.privateAgreements(sender, getMaid(), stableId);
                if (agreements == null) return false;
                appendAgreementContext(messages, agreements.context(sender, getMaid(), stableId));
                agreementDraft = agreements.draft(sender, getMaid(), archiveTurn);
                if (agreementDraft != null) {
                    agreementModel = MaidSocialModel.directDecision(getMaid()).orElse(null);
                    appendAgreementContext(messages, """
                            A verified draft is available. Before replying, call huhutalk_record_private_agreement
                            once with confirm or noop. Omit the item, metric and goal to confirm this draft.
                            Base your reply on the tool result.
                            """ + MaidAgreementDecision.RULE);
                }
            } catch (IOException failure) {
                LOGGER.warn("Could not read private agreement for maid {}", stableId, failure);
                appendAgreementContext(messages, "Agreement data is unavailable. Never infer progress.");
            }
            return true;
        });
    }

    private void appendAgreementContext(List<LLMMessage> messages, String text) {
        ChatRequestContext.appendSystemBeforeLastUser(messages, text, getMaid().level().getGameTime());
    }

    private void completeAgreementReply(MinecraftServer server, ResponseChat response) {
        if (canUseAgreement() && agreementModel != null
                && MaidSocialModel.directDecision(getMaid()).filter(agreementModel::equals).isPresent()
                && response != null && response.getChatText() != null && !response.getChatText().isBlank()) {
            try {
                var agreements = SpaceService.privateAgreements(sender, getMaid(), stableId);
                if (agreements != null && agreementDraft.equals(agreements.draft(sender, getMaid(), archiveTurn))) {
                    String request = getAgentGoalRequestText();
                    String draft = new com.google.gson.Gson().toJson(Map.of("item", agreementDraft.item(),
                            "metric", agreementDraft.metric(), "goal", agreementDraft.goal()));
                    var recovery = agreementDecision.recover(agreementModel.model(), draft, request);
                    if (recovery.isPresent()) {
                        recovery.get().whenComplete((reply, failure) -> server.execute(() -> {
                            try {
                                if (failure != null) {
                                    LOGGER.warn("Private agreement classification failed for maid {}", stableId, failure);
                                } else if (reply.status() != Status.SUCCEEDED) {
                                    LOGGER.warn("Private agreement classification ended for maid {} ({})", stableId, reply.result());
                                } else if (canUseAgreement()) {
                                    MaidAgreementDecision.confirmation(reply, request).ifPresent(terms ->
                                            runWithActiveAgentSession(() -> MaidAgreementTool.confirmDraft(this, terms)));
                                }
                            } finally {
                                completeSuccess(response);
                            }
                        }));
                        return;
                    }
                }
            } catch (IOException failure) {
                LOGGER.warn("Could not verify private agreement draft for maid {}", stableId, failure);
            }
        }
        completeSuccess(response);
    }

    public boolean isVoiceCall() {
        return false;
    }

    public synchronized void enableAgentGoal(String playerRequestText) {
        if (agentSessionClosed || !privateOwnerText || isVoiceCall()) {
            return;
        }
        this.agentGoalEnabled = true;
        this.agentGoalRequestText = playerRequestText == null ? "" : playerRequestText;
        if (agentSessionActive) {
            return;
        }
        MinecraftServer server = sender == null ? null : sender.getServer();
        EntityMaid maid = getMaid();
        if (server == null || maid == null) {
            return;
        }
        this.agentSessionServer = server;
        this.agentSessionMaidId = maid.getUUID();
        synchronized (AGENT_SESSIONS) {
            AGENT_SESSIONS.computeIfAbsent(server, ignored -> new HashMap<>())
                    .put(agentSessionMaidId, agentSessionToken);
        }
        this.agentSessionActive = true;
    }

    /**
     * 当前回调是否仍是该服务器/女仆对应的活跃普通手机文本会话。除能力标记外还核对
     * 回调登记令牌，因此上一个回调在 onSuccess/onFailure/abandon 之后不能继续调用工具，
     * 也不能读取或取消新回调建立的目标。
     */
    public synchronized boolean isAgentGoalEnabled() {
        return isAgentGoalEnabledLocked();
    }

    private boolean isAgentGoalEnabledLocked() {
        if (!agentGoalEnabled || agentSessionClosed || isVoiceCall()
                || !agentSessionActive || agentSessionServer == null || agentSessionMaidId == null) {
            return false;
        }
        synchronized (AGENT_SESSIONS) {
            Map<UUID, Object> sessions = AGENT_SESSIONS.get(agentSessionServer);
            return sessions != null && sessions.get(agentSessionMaidId) == agentSessionToken;
        }
    }

    /**
     * 在回调身份仍有效时，于本回调监视器内执行一段有界同步操作。撤销、替换和启用
     * 都使用同一把回调锁：终止请求要么在操作开始前完成（操作被拒绝），要么等待已经
     * 进入临界区的工具结束。操作不得发网络请求、跨 tick 持锁或等待异步模型结果，
     * 并应自行再次校验服务器线程、在线主人、女仆和手机等状态。
     *
     * @return 操作结果；回调已撤销、已结束或已被新回调替换时为空
     */
    public synchronized <T> Optional<T> runWithActiveAgentSession(Supplier<T> operation) {
        Objects.requireNonNull(operation, "operation");
        if (!isAgentGoalEnabledLocked()) {
            return Optional.empty();
        }
        return Optional.of(operation.get());
    }

    synchronized <T> Optional<T> runWithActiveAlbumSession(Supplier<T> operation) {
        if (sender == null || archiveTurn == null || agentSessionClosed || isVoiceCall()
                || activity == null || !activity.isActive(System.nanoTime())) {
            return Optional.empty();
        }
        if (archiveTurn.source() != ArchiveSource.ONLINE_PHONE_IMAGE && !isAuthenticatedOwnerText()) {
            return Optional.empty();
        }
        return Optional.of(operation.get());
    }

    /** 结束本回调的 Agent 能力；只有登记仍指向本回调令牌时才移除，旧回调不会撤销新回调。 */
    private synchronized void revokeAgentSession() {
        if (!agentSessionActive) {
            agentSessionClosed = true;
            return;
        }
        agentSessionActive = false;
        agentSessionClosed = true;
        MinecraftServer server = agentSessionServer;
        UUID maidId = agentSessionMaidId;
        Object token = agentSessionToken;
        if (server == null || maidId == null) {
            return;
        }
        synchronized (AGENT_SESSIONS) {
            Map<UUID, Object> sessions = AGENT_SESSIONS.get(server);
            if (sessions != null && sessions.get(maidId) == token) {
                sessions.remove(maidId);
                if (sessions.isEmpty()) {
                    AGENT_SESSIONS.remove(server);
                }
            }
        }
    }

    /** 停服时丢弃该服务器的全部 Agent 会话令牌；不接触实体、世界或回调链。 */
    public static void onServerStopping(MinecraftServer server) {
        if (server == null) {
            return;
        }
        synchronized (AGENT_SESSIONS) {
            AGENT_SESSIONS.remove(server);
        }
    }

    /** 本轮真实玩家原话；未启用 Agent 目标时为空串。 */
    public synchronized String getAgentGoalRequestText() {
        return agentGoalRequestText;
    }

    public static boolean isPhoneChatActive(EntityMaid maid) {
        return maid != null && PHONE_CHAT.isActive(maid.getUUID(), System.nanoTime());
    }

    static PendingReservation reservePhoneChat(EntityMaid maid) {
        return PHONE_CHAT.reserve(maid.getUUID(), System.nanoTime(), PENDING_TTL);
    }

    void dispatch(Runnable submit) {
        try {
            submit.run();
        } catch (RuntimeException | Error failure) {
            closeSelfie();
            releaseActivity();
            throw failure;
        }
    }

    private void releaseActivity() {
        revokeAgentSession();
        if (activity != null) {
            activity.close();
        }
    }

    static final class Occupancy {
        private final Map<PendingReservation, Entry> entries = new HashMap<>();

        synchronized PendingReservation reserve(UUID maidId, long now, long ttl) {
            purgeExpired(now);
            PendingReservation reservation = new PendingReservation(this);
            entries.put(reservation, new Entry(maidId, now + ttl));
            return reservation;
        }

        synchronized boolean isActive(UUID maidId, long now) {
            purgeExpired(now);
            return entries.values().stream().anyMatch(entry -> entry.maidId().equals(maidId));
        }

        private synchronized boolean isActive(PendingReservation reservation, long now) {
            purgeExpired(now);
            return entries.containsKey(reservation);
        }

        private void purgeExpired(long now) {
            entries.values().removeIf(entry -> now - entry.deadline() >= 0);
        }

        private synchronized void release(PendingReservation reservation) {
            entries.remove(reservation);
        }

        private record Entry(UUID maidId, long deadline) {}
    }

    static final class PendingReservation implements AutoCloseable {
        private final Occupancy occupancy;

        private PendingReservation(Occupancy occupancy) {
            this.occupancy = occupancy;
        }

        private boolean isActive(long now) {
            return occupancy.isActive(this, now);
        }

        @Override
        public void close() {
            occupancy.release(this);
        }
    }

    /** 把一张表情挂到本次回复上（表情作为文本回复的附件，客户端同组显示） */
    public void attachEmote(String emotePath) {
        this.pendingEmote = emotePath == null ? "" : emotePath;
    }

    /** 挂上一条已经验证来源的只读引用；同一回调后挂的引用覆盖先前的。 */
    public void attachQuote(PhoneMessageQuote quote) {
        this.pendingQuote = quote;
    }

    /** 当前回调待发送的引用；没有时为 null。 */
    public PhoneMessageQuote getQuote() {
        return pendingQuote;
    }

    /** 清掉本回调的引用，避免失败的 quote 尝试沿用旧结果。 */
    public void clearQuote() {
        this.pendingQuote = null;
    }

    /** 触发本次聊天的主人（ServerPlayer）。 */
    public ServerPlayer getSender() {
        return sender;
    }

    /** 本会话女仆的 stableId。 */
    public String getStableId() {
        return stableId;
    }

    /** 当前聊天轮次的归档上下文；系统注入/旧构造入口为 null。 */
    public ArchiveTurnContext getArchiveTurn() {
        return archiveTurn;
    }

    @Override
    public void onSuccess(ResponseChat responseChat) {
        if (agreementDraft != null && sender.getServer() != null) {
            var server = sender.getServer();
            if (agreementReplyStarted.compareAndSet(false, true)) {
                server.execute(() -> completeAgreementReply(server, responseChat));
            }
            return;
        }
        completeSuccess(responseChat);
    }

    private void completeSuccess(ResponseChat responseChat) {
        releaseActivity();
        // 气泡抑制已由 ImmersiveBubbleController 在聊天发起时处理（覆盖整个回复周期 + 全局生效），
        // 这里无需再临时关气泡。
        String raw = responseChat == null ? null : responseChat.getChatText();
        if (privateOwnerText && (raw == null || raw.isBlank())) {
            onFailure(null, new IllegalStateException("Empty private chat reply"),
                    com.github.tartaricacid.touhoulittlemaid.ai.service.ErrorCode.CHAT_TEXT_IS_EMPTY);
            return;
        }
        var object = privateOwnerText ? ChatReplyUnits.object(raw) : null;
        var units = object == null ? List.<ChatReplyUnits.Unit>of()
                : ChatReplyUnits.decode(object.get("messages"), ChatReplyUnits.PRIVATE_TEXT_LIMIT,
                        SendEmoteTool::resourceForEmotion);
        String legacy = object == null ? null : ChatReplyUnits.string(object, "text");
        String transcript = ChatReplyUnits.transcript(units);
        String replyText = units.isEmpty() ? (legacy == null || legacy.isBlank() ? raw : legacy)
                : (transcript.isBlank() ? "[Sticker]" : transcript);
        if (!privateOwnerText) {
            super.onSuccess(responseChat);
        }
        var selfie = closeSelfie();
        var voice = voiceIntent.consume();
        if (voice != null && sender.getServer() != null) {
            var server = sender.getServer();
            server.execute(() -> deliverVoice(server, voice));
        }

        // 注意：这里【不】关闭手机来源窗口。
        // 窗口需要覆盖"思考 + 逐条打字显示"整段，而逐条显示是纯客户端行为（节拍由玩家的
        // 「每字耗时 / 单句上限」决定），服务端无从得知何时播完。因此改由客户端在最后一条
        // 短句落屏后回执 C2SPhoneTypingDonePacket，服务端再关闭窗口 → 动画放下手机。
        // 服务端 tick 仍有超时兜底，防止客户端异常导致窗口悬挂。

        // 一次性捕获本次回复选中的表情与引用，归档与后续发送使用同一份事实。
        String emote = units.isEmpty() ? pendingEmote : "";
        PhoneMessageQuote quote = pendingQuote;

        if (replyText == null || replyText.isBlank()
                || !(getMaid().level() instanceof ServerLevel serverLevel)) return;
        MinecraftServer server = serverLevel.getServer();
        server.submit(() -> {
            if (privateOwnerText && !canDeliverPrivateText(server)) return;
            com.huhutalk.common.chat.ConversationArchive.Quote original = null;
            if (archiveTurn != null && archiveReplySubmitted.compareAndSet(false, true)) {
                original = archiveReply(server, archiveReplyMessageId, replyText, emote, quote);
            }
            if (sender == null || !sender.isAlive()) return;
            boolean ownerBound = original != null;
            SignalDelayManager.sendDelayedReply(sender,
                    new S2CMaidChatResponsePacket(stableId, replyText, emote, quote, units), original,
                    () -> (!ownerBound || isArchiveRecipient(server))
                            && (!privateOwnerText || canDeliverPrivateText(server)),
                    selfie == null ? null : () -> {
                        if (sender.level() == selfieLevel && System.nanoTime() - selfieDeadline < 0
                                && canDeliverPrivateText(server)) {
                            com.huhutalk.integration.maid.MaidSpacePublishing.request(
                                    sender, getMaid(), stableId, selfie.framing(), selfie.roll(), false);
                        }
                    });
        });
    }

    private boolean isArchiveRecipient(MinecraftServer server) {
        return sender != null && archiveTurn.ownerUuid().equals(sender.getUUID())
                && stableId.equals(archiveTurn.maidStableId()) && getMaid().isOwnedBy(sender)
                && server.getPlayerList().getPlayer(sender.getUUID()) == sender;
    }

    private boolean canDeliverPrivateText(MinecraftServer server) {
        if (server.getPlayerList().getPlayer(sender.getUUID()) != sender || !sender.isAlive()
                || !getMaid().isAlive() || getMaid().isRemoved() || !getMaid().isOwnedBy(sender)
                || !PhoneHelper.hasPhone(getMaid())) return false;
        if (forwardedPostId == null) return true;
        try {
            return com.huhutalk.core.space.SpaceService.canReadMaidForward(sender, stableId, forwardedPostId);
        } catch (java.io.IOException failure) {
            LOGGER.warn("Could not recheck forwarded post for maid {}", stableId, failure);
            return false;
        }
    }

    @Override
    public void onFailure(HttpRequest request, Throwable throwable, int errorCode) {
        releaseActivity();
        closeSelfie();
        voiceIntent.cancel();
        super.onFailure(request, throwable, errorCode);
        // 失败没有回复可显示，不会再有客户端回执 → 立即关闭窗口，避免动画卡在持机状态
        closePhoneSource();
        if (sender != null && sender.isAlive()) {
            if (getMaid().level() instanceof ServerLevel serverLevel) {
                serverLevel.getServer().submit(() -> {
                    // 通用「聊天失败」模板 + 解包后的原异常详情；不吞详情、不改异常处理
                    PacketDistributor.sendToPlayer(sender,
                            new S2CMaidChatErrorPacket(stableId,
                                    SystemText.of("message.huhutalk.chat.chat_failed",
                                            SystemText.errorDetail(throwable))));
                });
            }
        }
    }

    private com.huhutalk.common.chat.ConversationArchive.Quote archiveReply(MinecraftServer server, String messageId, String replyText, String emote,
                              PhoneMessageQuote quote) {
        try {
            ArchiveService.recordMaidReply(server, getMaid(), archiveTurn, messageId, replyText,
                    emote, quote == null ? null : quote.messageId());
            SpaceService.recordMaidLifeEvent(server, getMaid(), archiveTurn.ownerUuid(),
                    archiveTurn.maidStableId(), Kind.MAID_REPLY, messageId);
            if (isArchiveRecipient(server)) {
                return ArchiveService.findByMessageId(server, archiveTurn.ownerUuid(), stableId, messageId)
                        .map(record -> com.huhutalk.integration.maid.MaidConversationArchive
                                .replyIdentity(sender, stableId, record)).orElse(null);
            }
        } catch (ArchiveException exception) {
            // 只限捕获归档错误：不改变原聊天/LLM 错误处理，也不阻断回复发送。
            LOGGER.error("[HuhuTalk] 在线手机女仆回复归档失败 turnId={}",
                    archiveTurn.turnId(), exception);
        }
        return null;
    }

    /** 关闭该女仆的手机来源窗口（幂等）。用 {@code asEntity()} + instanceof 取实体，避免依赖具体实现。 */
    private void deliverVoice(MinecraftServer server, VoiceSendIntent.Pending pending) {
        if (sender.getServer() != server || server.getPlayerList().getPlayer(sender.getUUID()) != sender) return;
        VoiceMessageService.synthesizeMessage(sender, stableId, pending.messageId(), pending.text(),
                pending.instruction(), result -> {
                    if (sender.getServer() != server || server.getPlayerList().getPlayer(sender.getUUID()) != sender) return;
                    switch (result.status()) {
                        case READY -> {
                            try {
                                ArchiveService.recordMaidReply(server, getMaid(), archiveTurn,
                                        pending.messageId(), pending.text());
                                SpaceService.recordMaidLifeEvent(server, getMaid(), archiveTurn.ownerUuid(),
                                        archiveTurn.maidStableId(), Kind.MAID_REPLY, pending.messageId());
                            } catch (ArchiveException failure) {
                                LOGGER.warn("Could not archive maid voice message {}", pending.messageId(), failure);
                            }
                            PacketDistributor.sendToPlayer(sender, new S2CPhoneVoiceMessagePacket(result.toJson(), false));
                        }
                        case ERROR -> PacketDistributor.sendToPlayer(sender, new S2CMaidChatErrorPacket(stableId,
                                SystemText.of("message.huhutalk.chat.voice_synthesis_failed")));
                        default -> { }
                    }
                });
    }

    private void closePhoneSource() {
        EntityMaid maid = (getMaid().asEntity() instanceof EntityMaid m) ? m : null;
        if (maid != null) {
            PhoneChatSourceController.close(maid);
        }
    }
}
