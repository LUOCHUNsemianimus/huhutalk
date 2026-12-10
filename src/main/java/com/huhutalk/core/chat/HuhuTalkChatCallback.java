package com.huhutalk.core.chat;

import com.huhutalk.common.chat.ChatReplyUnits;
import com.github.tartaricacid.touhoulittlemaid.ai.manager.entity.LLMCallback;
import com.github.tartaricacid.touhoulittlemaid.ai.manager.entity.MaidAIChatManager;
import com.github.tartaricacid.touhoulittlemaid.ai.manager.response.ResponseChat;
import com.github.tartaricacid.touhoulittlemaid.ai.service.llm.LLMMessage;
import com.github.tartaricacid.touhoulittlemaid.ai.service.llm.LLMClient;
import com.github.tartaricacid.touhoulittlemaid.ai.service.llm.openai.response.Message;
import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import com.google.gson.Gson;
import com.huhutalk.common.SystemText;
import com.huhutalk.common.PhoneHelper;
import com.huhutalk.common.StableIdProvider;
import com.huhutalk.common.voice.MaidSelfieFraming;
import com.huhutalk.common.voice.VoiceProtocol;
import com.huhutalk.core.archive.ArchiveException;
import com.huhutalk.core.archive.ArchiveService;
import com.huhutalk.core.archive.ArchiveSource;
import com.huhutalk.core.archive.ArchiveTurnContext;
import com.huhutalk.core.social.MaidAgreementDecision;
import com.huhutalk.core.social.MaidAgreementStore.Agreement;
import com.huhutalk.core.social.MaidLifeProfile.Kind;
import com.huhutalk.core.social.SocialModel;
import com.huhutalk.core.social.SocialPolicyStore.Status;
import com.huhutalk.core.space.SpaceService;
import com.huhutalk.integration.maid.MaidSocialModel;
import com.huhutalk.core.voice.VoiceMessageService;
import com.huhutalk.core.voice.VoiceSendIntent;
import com.huhutalk.network.S2CMaidChatErrorPacket;
import com.huhutalk.network.S2CMaidChatInfoPacket;
import com.huhutalk.network.S2CMaidChatResponsePacket;
import com.huhutalk.network.S2CMaidFramedSelfiePacket;
import com.huhutalk.network.S2CMaidSelfiePacket;
import com.huhutalk.network.S2CPhoneVoiceMessagePacket;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.neoforge.network.PacketDistributor;
import net.neoforged.neoforge.network.registration.NetworkRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.net.http.HttpRequest;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.WeakHashMap;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import java.util.concurrent.atomic.AtomicBoolean;

public class HuhuTalkChatCallback extends LLMCallback {
    private static final Logger LOGGER = LoggerFactory.getLogger("huhutalk.archive");
    /** 普通手机 LLM 回调的活动窗口；用于呼叫前的 busy gate，超时自动视为空闲。 */
    private static final long PHONE_CHAT_ACTIVITY_TTL_NANOS = TimeUnit.MINUTES.toNanos(3);
    /**
     * 普通文本已通过校验、但可能被历史压缩延后执行时的预留窗口。最长
     * {@value #PHONE_CHAT_PENDING_TTL_SECONDS} 秒，避免摘要管理器不回调时永久占住 busy gate。
     */
    private static final long PHONE_CHAT_PENDING_TTL_SECONDS = 120L;
    private static final long PHONE_CHAT_PENDING_TTL_NANOS =
            TimeUnit.SECONDS.toNanos(PHONE_CHAT_PENDING_TTL_SECONDS);
    private static final Map<UUID, PhoneChatActivity> PHONE_CHAT_ACTIVITY = new HashMap<>();
    private static final Map<UUID, PhoneChatActivity> PHONE_CHAT_PENDING = new HashMap<>();
    /**
     * Agent 目标的当前会话登记：按服务器隔离、按女仆 UUID 索引，值为每个回调独占的轻量令牌。
     * 只保存令牌而不保存回调/玩家/实体，避免跨服务器持有回调；新回调登记会自然淘汰旧令牌。
     */
    private static final Map<MinecraftServer, Map<UUID, Object>> AGENT_SESSIONS = new WeakHashMap<>();

    private final ServerPlayer sender;
    private final String stableId;
    private AutonomousChatAccounting autonomous;

    void markAutonomous(net.minecraft.server.MinecraftServer server, java.util.UUID owner,
                        com.github.tartaricacid.touhoulittlemaid.ai.service.llm.LLMSite site) {
        autonomous = new AutonomousChatAccounting(server, sender, owner, stableId, site);
    }

