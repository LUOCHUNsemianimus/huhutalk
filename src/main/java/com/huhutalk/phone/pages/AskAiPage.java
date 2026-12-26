package com.huhutalk.phone.pages;

import com.huhutalk.HuhuTalk;
import com.huhutalk.api.phone.ui.PhonePage;
import com.huhutalk.api.phone.ui.PhoneShapes;
import com.huhutalk.api.phone.ui.PhoneText;
import com.huhutalk.api.phone.ui.PhoneTextArea;
import com.huhutalk.api.phone.ui.PhoneTextInput;
import com.huhutalk.client.assist.AskAiClient;
import com.huhutalk.client.assist.AskAiConversationStore;
import com.huhutalk.client.assist.AskAiGroupDirectory;
import com.huhutalk.client.assist.AskAiGroupSettingsRead;
import com.huhutalk.client.assist.AskAiMaidDirectory;
import com.huhutalk.client.assist.AskAiMaidSettingsRead;
import com.huhutalk.client.assist.AskAiMaidVoiceRead;
import com.huhutalk.client.assist.AskAiManualSources;
import com.huhutalk.client.assist.AskAiSettingKnowledge;
import com.huhutalk.client.render.DesktopIconTexture;
import com.huhutalk.client.social.SocialSettingsClient;
import com.huhutalk.client.social.SocialSettingsClient.Session;
import com.huhutalk.client.voice.VoiceSettingsClient;
import com.huhutalk.client.space.SpaceClient;
import com.huhutalk.client.settings.HuhuTalkClientSettings;
import com.huhutalk.core.social.SocialPolicyStore.Activity;
import com.huhutalk.core.social.SocialPolicyStore.Interaction;
import com.huhutalk.network.GroupChatPayloads;
import com.huhutalk.network.GroupTextSchedulingPayloads;
import com.huhutalk.network.SocialSettingsPayloads;
import com.huhutalk.network.SocialSettingsPayloads.Receipt;
import com.huhutalk.network.SocialSettingsPayloads.Snapshot;
import com.huhutalk.network.SpaceLikeSettingsPayloads;
import com.huhutalk.network.SpaceInteractionTimingPayloads;
import com.huhutalk.network.SpaceParticipationPayloads;
import com.huhutalk.common.space.SpaceModels.ParticipationMode;
import com.huhutalk.common.assist.AskAiNamedTarget;
import com.huhutalk.common.assist.HelpCatalog;
import com.huhutalk.integration.maid.MaidModPresence;
import com.huhutalk.phone.PhoneOverlay;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.FormattedCharSequence;
import net.minecraft.world.entity.player.Player;
import net.neoforged.fml.ModList;
import net.neoforged.neoforge.network.PacketDistributor;
import org.lwjgl.glfw.GLFW;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import com.huhutalk.network.GroupRepairPayloads.Topic;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/**
 * Player-facing help and the local DeepSeek connection form, shown as a conversation.
 *
 * <p>Completed exchanges and the current pending question render as left/right bubbles above a
 * pinned bottom composer. The composer reuses the shared multiline {@link PhoneTextArea}; the
 * page only owns layout and the explicit send/cancel controls.</p>
 */
public final class AskAiPage extends PhonePage {
    private boolean lookupAllowed;

    private void toggleLookup() {
        lookupAllowed = !lookupAllowed;
        PhoneOverlay.requestRedraw();
    }

    private static final String PREFIX = "gui.huhutalk.ask_ai.";

    static final ResourceLocation ICON = ResourceLocation.fromNamespaceAndPath(HuhuTalk.MOD_ID, "textures/icon/ask_ai.png");

    /** Gap above and below the pinned composer, in unscaled phone pixels. */
    private static final int COMPOSER_GAP_PX = 5;
    /** Bubble corner radius, in unscaled phone pixels. */
    private static final int BUBBLE_RADIUS_PX = 5;
    /** 桌面群名预检逐页发送的最小间隔；与群列表回执的既有节奏一致。 */
    private static final long DIRECTORY_SEND_GAP_NANOS = TimeUnit.MILLISECONDS.toNanos(200);

    private record Action(int x, int y, int width, int height, Runnable perform) {}

    private final PhoneTextArea composer = new PhoneTextArea()
            .maxLength(AskAiConversationStore.MAX_QUESTION_LENGTH)
            .visibleLines(2);
    private final PhoneTextInput keyInput = new PhoneTextInput().masked(true).maxLength(256)
            .onCommit(this::saveKey);
    private final List<Action> actions = new ArrayList<>();
    private List<HelpCatalog.Topic> topics = List.of();
    private CompletableFuture<AskAiClient.Reply> pending;
    private List<AskAiClient.Turn> history = List.of();
    private AskAiSession.Topic memory;
    private long generation;
    private boolean sessionMenu;
    private boolean toolsOpen, shortcutsOpen;
    private Topic initialDiagnosis, diagnosticTopic;
    private GroupRepairPage diagnosis;

    // Page-local only. Never add reports, setting values or review actions to model history.
    private record LocalCard(int after, String heading, String detail, String button, Runnable review, LocalSettingChange change) {}
    private final List<LocalCard> localCards = new ArrayList<>();
    private AutonomyGuide.Result autonomyGuide;

    static boolean inlineEnabled() { return modernAssistant(); }

    static AskAiPage diagnose(UUID group, Topic topic) {
        var page = forGroup(group.toString());
        page.initialDiagnosis = topic;
        return page;
    }

    GroupRepairPage activeDiagnosis() {
        return current() && attached() && inlineEnabled() && Session.current().equals(groupSession) ? diagnosis : null;
    }

    private void addLocal(String heading, String detail, String button, Runnable review) {
        addLocal(heading,detail,button,review,null);
    }

    private void addLocal(String heading, String detail, String button, Runnable review, LocalSettingChange change) {
        if (localCards.size() >= AskAiConversationStore.MAX_TURNS) localCards.removeFirst();
        localCards.add(new LocalCard(history.size(),heading,detail,button,review,change));
        shortcutsOpen = showExamples = toolsOpen = false;
        scrollToLatest = true;
        PhoneOverlay.requestRedraw();
    }

    private void suggest(SettingsGuide.Request request) {
        var item = request.item();
        memory.setting = item;
        String detail = SettingsGuide.tr(item.key()+".help");
        var change = LocalSettingChange.offer(request);
        if (change != null) {
            for (var card : localCards)
                if (card.change() != null && card.change().item == item) card.change().invalidate();
            addLocal(item.label(),detail,null,null,change);
            return;
        }
        Integer before = item.read();
        if (before != null) detail += "\n" + SettingsGuide.tr("before",item.format(before));
        if (request.budget() != null) {
            detail += "\n" + SettingsGuide.tr("after",GroupBudgetPage.tr(request.budget().name())+" "+request.value())
                    + "\n" + SettingsGuide.tr("budgetReview");
        } else if (request.value() != null && item.valid(request.value())) {
            detail += "\n" + (request.value().equals(before) ? SettingsGuide.tr("same")
                    : SettingsGuide.tr("after",item.format(request.value())) + "\n" + tr("not_applied"));
        }
        addLocal(item.label(),detail,request.value() == null ? "details_local" : "review_local",
                () -> PhoneOverlay.pushPage(new SettingsGuidePage(request)));
    }

    private void checkDiagnosis() {
        if (diagnosis == null) return;
        if (activeDiagnosis() == null) {
            diagnosis.onClose();
            diagnosis = null;
            return;
        }
        diagnosis.tick();
        if (diagnosis.waiting()) return;
        Topic topic = diagnosticTopic;
        String summary = diagnosis.summary();
        diagnosis.onClose();
        diagnosis = null;
        addLocal(GroupRepairPage.tr(topic.name()),summary,"details_group",
                () -> PhoneOverlay.pushPage(new GroupRepairPage(UUID.fromString(groupId),null,topic)));
    }

    private void beginDiagnosis(Topic topic) {
        if (!attached() || busy() || !current()) return;
        if (groupId.isEmpty()) {
            GroupChatPage.openRepairPicker(topic,true);
            return;
        }
        if (!Session.current().equals(groupSession)) { status = "settings_unavailable"; return; }
        pendingQuestion = status = "";
        diagnosticTopic = topic;
        diagnosis = new GroupRepairPage(UUID.fromString(groupId),null,topic);
        diagnosis.readFor(this);
        scrollToLatest = true;
        PhoneOverlay.requestRedraw();
    }

    private Session opened;

    private boolean attached() {
        var session = AskAiSession.client();
        return opened != null && opened.equals(Session.current()) && generation == session.generation()
                && memory == session.topic(scopeKey());
    }

    private void resetContext(boolean fresh) {
        if (busy() || !current() || !attached()) return;
        lookupAllowed = false;
        var session = AskAiSession.client();
        if (fresh) session.start(scopeKey());
        else session.clear();
        GroupFollowUp.clear();
        topics = List.of();
        showSources = showSettings = false;
        connectionStatus = "";
        quickSetupNeedsKey = false;
        onClose();
        onOpen();
        sessionMenu = false;
        status = fresh ? "session_started" : "session_cleared";
        scrollToLatest = false;
        setScrollOffset(0);
        PhoneOverlay.requestRedraw();
    }

    private void resume(String scope) {
        if (!current() || busy() || !attached() || !scope.equals(AskAiSession.client().recent())) return;
        if (scope.startsWith("maid:")) PhoneOverlay.pushPage(new AskAiPage(scope.substring(5)));
        else if (scope.startsWith("group:")) PhoneOverlay.pushPage(forGroup(scope.substring(6)));
    }

    private void toggleSession() {
        sessionMenu = !sessionMenu;
        scrollToLatest = false;
        setScrollOffset(0);
        PhoneOverlay.requestRedraw();
    }
    private String conversationPlayer = "";
    private String conversationWorld = "";
    private String conversationScope = "";
    private CompletableFuture<?> reading;
    private AskAiMaidSettingsRead.Attempt maidReading;
    /** 本段女仆对话最近一次成功确认的字段意图；只用于短续问，不扩大成整套设置。 */
    private List<AskAiMaidSettingsRead.Fact> maidFactIntent = List.of();
    /** 一次语音快照尝试；与社交读取分开，只有明确音色状态问题或语音短续问才创建。 */
    private AskAiMaidVoiceRead.Attempt maidVoiceReading;
    /** 本段女仆对话最近一次成功确认的语音状态主题；与社交意图分开，只用于语音短续问。 */
    private boolean maidVoiceIntent;
    private AskAiGroupSettingsRead.Attempt groupReading;
    private long groupReadDeadline;
    /** 桌面通用问问 AI 的群名预检：一次只读目录尝试，命中后转到既有群页面。 */
    private AskAiGroupDirectory.Attempt directoryReading;
    private long directoryReadDeadline;
    private long directoryNextSendAt;
    private String directoryQuestion = "";
    /** 目录读完但无法唯一确定群时显示真实群选择入口。 */
    private boolean groupDirectoryChooser;
    /** 女仆目录失败、超出上限或无法唯一确定女仆时显示真实联系人入口。 */
    private boolean maidDirectoryChooser;
    /** 从桌面群名预检带来的首个问题；由新的群页面在本页作用域建立后提交一次。 */
    private String initialQuestion = "";
    private boolean diagnosticDraft;
    private GroupDiagnostics diagnosticRead;

    static AskAiPage forDiagnostic(String groupId) {
        var page = forGroup(groupId);
        page.diagnosticDraft = true;
        return page;
    }
    /** 本段群对话最近一次成功确认的字段意图；只用于短续问，不扩大成整套设置。 */
    private List<AskAiGroupSettingsRead.Fact> groupFactIntent = List.of();
    private String liveSettings = "";
    private String contactSettings = "";
    private final String maidId;
    private final String groupId;
    private final Session groupSession;
    private Session maidSession;
    private boolean searched;

    public AskAiPage() {
        this("");
    }

    AskAiPage(String maidId) {
        this(maidId, "");
    }

    /** Explicit group UUID keeps identically named groups in separate histories. */
    static AskAiPage forGroup(String groupId) {
        return new AskAiPage("", groupId);
    }

    /**
     * 桌面群名预检命中后转到真实群作用域。问题只有在 {@link #onOpen()} 按群 UUID 建立
     * 历史与作用域之后才提交一次，避免重复发送或把历史记到桌面通用作用域。
     */
    static AskAiPage forGroup(String groupId, String initialQuestion) {
        var page = new AskAiPage("", groupId);
        page.initialQuestion = initialQuestion == null ? "" : initialQuestion;
        return page;
    }

    /**
     * 桌面女仆名预检命中后转到稳定 ID 对应的女仆作用域。问题由 {@link #onOpen()} 在按真实
     * 女仆 ID 建立历史与作用域之后提交一次，既保留既有女仆读取授权，也不把目录带到桌面历史。
     */
    static AskAiPage forMaid(String maidId, String initialQuestion) {
        var page = new AskAiPage(maidId, "");
        page.initialQuestion = initialQuestion == null ? "" : initialQuestion;
        return page;
    }

    private AskAiPage(String maidId, String groupId) {
        this.maidId = maidId;
        this.maidSession = maidId.isEmpty() ? null : Session.current();
        this.groupId = groupId;
        this.groupSession = groupId.isEmpty() ? null : Session.current();
    }
    private boolean editingKey;
    private boolean showSettings;
    private boolean showSources;
    private boolean showExamples;
    private String connectionStatus = "";
    private String status = "";
    /** Question accepted into the pending exchange; shown on the right until an answer is stored. */
    private String pendingQuestion = "";
    private UUID quickSetupRequest;
    private long quickSetupDeadline;
    private boolean quickSetupNeedsKey;
    private boolean scrollToLatest;
    private int height;

    @Override protected String title() {
        return PhoneText.tr("gui.huhutalk.app.ask_ai");
    }

    @Override protected int contentHeight() {
        return height;
    }

    @Override public void onOpen() {
        if (!attached()) localCards.clear();
        shortcutsOpen = toolsOpen = false;
        conversationPlayer = playerKey();
        conversationWorld = AskAiConversationStore.currentWorldKey();
        conversationScope = scopeKey();
        opened = Session.current();
        var session = AskAiSession.client();
        generation = session.generation();
        memory = session.topic(conversationScope);
        sessionMenu = false;
        // 女仆/群聊上下文固定为打开页面时的连接/存档/玩家；变化后只丢弃，不退回桌面读取。
        maidSession = maidId.isEmpty() ? null : Session.current();
        maidFactIntent = memory.maid;
        maidVoiceIntent = memory.voice;
        maidVoiceReading = null;
        groupFactIntent = memory.group;
        cancelLeftoverDirectory();
        history = memory.fresh ? memory.display : AskAiConversationStore.clientStore().load(conversationPlayer, conversationWorld,
                conversationScope);
        status = "";
        pendingQuestion = "";
        composer.value("");
        searched = !history.isEmpty();
        showExamples = false;
        scrollToLatest = !history.isEmpty() || !localCards.isEmpty();
        groupDirectoryChooser = false;
        maidDirectoryChooser = false;
        // 桌面群名/女仆名预检带来问题时，先按本页作用域加载历史，再走本页正常只读流程提交一次。
        if (initialDiagnosis != null) {
            Topic topic = initialDiagnosis;
            initialDiagnosis = null;
            beginDiagnosis(topic);
        }
        if (diagnosticDraft) {
            composer.value(shippedFactLine(GroupDiagnostics.PREFIX + "question"));
            diagnosticDraft = false;
        }
        if (!initialQuestion.isBlank()) {
            String question = initialQuestion;
            initialQuestion = "";
            composer.value(question);
            ask();
        }
    }

    /** 页面重新打开前丢弃上一次未完成的目录尝试，避免旧回执改到新页面状态。 */
    private void cancelLeftoverDirectory() {
        if (directoryReading == null) return;
        AskAiGroupDirectory.cancel(directoryReading);
        directoryReading = null;
        directoryReadDeadline = 0;
        directoryNextSendAt = 0;
        directoryQuestion = "";
    }

    /** Completed exchanges for this scope, oldest first; exposed for the follow-up UI card. */
    public List<AskAiClient.Turn> messages() {
        return history;
    }

    /** Latest completed exchange, or null before the first answer. */
    public AskAiClient.Turn latestTurn() {
        return history.isEmpty() ? null : history.getLast();
    }

    @Override public void onClose() {
        lookupAllowed = false;
        autonomyGuide = null;
        for (var card : localCards) if (card.change() != null) card.change().invalidate();
        stopRequest();
        keyInput.value("");
        editingKey = false;
        liveSettings = "";
        contactSettings = "";
        maidFactIntent = List.of();
        maidVoiceIntent = false;
        maidVoiceReading = null;
        groupFactIntent = List.of();
        composer.value("");
        pendingQuestion = "";
        scrollToLatest = false;
        groupDirectoryChooser = false;
        maidDirectoryChooser = false;
        initialQuestion = "";
    }

    private static String playerKey() {
        var player = Minecraft.getInstance().player;
        return player == null ? "" : player.getUUID().toString();
    }

    private String scopeKey() {
        if (!groupId.isEmpty()) return "group:" + groupId;
        if (!maidId.isEmpty()) return "maid:" + maidId;
        return "general";
    }

    private boolean busy() {
        return diagnosis != null || diagnosticRead != null || reading != null || pending != null || groupReading != null || directoryReading != null
                || maidReading != null || maidVoiceReading != null || quickSetupRequest != null;
    }

    private void stopRequest() {
        if (diagnosis != null) {
            diagnosis.onClose();
            diagnosis = null;
            status = "cancelled";
        }
        if (diagnosticRead != null) {
            diagnosticRead = null;
            liveSettings = "";
            status = "cancelled";
        }
        if (quickSetupRequest != null) {
            // The server may already have applied the request.
            quickSetupRequest = null;
            status = "quick_setup_unknown";
        }
        if (directoryReading != null) {
            AskAiGroupDirectory.cancel(directoryReading);
            directoryReading = null;
            directoryReadDeadline = 0;
            directoryNextSendAt = 0;
            directoryQuestion = "";
            status = "cancelled";
        }
        maidReading = null;
        maidVoiceReading = null;
        if (groupReading != null) {
            groupReading = null;
            groupReadDeadline = 0;
            status = "cancelled";
        }
        if (reading != null) {
            var request = reading;
            reading = null;
            request.cancel(false);
            status = "cancelled";
        }
        if (pending != null) {
            var request = pending;
            pending = null;
            request.cancel(true);
            status = "cancelled";
        }
    }

    private void saveKey(String value) {
        keyInput.value("");
        editingKey = false;
        if (!value.isBlank()) {
            connectionStatus = AskAiClient.setKey(value) ? "" : "invalid_key";
        }
        PhoneOverlay.requestRedraw();
    }

    private void ask() {
        if (!attached()) { status = "settings_unavailable"; PhoneOverlay.requestRedraw(); return; }
        sessionMenu = false;
        if (busy()) {
            return;
        }
        String draft = composer.value();
        if (draft == null || draft.isBlank()) {
            return;
        }
        String question = AskAiClient.redact(draft.strip());
        if (question.isBlank()) {
            return;
        }
        autonomyGuide = null;
        if (AskAiUpdates.intent(question)) {
            composer.value("");
            PhoneOverlay.pushPage(new AskAiUpdates(AskAiUpdates.socialIntent(question)));
            return;
        }
        if (inlineEnabled()) {
            shortcutsOpen = showExamples = toolsOpen = editingKey = false;
            keyInput.value("");
        }
        if (maidId.isEmpty()) {
            var autonomy = AutonomyGuide.match(question, !groupId.isEmpty());
            if (autonomy != null) {
                autonomyGuide = autonomy;
                composer.value("");
                status = pendingQuestion = "";
                searched = true;
                topics = List.of();
                scrollToLatest = true;
                PhoneOverlay.requestRedraw();
                return;
            }
            if (GroupTracePage.intent(question,!groupId.isEmpty())) {
                composer.value("");
                openTrace(GroupTraceMatcher.extract(question));
                return;
            }
            var topic = GroupRepairPage.intent(question,!groupId.isEmpty());
            if (topic != null) {
                composer.value("");
                if (inlineEnabled()) {
                    status = pendingQuestion = "";
                    beginDiagnosis(topic);
                } else openRepair(topic);
                return;
            }
            var target = GroupFollowUp.current(groupId);
            if (target != null) {
                var follow = GroupFollowUp.parse(question,target.field());
                if (follow != null) {
                    openFollow(target,follow);
                    return;
                }
            }
        }
        if (groupId.isEmpty() && maidId.isEmpty()) {
            var local = SettingsGuide.parse(question);
            if (local == null && memory.setting != null) local = memory.setting.follow(question);
            if (local != null) {
                composer.value("");
                if (inlineEnabled()) {
                    status = pendingQuestion = "";
                    suggest(local);
                } else PhoneOverlay.pushPage(new SettingsGuidePage(local));
                return;
            }
        }
        if (quickSetupCommand(question)) {
            quickSetup(question);
            return;
        }
        // 只有桌面通用作用域先做本地群名/女仆名预检；群/女仆页面继续直接走各自既有流程。
        if (groupId.isEmpty() && maidId.isEmpty()) {
            boolean groupHint = wantsGroupDirectory(question);
            boolean maidHint = wantsMaidDirectory(question);
            // 同时出现群和女仆指代时先做一次本地定位：像“怎么设置群里的女仆回复”这类没有点名
            // 具体对象的通用用法直接回到原提交，不再进入澄清；只有疑似点名/不确定目标才留在本地。
            if (groupHint && maidHint) {
                if (AskAiNamedTarget.resolve(question, List.of()).state()
                        == AskAiNamedTarget.State.GENERAL) {
                    submit(question);
                    return;
                }
                beginMixedDirectory(question);
                return;
            }
            if (groupHint) {
                beginGroupDirectory(question);
                return;
            }
            if (maidHint) {
                beginMaidDirectory(question);
                return;
            }
        }
        submit(question);
    }

    private void openFollow(GroupFollowUp.Target target,GroupFollowUp.Question follow) {
        if (busy() || !current() || !maidId.isEmpty()) return;
        if (GroupFollowUp.current(groupId) != target || (!groupId.isEmpty() && !Session.current().equals(groupSession))) {
            status = "settings_unavailable";
            PhoneOverlay.requestRedraw();
            return;
        }
        composer.value("");
        PhoneOverlay.pushPage(new GroupBudgetPage(target,follow));
    }

    private void openTrace(String query) {
        if (busy() || !current() || !maidId.isEmpty()) return;
        if (groupId.isEmpty()) GroupChatPage.openTracePicker(query);
        else if (Session.current().equals(groupSession)) PhoneOverlay.pushPage(new GroupTracePage(UUID.fromString(groupId),null,query));
        else {
            status = "settings_unavailable";
            PhoneOverlay.requestRedraw();
        }
    }

    private void openRepair(com.huhutalk.network.GroupRepairPayloads.Topic topic) {
        if (busy() || !current()) return;
        if (groupId.isEmpty() && topic != null) {
            GroupChatPage.openRepairPicker(topic);
            return;
        }
        if (!groupId.isEmpty() && !Session.current().equals(groupSession)) {
            status = "settings_unavailable";
            PhoneOverlay.requestRedraw();
            return;
        }
        PhoneOverlay.pushPage(new GroupRepairPage(groupId.isEmpty() ? null : UUID.fromString(groupId),null,topic));
    }

    private static boolean quickSetupCommand(String question) {
        String command = question.replaceFirst("[.!?。！？]+$", "").strip();
        return command.equals("帮我配置") || command.equals("帮我配置群聊")
                || command.equalsIgnoreCase("help me configure") || command.equalsIgnoreCase("set up group chat");
    }

    private void quickSetup(String question) {
        if (groupId.isEmpty()) {
            composer.value("");
            GroupChatPage.openQuickSetupPicker(question);
            return;
        }
        composer.value("");
        pendingQuestion = question;
        searched = true;
        scrollToLatest = true;
        var connection = Minecraft.getInstance().getConnection();
        if (connection == null || !groupSession.equals(Session.current())
                || !net.neoforged.neoforge.network.registration.NetworkRegistry.hasChannel(connection,
                        com.huhutalk.network.GroupQuickSetupPayloads.Request.TYPE.id())
                || !net.neoforged.neoforge.network.registration.NetworkRegistry.hasChannel(connection,
                        com.huhutalk.network.GroupQuickSetupPayloads.Reply.TYPE.id())) {
            finishQuickSetup("quick_setup_unavailable");
            return;
        }
        quickSetupRequest = UUID.randomUUID();
        quickSetupDeadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(8);
        status = "quick_setup_saving";
        net.neoforged.neoforge.network.PacketDistributor.sendToServer(
                new com.huhutalk.network.GroupQuickSetupPayloads.Request(quickSetupRequest, UUID.fromString(groupId)));
        PhoneOverlay.requestRedraw();
    }