    public AutonomousChatAccounting autonomousAccounting() {
        return autonomous;
    }
    /** 是否「女仆悄悄话」（沉浸手机聊天）：开启时临时关闭女仆气泡，女仆回复不出现在聊天栏/头顶气泡 */
    private final boolean immersive;
    /** 在线手机归档 turn（文本或图片）；null = 旧构造入口/系统注入，不写归档。 */
    private final ArchiveTurnContext archiveTurn;
    /** 女仆回复归档 messageId 在构造时生成并复用，避免重复 onSuccess 写多份。 */
    private final String archiveReplyMessageId;
    private final AtomicBoolean archiveReplySubmitted = new AtomicBoolean(false);
    /** 本回调至多一条语音意图；工具只挂意图，最终成功后才由主线程消费。 */
    private final VoiceSendIntent voiceIntent = new VoiceSendIntent();
    private final AtomicBoolean voiceSubmitted = new AtomicBoolean(false);
    /**
     * 女仆自拍意图。默认关闭：只有 {@link MaidChatHandler} 的真实普通手机在线入口
     * 调用 {@link #enableMaidSelfie()} 后才可挂；系统注入/语音通话保持拒绝。
     */
    private boolean maidSelfieEnabled;
    private boolean maidSelfieAttached;
    private boolean maidSelfieConsumed;
    private boolean maidSelfieCancelled;
    /** 本轮已挂上的取景与滚转增量；仅在 {@link #attachMaidSelfieIntent} 内一次性写入。 */
    private MaidSelfieFraming maidSelfieFraming = MaidSelfieFraming.PORTRAIT;
    private int maidSelfieRoll;
    /**
     * Agent 目标的普通手机文本能力标记。只有 {@link MaidChatHandler} 的真实普通在线手机
     * 文本入口会调用 {@link #enableAgentGoal(String)} 并附上本轮玩家原话；语音、图片、
     * 系统注入和其他 TLM 入口保持关闭。目标是服务端状态，不随回调成功/失败创建。
     */
    private boolean agentGoalEnabled;
    private boolean protectsIronReturn;
    private boolean ironReturnAttachmentRequest;
    private String teamCargoItem;
    private boolean teamCargoAttachmentRequest;
    private String agentGoalRequestText = "";
    /** 本回调在 Agent 会话登记中的身份令牌；生命周期结束即撤销，不能跨回调复用。 */
    private final Object agentSessionToken = new Object();
    private boolean agentSessionActive;
    private boolean agentSessionClosed;
    private MinecraftServer agentSessionServer;
    private UUID agentSessionMaidId;
    /** 本次回复待附带的表情资源路径（空串=无）。由 {@link SendEmoteTool} 调用 {@link #attachEmote} 设置 */
    private String pendingEmote = "";
    /**
     * 本次回复可选附带的只读归档引用。仅本回调持有，不跨回调共享；发送/归档接线在后续步骤。
     */
    private volatile PhoneMessageQuote pendingQuote;
    /** 构造时登记了普通手机聊天活动，结束时必须只清一次。 */
    private final boolean phoneChatActivityRegistered;
    private final UUID forwardedPostId;
    private final boolean privateOwnerText;
    private boolean agreementWriteClaimed;
    private Agreement agreementDraft;
    private final MaidAgreementDecision agreementDecision = new MaidAgreementDecision();
    private Optional<SocialModel> agreementFallback = Optional.empty();
    private final AtomicBoolean privateReplyFinished = new AtomicBoolean();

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

    /**
     * 子类入口：{@code subagents=true} 时不创建 TLM 世界等待气泡，也不登记普通手机
     * 聊天活动。实时语音通话使用该入口，避免在世界里出现电话 thinking 泡。
     */
    protected HuhuTalkChatCallback(MaidAIChatManager chatManager, List<LLMMessage> messages,
                                   ServerPlayer sender, String stableId, boolean immersive,
                                   ArchiveTurnContext archiveTurn, boolean subagents) {
        this(chatManager, messages, sender, stableId, immersive, archiveTurn, subagents, null, false);
    }

    static HuhuTalkChatCallback privateReply(MaidAIChatManager manager, List<LLMMessage> messages,
                                              ServerPlayer sender, String stableId, ArchiveTurnContext turn, UUID postId) {
        return new HuhuTalkChatCallback(manager, messages, sender, stableId, true, turn, false, postId, false);
    }

    static HuhuTalkChatCallback privateOwnerText(MaidAIChatManager manager, List<LLMMessage> messages,
                                                ServerPlayer sender, String stableId, ArchiveTurnContext turn) {
        return new HuhuTalkChatCallback(manager, messages, sender, stableId, true, turn, false, null, true);
    }