    public static void receiveQuickSetup(com.huhutalk.network.GroupQuickSetupPayloads.Reply reply) {
        if (!(PhoneOverlay.getCurrentPage() instanceof AskAiPage page) || !page.current()
                || !reply.request().equals(page.quickSetupRequest)
                || !reply.group().toString().equals(page.groupId) || !page.groupSession.equals(Session.current())) return;
        page.quickSetupNeedsKey = reply.result() == com.huhutalk.core.social.GroupChatService.QuickSetup.NEEDS_KEY
                || reply.result() == com.huhutalk.core.social.GroupChatService.QuickSetup.OTHER_SPONSOR;
        page.finishQuickSetup(switch (reply.result()) {
            case READY -> "quick_setup_ready";
            case NEEDS_KEY -> "quick_setup_needs_key";
            case OTHER_SPONSOR -> "quick_setup_other_sponsor";
            case DENIED -> "quick_setup_denied";
            case UNAVAILABLE -> "quick_setup_unknown";
        });
    }

    private void finishQuickSetup(String answer) {
        quickSetupRequest = null;
        record(new AskAiClient.Turn(pendingQuestion, tr(answer)));
        pendingQuestion = "";
        status = "";
        scrollToLatest = true;
        PhoneOverlay.requestRedraw();
    }

    /** 通过预检（或预检不再适用）后，走原有提交流程；不再重入群名预检。 */
    private void submit(String question) {
        groupDirectoryChooser = false;
        maidDirectoryChooser = false;
        var session = Session.current();
        topics = HelpCatalog.search(question);
        if (topics.isEmpty() && !groupId.isEmpty()) topics = HelpCatalog.search("group scheduling");
        if (topics.isEmpty() && !maidId.isEmpty()) topics = HelpCatalog.search("maid settings");
        searched = true;
        liveSettings = "";
        contactSettings = "";
        status = "";
        showSettings = false;
        showSources = false;
        // The accepted draft moves into the pending exchange before the composer is cleared.
        pendingQuestion = question;
        composer.value("");
        scrollToLatest = true;
        if (!maidId.isEmpty()) {
            // 女仆上下文每次都走专用 READ，不因主题词缺失跳过，也不退回桌面/通用读取。
            readMaidSettings(question, session);
            return;
        }
        if (!groupId.isEmpty()) {
            // 群聊上下文按 groupId 识别，每次都走专用只读路径；会话变化只在本地失败，
            // 不因主题词缺失跳过，也不退回桌面/通用读取。
            readGroupSettings(question, session);
            return;
        }
        if (topics.stream().anyMatch(HelpCatalog::canReadSocialStatus)) {
            status = "reading_settings";
            var request = SocialSettingsClient.request(session, "",
                    SocialSettingsPayloads.Field.READ, 0);
            reading = request;
            request.whenComplete((receipt, failure) -> {
                if (reading != request) return;
                reading = null;
                if (!session.equals(Session.current())) {
                    liveSettings = "";
                    status = "settings_unavailable";
                    PhoneOverlay.requestRedraw();
                    return;
                }
                if (failure == null && receipt.status() == SocialSettingsPayloads.Status.OK) {
                    boolean forMaid = session.equals(maidSession);
                    appendSettings(describe(receipt.snapshot(), forMaid));
                    if (!forMaid && groupId.isEmpty() && topics.getFirst().destination() == HelpCatalog.Destination.SOCIAL_OWNER
                            && topics.stream().noneMatch(topic -> topic.destination() == HelpCatalog.Destination.SPACE)) {
                        contactSettings = describeContactQuestion(receipt.snapshot(), question);
                    }
                } else {
                    appendSettings(tr("settings_unavailable"));
                }
                readSpaceParticipation(session, question);
            });
            return;
        }
        sendQuestion(question, session);
    }

    /** Re-sends the pending question after a failed or cancelled request. */
    private void retry() {
        if (busy() || pendingQuestion.isBlank()) {
            return;
        }
        composer.value(pendingQuestion);
        ask();
    }

    /**
     * 女仆上下文的专用按次读取：每次提问/续问/重试都新建回执票据并读取当前女仆设置。
     * 页面打开时的连接、存档维度或玩家变化后只丢弃，不退回桌面/通用读取。
     */
    private void readMaidSettings(String question, Session session) {
        boolean sameSession = maidSession != null && session.equals(maidSession);
        boolean channelAvailable = sameSession && AskAiMaidSettingsRead.readChannelAvailable(session);
        var attempt = AskAiMaidSettingsRead.begin(maidId, maidSession, scopeKey(), channelAvailable);
        maidReading = attempt;
        status = "reading_settings";
        var text = shippedFactsText();
        if (!channelAvailable) {
            finishMaidRead(attempt, question, null, null, text);
            return;
        }
        var request = AskAiMaidSettingsRead.request(session, maidId);
        reading = request;
        request.whenComplete((receipt, failure) -> finishMaidRead(attempt, question, receipt, failure, text));
    }

    private void finishMaidRead(AskAiMaidSettingsRead.Attempt attempt, String question,
                                Receipt receipt, Throwable failure, AskAiMaidSettingsRead.Text text) {
        // 先核对仍然是当前尝试，再变更页面状态。迟到/已取消的旧回执直接退出，
        // 不能清掉后来开始的新读取或新请求。
        var current = maidReading;
        if (current == null || current.id() != attempt.id()) {
            return;
        }
        // 这里取得的 Session 就是 accept 用来核对尝试归属的同一个对象；发送只复用它。
        var session = Session.current();
        var result = AskAiMaidSettingsRead.accept(attempt, current, session, scopeKey(),
                receipt, failure, question, text, maidFactIntent);
        if (result.outcome() == AskAiMaidSettingsRead.Outcome.LATE) {
            return;
        }
        maidReading = null;
        reading = null;
        if (result.outcome() == AskAiMaidSettingsRead.Outcome.OK) {
            // 授权成功但没有字段时清掉旧意图，避免之后的短续问把上一轮主题串过来。
            maidFactIntent = result.selected();
            if (attached()) {
                memory.maid = List.copyOf(maidFactIntent);
                memory.voice = false;
                AskAiSession.client().select(scopeKey());
            }
            liveSettings = result.facts();
            status = "";
            // 明确音色状态问题或已确认语音主题的短续问，再追加一次目标女仆的音色快照；
            // 设计与克隆等操作教学不在这里额外读取。社交读取和发送边界保持不变。
            if (AskAiMaidVoiceRead.wantsRead(question, maidVoiceIntent)) {
                readMaidVoice(question, session);
                return;
            }
            maidVoiceIntent = false;
            // 回执已由 accept 核对过页面、玩家、目标和存档会话；发送沿用同一个已核对会话。
            sendQuestion(question, session);
            return;
        }
        // 读失败/拒绝/会话丢失时只在本地显示说明并保留重试，不发送历史或上一份事实。
        maidVoiceIntent = false;
        liveSettings = "";
        status = AskAiMaidSettingsRead.statusKey(result.outcome());
        PhoneOverlay.requestRedraw();
    }

    /**
     * 女仆音色的按次只读：沿用页面打开时的连接/存档/玩家/目标作用域，通过既有
     * {@link VoiceSettingsClient#snapshot(String)} 读取；只有授权到目标女仆本人时才附加事实。
     */
    private void readMaidVoice(String question, Session session) {
        boolean sameSession = maidSession != null && session.equals(maidSession);
        boolean channelAvailable = sameSession && AskAiMaidVoiceRead.readChannelAvailable(session);
        var attempt = AskAiMaidVoiceRead.begin(maidId, maidSession, scopeKey(), channelAvailable);
        maidVoiceReading = attempt;
        status = "reading_settings";
        if (!channelAvailable) {
            finishMaidVoiceRead(attempt, question, null, null);
            return;
        }
        var request = AskAiMaidVoiceRead.request(maidId);
        reading = request;
        request.whenComplete((reply, failure) -> finishMaidVoiceRead(attempt, question, reply, failure));
    }

    private void finishMaidVoiceRead(AskAiMaidVoiceRead.Attempt attempt, String question,
                                     VoiceSettingsClient.Reply reply, Throwable failure) {
        // 先核对仍然是当前尝试，再变更页面状态；迟到/已取消的旧回执直接退出。
        var current = maidVoiceReading;
        if (current == null || current.id() != attempt.id()) {
            return;
        }
        var session = Session.current();
        var result = AskAiMaidVoiceRead.accept(attempt, current, session, scopeKey(),
                reply, failure, question, shippedVoiceFactsText());
        if (result.outcome() == AskAiMaidVoiceRead.Outcome.LATE) {
            return;
        }
        maidVoiceReading = null;
        reading = null;
        if (result.outcome() == AskAiMaidVoiceRead.Outcome.OK) {
            maidVoiceIntent = true;
            if (attached()) memory.voice = true;
            liveSettings = liveSettings.isBlank() ? result.facts()
                    : liveSettings + "\n" + result.facts();
            status = "";
            sendQuestion(question, session);
            return;
        }
        // 无权、失败、无效或会话丢失时只在本地说明并保留重试，不发送历史或平台默认数据。
        maidVoiceIntent = false;
        liveSettings = "";
        status = AskAiMaidVoiceRead.statusKey(result.outcome());
        PhoneOverlay.requestRedraw();
    }

    /**
     * 群聊上下文的专用按次只读：每次提问/续问/重试都新建回执票据，并用既有群文字调度
     * 只读请求读取当前群设置。页面打开时的连接、存档维度、玩家或页面变化后只丢弃，
     * 不退回桌面/通用读取。
     */
    private void readGroupSettings(String question, Session session) {
        boolean sameSession = groupSession != null && session.equals(groupSession);
        boolean channelAvailable = sameSession && AskAiGroupSettingsRead.readChannelAvailable(session);
        var attempt = AskAiGroupSettingsRead.begin(UUID.fromString(groupId), groupSession, scopeKey(),
                channelAvailable);
        groupReading = attempt;
        groupReadDeadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(8);
        status = "reading_settings";
        var text = shippedGroupFactsText();
        if (!channelAvailable) {
            // 会话不符或缺频道都在本地失败，不发送提问、群历史或旧事实。
            finishGroupRead(attempt, question, null, null, text);
            return;
        }
        try {
            AskAiGroupSettingsRead.request(session, attempt);
        } catch (RuntimeException failure) {
            // 发送本身就是本次读取的最后一步；失败按同一次尝试在本地收尾，不发送历史或旧事实。
            finishGroupRead(attempt, question, null, failure, text);
        }
    }

    /** 当前页面是群问问 AI 时，GroupChatPage 把群文字调度回执窄分流到这里。 */
    void receiveGroupTextScheduling(GroupTextSchedulingPayloads.Result receipt) {
        var attempt = groupReading;
        if (attempt == null) {
            return;
        }
        // 先辨认当前尝试与回执归属；其它群的迟到回执不能改变本页状态。
        if (receipt == null || !attempt.requestId().equals(receipt.id())
                || !attempt.group().equals(receipt.group())) {
            return;
        }
        // 客户端 tick 可能尚未运行；期限已到或未设置时限时按超时本地失败，不发送群历史或旧事实。
        if (groupReadDeadline == 0 || System.nanoTime() - groupReadDeadline >= 0) {
            finishGroupRead(attempt, pendingQuestion, null, null, shippedGroupFactsText());
            return;
        }
        finishGroupRead(attempt, pendingQuestion, receipt, null, shippedGroupFactsText());
    }

    /** 客户端 tick：群只读超时、以及页面打开后的会话变化都在本地失败，不发送任何旧事实。 */
    void acceptDiagnostic(com.huhutalk.network.GroupDiagnosticPayloads.Result receipt,
                          net.minecraft.world.entity.player.Player player) {
        if (diagnosticRead == null || !diagnosticRead.accept(receipt, player)) return;
        var snapshot = diagnosticRead.data();
        diagnosticRead = null;
        if (snapshot == null || !groupSession.equals(Session.current())) {
            diagnosticFailed();
            return;
        }
        // Translate only bounded facts using the shipped resources, never server text or resource packs.
        var text = shippedGroupFactsText();
        var facts = new ArrayList<String>();
        if (!liveSettings.isBlank()) facts.add(liveSettings);
        for (String key : GroupDiagnostics.facts(snapshot)) facts.add(text.tr(GroupDiagnostics.PREFIX + key));
        if ("waiting".equals(GroupDiagnostics.opening(snapshot)))
            facts.add(text.tr(GroupDiagnostics.PREFIX + "seconds", snapshot.seconds()));
        liveSettings = String.join("\n", facts);
        status = "";
        sendQuestion(pendingQuestion, groupSession);
    }

    private void diagnosticFailed() {
        diagnosticRead = null;
        liveSettings = "";
        status = "group_read_failed";
        PhoneOverlay.requestRedraw();
    }

    void tickGroupRead() {
        if (diagnosticRead != null && diagnosticRead.expired()) diagnosticFailed();
        var attempt = groupReading;
        if (attempt == null) {
            return;
        }
        if (groupSession == null || !groupSession.equals(Session.current()) || groupReadDeadline == 0
                || System.nanoTime() - groupReadDeadline >= 0) {
            finishGroupRead(attempt, pendingQuestion, null, null, shippedGroupFactsText());
        }
    }

    private void finishGroupRead(AskAiGroupSettingsRead.Attempt attempt, String question,
                                 GroupTextSchedulingPayloads.Result receipt, Throwable failure,
                                 AskAiGroupSettingsRead.Text text) {
        // 先核对仍然是当前尝试，再变更页面状态。迟到/已取消的旧回执直接退出，
        // 不能清掉后来开始的新读取或新请求。
        var current = groupReading;
        if (current == null || current.id() != attempt.id()) {
            return;
        }
        // 这里取得的 Session 就是 accept 用来核对尝试归属的同一个对象；发送只复用它。
        var session = Session.current();
        var result = AskAiGroupSettingsRead.accept(attempt, current, session, scopeKey(),
                receipt, failure, question, text, groupFactIntent);
        if (result.outcome() == AskAiGroupSettingsRead.Outcome.LATE) {
            return;
        }
        groupReading = null;
        groupReadDeadline = 0;
        if (result.outcome() == AskAiGroupSettingsRead.Outcome.OK) {
            // 授权成功但没有字段时清掉旧意图，避免之后的短续问把上一轮主题串过来。
            groupFactIntent = result.selected();
            if (attached()) {
                memory.group = List.copyOf(groupFactIntent);
                AskAiSession.client().select(scopeKey());
            }
            liveSettings = result.facts();
            if (GroupDiagnostics.requested(question) && GroupDiagnostics.supported(session)) {
                diagnosticRead = new GroupDiagnostics(UUID.fromString(groupId));
                diagnosticRead.read();
                return;
            }
            status = "";
            // 回执已由 accept 核对过页面、玩家、目标和存档会话；发送沿用同一个已核对会话。
            sendQuestion(question, session);
            return;
        }
        // 读失败/拒绝/会话丢失时只在本地显示说明并保留重试，不发送历史或上一份事实。
        liveSettings = "";
        status = AskAiGroupSettingsRead.statusKey(result.outcome());
        PhoneOverlay.requestRedraw();
    }

    // ==================== 桌面通用作用域的群名预检 ====================

    /**
     * 本地判断一次桌面提问是否需要先读取群目录。必须同时出现群/群聊指代和设置类语境；
     * 只提到一个“群”字或只问“设置在哪”的普通问题继续走原有流程，不额外读取。
     */
    private static boolean wantsGroupDirectory(String question) {
        String query = question.toLowerCase(Locale.ROOT);
        boolean groupHint = query.contains("群") || query.contains("group");
        boolean configHint = anyTerm(query, "设置", "配置", "回复", "文字", "文本", "调度",
                "setting", "settings", "config", "configuration", "reply", "replies", "text",
                "schedule", "scheduling");
        return groupHint && (configHint || GroupDiagnostics.requested(question));
    }

    private static boolean anyTerm(String query, String... terms) {
        for (String term : terms) {
            if (query.contains(term)) {
                return true;
            }
        }
        return false;
    }

    /**
     * 本地判断一次桌面提问是否需要先读取女仆目录。必须同时出现女仆指代和设置/语音类语境；
     * 只提到“女仆”或只问“音色是什么”的普通教学问题继续走原有流程，最多多读一次目录后在
     * {@link AskAiNamedTarget.State#GENERAL} 下回到原提问路径。
     */
    private static boolean wantsMaidDirectory(String question) {
        String query = question.toLowerCase(Locale.ROOT);
        boolean maidHint = query.contains("女仆") || query.contains("maid");
        boolean configHint = anyTerm(query, "设置", "配置", "回复", "文字", "社交", "权限", "分享",
                "外出", "暂停", "音色", "声音", "声线", "嗓音",
                "setting", "settings", "config", "configuration", "reply", "replies", "text",
                "social", "permission", "permissions", "sharing", "share", "outing", "pause",
                "voice", "timbre", "sound");
        return maidHint && configHint;
    }

    /**
     * 群与女仆指代同时出现时只在本地澄清，不读取任一目录，也不把问题或历史发给模型。
     * 同时保留两个真实入口：群设置选择器与联系人列表。
     */
    private void beginMixedDirectory(String question) {
        topics = List.of();
        pendingQuestion = question;
        composer.value("");
        searched = true;
        liveSettings = "";
        contactSettings = "";
        showSettings = false;
        showSources = false;
        groupDirectoryChooser = true;
        maidDirectoryChooser = true;
        scrollToLatest = true;
        status = "maid_directory_mixed";
        PhoneOverlay.requestRedraw();
    }

    private void beginGroupDirectory(String question) {
        if (directoryReading != null) {
            return;
        }
        directoryQuestion = question;
        topics = List.of();
        pendingQuestion = question;
        composer.value("");
        searched = true;
        liveSettings = "";
        contactSettings = "";
        showSettings = false;
        showSources = false;
        groupDirectoryChooser = false;
        maidDirectoryChooser = false;
        scrollToLatest = true;
        var session = Session.current();
        if (session.player() == null) {
            status = "group_directory_session_lost";
            PhoneOverlay.requestRedraw();
            return;
        }
        boolean channelAvailable = AskAiGroupDirectory.readChannelAvailable(session);
        var attempt = AskAiGroupDirectory.begin(session, scopeKey(), channelAvailable);
        directoryReading = attempt;
        long now = System.nanoTime();
        directoryReadDeadline = now + AskAiGroupDirectory.DEFAULT_TIMEOUT_NANOS;
        directoryNextSendAt = now;
        status = "group_directory_reading";
        try {
            if (AskAiGroupDirectory.request(session, attempt)) {
                directoryNextSendAt = System.nanoTime() + DIRECTORY_SEND_GAP_NANOS;
            } else {
                advanceGroupDirectory(null, null);
            }
        } catch (RuntimeException failure) {
            // 只有发送失败按本次尝试在本地收尾；不发送群历史或上一份设置。
            advanceGroupDirectory(null, failure);
        }
        PhoneOverlay.requestRedraw();
    }

    /** 页面仍是当前问问 AI 页面且未离开手机时才继续目录读取。 */
    private boolean current() {
        return PhoneOverlay.isVisible() && PhoneOverlay.getCurrentPage() == this;
    }

    /** 群目录回执只接受与本次未决请求 UUID 完全相同的 Response；供 GroupChatPage 窄分流前核对。 */
    boolean awaitsGroupDirectory(UUID requestId) {
        var attempt = directoryReading;
        return requestId != null && attempt != null && requestId.equals(attempt.requestId());
    }

    /** GroupChatPage 已保留 GroupInboxClient 与正常群路由，只把匹配的回执窄转到这里。 */
    void receiveGroupDirectory(GroupChatPayloads.Response response) {
        var attempt = directoryReading;
        if (attempt == null || response == null || attempt.requestId() == null
                || !attempt.requestId().equals(response.request()) || !current()) {
            return;
        }
        advanceGroupDirectory(response, null);
    }

    /**
     * 客户端 tick：负责逐页串行发送、200ms 最小间隔、10s 总时限、页面/会话变化取消。
     * PENDING/RETRY 保留同一尝试并排下一次发送；其余结局在本地收尾。
     */
    void tickGroupDirectory() {
        var attempt = directoryReading;
        if (attempt == null) {
            return;
        }
        long now = System.nanoTime();
        if (directoryReadDeadline == 0 || now - directoryReadDeadline >= 0) {
            advanceGroupDirectory(null, null);
            return;
        }
        if (!current() || attempt.requestId() != null || now - directoryNextSendAt < 0) {
            return;
        }
        var session = Session.current();
        if (session.player() == null) {
            advanceGroupDirectory(null, null);
            return;
        }
        try {
            if (AskAiGroupDirectory.request(session, attempt)) {
                directoryNextSendAt = System.nanoTime() + DIRECTORY_SEND_GAP_NANOS;
            } else if (attempt.failed()) {
                // 目录组件已因作用域变化、超时或回执失败终止；按当前尝试在本地收尾。
                advanceGroupDirectory(null, null);
            }
        } catch (RuntimeException failure) {
            // 只有发送失败按本次尝试在本地收尾；不发送群历史或上一份设置。
            advanceGroupDirectory(null, failure);
        }
    }

    private void advanceGroupDirectory(GroupChatPayloads.Response receipt, Throwable failure) {
        var attempt = directoryReading;
        if (attempt == null) {
            return;
        }
        var result = AskAiGroupDirectory.accept(attempt, Session.current(), receipt, failure);
        if (result.outcome() == AskAiGroupDirectory.Outcome.LATE) {
            return;
        }
        if (result.outcome() == AskAiGroupDirectory.Outcome.PENDING
                || result.outcome() == AskAiGroupDirectory.Outcome.RETRY) {
            // PENDING/RETRY 不是终止：保留同一尝试，间隔后再发下一页或同一 UUID。
            directoryNextSendAt = System.nanoTime() + DIRECTORY_SEND_GAP_NANOS;
            status = "group_directory_reading";
            PhoneOverlay.requestRedraw();
            return;
        }
        String question = directoryQuestion;
        directoryReading = null;
        directoryReadDeadline = 0;
        directoryNextSendAt = 0;
        directoryQuestion = "";
        groupDirectoryChooser = false;
        if (result.outcome() != AskAiGroupDirectory.Outcome.OK) {
            // 失败时不把群历史、旧设置或已读到的部分目录发给模型，只在本地说明。
            liveSettings = "";
            status = groupDirectoryStatus(result.outcome());
            PhoneOverlay.requestRedraw();
            return;
        }
        // 复用名称定位器：只有明确点名才算命中，普通设置问题保持原有提问流程。
        List<AskAiNamedTarget.Target> targets = new ArrayList<>(result.groups().size());
        for (var entry : result.groups()) {
            targets.add(new AskAiNamedTarget.Target(entry.id().toString(), entry.name(),
                    AskAiNamedTarget.Category.GROUP));
        }
        var match = AskAiNamedTarget.resolve(question, targets);
        if (match.state() == AskAiNamedTarget.State.UNIQUE) {
            // 唯一命中：转到既有群页面，由它的 onOpen 按真实群 UUID 建立作用域后提交一次。
            pendingQuestion = "";
            status = "";
            PhoneOverlay.pushPage(AskAiPage.forGroup(match.target().stableId(), question));
            return;
        }
        if (match.state() == AskAiNamedTarget.State.GENERAL) {
            // 目录没有点名具体群：回到原有提交流程，只提交这一次。
            submit(question);
            return;
        }
        status = match.state() == AskAiNamedTarget.State.NO_MATCH
                ? "group_directory_no_match"
                : "group_directory_ambiguous";
        groupDirectoryChooser = true;
        PhoneOverlay.requestRedraw();
    }

    private static String groupDirectoryStatus(AskAiGroupDirectory.Outcome outcome) {
        return switch (outcome) {
            case MISSING_CHANNEL -> "group_directory_missing_channel";
            case SESSION_LOST -> "group_directory_session_lost";
            case INVALID -> "group_directory_invalid";
            case CAP -> "group_directory_cap";
            case EXPIRED -> "group_directory_expired";
            case CANCELLED -> "cancelled";
            default -> "group_directory_failed";
        };
    }

    // ==================== 桌面通用作用域的女仆名预检 ====================