    private HuhuTalkChatCallback(MaidAIChatManager chatManager, List<LLMMessage> messages,
                                ServerPlayer sender, String stableId, boolean immersive,
                                ArchiveTurnContext archiveTurn, boolean subagents, UUID forwardedPostId,
                                boolean privateOwnerText) {
        super(chatManager, messages, subagents || forwardedPostId != null || privateOwnerText);
        this.privateOwnerText = privateOwnerText;
        this.sender = sender;
        this.stableId = stableId;
        this.immersive = immersive;
        this.archiveTurn = archiveTurn;
        this.archiveReplyMessageId = archiveTurn == null ? "" : UUID.randomUUID().toString();
        this.forwardedPostId = forwardedPostId;
        this.needAddTools = forwardedPostId == null;
        this.phoneChatActivityRegistered = !subagents;
        if (phoneChatActivityRegistered) {
            markPhoneChatActive(chatManager.getMaid());
        }
    }

    /** 普通手机聊天返回 false；实时语音通话回调覆盖为 true。 */
    public boolean isVoiceCall() {
        return false;
    }

    /**
     * 该女仆当前是否有普通手机 LLM 回调进行中。只看有超时兜底的本地活动计数，
     * 不改造全站聊天事件；用于 DIAL 与普通文本的互斥 busy gate。
     */
    public static synchronized boolean isPhoneChatActive(EntityMaid maid) {
        if (maid == null) {
            return false;
        }
        long now = System.nanoTime();
        purgeExpired(PHONE_CHAT_ACTIVITY, now, PHONE_CHAT_ACTIVITY_TTL_NANOS);
        purgeExpired(PHONE_CHAT_PENDING, now, PHONE_CHAT_PENDING_TTL_NANOS);
        UUID maidId = maid.getUUID();
        PhoneChatActivity activity = PHONE_CHAT_ACTIVITY.get(maidId);
        PhoneChatActivity pending = PHONE_CHAT_PENDING.get(maidId);
        return (activity != null && activity.count > 0)
                || (pending != null && pending.count > 0);
    }

    private static void purgeExpired(Map<UUID, PhoneChatActivity> map, long now, long ttlNanos) {
        Iterator<Map.Entry<UUID, PhoneChatActivity>> iterator = map.entrySet().iterator();
        while (iterator.hasNext()) {
            Map.Entry<UUID, PhoneChatActivity> entry = iterator.next();
            if (now - entry.getValue().refreshedNanos > ttlNanos) {
                iterator.remove();
            }
        }
    }

    /**
     * 普通文本入口在可能被压缩管理器延期之前占用一个有时限的 busy 预留。
     * 回调构造时会先登记真实活动，再由调用方释放本预留。
     */
    static synchronized PendingReservation reservePhoneChat(EntityMaid maid) {
        Objects.requireNonNull(maid, "maid");
        PhoneChatActivity pending = PHONE_CHAT_PENDING.computeIfAbsent(
                maid.getUUID(), ignored -> new PhoneChatActivity());
        pending.count++;
        pending.refreshedNanos = System.nanoTime();
        return new PendingReservation(maid.getUUID());
    }

    private static synchronized void releasePhoneChatPending(UUID maidId) {
        PhoneChatActivity pending = PHONE_CHAT_PENDING.get(maidId);
        if (pending == null) {
            return;
        }
        pending.count = Math.max(0, pending.count - 1);
        pending.refreshedNanos = System.nanoTime();
        if (pending.count == 0) {
            PHONE_CHAT_PENDING.remove(maidId);
        }
    }

    /** 一次性 busy 预留；重复释放安全，超时由 {@link #isPhoneChatActive} 自动清理。 */
    static final class PendingReservation implements AutoCloseable {
        private final UUID maidId;
        private boolean released;

        private PendingReservation(UUID maidId) {
            this.maidId = maidId;
        }

        void release() {
            if (released) {
                return;
            }
            released = true;
            releasePhoneChatPending(maidId);
        }

        @Override
        public void close() {
            release();
        }
    }

    /**
     * 构造后立刻发现派生调用失败时使用：撤销真实活动计数与语音意图，
     * 避免普通聊天 busy gate 悬挂。
     */
    void abandon() {
        if (autonomous != null) autonomous.finish();
        clearPhoneChatActivity();
        voiceIntent.cancel();
        cancelMaidSelfieIntent();
        revokeAgentSession();
    }

    private static synchronized void markPhoneChatActive(EntityMaid maid) {
        if (maid == null) {
            return;
        }
        PhoneChatActivity activity = PHONE_CHAT_ACTIVITY.computeIfAbsent(
                maid.getUUID(), ignored -> new PhoneChatActivity());
        activity.count++;
        activity.refreshedNanos = System.nanoTime();
    }

    private void clearPhoneChatActivity() {
        if (!phoneChatActivityRegistered) {
            return;
        }
        EntityMaid maid = getMaid();
        if (maid == null) {
            return;
        }
        synchronized (HuhuTalkChatCallback.class) {
            PhoneChatActivity activity = PHONE_CHAT_ACTIVITY.get(maid.getUUID());
            if (activity == null) {
                return;
            }
            activity.count = Math.max(0, activity.count - 1);
            activity.refreshedNanos = System.nanoTime();
            if (activity.count == 0) {
                PHONE_CHAT_ACTIVITY.remove(maid.getUUID());
            }
        }
    }