    /**
     * 女仆名预检沿用 {@link AskAiMaidDirectory#read} 的单次 future：同一时刻只有一个未决候选，
     * 超时/取消由它自己收尾；页面只把该 future 放进既有的 {@link #reading}，因此 busy()、取消
     * 按钮和关闭页面都复用原有路径。完成回调可能在 helper 线程，必须切回客户端主执行器后
     * 再核对当前 future、会话和页面。
     */
    private void beginMaidDirectory(String question) {
        if (reading != null) {
            return;
        }
        topics = List.of();
        pendingQuestion = question;
        composer.value("");
        searched = true;
        liveSettings = "";
        contactSettings = "";
        showSettings = false;
        showSources = false;
        groupDirectoryChooser = false;
        maidDirectoryChooser = false;
        scrollToLatest = true;
        var session = Session.current();
        status = "maid_directory_reading";
        var request = AskAiMaidDirectory.read(session, scopeKey());
        reading = request;
        request.whenComplete((result, failure) -> Minecraft.getInstance().execute(
                () -> finishMaidDirectory(request, session, question, result, failure)));
        PhoneOverlay.requestRedraw();
    }

    private void finishMaidDirectory(CompletableFuture<AskAiMaidDirectory.Result> request, Session session,
                                     String question, AskAiMaidDirectory.Result result, Throwable failure) {
        // 先核对仍是当前 reading，再变更页面状态；迟到/已取消的旧 future 直接退出。
        if (reading != request) {
            return;
        }
        reading = null;
        if (!current() || !session.equals(Session.current())) {
            liveSettings = "";
            status = "maid_directory_session_lost";
            maidDirectoryChooser = true;
            PhoneOverlay.requestRedraw();
            return;
        }
        if (failure != null || result == null || result.outcome() != AskAiMaidDirectory.Outcome.OK) {
            // 失败、旧服务端、目录不完整或超时都只在本地说明；目录/名称从不进入模型来源。
            liveSettings = "";
            status = result == null ? "maid_directory_failed" : maidDirectoryStatus(result.outcome());
            maidDirectoryChooser = true;
            PhoneOverlay.requestRedraw();
            return;
        }
        // 名称定位完全在本地；只有唯一稳定 ID 才转到既有女仆作用域页面。
        List<AskAiNamedTarget.Target> targets = new ArrayList<>(result.entries().size());
        for (var entry : result.entries()) {
            targets.add(new AskAiNamedTarget.Target(entry.stableId(), entry.name(),
                    AskAiNamedTarget.Category.MAID));
        }
        var match = AskAiNamedTarget.resolve(question, targets);
        maidDirectoryChooser = false;
        if (match.state() == AskAiNamedTarget.State.UNIQUE) {
            pendingQuestion = "";
            status = "";
            PhoneOverlay.pushPage(AskAiPage.forMaid(match.target().stableId(), question));
            return;
        }
        if (match.state() == AskAiNamedTarget.State.GENERAL) {
            // 目录没有点名具体女仆：回到原有提交流程，只提交这一次。
            submit(question);
            return;
        }
        status = match.state() == AskAiNamedTarget.State.NO_MATCH
                ? "maid_directory_no_match"
                : "maid_directory_ambiguous";
        maidDirectoryChooser = true;
        PhoneOverlay.requestRedraw();
    }

    private static String maidDirectoryStatus(AskAiMaidDirectory.Outcome outcome) {
        return switch (outcome) {
            case MISSING_CHANNEL -> "maid_directory_missing_channel";
            case SESSION_LOST -> "maid_directory_session_lost";
            case INVALID -> "maid_directory_invalid";
            case INCOMPLETE -> "maid_directory_incomplete";
            case UNAVAILABLE -> "maid_directory_unavailable";
            case EXPIRED -> "maid_directory_expired";
            case CANCELLED -> "cancelled";
            default -> "maid_directory_failed";
        };
    }

    /** 群事实只信任 jar 内随包文案；资源包文字不参与渲染。 */
    private static AskAiGroupSettingsRead.Text shippedGroupFactsText() {
        String language = Minecraft.getInstance().getLanguageManager().getSelected();
        return (key, args) -> {
            String raw = ManualTextSource.shippedText(language, key);
            return AskAiGroupSettingsRead.fillShipped(raw, args);
        };
    }

    /**
     * 发往模型的设置资料只用 jar 内随包文案渲染（资源包/自由文本不能注入事实）；
     * 页面状态提示仍走普通 {@link #tr(String)} 本地化。
     */
    private static AskAiMaidSettingsRead.Text shippedFactsText() {
        String language = Minecraft.getInstance().getLanguageManager().getSelected();
        return (key, args) -> {
            String raw = ManualTextSource.shippedText(language, key);
            return AskAiMaidSettingsRead.fillShipped(raw, args);
        };
    }

    /** 音色事实同样只用 jar 内随包文案渲染，资源包文字不参与。 */
    private static AskAiMaidVoiceRead.Text shippedVoiceFactsText() {
        String language = Minecraft.getInstance().getLanguageManager().getSelected();
        return (key, args) -> {
            String raw = ManualTextSource.shippedText(language, key);
            return AskAiMaidVoiceRead.fillShipped(raw, args);
        };
    }

    private static String shippedFactLine(String key) {
        String raw = ManualTextSource.shippedText(
                Minecraft.getInstance().getLanguageManager().getSelected(), key);
        return raw == null ? "" : raw;
    }

    private void readSpaceParticipation(Session session, String question) {
        if (topics.stream().noneMatch(topic -> topic.destination() == HelpCatalog.Destination.SPACE)
                || !SpaceClient.participationAvailable()) {
            readSpaceChance(session, question);
            return;
        }
        var request = SpaceClient.participation(SpaceParticipationPayloads.Action.READ, ParticipationMode.SMART, List.of());
        reading = request;
        request.whenComplete((result, failure) -> {
            if (reading != request) return;
            reading = null;
            if (!session.equals(Session.current())) return;
            if (failure == null && result.settings() != null) {
                var settings = result.settings();
                appendSettings(tr("space_status", PhoneText.tr("gui.huhutalk.space.participation."
                        + settings.mode().name().toLowerCase(Locale.ROOT)), settings.selected().size()));
            }
            readSpaceChance(session, question);
        });
    }

    private void readSpaceChance(Session session, String question) {
        if (topics.stream().noneMatch(topic -> topic.destination() == HelpCatalog.Destination.SPACE)
                || !SpaceClient.likeSettingsAvailable()) {
            readSpaceTiming(session, question);
            return;
        }
        var request = SpaceClient.randomLikeSettings(false, false, 0, 0, SpaceLikeSettingsPayloads.ALL);
        reading = request;
        request.whenComplete((result, failure) -> {
            if (reading != request) return;
            reading = null;
            if (!session.equals(Session.current())) return;
            if (failure == null && result.status() == SpaceLikeSettingsPayloads.Status.OK) {
                appendSettings(tr("like_status", onOff(result.enabled()), result.probability(),
                        result.delaySeconds(), PhoneText.tr("gui.huhutalk.space.random_like."
                                + (result.scope() == SpaceLikeSettingsPayloads.ALL ? "all_short" : "selected_short"))));
            }
            readSpaceTiming(session, question);
        });
    }

    private void readSpaceTiming(Session session, String question) {
        if (topics.stream().noneMatch(topic -> topic.destination() == HelpCatalog.Destination.SPACE)
                || !SpaceClient.timingAvailable()) {
            sendQuestion(question, session);
            return;
        }
        var request = SpaceClient.interactionTiming(false, 0, 0);
        reading = request;
        request.whenComplete((result, failure) -> {
            if (reading != request) return;
            reading = null;
            if (!session.equals(Session.current())) return;
            if (failure == null && result.status() == SpaceInteractionTimingPayloads.Status.OK) {
                appendSettings(AskAiGroupSettingsRead.fillShipped(shippedFactLine(
                        "gui.huhutalk.ask_ai.space_timing_status"), result.firstSeconds(), result.intervalSeconds()));
            }
            sendQuestion(question, session);
        });
    }

    private void appendSettings(String detail) {
        liveSettings = liveSettings.isBlank() ? detail : liveSettings + "\n" + detail;
    }

    private static String describe(Snapshot snapshot, boolean forMaid) {
        var world = snapshot.world();
        var effective = snapshot.effective();
        var rules = snapshot.restrictions();
        var interaction = effective.spaceReply() ? Interaction.COMMENT_AND_REPLY
                : effective.spaceComment() ? Interaction.COMMENT : Interaction.OFF;
        return tr("world_status", SocialSettingsPage.activityLabel(world.activity()),
                onOff(world.freeWorld()), onOff(world.freeWorldActive()), onOff(world.teamRecruitment()),
                onOff(world.friendlyResources()), onOff(world.activities().autonomousOuting()),
                onOff(world.activities().pauseWork()), onOff(!world.blockPrivateChat()), onOff(!world.blockSpacePost()),
                SocialSettingsPage.interactionLabel(world.interaction()), onOff(!world.budgetPaused()), snapshot.usedToday(),
                world.unlimited() ? tr("unlimited") : world.dailyLimit())
                + "\n" + tr(forMaid ? "maid_status" : "owner_status",
                onOff(!rules.blockSocial()), onOff(effective.social()),
                onOff(!rules.blockPrivateChat()), onOff(effective.privateChat()),
                onOff(!rules.blockSpacePost()), onOff(effective.spacePost()),
                onOff(!rules.blockSpaceInteraction()), SocialSettingsPage.interactionLabel(interaction))
                + "\n" + (forMaid
                ? tr("maid_preferences", onOff(snapshot.activityPermissions().autonomousOuting()),
                        onOff(snapshot.activityPermissions().pauseWork()),
                        PhoneText.tr("gui.huhutalk.social.sharing_" + snapshot.preferences().sharing()),
                        PhoneText.tr("gui.huhutalk.social.outlet_" + snapshot.preferences().outlet()))
                : tr("owner_contact_status", onOff(rules.groupReminder()), onOff(rules.worldGreeting()),
                        onOff(rules.worldVoice()), onOff(rules.worldVideo())))
                + (forMaid ? "" : "\n" + describeContactAvailability(snapshot))
                + describeBlockers(snapshot, forMaid);
    }

    private static String describeContactQuestion(Snapshot snapshot, String question) {
        var world = snapshot.world();
        var rules = snapshot.restrictions();
        var facts = new ArrayList<String>();
        facts.add(tr("contact_question_world", SocialSettingsPage.activityLabel(world.activity()),
                onOff(!world.blockPrivateChat()), onOff(!world.budgetPaused()), snapshot.usedToday(),
                world.unlimited() ? tr("unlimited") : world.dailyLimit()));
        facts.add(tr("contact_question_owner", onOff(!rules.blockSocial()), onOff(!rules.blockPrivateChat()),
                onOff(rules.worldGreeting()), onOff(rules.worldVoice()), onOff(rules.worldVideo())));
        facts.add(describeContactAvailability(snapshot));
        if (question.contains("群提醒") || question.toLowerCase(Locale.ROOT).contains("group reminder")) {
            var effective = snapshot.effective();
            boolean available = rules.groupReminder() && effective.social() && !world.budgetPaused()
                    && (world.unlimited() || snapshot.usedToday() < world.dailyLimit());
            facts.add(tr("contact_question_reminder", onOff(rules.groupReminder()), onOff(available)));
        }
        String blockers = describeBlockers(snapshot, false);
        return String.join("\n", facts) + blockers;
    }

    private static String describeContactAvailability(Snapshot snapshot) {
        var world = snapshot.world();
        var rules = snapshot.restrictions();
        var effective = snapshot.effective();
        boolean exhausted = !world.unlimited() && snapshot.usedToday() >= world.dailyLimit();
        boolean automaticContact = !world.budgetPaused() && !exhausted && effective.social();
        boolean greeting = automaticContact && rules.worldGreeting();
        return tr("contact_availability", onOff(exhausted), onOff(automaticContact && effective.privateChat()),
                onOff(greeting && effective.privateChat()), onOff(greeting && rules.worldVoice()),
                onOff(greeting && rules.worldVideo()));
    }

    private static String describeBlockers(Snapshot snapshot, boolean forMaid) {
        var world = snapshot.world();
        var rules = snapshot.restrictions();
        var remedies = new ArrayList<String>();
        String administrator = tr(snapshot.canEditWorld() ? "world_editor" : "world_admin");
        if (world.activity() == Activity.OFF) {
            remedies.add(tr("fix_activity_off", administrator));
        }
        if (world.budgetPaused()) remedies.add(tr("fix_budget_paused", administrator));
        if (!world.unlimited() && world.dailyLimit() == 0) {
            remedies.add(tr("fix_zero_budget", administrator));
        } else if (!world.unlimited() && snapshot.usedToday() >= world.dailyLimit()) {
            remedies.add(tr("fix_used_budget", administrator));
        }
        if (world.blockPrivateChat()) remedies.add(tr("fix_world_private", administrator));
        if (!forMaid && !rules.worldGreeting() && (rules.worldVoice() || rules.worldVideo())) {
            remedies.add(tr("fix_greeting"));
        }
        return remedies.isEmpty() ? "" : "\n" + tr("verified_blockers") + "\n" + String.join("\n", remedies);
    }

    private static String onOff(boolean enabled) {
        return tr(enabled ? "setting_on" : "setting_off");
    }

    private void sendQuestion(String question, Session session) {
        var client = Minecraft.getInstance();
        boolean personalKey = AskAiClient.hasKey();
        if (!personalKey && (!MaidModPresence.isLoaded() || !AskAiClient.canUseLocalSite())) {
            status = "no_key";
            PhoneOverlay.requestRedraw();
            return;
        }
        // 当前 UI 手册文本只用于本地匹配；发往模型的片段始终取随包文本。
        // 主题资料只带当前诊断分支匹配到的主题；宽泛提问由来源组装做有界回退。
        String language = client.getLanguageManager().getSelected();
        var uiManualTexts = ManualTextSource.readAll();
        var shippedManualTexts = ManualTextSource.readShipped(language);
        var sources = new ArrayList<>(AskAiManualSources.sourcesFor(question, uiManualTexts, shippedManualTexts,
                topics, key -> ManualTextSource.shippedText(language, key)));
        int publicManualCount = groupId.isEmpty() && maidId.isEmpty() ? sources.size() : 0;
        // 命中的随包设置事实排在帮助之后、当前设置快照之前：静态事实优先于旧回答，实时快照仍最后覆盖。
        sources.addAll(AskAiSettingKnowledge.sourcesFor(question, language, AskAiPage::currentLocalSetting));
        if (groupId.isEmpty() && maidId.isEmpty()) {
            var matches = SettingsGuide.find(question);
            if (!matches.isEmpty() && question.strip().length() >= 2) {
                String prefix = "gui.huhutalk.guide." + matches.getFirst().key();
                String name = shippedFactLine(prefix);
                String help = shippedFactLine(prefix + ".help");
                if (!name.isBlank() && !help.isBlank()) sources.add(new AskAiClient.Source(name,help));
            }
        }
        var context = memory.context();
        com.huhutalk.client.assist.AskAiSocialKnowledge.append(sources, question, context, language, publicManualCount);
        AskAiControls.append(sources, question, context, language);
        String settingsForQuestion = contactSettings.isBlank() ? liveSettings : contactSettings;
        if (!settingsForQuestion.isBlank()) {
            String settingsLabel = !groupId.isEmpty()
                    ? AskAiGroupSettingsRead.settingsLabel(
                            shippedFactLine("gui.huhutalk.ask_ai.group_settings_label"))
                    : maidId.isEmpty() ? tr("current_settings")
                    : AskAiMaidSettingsRead.settingsLabel(
                            shippedFactLine("gui.huhutalk.ask_ai.current_settings"));
            sources.add(new AskAiClient.Source(settingsLabel, settingsForQuestion));
        }
        String version = ModList.get().getModContainerById(HuhuTalk.MOD_ID)
                .map(container -> container.getModInfo().getVersion().toString()).orElse("unknown");
        status = "waiting";
        if (!attached()) { status = "settings_unavailable"; PhoneOverlay.requestRedraw(); return; }
        var lookup = lookupAllowed ? new AskAiLookup(language, () -> lookupAllowed
                && current() && attached() && personalKey == AskAiClient.hasKey()
                && (personalKey || AskAiClient.canUseLocalSite())) : null;
        var plan = lookup == null ? new AskAiLookup.Plan(sources, null)
                : lookup.plan(question, context, sources);
        var request = personalKey
                ? AskAiClient.askWithHistory(question, context, plan.sources(), version, language,
                        MaidModPresence.isLoaded(), plan.fallback())
                : AskAiClient.askUsingLocalSiteWithHistory(question, context, plan.sources(), version, language, plan.fallback());
        PhoneOverlay.requestRedraw();
        pending = request;
        request.whenComplete((reply, failure) -> client.execute(() -> {
            if (pending != request) {
                return;
            }
            pending = null;
            if (!liveSettings.isEmpty() && !session.equals(Session.current())) {
                liveSettings = "";
                status = "settings_unavailable";
                PhoneOverlay.requestRedraw();
                return;
            }
            if (failure != null) {
                status = "network";
                scrollToLatest = true;
            } else {
                status = reply.status() == AskAiClient.Status.OK
                        ? "" : reply.status().name().toLowerCase(Locale.ROOT);
                if (reply.status() == AskAiClient.Status.OK && session.equals(Session.current())
                        && conversationScope.equals(scopeKey()) && conversationPlayer.equals(playerKey())
                        && conversationWorld.equals(AskAiConversationStore.currentWorldKey())) {
                    record(new AskAiClient.Turn(reply.question(), reply.answer()));
                    pendingQuestion = "";
                    scrollToLatest = true;
                }
            }
            PhoneOverlay.requestRedraw();
        }));
    }

    private static String currentLocalSetting(String id) {
        return switch (id) {
            case "settings.call.microphone" -> {
                var mic = HuhuTalkClientSettings.callMicrophone();
                String mode = shippedFactLine("gui.huhutalk.ask_ai.mic_" + (mic.automatic() ? "automatic" : "manual"));
                yield AskAiGroupSettingsRead.fillShipped(shippedFactLine("gui.huhutalk.ask_ai.mic_status"),
                        mode, mic.thresholdDbfs(), mic.silenceMillis());
            }
            case "settings.video.quality" -> shippedFactLine("gui.huhutalk.call.video."
                    + switch (HuhuTalkClientSettings.getVideoCallQuality()) {
                        case PERFORMANCE -> "performance";
                        case REALISTIC -> "realistic";
                        case ULTRA_PERFORMANCE -> "ultra";
                    });
            case "settings.video.group_quality" -> shippedFactLine("gui.huhutalk.call.video."
                    + (HuhuTalkClientSettings.isGroupVideoBestPerformance() ? "ultra" : "performance"));
            case "settings.video.shaders" -> AskAiGroupSettingsRead.fillShipped(
                    shippedFactLine("gui.huhutalk.ask_ai.video_shader_status"),
                    shaderSetting(false, false), shaderSetting(false, true),
                    shaderSetting(true, false), shaderSetting(true, true));
            default -> null;
        };
    }

    private static String shaderSetting(boolean group, boolean maid) {
        return shippedFactLine("gui.huhutalk.ask_ai."
                + (HuhuTalkClientSettings.isVideoShadersEnabled(group, maid) ? "setting_on" : "setting_off"));
    }

    private void record(AskAiClient.Turn turn) {
        if (!attached() || turn == null || turn.question() == null || turn.question().isBlank()) return;
        var updated = new ArrayList<>(history);
        updated.add(turn);
        while (updated.size() > AskAiConversationStore.MAX_TURNS) {
            updated.removeFirst();
            localCards.removeIf(c -> c.after() == 0);
            localCards.replaceAll(c -> new LocalCard(c.after()-1,c.heading(),c.detail(),c.button(),c.review(),c.change()));
        }
        // Keep the live page history even when the disk write fails.
        history = List.copyOf(updated);
        memory.add(turn);
        if (memory.fresh) memory.display = history;
        AskAiSession.client().select(scopeKey());
        AskAiConversationStore.clientStore().append(conversationPlayer, conversationWorld,
                conversationScope, turn);
    }

    // ==================== 固定底栏尺寸 ====================

    /** Height reserved below the scroll viewport so the pinned composer never overlaps the list. */
    @Override protected int bottomInset() {
        return composerHeight();
    }

    private int composerHeight() {
        return composer.preferredHeight(font()) + 2 * PhoneText.px(COMPOSER_GAP_PX);
    }

    private int sendWidth() {
        String label = tr(busy() ? "cancel_short" : "send_short");
        return Math.max(PhoneText.px(30),
                PhoneText.width(font(), label, PhoneText.scale(0.88f)) + 2 * PhoneText.px(7));
    }

    // ==================== 内容区 ====================

    @Override
    protected void renderContent(GuiGraphics g, int x, int y, int w, int h, float tick) {
        if (quickSetupRequest != null && System.nanoTime() - quickSetupDeadline >= 0) {
            finishQuickSetup("quick_setup_unknown");
        }
        if (!localCards.isEmpty() && (!inlineEnabled() || !attached())) localCards.clear();
        checkDiagnosis();
        actions.clear();
        int view = contentViewHeight();
        if (scrollToLatest) {
            // Height is known from the previous frame; the pass below re-clamps with the new one.
            setScrollOffset(Integer.MAX_VALUE);
        }
        // Everything above the pinned composer scrolls; clip it to the scroll viewport.
        g.enableScissor(x, y, x + w, y + view);
        try {
            layoutContent(g, x, y, w, view);
        } finally {
            g.disableScissor();
        }
        // The composer is drawn after the scroll clip is released so it is always complete.
        composerActionStart = actions.size();
        renderComposer(g, x, y, w, view);
        if (scrollToLatest) {
            setScrollOffset(Integer.MAX_VALUE);
            if (scrollOffset() >= maxScroll()) scrollToLatest = false;
        }
    }

    static boolean modernAssistant() {
        return ChatPage.modern();
    }

    @Override
    protected int pageBackground() {
        return modernAssistant() ? ModernProfile.background() : super.pageBackground();
    }

    private int toolsWidth() { return PhoneText.px(24); }

    @Override protected void renderTopBar(GuiGraphics g,int x,int y,int w) {
        if (!inlineEnabled()) { super.renderTopBar(g,x,y,w); return; }
        ChatPage.drawModernNav(g,font(),x,y,w,topBarHeight(),title(),"",0,toolsWidth());
        if (AskAiUpdates.unread()) {
            int size = PhoneText.px(5);
            int gear = x + w - toolsWidth() / 2;
            updateDot(g, Math.min(gear + PhoneText.px(7), x + w - size - Math.max(1, PhoneText.px(1)) - 1),
                    Math.max(y + 1, y + topBarHeight() / 2 - PhoneText.px(8)), size, true);
        }
    }

    @Override protected boolean onTopBarClick(double x,double y,int button,int action) {
        if (!inlineEnabled() || x < width()-toolsWidth() || button != GLFW.GLFW_MOUSE_BUTTON_LEFT
                || action != GLFW.GLFW_PRESS) return false;
        toolsOpen = !toolsOpen;
        sessionMenu = editingKey = scrollToLatest = false;
        keyInput.value("");
        setScrollOffset(0);
        PhoneOverlay.requestRedraw();
        return true;
    }

    private void toggleShortcuts() {
        shortcutsOpen = !shortcutsOpen;
        showExamples = false;
        scrollToLatest = false;
        setScrollOffset(0);
        PhoneOverlay.requestRedraw();
    }

    private int composerActionStart;

    private void toggleConnection() {
        editingKey = !editingKey;
        if (editingKey) {
            scrollToLatest = false;
            setScrollOffset(0);
        }
    }

    private void act(LocalCard card, LocalSettingChange.State expected, boolean cancel) {
        if (!current() || !inlineEnabled() || !attached() || busy() || !localCards.contains(card)
                || opened.player() == null || opened.connection() == null
                || !opened.connection().getConnection().isConnected()) return;
        var change = card.change();
        if (change.state() == expected) {
            if (cancel) change.cancel();
            else change.commit(expected == LocalSettingChange.State.APPLIED);
        }
        PhoneOverlay.requestRedraw();
    }

    private int changeCard(GuiGraphics g, int x, int y, int w, int top, LocalCard c) {
        var change = c.change();
        var state = change.state();
        String before = change.item.format(change.before);
        String target = change.item.format(change.target);
        String body = switch (state) {
            case OFFER -> c.detail() + "\n" + SettingsGuide.tr("before",before) + "\n"
                    + SettingsGuide.tr("after",target) + "\n" + tr("local_scope");
            case APPLIED -> tr("local_done",target) + "\n" + tr("local_restore",before);
            case CLOSED -> tr("local_done",target) + "\n" + tr("local_closed");
            case EXPIRED -> tr("local_expired");
            case CANCELLED -> tr("local_cancelled");
            case UNDONE -> tr("local_undone",before);
            case UNKNOWN -> tr("local_unknown");
            case SAME -> SettingsGuide.tr("same") + " " + target;
        };
        int pad = PhoneText.px(7);
        int next = card(g,x+pad,y,w-2*pad,top,c.heading(),body,true);
        if (busy()) return next;
        if (state == LocalSettingChange.State.OFFER)
            return shortcuts(g,x,y,w,next,"local_apply",() -> act(c,state,false),
                    "local_cancel",() -> act(c,state,true),true);
        if (state == LocalSettingChange.State.APPLIED)
            return rowButton(g,x,y,w,next,"local_undo",() -> act(c,state,false));
        return next;
    }