    private static final class PhoneChatActivity {
        private int count;
        private long refreshedNanos;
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

    /**
     * 挂上本轮语音意图。工具调用只做纯内存状态变更，不读盘、不合成、不访问世界；
     * 真正的语音投递在 {@link #onSuccess} 后由服务端主线程完成。
     */
    public VoiceSendIntent.AttachResult attachVoiceIntent(String text) {
        return voiceIntent.attach(text);
    }

    /**
     * 兼容重载：挂上本轮语音意图及可选风格 instruction。旧单 text 调用保持等价于
     * 空 instruction。
     */
    public VoiceSendIntent.AttachResult attachVoiceIntent(String text, String instruction) {
        return voiceIntent.attach(text, instruction);
    }

    /** 工具挂自拍意图的一次性结果。 */
    public enum SelfieIntentResult {
        /** 首次挂上；最终成功后才会派发一次。 */
        ATTACHED,
        /** 本轮已经挂过，重复调用不重复执行。 */
        DUPLICATE,
        /** 当前不是真实普通手机在线聊天轮，或本轮已结束/已取消。 */
        REJECTED
    }

    /**
     * 仅由真实普通手机在线聊天入口显式启用。构造入口保持默认关闭，
     * 因此系统注入、离线播报与实时语音通话都不会悄悄获得自拍能力。
     */
    public synchronized void enableMaidSelfie() {
        this.maidSelfieEnabled = true;
    }

    /**
     * 工具调用只登记意图：不读盘、不访问世界、不发送网络包。
     * 同轮重复调用返回 {@link SelfieIntentResult#DUPLICATE}，保证只执行一次。
     */
    public synchronized SelfieIntentResult attachMaidSelfieIntent() {
        return attachMaidSelfieIntent(MaidSelfieFraming.PORTRAIT, 0);
    }

    /**
     * 带取景/滚转的挂意图重载。服务端入口再次限制模式与 roll 范围；
     * 未知模式由工具层拒绝，不会走到这里被静默替换。
     */
    public synchronized SelfieIntentResult attachMaidSelfieIntent(MaidSelfieFraming framing, int roll) {
        if (!maidSelfieEnabled || isVoiceCall() || maidSelfieCancelled || maidSelfieConsumed) {
            return SelfieIntentResult.REJECTED;
        }
        if (maidSelfieAttached) {
            return SelfieIntentResult.DUPLICATE;
        }
        this.maidSelfieFraming = framing == null ? MaidSelfieFraming.PORTRAIT : framing;
        this.maidSelfieRoll = MaidSelfieFraming.clampRoll(roll);
        maidSelfieAttached = true;
        return SelfieIntentResult.ATTACHED;
    }

    /** 最终成功时只取走一次；失败/取消后恒为 false。 */
    private synchronized boolean consumeMaidSelfieIntent() {
        if (!maidSelfieAttached || maidSelfieCancelled || maidSelfieConsumed) {
            return false;
        }
        maidSelfieConsumed = true;
        return true;
    }

    private synchronized void cancelMaidSelfieIntent() {
        maidSelfieCancelled = true;
    }

    synchronized void protectIronReturn(boolean attachmentRequest) {
        protectsIronReturn = true;
        ironReturnAttachmentRequest = attachmentRequest;
    }

    public synchronized boolean blocksOrdinaryItemSend(net.minecraft.world.item.Item item) {
        return ironReturnAttachmentRequest || teamCargoAttachmentRequest
                || (protectsIronReturn && item == net.minecraft.world.item.Items.IRON_INGOT)
                || (teamCargoItem != null && teamCargoItem.equals(
                        net.minecraft.core.registries.BuiltInRegistries.ITEM.getKey(item).toString()));
    }

    synchronized void protectTeamCargo(String item, boolean attachmentRequest) {
        teamCargoItem = item;
        teamCargoAttachmentRequest = attachmentRequest;
    }