    private int shortcuts(GuiGraphics g, int x, int y, int w, int top,
                          String first, Runnable left, String second, Runnable right) {
        return shortcuts(g,x,y,w,top,first,left,second,right,false);
    }

    private int shortcuts(GuiGraphics g, int x, int y, int w, int top, String first, Runnable left,
                          String second, Runnable right, boolean primary) {
        int pad = PhoneText.px(7), gap = PhoneText.px(4);
        int half = (w - 2 * pad - gap) / 2;
        float scale = PhoneText.scale(.88f);
        if (Math.max(PhoneText.width(font(), tr(first), scale), PhoneText.width(font(), tr(second), scale))
                + 2 * gap > half) {
            button(g,x,y,pad,top,w-2*pad,rowButtonStep()-gap,first,primary,left);
            return rowButton(g,x,y,w,top+rowButtonStep(),second,right);
        }
        int h = rowButtonStep() - gap;
        button(g, x, y, pad, top, half, h, first, primary, left);
        button(g, x, y, pad + half + gap, top, half, h, second, false, right);
        return top + rowButtonStep();
    }

    private void layoutContent(GuiGraphics g, int x, int y, int w, int view) {
        int pad = PhoneText.px(7);
        int bodyWidth = Math.max(1, w - 2 * pad);
        int next = pad;

        boolean updatesUnread = AskAiUpdates.unread();
        int updatesTop = next;
        next = rowButton(g, x, y, w, next, updatesUnread ? "updates_unread" : "updates",
                () -> PhoneOverlay.pushPage(new AskAiUpdates(false)));
        if (updatesUnread) {
            int size = PhoneText.px(6);
            updateDot(g, x + w - pad - PhoneText.px(5) - size,
                    y + scrollY(updatesTop) + (PhoneText.px(19) - size) / 2, size, modernAssistant());
        }
        boolean inline = inlineEnabled();
        boolean tools = !inline || toolsOpen || editingKey;
        boolean conversation = !history.isEmpty() || !localCards.isEmpty() || !pendingQuestion.isEmpty() || busy();
        if (tools) {
            boolean paired = modernAssistant() && !busy() && !editingKey && attached() && !sessionMenu;
            if (paired) {
                next = shortcuts(g,x,y,w,next,"session_open",this::toggleSession,"tools_link",this::toggleConnection);
            } else if (!busy() && !editingKey && attached()) {
                next = rowButton(g,x,y,w,next,sessionMenu ? "session_close" : "session_open",this::toggleSession);
                if (sessionMenu) {
                    var session = AskAiSession.client();
                    String kind = !maidId.isEmpty() ? "session_maid" : !groupId.isEmpty() ? "session_group" : "session_general";
                    String subject = memory.setting != null ? memory.setting.label() : tr(kind);
                    next = card(g,x+pad,y,bodyWidth,next,null,tr("session_note",subject,memory.context().size()),false);
                    String recent = session.recent();
                    if (scopeKey().equals("general") && recent != null && !recent.equals("general"))
                        next = rowButton(g,x,y,w,next,recent.startsWith("maid:") ? "resume_maid" : "resume_group",() -> resume(recent));
                    if (memory.setting != null)
                        next = rowButton(g,x,y,w,next,"session_setting",() -> PhoneOverlay.pushPage(
                                new SettingsGuidePage(new SettingsGuide.Request(memory.setting,null,null))));
                    next = rowButton(g,x,y,w,next,"session_new",() -> resetContext(true));
                    next = rowButton(g,x,y,w,next,"session_clear",() -> resetContext(false));
                    next = card(g,x+pad,y,bodyWidth,next,null,tr("lookup_note"),false);
                    next = rowButton(g,x,y,w,next,lookupAllowed ? "lookup_off" : "lookup_on",this::toggleLookup);
                    next = card(g,x+pad,y,bodyWidth,next,null,tr("session_hint"),false);
                }
            }
            if (!paired) next = rowButton(g, x, y, w, next, editingKey ? "close_connection" : "connection", this::toggleConnection);
            if (editingKey) {
                keyInput.placeholder(tr("key_placeholder"));
                keyInput.bounds(pad, scrollY(next), bodyWidth, PhoneText.px(20));
                keyInput.render(g, x, y);
                next += PhoneText.px(24);
                if (AskAiClient.hasKey()) {
                    next = rowButton(g, x, y, w, next, "clear_key", () -> {
                        stopRequest();
                        AskAiClient.setKey("");
                        connectionStatus = "";
                    });
                }
                String notice = AskAiClient.hasKey() ? "personal_connection"
                        : MaidModPresence.isLoaded() && AskAiClient.canUseLocalSite() ? "inherited_connection" : "personal_required";
                next = card(g, x + pad, y, bodyWidth, next, null, tr(notice) + "\n" + tr("connection_notice"), false);
            }
            if (!connectionStatus.isEmpty()) {
                next = card(g, x + pad, y, bodyWidth, next, null, tr(connectionStatus), false);
            }

        }
        boolean quick = !inline || (!tools && (!conversation || shortcutsOpen));
        if (inline && !tools && conversation && !busy())
            next = rowButton(g,x,y,w,next,shortcutsOpen ? "quick_hide" : "quick_show",this::toggleShortcuts);
        if (quick && !busy() && maidId.isEmpty() && !editingKey)
        {
            var target = GroupFollowUp.current(groupId);
            if (target != null) {
                next = rowButton(g,x,y,w,next,"follow_budget",() -> openFollow(target,
                        new GroupFollowUp.Question(target.field(),null,null,false,false)));
                next = rowButton(g,x,y,w,next,"forget_budget",() -> {
                    GroupFollowUp.clear();
                    PhoneOverlay.requestRedraw();
                });
            }
            if (inline) {
                next = shortcuts(g,x,y,w,next,"quick_replies",() -> beginDiagnosis(Topic.REPLIES),
                        "quick_opening",() -> beginDiagnosis(Topic.OPENING));
                if (groupId.isEmpty()) {
                    next = shortcuts(g,x,y,w,next,"tools_trace",() -> openTrace(""),"quick_settings",
                            () -> PhoneOverlay.pushPage(new SettingsGuidePage("")));
                } else next = rowButton(g,x,y,w,next,"tools_trace",() -> openTrace(""));
            } else if (modernAssistant()) {
                next = shortcuts(g,x,y,w,next,"tools_repair",() -> openRepair(null),"tools_trace",() -> openTrace(""));
            } else {
                next = rowButton(g,x,y,w,next,"repair_group",() -> openRepair(null));
                next = rowButton(g,x,y,w,next,"group_trace",() -> openTrace(""));
            }
        }
        if (!inline && !busy() && groupId.isEmpty() && maidId.isEmpty() && !editingKey)
            next = rowButton(g,x,y,w,next,"settings_guide",
                    () -> PhoneOverlay.pushPage(new SettingsGuidePage("")));
        boolean showStarterQuestions = !busy() && history.isEmpty() && pendingQuestion.isEmpty()
                && (!searched || topics.isEmpty());
        if (quick && (inline ? !conversation || shortcutsOpen : showStarterQuestions)) {
            if ((!inline || !conversation) && !searched && status.isEmpty() && !editingKey && connectionStatus.isEmpty() && !showExamples) {
                int examplesTop = view - pad - rowButtonStep();
                next = Math.max(examplesTop, drawWelcome(g, x + pad, y, bodyWidth, next, examplesTop));
            }
            next = rowButton(g, x, y, w, next, showExamples ? "hide_examples" : "show_examples",
                    () -> showExamples = !showExamples);
            if (showExamples) {
                String example = groupId.isEmpty() ? maidId.isEmpty() ? "example_social" : "example_maid_settings"
                        : "example_group_settings";
                next = rowButton(g, x, y, w, next, example, () -> askExample(example));
                next = rowButton(g, x, y, w, next, "example_voice", () -> askExample("example_voice"));
                next = rowButton(g, x, y, w, next, "example_maid", () -> askExample("example_maid"));
            }
        } else if (!busy() && !topics.isEmpty()) {
            if (!liveSettings.isBlank()) {
                next = rowButton(g, x, y, w, next, showSettings ? "hide_settings" : "show_settings",
                        () -> showSettings = !showSettings);
                if (showSettings) next = card(g, x + pad, y, bodyWidth, next, null, liveSettings, false);
            }
            boolean expanded = showSources || history.isEmpty();
            if (!history.isEmpty()) {
                next = rowButton(g, x, y, w, next, showSources ? "hide_sources" : "show_sources",
                        () -> showSources = !showSources);
            }
            if (expanded) {
                for (var topic : topics) {
                    next = card(g, x + pad, y, bodyWidth, next, PhoneText.tr(topic.titleKey()),
                            PhoneText.tr(topic.bodyKey()), false);
                    String destination = destinationKey(topic.destination());
                    if (destination != null) {
                        next = rowButton(g, x, y, w, next, destination, () -> open(topic.destination()));
                    }
                }
            }
        }

        // Conversation: completed exchanges first, then the single pending player question.
        for (int index = 0; index <= history.size(); index++) {
            if (inline) {
                for (LocalCard c : localCards) {
                    if (c.after() != index) continue;
                    if (c.change() != null) {
                        next = changeCard(g,x,y,w,next,c);
                        continue;
                    }
                    next = card(g,x+pad,y,bodyWidth,next,c.heading(),c.detail(),true);
                    if (!busy()) next = rowButton(g,x,y,w,next,c.button(),() -> {
                        if (current() && attached() && inlineEnabled() && !busy() && localCards.contains(c))
                            c.review().run();
                    });
                }
            }
            if (index == history.size()) break;
            var turn = history.get(index);
            next = bubble(g, x + pad, y, bodyWidth, next, turn.question(), true);
            next = bubble(g, x + pad, y, bodyWidth, next, turn.answer(), false);
        }
        if (autonomyGuide != null) {
            var guide = autonomyGuide;
            next = card(g, x + pad, y, bodyWidth, next, tr("autonomy_title"), tr("autonomy_body"), true);
            if (!AutonomyClient.available()) {
                next = card(g, x + pad, y, bodyWidth, next, null, tr("autonomy_unavailable"), false);
            } else if (guide.scope() != AutonomyGuide.Scope.WORLD && groupId.isEmpty()
                    && !GroupBudgetPage.supported(Session.current())) {
                next = card(g, x + pad, y, bodyWidth, next, null, tr("autonomy_picker_unavailable"), false);
            } else {
                next = rowButton(g, x, y, w, next, "autonomy_open", () -> {
                    if (!current() || !attached() || busy() || autonomyGuide != guide) return;
                    if (!AutonomyClient.available()) { status = "autonomy_unavailable"; PhoneOverlay.requestRedraw(); return; }
                    if (guide.scope() == AutonomyGuide.Scope.GROUP_RHYTHM)
                        GroupChatPage.openSchedulingPicker();
                    else if (guide.scope() == AutonomyGuide.Scope.WORLD && guide.quotaControls())
                        SocialSettingsPage.openQuotaControls();
                    else if (guide.scope() == AutonomyGuide.Scope.WORLD)
                        AutonomyPage.open(com.huhutalk.core.social.AutonomyService.WORLD);
                    else if (!groupId.isEmpty()) AutonomyPage.open(UUID.fromString(groupId));
                    else if (GroupBudgetPage.supported(Session.current()))
                        GroupChatPage.openGuidePicker(new SettingsGuide.Request(SettingsGuide.BUDGET, null, null));
                    else { status = "autonomy_picker_unavailable"; PhoneOverlay.requestRedraw(); }
                });
            }
        }
        if (inline && diagnosis != null)
            next = card(g,x+pad,y,bodyWidth,next,null,GroupRepairPage.tr("reading"),false);
        if (!pendingQuestion.isEmpty()) {
            next = bubble(g, x + pad, y, bodyWidth, next, pendingQuestion, true);
        }
        if (!status.isEmpty()) {
            next = card(g, x + pad, y, bodyWidth, next, null, tr(status), false);
        }
        if (!busy() && quickSetupNeedsKey && !groupId.isEmpty()) {
            next = rowButton(g, x, y, w, next, "quick_setup_sponsor", () -> GroupDialoguePaymentPage.open(UUID.fromString(groupId)));
        }
        if (groupDirectoryChooser && !busy()) {
            next = rowButton(g, x, y, w, next, "open_group_chooser",
                    GroupChatPage::openAssistantSchedulingPicker);
        }
        if (maidDirectoryChooser && !busy()) {
            next = rowButton(g, x, y, w, next, "open_contacts",
                    () -> PhoneOverlay.pushPage(new ContactListPage()));
        }
        // 混合澄清仍保留“通用用法”出口：直接走原有提交，一次，不重入名称预检。
        if (!busy() && "maid_directory_mixed".equals(status) && !pendingQuestion.isEmpty()) {
            String mixedQuestion = pendingQuestion;
            next = rowButton(g, x, y, w, next, "ask_general_usage", () -> submit(mixedQuestion));
        }
        if (!busy() && !pendingQuestion.isEmpty() && !status.isEmpty()) {
            next = rowButton(g, x, y, w, next, "retry", this::retry);
        }
        height = next + pad;
    }