    /**
     * 仅由真实普通手机在线文本入口显式启用 Agent 目标能力，并附上本轮玩家原话。
     * 构造入口保持默认关闭，因此语音通话、图片聊天、系统注入和 TLM 其他入口都不会
     * 悄悄获得建立目标的能力。原话只在本回调内保存，不写历史、不截断（长度由工具校验）。
     */
    public synchronized void enableAgentGoal(String playerRequestText) {
        if (agentSessionClosed) {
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

    public final boolean isPrivateOwnerText() {
        return privateOwnerText;
    }

    boolean claimAgreementWrite() {
        if (agreementWriteClaimed) return false;
        agreementWriteClaimed = true;
        return true;
    }

    void prepareAgreementDecision() {
        if (!privateOwnerText || archiveTurn == null || archiveTurn.source() != ArchiveSource.ONLINE_PHONE_TEXT) return;
        try {
            var agreements = SpaceService.privateAgreements(sender, getMaid(), stableId);
            if (agreements == null) return;
            agreementDraft = agreements.activeDraft(sender, getMaid(), archiveTurn);
            if (agreementDraft == null) return;
            agreementFallback = MaidSocialModel.agreementDecision(getMaid());
            messages.add(messages.size() - 1, LLMMessage.systemChat(getMaid(), """
                    A verified private agreement draft is active. Before replying, call
                    huhutalk_record_private_agreement exactly once with either confirm or noop for the draft.
                    For confirm, omit item, metric and goal so the verified draft is reused.
                    After the tool result, reply normally using the result as the agreement status.
                    """ + MaidAgreementDecision.RULE));
        } catch (IOException failure) {
            LOGGER.warn("Could not prepare private draft decision for maid {}", stableId, failure);
        }
    }

    Agreement agreementDraft() {
        return agreementDraft;
    }

    boolean claimDraftDecision() {
        return agreementDecision.claim();
    }

    private void completePrivateReply(MinecraftServer server, ResponseChat responseChat) {
        if (responseChat != null && responseChat.getChatText() != null && !responseChat.getChatText().isBlank()
                && canDeliverPrivateText(server) && isAgentGoalEnabled() && agreementFallback.isPresent()) {
            try {
                var agreements = SpaceService.privateAgreements(sender, getMaid(), stableId);
                if (agreements != null && agreementDraft.equals(agreements.activeDraft(sender, getMaid(), archiveTurn))) {
                    String ownerText = getAgentGoalRequestText();
                    String draftFacts = new Gson().toJson(Map.of("item", agreementDraft.item(),
                            "goal", agreementDraft.goal(), "metric", agreementDraft.metric()));
                    var recovery = agreementDecision.recover(agreementFallback.get(), draftFacts, ownerText);
                    if (recovery.isPresent()) {
                        recovery.get().whenComplete((reply, failure) -> server.execute(() -> {
                            try {
                                if (failure != null) {
                                    LOGGER.warn("Private agreement classification failed for maid {}", stableId, failure);
                                } else if (reply.status() != Status.SUCCEEDED) {
                                    LOGGER.warn("Private agreement classification ended for maid {} ({})", stableId, reply.result());
                                } else if (canDeliverPrivateText(server)) {
                                    MaidAgreementDecision.confirmation(reply, ownerText).ifPresent(terms ->
                                            runWithActiveAgentSession(() ->
                                                    MaidAgreementTool.confirmDraft(this, terms)));
                                }
                            } finally {
                                completeSuccess(responseChat);
                            }
                        }));
                        return;
                    }
                }
            } catch (IOException failure) {
                LOGGER.warn("Could not recheck private draft for maid {}", stableId, failure);
            }
        }
        completeSuccess(responseChat);
    }

    @Override
    public LLMCallback addToolResult(String result, String callId) {
        if (!privateOwnerText) return super.addToolResult(result, callId);
        if (!isOnServerThread()) throw new IllegalStateException("Private tool result requires the server thread");
        messages.add(LLMMessage.toolChat(getMaid(), result, callId));
        return this;
    }

    @Override
    public void refreshWaitingChatBubble(String text) {
        if (!privateOwnerText) super.refreshWaitingChatBubble(text);
    }

    @Override
    public void refreshWaitingChatBubble(net.minecraft.network.chat.Component text) {
        if (!privateOwnerText) super.refreshWaitingChatBubble(text);
    }

    private boolean canDeliverPrivateText(MinecraftServer server) {
        return server.getPlayerList().getPlayer(sender.getUUID()) == sender && sender.isAlive()
                && getMaid().isAlive() && !getMaid().isRemoved() && getMaid().isOwnedBy(sender)
                && PhoneHelper.hasPhone(getMaid());
    }

    @Override
    public void onSuccess(ResponseChat responseChat) {
        if (autonomous != null && !autonomous.finish()) return;
        if (forwardedPostId != null) {
            if (privateReplyFinished.compareAndSet(false, true)) completeForwardedPost(responseChat.getChatText());
            return;
        }
        if (privateOwnerText && !privateReplyFinished.compareAndSet(false, true)) return;
        if (agreementDraft != null && sender.getServer() != null) {
            var server = sender.getServer();
            server.execute(() -> completePrivateReply(server, responseChat));
            return;
        }
        completeSuccess(responseChat);
    }

    private static java.util.List<ChatReplyUnits.Unit> privateUnits(String raw) {
        var object = ChatReplyUnits.object(raw);
        return object == null ? java.util.List.of() : ChatReplyUnits.decode(object.get("messages"),
                ChatReplyUnits.PRIVATE_TEXT_LIMIT, SendEmoteTool::resourceForEmotion);
    }

    private static String legacyPrivateText(String raw) {
        var object = ChatReplyUnits.object(raw);
        if (object == null) return raw;
        String legacy = ChatReplyUnits.string(object, "text");
        return legacy == null || legacy.isBlank() ? raw : legacy;
    }

    private void completeSuccess(ResponseChat responseChat) {
        clearPhoneChatActivity();
        revokeAgentSession();
        if (privateOwnerText && (responseChat == null || responseChat.getChatText() == null
                || responseChat.getChatText().isBlank())) {
            if (sender.getServer() != null) sender.getServer().submit(this::closePhoneSource);
            return;
        }
        // 气泡抑制已由 ImmersiveBubbleController 在聊天发起时处理（覆盖整个回复周期 + 全局生效），
        // 这里无需再临时关气泡。
        if (!privateOwnerText) super.onSuccess(responseChat);

        // 注意：这里【不】关闭手机来源窗口。
        // 窗口需要覆盖"思考 + 逐条打字显示"整段，而逐条显示是纯客户端行为（节拍由玩家的
        // 「每字耗时 / 单句上限」决定），服务端无从得知何时播完。因此改由客户端在最后一条
        // 短句落屏后回执 C2SPhoneTypingDonePacket，服务端再关闭窗口 → 动画放下手机。
        // 服务端 tick 仍有超时兜底，防止客户端异常导致窗口悬挂。

        String rawReply = responseChat.getChatText();
        var units = privateOwnerText ? privateUnits(rawReply) : java.util.List.<ChatReplyUnits.Unit>of();
        String transcript = ChatReplyUnits.transcript(units);
        String replyText = units.isEmpty() ? (privateOwnerText ? legacyPrivateText(rawReply) : rawReply)
                : transcript.isBlank() ? "[Sticker]" : transcript;
        // 一次性捕获本次回复选中的表情与引用，归档与后续发送使用同一份事实。
        String emote = units.isEmpty() ? pendingEmote : "";
        PhoneMessageQuote quote = pendingQuote;

        // 归档最终回复不依赖 sender 是否在线/存活；归属变化在 service 内校验并只记归档日志。
        if (archiveTurn != null && replyText != null && !replyText.isBlank()
                && getMaid().level() instanceof ServerLevel archiveLevel) {
            if (archiveReplySubmitted.compareAndSet(false, true)) {
                MinecraftServer server = archiveLevel.getServer();
                String messageId = archiveReplyMessageId;
                server.submit(() -> {
                    if (!privateOwnerText || canDeliverPrivateText(server)) {
                        archiveReply(server, messageId, replyText, emote, quote);
                    }
                });
            }
        }

        if (sender != null && sender.isAlive() && !replyText.isBlank()) {
            if (getMaid().level() instanceof ServerLevel serverLevel) {
                MinecraftServer server = serverLevel.getServer();
                server.submit(() -> {
                    // 按玩家所在维度应用信号延迟：主世界满格 / 其余维度中等 / 地狱差
                    com.huhutalk.common.chat.ConversationArchive.Quote original = null;
                    if (archiveTurn != null && NetworkRegistry.hasChannel(sender.connection,
                            com.huhutalk.network.ConversationTimelinePayloads.MaidSent.TYPE.id())) {
                        try {
                            var row = com.huhutalk.integration.maid.MaidConversationArchive.quote(
                                    sender, stableId, archiveReplyMessageId);
                            original = com.huhutalk.common.chat.ConversationArchive.Quote.from(row);
                        } catch (ArchiveException | IllegalArgumentException | SecurityException unavailable) {
                            LOGGER.debug("No visible archive identity for maid reply {}", stableId, unavailable);
                        }
                    }
                    SignalDelayManager.sendDelayedReply(sender, stableId, replyText, emote, quote, original,
                            () -> (autonomous == null || autonomous.liveAfterSuccess(this))
                                    && (!privateOwnerText || canDeliverPrivateText(server)), units);
                });
            }
        }

        // 语音意图只在最终成功后消费一次；失败/取消时 onFailure 已封死，绝不会合成。
        VoiceSendIntent.Pending pendingVoice = voiceIntent.consume();
        if (pendingVoice != null && voiceSubmitted.compareAndSet(false, true)
                && sender != null && sender.server != null) {
            MinecraftServer server = sender.server;
            EntityMaid maid = getMaid();
            server.submit(() -> deliverVoice(server, sender, maid, pendingVoice));
        }

        // 女仆自拍意图同样只在最终成功后消费一次，并交回服务端主线程做资格核对与单次请求。
        if (consumeMaidSelfieIntent() && sender != null && sender.server != null) {
            MinecraftServer server = sender.server;
            EntityMaid maid = getMaid();
            MaidSelfieFraming framing = maidSelfieFraming;
            int roll = maidSelfieRoll;
            server.submit(() -> requestMaidSelfie(server, sender, maid, framing, roll));
        }
    }

    @Override
    public void onFailure(HttpRequest request, Throwable throwable, int errorCode) {
        if (autonomous != null) {
            if (!autonomous.finish()) return;
            if (AutonomousChatAccounting.isDenied(throwable)) {
                abandon();
                return;
            }
        }
        if (forwardedPostId != null) {
            if (privateReplyFinished.compareAndSet(false, true)) {
                LOGGER.warn("Private space reaction failed for maid {} (code {}, {})", stableId, errorCode,
                        throwable.getClass().getSimpleName());
                completeForwardedPost("");
            }
            return;
        }
        if (privateOwnerText && !privateReplyFinished.compareAndSet(false, true)) return;
        clearPhoneChatActivity();
        revokeAgentSession();
        // 失败轮次不允许再发送语音或自拍；consume 此后恒为 null/false。
        voiceIntent.cancel();
        cancelMaidSelfieIntent();
        if (!privateOwnerText) super.onFailure(request, throwable, errorCode);
        else LOGGER.warn("Private phone chat failed for maid {} (code {}, {})", stableId, errorCode,
                throwable.getClass().getSimpleName());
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

    @Override
    public void onFunctionCall(Message message, LLMClient client) {
        if (autonomous != null && (!autonomous.active() || !AutonomousChatAccounting.supports(client))) {
            abandon();
            return;
        }
        if (forwardedPostId != null) {
            onFailure(null, new IllegalStateException("Private space reaction returned an unexpected tool call"), 0);
        } else if (!privateOwnerText || !privateReplyFinished.get()) {
            super.onFunctionCall(message, client);
        }
    }

    @Override
    public boolean shouldCacheTokenUsage() {
        return forwardedPostId == null && super.shouldCacheTokenUsage();
    }

    private void completeForwardedPost(String reply) {
        var server = sender.getServer();
        if (server == null) {
            clearPhoneChatActivity();
            return;
        }
        server.submit(() -> {
            try {
                if (server.getPlayerList().getPlayer(sender.getUUID()) != sender || !getMaid().isAlive()
                        || !getMaid().isOwnedBy(sender)) {
                    closePhoneSource();
                    return;
                }
                if (!reply.isBlank() && SpaceService.postForMaidForward(sender, getMaid(), forwardedPostId).isPresent()) {
                    PacketDistributor.sendToPlayer(sender, new S2CMaidChatResponsePacket(stableId, reply, ""));
                    archiveReply(server, archiveReplyMessageId, reply, "", null);
                    return;
                }
                failForwardedPost();
            } catch (IOException failure) {
                LOGGER.warn("Could not recheck a forwarded post for maid {}", stableId, failure);
                failForwardedPost();
            } finally {
                clearPhoneChatActivity();
            }
        });
    }

    private void failForwardedPost() {
        closePhoneSource();
        PacketDistributor.sendToPlayer(sender, new S2CMaidChatErrorPacket(stableId,
                SystemText.of("message.huhutalk.chat.space_reaction_unavailable")));
    }

    /**
     * 服务端主线程：只排队复用 02 的受控合成入口。语音原话归档必须等 READY（真正可播放）
     * 后再写，ERROR 不得留下“已发送”原话。
     */
    private void deliverVoice(MinecraftServer server, ServerPlayer player, EntityMaid maid,
                              VoiceSendIntent.Pending pending) {
        VoiceMessageService.synthesizeMessage(player, stableId, pending.messageId(),
                pending.text(), pending.instruction(),
                response -> onVoiceResponse(server, player, maid, pending, response));
    }

    /**
     * 服务端主线程：LLM 最终成功后，重新核验连接仍属于原主人、女仆仍存活且归属主人、
     * 仍佩戴手机、stableId 匹配并与主人同维度，然后向该主人发一次有界拍摄请求。
     * 任一项失败都不进入聊天失败路径，只用既有手机提示通路告知。
     */
    private void requestMaidSelfie(MinecraftServer server, ServerPlayer owner, EntityMaid maid,
                                   MaidSelfieFraming framing, int roll) {
        if (!server.isSameThread()) {
            return;
        }
        if (owner == null || owner.getServer() != server
                || server.getPlayerList().getPlayer(owner.getUUID()) != owner
                || !owner.isAlive()) {
            LOGGER.info("[HuhuTalk/Selfie] 主人连接已失效，丢弃女仆自拍请求 stableId={}", stableId);
            return;
        }
        boolean eligible = maid != null
                && maid.isAlive()
                && !maid.isRemoved()
                && maid instanceof StableIdProvider provider
                && stableId.equals(provider.getStableId())
                && maid.isOwnedBy(owner)
                && PhoneHelper.hasPhone(maid)
                && maid.level() == owner.level();
        if (!eligible) {
            PacketDistributor.sendToPlayer(owner, new S2CMaidChatInfoPacket(stableId,
                    SystemText.of("message.huhutalk.chat.selfie_unavailable"), false));
            LOGGER.info("[HuhuTalk/Selfie] 女仆自拍资格核对失败，未发送请求 stableId={}", stableId);
            return;
        }
        MaidSelfieFraming preset = framing == null ? MaidSelfieFraming.PORTRAIT : framing;
        int safeRoll = MaidSelfieFraming.clampRoll(roll);
        if (!preset.isPortrait() || safeRoll != 0) {
            // 新通道只在此类请求时使用；没有通道时明确失败，绝不悄悄退回普通构图。
            // 合影同样只发给本轮已核验的聊天玩家；客户端以该连接的本地玩家入镜。
            if (!NetworkRegistry.hasChannel(owner.connection,
                    S2CMaidFramedSelfiePacket.TYPE.id())) {
                PacketDistributor.sendToPlayer(owner, new S2CMaidChatInfoPacket(stableId,
                        SystemText.of("message.huhutalk.chat.selfie_unavailable"), false));
                LOGGER.info("[HuhuTalk/Selfie] 客户端不支持取景自拍，未发送请求 stableId={}", stableId);
                return;
            }
            PacketDistributor.sendToPlayer(owner, new S2CMaidFramedSelfiePacket(
                    stableId, maid.getId(), maid.getUUID(), preset.id(), safeRoll));
            LOGGER.info("[HuhuTalk/Selfie] 已发送取景自拍请求 stableId={} entityId={} framing={} roll={}",
                    stableId, maid.getId(), preset.id(), safeRoll);
            return;
        }
        // 旧无参调用继续走旧 packet，旧 wire 不变。
        PacketDistributor.sendToPlayer(owner,
                new S2CMaidSelfiePacket(stableId, maid.getId(), maid.getUUID()));
        LOGGER.info("[HuhuTalk/Selfie] 已向主人发送女仆自拍请求 stableId={} entityId={}",
                stableId, maid.getId());
    }

    /** 只有持久化 READY 才归档原话并投递独立语音包；ERROR 只发固定可翻译失败提示。 */
    private void onVoiceResponse(MinecraftServer server, ServerPlayer player, EntityMaid maid,
                                 VoiceSendIntent.Pending pending,
                                 VoiceProtocol.Response response) {
        if (player.getServer() != server
                || server.getPlayerList().getPlayer(player.getUUID()) != player) {
            return;
        }
        switch (response.status()) {
            case READY -> {
                if (archiveTurn != null && maid != null) {
                    try {
                        ArchiveService.recordMaidReply(server, maid, archiveTurn,
                                pending.messageId(), pending.text());
                        SpaceService.recordMaidLifeEvent(server, maid, archiveTurn.ownerUuid(),
                                archiveTurn.maidStableId(), Kind.MAID_REPLY, pending.messageId());
                    } catch (ArchiveException exception) {
                        // 归档失败不挡语音投递；只记录固定类别。
                        LOGGER.error("[HuhuTalk] 语音原话归档失败 turnId={}",
                                archiveTurn.turnId(), exception);
                    }
                }
                PacketDistributor.sendToPlayer(player,
                        new S2CPhoneVoiceMessagePacket(response.toJson(), false));
            }
            case ERROR -> PacketDistributor.sendToPlayer(player,
                    new S2CMaidChatErrorPacket(stableId,
                            SystemText.of("message.huhutalk.chat.voice_synthesis_failed")));
            default -> {
                // GENERATING/CHUNK 都不代表已送达；这里既不报成功也不播放。
            }
        }
    }

    private void archiveReply(MinecraftServer server, String messageId, String replyText, String emote,
                              PhoneMessageQuote quote) {
        try {
            ArchiveService.recordMaidReply(server, getMaid(), archiveTurn, messageId, replyText,
                    emote, quote == null ? null : quote.messageId());
            SpaceService.recordMaidLifeEvent(server, getMaid(), archiveTurn.ownerUuid(),
                    archiveTurn.maidStableId(), Kind.MAID_REPLY, messageId);
        } catch (ArchiveException exception) {
            // 只限捕获归档错误：不改变原聊天/LLM 错误处理，也不阻断回复发送。
            LOGGER.error("[HuhuTalk] 在线手机女仆回复归档失败 turnId={}",
                    archiveTurn.turnId(), exception);
        }
    }

    /** 关闭该女仆的手机来源窗口（幂等）。用 {@code asEntity()} + instanceof 取实体，避免依赖具体实现。 */
    private void closePhoneSource() {
        EntityMaid maid = (getMaid().asEntity() instanceof EntityMaid m) ? m : null;
        if (maid != null) {
            PhoneChatSourceController.close(maid);
        }
    }
}