    /** Center the welcome between the connection control and the optional questions. */
    private int drawWelcome(GuiGraphics g, int x, int y, int width, int top, int bottom) {
        int gap = PhoneText.px(7);
        float scale = PhoneText.scale(1.05f);
        var lines = wrap(tr("intro"), width, scale);
        int lineHeight = PhoneText.height(font(), scale) + PhoneText.px(2);
        int textHeight = lines.size() * lineHeight;
        int available = bottom - top - 3 * gap - textHeight;
        int icon = Math.min(width, Math.min(PhoneText.px(56), Math.max(PhoneText.px(26), available)));
        int blockHeight = icon + gap + textHeight;
        int blockTop = top + Math.max(gap, (bottom - top - blockHeight) / 2);
        int iconTop = y + scrollY(blockTop);
        DesktopIconTexture.draw(g, DesktopIconTexture.get(ICON), x + (width - icon) / 2, iconTop, icon, icon,
                DesktopIconTexture.SIZE, DesktopIconTexture.SIZE);
        int textTop = iconTop + icon + gap;
        for (var line : lines) {
            PhoneText.drawCenteredIn(g, font(), line, x, textTop, width, lineHeight, colors().textPrimary(), scale);
            textTop += lineHeight;
        }
        return blockTop + blockHeight + gap;
    }

    /** Pinned multiline composer with the explicit send/cancel control. */
    private void renderComposer(GuiGraphics g, int x, int y, int w, int view) {
        int pad = PhoneText.px(7);
        int gap = PhoneText.px(COMPOSER_GAP_PX);
        g.fill(x, y + view, x + w, y + view + composerHeight(), modernAssistant() ? ModernInbox.paper() : colors().pageBg());
        g.fill(x, y + view, x + w, y + view + 1, colors().divider());

        int fieldHeight = composer.preferredHeight(font());
        int sendWidth = sendWidth();
        int fieldWidth = Math.max(PhoneText.px(20), w - 2 * pad - sendWidth - PhoneText.px(4));
        composer.placeholder(tr("question_short"));
        composer.setEnabled(!busy());
        composer.bounds(pad, view + gap, fieldWidth, fieldHeight);
        composer.render(g, x, y);

        boolean canSend = !busy() && !composer.value().isBlank();
        String label = busy() ? "cancel_short" : "send_short";
        buttonAt(g, x, y, w - pad - sendWidth, view + gap, sendWidth, fieldHeight, label, canSend,
                busy() ? this::stopRequest : canSend ? this::ask : null);
    }

    /**
     * One chat bubble. Player questions align right on the theme player colour, assistant answers
     * align left on the maid colour; both share {@link #wrap} and the same left/right padding and
     * width cap.
     */
    private int bubble(GuiGraphics g, int x, int y, int width, int top, String text, boolean player) {
        if (text == null || text.isBlank()) return top;
        int inset = PhoneText.px(6);
        float scale = PhoneText.scale(0.92f);
        int lineHeight = Math.max(1, PhoneText.height(font(), scale)) + PhoneText.px(2);
        int cap = Math.max(PhoneText.px(24), Math.round(width * (modernAssistant() ? .91f : .84f)));
        var lines = wrap(text, cap - 2 * inset, scale);
        int textWidth = 0;
        for (var line : lines) textWidth = Math.max(textWidth, PhoneText.width(font(), line, scale));
        int bubbleWidth = Math.min(width, Math.min(cap, textWidth + 2 * inset));
        int bubbleHeight = lines.size() * lineHeight + 2 * inset;
        int left = player ? x + width - bubbleWidth : x;
        int dy = y + scrollY(top);
        if (modernAssistant()) {
            PhoneShapes.fillRoundedRect(g, left, dy, bubbleWidth, bubbleHeight, PhoneText.px(6),
                    player ? com.huhutalk.client.theme.ThemeManager.modern(0xFFFFDBE7) : ModernInbox.paper());
        } else PhoneShapes.fillRoundedRect(g, left, dy, bubbleWidth, bubbleHeight, PhoneText.px(BUBBLE_RADIUS_PX),
                player ? colors().playerBubble() : colors().maidBubble());
        int color = modernAssistant() ? ModernInbox.ink() : player ? colors().playerText() : colors().maidText();
        int lineY = dy + inset;
        for (var line : lines) {
            PhoneText.draw(g, font(), line, left + inset, lineY, color, scale);
            lineY += lineHeight;
        }
        return top + bubbleHeight + PhoneText.px(modernAssistant() ? 8 : 5);
    }

    private int card(GuiGraphics g, int x, int y, int width, int top, String heading, String text, boolean primary) {
        int inset = PhoneText.px(6);
        float scale = PhoneText.scale(0.92f);
        int lineHeight = Math.max(1, PhoneText.height(font(), scale)) + PhoneText.px(2);
        var body = wrap(text, width - 2 * inset, scale);
        List<FormattedCharSequence> title = heading == null ? List.of() : wrap(heading, width - 2 * inset, scale);
        int gap = title.isEmpty() ? 0 : PhoneText.px(3);
        int cardHeight = (body.size() + title.size()) * lineHeight + 2 * inset + gap;
        int dy = y + scrollY(top);
        if (modernAssistant()) ModernProfile.card(g, x, dy, width, cardHeight);
        else PhoneShapes.fillRoundedRect(g, x, dy, width, cardHeight, inset, colors().cardBg());
        int lineY = dy + inset;
        for (var line : title) {
            PhoneText.draw(g, font(), line, x + inset, lineY, modernAssistant() ? ModernInbox.rose() : colors().accent(), scale);
            lineY += lineHeight;
        }
        lineY += gap;
        for (var line : body) {
            PhoneText.draw(g, font(), line, x + inset, lineY,
                    modernAssistant() ? ModernInbox.ink() : primary ? colors().textPrimary() : colors().textSecondary(), scale);
            lineY += lineHeight;
        }
        return top + cardHeight + PhoneText.px(5);
    }

    /** Shared wrapping: every card and bubble measures and draws the same lines. */
    private List<FormattedCharSequence> wrap(String text, int pixelWidth, float scale) {
        int columns = Math.max(1, (int) (pixelWidth / scale));
        return font().split(Component.literal(text == null ? "" : text), columns);
    }

    private void updateDot(GuiGraphics g, int x, int y, int size, boolean round) {
        int rim = Math.max(1, PhoneText.px(1));
        int outer = size + rim * 2;
        if (round) {
            PhoneShapes.fillRoundedRect(g, x - rim, y - rim, outer, outer, outer / 2, 0xFFFFF4F4);
            PhoneShapes.fillRoundedRect(g, x, y, size, size, size / 2, 0xFFE52D3C);
        } else {
            g.fill(x - rim, y - rim, x + size + rim, y + size + rim, 0xFFFFF4F4);
            g.fill(x, y, x + size, y + size, 0xFFE52D3C);
        }
    }

    private int rowButton(GuiGraphics g, int x, int y, int width, int at, String key, Runnable action) {
        int pad = PhoneText.px(7);
        int h = PhoneText.px(19);
        button(g, x, y, pad, at, width - 2 * pad, h, key, false, action);
        return at + rowButtonStep();
    }

    private int rowButtonStep() {
        return PhoneText.px(19) + PhoneText.px(4);
    }

    private void button(GuiGraphics g, int originX, int originY, int x, int at, int w, int h, String key,
                        boolean primary, Runnable run) {
        buttonAt(g, originX, originY, x, scrollY(at), w, h, key, primary, run);
    }

    /** Draws a control at content coordinates that are not affected by the list scroll. */
    private void buttonAt(GuiGraphics g, int originX, int originY, int x, int y, int w, int h, String key,
                          boolean primary, Runnable run) {
        int background = run == null ? colors().neutralBg() : primary ? colors().accentSoft() : colors().cardBg();
        int ink = run == null ? colors().textMuted() : colors().textPrimary();
        int radius = Math.min(6, h / 2);
        if (modernAssistant()) {
            background = run == null ? 0xFFEDE7EB : primary ? ModernInbox.rose() : com.huhutalk.client.theme.ThemeManager.modern(0xFFFBE1EC);
            ink = run == null ? ModernInbox.muted() : primary ? -1 : ModernInbox.rose();
            radius = PhoneText.px(6);
        }
        PhoneShapes.fillRoundedRect(g, originX + x, originY + y, w, h, radius, background);
        PhoneText.drawCenteredIn(g, font(), tr(key), originX + x, originY + y, w, h, ink, PhoneText.scale(.88f));
        if (run != null) actions.add(new Action(x, y, w, h, run));
    }

    @Override
    protected boolean onContentClick(double localX, double localY, int button, int action) {
        if (button != GLFW.GLFW_MOUSE_BUTTON_LEFT || action != GLFW.GLFW_PRESS) return false;
        int view = contentViewHeight();
        // The composer sits below the scroll viewport, so route it before rejecting that area.
        if (localY >= view) {
            if (composer.mousePressed(localX, localY, button)) {
                PhoneOverlay.requestRedraw();
                return true;
            }
            if (runAction(localX, localY)) return true;
            return true; // the pinned strip belongs to the composer; never fall through
        }
        if (localY < 0) return false;
        if (editingKey && keyInput.mousePressed(localX, localY, button)) return true;
        return runAction(localX, localY);
    }

    private boolean runAction(double localX, double localY) {
        // A scrolled example may lie behind Send. Only hit-test the visible layer.
        boolean pinned = localY >= contentViewHeight();
        for (int i = 0; i < actions.size(); i++) {
            if (modernAssistant() && pinned != (i >= composerActionStart)) continue;
            Action entry = actions.get(i);
            if (hit(entry.x(), entry.y(), entry.width(), entry.height(), localX, localY)) {
                entry.perform().run();
                PhoneOverlay.requestRedraw();
                return true;
            }
        }
        return false;
    }

    private void askExample(String key) {
        composer.value(tr(key));
        ask();
    }

    private static String destinationKey(HelpCatalog.Destination destination) {
        return switch (destination) {
            case VOICE_PLATFORM -> MaidModPresence.isLoaded() ? "open_voice" : null;
            case CONTACTS -> "open_contacts";
            case SETTINGS -> "open_settings";
            case SOCIAL_WORLD -> "open_social_world";
            case SOCIAL_OWNER -> "open_social_owner";
            case SOCIAL_MAID -> "open_social_maid";
            case SOCIAL_GROUP -> "open_social_group";
            case SPACE -> "open_space";
            case NONE -> null;
        };
    }

    private static void open(HelpCatalog.Destination destination) {
        switch (destination) {
            case VOICE_PLATFORM -> {
                if (MaidModPresence.isLoaded()) {
                    PhoneOverlay.pushPage(new VoicePlatformSettingsPage());
                }
            }
            case CONTACTS -> PhoneOverlay.pushPage(new ContactListPage());
            case SETTINGS -> PhoneOverlay.pushPage(new SettingsAppPage());
            case SOCIAL_WORLD -> PhoneOverlay.pushPage(new SocialSettingsPage());
            case SOCIAL_OWNER -> PhoneOverlay.pushPage(new SocialSettingsPage(SocialSettingsPage.Scope.OWNER));
            case SOCIAL_MAID -> PhoneOverlay.pushPage(new MaidSocialSettingsPickerPage());
            case SOCIAL_GROUP -> GroupChatPage.openAssistantSchedulingPicker();
            case SPACE -> SpaceParticipationSettingsPage.open();
            case NONE -> { }
        }
    }

    private static String tr(String suffix, Object... args) {
        return PhoneText.tr(PREFIX + suffix, args);
    }
}
