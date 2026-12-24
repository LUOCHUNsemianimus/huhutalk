package com.huhutalk.phone.pages;

import com.huhutalk.HuhuTalk;
import com.huhutalk.api.phone.ui.PhonePage;
import com.huhutalk.client.PhotoLibrary;
import com.huhutalk.client.space.SpaceImagePicker;
import com.huhutalk.api.phone.ui.PhoneDropdown;
import com.huhutalk.api.phone.ui.PhoneShapes;
import com.huhutalk.api.phone.ui.PhoneStepper;
import com.huhutalk.api.phone.ui.PhoneSwitch;
import com.huhutalk.api.phone.ui.PhoneText;
import com.huhutalk.api.phone.ui.PhoneTextArea;
import com.huhutalk.api.phone.ui.PhoneTextEditable;
import com.huhutalk.client.chat.GroupInboxClient;
import com.huhutalk.client.chat.GroupMediaClient;
import com.huhutalk.client.settings.HuhuTalkClientSettings;
import com.huhutalk.client.voice.PlayerCallClient;
import com.huhutalk.integration.maid.MaidModPresence;
import com.huhutalk.client.render.PhoneScreenTarget;
import com.huhutalk.client.render.PhoneStatusBanner;
import com.huhutalk.client.voice.GroupVideoClient;
import com.huhutalk.common.chat.GroupChat;
import com.huhutalk.common.chat.ConversationArchive;
import com.huhutalk.common.chat.ConversationArchive.Quote;
import com.huhutalk.common.chat.ConversationArchive.Direction;
import com.huhutalk.network.ConversationTimelinePayloads.GroupWindow;
import com.huhutalk.common.chat.GroupChat.Actor;
import com.huhutalk.common.chat.GroupChat.Group;
import com.huhutalk.common.chat.GroupChat.Member;
import com.huhutalk.common.chat.GroupChat.Message;
import com.huhutalk.common.chat.GroupChat.MessageType;
import com.huhutalk.common.chat.GroupChat.Scheduling;
import com.huhutalk.common.chat.GroupChat.AutonomyProfile;
import com.huhutalk.common.chat.GroupChat.AutonomySnapshot;
import com.huhutalk.common.chat.GroupChat.AutonomySource;
import com.huhutalk.common.chat.GroupChat.TextProfile;
import com.huhutalk.common.chat.GroupChat.TextProfileSnapshot;
import com.huhutalk.common.chat.GroupChat.TextProfileSource;
import com.huhutalk.common.space.SpaceSubject;
import com.huhutalk.network.GroupAutonomyPayloads;
import com.huhutalk.network.GroupAutonomyPayloads.HistoryProfile;
import com.huhutalk.network.GroupAutonomyPayloads.HistoryRequest;
import com.huhutalk.network.GroupAutonomyPayloads.HistoryResult;
import com.huhutalk.network.GroupAutonomyPayloads.HistorySnapshot;
import com.huhutalk.core.social.groupdialogue.GroupPaymentService.Provider;
import com.huhutalk.network.GroupTextSchedulingPayloads;
import com.huhutalk.client.chat.GroupDialoguePaymentClient;
import com.huhutalk.client.social.SocialSettingsClient;
import com.huhutalk.core.social.groupdialogue.GroupPaymentService.TextSource;
import com.huhutalk.network.GroupDialoguePaymentPayloads;
import com.huhutalk.network.SocialSettingsPayloads;
import com.huhutalk.network.GroupOrdinaryParticipationPayloads;
import com.huhutalk.core.social.GroupChatService.OrdinaryMode;
import com.huhutalk.network.GroupChatPayloads.Action;
import com.huhutalk.network.GroupChatPayloads.NameRequest;
import com.huhutalk.network.GroupChatPayloads.Notice;
import com.huhutalk.network.GroupChatPayloads.OptionsRequest;
import com.huhutalk.network.GroupChatPayloads.OptionsUpdate;
import com.huhutalk.network.GroupChatPayloads.Request;
import com.huhutalk.network.GroupChatPayloads.ReadThrough;
import com.huhutalk.network.GroupChatPayloads.Response;
import com.huhutalk.network.GroupChatPayloads.SchedulingRequest;
import com.huhutalk.network.GroupChatPayloads.Status;
import com.huhutalk.phone.PhoneOverlay;
import com.huhutalk.phone.PhoneTextCaptureScreen;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.player.Player;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import com.huhutalk.network.GroupItemPayloads;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.neoforged.neoforge.network.PacketDistributor;
import net.neoforged.neoforge.network.registration.NetworkRegistry;
import org.lwjgl.glfw.GLFW;

import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

@EventBusSubscriber(modid = HuhuTalk.MOD_ID, value = Dist.CLIENT)
public final class GroupChatPage extends PhonePage {
    private enum View { GROUPS, CREATE, CONTACT_CREATE, NEARBY, ADD_MAIDS, INVITE, CHAT, MEMBERS, SCHEDULING }
    private enum SettingsView { OVERVIEW, ALL_MEMBERS }

    private final DemoSpacePages demoOwner;
    private final com.huhutalk.client.space.DemoGroupSource.View demo;
    private int demoRows;

    private final View view;
    private final PhoneTextArea input;
    private final ChatPage extensions;
    private final GroupChatMedia media;
    final PhoneGoalControls goalControls = new PhoneGoalControls();
    private boolean mediaSending;
    private final Map<UUID, Group> groups = new LinkedHashMap<>();
    private final Map<Actor, Member> candidates = new LinkedHashMap<>();
    private final LinkedHashSet<String> pendingMaidAvatars = new LinkedHashSet<>();
    private Group avatarGroup;
    private final Set<Actor> selected = new LinkedHashSet<>();
    private final TreeMap<Long, Message> messages = new TreeMap<>();
    private final java.util.TreeSet<Long> pendingReceiveSounds = new java.util.TreeSet<>();
    private final GroupChatPlayback playback = new GroupChatPlayback();
    private record HistoryAnchor(long sequence, int part, int y) {}
    private record CoveredPlayback(UUID group, UUID source, GroupChatPlayback.Timing timing, HistoryAnchor anchor) {}
    private CoveredPlayback coveredPlayback;
    private Group group;
    private record ItemSnapshot(GroupItemPayloads.TransferResult result, long refreshAt) {}
    private final Map<UUID, ItemSnapshot> itemSnapshots = new LinkedHashMap<>();
    private Group itemGroup;
    private GroupItemPayloads.TransferRequest itemRequest;
    private long itemDeadline;

    private void resetItems() {
        itemSnapshots.clear();
        itemRequest = null;
        itemGroup = group;
    }

    private void refreshItems() {
        if (group == null || !group.equals(itemGroup)) resetItems();
        if (group == null || !GroupItemPage.available() || media.viewing()) return;
        long now = System.nanoTime();
        Set<UUID> visible = new LinkedHashSet<>();
        int h = contentViewHeight();
        int edge = ChatItemBubble.height();
        int top = firstBubbleY(h);
        for (var row : bubbles()) {
            int bottom = top + bubbleRowHeight(row);
            if (top >= historyBottom(h) + edge) break;
            if (bottom > historyTop() - edge && fileRow(row)) visible.add(row.message().attachment());
            top = bottom;
        }
        itemSnapshots.keySet().retainAll(visible);
        if (itemRequest != null && now - itemDeadline >= 0) {
            if (visible.contains(itemRequest.attachment())) {
                itemSnapshots.put(itemRequest.attachment(),
                        new ItemSnapshot(null, now + TimeUnit.SECONDS.toNanos(3)));
                dirty();
            }
            itemRequest = null;
        }
        if (itemRequest != null) return;
        for (UUID id : visible) {
            ItemSnapshot snapshot = itemSnapshots.get(id);
            if (snapshot != null && now - snapshot.refreshAt() < 0) continue;
            if (!GroupItemPage.reserveRequest(now)) return;
            itemRequest = new GroupItemPayloads.TransferRequest(UUID.randomUUID(), group.id(),
                    GroupItemPayloads.Operation.INSPECT, id, "", List.of(), List.of(), null);
            itemDeadline = now + TimeUnit.SECONDS.toNanos(3);
            PacketDistributor.sendToServer(itemRequest);
            return;
        }
    }

    void receiveItem(GroupItemPayloads.TransferResult result) {
        if (!current() || view != View.CHAT || group == null || !group.equals(itemGroup)
                || itemRequest == null || !group.id().equals(result.group())
                || !itemRequest.request().equals(result.request()) || System.nanoTime() - itemDeadline >= 0) return;
        long retry = result.result() == GroupItemPayloads.Result.BUSY ? 1 : 5;
        itemSnapshots.put(itemRequest.attachment(),
                new ItemSnapshot(result, System.nanoTime() + TimeUnit.SECONDS.toNanos(retry)));
        itemRequest = null;
        dirty();
    }

    private boolean fileRow(MessageBubble row) {
        return demo == null && row.message().type() == MessageType.ITEM && row.message().attachment() != null;
    }

    private GroupItemPayloads.TransferResult itemResult(Message message) {
        if (!current() || !GroupItemPage.available() || group == null || !group.equals(itemGroup)) return null;
        var snapshot = itemSnapshots.get(message.attachment());
        return snapshot == null ? null : snapshot.result();
    }

    private ChatItemBubble.Metrics fileMetrics(MessageBubble row, int x, int w, boolean own) {
        var result = itemResult(row.message());
        String status = tr(GroupItemPage.available() ? "items.bubble_loading" : "items.bubble_unavailable");
        int count = 0;
        if (result != null && result.result() == GroupItemPayloads.Result.OK && result.state() != null) {
            count = result.previews().size();
            status = tr(result.state() == GroupItemPayloads.State.OPEN && result.claimants().isEmpty()
                    ? "items.bubble_waiting" : "items.bubble_" + result.state().name().toLowerCase(Locale.ROOT));
        } else if (result != null || itemSnapshots.containsKey(row.message().attachment())) {
            status = tr("items.bubble_unavailable");
        }
        status = PhoneText.truncate(font(), status,
                Math.max(1, w - 2 * (ChatPage.AVATAR + ChatPage.MARGIN) - 12), 0.7f);
        return ChatItemBubble.measure(font(), x, w, own, count, count, status, row.metrics().bubbleWidth());
    }

    private static ItemStack fileStack(GroupItemPayloads.Preview preview) {
        var id = ResourceLocation.tryParse(preview.item());
        return id == null ? ItemStack.EMPTY : new ItemStack(BuiltInRegistries.ITEM.get(id), preview.count());
    }

    private int fileHeight(MessageBubble row) {
        return ChatItemBubble.height() + row.metrics().bubbleHeight();
    }
    private UUID groupCursor;
    private long candidateCursor;
    private boolean more = true;
    private boolean historyLoaded;
    private Request openingHistory;
    private UUID historyRetryGroup;
    private long historyRetryAt;
    private final ConversationTimeline timeline = new ConversationTimeline();
    private GroupWindow initialWindow;
    private boolean jumpWindow;
    private boolean windowNewer;
    private long focusedSequence;
    private boolean centerFocus;
    private long renderedThrough;
    private long acknowledgedThrough;
    private long nextReadAttempt;
    private ClientPacketListener session;
    private Request pending;
    private UUID pendingIdleQuota;
    private static final int SPONSOR_SOURCE_ROWS = 7;
    private java.util.function.Consumer<GroupDialoguePaymentPayloads.Receipt> sponsorReceiver;
    private TextSource sponsorSource;
    private com.huhutalk.core.social.AutonomyService.Notice autonomyNotice;
    private boolean autonomyShown;
    private String sponsorNotice = "";
    private long sponsorDeadline;
    private long sponsorRetryAt;
    private long idleQuotaDeadline;
    private GroupAutonomyPayloads.IdleSnapshot idleQuotaSnapshot;
    private TextProfile idleQuotaDraft;
    private boolean idleQuotaEditable;
    private String idleQuotaStatus = "";

    private PendingTextScheduling pendingTextScheduling;

    private record PendingTextScheduling(UUID id, UUID group,
            java.util.function.Consumer<GroupTextSchedulingPayloads.Result> callback) {}

    private GroupAutonomyPayloads.HighRequest pendingHigh;
    private static final List<String> HIGH_DETAIL_KEYS = List.of(
            "high_scope", "high_idle_scope", "high_choices", "high_history", "high_history_summary",
            "high_short_gap", "high_idle_gap", "high_preset_budget", "world_budget_title", "world_budget",
            "sponsor_budget_title", "sponsor_budget", "high_mention_funding", "high_group_funding");
    private static final int HIGH_BUDGET_ROWS = 4 + HIGH_DETAIL_KEYS.size();
    private GroupAutonomyPayloads.HighSnapshot highSnapshot;
    private boolean highCanEdit;
    private long highDeadline;
    private String highStatus = "";
    private GroupAutonomyPayloads.WaitPolicyRequest pendingWaitPolicy;
    private GroupAutonomyPayloads.WaitPolicySnapshot waitPolicySnapshot;
    private boolean waitPolicyCanEdit;
    private long waitPolicyDeadline;
    private String waitPolicyStatus = "";
    private GroupAutonomyPayloads.CadenceRequest pendingCadence;
    private GroupAutonomyPayloads.CadenceSnapshot cadenceSnapshot;
    private boolean cadenceCanEdit;
    private long cadenceDeadline;
    private String cadenceStatus = "";
    private final PhoneTextArea cadenceInput = new PhoneTextArea().visibleLines(1).maxLength(32);
    private PendingAutonomy pendingAutonomy;
    private HistoryRequest pendingHistory;
    private HistorySnapshot historySnapshot;
    private HistoryProfile historyDraft;
    private boolean historyCanEdit;
    private long historyDeadline;
    private String historyStatus = "";
    private AutonomySnapshot autonomySnapshot;
    private AutonomyProfile autonomyDraft;
    private boolean autonomyCanEdit;
    private long autonomyDeadline;
    private String autonomyStatus = "";

    private record PendingAutonomy(UUID id, UUID group,
            java.util.function.Consumer<GroupAutonomyPayloads.Result> callback) {}
    private Response deferred;
    private Request retry;
    private record OrdinaryRow(String text, Runnable click, Boolean checked, PhoneDropdown menu) {
        private OrdinaryRow(String text, Runnable click) {
            this(text, click, null, null);
        }
    }

    private record ScheduleSwitch(int x, int y, int width, int height, Runnable click) {}

    private final PhoneSwitch scheduleSwitch = new PhoneSwitch();
    private final List<ScheduleSwitch> scheduleSwitches = new ArrayList<>();
    private final List<PhoneDropdown> scheduleMenus = new ArrayList<>();
    private boolean scheduleAdvanced;
    private boolean confirmLeave;
    private boolean customScene;
    private final PhoneDropdown sceneMenu = new PhoneDropdown().onChange(this::selectScene);
    private final PhoneDropdown ordinaryMenu = new PhoneDropdown().onChange(index -> ordinaryMode = OrdinaryMode.values()[index]);
    private final PhoneDropdown idleMenu = new PhoneDropdown().onChange(index -> idleRosterMode =
            index == 0 ? OrdinaryMode.ALL : OrdinaryMode.SELECTED);
    private final PhoneDropdown waitMenu = new PhoneDropdown().onChange(index ->
            sendWaitPolicy(GroupAutonomyPayloads.WaitPolicy.values()[index]));
    private final PhoneDropdown playerRoundsMenu = new PhoneDropdown().onChange(index -> setLegacyRounds(true, index));
    private final PhoneDropdown idleRoundsMenu = new PhoneDropdown().onChange(index -> setLegacyRounds(false, index));
    private GroupOrdinaryParticipationPayloads.Request pendingIdleRoster;
    private GroupOrdinaryParticipationPayloads.Snapshot idleRoster;
    private OrdinaryMode idleRosterMode;
    private final java.util.Set<UUID> idleRosterSelected = new java.util.LinkedHashSet<>();
    private long idleRosterDeadline;
    private String idleRosterStatus = "";
    private GroupOrdinaryParticipationPayloads.Request pendingOrdinary;
    private GroupOrdinaryParticipationPayloads.Snapshot ordinarySnapshot;
    private OrdinaryMode ordinaryMode;
    private java.util.Set<UUID> ordinarySelected = new java.util.LinkedHashSet<>();
    private Player ordinaryPlayer;
    private long ordinaryDeadline;
    private String ordinaryStatus = tr("loading");
    private enum SchedulingForm { LEGACY, ORDINARY, OPENING, CONTINUATION, HISTORY, ASK }
    private SchedulingForm schedulingForm = SchedulingForm.LEGACY;
    private boolean openGroupHelpWhenReady;

    private record OrdinaryDraft(long version, OrdinaryMode mode, List<UUID> selected) {}
    private OrdinaryDraft refreshingOrdinaryDraft;

    private TextProfileSnapshot textSnapshot;
    private TextProfile textDraft;
    private boolean textCanEdit;
    private long textDeadline;
    private String textStatus = "";
    private Scheduling savedScheduling;
    private Scheduling draftScheduling;
    private long deadline;
    private long nextCandidates;
    private long roomExpires;
    private String status = "";
    private final GroupMentionDraft mentions = new GroupMentionDraft();
    private final GroupMentionEditBox.Clipboard mentionClipboard = new GroupMentionEditBox.Clipboard();
    private final Map<Actor, Member> former = new LinkedHashMap<>();
    private record MessageBubble(Message message, ChatPage.TextBubbleMetrics metrics, int part, boolean last, boolean continuation) {}
    private final ChatPop pop = new ChatPop();
    private List<MessageBubble> wraps;
    private long latestSequence;
    private long clearedThrough;
    private boolean muted;
    private boolean optionsLoaded;
    private boolean removed;
    private int mentionStart = -1;
    private boolean mentionFromButton;
    private int mentionOffset;
    private Member memberMenu;
    private final AnchoredMenuMotion memberMenuMotion = new AnchoredMenuMotion();
    private float memberAnchorX;
    private float memberAnchorY;
    private record MemberTarget(Member member, long sequence, int part) {}
    private static final long AVATAR_SHAKE_MS = 220;
    private MemberTarget heldMember;
    private boolean heldMemberDuringMenuExit;
    private Quote heldQuote;
    private double heldX;
    private double heldY;
    private Quote draftQuote;
    private GroupChatPage chatPage;
    private long avatarShakeStarted;
    private Action confirmation;
    private Actor confirmTarget;
    private final ImageActionDrawer groupAvatarDrawer = new ImageActionDrawer("avatar");
    private boolean avatarSources;
    private boolean avatarUploading;
    private final java.util.LinkedHashSet<UUID> callSelection = new java.util.LinkedHashSet<>();
    private GroupChatPage callOrigin;
    private boolean callVoice;
    private record GroupDial(Group group, boolean voice, List<UUID> members) {}
    private GroupDial groupDial;
    private long groupDialFirstFrame;
    private SettingsView settingsView = SettingsView.OVERVIEW;
    private SettingsView memberListBack = SettingsView.OVERVIEW;
    private boolean standaloneMembers;
    private final PhoneSwitch muteSwitch = new PhoneSwitch();
    private final PhoneTextArea nameInput = new PhoneTextArea().visibleLines(1).maxLength(GroupChat.MAX_NAME);
    private Action editingName;
    private int wrapWidth;
    private float wrapScale;
    private boolean wrapModern;

    private final boolean selectForScheduling;
    private boolean managementPicker;
    private UUID forwardPost;
    private final Map<UUID, UUID> forwardRequests = new java.util.HashMap<>();
    private Object forwardAttempt;
    private final SpaceForwardBubble forwardBubbles = new SpaceForwardBubble();

    static GroupChatPage forwardPicker(UUID postId) {
        var page = new GroupChatPage(View.GROUPS, null);
        page.forwardPost = postId;
        return page;
    }

    private void forwardTo(Group group) {
        if (forwardAttempt != null) return;
        if (!com.huhutalk.client.space.GroupSpaceForwardClient.available()) {
            status = SpacePhonePage.tr("unavailable");
            dirty();
            return;
        }
        var mc = Minecraft.getInstance();
        var level = mc.level;
        var player = mc.player;
        var attempt = new Object();
        forwardAttempt = attempt;
        status = SpacePhonePage.tr("forward_sending");
        UUID id = forwardRequests.computeIfAbsent(group.id(), ignored -> UUID.randomUUID());
        com.huhutalk.client.space.GroupSpaceForwardClient.submit(id, group.id(), forwardPost)
                .whenComplete((result, error) -> mc.execute(() -> {
                    if (forwardAttempt != attempt || !current() || PhoneOverlay.getCurrentPage() != this
                            || mc.level != level || mc.player != player) return;
                    forwardAttempt = null;
                    if (error != null) status = SpacePhonePage.tr("failed");
                    else status = switch (result) {
                        case FORWARDED -> SpacePhonePage.tr("forward_group_sent");
                        case NOT_FOUND, INVALID -> SpacePhonePage.tr("forward_post_unavailable");
                        case BUSY -> tr("busy");
                        case CONFLICT, INTERNAL -> SpacePhonePage.tr("failed");
                    };
                    dirty();
                }));
        dirty();
    }

    public GroupChatPage() { this(View.GROUPS, null); }

    static void openSchedulingPicker() {
        var picker = new GroupChatPage(View.GROUPS, null, true);
        picker.managementPicker = true;
        PhoneOverlay.pushPage(picker);
    }

    static void openAssistantSchedulingPicker() {
        openSchedulingPicker();
    }

    static void openQuickSetupPicker(String question) {
        var picker = new GroupChatPage(View.GROUPS, null, true);
        picker.quickSetupQuestion = question;
        PhoneOverlay.pushPage(picker);
    }

    private boolean assistantPicker;
    private com.huhutalk.network.GroupRepairPayloads.Topic repairTopic;

    private String traceQuery;
    static void openTracePicker(String query) {
        var picker = new GroupChatPage(View.GROUPS,null,true);
        picker.traceQuery = query;
        PhoneOverlay.pushPage(picker);
    }

    static void openRepairPicker(com.huhutalk.network.GroupRepairPayloads.Topic topic) {
        openRepairPicker(topic, false);
    }

    static void openRepairPicker(com.huhutalk.network.GroupRepairPayloads.Topic topic, boolean assistant) {
        var picker = new GroupChatPage(View.GROUPS,null,true);
        picker.assistantPicker = assistant;
        picker.repairTopic = topic;
        PhoneOverlay.pushPage(picker);
    }

    static void repairSettings(Group group, com.huhutalk.network.GroupRepairPayloads.Topic topic) {
        openSchedulingForm(group,topic == com.huhutalk.network.GroupRepairPayloads.Topic.OPENING
                ? SchedulingForm.OPENING : SchedulingForm.ORDINARY);
    }

    private SettingsGuide.Request guideRequest;

    static void openGuidePicker(SettingsGuide.Request request) {
        var picker = new GroupChatPage(View.GROUPS, null, true);
        picker.guideRequest = request;
        PhoneOverlay.pushPage(picker);
    }

    private String quickSetupQuestion;

    boolean settingsText() { return view == View.MEMBERS || view == View.SCHEDULING || view == View.GROUPS || picker(); }

    GroupPlanPage quickPlan;
    GroupPlanPanel panel;

    private boolean inlinePlan() {
        return panel != null && !removed && settingsView == SettingsView.OVERVIEW
                && group.members().stream().anyMatch(m -> m.actor().kind() == GroupChat.Kind.MAID);
    }
    private int panelTop() {
        var first = settingsSections().getFirst();
        return sectionsY() + sectionTitleHeight(first) + first.rows().size() * settingsRowHeight();
    }
    private boolean panelBack() { return inlinePlan() && panel.back(); }


    private static void openScheduling(Group group) {
        if (GroupPlanPage.supported(com.huhutalk.client.social.SocialSettingsClient.Session.current()))
            PhoneOverlay.pushPage(new GroupPlanPage(group));
        else openLegacyOverview(group);
    }

    private static void openLegacyOverview(Group group) {
        if (GroupBudgetPage.supported(com.huhutalk.client.social.SocialSettingsClient.Session.current()))
            PhoneOverlay.pushPage(new GroupBudgetPage(group));
        else openAdvancedScheduling(group);
    }

    static void openAdvancedScheduling(Group group) {
        var settings = new GroupChatPage(View.SCHEDULING, group);
        var session = Minecraft.getInstance().getConnection();
        settings.session = session;
        boolean ordinary = settings.supportsOrdinaryParticipation() || settings.supportsTextScheduling()
                || settings.supportsScheduling();
        boolean opening = settings.supportsScheduling() || settings.supportsAutonomy()
                || settings.supportsIdleRoster() || settings.supportsIdleQuota();
        boolean continuation = settings.supportsHighBudget() || settings.supportsCadence() || settings.supportsWaitPolicy();
        var home = new GroupSchedulingHomePage(group, session);
        home.sections(List.of(
                new GroupSchedulingHomePage.Section("arrangement", List.of(
                        new GroupSchedulingHomePage.Entry("ordinary", ordinary
                            ? () -> openSchedulingForm(group, SchedulingForm.ORDINARY) : null),
                        new GroupSchedulingHomePage.Entry("opening", opening
                            ? () -> openSchedulingForm(group, SchedulingForm.OPENING) : null))),
                new GroupSchedulingHomePage.Section("conversation", List.of(
                        new GroupSchedulingHomePage.Entry("continuation", continuation
                            ? () -> openSchedulingForm(group, SchedulingForm.CONTINUATION) : null),
                        new GroupSchedulingHomePage.Entry("history", settings.supportsHistory()
                                ? () -> openSchedulingForm(group, SchedulingForm.HISTORY) : null))),
                new GroupSchedulingHomePage.Section("other", List.of(
                        new GroupSchedulingHomePage.Entry("payment",
                                GroupDialoguePaymentClient.available(session) && GroupDialoguePaymentClient.secure(session)
                                        ? () -> GroupPlanPage.openModel(group) : null,
                                GroupDialoguePaymentClient.available(session)
                                        ? "payment.help.insecure" : "payment.help.outdated")
                                .withValue(home::sponsorValue),
                        new GroupSchedulingHomePage.Entry("sharing", GroupMediaOutletPage.supported(session)
                                ? () -> PhoneOverlay.pushPage(new GroupMediaOutletPage(group.id(), session)) : null),
                        new GroupSchedulingHomePage.Entry("outing", GroupOutingPage.available()
                                ? () -> PhoneOverlay.pushPage(new GroupOutingPage(group)) : null),
                        new GroupSchedulingHomePage.Entry("ask", settings.supportsQuestionFacts()
                                ? () -> openSchedulingForm(group, SchedulingForm.ASK) : null))),
                new GroupSchedulingHomePage.Section("members", List.of(
                        new GroupSchedulingHomePage.Entry("member_list", () -> openMemberList(group))))));
        PhoneOverlay.pushPage(home);
    }

    private static void openMemberList(Group group) {
        var page = new GroupChatPage(View.MEMBERS, group);
        page.settingsView = SettingsView.ALL_MEMBERS;
        page.standaloneMembers = true;
        PhoneOverlay.pushPage(page);
    }

    private BudgetPreset suggestedScene;

    static void reviewOpening(Group group, BudgetPreset plan) {
        var page = new GroupChatPage(View.SCHEDULING, group);
        page.schedulingForm = SchedulingForm.OPENING;
        page.suggestedScene = plan;
        PhoneOverlay.pushPage(page);
    }

    private static void openSchedulingForm(Group group, SchedulingForm form) {
        var page = new GroupChatPage(View.SCHEDULING, group);
        page.schedulingForm = form;
        PhoneOverlay.pushPage(page);
    }

    static GroupChatPage chat(Group group) { return new GroupChatPage(View.CHAT, group); }

    static GroupChatPage openAt(GroupWindow window, String id, long sequence) {
        var page = chat(window.group());
        if (!(window.group().id() + ":" + sequence).equals(id)) throw new IllegalArgumentException("Invalid group focus");
        page.initialWindow = window;
        page.focusedSequence = sequence;
        return page;
    }

    static GroupChatPage creation(boolean nearby) {
        return new GroupChatPage(nearby ? View.NEARBY : View.CONTACT_CREATE, null);
    }

    GroupChatPage(DemoSpacePages owner, com.huhutalk.client.space.DemoGroupSource.View demo) {
        selectForScheduling = false;
        this.demoOwner = owner;
        this.demo = demo;
        view = View.CHAT;
        input = null;
        extensions = null;
        media = new GroupChatMedia(this, demo.definition().id(), demo::image);
    }

    public boolean isConversation() { return view == View.CHAT; }

    public boolean isDemo() {
        return demo != null;
    }

    public boolean belongsTo(DemoSpacePages owner) {
        return demoOwner != null && demoOwner == owner;
    }

    boolean showsDemo(DemoSpacePages owner, com.huhutalk.client.space.DemoGroupSource.View group) {
        return belongsTo(owner) && demo == group;
    }

    private void refreshDemoRows() {
        int count = demo.messages().size();
        if (demoRows == count) return;
        boolean follow = scrollOffset() >= maxScroll();
        demoRows = count;
        wraps = null;
        if (follow) setScrollOffset(maxScroll());
    }

    private GroupChatPage(View view, Group group) {
        this(view, group, false);
    }

    private GroupChatPage(View view, Group group, boolean selectForScheduling) {
        this.selectForScheduling = selectForScheduling;
        demoOwner = null;
        demo = null;
        this.view = view;
        this.group = group;
        extensions = view == View.CHAT ? new ChatPage(this) : null;
        media = view == View.CHAT ? new GroupChatMedia(this, group.id()) : null;
        input = new PhoneTextArea().visibleLines(view == View.CHAT ? 2 : 1)
                .maxLength(view == View.CHAT ? GroupChat.MAX_TEXT : view == View.NEARBY ? 4 : GroupChat.MAX_NAME)
                .placeholder(tr(switch (view) {
                    case CHAT -> group.members().stream().anyMatch(member -> member.actor().kind() == GroupChat.Kind.MAID)
                            ? "picnic.placeholder" : "text_or_resolve";
                    case CONTACT_CREATE -> "search_contacts";
                    case GROUPS -> "search_groups";
                    case MEMBERS -> "search_members";
                    case NEARBY -> "nearby_code";
                    default -> "name";
                }))
                .onCommit(ignored -> {
                    if (view == View.CONTACT_CREATE || view == View.GROUPS) setScrollOffset(0);
                    if (view == View.MEMBERS) setScrollOffset(0);
                    dirty();
                });
    }

    public static boolean available() {
        var connection = Minecraft.getInstance().getConnection();
        return connection != null && NetworkRegistry.hasChannel(connection, Request.TYPE.id())
                && NetworkRegistry.hasChannel(connection, Response.TYPE.id());
    }

    static String tr(String key, Object... args) {
        return PhoneText.tr("gui.huhutalk.group_chat." + key, args);
    }

    @Override public void onOpen() {
        autonomyNotice = null; autonomyShown = false;
        pop.reset();
        if (demo != null) {
            demoOwner.ownGroupMedia(media);
            return;
        }
        resetItems();
        memberMenuMotion.reset();
        memberMenu = null;
        groupAvatarDrawer.reset();
        if (coveredPlayback != null) {
            messages.clear();
            playback.clearThrough(Long.MAX_VALUE);
            wraps = null;
            historyLoaded = false;
        }
        if (session != null && session != Minecraft.getInstance().getConnection()) {
            coveredPlayback = null;
            playback.clearThrough(Long.MAX_VALUE);
            return;
        }
        session = Minecraft.getInstance().getConnection();
        if (!available() || removed) {
            coveredPlayback = null;
            return;
        }
        if (coveredPlayback != null && !coveredPlayback.group().equals(group.id())) coveredPlayback = null;
        queueMaidAvatars(candidates.values());
        switch (view) {
            case GROUPS -> reloadGroups();
            case CREATE, CONTACT_CREATE, ADD_MAIDS, INVITE -> loadCandidates();
            case CHAT -> {
                forwardBubbles.open();
                GroupAvatar.refreshStickers();
                extensions.showSelectedGroupImage();
                if (initialWindow != null) {
                    jumpWindow = true;
                    applyTimeline(initialWindow, Direction.AROUND);
                    initialWindow = null;
                    centerFocus = true;
                    break;
                }
                if (jumpWindow && coveredPlayback == null) break;
                if (coveredPlayback != null) {
                    jumpWindow = windowNewer = false;
                    centerFocus = false;
                }
                messages.clear();
                playback.clearThrough(Long.MAX_VALUE);
                wraps = null;
                historyLoaded = false;
                renderedThrough = acknowledgedThrough = nextReadAttempt = 0;
                more = true;
                if (idle()) {
                    loadHistory();
                    openingHistory = pending;
                }
            }
            case MEMBERS -> {
                GroupAvatar.refreshStickers();
                quickPlan = null;
                panel = null;
                if (GroupPlanPage.supported(com.huhutalk.client.social.SocialSettingsClient.Session.current())) {
                    quickPlan = new GroupPlanPage(group);
                    if (GroupPlanPanel.supported(com.huhutalk.client.social.SocialSettingsClient.Session.current())
                            && group.members().stream().anyMatch(m -> m.actor().kind() == GroupChat.Kind.MAID)) {
                        panel = new GroupPlanPanel(this,group);
                        panel.refresh();
                    } else quickPlan.refresh();
                }
                optionsLoaded = false;
                if (supportsOptions()) request(Action.OPTIONS, group.id(), 0, "", List.of(), false);
            }
            case NEARBY -> { }
            case SCHEDULING -> {
                switch (schedulingForm) {
                    case LEGACY -> loadScheduling();
                    case ORDINARY -> loadOrdinaryReplySettings();
                    case OPENING -> loadOpeningSettings();
                    case CONTINUATION -> loadContinuationSettings();
                    case HISTORY -> sendHistory(null, null);
                    case ASK -> loadGroupHelp();
                }
            }
        }
    }

    public void discardCoveredPlayback() {
        if (coveredPlayback == null) return;
        coveredPlayback = null;
        jumpWindow = windowNewer = centerFocus = false;
        messages.clear();
        playback.clearThrough(Long.MAX_VALUE);
        wraps = null;
        historyLoaded = false;
    }

    public boolean isCoverFor(GroupChatPage chat) {
        return demo == null && view == View.MEMBERS && (chatPage == chat || callOrigin == chat)
                && group != null && chat.group != null && group.id().equals(chat.group.id())
                && (session == null || session == chat.session);
    }

    @Override public void onClose() {
        autonomyNotice = null; autonomyShown = false;
        panel = null;
        scheduleMenus.forEach(menu -> menu.setExpanded(false).finishExpansion());
        scheduleMenus.clear();
        scheduleSwitches.clear();
        resetOrdinaryParticipation();
        forwardBubbles.close();
        forwardAttempt = null;
        openingHistory = null;
        historyRetryGroup = null;
        resetItems();
        if (demo != null) {
            demoOwner.releaseGroupMedia(media);
            return;
        }
        groupDial = null;
        groupDialFirstFrame = 0L;
        goalControls.reset();
        coveredPlayback = null;
        if (view == View.CHAT && sameSession() && !removed && group.member(self()) != null
                && PhoneOverlay.isGroupChatCover(this)) {
            var timing = playback.timing();
            var source = messages.get(timing.sequence());
            coveredPlayback = new CoveredPlayback(group.id(), source == null ? null : sourceIdentity(source),
                    timing, historyAnchor());
        } else {
            flushPlayback();
        }
        heldMember = null;
        heldMemberDuringMenuExit = false;
        heldQuote = null;
        avatarShakeStarted = 0;
        if (extensions != null) {
            extensions.closeGroupExtensions();
            media.clear();
        }
        pending = null;
        timeline.clear();
        deferred = null;
        cancelSponsorRead();
        clearBudgetReads();
        sponsorSource = null;
        sponsorNotice = "";
        sponsorRetryAt = 0;
        pendingIdleQuota = null;
        idleQuotaSnapshot = null;
        idleQuotaDraft = null;
        idleQuotaEditable = false;
        idleQuotaStatus = "";
        pendingTextScheduling = null;
        pendingIdleRoster = null;
        idleRoster = null;
        idleRosterStatus = "";
        pendingAutonomy = null;
        pendingHigh = null;
        pendingWaitPolicy = null;
        waitPolicySnapshot = null;
        waitPolicyCanEdit = false;
        waitPolicyStatus = "";
        pendingCadence = null;
        cadenceSnapshot = null;
        cadenceCanEdit = false;
        cadenceStatus = "";
        highSnapshot = null;
        highCanEdit = false;
        highStatus = "";
        pendingHistory = null;
        historySnapshot = null;
        historyDraft = null;
        historyCanEdit = false;
        historyStatus = "";
        autonomySnapshot = null;
        autonomyDraft = null;
        autonomyCanEdit = false;
        autonomyStatus = "";
        textSnapshot = null;
        textDraft = null;
        textCanEdit = false;
        textStatus = "";
        pendingMaidAvatars.clear();
        avatarGroup = null;
        mentionStart = -1;
        memberMenu = null;
        memberMenuMotion.reset();
        confirmation = null;
        confirmTarget = null;
        editingName = null;
        groupAvatarDrawer.reset();
        avatarSources = false;
    }

    @SubscribeEvent
    public static void tick(ClientTickEvent.Post event) {
        AskAiSession.tick();
        GroupFollowUp.tick();
        GroupInboxClient.tick();
        GroupMediaClient.tick();
        GroupAvatar.syncConnection();
        GroupItemPage.tick();
        GroupOutingPage.tick();
        if (PhoneOverlay.getCurrentPage() instanceof GroupDialoguePaymentPage payment) payment.tickReadRetry();
        if (PhoneOverlay.getCurrentPage() instanceof GroupSchedulingHomePage manage) manage.tick();
        if (PhoneOverlay.getCurrentPage() instanceof GroupTracePage trace) trace.tick();
        if (PhoneOverlay.getCurrentPage() instanceof GroupRepairPage repair) repair.tick();
        if (PhoneOverlay.getCurrentPage() instanceof GroupBudgetPage budget) budget.tick();
        if (PhoneOverlay.getCurrentPage() instanceof GroupPlanPage plan) plan.tick();
        if (PhoneOverlay.getCurrentPage() instanceof GroupChatPage members && members.quickPlan != null)
            members.quickPlan.tick();
        if (PhoneOverlay.getCurrentPage() instanceof GroupChatPage members && members.panel != null)
            members.panel.tick();
        // 群问问 AI 的只读回执由本页路由；超时和页面打开后的会话变化也复用客户端 tick。
        if (PhoneOverlay.getCurrentPage() instanceof AskAiPage ask) {
            ask.tickGroupRead();
            // 桌面群名预检也在同一 tick 串行推进页面，保持每次只发一个未决 UUID。
            ask.tickGroupDirectory();
            return;
        }
        if (!(PhoneOverlay.getCurrentPage() instanceof GroupChatPage page) || page.demo != null) return;
        if (!page.sameSession()) {
            page.invalidateBudgetReads();
            page.coveredPlayback = null;
            page.playback.clearThrough(Long.MAX_VALUE);
            page.openingHistory = null;
            page.historyRetryGroup = null;
            if (page.media != null) page.media.clear();
            return;
        }
        if (page.view == View.CHAT) page.advancePlayback();
        page.retryOpeningHistory();
        if (!page.current()) return;
        if (page.removed) {
            PhoneOverlay.popPage();
            return;
        }
        if (page.view == View.CHAT) {
            page.refreshItems();
            if (PhoneOverlay.isPhoneEntered() && AutonomyClient.bind(page.group.id())) {
                AutonomyClient.pending();
                AutonomyClient.poll();
                var candidate = AutonomyClient.notice();
                if (candidate != com.huhutalk.core.social.AutonomyService.Notice.NONE) {
                    if (page.autonomyNotice != candidate) {
                        boolean follow = page.autonomyNotice == null && page.scrollOffset() >= page.maxScroll() && !page.windowNewer;
                        page.autonomyNotice = candidate; page.autonomyShown = false; dirty();
                        if (follow) page.setScrollOffset(Integer.MAX_VALUE);
                    }
                } else if (AutonomyClient.state() != null && page.autonomyNotice != null) {
                    page.autonomyNotice = null; page.autonomyShown = false; dirty();
                }
            } else if (page.autonomyNotice != null) { page.autonomyNotice = null; page.autonomyShown = false; dirty(); }
        }
        if (page.groupDial != null) {
            var dial = page.groupDial;
            if (!PhoneOverlay.isPhoneEntered() || !dial.group().members().equals(page.group.members())) {
                page.groupDial = null;
                dirty();
            } else if (page.groupDialFirstFrame != 0L
                    && System.nanoTime() - page.groupDialFirstFrame >= 1_000_000_000L) {
                page.groupDial = null;
                var current = GroupVideoClient.state(dial.group().id());
                if (current != null && (current.status() == com.huhutalk.network.GroupVideoPayloads.Status.JOINED
                        || current.status() == com.huhutalk.network.GroupVideoPayloads.Status.INVITED)) {
                    PhoneOverlay.pushPage(VideoCallPage.forGroup(dial.group().id(), dial.group().name()));
                } else if (GroupVideoClient.selectionAvailable() && (!dial.voice() || GroupVideoClient.voiceAvailable())) {
                    GroupVideoClient.openSelected(dial.group().id(), dial.voice(), dial.members());
                    PhoneOverlay.pushPage(VideoCallPage.forGroup(dial.group().id(), dial.group().name(), dial.voice()));
                }
                return;
            }
        }
        if (page.view == View.CHAT) page.goalControls.tick(page.group.id(), "");
        if (page.deferred != null) {
            Response receipt = page.deferred;
            page.deferred = null;
            page.accept(receipt);
        }
        if (page.media != null && PhoneOverlay.isPhoneEntered()) page.media.tick();
        page.prepareMaidAvatar();
        page.timeline.pending();
        if (page.pending != null && System.nanoTime() - page.deadline >= 0) {
            page.pending = null;
            page.openingHistory = null;
            page.coveredPlayback = null;
            page.status = tr("timeout");
            dirty();
        }
        long now = System.nanoTime();
        if (page.view == View.SCHEDULING) {
            if (page.budgetScope != null && !page.budgetScope.equals(page.currentBudgetScope())) {
                page.invalidateBudgetReads();
                page.dirty();
            }
            page.tickSponsorRead(now);
            if (page.schedulingForm == SchedulingForm.ASK && page.openGroupHelpWhenReady
                    && !page.groupHelpLoading() && page.groupSettingsAvailable()) {
                page.openGroupHelpWhenReady = false;
                page.openScopedGroupHelp();
                return;
            }
        }
        if (page.view == View.SCHEDULING && page.pendingIdleQuota != null && now - page.idleQuotaDeadline >= 0) {
            page.pendingIdleQuota = null;
            page.idleQuotaStatus = tr("timeout");
            dirty();
        }
        if (page.pendingOrdinary != null && now - page.ordinaryDeadline >= 0) {
            page.resetOrdinaryParticipation();
            page.ordinaryStatus = tr("timeout");
            page.dirty();
        }
        if (page.view == View.SCHEDULING && page.pendingTextScheduling != null
                && now - page.textDeadline >= 0) {
            page.pendingTextScheduling = null;
            page.clearTextProfile(tr("timeout"));
        }
        if (page.view == View.SCHEDULING && page.pendingIdleRoster != null
                && now - page.idleRosterDeadline >= 0) {
            page.pendingIdleRoster = null;
            page.idleRosterStatus = tr("timeout");
            page.dirty();
        }
        if (page.view == View.SCHEDULING && page.pendingAutonomy != null
                && now - page.autonomyDeadline >= 0) {
            page.pendingAutonomy = null;
            page.autonomyStatus = tr("timeout");
            dirty();
        }
        if (page.view == View.SCHEDULING && page.pendingHigh != null && now - page.highDeadline >= 0) {
            page.pendingHigh = null;
            page.highCanEdit = false;
            page.highStatus = tr("timeout");
            dirty();
        }
        if (page.view == View.SCHEDULING && page.pendingWaitPolicy != null
                && now - page.waitPolicyDeadline >= 0) {
            page.pendingWaitPolicy = null;
            page.waitPolicySnapshot = null;
            page.waitPolicyCanEdit = false;
            page.waitPolicyStatus = tr("timeout");
            dirty();
        }
        if (page.view == View.SCHEDULING && page.pendingCadence != null && now - page.cadenceDeadline >= 0) {
            page.pendingCadence = null;
            page.cadenceStatus = tr("timeout");
            page.cadenceCanEdit = false;
            dirty();
        }
        if (page.cadenceInput.focused()) dirty();
        if (page.view == View.SCHEDULING && page.pendingHistory != null && now - page.historyDeadline >= 0) {
            page.pendingHistory = null;
            page.historyStatus = tr("timeout");
            dirty();
        }
        if (page.view == View.CONTACT_CREATE && page.more && page.idle()
                && page.status.isEmpty() && now - page.nextCandidates >= 0) page.loadCandidates();
        if (page.roomExpires != 0 && now - page.roomExpires >= 0) {
            page.roomExpires = 0;
            page.status = tr("nearby_expired");
            dirty();
        }
        page.acknowledgeRenderedHistory();
        if (page.extensions != null) page.extensions.tickGroupExtensions();
        if (page.input.focused() || page.nameInput.focused()) dirty();
        if (page.heldMember != null && page.avatarShakeStarted != 0
                && shakeElapsedMillis(page.avatarShakeStarted) <= AVATAR_SHAKE_MS + 50) dirty();
        if (page.view == View.CHAT && !page.jumpWindow && page.historyLoaded && page.more && page.idle()
                && page.scrollOffset() == 0 && now >= page.nextCandidates && page.status.isEmpty()
                && page.contentHeight() > page.contentViewHeight()) page.loadHistory();
    }

    private void queueMaidAvatars(Iterable<Member> members) {
        if (!MaidModPresence.isLoaded()) return;
        for (Member member : members) {
            if (member.actor().kind() == GroupChat.Kind.MAID) pendingMaidAvatars.add(member.actor().id().toString());
        }
    }

    private void prepareMaidAvatar() {
        if (avatarGroup != group) {
            avatarGroup = group;
            if (group != null) queueMaidAvatars(group.members());
        }
        // Capture at most one portrait per tick, before the phone draws into either render target.
        if (!pendingMaidAvatars.isEmpty()) PhoneStatusBanner.prepareMaidAvatar(pendingMaidAvatars.removeFirst());
    }

    private void acknowledgeRenderedHistory() {
        long now = System.nanoTime();
        if (!PhoneOverlay.isPhoneEntered() || renderedThrough <= acknowledgedThrough || now < nextReadAttempt
                || !NetworkRegistry.hasChannel(session, ReadThrough.TYPE.id())) return;
        nextReadAttempt = now + TimeUnit.SECONDS.toNanos(1);
        PacketDistributor.sendToServer(new ReadThrough(group.id(), renderedThrough));
    }

    public static void receiveRead(ReadThrough receipt, Player player) {
        GroupInboxClient.receive(receipt, player);
        if (player == Minecraft.getInstance().player && PhoneOverlay.getCurrentPage() instanceof GroupChatPage page
                && page.view == View.CHAT && page.sameSession() && page.group.id().equals(receipt.group())) {
            page.acknowledgedThrough = Math.max(page.acknowledgedThrough, receipt.sequence());
        }
    }

    public static void receive(Response response, Player player) {
        GroupInboxClient.receive(response, player);
        // 桌面问问 AI 的群目录回执：只在实际本地玩家、当前仍是同一 Ask 页面且请求 UUID
        // 就是该页未决目录请求时窄分流；正常群页面路由继续保留。
        if (player == Minecraft.getInstance().player
                && PhoneOverlay.getCurrentPage() instanceof AskAiPage ask
                && ask.awaitsGroupDirectory(response.request())) {
            ask.receiveGroupDirectory(response);
        }
        if (player == Minecraft.getInstance().player
                && PhoneOverlay.getCurrentPage() instanceof GroupChatPage page && page.sameSession()) {
            if (response.request() == null && page.callOrigin != null && page.callOrigin.sameSession()) {
                page.callOrigin.accept(response);
            }
            if (page.current() || response.request() == null) page.accept(response);
            else if (page.pending != null && page.pending.id().equals(response.request())) page.deferred = response;
        }
    }

    public boolean supportsTextScheduling() {
        return sameSession() && NetworkRegistry.hasChannel(session, GroupTextSchedulingPayloads.Request.TYPE.id())
                && NetworkRegistry.hasChannel(session, GroupTextSchedulingPayloads.Result.TYPE.id());
    }

    public boolean requestTextScheduling(GroupTextSchedulingPayloads.Request request,
            java.util.function.Consumer<GroupTextSchedulingPayloads.Result> callback) {
        if (!current() || group == null || !group.id().equals(request.group()) || !supportsTextScheduling()) {
            return false;
        }
        pendingTextScheduling = new PendingTextScheduling(request.id(), request.group(),
                java.util.Objects.requireNonNull(callback));
        PacketDistributor.sendToServer(request);
        return true;
    }

    public static void receiveTextScheduling(GroupTextSchedulingPayloads.Result result, Player player) {
        if (player != Minecraft.getInstance().player) return;
        // 群问问 AI 使用同一只读请求；只有当前页面就是它时才窄分流，避免抢占群设置页回执。
        if (PhoneOverlay.getCurrentPage() instanceof AskAiPage ask) {
            ask.receiveGroupTextScheduling(result);
            return;
        }
        if (!(PhoneOverlay.getCurrentPage() instanceof GroupChatPage page)
                || !page.current() || !page.sameSession() || page.group == null) return;
        var pending = page.pendingTextScheduling;
        if (pending == null || !pending.id().equals(result.id()) || !pending.group().equals(result.group())) return;
        page.pendingTextScheduling = null;
        if (page.group.id().equals(result.group())) pending.callback().accept(result);
    }

    private boolean supportsHighBudget() {
        return sameSession() && NetworkRegistry.hasChannel(session, GroupAutonomyPayloads.HighRequest.TYPE.id())
                && NetworkRegistry.hasChannel(session, GroupAutonomyPayloads.HighResult.TYPE.id());
    }

    private boolean highBudgetEffective() {
        return supportsHighBudget() && highSnapshot != null && !highSnapshot.disabled()
                && highSnapshot.effective();
    }

    private void sendHighBudget(boolean edit) {
        if (view != View.SCHEDULING || PhoneOverlay.getCurrentPage() != this || !current() || group == null
                || pendingHigh != null || !supportsHighBudget()) return;
        var expected = edit ? highSnapshot : null;
        if (edit && (expected == null || !highCanEdit)) return;
        pendingHigh = new GroupAutonomyPayloads.HighRequest(UUID.randomUUID(), group.id(), expected,
                edit ? !expected.enabled() : null);
        highCanEdit = false;
        highStatus = tr("loading");
        highDeadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(8);
        PacketDistributor.sendToServer(pendingHigh);
        dirty();
    }

    public static void receiveHighBudget(GroupAutonomyPayloads.HighResult result, Player player) {
        if (player != Minecraft.getInstance().player || !(PhoneOverlay.getCurrentPage() instanceof GroupChatPage page)
                || page.view != View.SCHEDULING || !page.current() || !page.sameSession() || page.group == null) return;
        var pending = page.pendingHigh;
        if (pending == null || !pending.id().equals(result.id()) || !pending.group().equals(result.group())
                || !page.group.id().equals(result.group())) return;
        page.pendingHigh = null;
        if (result.status() == Status.OK && result.snapshot() != null) {
            page.highSnapshot = result.snapshot();
            page.highCanEdit = result.canEdit();
            page.highStatus = "";
            if (pending.expected() != null) {
                page.resetOrdinaryParticipation();
                page.sendOrdinaryParticipation(null);
            }
        } else {
            page.highCanEdit = false;
            page.highStatus = result.status() == Status.CONFLICT ? tr("scheduling_conflict")
                    : tr("autonomy_failed", tr(result.status() == Status.OK ? "error" : result.status().name().toLowerCase(Locale.ROOT)));
        }
        dirty();
    }

    private boolean supportsWaitPolicy() {
        return sameSession() && NetworkRegistry.hasChannel(session, GroupAutonomyPayloads.WaitPolicyRequest.TYPE.id())
                && NetworkRegistry.hasChannel(session, GroupAutonomyPayloads.WaitPolicyResult.TYPE.id());
    }

    private void sendWaitPolicy(GroupAutonomyPayloads.WaitPolicy policy) {
        if (view != View.SCHEDULING || group == null || !current() || PhoneOverlay.getCurrentPage() != this
                || pendingWaitPolicy != null || !supportsWaitPolicy()
                || policy != null && (!waitPolicyCanEdit || waitPolicySnapshot == null)) return;
        Long version = policy == null ? null : waitPolicySnapshot.version();
        pendingWaitPolicy = new GroupAutonomyPayloads.WaitPolicyRequest(UUID.randomUUID(), group.id(), version, policy);
        waitPolicyDeadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(8);
        waitPolicyStatus = tr("loading");
        PacketDistributor.sendToServer(pendingWaitPolicy);
        dirty();
    }

    public static void receiveWaitPolicy(GroupAutonomyPayloads.WaitPolicyResult result, Player player) {
        if (player != Minecraft.getInstance().player || !(PhoneOverlay.getCurrentPage() instanceof GroupChatPage page)
                || page.view != View.SCHEDULING || !page.current() || !page.supportsWaitPolicy() || page.group == null) return;
        var pending = page.pendingWaitPolicy;
        if (pending == null || System.nanoTime() - page.waitPolicyDeadline >= 0
                || !pending.id().equals(result.id()) || !pending.group().equals(result.group())
                || !page.group.id().equals(result.group())) return;
        page.pendingWaitPolicy = null;
        page.waitPolicyCanEdit = result.status() == Status.OK && result.canEdit();
        page.waitPolicySnapshot = result.status() == Status.OK ? result.snapshot() : null;
        page.waitPolicyStatus = page.waitPolicySnapshot != null ? pending.policy() == null ? "" : tr("scheduling_saved")
                : result.status() == Status.CONFLICT ? tr("scheduling_conflict")
                : tr("autonomy_failed", tr(result.status().name().toLowerCase(Locale.ROOT)));
        dirty();
    }

    private List<OrdinaryRow> waitPolicyRows() {
        if (!supportsWaitPolicy()) return List.of();
        var rows = new ArrayList<OrdinaryRow>();
        var snapshot = waitPolicySnapshot;
        rows.add(new OrdinaryRow(snapshot == null ? tr("wait_policy_title")
                : tr("wait_policy_value", waitPolicyName(snapshot.policy()), snapshot.version()), null));
        if (!waitPolicyStatus.isEmpty()) rows.add(new OrdinaryRow(waitPolicyStatus, null));
        if (snapshot != null && waitPolicyCanEdit && pendingWaitPolicy == null) {
            waitMenu.options(java.util.Arrays.stream(GroupAutonomyPayloads.WaitPolicy.values())
                    .map(GroupChatPage::waitPolicyName).toArray(String[]::new)).selected(snapshot.policy().ordinal());
            rows.add(new OrdinaryRow("", null, null, waitMenu));
        }
        if (pendingWaitPolicy == null) rows.add(new OrdinaryRow(tr("wait_policy_refresh"), () -> sendWaitPolicy(null)));
        return rows;
    }

    private static String waitPolicyName(GroupAutonomyPayloads.WaitPolicy policy) {
        return tr("wait_policy_" + policy.name().toLowerCase(Locale.ROOT));
    }

    private boolean supportsCadence() {
        return sameSession() && NetworkRegistry.hasChannel(session, GroupAutonomyPayloads.CadenceRequest.TYPE.id())
                && NetworkRegistry.hasChannel(session, GroupAutonomyPayloads.CadenceResult.TYPE.id());
    }

    private void sendCadence(GroupAutonomyPayloads.CadenceSnapshot expected, Integer seconds) {
        if (view != View.SCHEDULING || PhoneOverlay.getCurrentPage() != this || !current() || group == null
                || pendingCadence != null || !supportsCadence()
                || (expected != null && (!cadenceCanEdit || !expected.equals(cadenceSnapshot)))) return;
        pendingCadence = new GroupAutonomyPayloads.CadenceRequest(UUID.randomUUID(), group.id(), expected, seconds);
        cadenceStatus = tr("loading");
        cadenceDeadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(8);
        PacketDistributor.sendToServer(pendingCadence);
        dirty();
    }

    public static void receiveCadence(GroupAutonomyPayloads.CadenceResult result, Player player) {
        if (player != Minecraft.getInstance().player || !(PhoneOverlay.getCurrentPage() instanceof GroupChatPage page)
                || page.view != View.SCHEDULING || !page.current() || !page.sameSession() || page.group == null) return;
        var pending = page.pendingCadence;
        if (pending == null || !pending.id().equals(result.id()) || !pending.group().equals(result.group())
                || !page.group.id().equals(result.group())) return;
        page.pendingCadence = null;
        page.cadenceCanEdit = result.status() == Status.OK && result.canEdit();
        page.cadenceSnapshot = result.status() == Status.OK ? result.snapshot() : null;
        page.cadenceStatus = page.cadenceSnapshot != null ? "" : result.status() == Status.CONFLICT
                ? tr("scheduling_conflict") : tr("autonomy_failed", tr(result.status().name().toLowerCase(Locale.ROOT)));
        dirty();
    }

    private void editCadence() {
        var expected = cadenceSnapshot;
        if (!cadenceCanEdit || pendingCadence != null || expected == null) return;
        cadenceInput.value(Integer.toString(expected.seconds())).onCommit(value -> {
            if (PhoneOverlay.getCurrentPage() != this || !current() || !sameSession()) return;
            int seconds;
            try {
                seconds = Integer.parseInt(value.strip());
                if (seconds <= 0) throw new NumberFormatException();
            } catch (NumberFormatException invalid) {
                cadenceStatus = tr("cadence_invalid");
                dirty();
                return;
            }
            sendCadence(expected, seconds);
        });
        Minecraft.getInstance().setScreen(new PhoneTextCaptureScreen(cadenceInput));
    }

    private int cadenceRows() {
        return supportsCadence() ? 6 : 0;
    }

    private void renderCadence(GuiGraphics g, int x, int y, int rh) {
        if (!supportsCadence()) return;
        var snapshot = cadenceSnapshot;
        label(g, snapshot == null ? tr("cadence_title") : tr("cadence_value", snapshot.seconds(),
                tr("cadence_" + snapshot.source().name().toLowerCase(Locale.ROOT))), x, y, rowWidth(), rh);
        String activity = highSnapshot == null ? tr("loading")
                : tr(highBudgetEffective() ? "cadence_active" : "cadence_inactive");
        label(g, cadenceStatus.isEmpty() ? activity : cadenceStatus, x, y + rh, rowWidth(), rh);
        label(g, tr("cadence_help"), x, y + 2 * rh, rowWidth(), rh);
        boolean editable = cadenceCanEdit && pendingCadence == null && snapshot != null;
        if (cadenceInput.focused()) {
            cadenceInput.bounds(0, 0, rowWidth(), rh);
            cadenceInput.render(g, x, y + 3 * rh);
        } else {
            button(g, tr("cadence_edit"), x, y + 3 * rh, rowWidth(), editable);
        }
        button(g, tr("cadence_restore"), x, y + 4 * rh, rowWidth(),
                editable && snapshot.source() == GroupAutonomyPayloads.CadenceSource.GROUP);
        button(g, tr("cadence_refresh"), x, y + 5 * rh, rowWidth(), pendingCadence == null);
    }

    public boolean supportsAutonomy() {
        return sameSession() && NetworkRegistry.hasChannel(session, GroupAutonomyPayloads.Request.TYPE.id())
                && NetworkRegistry.hasChannel(session, GroupAutonomyPayloads.Result.TYPE.id());
    }

    public boolean requestAutonomy(GroupAutonomyPayloads.Request request,
            java.util.function.Consumer<GroupAutonomyPayloads.Result> callback) {
        if (view != View.SCHEDULING || PhoneOverlay.getCurrentPage() != this || pendingAutonomy != null
                || !current() || group == null || !group.id().equals(request.group()) || !supportsAutonomy()) {
            return false;
        }
        pendingAutonomy = new PendingAutonomy(request.id(), request.group(),
                java.util.Objects.requireNonNull(callback));
        autonomyDeadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(8);
        PacketDistributor.sendToServer(request);
        return true;
    }

    public static void receiveAutonomy(GroupAutonomyPayloads.Result result, Player player) {
        if (player != Minecraft.getInstance().player
                || !(PhoneOverlay.getCurrentPage() instanceof GroupChatPage page)
                || !page.current() || !page.sameSession() || page.group == null) return;
        if (page.view != View.SCHEDULING) return;
        var pending = page.pendingAutonomy;
        if (pending == null || !pending.id().equals(result.id()) || !pending.group().equals(result.group())) return;
        page.pendingAutonomy = null;
        if (page.group.id().equals(result.group())) pending.callback().accept(result);
    }

    public static void receiveOptions(OptionsUpdate update, Player player) {
        if (player != Minecraft.getInstance().player) return;
        var row = GroupInboxClient.row(update.group());
        GroupInboxClient.receive(update, player);
        var current = PhoneOverlay.getCurrentPage();
        if (current instanceof GroupChatPage page && page.sameSession()) {
            page.applyOptions(update);
            if (page.chatPage != null && page.chatPage.sameSession()) page.chatPage.applyOptions(update);
            if (page.callOrigin != null && page.callOrigin.sameSession()) page.callOrigin.applyOptions(update);
        }
        if (update.notice() == Notice.NONE || row == null) return;
        var newMessages = GroupInboxClient.consumeMessageNotice(update.group());
        if (com.huhutalk.client.settings.HuhuTalkClientSettings.isDndEnabled()) return;
        boolean open = PhoneOverlay.isPhoneEntered() && current instanceof GroupChatPage page
                && page.demo == null && page.view == View.CHAT && page.group != null
                && page.group.id().equals(update.group());
        if (!newMessages.isEmpty()) {
            if (open && current instanceof GroupChatPage page && !page.windowNewer) {
                page.pendingReceiveSounds.addAll(newMessages);
                page.playRevealedReceiveSounds();
            } else if (!open) com.huhutalk.init.HuhuTalkSounds.playMsgReceiveOuter();
        }
        if (update.notice() == Notice.MENTION || !open) {
            String key = update.notice() == Notice.MENTION ? "notice_mention" : "notice";
            player.displayClientMessage(Component.translatable("gui.huhutalk.group_chat." + key, row.group().name()), true);
        }
    }

    private void applyOptions(OptionsUpdate update) {
        if (update.notice() != Notice.NONE) return;
        if (update.removed()) groups.remove(update.group());
        if (group == null || !group.id().equals(update.group())) return;
        if (update.removed()) {
            removed = true;
            invalidateBudgetReads();
            coveredPlayback = null;
            messages.clear();
            wraps = null;
            playback.clearThrough(Long.MAX_VALUE);
            forwardBubbles.close();
            pending = null;
            openingHistory = null;
            historyRetryGroup = null;
            if (media != null) media.clear();
            return;
        }
        muted = update.muted();
        latestSequence = Math.max(latestSequence, update.latest());
        optionsLoaded = true;
        if (update.clearedThrough() > clearedThrough) {
            clearedThrough = update.clearedThrough();
            messages.headMap(clearedThrough, true).clear();
            messages.replaceAll((sequence, message) -> message.visibleAfter(clearedThrough));
            if (draftQuote != null && draftQuote.sequence() <= clearedThrough) draftQuote = null;
            playback.clearThrough(clearedThrough);
            if (coveredPlayback != null && coveredPlayback.timing().sequence() <= clearedThrough) {
                coveredPlayback = null;
            }
            if (media != null) media.clear();
            wraps = null;
        }
        for (Member member : update.former()) former.put(member.actor(), member);
        dirty();
    }

    private boolean current() {
        return PhoneOverlay.isVisible() && sameSession();
    }

    private boolean sameSession() {
        return demo == null && session != null && session == Minecraft.getInstance().getConnection();
    }

    private void accept(Response response) {
        if (response.request() == null) {
            if (response.groups().isEmpty()) return;
            var updated = response.groups().getFirst();
            if (view == View.GROUPS) groups.put(updated.id(), updated);
            if (group != null && group.id().equals(updated.id())) {
                for (Member member : group.members()) {
                    if (updated.member(member.actor()) == null) former.put(member.actor(), member);
                }
                boolean rosterChanged = view == View.SCHEDULING && !group.members().equals(updated.members());
                group = updated;
                if (rosterChanged) {
                    resetOrdinaryParticipation();
                    sendOrdinaryParticipation(null);
                }
                if (!response.messages().isEmpty()) {
                    latestSequence = Math.max(latestSequence, response.messages().getLast().sequence());
                }
                if (view == View.CHAT && !removed && updated.member(self()) != null && !windowNewer) mergeMessages(response.messages(), false, false, true);
            }
            dirty();
            return;
        }
        if (pending == null || !pending.id().equals(response.request())) return;
        Request request = pending;
        pending = null;
        if (request == openingHistory) {
            openingHistory = null;
            if (response.status() == Status.BUSY && !historyLoaded && !removed
                    && !jumpWindow && group.id().equals(request.group())) {
                historyRetryGroup = request.group();
                // The server allows one request per action every 100 ms.
                historyRetryAt = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(200);
            }
        }
        if (response.status() != Status.OK) {
            status = tr(response.status().name().toLowerCase(Locale.ROOT));
            if (response.status() == Status.DENIED && ((request.action() == Action.HISTORY && request.cursor() == 0)
                    || request.action() == Action.OPTIONS)) {
                removed = true;
                messages.clear();
                wraps = null;
                playback.clearThrough(Long.MAX_VALUE);
                GroupInboxClient.receive(new OptionsUpdate(group.id(), 0, 0, false, true, Notice.NONE, List.of()),
                        Minecraft.getInstance().player);
            }
            if (request.action() == Action.NEARBY_JOIN && response.status() == Status.DENIED) {
                status = tr("nearby_missing");
            } else if (request.action() == Action.NEARBY_FINISH && response.status() == Status.CONFLICT) {
                status = tr("nearby_no_participants");
            } else if (request.action() == Action.NEARBY_FINISH && response.status() == Status.DENIED) {
                status = tr("nearby_unavailable");
            }
            if (request.action() == Action.UPDATE_SCHEDULING && response.status() == Status.CONFLICT) {
                savedScheduling = draftScheduling = null;
                status = tr("scheduling_conflict");
            }
            if (request.action() == Action.HISTORY && historyRetryGroup == null) coveredPlayback = null;
            if (response.status() != Status.BUSY && response.status() != Status.ERROR) retry = null;
            dirty();
            return;
        }
        switch (request.action()) {
            case LIST -> {
                for (Group listed : response.groups()) groups.put(listed.id(), listed);
                if (!response.groups().isEmpty()) groupCursor = response.groups().getLast().id();
                more = response.more();
            }
            case CANDIDATES, CONTACTS, INVITE_CANDIDATES -> {
                for (Member member : response.candidates()) candidates.put(member.actor(), member);
                queueMaidAvatars(response.candidates());
                candidateCursor += response.candidates().size();
                more = response.more();
            }
            case CREATE, CREATE_FROM_CONTACTS, NEARBY_FINISH -> {
                retry = null;
                PhoneOverlay.popPage();
                PhoneOverlay.pushPage(new GroupChatPage(View.CHAT, response.groups().getFirst()));
            }
            case NEARBY_OPEN -> {
                retry = null;
                roomExpires = deadline - TimeUnit.SECONDS.toNanos(8) + TimeUnit.SECONDS.toNanos(60);
                status = tr("nearby_opened");
            }
            case NEARBY_JOIN -> {
                retry = null;
                status = tr("nearby_joined");
            }
            case ADD_MAIDS, INVITE -> {
                retry = null;
                PhoneOverlay.popPage();
                if (PhoneOverlay.getCurrentPage() instanceof GroupChatPage page) page.group = response.groups().getFirst();
            }
            case HISTORY -> {
                group = response.groups().getFirst();
                more = response.more();
                historyLoaded = true;
                mergeMessages(response.messages(), request.cursor() == 0, request.cursor() > 0, false);
                if (request.cursor() == 0 && request.group().equals(group.id())) {
                    restoreCoveredPlayback(response.messages());
                }
            }
            case SEND, SEND_MENTIONS, SEND_QUOTE -> {
                retry = null;
                draftQuote = null;
                mentions.clear();
                draftStart = 0;
                input.value("");
                group = response.groups().getFirst();
                if (jumpWindow && windowNewer) {
                    jumpWindow = false;
                    windowNewer = false;
                    focusedSequence = 0;
                    messages.clear();
                    playback.clearThrough(Long.MAX_VALUE);
                    wraps = null;
                    historyLoaded = false;
                    loadHistory();
                }
                mergeMessages(response.messages(), true, false, false);
            }
            case SCHEDULING, UPDATE_SCHEDULING -> {
                group = response.groups().getFirst();
                savedScheduling = draftScheduling = response.scheduling();
                if (request.action() == Action.UPDATE_SCHEDULING) {
                    status = tr("scheduling_saved");
                    if (schedulingForm != SchedulingForm.OPENING || !openingQuotaChanged()) sendIdleQuota(null, null);
                }
            }
            case OPTIONS, SET_MUTED, CLEAR_HISTORY, KICK -> {
                group = response.groups().getFirst();
                retry = null;
                if (request.action() == Action.CLEAR_HISTORY) status = tr("history_cleared");
            }
            case RENAME, SET_NICKNAME -> {
                group = response.groups().getFirst();
                status = tr("name_saved");
            }
            case LEAVE -> removed = true;
            case INBOX -> { }
        }
        dirty();
    }

    private void mergeMessages(List<Message> additions, boolean latest, boolean older, boolean live) {
        if (additions.isEmpty()) return;
        if (!live || older) pop.reset();
        boolean atEnd = scrollOffset() >= maxScroll();
        int oldRows = older ? chatRowsHeight() : 0;
        int oldGap = older ? firstBubbleY(contentViewHeight()) + scrollOffset() - historyTop() : 0;
        long previous = messages.isEmpty() ? 0 : messages.lastKey();
        long now = playback.now();
        for (Message message : additions) {
            long sequence = message.sequence();
            if (sequence <= clearedThrough || messages.putIfAbsent(sequence, message.visibleAfter(clearedThrough)) != null) continue;
            boolean newTail = !older && sequence > previous;
            if (message.type() == MessageType.CALL_RECORD) {
                previous = Math.max(previous, sequence);
                continue;
            }
            UUID reply = message.replyTurn();
            boolean animate = live && (historyLoaded || coveredPlayback != null) && newTail
                    && HuhuTalkClientSettings.isMessageAnimationEnabled();
            if (live && newTail && message.sender().kind() == GroupChat.Kind.PLAYER) {
                playback.flush();
                playRevealedReceiveSounds();
            }
            if (reply != null) {
                if (animate && !message.sender().equals(self())) {
                    playback.queueUnit(sequence, message.text(), now);
                }
            } else if (message.type() == MessageType.TEXT && !message.sender().equals(self())) {
                String text = displayMessage(message);
                var parts = live && !HuhuTalkClientSettings.isMessageAnimationEnabled()
                        ? List.of(text) : ChatPage.messageSegments(text);
                if (animate && parts.size() == 1 && message.sender().kind() == GroupChat.Kind.MAID) {
                    playback.queueUnit(sequence, text, now);
                } else if (animate) {
                    playback.queueSegments(sequence, parts, now);
                } else {
                    playback.show(sequence, parts, List.of());
                }
            }
            previous = Math.max(previous, sequence);
        }
        latestSequence = Math.max(latestSequence, additions.getLast().sequence());
        wraps = null;
        if (older) setScrollOffset(scrollOffset() + chatRowsHeight() - oldRows - oldGap);
        else if (latest || atEnd) setScrollOffset(Integer.MAX_VALUE);
    }

    public boolean isMaidTyping(String stableId) {
        if (demo != null || view != View.CHAT || removed || !sameSession()
                || !HuhuTalkClientSettings.isMessageAnimationEnabled()) return false;
        var message = messages.get(playback.nextSequence());
        return message != null && message.sender().kind() == GroupChat.Kind.MAID
                && message.sender().id().toString().equals(stableId);
    }

    private static UUID sourceIdentity(Message message) {
        return UUID.nameUUIDFromBytes(message.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }

    private HistoryAnchor historyAnchor() {
        if (scrollOffset() >= maxScroll()) return null;
        int y = firstBubbleY(contentViewHeight());
        for (var row : bubbles()) {
            int height = bubbleRowHeight(row);
            if (y + height > historyTop()) return new HistoryAnchor(row.message().sequence(), row.part(), y);
            y += height;
        }
        return null;
    }

    private void restoreCoveredPlayback(List<Message> authorizedRows) {
        var covered = coveredPlayback;
        coveredPlayback = null;
        if (covered == null || !sameSession() || removed || !covered.group().equals(group.id())
                || group.member(self()) == null) return;
        var timing = covered.timing();
        var row = messages.get(timing.sequence());
        if (row != null && messages.lastKey() == timing.sequence() && sourceIdentity(row).equals(covered.source())
                && authorizedRows.stream().anyMatch(candidate -> candidate.sequence() == timing.sequence()
                        && sourceIdentity(candidate.visibleAfter(clearedThrough)).equals(covered.source()))
                && HuhuTalkClientSettings.isMessageAnimationEnabled()) {
            var parts = ChatPage.messageSegments(displayMessage(row));
            if (parts.size() == timing.schedule().size()) {
                playback.show(row.sequence(), parts, timing.schedule());
                playback.advance(playback.now());
                wraps = null;
                setScrollOffset(Integer.MAX_VALUE);
            }
        }
        var anchor = covered.anchor();
        if (anchor == null || authorizedRows.stream().noneMatch(rowAtAnchor -> rowAtAnchor.sequence() == anchor.sequence())) return;
        int y = firstBubbleY(contentViewHeight());
        for (var bubble : bubbles()) {
            if (bubble.message().sequence() == anchor.sequence() && bubble.part() == anchor.part()) {
                setScrollOffset(scrollOffset() + y - anchor.y());
                return;
            }
            y += bubbleRowHeight(bubble);
        }
    }

    private void playRevealedReceiveSounds() {
        boolean revealed = false;
        for (var rows = pendingReceiveSounds.iterator(); rows.hasNext();) {
            long sequence = rows.next();
            var message = messages.get(sequence);
            if (message != null && !playback.revealed(sequence)) continue;
            rows.remove();
            revealed |= message != null;
        }
        if (revealed && current() && PhoneOverlay.isPhoneEntered()
                && !HuhuTalkClientSettings.isDndEnabled()) {
            com.huhutalk.init.HuhuTalkSounds.playMsgReceiveUi();
        }
    }

    private void advancePlayback() {
        if (!playback.active()) return;
        boolean atEnd = scrollOffset() >= maxScroll();
        boolean changed = HuhuTalkClientSettings.isMessageAnimationEnabled()
                ? playback.advance(playback.now()) : playback.flush();
        if (changed) {
            refreshPlayback(atEnd);
            playRevealedReceiveSounds();
        }
    }

    private void flushPlayback() {
        if (!playback.active()) return;
        boolean atEnd = scrollOffset() >= maxScroll();
        if (playback.flush()) {
            refreshPlayback(atEnd);
            playRevealedReceiveSounds();
        }
    }

    private void refreshPlayback(boolean atEnd) {
        wraps = null;
        if (atEnd) setScrollOffset(Integer.MAX_VALUE);
        dirty();
    }

    private boolean idle() { return pending == null && current() && available(); }

    private boolean createGreeting;
    private boolean retryCreateGreeting;

    private boolean supportsCreateGreeting() {
        return (view == View.CREATE || view == View.CONTACT_CREATE) && sameSession()
                && NetworkRegistry.hasChannel(session, GroupAutonomyPayloads.CreateGreetingRequest.TYPE.id());
    }

    private int createGreetingY() {
        return rowsTop() - pad() - headerHeight();
    }

    private void request(Action action, UUID id, long cursor, String text, List<Actor> members, boolean mutation) {
        if (!idle()) return;
        Request request = new Request(UUID.randomUUID(), action, id, cursor, text, members);
        if (mutation) {
            boolean optIn = createGreeting && supportsCreateGreeting()
                    && (action == Action.CREATE || action == Action.CREATE_FROM_CONTACTS);
            if (retry != null && retryCreateGreeting == optIn && action == retry.action() && text.equals(retry.text())
                    && cursor == retry.cursor() && Set.copyOf(members).equals(Set.copyOf(retry.selected()))) request = retry;
            retry = request;
            retryCreateGreeting = optIn;
        }
        send(request);
    }

    private void sendMessage() {
        sendMessage(false);
    }

    private void sendMessage(boolean vision) {
        if (!canCommit()) return;
        flushPlayback();
        if (GroupMediaClient.available() && extensions.hasGroupImage()) {
            if (draftQuote != null) {
                status = ConversationArchivePage.tr("text_only");
                dirty();
                return;
            }
            sendGroupMedia(MessageType.IMAGE, input.value(), extensions.groupImage(), vision);
            return;
        }
        var targets = supportsOptions() ? mentions.mentions(group) : List.<GroupChat.Mention>of();
        if (targets.isEmpty() && draftQuote == null) {
            if (goalControls.typed(input.value())) {
                input.value("");
                mentions.clear();
                draftStart = 0;
                dirty();
                return;
            }
            request(Action.SEND, group.id(), 0, input.value(), List.of(), true);
            return;
        }
        Request request = retry;
        Action action = draftQuote == null ? Action.SEND_MENTIONS : Action.SEND_QUOTE;
        String quoteId = draftQuote == null ? null : draftQuote.id();
        if (input.value().isBlank()) return;
        if (request == null || request.action() != action || !request.text().equals(input.value())
                || !request.mentions().equals(targets) || !java.util.Objects.equals(request.quoteId(), quoteId)) {
            request = new Request(UUID.randomUUID(), action, group.id(), 0,
                    input.value(), List.of(), null, null, targets, quoteId);
        }
        retry = request;
        send(request);
    }

    private void send(Request request) {
        pending = request;
        status = "";
        deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(8);
        if (request == retry && retryCreateGreeting && supportsCreateGreeting()
                && (request.action() == Action.CREATE || request.action() == Action.CREATE_FROM_CONTACTS)) {
            PacketDistributor.sendToServer(new GroupAutonomyPayloads.CreateGreetingRequest(request));
        } else {
            PacketDistributor.sendToServer(request.payload());
        }
        dirty();
    }

    private void reloadGroups() {
        groups.clear();
        groupCursor = null;
        more = true;
        setScrollOffset(0);
        loadGroups();
    }

    private void loadGroups() { request(Action.LIST, groupCursor, 0, "", List.of(), false); }
    private void loadCandidates() {
        nextCandidates = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(200);
        request(switch (view) {
            case CONTACT_CREATE -> Action.CONTACTS;
            case INVITE -> Action.INVITE_CANDIDATES;
            default -> Action.CANDIDATES;
        },
                group == null ? null : group.id(), candidateCursor, "", List.of(), false);
    }

    void receiveTimeline(com.huhutalk.network.ConversationTimelinePayloads.Result result) {
        if (sameSession()) timeline.receive(result);
    }

    private void loadTimeline(Direction direction) {
        if (!idle() || messages.isEmpty()) return;
        long cursor = direction == Direction.OLDER ? messages.firstKey() : messages.lastKey();
        timeline.request(new ConversationArchive.Scope(ConversationArchive.Kind.GROUP, group.id().toString()),
                direction, cursor, null, result -> {
                    status = result.status() == com.huhutalk.network.ConversationArchivePayloads.Status.OK
                            ? "" : ConversationArchivePage.tr(result.status().name().toLowerCase(Locale.ROOT));
                    if (result.data() instanceof GroupWindow window && result.status()
                            == com.huhutalk.network.ConversationArchivePayloads.Status.OK) applyTimeline(window, direction);
                });
    }

    private void applyTimeline(GroupWindow data, Direction direction) {
        group = data.group();
        data.former().forEach(member -> former.put(member.actor(), member));
        historyLoaded = true;
        if (direction != Direction.NEWER) more = data.window().older();
        if (direction != Direction.OLDER) windowNewer = data.window().newer();
        int oldScroll = scrollOffset();
        mergeMessages(data.window().rows(), false, direction == Direction.OLDER, false);
        if (direction == Direction.NEWER) setScrollOffset(oldScroll);
    }

    private void retryOpeningHistory() {
        if (historyRetryGroup == null) return;
        if (!idle() || removed || historyLoaded || jumpWindow || !historyRetryGroup.equals(group.id())) {
            historyRetryGroup = null;
        } else if (System.nanoTime() - historyRetryAt >= 0) {
            historyRetryGroup = null;
            loadHistory();
            if (coveredPlayback != null) openingHistory = pending;
        }
    }

    private void loadHistory() {
        nextCandidates = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(200);
        long before = !historyLoaded || messages.isEmpty() ? 0 : messages.firstKey();
        request(Action.HISTORY, group.id(), before, "", List.of(), false);
    }

    private boolean supportsOptions() {
        return session != null && NetworkRegistry.hasChannel(session, OptionsRequest.TYPE.id())
                && NetworkRegistry.hasChannel(session, OptionsUpdate.TYPE.id());
    }

    private boolean supportsScheduling() {
        return sameSession() && NetworkRegistry.hasChannel(session, SchedulingRequest.TYPE.id());
    }

    private boolean supportsQuestionFacts() {
        return supportsScheduling() || supportsTextScheduling() || supportsOrdinaryParticipation()
                || supportsHighBudget() || supportsAutonomy() || supportsHistory() || supportsCadence()
                || supportsIdleRoster() || supportsIdleQuota() || supportsWaitPolicy();
    }

    private boolean hasScheduling() {
        return GroupOutingPage.available() || supportsQuestionFacts()
                || supportsIdleQuota() || supportsIdleRoster() || supportsWaitPolicy() || supportsHistory()
                || GroupMediaOutletPage.supported(session);
    }

    private record BudgetScope(SocialSettingsClient.Session session, UUID group, boolean manager) {}
    private record BudgetDisplay(String state, long used, int limit) {
        String text() {
            return state.equals("budget_usage") ? tr(state, used, limit) : tr(state);
        }
    }

    private BudgetScope budgetScope;
    private CompletableFuture<SocialSettingsPayloads.EventBudgetReceipt> worldBudgetPending;
    private SocialSettingsPayloads.EventBudgetReceipt worldBudget;
    private BudgetDisplay sponsorBudget;

    private BudgetScope currentBudgetScope() {
        var world = SocialSettingsClient.Session.current();
        if (view != View.SCHEDULING || !current() || removed || group == null
                || PhoneOverlay.getCurrentPage() != this || world.connection() != session
                || world.level() == null || world.player() == null || !session.getConnection().isConnected()) return null;
        var actor = Actor.player(world.player().getUUID());
        if (group.member(actor) == null) return null;
        return new BudgetScope(world, group.id(), group.members().getFirst().actor().equals(actor));
    }

    private void invalidateBudgetReads() {
        cancelSponsorRead();
        sponsorRetryAt = 0;
        sponsorSource = null;
        sponsorNotice = "";
        clearBudgetReads();
    }

    private void clearBudgetReads() {
        budgetScope = null;
        var pending = worldBudgetPending;
        worldBudgetPending = null;
        if (pending != null) pending.cancel(false);
        worldBudget = null;
        sponsorBudget = null;
    }

    private void readWorldBudget() {
        var scope = budgetScope;
        if (scope == null || !scope.session().supportsEventBudget()) return;
        var pending = SocialSettingsClient.requestEventBudget(scope.session(), false, 0);
        worldBudgetPending = pending;
        pending.whenComplete((receipt, error) -> {
            if (worldBudgetPending != pending) return;
            worldBudgetPending = null;
            if (!scope.equals(currentBudgetScope()) || !scope.session().supportsEventBudget()) return;
            worldBudget = error == null && receipt.status() == SocialSettingsPayloads.Status.OK ? receipt : null;
            dirty();
        });
    }

    private String highDetailText(String detail) {
        boolean fresh = budgetScope != null && budgetScope.equals(currentBudgetScope());
        return switch (detail) {
            case "world_budget" -> fresh && budgetScope.session().supportsEventBudget() && worldBudget != null
                    ? tr("event_budget_remaining", worldBudget.remaining(), worldBudget.limit()) : tr("budget_unknown");
            case "sponsor_budget" -> fresh && GroupDialoguePaymentClient.secure(session)
                    && GroupDialoguePaymentClient.budgetAvailable(session) && sponsorBudget != null
                    ? sponsorBudget.text() : tr("budget_unknown");
            case "high_short_gap" -> tr(supportsCadence() ? "cadence_budget" : detail);
            default -> tr(detail);
        };
    }

    private void loadScheduling() {
        if (supportsScheduling()) request(Action.SCHEDULING, group.id(), 0, "", List.of(), false);
        if (supportsTextScheduling() && pendingTextScheduling == null) sendTextProfile(null, null);
        if (supportsAutonomy() && pendingAutonomy == null) sendAutonomy(null, null);
        if (supportsHighBudget() && pendingHigh == null) sendHighBudget(false);
        if (supportsCadence() && pendingCadence == null) sendCadence(null, null);
        sendIdleQuota(null, null);
        cancelSponsorRead();
        sponsorRetryAt = 0;
        sponsorSource = null;
        clearBudgetReads();
        budgetScope = currentBudgetScope();
        readWorldBudget();
        readSponsorSource(true);
        sendOrdinaryParticipation(null);
        sendIdleRoster(null);
        sendWaitPolicy(null);
        if (supportsHistory() && pendingHistory == null) sendHistory(null, null);
    }

    private boolean supportsHistory() {
        return sameSession() && NetworkRegistry.hasChannel(session, HistoryRequest.TYPE.id())
                && NetworkRegistry.hasChannel(session, HistoryResult.TYPE.id());
    }

    private void sendHistory(Long expectedVersion, HistoryProfile next) {
        if (view != View.SCHEDULING || PhoneOverlay.getCurrentPage() != this || pendingHistory != null
                || !current() || group == null || !supportsHistory()) return;
        pendingHistory = new HistoryRequest(UUID.randomUUID(), group.id(), expectedVersion, next);
        historyDeadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(8);
        historyCanEdit = false;
        historyStatus = tr("loading");
        PacketDistributor.sendToServer(pendingHistory);
        dirty();
    }

    public static void receiveHistory(HistoryResult result, Player player) {
        if (player != Minecraft.getInstance().player
                || !(PhoneOverlay.getCurrentPage() instanceof GroupChatPage page)
                || page.view != View.SCHEDULING || !page.current() || !page.sameSession()
                || page.group == null || !page.group.id().equals(result.group())) return;
        var pending = page.pendingHistory;
        if (pending == null || !pending.id().equals(result.id()) || !pending.group().equals(result.group())) return;
        page.pendingHistory = null;
        page.historySnapshot = null;
        page.historyDraft = null;
        if (result.status() == Status.OK && result.snapshot() != null
                && result.snapshot().version() >= 0 && result.snapshot().profile().valid()) {
            page.historySnapshot = result.snapshot();
            page.historyDraft = result.snapshot().profile();
            page.historyCanEdit = result.canEdit();
            page.historyStatus = pending.expectedVersion() == null ? "" : tr("scheduling_saved");
        } else {
            page.historyStatus = result.status() == Status.CONFLICT ? tr("scheduling_conflict")
                    : tr("history_unavailable");
        }
        dirty();
    }

    private boolean canEditHistory() {
        return supportsHistory() && pendingHistory == null && historySnapshot != null
                && historyCanEdit && canEditScheduling();
    }

    private boolean canSaveHistory() {
        return canEditHistory() && !historyDraft.equals(historySnapshot.profile());
    }

    private int historyRows() {
        return !supportsHistory() ? 0 : historyDraft == null ? 6 : 11;
    }

    private void renderHistory(GuiGraphics g, int x, int y) {
        int h = rowHeight();
        int w = rowWidth();
        label(g, tr("history_title"), x, y, w, h);
        label(g, tr("history_route", Provider.DASHSCOPE_LLM.model()), x, y + h, w, h);
        label(g, tr("history_context"), x, y + 2 * h, w, h);
        label(g, tr("history_guard"), x, y + 3 * h, w, h);
        label(g, tr("history_raw"), x, y + 4 * h, w, h);
        label(g, historyStatus.isEmpty() && !canEditHistory() ? tr("scheduling_read_only") : historyStatus,
                x, y + 5 * h, w, h);
        if (historyDraft == null) return;
        int tokens = historyDraft.compressionTokens();
        int recent = historyDraft.recentMessages();
        label(g, tr("history_threshold"), x, y + 6 * h, w, h);
        renderSchedulingStepper(g, x, y + 7 * h, tokens == 0 ? tr("history_auto") : tr("history_tokens", tokens),
                canEditHistory() && tokens > 0, canEditHistory() && tokens < HistoryProfile.MAX_TOKENS);
        label(g, tr("history_recent"), x, y + 8 * h, w, h);
        renderSchedulingStepper(g, x, y + 9 * h, Integer.toString(recent),
                canEditHistory() && recent > HistoryProfile.MIN_RECENT,
                canEditHistory() && recent < HistoryProfile.MAX_RECENT);
        button(g, tr("history_apply"), x, y + 10 * h, w, canSaveHistory());
    }

    private void clickHistory(int row, double x) {
        if (x < 0 || x >= rowWidth() || !canEditHistory()) return;
        if (row == 10 && canSaveHistory()) {
            sendHistory(historySnapshot.version(), historyDraft);
            return;
        }
        int delta = x < textStepperWidth() ? -1 : x >= rowWidth() - textStepperWidth() ? 1 : 0;
        if (delta == 0) return;
        int tokens = historyDraft.compressionTokens();
        int recent = historyDraft.recentMessages();
        if (row == 7) {
            int next = tokens + delta * HistoryProfile.MIN_TOKENS;
            tokens = next < HistoryProfile.MIN_TOKENS ? 0 : Math.min(next, HistoryProfile.MAX_TOKENS);
        } else if (row == 9) {
            recent = Math.clamp(recent + delta, HistoryProfile.MIN_RECENT, HistoryProfile.MAX_RECENT);
        } else {
            return;
        }
        historyDraft = new HistoryProfile(tokens, recent);
        dirty();
    }

    private void sendAutonomy(AutonomySnapshot expected, AutonomyProfile next) {
        var request = new GroupAutonomyPayloads.Request(UUID.randomUUID(), group.id(), expected, next);
        autonomyCanEdit = false;
        autonomyStatus = tr("loading");
        if (!requestAutonomy(request, result -> {
            if (result.status() == Status.OK && result.snapshot() != null) {
                autonomySnapshot = result.snapshot();
                autonomyDraft = autonomySnapshot.profile();
                autonomyCanEdit = result.canEdit();
                autonomyStatus = expected == null ? "" : tr("scheduling_saved");
            } else {
                autonomyStatus = result.status() == Status.CONFLICT ? tr("scheduling_conflict")
                        : tr("autonomy_failed", tr(result.status() == Status.OK ? "error"
                                : result.status().name().toLowerCase(Locale.ROOT)));
            }
            dirty();
        })) {
            autonomyStatus = tr("scheduling_channel_unavailable");
        }
        dirty();
    }

    private boolean canEditAutonomy() {
        return supportsAutonomy() && pendingAutonomy == null && autonomySnapshot != null
                && autonomyCanEdit && canEditScheduling();
    }

    private boolean canSaveAutonomy() {
        return canEditAutonomy() && !autonomyDraft.equals(autonomySnapshot.profile());
    }

    private boolean canRestoreAutonomy() {
        return canEditAutonomy() && autonomySnapshot.source() == AutonomySource.GROUP_OVERRIDE;
    }

    private int autonomyRows() {
        return !supportsAutonomy() ? 0 : autonomySnapshot == null ? 2 : 12;
    }

    private void renderAutonomy(GuiGraphics g, int x, int y) {
        int h = rowHeight();
        int w = rowWidth();
        label(g, tr("autonomy_title"), x, y, w, h);
        label(g, autonomyStatus.isEmpty() ? tr("autonomy_confirmed") : autonomyStatus, x, y + h, w, h);
        if (autonomySnapshot == null) return;
        var profile = autonomySnapshot.profile();
        label(g, tr(switch (autonomySnapshot.source()) {
            case LEGACY_WORLD -> "text_profile_legacy_world";
            case LEGACY_GROUP -> "autonomy_inherited_group";
            case GROUP_OVERRIDE -> "text_profile_group";
        }), x, y + 2 * h, w, h);
        label(g, tr("autonomy_idle", profile.openingIdleSeconds()), x, y + 3 * h, w, h);
        label(g, autonomyGreeting(profile), x, y + 4 * h, w, h);
        label(g, tr("autonomy_members", profile.existingMembers()), x, y + 5 * h, w, h);
        label(g, sponsorStatusText(), x, y + 11 * h, w, h);
        if (!canEditAutonomy()) {
            label(g, tr(autonomySnapshot.disabled() ? "autonomy_disabled" : "autonomy_read_only"),
                    x, y + 6 * h, w, h);
            return;
        }
        label(g, tr("autonomy_draft"), x, y + 6 * h, w, h);
        int seconds = autonomyDraft.openingIdleSeconds();
        int members = autonomyDraft.existingMembers();
        renderSchedulingStepper(g, x, y + 7 * h, tr("autonomy_idle", seconds),
                seconds > 1, seconds < Integer.MAX_VALUE);
        drawScheduleSwitchAbsolute(g, tr("autonomy_greeting_label"), x, y + 8 * h, autonomyDraft.greeting());
        renderSchedulingStepper(g, x, y + 9 * h, tr("autonomy_members", members),
                members > 0, members < GroupChat.MAX_MEMBERS);
        int half = w / 2;
        button(g, tr("autonomy_save"), x, y + 10 * h, half, canSaveAutonomy());
        button(g, tr("text_profile_restore"), x + half, y + 10 * h, w - half, canRestoreAutonomy());
    }

    private String autonomyGreeting(AutonomyProfile profile) {
        return tr("autonomy_greeting", tr(profile.greeting() ? "scheduling_on" : "scheduling_off"));
    }

    private void clickAutonomy(int row, double x) {
        if (!canEditAutonomy()) return;
        if (row == 10) {
            if (x < rowWidth() / 2) {
                if (canSaveAutonomy()) sendAutonomy(autonomySnapshot, autonomyDraft);
            } else if (canRestoreAutonomy()) {
                sendAutonomy(autonomySnapshot, null);
            }
            return;
        }
        int seconds = autonomyDraft.openingIdleSeconds();
        boolean greeting = autonomyDraft.greeting();
        int members = autonomyDraft.existingMembers();
        int delta = x < textStepperWidth() ? -1 : x >= rowWidth() - textStepperWidth() ? 1 : 0;
        if (row == 7 && delta != 0) {
            int step = net.minecraft.client.gui.screens.Screen.hasShiftDown() ? 60 : 1;
            seconds = Math.clamp(seconds + delta * (long) step, 1, Integer.MAX_VALUE);
        } else if (row == 8 && x >= scheduleSwitchLeft() && x < rowWidth() - pad()) {
            greeting = !greeting;
        } else if (row == 9 && delta != 0) {
            members = Math.clamp(members + delta, 0, GroupChat.MAX_MEMBERS);
        } else {
            return;
        }
        autonomyDraft = new AutonomyProfile(seconds, greeting, members);
        dirty();
    }

    private void clearTextProfile(String message) {
        textSnapshot = null;
        textDraft = null;
        textCanEdit = false;
        textStatus = message;
        dirty();
    }

    private void sendTextProfile(TextProfileSnapshot expected, TextProfile next) {
        if (pendingTextScheduling != null) return;
        var request = new GroupTextSchedulingPayloads.Request(UUID.randomUUID(), group.id(), expected, next);
        textDeadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(8);
        if (requestTextScheduling(request, result -> {
            if (result.status() != Status.OK || result.snapshot() == null) {
                clearTextProfile(result.status() == Status.CONFLICT ? tr("scheduling_conflict")
                        : tr("text_profile_failed", tr(result.status() == Status.OK ? "error"
                                : result.status().name().toLowerCase(Locale.ROOT))));
                return;
            }
            textSnapshot = result.snapshot();
            textDraft = textSnapshot.profile();
            textCanEdit = result.canEdit();
            textStatus = expected == null ? "" : tr("scheduling_saved");
            if (expected != null) {
                if (schedulingForm == SchedulingForm.ORDINARY) refreshOrdinaryAfterQuotaChange();
                else {
                    sendIdleQuota(null, null);
                    resetOrdinaryParticipation();
                    sendOrdinaryParticipation(null);
                }
            }
            dirty();
        })) {
            clearTextProfile(tr("loading"));
        } else {
            clearTextProfile(tr("scheduling_channel_unavailable"));
        }
    }

    private void loadOrdinaryReplySettings() {
        if (supportsTextScheduling()) sendTextProfile(null, null);
        else if (supportsScheduling()) request(Action.SCHEDULING, group.id(), 0, "", List.of(), false);
        sendOrdinaryParticipation(null);
    }

    private void refreshOrdinaryAfterQuotaChange() {
        if (pendingOrdinary != null || !supportsOrdinaryParticipation()) return;
        if (ordinarySnapshot != null && ordinarySelectionChanged(ordinarySnapshot)) {
            refreshingOrdinaryDraft = new OrdinaryDraft(ordinarySnapshot.version(), ordinaryMode, ordinarySelection());
        }
        sendOrdinaryParticipation(null);
    }

    private List<UUID> ordinarySelection() {
        if (ordinaryMode != OrdinaryMode.SELECTED) return List.of();
        return group.members().stream().filter(member -> member.actor().kind() == GroupChat.Kind.MAID)
                .map(member -> member.actor().id()).filter(ordinarySelected::contains).toList();
    }

    private boolean ordinarySelectionChanged(GroupOrdinaryParticipationPayloads.Snapshot state) {
        return state.mode() != ordinaryMode || !Set.copyOf(state.selected()).equals(Set.copyOf(ordinarySelection()));
    }

    private SpaceSettingsLayout.Layout ordinaryReplyLayout() {
        var people = new ArrayList<SpaceSettingsLayout.Row>();
        var quota = new ArrayList<SpaceSettingsLayout.Row>();
        if (!current() || !available() || removed) {
            people.add(SpaceSettingsLayout.note(tr("directory.disconnected")));
        } else {
            ordinaryPeopleRows(people);
            if (ChatPage.modern()) {
                people.add(advancedControl());
            }
            if (!ChatPage.modern() || scheduleAdvanced) ordinaryQuotaRows(quota);
        }
        var groups = new ArrayList<SpaceSettingsLayout.Group>();
        groups.add(SpaceSettingsLayout.group(sectionTitle(tr("ordinary_page.people"),
                ordinarySnapshot != null && ordinarySelectionChanged(ordinarySnapshot)), people, List.of()));
        if (!quota.isEmpty()) {
            groups.add(SpaceSettingsLayout.group(sectionTitle(tr(editingSmartReplies()
                    ? "ordinary_page.mode_smart" : "ordinary_page.quota"), replyLimitsChanged() || canSaveScheduling()), quota, List.of()));
        }
        return SpaceSettingsLayout.groupLayout(font(), width(), scrollOffset(), groups);
    }

    private void ordinaryPeopleRows(List<SpaceSettingsLayout.Row> rows) {
        if (!supportsOrdinaryParticipation()) {
            rows.add(SpaceSettingsLayout.note(tr("directory.unsupported")));
            return;
        }
        var state = ordinarySnapshot;
        if (state == null) {
            rows.add(SpaceSettingsLayout.note(ordinaryStatus));
            rows.add(scheduleAction("refresh", () -> sendOrdinaryParticipation(null))
                    .enabled(pendingOrdinary == null));
            return;
        }
        boolean editable = state.canEdit() && canEditScheduling();
        ordinaryMenu.options(java.util.Arrays.stream(OrdinaryMode.values())
                .map(mode -> tr("ordinary_page.mode_" + mode.name().toLowerCase(Locale.ROOT)))
                .toArray(String[]::new)).selected(ordinaryMode.ordinal());
        ordinaryMenu.setEnabled(editable);
        rows.add(editable ? SpaceSettingsLayout.control(scheduleLabel("ordinary_page.mode"), ordinaryMenu)
                : SpaceSettingsLayout.control(scheduleLabel("ordinary_page.mode"),
                        tr("ordinary_page.mode_" + state.mode().name().toLowerCase(Locale.ROOT)), null));
        if (ChatPage.modern()) {
            String preview = switch (ordinaryMode) {
                case SMART -> scheduleLabel("ordinary_page.smart_limits");
                case ALL -> tr("scene.all");
                case SELECTED -> tr("scene.selected", ordinarySelection().size());
            };
            rows.add(SpaceSettingsLayout.note(preview));
        }
        if (state.mode() != OrdinaryMode.SMART) {
            rows.add(SpaceSettingsLayout.note(tr("ordinary_page.capacity", state.capacity())));
        }
        if (!editable) rows.add(SpaceSettingsLayout.note(tr("scheduling_read_only")));
        if (state.version() == 0) rows.add(SpaceSettingsLayout.note(scheduleLabel("ordinary_page.fallback")));
        if (state.reason() != null) {
            rows.add(SpaceSettingsLayout.note(tr(switch (state.reason()) {
                case DISABLED -> "ordinary_disabled";
                case NO_ELIGIBLE -> "ordinary_no_eligible";
                case MISSING_CREDENTIAL -> ChatPage.modern() ? "scene.missing" : "ordinary_missing_credential";
                case SPONSOR_DISABLED -> "ordinary_sponsor_disabled";
                case SPONSOR_REVOKED -> "ordinary_sponsor_revoked";
                case DAILY_LIMIT -> "ordinary_daily_limit";
                case UNAVAILABLE -> "ordinary_unavailable";
            })));
        }
        if (ChatPage.modern() && state.reason() == GroupOrdinaryParticipationPayloads.Reason.MISSING_CREDENTIAL
                && GroupDialoguePaymentClient.available(session) && GroupDialoguePaymentClient.secure(session)) {
            rows.add(SpaceSettingsLayout.nav(tr("scene.configure"), () -> GroupPlanPage.openModel(group)));
        }
        if (ordinaryMode == OrdinaryMode.SELECTED) {
            if (ordinarySelection().isEmpty()) rows.add(SpaceSettingsLayout.note(tr("ordinary_page.empty")));
            for (var member : group.members()) {
                if (member.actor().kind() != GroupChat.Kind.MAID) continue;
                UUID id = member.actor().id();
                boolean selected = ordinarySelected.contains(id);
                if (!editable && !selected) continue;
                String label = tr(state.eligible().contains(id) ? "ordinary_page.eligible" : "ordinary_page.ineligible",
                        member.name());
                var toggle = new PhoneSwitch().on(selected).onChange(on -> {
                    if (on) ordinarySelected.add(id);
                    else ordinarySelected.remove(id);
                });
                toggle.setEnabled(editable);
                rows.add(SpaceSettingsLayout.control(label, toggle));
            }
        }
        if (!ordinaryStatus.isEmpty()) rows.add(SpaceSettingsLayout.note(ordinaryStatus));
        if (editable) {
            boolean changed = ordinarySelectionChanged(state);
            rows.add(scheduleAction("ordinary_page.save_people", () -> sendOrdinaryParticipation(
                    new GroupOrdinaryParticipationPayloads.Change(state.version(), ordinaryMode, ordinarySelection())))
                    .enabled(changed || state.version() == 0));
            rows.add(scheduleAction("cancel", () -> {
                ordinaryMode = state.mode();
                ordinarySelected = new LinkedHashSet<>(state.selected());
                ordinaryMenu.setExpanded(false);
            }).enabled(changed));
        }
        rows.add(scheduleAction("refresh", () -> {
            if (ordinarySelectionChanged(state)) {
                refreshingOrdinaryDraft = new OrdinaryDraft(state.version(), ordinaryMode, ordinarySelection());
            }
            sendOrdinaryParticipation(null);
        }));
    }

    private void ordinaryQuotaRows(List<SpaceSettingsLayout.Row> rows) {
        if (editingSmartReplies()) {
            if (ChatPage.modern()) {
                rows.add(SpaceSettingsLayout.note(tr("scene.smart")));
                return;
            }
            rows.add(SpaceSettingsLayout.note(scheduleLabel("ordinary_page.smart_limits")));
            return;
        }
        if (!showsLegacyGroupControls()) return;
        if (supportsTextScheduling()) {
            if (textSnapshot == null) {
                rows.add(SpaceSettingsLayout.note(textStatus.isEmpty() ? tr("loading") : textStatus));
                rows.add(scheduleAction("refresh", () -> sendTextProfile(null, null))
                        .enabled(pendingTextScheduling == null));
                return;
            }
            boolean editable = canEditTextProfile();
            rows.add(ordinaryNumber(tr("ordinary_page.max_maids"), textDraft.participants(), 1,
                    GroupChat.MAX_MEMBERS, editable, value -> textDraft = new TextProfile(value, textDraft.repliesPerParticipant())));
            rows.add(ordinaryNumber(tr("ordinary_page.max_replies"), textDraft.repliesPerParticipant(), 1,
                    Integer.MAX_VALUE, editable, value -> textDraft = new TextProfile(textDraft.participants(), value)));
            rows.add(SpaceSettingsLayout.note(tr(textSnapshot.source() == TextProfileSource.GROUP_OVERRIDE
                    ? "ordinary_page.group_source" : "ordinary_page.default_source")));
            if (textSnapshot.disabled()) rows.add(SpaceSettingsLayout.note(tr("text_profile_disabled")));
            if (ordinarySnapshot != null && ordinarySnapshot.highBudget()) {
                rows.add(SpaceSettingsLayout.note(tr("ordinary_page.followups_note")));
            }
            if (!editable) rows.add(SpaceSettingsLayout.note(tr("scheduling_read_only")));
            if (!textStatus.isEmpty()) rows.add(SpaceSettingsLayout.note(textStatus));
            if (editable) {
                rows.add(scheduleAction("ordinary_page.save_quota",
                        () -> sendTextProfile(textSnapshot, textDraft)).enabled(canSaveTextProfile()));
                rows.add(scheduleAction("cancel",
                        () -> textDraft = textSnapshot.profile()).enabled(!textDraft.equals(textSnapshot.profile())));
                rows.add(scheduleAction("ordinary_page.use_default",
                        () -> sendTextProfile(textSnapshot, null)).enabled(canRestoreTextProfile()));
            }
        } else if (supportsScheduling()) {
            if (draftScheduling == null) {
                rows.add(SpaceSettingsLayout.note(status.isEmpty() ? tr("loading") : status));
                rows.add(scheduleAction("refresh",
                        () -> request(Action.SCHEDULING, group.id(), 0, "", List.of(), false)).enabled(idle()));
                return;
            }
            boolean editable = idle() && canEditScheduling();
            rows.add(ordinaryNumber(tr("ordinary_page.compat_count"), draftScheduling.playerRounds(),
                    0, GroupChat.MAX_ROUNDS, editable, value -> setLegacyRounds(true, value)));
            rows.add(SpaceSettingsLayout.note(tr("ordinary_page.compat")));
            if (!editable) rows.add(SpaceSettingsLayout.note(tr("scheduling_read_only")));
            if (!status.isEmpty()) rows.add(SpaceSettingsLayout.note(status));
            if (editable) {
                rows.add(scheduleAction("ordinary_page.save_quota", () -> send(new Request(
                        UUID.randomUUID(), Action.UPDATE_SCHEDULING, group.id(), 0, "", List.of(),
                        savedScheduling, draftScheduling))).enabled(canSaveScheduling()));
                rows.add(scheduleAction("cancel", () -> draftScheduling = savedScheduling)
                        .enabled(canSaveScheduling()));
            }
        } else {
            rows.add(SpaceSettingsLayout.note(tr("directory.unsupported")));
        }
    }

    private SpaceSettingsLayout.Row ordinaryNumber(String label, int value, int min, int max,
                                                           boolean editable, java.util.function.IntConsumer change) {
        if (!editable) return SpaceSettingsLayout.control(label, Integer.toString(value), null);
        double[] steps;
        if (value <= min) steps = new double[]{value, value + 1};
        else if (value >= max) steps = new double[]{value - 1, value};
        else steps = new double[]{value - 1, value, value + 1};
        var stepper = new PhoneStepper().steps(steps).setValue(value)
                .onChange(next -> change.accept(next.intValue()));
        var row = SpaceSettingsLayout.control(label, Integer.toString(value), stepper).largeStepper();
        if (!ChatPage.modern() || !hasSchedulingForm()) return row;
        return row.numberEditor(() -> {
            var timing = autonomyDraft;
            var scheduling = draftScheduling;
            var replies = textDraft;
            var quota = idleQuotaDraft;
            var history = historyDraft;
            Minecraft.getInstance().setScreen(new ScheduleNumberScreen(label, value, min, max, next -> {
                if (PhoneOverlay.getCurrentPage() != this || !current() || removed || !canEditScheduling()
                        || timing != autonomyDraft || scheduling != draftScheduling || replies != textDraft
                        || quota != idleQuotaDraft || history != historyDraft) return;
                change.accept(next);
                dirty();
            }));
        });
    }

    static String scheduleLabel(String key) {
        return tr(ChatPage.modern() ? "compact." + key : key);
    }

    private static SpaceSettingsLayout.Row scheduleAction(String key, Runnable action) {
        if (!ChatPage.modern()) return SpaceSettingsLayout.action(tr(key), action);
        return switch (key) {
            case "cancel", "refresh" -> SpaceSettingsLayout.formButton(tr(key), action, false);
            case "ordinary_page.use_default" -> SpaceSettingsLayout.formButton(tr("compact.default"), action, false);
            default -> SpaceSettingsLayout.formButton(tr("compact.save"), action, true);
        };
    }

    private boolean clickSchedulingForm(double x, double y, int button, int action) {
        if (button != GLFW.GLFW_MOUSE_BUTTON_LEFT || action != GLFW.GLFW_PRESS
                || !current() || removed || y < 0 || y >= contentViewHeight()) return false;
        var layout = schedulingFormLayout();
        for (var row : layout.rows()) {
            if (row.editAt(x, y)) return true;
            if (row.widget() != null && row.widget().mousePressed(x, y, button)) {
                dirty();
                return true;
            }
            if (row.action() != null && row.hit(x, y)) {
                row.action().run();
                dirty();
                return true;
            }
        }
        return false;
    }

    private SpaceSettingsLayout.Layout advancedSettingsLayout(List<SpaceSettingsLayout.Row> rows) {
        var visible = !current() || !available() || removed
                ? List.of(SpaceSettingsLayout.note(tr("directory.disconnected"))) : rows;
        return SpaceSettingsLayout.groupLayout(font(), width(), scrollOffset(),
                List.of(SpaceSettingsLayout.group("", visible, List.of())));
    }

    private List<SpaceSettingsLayout.Row> historySettingsRows() {
        if (!supportsHistory()) return List.of(SpaceSettingsLayout.note(tr("directory.unsupported")));
        if (historySnapshot == null) return loadingSchedulingRows(historyStatus, () ->
                sendHistory(null, null), pendingHistory != null);
        var rows = new ArrayList<SpaceSettingsLayout.Row>();
        boolean editable = canEditHistory();
        int size = historyDraft.compressionTokens();
        String sizeLabel = size == 0 ? tr("history_auto") : tr("advanced_page.size_value", size);
        if (editable) {
            int step = HistoryProfile.MIN_TOKENS;
            int smaller = Math.max(0, size - step);
            if (smaller < step) smaller = 0;
            int larger = Math.min(size + step, HistoryProfile.MAX_TOKENS);
            double[] steps = size == 0 ? new double[]{0, larger}
                    : size == larger ? new double[]{smaller, size} : new double[]{smaller, size, larger};
            var stepper = new PhoneStepper().steps(steps).setValue(size).onChange(value ->
                    historyDraft = new HistoryProfile(value.intValue(), historyDraft.recentMessages()));
            rows.add(SpaceSettingsLayout.control(tr("advanced_page.size"), sizeLabel, stepper));
        } else rows.add(SpaceSettingsLayout.control(tr("advanced_page.size"), sizeLabel, null));
        rows.add(ordinaryNumber(tr("advanced_page.recent"), historyDraft.recentMessages(),
                HistoryProfile.MIN_RECENT, HistoryProfile.MAX_RECENT, editable,
                recent -> historyDraft = new HistoryProfile(historyDraft.compressionTokens(), recent)));
        rows.add(SpaceSettingsLayout.note(tr("advanced_page.history_help")));
        if (!historyStatus.isEmpty()) rows.add(SpaceSettingsLayout.note(historyStatus));
        if (editable) {
            rows.add(SpaceSettingsLayout.action(tr("advanced_page.save_history"),
                    () -> sendHistory(historySnapshot.version(), historyDraft)).enabled(canSaveHistory()));
            rows.add(SpaceSettingsLayout.action(tr("cancel"),
                    () -> historyDraft = historySnapshot.profile()).enabled(canSaveHistory()));
        } else if (pendingHistory == null) rows.add(SpaceSettingsLayout.note(tr("scheduling_read_only")));
        return rows;
    }

    private void loadGroupHelp() {
        openGroupHelpWhenReady = true;
        if (supportsScheduling()) request(Action.SCHEDULING, group.id(), 0, "", List.of(), false);
        if (supportsTextScheduling()) sendTextProfile(null, null);
        if (supportsAutonomy()) sendAutonomy(null, null);
        if (supportsHighBudget()) sendHighBudget(false);
        if (supportsCadence()) sendCadence(null, null);
        if (supportsIdleQuota()) sendIdleQuota(null, null);
        if (supportsOrdinaryParticipation()) sendOrdinaryParticipation(null);
        if (supportsIdleRoster()) sendIdleRoster(null);
        if (supportsWaitPolicy()) sendWaitPolicy(null);
        if (supportsHistory()) sendHistory(null, null);
    }

    private boolean groupHelpLoading() {
        return pending != null || pendingOrdinary != null || pendingTextScheduling != null || pendingAutonomy != null
                || pendingHigh != null || pendingIdleRoster != null || pendingIdleQuota != null
                || pendingCadence != null || pendingWaitPolicy != null || pendingHistory != null;
    }

    private List<SpaceSettingsLayout.Row> groupHelpRows() {
        return loadingSchedulingRows(tr(groupHelpLoading() ? "advanced_page.reading_group" : "advanced_page.group_unavailable"),
                this::loadGroupHelp, groupHelpLoading());
    }

    private void openScopedGroupHelp() {
        PhoneOverlay.popPage();
        PhoneOverlay.pushPage(AskAiPage.forGroup(group.id().toString()));
    }

    private boolean hasSchedulingForm() {
        return schedulingForm != SchedulingForm.LEGACY;
    }

    private boolean rosterChanged() {
        return idleRoster != null && (idleRosterMode != idleRoster.mode()
                || !Set.copyOf(openingSelection()).equals(Set.copyOf(idleRoster.selected())));
    }

    private boolean replyLimitsChanged() {
        return textSnapshot != null && textDraft != null && !textDraft.equals(textSnapshot.profile());
    }

    private boolean hasDraftChanges() {
        if (!ChatPage.modern() || !hasSchedulingForm() || removed) return false;
        boolean schedule = draftScheduling != null && !draftScheduling.equals(savedScheduling);
        return switch (schedulingForm) {
            case OPENING -> schedule || rosterChanged() || openingQuotaChanged()
                    || autonomySnapshot != null && autonomyDraft != null && !autonomyDraft.equals(autonomySnapshot.profile());
            case HISTORY -> historyDraft != null && historySnapshot != null && !historyDraft.equals(historySnapshot.profile());
            case ORDINARY -> schedule || replyLimitsChanged()
                    || ordinarySnapshot != null && ordinarySelectionChanged(ordinarySnapshot);
            default -> false;
        };
    }

    private boolean interceptScheduleBack() {
        if (!hasDraftChanges()) return false;
        confirmLeave = !confirmLeave;
        setScrollOffset(0);
        dirty();
        return true;
    }

    private String sectionTitle(String title, boolean changed) {
        return ChatPage.modern() && changed ? tr("scene.unsaved", title) : title;
    }

    private SpaceSettingsLayout.Row advancedControl() {
        return SpaceSettingsLayout.nav(tr("scene.advanced"),
                () -> tr(scheduleAdvanced ? "scene.less" : "scene.more"), () -> {
                    scheduleAdvanced = !scheduleAdvanced;
                    setScrollOffset(scrollOffset());
                });
    }

    private int sceneIndex() {
        if (customScene) return 3;
        if (!draftScheduling.opening()) return 0;
        return switch (autonomyDraft.openingIdleSeconds()) {
            case 120 -> 1;
            case 30 -> 2;
            default -> 3;
        };
    }

    private void selectScene(int index) {
        if (!idle() || !canEditAutonomy() || draftScheduling == null || autonomyDraft == null
                || index < 0 || index >= BudgetPreset.values().length) return;
        customScene = index == 3;
        if (customScene) return;
        if (draftScheduling.opening() != (index != 0)) toggleLegacyOpening();
        if (index != 0) autonomyDraft = new AutonomyProfile(BudgetPreset.values()[index].idleSeconds(autonomyDraft.openingIdleSeconds()),
                autonomyDraft.greeting(), autonomyDraft.existingMembers());
        dirty();
    }

    private String openingPreview() {
        if (!draftScheduling.opening()) return tr("scene.off");
        if (showsLegacyGroupControls() && draftScheduling.autonomousRounds() == 0) return tr("opening_page.rounds_help");
        if (idleRosterMode == OrdinaryMode.SELECTED && openingSelection().isEmpty()) return tr("opening_page.empty");
        return tr("scene.preview", autonomyDraft.openingIdleSeconds());
    }

    private SpaceSettingsLayout.Layout schedulingFormLayout() {
        if (confirmLeave && hasDraftChanges()) {
            var rows = List.of(SpaceSettingsLayout.note(tr("scene.leave_note")),
                    SpaceSettingsLayout.formButton(tr("scene.stay"), () -> {
                        confirmLeave = false;
                        setScrollOffset(0);
                    }, true),
                    SpaceSettingsLayout.formButton(tr("scene.discard"), PhoneOverlay::popPage, false));
            return SpaceSettingsLayout.groupLayout(font(), width(), scrollOffset(),
                    List.of(SpaceSettingsLayout.group(tr("scene.leave"), rows, List.of())));
        }
        return switch (schedulingForm) {
            case ORDINARY -> ordinaryReplyLayout();
            case OPENING -> openingSettingsLayout();
            case CONTINUATION -> continuationSettingsLayout();
            case HISTORY -> advancedSettingsLayout(historySettingsRows());
            case ASK -> advancedSettingsLayout(groupHelpRows());
            case LEGACY -> throw new IllegalStateException("Legacy scheduling does not use the settings form");
        };
    }

    private void loadOpeningSettings() {
        if (supportsScheduling()) request(Action.SCHEDULING, group.id(), 0, "", List.of(), false);
        sendOrdinaryParticipation(null);
        if (supportsAutonomy() && pendingAutonomy == null) sendAutonomy(null, null);
        if (supportsIdleRoster()) sendIdleRoster(null);
        if (supportsIdleQuota()) sendIdleQuota(null, null);
    }

    private SpaceSettingsLayout.Layout openingSettingsLayout() {
        var groups = new ArrayList<SpaceSettingsLayout.Group>();
        if (!current() || !available() || removed) {
            groups.add(SpaceSettingsLayout.group("", List.of(SpaceSettingsLayout.note(tr("directory.disconnected"))), List.of()));
        } else {
            groups.add(SpaceSettingsLayout.group(sectionTitle(tr("opening_page.enable"), canSaveScheduling()), openingToggleRows(), List.of()));
            groups.add(SpaceSettingsLayout.group(sectionTitle(ChatPage.modern() && !scheduleAdvanced ? tr("scene.wait") : scheduleLabel("opening_page.timing"), canSaveAutonomy()), openingTimingRows(), List.of()));
            groups.add(SpaceSettingsLayout.group(sectionTitle(tr("opening_page.people"), rosterChanged()), openingPeopleRows(), List.of()));
            if (showsLegacyGroupControls() && (!ChatPage.modern() || scheduleAdvanced || autonomySnapshot == null)) {
                groups.add(SpaceSettingsLayout.group(sectionTitle(tr("opening_page.quota"), openingQuotaChanged()), openingQuotaRows(), List.of()));
            }
        }
        return SpaceSettingsLayout.groupLayout(font(), width(), scrollOffset(), groups);
    }

    private void loadContinuationSettings() {
        sendOrdinaryParticipation(null);
        if (supportsHighBudget()) sendHighBudget(false);
        if (supportsCadence()) sendCadence(null, null);
        if (supportsWaitPolicy()) sendWaitPolicy(null);
        if (supportsScheduling()) request(Action.SCHEDULING, group.id(), 0, "", List.of(), false);
        clearBudgetReads();
        budgetScope = currentBudgetScope();
        readWorldBudget();
        readSponsorSource(true);
    }

    private SpaceSettingsLayout.Layout continuationSettingsLayout() {
        var groups = new ArrayList<SpaceSettingsLayout.Group>();
        if (!current() || !available() || removed) {
            groups.add(SpaceSettingsLayout.group("", List.of(SpaceSettingsLayout.note(tr("directory.disconnected"))), List.of()));
        } else if (smartGroupControls()) {
            groups.add(SpaceSettingsLayout.group(scheduleLabel("directory.continuation"),
                    continuationCadenceRows(), List.of(SpaceSettingsLayout.note(tr("continuation_page.smart_help")))));
        } else if (showsLegacyGroupControls()) {
            groups.add(SpaceSettingsLayout.group(scheduleLabel("directory.continuation"), continuationToggleRows(),
                    List.of(SpaceSettingsLayout.note(tr("continuation_page.help")))));
            groups.add(SpaceSettingsLayout.group(tr("continuation_page.interval"), continuationCadenceRows(), List.of()));
            if (!ChatPage.modern() || scheduleAdvanced || cadenceSnapshot == null)
                groups.add(SpaceSettingsLayout.group(tr("continuation_page.wait"), continuationPolicyRows(), List.of()));
        } else {
            groups.add(SpaceSettingsLayout.group("", groupModeRows(), List.of()));
        }
        return SpaceSettingsLayout.groupLayout(font(), width(), scrollOffset(), groups);
    }

    private List<SpaceSettingsLayout.Row> continuationToggleRows() {
        if (!supportsHighBudget()) return List.of(SpaceSettingsLayout.note(tr("directory.unsupported")));
        if (highSnapshot == null) return loadingSchedulingRows(highStatus, () ->
                sendHighBudget(false), pendingHigh != null);
        var rows = new ArrayList<SpaceSettingsLayout.Row>();
        boolean editable = pendingHigh == null && highCanEdit && canEditScheduling();
        rows.add(settingsToggle(tr("continuation_page.allow"), highSnapshot.enabled(), editable,
                () -> sendHighBudget(true)));
        boolean constrainedSponsor = sponsorBudget != null && (budgetReached(sponsorBudget)
                || sponsorBudget.state().equals("budget_paused") || sponsorBudget.state().equals("budget_sponsor_off"));
        boolean cannotOpen = savedScheduling != null && (!savedScheduling.opening() || savedScheduling.autonomousRounds() == 0);
        if (highSnapshot.enabled()) {
            boolean limited = !highSnapshot.effective() || constrainedSponsor || cannotOpen;
            rows.add(SpaceSettingsLayout.note(tr(limited ? "continuation_page.limited" : "high_effective")));
            if (highSnapshot.disabled()) rows.add(SpaceSettingsLayout.note(tr("continuation_page.world_disabled")));
            if (constrainedSponsor) rows.add(SpaceSettingsLayout.note(tr("continuation_page.sponsor_budget")));
            if (cannotOpen) rows.add(SpaceSettingsLayout.note(tr("continuation_page.no_opening")));
        }
        if (!highStatus.isEmpty()) rows.add(SpaceSettingsLayout.note(highStatus));
        if (pendingHigh == null && !canEditScheduling()) rows.add(SpaceSettingsLayout.note(tr("scheduling_read_only")));
        return rows;
    }

    private static boolean budgetReached(BudgetDisplay display) {
        return display.state().equals("budget_usage") && display.used() >= display.limit();
    }

    private List<SpaceSettingsLayout.Row> continuationCadenceRows() {
        if (!supportsCadence()) return List.of(SpaceSettingsLayout.note(tr("directory.unsupported")));
        if (cadenceSnapshot == null) return loadingSchedulingRows(cadenceStatus, () ->
                sendCadence(null, null), pendingCadence != null);
        var rows = new ArrayList<SpaceSettingsLayout.Row>();
        boolean editable = cadenceCanEdit && pendingCadence == null && canEditScheduling();
        String value = tr("continuation_page.seconds", cadenceSnapshot.seconds());
        String label = smartGroupControls() ? scheduleLabel("continuation_page.smart_interval") : tr("continuation_page.minimum");
        rows.add(editable ? SpaceSettingsLayout.nav(label, () -> value, this::editCadence)
                : SpaceSettingsLayout.control(label, value, null));
        if (!cadenceStatus.isEmpty()) rows.add(SpaceSettingsLayout.note(cadenceStatus));
        if (ChatPage.modern()) {
            rows.add(SpaceSettingsLayout.note(tr("scene.cadence", cadenceSnapshot.seconds())));
            rows.add(advancedControl());
            if (!scheduleAdvanced) return rows;
        }
        if (editable) rows.add(scheduleAction("ordinary_page.use_default",
                () -> sendCadence(cadenceSnapshot, null))
                .enabled(cadenceSnapshot.source() == GroupAutonomyPayloads.CadenceSource.GROUP));
        rows.add(scheduleAction("refresh", () -> sendCadence(null, null)).enabled(pendingCadence == null));
        return rows;
    }

    private List<SpaceSettingsLayout.Row> continuationPolicyRows() {
        if (!supportsWaitPolicy()) return List.of(SpaceSettingsLayout.note(tr("directory.unsupported")));
        if (waitPolicySnapshot == null) return loadingSchedulingRows(waitPolicyStatus, () ->
                sendWaitPolicy(null), pendingWaitPolicy != null);
        var rows = new ArrayList<SpaceSettingsLayout.Row>();
        boolean editable = waitPolicyCanEdit && pendingWaitPolicy == null && canEditScheduling();
        var current = waitPolicySnapshot.policy();
        waitMenu.options(java.util.Arrays.stream(GroupAutonomyPayloads.WaitPolicy.values())
                .map(GroupChatPage::continuationPolicyName).toArray(String[]::new)).selected(current.ordinal());
        waitMenu.setEnabled(editable);
        rows.add(editable ? SpaceSettingsLayout.control(tr("continuation_page.choice"), waitMenu)
                : SpaceSettingsLayout.control(tr("continuation_page.choice"), continuationPolicyName(current), null));
        if (current == GroupAutonomyPayloads.WaitPolicy.RESUME_SAME_SPONSOR) {
            rows.add(SpaceSettingsLayout.note(tr("continuation_page.same_payer_help")));
        }
        if (!waitPolicyStatus.isEmpty()) rows.add(SpaceSettingsLayout.note(waitPolicyStatus));
        rows.add(scheduleAction("refresh", () -> sendWaitPolicy(null)).enabled(pendingWaitPolicy == null));
        return rows;
    }

    private static String continuationPolicyName(GroupAutonomyPayloads.WaitPolicy policy) {
        return tr("continuation_page.policy_" + policy.name().toLowerCase(Locale.ROOT));
    }

    private List<SpaceSettingsLayout.Row> openingToggleRows() {
        if (!supportsScheduling()) return List.of(SpaceSettingsLayout.note(tr("directory.unsupported")));
        if (draftScheduling == null) return loadingSchedulingRows(status, () ->
                request(Action.SCHEDULING, group.id(), 0, "", List.of(), false), pending != null);
        var rows = new ArrayList<SpaceSettingsLayout.Row>();
        boolean editable = idle() && canEditScheduling();
        boolean preview = autonomyDraft != null;
        if (preview && editable && canEditAutonomy()) {
            if (suggestedScene != null && suggestedScene != BudgetPreset.CUSTOM) {
                rows.add(SpaceSettingsLayout.formButton(GroupBudgetPage.tr("fill",
                        GroupBudgetPage.tr(suggestedScene.name())), () -> {
                    selectScene(suggestedScene.ordinal());
                    suggestedScene = null;
                }, true));
            }
            sceneMenu.options(GroupBudgetPage.tr("SAVE"), GroupBudgetPage.tr("DAILY"),
                    GroupBudgetPage.tr("ACTIVE"), GroupBudgetPage.tr("CUSTOM"))
                    .selected(sceneIndex());
            rows.add(SpaceSettingsLayout.control(tr("scene.preset"), sceneMenu));
        }
        rows.add(settingsToggle(scheduleLabel("opening_page.allow"), draftScheduling.opening(), editable,
                this::toggleLegacyOpening));
        if (preview) {
            rows.add(SpaceSettingsLayout.note(openingPreview()));
            if (canSaveScheduling() && canSaveAutonomy()) rows.add(SpaceSettingsLayout.note(tr("scene.both")));
        }
        if (smartGroupControls()) {
            if (!preview || scheduleAdvanced) rows.add(SpaceSettingsLayout.note(scheduleLabel("opening_page.smart_help")));
        } else if (showsLegacyGroupControls()) {
            rows.add(ordinaryNumber(tr("opening_page.rounds"), draftScheduling.autonomousRounds(),
                    0, GroupChat.MAX_ROUNDS, editable, value -> setLegacyRounds(false, value)));
            rows.add(SpaceSettingsLayout.note(tr("opening_page.rounds_help")));
        } else {
            rows.addAll(groupModeRows());
        }
        if (editable) {
            rows.add(scheduleAction("opening_page.save_open", () -> send(new Request(
                    UUID.randomUUID(), Action.UPDATE_SCHEDULING, group.id(), 0, "", List.of(),
                    savedScheduling, draftScheduling))).enabled(canSaveScheduling()));
            rows.add(scheduleAction("cancel", () -> draftScheduling = savedScheduling)
                    .enabled(canSaveScheduling()));
        } else if (pending == null) rows.add(SpaceSettingsLayout.note(tr("scheduling_read_only")));
        if (!status.isEmpty()) rows.add(SpaceSettingsLayout.note(status));
        return rows;
    }

    private List<SpaceSettingsLayout.Row> openingTimingRows() {
        if (!supportsAutonomy()) return List.of(SpaceSettingsLayout.note(tr("directory.unsupported")));
        if (autonomySnapshot == null) return loadingSchedulingRows(autonomyStatus, () ->
                sendAutonomy(null, null), pendingAutonomy != null);
        var rows = new ArrayList<SpaceSettingsLayout.Row>();
        boolean editable = canEditAutonomy();
        rows.add(ordinaryNumber(scheduleLabel("opening_page.wait_seconds"), autonomyDraft.openingIdleSeconds(),
                1, Integer.MAX_VALUE, editable, value -> autonomyDraft = new AutonomyProfile(
                        value, autonomyDraft.greeting(), autonomyDraft.existingMembers())));
        if (ChatPage.modern()) {
            rows.add(advancedControl());
            if (scheduleAdvanced && editable) rows.add(SpaceSettingsLayout.note(tr("scene.number")));
        }
        if (!ChatPage.modern() || scheduleAdvanced) {
            rows.add(settingsToggle(scheduleLabel("opening_page.greeting"), autonomyDraft.greeting(), editable, () ->
                    autonomyDraft = new AutonomyProfile(autonomyDraft.openingIdleSeconds(),
                            !autonomyDraft.greeting(), autonomyDraft.existingMembers())));
            rows.add(ordinaryNumber(scheduleLabel("opening_page.greeting_count"), autonomyDraft.existingMembers(),
                    0, GroupChat.MAX_MEMBERS, editable, value -> autonomyDraft = new AutonomyProfile(
                            autonomyDraft.openingIdleSeconds(), autonomyDraft.greeting(), value)));
        }
        if (editable) {
            rows.add(scheduleAction("opening_page.save_timing",
                    () -> sendAutonomy(autonomySnapshot, autonomyDraft)).enabled(canSaveAutonomy()));
            rows.add(scheduleAction("cancel",
                    () -> autonomyDraft = autonomySnapshot.profile()).enabled(canSaveAutonomy()));
            rows.add(scheduleAction("ordinary_page.use_default",
                    () -> sendAutonomy(autonomySnapshot, null)).enabled(canRestoreAutonomy()));
        } else if (pendingAutonomy == null) rows.add(SpaceSettingsLayout.note(tr("scheduling_read_only")));
        if (!autonomyStatus.isEmpty()) rows.add(SpaceSettingsLayout.note(autonomyStatus));
        return rows;
    }

    private List<UUID> openingSelection() {
        return idleRosterMode != OrdinaryMode.SELECTED ? List.of()
                : group.members().stream().filter(member -> member.actor().kind() == GroupChat.Kind.MAID)
                .map(member -> member.actor().id()).filter(idleRosterSelected::contains).toList();
    }

    private List<SpaceSettingsLayout.Row> openingPeopleRows() {
        if (!supportsIdleRoster()) return List.of(SpaceSettingsLayout.note(tr("directory.unsupported")));
        if (idleRoster == null) return loadingSchedulingRows(idleRosterStatus, () ->
                sendIdleRoster(null), pendingIdleRoster != null);
        var rows = new ArrayList<SpaceSettingsLayout.Row>();
        boolean editable = pendingIdleRoster == null && idleRoster.canEdit() && canEditScheduling();
        String all = tr("ordinary_page.mode_all");
        String picked = tr("ordinary_page.mode_selected");
        idleMenu.options(all, picked).selected(idleRosterMode == OrdinaryMode.ALL ? 0 : 1);
        idleMenu.setEnabled(editable);
        rows.add(editable ? SpaceSettingsLayout.control(scheduleLabel("opening_page.mode"), idleMenu)
                : SpaceSettingsLayout.control(scheduleLabel("opening_page.mode"),
                        idleRoster.mode() == OrdinaryMode.ALL ? all : picked, null));
        if (idleRosterMode == OrdinaryMode.SELECTED) {
            if (openingSelection().isEmpty()) rows.add(SpaceSettingsLayout.note(tr("opening_page.empty")));
            for (var member : group.members()) {
                if (member.actor().kind() != GroupChat.Kind.MAID) continue;
                UUID id = member.actor().id();
                boolean selected = idleRosterSelected.contains(id);
                if (!editable && !selected) continue;
                String label = tr(idleRoster.eligible().contains(id)
                        ? "ordinary_page.eligible" : "ordinary_page.ineligible", member.name());
                rows.add(settingsToggle(label, selected, editable, () -> {
                    if (!idleRosterSelected.add(id)) idleRosterSelected.remove(id);
                }));
            }
        }
        if (!idleRosterStatus.isEmpty()) rows.add(SpaceSettingsLayout.note(idleRosterStatus));
        if (editable) {
            boolean changed = idleRosterMode != idleRoster.mode()
                    || !Set.copyOf(openingSelection()).equals(Set.copyOf(idleRoster.selected()));
            rows.add(scheduleAction("opening_page.save_people", () -> sendIdleRoster(
                    new GroupOrdinaryParticipationPayloads.Change(idleRoster.version(), idleRosterMode,
                            openingSelection()))).enabled(changed));
            rows.add(scheduleAction("cancel", () -> {
                idleRosterMode = idleRoster.mode();
                idleRosterSelected.clear();
                idleRosterSelected.addAll(idleRoster.selected());
                idleMenu.setExpanded(false);
            }).enabled(changed));
        } else if (pendingIdleRoster == null) rows.add(SpaceSettingsLayout.note(tr("scheduling_read_only")));
        rows.add(scheduleAction("refresh", () -> sendIdleRoster(null)).enabled(pendingIdleRoster == null));
        return rows;
    }

    private TextProfile openingQuotaInitial() {
        var profile = idleQuotaSnapshot.profile();
        return profile == null ? new TextProfile(1, 1)
                : new TextProfile(Math.max(1, profile.participants()), profile.repliesPerParticipant());
    }

    private boolean openingQuotaChanged() {
        return idleQuotaSnapshot != null && idleQuotaDraft != null && !idleQuotaDraft.equals(openingQuotaInitial());
    }

    private List<SpaceSettingsLayout.Row> openingQuotaRows() {
        if (!supportsIdleQuota()) return List.of(SpaceSettingsLayout.note(tr("directory.unsupported")));
        if (idleQuotaSnapshot == null) return loadingSchedulingRows(idleQuotaStatus, () ->
                sendIdleQuota(null, null), pendingIdleQuota != null);
        var rows = new ArrayList<SpaceSettingsLayout.Row>();
        boolean editable = idleQuotaEditable && canEditScheduling();
        var shown = editable ? idleQuotaDraft : idleQuotaSnapshot.profile();
        if (shown == null) shown = openingQuotaInitial();
        rows.add(ordinaryNumber(tr("ordinary_page.max_maids"), shown.participants(), 1, GroupChat.MAX_MEMBERS,
                editable, value -> idleQuotaDraft = new TextProfile(value, idleQuotaDraft.repliesPerParticipant())));
        rows.add(ordinaryNumber(tr("ordinary_page.max_replies"), shown.repliesPerParticipant(), 1, Integer.MAX_VALUE,
                editable, value -> idleQuotaDraft = new TextProfile(idleQuotaDraft.participants(), value)));
        rows.add(SpaceSettingsLayout.note(tr(switch (idleQuotaSnapshot.source()) {
            case IDLE_OVERRIDE -> "ordinary_page.group_source";
            case TEXT_FALLBACK -> "opening_page.same_as_replies";
            case LEGACY_SINGLE -> "opening_page.default_one";
        })));
        if (!idleQuotaStatus.isEmpty()) rows.add(SpaceSettingsLayout.note(idleQuotaStatus));
        if (editable) {
            rows.add(scheduleAction("ordinary_page.save_quota",
                    () -> sendIdleQuota(idleQuotaSnapshot, idleQuotaDraft)).enabled(canSaveIdleQuota()));
            rows.add(scheduleAction("cancel",
                    () -> idleQuotaDraft = openingQuotaInitial()).enabled(openingQuotaChanged()));
            rows.add(scheduleAction("ordinary_page.use_default",
                    () -> sendIdleQuota(idleQuotaSnapshot, null)).enabled(idleQuotaHasOverride()));
        } else rows.add(SpaceSettingsLayout.note(tr("scheduling_read_only")));
        return rows;
    }

    private static List<SpaceSettingsLayout.Row> loadingSchedulingRows(String status, Runnable refresh, boolean busy) {
        return List.of(SpaceSettingsLayout.note(status.isEmpty() ? tr("loading") : status),
                scheduleAction("refresh", refresh).enabled(!busy));
    }

    private boolean smartGroupControls() {
        return ordinarySnapshot != null && ordinarySnapshot.mode() == OrdinaryMode.SMART;
    }

    private boolean showsLegacyGroupControls() {
        return !supportsOrdinaryParticipation() || ordinarySnapshot != null && !smartGroupControls();
    }

    private List<SpaceSettingsLayout.Row> groupModeRows() {
        return loadingSchedulingRows(ordinaryStatus, () -> sendOrdinaryParticipation(null), pendingOrdinary != null);
    }

    private static SpaceSettingsLayout.Row settingsToggle(String label, boolean value, boolean editable, Runnable action) {
        if (!editable) return SpaceSettingsLayout.control(label, tr(value ? "scheduling_on" : "scheduling_off"), null);
        var toggle = new PhoneSwitch().on(value).onChange(next -> action.run());
        return SpaceSettingsLayout.control(label, toggle, action);
    }

    private boolean canEditTextProfile() {
        return supportsTextScheduling() && pendingTextScheduling == null && textSnapshot != null
                && textCanEdit && canEditScheduling();
    }

    private boolean canSaveTextProfile() {
        return canEditTextProfile() && textDraft.participants() > 0 && !textDraft.equals(textSnapshot.profile());
    }

    private boolean canRestoreTextProfile() {
        return canEditTextProfile() && textSnapshot.source() == TextProfileSource.GROUP_OVERRIDE;
    }


    private boolean supportsOrdinaryParticipation() {
        var player = Minecraft.getInstance().player;
        return sameSession() && !removed && group != null && player != null
                && group.member(Actor.player(player.getUUID())) != null
                && NetworkRegistry.hasChannel(session, Response.TYPE.id())
                && NetworkRegistry.hasChannel(session, GroupOrdinaryParticipationPayloads.Request.TYPE.id())
                && NetworkRegistry.hasChannel(session, GroupOrdinaryParticipationPayloads.Result.TYPE.id());
    }

    private void sendOrdinaryParticipation(GroupOrdinaryParticipationPayloads.Change change) {
        if (pendingOrdinary != null || !current() || PhoneOverlay.getCurrentPage() != this
                || !supportsOrdinaryParticipation()) return;
        pendingOrdinary = new GroupOrdinaryParticipationPayloads.Request(UUID.randomUUID(), group.id(), change);
        ordinaryPlayer = Minecraft.getInstance().player;
        ordinaryDeadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(8);
        ordinaryStatus = tr("loading");
        ordinarySnapshot = null;
        PacketDistributor.sendToServer(pendingOrdinary);
        dirty();
    }

    public static void receiveOrdinaryParticipation(GroupOrdinaryParticipationPayloads.Result result, Player player) {
        if (player != Minecraft.getInstance().player
                || !(PhoneOverlay.getCurrentPage() instanceof GroupChatPage page)
                || page.view != View.SCHEDULING || !page.current() || !page.supportsOrdinaryParticipation()) return;
        var request = page.pendingOrdinary;
        if (request == null || player != page.ordinaryPlayer || System.nanoTime() - page.ordinaryDeadline >= 0
                || !request.id().equals(result.id()) || !request.group().equals(result.group())
                || !page.group.id().equals(result.group())) return;

        var snapshot = result.snapshot();
        if (result.status() == Status.OK && (snapshot == null || (request.change() != null
                && snapshot.version() <= request.change().expectedVersion()))) return;
        page.pendingOrdinary = null;
        var refreshDraft = page.refreshingOrdinaryDraft;
        page.refreshingOrdinaryDraft = null;
        if (result.status() == Status.OK) {
            page.ordinarySnapshot = snapshot;
            boolean retainDraft = refreshDraft != null && snapshot.canEdit()
                    && refreshDraft.version() == snapshot.version();
            page.ordinaryMode = retainDraft ? refreshDraft.mode() : snapshot.mode();
            page.ordinarySelected = new LinkedHashSet<>(retainDraft ? refreshDraft.selected() : snapshot.selected());
            page.ordinaryStatus = request.change() == null ? "" : tr("scheduling_saved");
        } else if (result.status() == Status.CONFLICT && request.change() != null) {
            page.sendOrdinaryParticipation(null);
            page.ordinaryStatus = tr("ordinary_conflict");
        } else {
            page.ordinaryStatus = tr("ordinary_unavailable");
        }
        page.dirty();
    }

    private List<OrdinaryRow> ordinaryRows() {
        if (!supportsOrdinaryParticipation()) return List.of();
        var rows = new ArrayList<OrdinaryRow>();
        var state = ordinarySnapshot;
        if (state == null) {
            rows.add(new OrdinaryRow(ordinaryStatus, null));
            if (pendingOrdinary == null) {
                rows.add(new OrdinaryRow(tr("ordinary_refresh"), () -> sendOrdinaryParticipation(null)));
            }
            return rows;
        }
        boolean editable = state.canEdit() && canEditScheduling();
        rows.add(new OrdinaryRow(tr("ordinary_applied", ordinaryModeName(state.mode()), state.capacity()), null));
        if (!ordinaryStatus.isEmpty()) rows.add(new OrdinaryRow(ordinaryStatus, null));
        if (state.version() == 0) rows.add(new OrdinaryRow(tr("ordinary_legacy"), null));
        if (state.highBudget()) rows.add(new OrdinaryRow(tr("ordinary_high"), null));
        if (state.mode() == OrdinaryMode.ALL && state.participants() == 0) {
            rows.add(new OrdinaryRow(tr("ordinary_all_zero", state.replies()), null));
        }
        if (state.reason() != null) {
            rows.add(new OrdinaryRow(tr(switch (state.reason()) {
                case DISABLED -> "ordinary_disabled";
                case NO_ELIGIBLE -> "ordinary_no_eligible";
                case MISSING_CREDENTIAL -> "ordinary_missing_credential";
                case SPONSOR_DISABLED -> "ordinary_sponsor_disabled";
                case SPONSOR_REVOKED -> "ordinary_sponsor_revoked";
                case DAILY_LIMIT -> "ordinary_daily_limit";
                case UNAVAILABLE -> "ordinary_unavailable";
            }), null));
        } else if (state.mode() != OrdinaryMode.ALL && state.capacity() < state.participants()) {
            rows.add(new OrdinaryRow(tr("ordinary_short", state.capacity(), state.participants()), null));
        }
        if (editable) {
            ordinaryMenu.options(java.util.Arrays.stream(OrdinaryMode.values())
                    .map(GroupChatPage::ordinaryModeName).toArray(String[]::new)).selected(ordinaryMode.ordinal());
            rows.add(new OrdinaryRow("", null, null, ordinaryMenu));
        } else {
            rows.add(new OrdinaryRow(tr("scheduling_read_only"), null));
        }
        appendParticipationMembers(rows, ordinaryMode, ordinarySelected, state.eligible(), editable, false);
        if (editable) {
            var selected = ordinaryMode == OrdinaryMode.SELECTED ? group.members().stream()
                    .filter(member -> member.actor().kind() == GroupChat.Kind.MAID)
                    .map(member -> member.actor().id()).filter(ordinarySelected::contains).toList() : List.<UUID>of();
            boolean changed = state.version() == 0 || state.mode() != ordinaryMode
                    || !java.util.Set.copyOf(selected).equals(java.util.Set.copyOf(state.selected()));
            if (changed) rows.add(new OrdinaryRow(tr("ordinary_save"), () -> sendOrdinaryParticipation(
                    new GroupOrdinaryParticipationPayloads.Change(state.version(), ordinaryMode, selected))));
        }
        return rows;
    }

    private void appendParticipationMembers(List<OrdinaryRow> rows, OrdinaryMode mode,
            java.util.Set<UUID> selection, List<UUID> eligible, boolean editable, boolean showAll) {
        if (mode == OrdinaryMode.SELECTED || showAll) {
            for (var member : group.members()) {
                if (member.actor().kind() != GroupChat.Kind.MAID) continue;
                var id = member.actor().id();
                boolean selected = mode == OrdinaryMode.ALL || selection.contains(id);
                if (!editable && !selected && !showAll) continue;
                rows.add(new OrdinaryRow(tr(selected ? "ordinary_member_selected" : "ordinary_member_available",
                        member.name(), tr(eligible.contains(id) ? "ordinary_eligible" : "ordinary_ineligible")),
                        editable ? () -> {
                            if (selected) selection.remove(id);
                            else selection.add(id);
                        } : null, selected, null));
            }
        }
    }

    private boolean supportsIdleRoster() {
        return sameSession() && !removed && group != null
                && NetworkRegistry.hasChannel(session, GroupAutonomyPayloads.IdleRosterRequest.TYPE.id())
                && NetworkRegistry.hasChannel(session, GroupAutonomyPayloads.IdleRosterResult.TYPE.id());
    }

    private void sendIdleRoster(GroupOrdinaryParticipationPayloads.Change change) {
        if (pendingIdleRoster != null || !current() || PhoneOverlay.getCurrentPage() != this
                || !supportsIdleRoster()) return;
        pendingIdleRoster = new GroupOrdinaryParticipationPayloads.Request(UUID.randomUUID(), group.id(), change);
        idleRosterDeadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(8);
        idleRosterStatus = tr("loading");
        PacketDistributor.sendToServer(new GroupAutonomyPayloads.IdleRosterRequest(pendingIdleRoster));
        dirty();
    }

    public static void receiveIdleRoster(GroupOrdinaryParticipationPayloads.Result result, Player player) {
        if (player != Minecraft.getInstance().player
                || !(PhoneOverlay.getCurrentPage() instanceof GroupChatPage page)
                || page.view != View.SCHEDULING || !page.current() || !page.supportsIdleRoster()) return;
        var request = page.pendingIdleRoster;
        if (request == null || System.nanoTime() - page.idleRosterDeadline >= 0
                || !request.id().equals(result.id()) || !request.group().equals(result.group())
                || !page.group.id().equals(result.group())) return;
        page.pendingIdleRoster = null;
        if (result.status() == Status.OK && result.snapshot() != null) {
            page.idleRoster = result.snapshot();
            page.idleRosterMode = page.idleRoster.mode();
            page.idleRosterSelected.clear();
            page.idleRosterSelected.addAll(page.idleRoster.selected());
            page.idleRosterStatus = request.change() == null ? "" : tr("scheduling_saved");
        } else if (result.status() == Status.CONFLICT) {
            page.idleRoster = null;
            page.sendIdleRoster(null);
            page.idleRosterStatus = tr("ordinary_conflict");
        } else {
            page.idleRosterStatus = tr("ordinary_unavailable");
        }
        page.dirty();
    }

    private List<OrdinaryRow> schedulingParticipationRows() {
        var rows = new ArrayList<>(ordinaryRows());
        if (!supportsIdleRoster()) return rows;
        rows.add(new OrdinaryRow(tr("idle_roster_title"), null));
        if (!idleRosterStatus.isEmpty()) rows.add(new OrdinaryRow(idleRosterStatus, null));
        if (pendingIdleRoster == null) {
            rows.add(new OrdinaryRow(tr("idle_roster_refresh"), () -> sendIdleRoster(null)));
        }
        if (idleRoster == null) return rows;
        rows.add(new OrdinaryRow(tr("idle_roster_applied", ordinaryModeName(idleRoster.mode())), null));
        boolean editable = idleRoster.canEdit() && pendingIdleRoster == null;
        if (editable) {
            idleMenu.options(ordinaryModeName(OrdinaryMode.ALL), ordinaryModeName(OrdinaryMode.SELECTED))
                    .selected(idleRosterMode == OrdinaryMode.ALL ? 0 : 1);
            rows.add(new OrdinaryRow("", null, null, idleMenu));
        } else if (!idleRoster.canEdit()) {
            rows.add(new OrdinaryRow(tr("scheduling_read_only"), null));
        }
        var selected = idleRosterMode == OrdinaryMode.SELECTED ? group.members().stream()
                .filter(member -> member.actor().kind() == GroupChat.Kind.MAID)
                .map(member -> member.actor().id()).filter(idleRosterSelected::contains).toList() : List.<UUID>of();
        if (idleRosterMode == OrdinaryMode.SELECTED && selected.isEmpty()) {
            rows.add(new OrdinaryRow(tr("idle_roster_empty"), null));
        }
        appendParticipationMembers(rows, idleRosterMode, idleRosterSelected, idleRoster.eligible(),
                editable && idleRosterMode == OrdinaryMode.SELECTED, true);
        if (editable && (idleRoster.mode() != idleRosterMode
                || !java.util.Set.copyOf(idleRoster.selected()).equals(java.util.Set.copyOf(selected)))) {
            rows.add(new OrdinaryRow(tr("ordinary_save"), () -> sendIdleRoster(
                    new GroupOrdinaryParticipationPayloads.Change(idleRoster.version(), idleRosterMode, selected))));
        }
        return rows;
    }

    private static String ordinaryModeName(OrdinaryMode mode) {
        return tr(switch (mode) {
            case SMART -> "ordinary_smart";
            case SELECTED -> "ordinary_selected";
            case ALL -> "ordinary_all";
        });
    }

    private void resetOrdinaryParticipation() {
        refreshingOrdinaryDraft = null;
        pendingOrdinary = null;
        ordinarySnapshot = null;
        ordinarySelected.clear();
        ordinaryPlayer = null;
        ordinaryStatus = tr("loading");
    }

    private int textProfileRows() {
        return !supportsTextScheduling() ? 0 : editingSmartReplies() || textSnapshot == null ? 1 : 8;
    }

    private boolean editingSmartReplies() {
        return ordinarySnapshot != null && ordinaryMode == OrdinaryMode.SMART;
    }

    private void renderTextProfile(GuiGraphics g, int x, int y) {
        int h = rowHeight();
        if (editingSmartReplies()) {
            label(g, tr("ordinary_page.smart_limits"), x, y, rowWidth(), h);
            return;
        }
        label(g, textStatus.isEmpty() ? tr("text_profile_title") : textStatus, x, y, rowWidth(), h);
        if (textSnapshot == null) return;
        var profile = textSnapshot.profile();
        boolean high = highBudgetEffective();
        label(g, tr(high ? "high_normal_n" : "text_profile_applied_n", profile.participants()),
                x, y + h, rowWidth(), h);
        label(g, tr(high ? "high_normal_r" : "text_profile_applied_r", profile.repliesPerParticipant()),
                x, y + 2 * h, rowWidth(), h);
        label(g, tr(switch (textSnapshot.source()) {
            case WORLD_DEFAULT -> "text_profile_world";
            case GROUP_OVERRIDE -> "text_profile_group";
            case LEGACY_WORLD -> "text_profile_legacy_world";
            case LEGACY_GROUP -> "text_profile_legacy_group";
        }), x, y + 3 * h, rowWidth(), h);
        label(g, tr(textSnapshot.disabled() ? "text_profile_disabled" : "text_profile_enabled"),
                x, y + 4 * h, rowWidth(), h);
        if (!textCanEdit || !canEditScheduling()) {
            label(g, tr("scheduling_read_only"), x, y + 5 * h, rowWidth(), h);
            label(g, tr("text_profile_n", profile.participants(), GroupChat.MAX_MEMBERS),
                    x, y + 6 * h, rowWidth(), h);
            label(g, tr("text_profile_r", profile.repliesPerParticipant()), x, y + 7 * h, rowWidth(), h);
            return;
        }
        renderTextStepper(g, x, y + 5 * h, tr("text_profile_n", textDraft.participants(), GroupChat.MAX_MEMBERS),
                textDraft.participants(), GroupChat.MAX_MEMBERS);
        renderTextStepper(g, x, y + 6 * h, tr("text_profile_r", textDraft.repliesPerParticipant()),
                textDraft.repliesPerParticipant(), Integer.MAX_VALUE);
        int half = rowWidth() / 2;
        button(g, tr("text_profile_save"), x, y + 7 * h, half, canSaveTextProfile());
        button(g, tr("text_profile_restore"), x + half, y + 7 * h, rowWidth() - half, canRestoreTextProfile());
    }

    private int textStepperWidth() {
        return Math.min(rowHeight(), rowWidth() / 4);
    }

    private void renderTextStepper(GuiGraphics g, int x, int y, String value, int number, int max) {
        renderSchedulingStepper(g, x, y, value,
                canEditTextProfile() && number > 1, canEditTextProfile() && number < max);
    }

    private void renderSchedulingStepper(GuiGraphics g, int x, int y, String value,
            boolean decrease, boolean increase) {
        int edge = textStepperWidth();
        button(g, "−", x, y, edge, decrease);
        label(g, value, x + edge, y, rowWidth() - 2 * edge, rowHeight());
        button(g, "+", x + rowWidth() - edge, y, edge, increase);
    }

    private void clickTextProfile(int row, double x) {
        if (!canEditTextProfile()) return;
        if (row == 7) {
            if (x < rowWidth() / 2) {
                if (canSaveTextProfile()) sendTextProfile(textSnapshot, textDraft);
            } else if (canRestoreTextProfile()) {
                sendTextProfile(textSnapshot, null);
            }
            return;
        }
        int delta = x < textStepperWidth() ? -1 : x >= rowWidth() - textStepperWidth() ? 1 : 0;
        if (delta == 0) return;
        int n = textDraft.participants();
        int r = textDraft.repliesPerParticipant();
        if (row == 5 && (delta < 0 ? n > 1 : n < GroupChat.MAX_MEMBERS)) {
            textDraft = new TextProfile(n + delta, r);
        } else if (row == 6 && (delta < 0 ? r > 1 : r < Integer.MAX_VALUE)) {
            textDraft = new TextProfile(n, r + delta);
        }
        textStatus = "";
        dirty();
    }

    private boolean supportsIdleQuota() {
        return sameSession() && NetworkRegistry.hasChannel(session, GroupAutonomyPayloads.IdleRequest.TYPE.id())
                && NetworkRegistry.hasChannel(session, GroupAutonomyPayloads.IdleResult.TYPE.id());
    }

    private void sendIdleQuota(GroupAutonomyPayloads.IdleSnapshot expected, TextProfile next) {
        if (!current() || PhoneOverlay.getCurrentPage() != this || !supportsIdleQuota()
                || (pendingIdleQuota != null && expected != null)) return;
        pendingIdleQuota = UUID.randomUUID();
        idleQuotaDeadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(8);
        idleQuotaSnapshot = null;
        idleQuotaDraft = null;
        idleQuotaEditable = false;
        idleQuotaStatus = tr("loading");
        PacketDistributor.sendToServer(new GroupAutonomyPayloads.IdleRequest(pendingIdleQuota, group.id(), expected, next));
        dirty();
    }

    public static void receiveIdleQuota(GroupAutonomyPayloads.IdleResult result, Player player) {
        if (player != Minecraft.getInstance().player
                || !(PhoneOverlay.getCurrentPage() instanceof GroupChatPage page)
                || page.view != View.SCHEDULING || !page.current() || page.removed || page.group == null
                || !page.group.id().equals(result.group()) || !result.id().equals(page.pendingIdleQuota)) return;
        page.pendingIdleQuota = null;
        if (result.status() == Status.OK && result.snapshot() != null) {
            page.idleQuotaSnapshot = result.snapshot();
            var profile = result.snapshot().profile();
            page.idleQuotaDraft = profile == null ? new TextProfile(1, 1)
                    : new TextProfile(Math.max(1, profile.participants()), profile.repliesPerParticipant());
            page.idleQuotaEditable = result.canEdit();
            page.idleQuotaStatus = "";
        } else {
            page.idleQuotaStatus = result.status() == Status.CONFLICT ? tr("scheduling_conflict")
                    : tr("text_profile_failed", tr(result.status().name().toLowerCase(Locale.ROOT)));
        }
        dirty();
    }

    private int legacySchedulingRows() {
        return draftScheduling == null || !sameSession() ? 0 : supportsTextScheduling() ? 2 : 3;
    }

    private void readSponsorSource(boolean mayRetry) {
        sponsorNotice = GroupDialoguePaymentPage.tr("unavailable");
        if (!GroupDialoguePaymentClient.available(session)) return;
        if (!GroupDialoguePaymentClient.secure(session)) {
            sponsorNotice = GroupDialoguePaymentPage.tr("untrusted");
            return;
        }
        var scope = currentBudgetScope();
        if (scope == null) return;
        boolean budgetWire = GroupDialoguePaymentClient.budgetAvailable(session);
        UUID requestedGroup = group.id();
        var request = new GroupDialoguePaymentPayloads.Request(UUID.randomUUID(), null,
                GroupDialoguePaymentClient.nextOperation(), requestedGroup,
                GroupDialoguePaymentPayloads.Action.READ, 0, 0, null);
        sponsorReceiver = receipt -> {
            cancelSponsorRead();
            if (!current() || PhoneOverlay.getCurrentPage() != this || removed
                    || !scope.equals(currentBudgetScope()) || !request.exchange().equals(receipt.exchange())) return;
            var result = receipt.result();
            if (result == GroupDialoguePaymentPayloads.Result.OK) {
                sponsorSource = receipt.token() != null && receipt.sponsor() != null
                        ? receipt.sponsor().textSource() : null;
                var sponsor = receipt.sponsor();
                if (budgetWire && receipt.token() != null && sponsor != null) {
                    sponsorBudget = new BudgetDisplay(sponsor.paused() ? "budget_paused"
                            : !sponsor.enabled() ? "budget_sponsor_off"
                            : sponsor.unlimited() ? "budget_unlimited" : "budget_usage",
                            sponsor.used(), sponsor.dailyLimit());
                }
                sponsorNotice = GroupDialoguePaymentPage.tr("unavailable");
            } else {
                sponsorNotice = GroupDialoguePaymentPage.resultText(result);
                if (mayRetry && result == GroupDialoguePaymentPayloads.Result.SLOW_DOWN) {
                    sponsorRetryAt = System.nanoTime() + GroupDialoguePaymentPage.READ_RETRY_DELAY;
                }
            }
            dirty();
        };
        if (GroupDialoguePaymentClient.send(session, request, 0, sponsorReceiver)) {
            sponsorDeadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(8);
            sponsorNotice = GroupDialoguePaymentPage.tr("loading");
        } else cancelSponsorRead();
    }

    private void cancelSponsorRead() {
        if (sponsorReceiver != null) GroupDialoguePaymentClient.cancel(sponsorReceiver);
        sponsorReceiver = null;
        sponsorDeadline = 0;
    }

    private void tickSponsorRead(long now) {
        if (sponsorDeadline != 0 && now - sponsorDeadline >= 0) {
            cancelSponsorRead();
            sponsorNotice = tr("timeout");
            dirty();
        }
        if (sponsorRetryAt != 0 && now - sponsorRetryAt >= 0) {
            sponsorRetryAt = 0;
            if (current() && !removed) readSponsorSource(false);
            dirty();
        }
    }

    private String sponsorStatusText() {
        if (!sameSession() || removed || !GroupDialoguePaymentClient.secure(session))
            return GroupDialoguePaymentPage.tr("untrusted");
        if (sponsorSource != null) return GroupDialoguePaymentPage.textSourceState(sponsorSource);
        return sponsorNotice.isEmpty() ? GroupDialoguePaymentPage.tr("unavailable") : sponsorNotice;
    }

    private boolean canOpenSponsorConfiguration() {
        return current() && !removed;
    }

    private void renderSponsorSource(GuiGraphics g, int x, int y) {
        int h = rowHeight();
        int w = rowWidth();
        label(g, tr("sponsor_source_title"), x, y, w, h);
        label(g, tr("sponsor_source_personal"), x, y + h, w, h);
        label(g, tr("sponsor_source_group"), x, y + 2 * h, w, h);
        label(g, tr("sponsor_source_group_scope"), x, y + 3 * h, w, h);
        label(g, sponsorStatusText(), x, y + 4 * h, w, h);
        if (sameSession() && !removed && GroupDialoguePaymentClient.secure(session)
                && sponsorSource != null && sponsorSource.model() != null) {
            label(g, GroupDialoguePaymentPage.textSourceModel(sponsorSource), x, y + 5 * h, w, h);
        }
        button(g, tr("sponsor_source_configure"), x, y + (SPONSOR_SOURCE_ROWS - 1) * h, w,
                canOpenSponsorConfiguration());
    }

    private int idleQuotaRows() {
        return !supportsIdleQuota() ? 0 : idleQuotaSnapshot == null ? 2 : 9;
    }

    private boolean idleQuotaHasOverride() {
        return idleQuotaSnapshot.source() == GroupAutonomyPayloads.IdleSource.IDLE_OVERRIDE;
    }

    private boolean canSaveIdleQuota() {
        return idleQuotaEditable && canEditScheduling()
                && (!idleQuotaHasOverride() || !idleQuotaDraft.equals(idleQuotaSnapshot.profile()));
    }

    private void renderIdleQuota(GuiGraphics g, int x, int y) {
        int h = rowHeight();
        int w = rowWidth();
        label(g, tr("idle_quota_title"), x, y, w, h);
        if (idleQuotaSnapshot == null) {
            label(g, idleQuotaStatus.isEmpty() ? tr("loading") : idleQuotaStatus, x, y + h, w, h);
            return;
        }
        var profile = idleQuotaSnapshot.profile();
        label(g, tr(switch (idleQuotaSnapshot.source()) {
            case IDLE_OVERRIDE -> "idle_quota_override";
            case TEXT_FALLBACK -> "idle_quota_fallback";
            case LEGACY_SINGLE -> "idle_quota_legacy";
        }), x, y + h, w, h);
        label(g, tr("idle_quota_n", profile == null ? 1 : profile.participants()), x, y + 2 * h, w, h);
        label(g, tr("idle_quota_r", profile == null ? 1 : profile.repliesPerParticipant()), x, y + 3 * h, w, h);
        label(g, tr(idleQuotaSnapshot.disabled() ? "idle_quota_disabled"
                : !idleQuotaSnapshot.enabled() ? "idle_quota_off"
                : profile != null && profile.participants() == 0 ? "idle_quota_zero" : "idle_quota_on"),
                x, y + 4 * h, w, h);
        label(g, tr("idle_quota_restore_hint"), x, y + 5 * h, w, h);
        boolean edit = idleQuotaEditable && canEditScheduling();
        int n = idleQuotaDraft.participants();
        int r = idleQuotaDraft.repliesPerParticipant();
        renderSchedulingStepper(g, x, y + 6 * h, tr("text_profile_n", n, GroupChat.MAX_MEMBERS),
                edit && n > 1, edit && n < GroupChat.MAX_MEMBERS);
        renderSchedulingStepper(g, x, y + 7 * h, tr("text_profile_r", r),
                edit && r > 1, edit && r < Integer.MAX_VALUE);
        int half = w / 2;
        button(g, tr("idle_quota_save"), x, y + 8 * h, half, canSaveIdleQuota());
        button(g, tr("text_profile_restore"), x + half, y + 8 * h, w - half, edit && idleQuotaHasOverride());
    }

    private void clickIdleQuota(int row, double x) {
        if (!idleQuotaEditable || !canEditScheduling()) return;
        if (row == 8) {
            if (x < rowWidth() / 2) {
                if (canSaveIdleQuota()) sendIdleQuota(idleQuotaSnapshot, idleQuotaDraft);
            } else if (idleQuotaHasOverride()) {
                sendIdleQuota(idleQuotaSnapshot, null);
            }
            return;
        }
        int delta = x < textStepperWidth() ? -1 : x >= rowWidth() - textStepperWidth() ? 1 : 0;
        if (delta == 0) return;
        int n = idleQuotaDraft.participants();
        int r = idleQuotaDraft.repliesPerParticipant();
        if (row == 6 && (delta < 0 ? n > 1 : n < GroupChat.MAX_MEMBERS)) {
            idleQuotaDraft = new TextProfile(n + delta, r);
        } else if (row == 7 && (delta < 0 ? r > 1 : r < Integer.MAX_VALUE)) {
            idleQuotaDraft = new TextProfile(n, r + delta);
        }
        dirty();
    }

    private boolean canEditScheduling() {
        var player = Minecraft.getInstance().player;
        return player != null && group.members().getFirst().actor().equals(Actor.player(player.getUUID()));
    }

    private boolean canSaveScheduling() {
        return idle() && supportsScheduling() && canEditScheduling() && draftScheduling != null
                && !draftScheduling.equals(savedScheduling);
    }

    private boolean picker() { return view == View.CREATE || view == View.CONTACT_CREATE || view == View.ADD_MAIDS || view == View.INVITE; }
    private boolean groupSearch() { return view == View.GROUPS && ChatPage.modern(); }
    private boolean editing() { return groupSearch() || view == View.CREATE || view == View.CONTACT_CREATE || view == View.CHAT || view == View.NEARBY; }
    private int pad() { return PhoneText.px(5); }
    private int rowHeight() {
        int base = topBarLineHeight() + 2 * pad();
        return ChatPage.modern() && (view == View.GROUPS || picker()) ? Math.max(base, PhoneText.px(38)) : base;
    }
    private int headerHeight() { return topBarLineHeight() + 2 * pad(); }
    private int inputHeight() { return editing() ? input.preferredHeight(font()) + pad() : 0; }
    private int rowsTop() { return pad() + inputHeight() + (view == View.CONTACT_CREATE ? 1 : 2) * headerHeight() + pad()
            + (supportsCreateGreeting() ? headerHeight() : 0); }
    private int rowWidth() { return Math.max(1, width() - 2 * pad()); }

    private List<Group> visibleGroups() {
        String search = groupSearch() ? input.value().strip().toLowerCase(Locale.ROOT) : "";
        return search.isEmpty() ? List.copyOf(groups.values())
                : groups.values().stream().filter(g -> g.name().toLowerCase(Locale.ROOT).contains(search)).toList();
    }

    private List<Member> visibleCandidates() {
        String search = view == View.CONTACT_CREATE ? input.value().strip().toLowerCase(Locale.ROOT) : "";
        return candidates.values().stream()
                .filter(member -> callOrigin == null || callEligible(member))
                .filter(member -> member.name().toLowerCase(Locale.ROOT).contains(search)).toList();
    }

    @Override protected String title() {
        return switch (view) {
            case GROUPS -> forwardPost != null ? SpacePhonePage.tr("forward_group")
                    : tr(managementPicker ? "management_title" : quickSetupQuestion != null ? "quick_setup_select" : selectForScheduling ? "scheduling_select" : "title");
            case CREATE, CONTACT_CREATE -> tr("create");
            case NEARBY -> tr("nearby");
            case ADD_MAIDS -> tr("add_maids");
            case INVITE -> tr("invite");
            case CHAT -> demo == null ? group.name() : demo.definition().title();
            case MEMBERS -> tr(switch (settingsView) {
                case OVERVIEW -> "settings";
                case ALL_MEMBERS -> "settings_members";
            });
            case SCHEDULING -> switch (schedulingForm) {
                case LEGACY -> group.name();
                case ORDINARY -> scheduleLabel("directory.ordinary");
                case OPENING -> scheduleLabel("directory.opening");
                case CONTINUATION -> scheduleLabel("directory.continuation");
                case HISTORY -> tr("directory.history");
                case ASK -> tr("directory.ask");
            };
        };
    }

    @Override protected int topBarBackground() { return BRAND_TOPBAR_BG; }

    @Override protected int pageBackground() {
        if ((view == View.MEMBERS || hasSchedulingForm() || view == View.GROUPS || picker()) && ChatPage.modern()) return com.huhutalk.client.theme.ThemeManager.modern(0xFFF7F2F5);
        return view == View.MEMBERS || hasSchedulingForm() ? colors().pageBgList() : super.pageBackground();
    }

    @Override protected double scrollSpeed() {
        return view == View.MEMBERS || hasSchedulingForm() ? SettingsPage.SCROLL_SPEED : super.scrollSpeed();
    }

    @Override protected int topBarHeight() {
        return view == View.CHAT && ChatPage.modern() ? ChatPage.modernNavHeight() : super.topBarHeight();
    }

    @Override protected void renderTopBar(GuiGraphics g, int x, int y, int w) {
        if ((view == View.MEMBERS || hasSchedulingForm()) && ChatPage.modern()) {
            ChatPage.drawModernNav(g, font(), x, y, w, topBarHeight(), title(), "", 0, 0);
            return;
        }
        if (view == View.CHAT && ChatPage.modern()) {
            int count = demo == null ? group.members().size() : demo.definition().memberIds().size();
            int avatar = ChatPage.avatarSize();
            boolean portrait = demo == null && w >= avatar + PhoneText.px(142);
            ChatPage.drawModernNav(g, font(), x, y, w, topBarHeight(), title(), tr("member_count", count),
                    portrait ? avatar + PhoneText.px(7) : 0, demo == null ? rowHeight() : 0);
            if (portrait) {
                GroupAvatar.draw(g, group, x + PhoneText.px(27), y + (topBarHeight() - avatar) / 2, avatar);
            }
            return;
        }
        if (demo != null || view != View.CHAT) {
            super.renderTopBar(g, x, y, w);
            return;
        }
        int h = topBarHeight();
        int actionWidth = rowHeight();
        super.renderTopBar(g, x, y, w - actionWidth);
        g.fill(x + w - actionWidth, y, x + w, y + h, topBarBackground());
        PhoneText.drawCenteredIn(g, font(), "⚙", x + w - actionWidth, y, actionWidth, h,
                0xFFFFFFFF, PhoneText.scale(1.0f));
    }

    @Override protected void onBack() {
        if (!dismissOverlay() && !panelBack() && !interceptScheduleBack()) super.onBack();
    }

    @Override public boolean onBackPressed() {
        return dismissOverlay() || panelBack() || interceptScheduleBack();
    }

    public boolean dismissMentionPicker() {
        if (mentionStart < 0) return false;
        mentionStart = -1;
        dirty();
        return true;
    }

    private boolean dismissOverlay() {
        if (media != null && media.closeViewer()) return true;
        if (demo != null) return false;
        if (avatarSources || groupAvatarDrawer.active()) {
            if (avatarSources) avatarSources = false;
            else groupAvatarDrawer.back();
            dirty();
            return true;
        }
        if (mentionStart >= 0 || memberMenuMotion.open() || confirmation != null || editingName != null) {
            mentionStart = -1;
            memberMenuMotion.setOpen(false);
            confirmation = null;
            confirmTarget = null;
            editingName = null;
            dirty();
            return true;
        }
        if (groupDial != null) {
            groupDial = null;
            dirty();
            return true;
        }
        if (callOrigin != null) return false;
        if (view == View.MEMBERS && settingsView == SettingsView.ALL_MEMBERS && standaloneMembers) return false;
        if (view == View.MEMBERS && settingsView != SettingsView.OVERVIEW) {
            showSettings(settingsView == SettingsView.ALL_MEMBERS ? memberListBack : SettingsView.OVERVIEW);
            return true;
        }
        return false;
    }

    @Override protected boolean onTopBarClick(double x, double y, int button, int action) {
        if (groupDial != null || demo != null || view != View.CHAT || x < width() - rowHeight() || button != GLFW.GLFW_MOUSE_BUTTON_LEFT
                || action != GLFW.GLFW_PRESS || !idle()) return false;
        var settings = new GroupChatPage(View.MEMBERS, group);
        settings.chatPage = this;
        PhoneOverlay.pushPage(settings);
        return true;
    }

    private boolean canCommit() {
        if (!idle()) return false;
        return switch (view) {
            case CREATE -> !input.value().isBlank() && !selected.isEmpty();
            case CONTACT_CREATE, ADD_MAIDS, INVITE -> !selected.isEmpty();
            case NEARBY -> input.value().matches("[0-9]{4}");
            case CHAT -> !mediaSending && (!input.value().isBlank()
                    || GroupMediaClient.available() && extensions.hasGroupImage());
            default -> false;
        };
    }

    private int rowCount() {
        return switch (view) {
            case GROUPS -> visibleGroups().size() + (more ? 1 : 0);
            case CREATE, CONTACT_CREATE, ADD_MAIDS, INVITE -> visibleCandidates().size() + (more ? 1 : 0);
            case NEARBY -> 0;
            case MEMBERS -> group.members().size();
            case SCHEDULING -> (GroupOutingPage.available() ? 1 : 0) + historyRows() + autonomyRows() + textProfileRows() + schedulingParticipationRows().size() + legacySchedulingRows()
                    + HIGH_BUDGET_ROWS + cadenceRows() + SPONSOR_SOURCE_ROWS + idleQuotaRows() + waitPolicyRows().size() + 2;
            case CHAT -> messages.size();
        };
    }

    @Override protected int contentHeight() {
        if (hasSchedulingForm()) return schedulingFormLayout().totalHeight();
        if (demo != null || view == View.CHAT) {
            int h = contentViewHeight();
            int bottom = historyBottom(h);
            int rows = chatRowsHeight();
            // A long history only shows the older link at its earliest position.
            // Its height does not extend the scroll range at the latest position.
            int top = !statusHint().isEmpty() || hasOlderHint() && rows <= bottom ? rowHeight() : 0;
            return rows + top + h - bottom;
        }
        if (view == View.CONTACT_CREATE) return rowsTop() + rowCount() * rowHeight() + headerHeight() + pad();
        if (view == View.MEMBERS) return settingsHeight();
        int dropdownExtra = view == View.SCHEDULING
                ? scheduleMenus.stream().mapToInt(PhoneDropdown::expandedHeight).max().orElse(0) : 0;
        return rowsTop() + rowCount() * rowHeight() + dropdownExtra;
    }

    @Override protected void renderContent(GuiGraphics g, int x, int y, int w, int h, float tick) {
        if (hasSchedulingForm()) {
            SpaceSettingsLayout.render(g, font(), schedulingFormLayout(), x, y, colors());
            return;
        }
        if (demo != null) {
            refreshDemoRows();
            renderChat(g, x, y, w, h);
            return;
        }
        if (!current() || !available()) {
            label(g, tr("unavailable"), x + pad(), y + pad(), rowWidth(), rowHeight());
            return;
        }
        if (groupDial != null) {
            IncomingVideoCallScreen.renderGroupDialing(g, groupDial.group(), groupDial.voice(), x, y, w, h);
            if (groupDialFirstFrame == 0L) groupDialFirstFrame = System.nanoTime();
            return;
        }
        if (view == View.CHAT) {
            if (GroupMediaClient.available() && (media == null || !media.viewing())) {
                boolean atEnd = scrollOffset() >= maxScroll();
                int oldFirst = firstBubbleY(h);
                extensions.updateGroupExtensions();
                setScrollOffset(atEnd ? Integer.MAX_VALUE : scrollOffset() + firstBubbleY(h) - oldFirst);
            }
            renderChat(g, x, y, w, h);
            return;
        }
        if (view == View.MEMBERS) {
            renderSettings(g, x, y, w, h);
            return;
        }
        if (editing()) {
            input.setEnabled((pending == null || view == View.CONTACT_CREATE) && roomExpires == 0);
            input.bounds(pad(), pad(), rowWidth() - (groupSearch() ? headerHeight() + pad() : 0), input.preferredHeight(font()));
            input.render(g, x, y);
            if (groupSearch()) {
                int left = x + pad() + rowWidth() - headerHeight(), height = input.preferredHeight(font());
                PhoneShapes.fillRoundedRect(g, left, y + pad(), headerHeight(), height, pad(), 0xFFFFFFFF);
                PhoneText.drawCenteredIn(g, font(), tr("clear_search"), left, y + pad(), headerHeight(), height,
                        colors().textPrimary(), PhoneText.scale(0.75f));
            }
        }
        int controls = view == View.CONTACT_CREATE ? h - headerHeight() - pad() : pad() + inputHeight();
        renderControls(g, x + pad(), y + controls);
        String info = pending != null && view != View.CONTACT_CREATE ? tr("loading") : status;
        if (info.isEmpty() && groupSearch() && !input.value().isBlank() && visibleGroups().isEmpty()) info = tr("no_group_results");
        if (info.isEmpty() && view == View.GROUPS && groups.isEmpty() && !more) info = tr("empty");
        if (info.isEmpty() && picker() && visibleCandidates().isEmpty() && !more) info = tr("no_candidates");
        if (info.isEmpty() && view == View.NEARBY) info = tr("nearby_help");
        if (info.isEmpty() && view == View.CHAT && historyLoaded && messages.isEmpty()) info = tr("no_messages");
        if (info.isEmpty() && view == View.SCHEDULING && !canEditScheduling()) info = tr("scheduling_read_only");
        if (view == View.SCHEDULING && !hasScheduling()) info = tr("scheduling_channel_unavailable");
        int infoY = pad() + inputHeight() + (view == View.CONTACT_CREATE ? 0 : headerHeight());
        if (view == View.NEARBY) {
            float scale = PhoneText.scale(0.85f);
            var lines = font().split(Component.literal(info), Math.max(1, (int) ((rowWidth() - pad()) / scale)));
            for (var line : lines) {
                PhoneText.draw(g, font(), line, x + 2 * pad(), y + infoY, colors().textPrimary(), scale);
                infoY += PhoneText.height(font(), scale) + 2;
            }
            return;
        }
        label(g, info, x + pad(), y + infoY, rowWidth(), headerHeight());
        if (supportsCreateGreeting() && createGreetingY() + headerHeight() <= (view == View.CONTACT_CREATE ? controls : h)) {
            headerButton(g, tr(createGreeting ? "create_greeting_on" : "create_greeting_off"),
                    x + pad(), y + createGreetingY(), rowWidth(), pending == null);
        }
        int rowsBottom = view == View.CONTACT_CREATE ? controls : h;
        if (rowsBottom <= rowsTop()) return;
        g.enableScissor(x, y + rowsTop(), x + w, y + rowsBottom);
        try {
            renderRows(g, x + pad(), y, rowsBottom);
        } finally {
            g.disableScissor();
        }
    }

    private void renderControls(GuiGraphics g, int x, int y) {
        int half = rowWidth() / 2;
        switch (view) {
            case GROUPS -> {
                if (selectForScheduling || forwardPost != null) {
                    headerButton(g, tr("refresh"), x, y, rowWidth(), idle());
                } else {
                    headerButton(g, tr("create"), x, y, half, idle());
                    headerButton(g, tr("refresh"), x + half, y, rowWidth() - half, idle());
                }
            }
            case CREATE, ADD_MAIDS, INVITE -> headerButton(g, tr("confirm", selected.size()), x, y, rowWidth(), canCommit());
            case CONTACT_CREATE -> headerButton(g, tr("create_now", selected.size()), x, y, rowWidth(), canCommit());
            case NEARBY -> {
                if (roomExpires != 0) headerButton(g, tr("nearby_finish"), x, y, rowWidth(), canCommit());
                else {
                    headerButton(g, tr("nearby_open"), x, y, half, canCommit());
                    headerButton(g, tr("nearby_join"), x + half, y, rowWidth() - half, canCommit());
                }
            }
            case SCHEDULING -> {
                if (canEditScheduling()) {
                    headerButton(g, tr("refresh"), x, y, half, idle());
                    headerButton(g, tr("legacy_scheduling_save"), x + half, y, rowWidth() - half, canSaveScheduling());
                } else {
                    headerButton(g, tr("refresh"), x, y, rowWidth(), idle());
                }
            }
            case CHAT, MEMBERS -> { }
        }
    }

    private void renderRows(GuiGraphics g, int x, int y, int h) {
        int top = scrollY(rowsTop());
        if (view == View.SCHEDULING) scheduleSwitches.clear();
        switch (view) {
            case GROUPS -> {
                for (Group listed : visibleGroups()) {
                    if (top + rowHeight() > rowsTop() && top < h) {
                        if (ChatPage.modern()) drawGroupChoice(g, listed, x, y + top);
                        else label(g, listed.name(), x, y + top, rowWidth(), rowHeight());
                    }
                    top += rowHeight();
                }
            }
            case CREATE, CONTACT_CREATE, ADD_MAIDS, INVITE -> {
                for (Member member : visibleCandidates()) {
                    if (ChatPage.modern() || view == View.CONTACT_CREATE || view == View.INVITE) {
                        if (top + rowHeight() > rowsTop() && top < h) drawContact(g, member, x, y + top);
                        top += rowHeight();
                        continue;
                    }
                    String prefix = selected.contains(member.actor()) ? "☑ " : "☐ ";
                    label(g, prefix + memberLabel(member), x, y + top, rowWidth(), rowHeight());
                    top += rowHeight();
                }
            }
            case NEARBY -> { }
            case SCHEDULING -> {
                if (GroupOutingPage.available()) {
                    button(g, tr("outing_title"), x, y + top, rowWidth(), idle());
                    top += rowHeight();
                }
                if (supportsHistory()) {
                    renderHistory(g, x, y + top);
                    top += historyRows() * rowHeight();
                }
                if (supportsAutonomy()) {
                    renderAutonomy(g, x, y + top);
                    top += autonomyRows() * rowHeight();
                }
                if (supportsTextScheduling()) {
                    renderTextProfile(g, x, y + top);
                    top += textProfileRows() * rowHeight();
                }
                var oldMenus = List.copyOf(scheduleMenus);
                scheduleMenus.clear();
                for (var ordinary : schedulingParticipationRows()) {
                    drawScheduleRow(g, x, y, top, ordinary);
                    top += rowHeight();
                }
                if (legacySchedulingRows() > 0) {
                    boolean edit = canEditScheduling() && idle();
                    drawScheduleRow(g, x, y, top, new OrdinaryRow(tr("scheduling_opening_label"),
                            edit ? this::toggleLegacyOpening : null, draftScheduling.opening(), null));
                    top += rowHeight();
                    if (!supportsTextScheduling()) {
                        drawLegacyRounds(g, x, y, top, playerRoundsMenu, draftScheduling.playerRounds(),
                                "scheduling_player_rounds", edit);
                        top += rowHeight();
                    }
                    drawLegacyRounds(g, x, y, top, idleRoundsMenu, draftScheduling.autonomousRounds(),
                            "scheduling_autonomous_rounds", edit);
                    top += rowHeight();
                }
                int rh = rowHeight();
                label(g, tr("high_title"), x, y + top, rowWidth(), rh);
                label(g, !supportsHighBudget() ? tr("high_unavailable") : highStatus.isEmpty()
                        ? tr(highSnapshot == null ? "loading" : highSnapshot.disabled() ? "high_disabled"
                                : highSnapshot.effective() ? "high_effective" : highSnapshot.enabled() ? "high_limited" : "high_off") : highStatus,
                        x, y + top + rh, rowWidth(), rh);
                drawScheduleRow(g, x, y, top + 2 * rh, new OrdinaryRow(tr("high_switch_label"),
                        supportsHighBudget() && pendingHigh == null && highCanEdit ? () -> sendHighBudget(true) : null,
                        highSnapshot != null && highSnapshot.enabled(), null));
                label(g, tr(highBudgetEffective() ? "high_override" : "high_normal"),
                        x, y + top + 3 * rh, rowWidth(), rh);
                for (int row = 4; row < HIGH_BUDGET_ROWS; row++) {
                    var detail = HIGH_DETAIL_KEYS.get(row - 4);
                    label(g, highDetailText(detail),
                            x, y + top + row * rh, rowWidth(), rh);
                }
                top += HIGH_BUDGET_ROWS * rh;
                renderCadence(g, x, y + top, rh);
                top += cadenceRows() * rh;
                renderSponsorSource(g, x, y + top);
                top += SPONSOR_SOURCE_ROWS * rh;
                if (supportsIdleQuota()) renderIdleQuota(g, x, y + top);
                top += idleQuotaRows() * rh;
                for (var row : waitPolicyRows()) {
                    drawScheduleRow(g, x, y, top, row);
                    top += rh;
                }
                button(g, tr("media_outlets.title"), x, y + top, rowWidth(), idle());
                button(g, tr("ask_settings"), x, y + top + rh, rowWidth(), groupSettingsAvailable());
                for (var menu : oldMenus) {
                    if (!scheduleMenus.contains(menu)) menu.setExpanded(false).finishExpansion();
                }
                for (var menu : scheduleMenus) {
                    if (menu.expanded() || menu.animating()) menu.render(g, x - pad(), y);
                }
            }
            case CHAT, MEMBERS -> { }
        }
        if ((view == View.GROUPS || picker()) && more) button(g, tr("more"), x, y + top, rowWidth(), idle());
    }

    private void drawGroupChoice(GuiGraphics g, Group listed, int x, int y) {
        int h = rowHeight(), gap = PhoneText.px(3), size = h - PhoneText.px(9);
        ModernProfile.card(g, x, y, rowWidth(), h - gap);
        GroupAvatar.draw(g, listed, x + pad(), y + (h - gap - size) / 2, size);
        int left = x + size + 2 * pad(), available = Math.max(1, rowWidth() - size - 4 * pad() - PhoneText.px(10));
        int cy = y + (h - gap) / 2;
        long maids = listed.members().stream().filter(m -> m.actor().kind() == GroupChat.Kind.MAID).count();
        ModernInbox.line(g, listed.name(), left, cy - PhoneText.px(7), available, .95f, ModernInbox.ink());
        ModernInbox.line(g, tr("group_counts", listed.members().size(), maids), left, cy + PhoneText.px(7), available, .72f, ModernInbox.muted());
        ModernInbox.icon(g, 15, x + rowWidth() - pad() - PhoneText.px(5), cy, PhoneText.px(10), ModernInbox.muted(), "›");
    }

    private void drawContact(GuiGraphics g, Member member, int x, int y) {
        if (ChatPage.modern()) {
            int h = rowHeight(), box = PhoneText.px(14), by = y + (h - box) / 2;
            boolean checked = selected.contains(member.actor());
            PhoneShapes.fillRoundedRect(g, x, by, box, box, PhoneText.px(4), checked ? ModernInbox.rose() : 0xFFBCAEB7);
            if (!checked) PhoneShapes.fillRoundedRect(g, x + 1, by + 1, box - 2, box - 2, PhoneText.px(3), 0xFFFFFFFF);
            else if (!ModernInk.icon(g, 20, x + box / 2f, by + box / 2f, box, 0xFFFFFFFF)) {
                int step = Math.max(1, box / 7);
                for (int i = 0; i < box / 4; i++) g.fill(x + box / 4 + i, by + box / 2 + i, x + box / 4 + i + step, by + box / 2 + i + step, 0xFFFFFFFF);
                for (int i = 0; i < box / 2; i++) g.fill(x + box / 2 + i, by + 3 * box / 4 - i, x + box / 2 + i + step, by + 3 * box / 4 - i + step, 0xFFFFFFFF);
            }
            int size = h - PhoneText.px(8), ax = x + box + pad();
            GroupAvatar.drawRoundMember(g, member, ax, y + (h - size) / 2, size);
            int left = ax + size + pad();
            ModernInbox.line(g, memberLabel(member), left, y + h / 2, x + rowWidth() - left, .95f, ModernInbox.ink());
            return;
        }
        int size = Math.max(1, rowHeight() - 2);
        int ring = Math.max(4, (rowHeight() - 2 * pad()) * 2 / 3);
        int ringY = y + (rowHeight() - ring) / 2;
        boolean checked = selected.contains(member.actor());
        PhoneShapes.fillRoundedRect(g, x, ringY, ring, ring, ring / 2,
                checked ? BRAND_TOPBAR_BG : colors().textSecondary());
        if (!checked) PhoneShapes.fillRoundedRect(g, x + 1, ringY + 1, ring - 2, ring - 2, ring / 2, colors().cardBg());
        else PhoneText.drawCenteredIn(g, font(), "✓", x, ringY, ring, ring, 0xFFFFFFFF, PhoneText.scale(0.65f));
        int avatarX = x + ring + pad();
        GroupAvatar.drawRoundMember(g, member, avatarX, y + (rowHeight() - size) / 2, size);
        int textOffset = ring + 2 * pad() + size;
        label(g, memberLabel(member), x + textOffset, y, rowWidth() - textOffset, rowHeight());
    }

    private int sendWidth() {
        int standard = Math.max(40, width() / (ChatPage.modern() ? 5 : 4));
        if (!imageVisionChoice()) return standard;
        return Math.max(standard, Math.min(rowWidth() / 2,
                PhoneText.width(font(), tr("media.show_maids"), PhoneText.scale(0.85f)) + 2 * pad()));
    }
    private int toolsWidth() { return !GroupMediaClient.available() && GroupItemPage.available() ? rowHeight() : 0; }
    private int extensionHeight() { return GroupMediaClient.available() ? extensions.extensionHeight() : 0; }
    private int mentionButtonWidth() {
        if (!ChatPage.modern() || group == null || group.members().size() <= 1 || !supportsOptions()) return 0;
        int space = rowWidth() - sendWidth() - pad() - toolsWidth();
        int slot = Math.clamp(PhoneText.px(26), 18, 34);
        return space >= slot + Math.max(36, PhoneText.px(32)) ? slot : 0;
    }

    private int composerLeft() { return pad() + toolsWidth() + mentionButtonWidth(); }
    private int composerWidth() { return Math.max(1, width() - 2 * pad() - sendWidth() - composerLeft()); }

    private String wrappedDraft;
    private int wrappedDraftWidth;
    private float wrappedDraftScale;
    private List<String> draftLines;
    private int draftStart;

    private List<String> composerLines() {
        int width = composerWidth();
        float scale = PhoneText.scale(1.0f);
        if (!input.value().equals(wrappedDraft) || width != wrappedDraftWidth || scale != wrappedDraftScale) {
            wrappedDraft = input.value();
            wrappedDraftWidth = width;
            wrappedDraftScale = scale;
            draftLines = ChatPage.inputLines(font(), wrappedDraft, width);
        }
        return draftLines;
    }

    private boolean imageVisionChoice() {
        return extensions != null && extensions.hasGroupImage() && GroupMediaClient.visionAvailable()
                && group != null && group.members().stream().anyMatch(member -> member.actor().kind() == GroupChat.Kind.MAID);
    }

    private int composerHeight() {
        int height = ChatPage.composerHeight(composerLines());
        return imageVisionChoice() ? Math.max(height, rowHeight() * 2) : height;
    }

    private int composerStart(List<String> lines) {
        int cursorLine = ChatPage.cursorIndexToLineCol(lines, mentions.cursor())[0];
        int start = Math.clamp(draftStart, 0, Math.max(0, lines.size() - ChatPage.MAX_VISIBLE_INPUT_LINES));
        if (input.focused()) {
            if (cursorLine < start) start = cursorLine;
            if (cursorLine >= start + ChatPage.MAX_VISIBLE_INPUT_LINES) {
                start = cursorLine - ChatPage.MAX_VISIBLE_INPUT_LINES + 1;
            }
        }
        return start;
    }

    private int composerY(int h) { return h - pad() - composerHeight() - extensionHeight(); }
    private int quoteDockHeight() { return draftQuote == null ? 0 : ChatPage.quoteDockHeight(font()); }
    private int quoteY(int h) { return composerY(h) - quoteDockHeight(); }
    private int historyBottom(int h) { return demo == null ? quoteY(h) - goalControls.height() : h - pad(); }

    private List<MessageBubble> bubbles() {
        int width = Math.max(40, width());
        float scale = PhoneText.scale(1.0f);
        if (wraps == null || wrapWidth != width || wrapScale != scale || wrapModern != ChatPage.modern()) {
            wrapModern = ChatPage.modern();
            wrapWidth = width;
            wrapScale = scale;
            wraps = new ArrayList<>();
            if (demo != null) {
                for (Message message : demo.messages().subList(0, demoRows)) {
                    var metrics = GroupChatMedia.isImage(message) && message.text().isBlank()
                            ? new ChatPage.TextBubbleMetrics(List.of(), 0, 0, 0)
                            : ChatPage.measureTextBubble(font(), message.text(), width, false);
                    addBubble(message, metrics, 0, true);
                }
                return wraps;
            }
            for (Message message : messages.values()) {
                if (!playback.visible(message.sequence())) continue;
                if (message.type() == MessageType.ITEM && message.attachment() != null) {
                    var caption = message.text().isBlank()
                            ? new ChatPage.TextBubbleMetrics(List.of(), 0, 0, 0)
                            : ChatPage.measureTextBubble(font(), message.text(), width, false);
                    addBubble(message, caption, 0, true);
                    continue;
                }
                if (message.type() == MessageType.SPACE_POST) {
                    addBubble(message, new ChatPage.TextBubbleMetrics(List.of(), 0, 0, 0), 0, true);
                    continue;
                }
                var parts = playback.visibleParts(message.sequence(), displayMessage(message));
                for (int part = 0; part < parts.size(); part++) {
                    boolean quote = part == 0 && message.quote() != null;
                    var metrics = GroupChatMedia.isImage(message) && parts.get(part).isBlank() && !quote
                            ? new ChatPage.TextBubbleMetrics(List.of(), 0, 0, 0)
                            : ChatPage.measureTextBubble(font(), parts.get(part), width, quote);
                    addBubble(message, metrics, part,
                            playback.complete(message.sequence()) && part == parts.size() - 1);
                }
            }
        }
        return wraps;
    }

    private void addBubble(Message message, ChatPage.TextBubbleMetrics metrics, int part, boolean last) {
        boolean continuation = wrapModern && !wraps.isEmpty()
                && continuesText(wraps.getLast().message(), message);
        wraps.add(new MessageBubble(message, metrics, part, last, continuation));
    }

    // Only adjacent plain text shares an author header. Quoted messages and media stand alone.
    static boolean continuesText(Message previous, Message current) {
        if (previous.type() != MessageType.TEXT || current.type() != MessageType.TEXT
                || previous.quote() != null || current.quote() != null
                || !previous.sender().equals(current.sender())) return false;
        long elapsed = current.timestampMillis() - previous.timestampMillis();
        return elapsed >= 0 && elapsed <= 60_000L;
    }

    static String displayMessage(Message message) {
        if (message.type() == MessageType.CALL_RECORD) {
            return PhoneText.tr("gui.huhutalk.call.history.duration", message.text());
        }
        if (GroupChatMedia.isImage(message)) return message.text();
        if (message.type().media()) {
            String label = tr("media." + message.type().name().toLowerCase(Locale.ROOT));
            return message.text().isBlank() ? label : label + "\n" + message.text();
        }
        return message.sender().kind() == GroupChat.Kind.MAID && message.replyTurn() == null
                ? PhoneText.system(message.text()) : message.text();
    }

    private int authorHeight() { return PhoneText.height(font(), PhoneText.scale(0.78f)) + PhoneText.px(2); }
    private float senderScale() { return PhoneText.scale(ChatPage.modern() ? 0.86f : 0.78f); }

    private int headerHeight(MessageBubble row) {
        if (!ChatPage.modern() || row.message().type() == MessageType.CALL_RECORD) return authorHeight();
        return row.continuation() ? 0 : PhoneText.px(4) + PhoneText.height(font(), senderScale()) + PhoneText.px(4);
    }

    private int bubbleGap() { return ChatPage.modern() ? PhoneText.px(5) : 4; }

    // Keep one avatar reachable when its header has scrolled above the viewport.
    private int avatarTop(MessageBubble row, int top, int clipTop) {
        if (!ChatPage.modern()) return top + authorHeight();
        int start = row.continuation() ? top : top + PhoneText.px(4);
        if (start >= clipTop) return start;
        return Math.min(clipTop, top + bubbleRowHeight(row) - bubbleGap() - ChatPage.avatarSize());
    }

    private int bubbleRowHeight(MessageBubble bubble) {
        if (bubble.message().type() == MessageType.CALL_RECORD) return authorHeight() + PhoneText.px(8);
        return headerHeight(bubble) + Math.max(ChatPage.avatarSize(),
                bubble.message().type() == MessageType.SPACE_POST ? SpaceForwardBubble.height()
                        : fileRow(bubble) ? fileHeight(bubble)
                        : imageOffset(bubble) + GroupChatMedia.height(bubble.message())) + bubbleGap();
    }

    private int imageOffset(MessageBubble row) {
        int textHeight = row.metrics().bubbleHeight();
        return textHeight + (textHeight > 0 && GroupChatMedia.isImage(row.message()) ? PhoneText.px(3) : 0);
    }
    private int chatRowsHeight() {
        int height = 0;
        for (var bubble : bubbles()) height += bubbleRowHeight(bubble);
        if (noticeVisible()) height += AutonomyNotice.height(font(), width(), autonomyNotice, AutonomyClient.state());
        return height;
    }

    private boolean noticeVisible() {
        return demo == null && view == View.CHAT && autonomyNotice != null && mentionStart < 0
                && groupDial == null && (media == null || !media.viewing()) && AutonomyClient.state() != null;
    }

    private int noticeTop() {
        int top = firstBubbleY(contentViewHeight());
        for (var row : bubbles()) top += bubbleRowHeight(row);
        return top;
    }

    private String statusHint() {
        if (demo != null) return "";
        String info = mediaSending ? tr("media.sending") : pending != null ? tr("loading") : status;
        return info.isEmpty() && historyLoaded && messages.isEmpty() ? tr("no_messages") : info;
    }

    private boolean hasOlderHint() {
        return demo == null && more && historyLoaded && statusHint().isEmpty();
    }

    private boolean showOlderHint() {
        return hasOlderHint() && (scrollOffset() == 0 || chatRowsHeight() <= historyBottom(contentViewHeight()));
    }

    private int historyTop() {
        return statusHint().isEmpty() && !showOlderHint() ? 0 : rowHeight();
    }

    private boolean inHistory(double y) {
        return y >= historyTop() && y < historyBottom(contentViewHeight());
    }

    private int firstBubbleY(int h) {
        return scrollY(Math.max(historyTop(), historyBottom(h) - chatRowsHeight()));
    }

    private void renderChat(GuiGraphics g, int x, int y, int w, int h) {
        if (media != null) media.beginFrame();
        if (removed) return;
        if (media != null && media.viewing()) {
            media.drawViewer(g, font(), x, y, w, h, rowHeight());
            return;
        }
        int historyBottom = historyBottom(h);
        g.fill(x, y, x + w, y + h, ChatPage.chatBackground());
        if (centerFocus) {
            int historyTop = historyTop();
            int top = Math.max(historyTop, historyBottom - chatRowsHeight());
            for (var bubble : bubbles()) {
                if (bubble.message().sequence() == focusedSequence) {
                    setScrollOffset(top - historyTop - Math.max(0,
                            (historyBottom - historyTop - bubbleRowHeight(bubble)) / 2));
                    break;
                }
                top += bubbleRowHeight(bubble);
            }
            centerFocus = false;
        }
        int historyTop = historyTop();
        int top = firstBubbleY(h);
        var rows = bubbles();
        pop.observe(rows.size(), rows.isEmpty() ? null : rows.getLast(),
                historyLoaded && !windowNewer && scrollOffset() >= maxScroll() && PhoneOverlay.getCurrentPage() == this);
        if (historyBottom > historyTop) {
            g.enableScissor(x, y + historyTop, x + w, y + historyBottom);
            try {
                for (var bubble : bubbles()) {
                    int height = bubbleRowHeight(bubble);
                    if (top + height > historyTop && top < historyBottom) {
                        drawBubble(g, bubble, x, y + top, w, y + historyTop, y + historyBottom);
                        if (demo == null && historyLoaded && bubble.last() && top + headerHeight(bubble) >= historyTop
                                && top + headerHeight(bubble) < historyBottom && PhoneOverlay.isPhoneEntered()
                                && PhoneOverlay.getCurrentPage() == this && mentionStart < 0) {
                            renderedThrough = Math.max(renderedThrough, bubble.message().sequence());
                        }
                    }
                    top += height;
                    if (top >= historyBottom) break;
                }
                if (noticeVisible() && top < historyBottom && top + AutonomyNotice.height(font(), w, autonomyNotice, AutonomyClient.state()) > historyTop) {
                    AutonomyNotice.draw(g, font(), x, y + top, w, autonomyNotice, AutonomyClient.state());
                    autonomyShown = true;
                }
            } finally {
                g.disableScissor();
            }
        }
        if (demo != null) return;
        int composer = composerY(h);
        String info = showOlderHint() ? tr("older") : statusHint();
        if (historyTop > 0) {
            if (ChatPage.modern()) ModernProfile.center(g, info, x + pad(), y + historyTop / 2,
                    rowWidth(), .85f, ModernInbox.muted());
            else PhoneText.drawCenteredIn(g, font(), info, x + pad(), y, rowWidth(), historyTop,
                    0xFF6D5963, PhoneText.scale(0.85f));
        }

        var lines = composerLines();
        draftStart = composerStart(lines);
        String placeholder = group.members().stream().anyMatch(member -> member.actor().kind() == GroupChat.Kind.MAID)
                ? tr("picnic.placeholder") : tr("text_or_resolve");
        int tools = toolsWidth();
        if (ChatPage.modern()) {
            if (composerWidth() < PhoneText.px(106)) placeholder = tr("compose_short");
            int edge = y + composer - pad();
            g.fill(x, edge, x + w, y + h, ModernInbox.paper());
            g.fill(x, edge, x + w, edge + 1, com.huhutalk.client.theme.ThemeManager.modern(0xFFE8DDE3));
        }
        goalControls.render(g, font(), x, y + historyBottom, w);
        if (draftQuote != null) ChatPage.drawQuoteDock(g, font(), x, y + quoteY(h), w, draftQuote);
        if (tools > 0) {
            PhoneText.drawCenteredIn(g, font(), "+", x + pad(), y + composer, tools, composerHeight(),
                    0xFF503C51, PhoneText.scale(1.1f));
        }
        int mention = mentionButtonWidth();
        if (mention > 0) {
            int side = Math.min(mention - 3, composerHeight());
            int left = x + pad() + tools;
            int cy = y + composer + composerHeight() / 2;
            boolean selected = mentionStart >= 0;
            PhoneShapes.fillRoundedRect(g, left, cy - side / 2, side, side, side / 2,
                    selected ? ModernInbox.rose() : com.huhutalk.client.theme.ThemeManager.modern(0xFFF9E4EC));
            ModernProfile.center(g, "@", left, cy, side, 1.15f, selected ? -1 : ModernInbox.rose());
        }
        ChatPage.drawComposer(g, font(), x + composerLeft(), y + composer, composerWidth(), composerHeight(), input.value(),
                placeholder, lines, draftStart, input.focused(), mentions.cursor());
        int sendHeight = ChatPage.modern() ? Math.min(composerHeight(), ChatPage.composerHeight(List.of("")))
                : Math.min(composerHeight(), authorHeight() + 2 * pad());
        if (imageVisionChoice()) {
            int left = x + w - pad() - sendWidth();
            int half = composerHeight() / 2;
            button(g, tr("media.send_image"), left, y + composer, sendWidth(), canCommit());
            button(g, tr("media.show_maids"), left, y + composer + half, sendWidth(), canCommit());
        } else {
            ChatPage.drawSendButton(g, font(), x + w - pad() - sendWidth(), y + composer + (composerHeight() - sendHeight) / 2,
                    sendWidth(), sendHeight, canCommit(), ChatPage.chatTextFill(true));
        }
        if (GroupMediaClient.available()) extensions.renderGroupExtensions(g, font(), x, y + h, w);
        if (mentionStart >= 0) renderMentionPicker(g, x, y, composer);
    }

    private void drawBubble(GuiGraphics g, MessageBubble row, int x, int y, int w, int clipTop, int clipBottom) {
        var message = row.message();
        if (message.type() == MessageType.CALL_RECORD) {
            PhoneText.drawCenteredIn(g, font(), displayMessage(message), x + pad(), y, w - 2 * pad(),
                    bubbleRowHeight(row), colors().textSecondary(), PhoneText.scale(0.8f));
            return;
        }
        var bubble = row.metrics();
        boolean own = demo == null ? message.sender().equals(self()) : message.sender().id().equals(demo.self());
        var file = fileRow(row) ? fileMetrics(row, x, w, own) : null;
        int bodyWidth = file == null ? bubble.bubbleWidth() : file.width();
        int bodyHeight = file == null ? bubble.bubbleHeight() : fileHeight(row);
        int bodyY = y + headerHeight(row);
        var post = message.type() == MessageType.SPACE_POST
                ? SpaceForwardBubble.bounds(x, bodyY + SpaceForwardBubble.height(), w, own) : null;
        if (post != null) {
            bodyWidth = post.width();
            bodyHeight = post.height();
        }
        int left = ChatPage.textBubbleLeft(x, w, bodyWidth, own);
        Member author = demo == null ? messageAuthor(message) : null;
        var subject = demo == null ? null : demoOwner.source.subject(message.sender().id());
        boolean modern = ChatPage.modern();
        if (!row.continuation()) {
            String name = demo != null ? demoOwner.name(subject) : author == null ? tr("unknown") : memberLabel(author);
            float scale = senderScale();
            int edge = own ? left + bodyWidth : left;
            int nameWidth = Math.max(1, modern ? (own ? edge - x : x + w - edge) - ChatPage.messageInset() : w / 2);
            name = PhoneText.truncate(font(), name, nameWidth, scale);
            int inset = modern ? PhoneText.px(2) : 0;
            int nameLeft = own ? edge - inset - Math.round(font().width(name) * scale) : edge + inset;
            int ink = !modern ? 0xFF6D5963 : own ? (com.huhutalk.client.settings.HuhuTalkClientSettings.getModernPaletteId().equals("pearl_pink") ? 0xFF9D4165 : com.huhutalk.client.theme.ThemeManager.getActive().accent()) : 0xFF745467;
            ModernInk.draw(g, font(), name, nameLeft, y + (modern ? PhoneText.px(4) : 0), ink, scale);
        }
        if (message.sequence() == focusedSequence && bodyHeight > 0) {
            PhoneShapes.fillRoundedRect(g, left - 2, bodyY - 2, bodyWidth + 4,
                    bodyHeight + 4, 4, ChatPage.FOCUS_COLOR);
        }
        if (post != null) {
            forwardBubbles.draw(g, font(), post, message.attachment(), own,
                    post.top() < clipBottom && post.top() + post.height() > clipTop && sameSession() && !removed);
        } else if (file != null) {
            var result = itemResult(message);
            ChatItemBubble.draw(g, font(), file, bodyY, own, ChatPage.textBubbleColor(own),
                    result != null && result.state() == GroupItemPayloads.State.CLAIMED
                            ? 0xFF7FE08A : 0xFFFFE08A,
                    i -> fileStack(result.previews().get(i)));
            if (bubble.bubbleHeight() > 0) {
                int captionY = bodyY + ChatItemBubble.height();
                ChatPage.drawTextBubbleBackground(g, left, captionY, bubble, ChatPage.chatTextFill(own));
                ChatPage.drawTextBubbleLines(g, font(), left, captionY + ChatPage.textPadY(), bubble, ChatPage.bubbleInk(own));
            }
        } else if (bubble.bubbleHeight() > 0) {
            boolean animated = pop.begin(g, row, own, left, bodyY, bubble.bubbleWidth(), bubble.bubbleHeight());
            try {
                ChatPage.drawTextBubbleBackground(g, left, bodyY, bubble, ChatPage.chatTextFill(own));
                int textY = bodyY + ChatPage.textPadY();
                if (row.part() == 0 && message.quote() != null) {
                    textY = ChatPage.drawConversationQuote(g, font(), message.quote(), left, bubble.bubbleWidth(), textY, own);
                }
                ChatPage.drawTextBubbleLines(g, font(), left, textY, bubble, ChatPage.bubbleInk(own));
            } finally {
                if (animated) g.pose().popPose();
            }
        }
        int avatarX = ChatPage.textAvatarLeft(x, w, own);
        media.draw(g, font(), message, x, bodyY + imageOffset(row), w, own, clipTop, clipBottom);
        if (row.continuation() && y > clipTop) return;
        int avatarY = avatarTop(row, y, clipTop);
        int size = ChatPage.avatarSize();
        if (author != null) avatarX += avatarShake(new MemberTarget(author, message.sequence(), row.part()));
        if (modern) {
            PhoneShapes.fillRoundedRect(g, avatarX - 1, avatarY - 1, size + 2, size + 2, size / 2 + 1, 0xFFFFFFFF);
            if (author != null) {
                g.flush();
                GroupAvatar.drawRoundMember(g, author, avatarX, avatarY, size);
            } else if (subject != null && subject.kind() == SpaceSubject.Kind.PLAYER) {
                int leftX = avatarX;
                ModernInbox.round(g, leftX, avatarY, size, () -> demoOwner.avatar(g, subject, leftX, avatarY, size, 0xFFB0BEC5));
            } else {
                ModernInbox.initial(g, avatarX, avatarY, size, subject == null ? "?" : demoOwner.name(subject));
            }
        } else if (demo != null) {
            demoOwner.avatar(g, subject, avatarX, avatarY, size, 0xFFB0BEC5);
        } else if (author != null) {
            GroupAvatar.drawMember(g, author, avatarX, avatarY, ChatPage.AVATAR);
        } else g.fill(avatarX, avatarY, avatarX + size, avatarY + size, 0xFFB0BEC5);
    }

    private Member messageAuthor(Message message) {
        Member author = group.member(message.sender());
        return author == null ? former.get(message.sender()) : author;
    }

    private boolean clickChat(double x, double y) {
        if (media.viewing()) {
            if (y >= contentViewHeight() - rowHeight()) media.closeViewer();
            return true;
        }
        int composer = composerY(contentViewHeight());
        if (noticeVisible() && autonomyShown && inHistory(y)) {
            int top = noticeTop(), height = AutonomyNotice.height(font(), width(), autonomyNotice, AutonomyClient.state());
            if (y >= top && y < top + height) {
                int hit = AutonomyNotice.hit(font(), width(), top, x, y, autonomyNotice, AutonomyClient.state());
                if (hit == 0 || hit > 0 && AutonomyNotice.allowed(AutonomyClient.state(), autonomyNotice, hit)) {
                    var shown = autonomyNotice;
                    AutonomyClient.dismissNotice(shown);
                    autonomyNotice = null; autonomyShown = false; dirty();
                    if (hit > 0) {
                        boolean world = AutonomyNotice.world(shown);
                        var action = world ? (hit == 1 ? com.huhutalk.core.social.AutonomyService.Action.RESET_WORLD : com.huhutalk.core.social.AutonomyService.Action.UNLIMIT_WORLD)
                                : (hit == 1 ? com.huhutalk.core.social.AutonomyService.Action.RESET_MINE : com.huhutalk.core.social.AutonomyService.Action.UNLIMIT_MINE);
                        AutonomyPage.openConfirm(group.id(), action);
                    }
                }
                return true;
            }
        }
        if (mentionStart >= 0) {
            clickMentionPicker(x, y, composer);
            return true;
        }
        if (goalControls.click(x, y - historyBottom(contentViewHeight()), width())) return true;
        if (draftQuote != null && y >= quoteY(contentViewHeight()) && y < composer) {
            if (x >= width() - quoteDockHeight() && idle()) setDraftQuote(null);
            return true;
        }
        if (GroupMediaClient.available() && y >= contentViewHeight() - extensionHeight()) {
            if (!mediaSending) extensions.clickGroupExtensions(x, y - contentViewHeight());
            dirty();
            return true;
        }
        if (y >= composer && y < contentViewHeight() - pad() - extensionHeight()) {
            if (isSendHit(x, y)) {
                if (!imageVisionChoice()) sendMessage();
                else {
                    int localY = (int) (y - composer);
                    int lower = composerHeight() / 2;
                    if (localY < rowHeight()) sendMessage();
                    else if (localY >= lower && localY < lower + rowHeight()) sendMessage(true);
                }
            }
            else if (toolsWidth() > 0 && x >= pad() && x < pad() + toolsWidth() && idle()) openItemPicker();
            else if (isMentionButtonHit(x, y)) {
                openMentionPicker(mentions.cursor(), true);
            }
            else if (isComposerHit(x, y)) editMessage(composerCursorAt(x, y));
            return true;
        }
        if (y >= 0 && y < historyTop() && showOlderHint() && idle()) {
            if (jumpWindow) loadTimeline(Direction.OLDER);
            else loadHistory();
        } else if (inHistory(y) && idle()) {
            int top = firstBubbleY(contentViewHeight());
            for (var row : bubbles()) {
                var message = row.message();
                var bubble = row.metrics();
                int left = ChatPage.textBubbleLeft(0, width(), bubble.bubbleWidth(), message.sender().equals(self()));
                int bodyY = top + headerHeight(row);
                boolean body = y >= bodyY && y < bodyY + bubble.bubbleHeight()
                        && x >= left && x < left + bubble.bubbleWidth();
                if (message.type() == MessageType.SPACE_POST && !removed
                        && forwardBubbles.openPost(SpaceForwardBubble.bounds(0, bodyY + SpaceForwardBubble.height(),
                                width(), message.sender().equals(self())), message.attachment(), x, y)) break;
                if (fileRow(row) && GroupItemPage.available()) {
                    var file = fileMetrics(row, 0, width(), message.sender().equals(self()));
                    if (y >= bodyY && y < bodyY + fileHeight(row)
                            && x >= file.left() && x < file.left() + file.width()) {
                        PhoneOverlay.pushPage(GroupItemPage.inspect(group, message.attachment()));
                        break;
                    }
                }
                if (GroupMediaClient.available() && (body && message.type() == MessageType.VOICE
                        || media.hitImage(message, x, y - bodyY - imageOffset(row), width(), message.sender().equals(self())))) {
                    media.open(message);
                    break;
                }
                top += bubbleRowHeight(row);
                if (top > y) break;
            }
        }
        return true;
    }

    private void openItemPicker() {
        String caption = input.value();
        PhoneOverlay.pushPage(GroupItemPage.send(extensions, group, caption, () -> {
            if (!caption.equals(input.value())) return;
            mentions.clear();
            draftStart = 0;
            input.value("");
        }));
    }

    boolean canSendGroupMedia() {
        return !removed && idle() && !mediaSending && GroupMediaClient.available()
                && PhoneOverlay.getCurrentPage() == this;
    }

    void sendGroupMedia(MessageType type, String caption, byte[] bytes) {
        sendGroupMedia(type, caption, bytes, false);
    }

    private void sendGroupMedia(MessageType type, String caption, byte[] bytes, boolean vision) {
        if (!canSendGroupMedia()) return;
        flushPlayback();
        status = "";
        mediaSending = true;
        GroupMediaClient.send(group.id(), type, caption, bytes, vision).whenComplete((ignored, failure) -> {
            mediaSending = false;
            if (!sameSession()) return;
            if (failure != null) status = tr("media.failed");
            else if (type == MessageType.IMAGE) {
                extensions.clearGroupImage();
                if (!input.focused() && caption.equals(input.value())) {
                    mentions.clear();
                    draftStart = 0;
                    input.value("");
                }
            }
            dirty();
        });
        dirty();
    }

    boolean canShowMedia(Message message) {
        return PhoneOverlay.getCurrentPage() == this && sameSession() && !removed
                && message.equals(messages.get(message.sequence()));
    }

    void groupMediaFailed() {
        status = tr("media.failed");
        dirty();
    }

    int[] groupExtraTools() {
        var tools = new ArrayList<Integer>();
        if (GroupItemPage.available()) tools.add(ChatPage.EXTRA_TOOL_FILE_TRANSFER);
        if (!groupToolTargets(ChatPage.EXTRA_TOOL_VOICE_PREVIEW).isEmpty()) tools.add(ChatPage.EXTRA_TOOL_VOICE_PREVIEW);
        if (GroupVideoClient.voiceAvailable()) tools.add(ChatPage.EXTRA_TOOL_AUDIO_CALL);
        if (GroupVideoClient.available()) tools.add(ChatPage.EXTRA_TOOL_VIDEO_CALL);
        return tools.stream().mapToInt(Integer::intValue).toArray();
    }

    private List<Member> groupToolTargets(int tool) {
        var local = self();
        if (local == null) return List.of();
        return group.members().stream().filter(member -> {
            if (member.actor().equals(local)) return false;
            if (member.actor().kind() == GroupChat.Kind.MAID) {
                return MaidModPresence.isLoaded() && local.id().equals(member.owner());
            }
            return tool != ChatPage.EXTRA_TOOL_VOICE_PREVIEW && PlayerCallClient.available();
        }).toList();
    }

    void openGroupTool(int tool) {
        if (removed || !idle()) return;
        if (tool == ChatPage.EXTRA_TOOL_FILE_TRANSFER) {
            openItemPicker();
        } else if (tool == ChatPage.EXTRA_TOOL_VIDEO_CALL || tool == ChatPage.EXTRA_TOOL_AUDIO_CALL) {
            var state = GroupVideoClient.state(group.id());
            boolean existing = state != null && (state.status() == com.huhutalk.network.GroupVideoPayloads.Status.JOINED
                    || state.status() == com.huhutalk.network.GroupVideoPayloads.Status.INVITED);
            boolean voice = tool == ChatPage.EXTRA_TOOL_AUDIO_CALL;
            if (existing && GroupVideoClient.isVoice(state) != voice) return;
            if (voice && !GroupVideoClient.voiceAvailable()) return;
            if (!existing && GroupVideoClient.selectionAvailable()) {
                var picker = new GroupChatPage(View.MEMBERS, group);
                picker.callOrigin = this;
                picker.callVoice = voice;
                picker.showAllMembers();
                PhoneOverlay.pushPage(picker);
                return;
            }
            PhoneOverlay.pushPage(VideoCallPage.forGroup(group.id(), group.name(), voice));
            if (!existing) GroupVideoClient.open(group.id(), voice);
        } else {
            var targets = groupToolTargets(tool);
            if (!targets.isEmpty()) PhoneOverlay.pushPage(new GroupToolTargets(tool, targets));
        }
    }

    private final class GroupToolTargets extends PhonePage {
        private final int tool;
        private final List<Member> targets;

        GroupToolTargets(int tool, List<Member> targets) {
            this.tool = tool;
            this.targets = targets;
        }

        @Override protected String title() { return tr("media.choose_member"); }
        private int memberHeight() { return topBarLineHeight() + PhoneText.px(10); }
        @Override protected int contentHeight() { return targets.size() * memberHeight(); }

        @Override protected void renderContent(GuiGraphics g, int x, int y, int w, int h, float tick) {
            for (int i = 0; i < targets.size(); i++) {
                int top = scrollY(i * memberHeight());
                float scale = PhoneText.scale(0.9f);
                String name = PhoneText.truncate(font(), memberLabel(targets.get(i)), w - PhoneText.px(10), scale);
                PhoneText.drawCenteredIn(g, font(), name, x, y + top, w, memberHeight(), colors().textPrimary(), scale);
            }
        }

        @Override protected boolean onContentClick(double x, double y, int button, int action) {
            if (button != GLFW.GLFW_MOUSE_BUTTON_LEFT || action != GLFW.GLFW_PRESS || !sameSession()) return false;
            int row = logicalY(y) / memberHeight();
            if (row < 0 || row >= targets.size()) return false;
            var member = targets.get(row);
            var latest = GroupInboxClient.row(group.id());
            if (latest != null && latest.group().member(member.actor()) == null) return false;
            ChatPage peer = member.actor().kind() == GroupChat.Kind.PLAYER
                    ? new ChatPage(member.actor().id(), member.name())
                    : new ChatPage(member.actor().id().toString(), member.name());
            PhoneOverlay.pushPage(peer);
            peer.useGroupMemberTool(tool);
            return true;
        }
    }

    private boolean isSendHit(double x, double y) {
        int right = width() - pad();
        return x >= right - sendWidth() && x < right && isComposerY(y);
    }

    private boolean isMentionButtonHit(double x, double y) {
        return idle() && x >= pad() + toolsWidth() && x < composerLeft() && isComposerY(y);
    }

    private void openMentionPicker(int cursor, boolean fromButton) {
        mentionFromButton = fromButton;
        mentionStart = cursor;
        mentionOffset = 0;
        dirty();
    }

    private boolean isComposerHit(double x, double y) {
        return x >= composerLeft() && x < composerLeft() + composerWidth() && isComposerY(y);
    }

    private boolean isComposerY(double y) {
        int top = composerY(contentViewHeight());
        return y >= top && y < top + composerHeight();
    }

    private int composerCursorAt(double x, double y) {
        return ChatPage.composerCursorAt(font(), composerLines(), draftStart,
                x - composerLeft(), y - composerY(contentViewHeight()));
    }

    private void editMessage(int cursorAtClick) {
        mentions.cursor(mentions.snap(cursorAtClick, cursorAtClick));
        var editor = new PhoneTextEditable() {
            @Override public String value() { return input.value(); }
            @Override public int maxLengthValue() { return input.maxLengthValue(); }
            @Override public boolean focused() { return input.focused(); }
            @Override public void beginEdit() {
                input.beginEdit();
                mentions.beginEdit();
            }
            @Override public void updateEditingText(String text, int cursor) {
                boolean atEnd = scrollOffset() == maxScroll();
                input.updateEditingText(text, cursor);
                mentions.cursor(cursor);
                setScrollOffset(atEnd ? Integer.MAX_VALUE : scrollOffset());
                dirty();
            }
            @Override public void endEdit(boolean commit) {
                if (!input.focused()) return;
                input.endEdit(commit);
                mentions.endEdit(input.value(), commit);
            }
        };
        Minecraft.getInstance().setScreen(new PhoneTextCaptureScreen(editor) {
            @Override protected GroupMentionEditBox createEditBox() {
                return new GroupMentionEditBox(font, mentions, mentionClipboard);
            }

            @Override protected int initialCursor() {
                return mentions.cursor();
            }

            @Override protected void onConfirmed() {
                sendMessage();
            }

            @Override public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
                if (keyCode == GLFW.GLFW_KEY_ESCAPE) {
                    // Close the composer after saving the current text and mention ranges.
                    onClose();
                    return true;
                }
                return super.keyPressed(keyCode, scanCode, modifiers);
            }

            @Override public boolean mouseClicked(double mouseX, double mouseY, int button) {
                if (button == GLFW.GLFW_MOUSE_BUTTON_LEFT) {
                    double x = mouseX - PhoneOverlay.getPhoneX();
                    double y = mouseY - PhoneOverlay.getPhoneY() - PhoneOverlay.getStatusBarHeight() - contentTop();
                    if (isSendHit(x, y)) {
                        confirmEditing();
                        return true;
                    }
                    if (isMentionButtonHit(x, y)) {
                        onClose();
                        openMentionPicker(mentions.cursor(), true);
                        return true;
                    }
                    if (isComposerHit(x, y)) {
                        int position = composerCursorAt(x, y);
                        moveCursor(mentions.snap(position, position));
                        return true;
                    }
                }
                return super.mouseClicked(mouseX, mouseY, button);
            }

            @Override public boolean charTyped(char codePoint, int modifiers) {
                String before = input.value();
                boolean handled = super.charTyped(codePoint, modifiers);
                if (handled && supportsOptions() && (codePoint == '@' || codePoint == '＠')
                        && !before.equals(input.value()) && mentions.cursor() > 0
                        && input.value().charAt(mentions.cursor() - 1) == codePoint && !mentionChoices().isEmpty()) {
                    openMentionPicker(mentions.cursor() - 1, false);
                    onClose();
                }
                return handled;
            }
        });
    }

    private List<Member> mentionChoices() {
        return group.members().stream().filter(member -> !member.actor().equals(self())).toList();
    }

    private int mentionRowHeight() {
        return ChatPage.modern() ? Math.max(rowHeight(), ChatPage.avatarSize() + PhoneText.px(9)) : rowHeight();
    }

    private int mentionHeader(int composer) {
        return composer >= mentionRowHeight() + rowHeight() * 2 + pad() ? rowHeight() : 0;
    }

    private int mentionRows(int composer) {
        if (!ChatPage.modern()) return Math.clamp(composer / rowHeight() - 2, 1, 5);
        return Math.clamp((composer - rowHeight() - mentionHeader(composer) - pad()) / mentionRowHeight(), 1, 5);
    }

    private int mentionPickerTop(int composer, int count) {
        return composer - rowHeight() - Math.min(mentionRows(composer), count) * mentionRowHeight();
    }

    private void renderMentionPicker(GuiGraphics g, int x, int y, int composer) {
        var choices = mentionChoices();
        int rows = Math.min(mentionRows(composer), choices.size());
        mentionOffset = Math.clamp(mentionOffset, 0, choices.size() - rows);
        int top = mentionPickerTop(composer, choices.size());
        int left = x + pad();
        if (ChatPage.modern()) {
            drawMentionSheet(g, left, y, composer, top, choices, rows);
            return;
        }
        g.fill(left, y + top, left + rowWidth(), y + composer, colors().cardBg());
        for (int row = 0; row < rows; row++) {
            drawMemberRow(g, choices.get(mentionOffset + row), left, y + top + row * rowHeight());
        }
        int controls = y + top + rows * rowHeight();
        int third = rowWidth() / 3;
        button(g, "↑", left, controls, third, mentionOffset > 0);
        button(g, tr("cancel"), left + third, controls, third, true);
        button(g, "↓", left + third * 2, controls, rowWidth() - third * 2, mentionOffset + rows < choices.size());
    }

    private void drawMentionSheet(GuiGraphics g, int left, int y, int composer, int top, List<Member> choices, int rows) {
        int w = rowWidth();
        int header = mentionHeader(composer);
        int h = mentionRowHeight();
        int inset = pad();
        int start = y + top - header;
        int height = composer - top + header;
        int radius = Math.min(PhoneText.px(10), height / 3);
        PhoneShapes.fillRoundedRect(g, left - 1, start - 1, w + 2, height + 1, radius + 1, 0xFFE5D9E0);
        PhoneShapes.fillRoundedRect(g, left, start, w, height - 1, radius, ModernInbox.paper());
        if (header > 0) {
            String label = "@  " + tr("media.choose_member");
            String count = Integer.toString(choices.size());
            int badge = Math.max(header, PhoneText.width(font(), count, PhoneText.scale(.78f)) + inset * 2);
            int cy = start + header / 2;
            ModernInbox.line(g, label, left + 2 * inset, cy, w - badge - 4 * inset, .9f, ModernInbox.rose());
            ModernProfile.center(g, count, left + w - inset - badge, cy, badge, .8f, ModernInbox.muted());
        }
        for (int i = 0; i < rows; i++) {
            Member member = choices.get(mentionOffset + i);
            int rowY = y + top + i * h;
            int cy = rowY + h / 2;
            int size = ChatPage.avatarSize();
            int avatarX = left + inset;
            int nameX = avatarX + size + inset;
            int icon = Math.min(size, PhoneText.px(16));
            int right = left + w - inset;
            if (i != 0) g.fill(nameX, rowY, right, rowY + 1, 0xFFF0E8ED);
            g.flush();
            GroupAvatar.drawRoundMember(g, member, avatarX, cy - size / 2, size);
            ModernInbox.line(g, memberLabel(member), nameX, cy, right - nameX - icon - inset, .92f, ModernInbox.ink());
            PhoneShapes.fillRoundedRect(g, right - icon, cy - icon / 2, icon, icon, icon / 2, com.huhutalk.client.theme.ThemeManager.modern(0xFFF9E4EC));
            ModernProfile.center(g, "@", right - icon, cy, icon, .85f, ModernInbox.rose());
        }
        int controls = y + composer - rowHeight();
        int third = w / 3;
        mentionAction(g, left, controls, third, "↑", mentionOffset > 0);
        mentionAction(g, left + third, controls, third, tr("cancel"), true);
        mentionAction(g, left + 2 * third, controls, w - 2 * third, "↓", mentionOffset + rows < choices.size());
    }

    private void mentionAction(GuiGraphics g, int x, int y, int w, String text, boolean enabled) {
        int h = rowHeight();
        int inset = Math.max(1, PhoneText.px(2));
        PhoneShapes.fillRoundedRect(g, x + inset, y + inset, w - inset * 2, h - inset * 2,
                Math.min(PhoneText.px(6), h / 3), enabled ? com.huhutalk.client.theme.ThemeManager.modern(0xFFF9E4EC) : 0xFFF3EFF1);
        float scale = Math.min(.85f, (w - inset * 3f) / Math.max(1, PhoneText.width(font(), text, PhoneText.scale(1f))));
        ModernProfile.center(g, text, x, y + h / 2, w, scale, enabled ? ModernInbox.rose() : 0xFFAA9CA6);
    }

    private void clickMentionPicker(double x, double y, int composer) {
        var choices = mentionChoices();
        int rows = Math.min(mentionRows(composer), choices.size());
        mentionOffset = Math.clamp(mentionOffset, 0, choices.size() - rows);
        int top = mentionPickerTop(composer, choices.size());
        if (y < top || y >= composer || (ChatPage.modern() && (x < pad() || x >= pad() + rowWidth()))) {
            mentionStart = -1;
        } else {
            int row = ((int) y - top) / mentionRowHeight();
            if (row < rows) {
                insertMention(choices.get(mentionOffset + row), mentionStart, mentionFromButton ? mentionStart : mentionStart + 1);
                mentionStart = -1;
            } else if (x - pad() < rowWidth() / 3) {
                mentionOffset = Math.max(0, mentionOffset - 1);
            } else if (x - pad() >= 2 * (rowWidth() / 3)) {
                mentionOffset = Math.min(choices.size() - rows, mentionOffset + 1);
            } else {
                mentionStart = -1;
            }
        }
        dirty();
    }

    private void insertMention(Member member, int start, int end) {
        boolean atEnd = scrollOffset() == maxScroll();
        input.value(mentions.insert(member, start, end));
        draftStart = Math.max(0, ChatPage.cursorIndexToLineCol(composerLines(), mentions.cursor())[0]
                - ChatPage.MAX_VISIBLE_INPUT_LINES + 1);
        if (atEnd) setScrollOffset(Integer.MAX_VALUE);
        dirty();
    }

    private static Actor self() {
        var player = Minecraft.getInstance().player;
        return player == null ? null : Actor.player(player.getUUID());
    }

    private record SettingRow(String symbol, String label, String value, boolean toggle, boolean enabled, boolean danger,
                              Runnable activate) {}
    private record SettingSection(String title, List<SettingRow> rows) {}

    private int settingsInset() { return PhoneText.px(SettingsPage.CARD_PAD); }
    private int settingsWidth() { return Math.max(1, width() - 2 * settingsInset()); }
    private int settingsRowHeight() { return PhoneText.px(SettingsPage.ROW_H); }
    private int settingsTop() { return PhoneText.px(SettingsPage.TOP_PAD); }
    private int settingsGap() { return PhoneText.px(SettingsPage.SECTION_GAP); }
    private int gridColumns() { return 4; }
    private int gridCellHeight() {
        int height = Math.max(rowHeight() + pad(), settingsRowHeight());
        return ChatPage.modern() ? Math.max(height, PhoneText.px(38)) : height;
    }
    private int avatarSize() { return PhoneText.px(30); }
    private int avatarY() { return settingsTop() + pad(); }
    private int avatarX() { return settingsInset() + pad(); }
    private int memberHeaderY() { return avatarY() + avatarSize() + pad(); }
    private int memberGridY() { return memberHeaderY() + settingsRowHeight(); }
    private int previewCount() { return Math.min(group.members().size(), 2 * gridColumns() - 1); }
    private int memberCardBottom() {
        return memberGridY() + Math.ceilDiv(previewCount() + 1, gridColumns()) * gridCellHeight() + pad();
    }

    private int callConfirmY() { return settingsTop() + input.preferredHeight(font()) + pad(); }

    private int settingsListY() { return callConfirmY() + (callOrigin == null ? 0 : settingsRowHeight()); }

    private boolean callEligible(Member member) {
        var actor = self();
        return actor != null && !actor.equals(member.actor())
                && (member.actor().kind() == GroupChat.Kind.PLAYER || actor.id().equals(member.owner()));
    }

    private List<Member> matchingMembers() {
        String search = input.value().strip().toLowerCase(Locale.ROOT);
        return group.members().stream()
                .filter(member -> callOrigin == null || callEligible(member))
                .filter(member -> member.name().toLowerCase(Locale.ROOT).contains(search)).toList();
    }

    private boolean supportsNames() {
        return session != null && NetworkRegistry.hasChannel(session, NameRequest.TYPE.id());
    }

    private String ownNickname() {
        Member member = group.member(self());
        return member == null ? "" : member.name();
    }

    private SettingRow settingsLink(String key, String value, boolean enabled, Runnable activate) {
        String icon = switch (key) {
            case "group_name" -> "#";
            case "my_nickname" -> "@";
            case "manage", "scheduling" -> "\u2699";
            case "clear_history", "leave" -> "!";
            default -> "";
        };
        return new SettingRow(icon, tr(key), value, false, enabled,
                key.equals("clear_history") || key.equals("leave"), activate);
    }

    private List<SettingSection> settingsSections() {
        var info = new ArrayList<SettingRow>();
        if (quickPlan == null) info.add(settingsLink("manage", "", idle() && !removed, () -> openAdvancedScheduling(group)));
        else info.add(new SettingRow("⚙", GroupPlanPage.tr("advanced"), "", false, idle() && !removed,
                false, () -> openAdvancedScheduling(group)));
        boolean budgetSupported = GroupBudgetPage.supported(com.huhutalk.client.social.SocialSettingsClient.Session.current());
        info.add(new SettingRow("⚙", GroupBudgetPage.tr("hubTitle"), budgetSupported ? "" : tr("directory.unsupported"),
                false, idle() && !removed && budgetSupported, false,
                () -> PhoneOverlay.pushPage(new GroupBudgetPage(group.id()))));
        info.add(settingsLink("group_name", group.name(), idle() && supportsNames() && canEditScheduling(),
                () -> editName(Action.RENAME, group.name())));
        info.add(settingsLink("my_nickname", ownNickname(), idle() && supportsNames() && group.member(self()) != null,
                () -> editName(Action.SET_NICKNAME, ownNickname())));
        if (ConversationArchivePage.available()) {
            info.add(new SettingRow("\u2261", ConversationArchivePage.tr("title"), "", false, idle() && !removed, false, () -> {
                var scope = new ConversationArchive.Scope(ConversationArchive.Kind.GROUP, group.id().toString());
                PhoneOverlay.pushPage(new ConversationArchivePage(scope, group.name(), chatPage == null ? null : quote -> {
                    chatPage.setDraftQuote(quote);
                    PhoneOverlay.popPage();
                }));
            }));
        }
        var sections = new ArrayList<SettingSection>();
        if (quickPlan != null && group.members().stream().anyMatch(m -> m.actor().kind() == GroupChat.Kind.MAID)) {
            var quick = new ArrayList<SettingRow>();
            if (GroupPlanPage.showsSponsor(group)) {
                boolean secure = GroupDialoguePaymentClient.available(session) && GroupDialoguePaymentClient.secure(session);
                quick.add(new SettingRow("", GroupPlanPage.tr("sponsor"), secure ? (inlinePlan() ? panel.sponsor() : quickPlan.sponsor())
                        : GroupPlanPage.tr("insecure"), false, idle() && !removed && secure, false,
                        () -> GroupPlanPage.openModel(group)));
            }
            if (!inlinePlan()) quick.add(new SettingRow("", GroupPlanPage.tr("title"), quickPlan.summary(), false,
                    idle() && !removed, false, () -> openScheduling(group)));
            sections.add(new SettingSection(GroupPlanPage.tr("experience"), quick));
        }
        sections.add(new SettingSection(tr("group_info"), info));
        if (supportsOptions()) {
            sections.add(new SettingSection(tr("conversation"), List.of(
                    new SettingRow("\u266a", tr("mute_switch"), "", true, idle() && optionsLoaded, false,
                            () -> request(Action.SET_MUTED, group.id(), muted ? 0 : 1, "", List.of(), false)))));
            sections.add(new SettingSection(tr("other"), List.of(
                    settingsLink("clear_history", "", idle() && optionsLoaded, () -> confirmation = Action.CLEAR_HISTORY),
                    settingsLink("leave", "", idle(), () -> confirmation = Action.LEAVE))));
        }
        return sections;
    }

    private int sectionTitleHeight(SettingSection section) {
        return section.title().isEmpty() ? 0 : PhoneText.height(font(), PhoneText.scale(SettingsPage.GROUP_SCALE))
                + PhoneText.px(SettingsPage.TITLE_GAP);
    }

    private int sectionsY() {
        return settingsView == SettingsView.OVERVIEW ? memberCardBottom() + settingsGap() : settingsTop();
    }

    private int settingsHeight() {
        if (settingsView == SettingsView.ALL_MEMBERS) {
            return settingsListY() + Math.max(1, matchingMembers().size()) * settingsRowHeight() + pad();
        }
        int bottom = sectionsY() + (inlinePlan() ? panel.height() : 0);
        for (var section : settingsSections()) {
            bottom += sectionTitleHeight(section) + section.rows().size() * settingsRowHeight() + settingsGap();
        }
        return bottom + (settingsStatus().isEmpty() ? 0 : settingsRowHeight());
    }

    private String settingsStatus() { return pending == null ? status : tr("loading"); }

    private void showSettings(SettingsView next) {
        settingsView = next;
        setScrollOffset(0);
        dirty();
    }

    private void showAllMembers() {
        memberListBack = settingsView;
        input.value("");
        showSettings(SettingsView.ALL_MEMBERS);
    }

    private void editName(Action action, String value) {
        editingName = action;
        nameInput.value(value);
    }

    private void renderSettings(GuiGraphics g, int x, int y, int w, int h) {
        if (settingsView == SettingsView.ALL_MEMBERS) {
            renderAllMembers(g, x, y, w, h);
        } else {
            if (settingsView == SettingsView.OVERVIEW) renderMemberCard(g, x, y);
            int top = scrollY(sectionsY());
            boolean addPlan = inlinePlan();
            for (var section : settingsSections()) {
                int titleX = x + PhoneText.px(SettingsPage.TITLE_PAD);
                if (ChatPage.modern()) {
                    ModernInbox.line(g, section.title(), titleX, y + top + sectionTitleHeight(section) / 2 - 1,
                            settingsWidth(), .83f, ModernInbox.muted());
                } else {
                    PhoneText.draw(g, font(), section.title(), titleX, y + top,
                            colors().textMuted(), PhoneText.scale(SettingsPage.GROUP_SCALE));
                }
                top += sectionTitleHeight(section);
                drawSettingsCard(g, x, y + top, section.rows().size() * settingsRowHeight()
                        + (addPlan ? panel.height() : 0));
                for (int i = 0; i < section.rows().size(); i++) {
                    if (i > 0) settingsDivider(g, x, y + top);
                    drawSettingRow(g, section.rows().get(i), x, y, top);
                    top += settingsRowHeight();
                }
                if (addPlan) {
                    if (!section.rows().isEmpty()) settingsDivider(g,x,y+top);
                    panel.render(g,x+settingsInset(),y+top,settingsWidth(),colors());
                    top += panel.height();
                    addPlan = false;
                }
                top += settingsGap();
            }
            label(g, settingsStatus(), x + settingsInset(), y + top, settingsWidth(), settingsRowHeight());
        }
        if (memberMenuMotion.active() || confirmation != null || editingName != null) renderSettingsMenu(g, x, y, h);
        var avatar = GroupAvatar.custom(group);
        groupAvatarDrawer.render(g, font(), colors(), x, y, w, h, settingsRowHeight(), canEditAvatar(),
                true, avatar != null && avatar.png() != null, (left, top, pictureW, pictureH) -> {
                    if (avatar != null && avatar.texture() != null) avatar.texture().draw(g, left, top, pictureW, pictureH);
                    else {
                        int size = Math.min(pictureW, pictureH);
                        GroupAvatar.draw(g, group, left + (pictureW - size) / 2, top + (pictureH - size) / 2, size);
                    }
                });
        if (avatarSources) renderAvatarSources(g, x, y, w, h);
    }

    private void drawSettingsCard(GuiGraphics g, int x, int y, int h) {
        if (h > 0 && ChatPage.modern()) {
            ModernProfile.card(g, x + settingsInset(), y, settingsWidth(), h);
            return;
        }
        if (h > 0) PhoneShapes.fillRoundedRect(g, x + settingsInset(), y, settingsWidth(), h,
                PhoneText.px(SettingsPage.CARD_R), colors().cardBg());
    }

    private void settingsDivider(GuiGraphics g, int x, int y) {
        int inset = settingsInset() + PhoneText.px(SettingsPage.DIVIDER_PAD);
        g.fill(x + inset, y, x + width() - inset, y + 1, ChatPage.modern() ? 0xFFF0E8ED : colors().divider());
    }

    private void drawSettingRow(GuiGraphics g, SettingRow row, int x, int y, int top) {
        if (ChatPage.modern()) {
            drawModernSetting(g, row, x, y, top);
            return;
        }
        int inset = PhoneText.px(SettingsPage.ROW_PAD);
        int color = row.danger() ? colors().dangerBg()
                : row.enabled() ? colors().textPrimary() : colors().textMuted();
        float scale = PhoneText.scale(1.0f);
        int available = Math.max(1, settingsWidth() - 2 * inset);
        String value = row.value().isEmpty() ? (row.enabled() ? "\u203a" : "")
                : row.value() + (row.enabled() ? "  \u203a" : "");
        value = PhoneText.truncate(font(), value, available / 2, scale);
        int controlWidth = row.toggle() ? muteSwitch.preferredWidth(font()) : PhoneText.width(font(), value, scale);
        String title = row.symbol().isEmpty() ? row.label() : row.symbol() + "  " + row.label();
        String label = PhoneText.truncate(font(), title, Math.max(1, available - controlWidth - pad()), scale);
        int left = settingsInset() + inset;
        int right = left + available - controlWidth;
        int baseline = MaidInfoPage.settingTextY(font(), y + top, settingsRowHeight(), scale);
        PhoneText.draw(g, font(), label, x + left, baseline, color, scale);
        if (row.toggle()) {
            int switchH = muteSwitch.preferredHeight(font());
            muteSwitch.setValue(muted);
            muteSwitch.bounds(right, top + (settingsRowHeight() - switchH) / 2, controlWidth, switchH);
            muteSwitch.render(g, x, y);
        } else {
            PhoneText.draw(g, font(), value, x + right, baseline,
                    row.danger() ? color : colors().textSecondary(), scale);
        }
    }

    private void drawModernSetting(GuiGraphics g, SettingRow row, int x, int y, int top) {
        int h = settingsRowHeight(), cy = y + top + h / 2;
        int left = settingsInset() + PhoneText.px(8), right = width() - left;
        int color = !row.enabled() ? 0xFF968993 : row.danger() ? 0xFFBA3047 : ModernInbox.ink();
        int badge = PhoneText.px(16);
        int control = row.toggle() ? muteSwitch.preferredWidth(font()) : PhoneText.px(11);
        int labelSpace = PhoneText.width(font(), row.label(), PhoneText.scale(.85f));
        int valueSpace = row.value().isEmpty() ? 0 : PhoneText.px(38);
        if (!row.symbol().isEmpty() && right - left >= badge + 2 * pad() + control + labelSpace + valueSpace) {
            String symbol = row.symbol();
            int tint = row.enabled() ? row.danger() ? color : ModernInbox.rose() : color;
            PhoneShapes.fillRoundedRect(g, x + left, cy - badge / 2, badge, badge, PhoneText.px(5),
                    row.danger() ? 0xFFFFE9EA : com.huhutalk.client.theme.ThemeManager.modern(0xFFF9EAF0));
            int icon = switch (symbol) {
                case "⚙" -> 6;
                case "≡" -> 18;
                default -> -1;
            };
            if (icon >= 0) ModernInbox.icon(g, icon, x + left + badge / 2, cy, badge - 3, tint, symbol);
            else ModernProfile.center(g, symbol, x + left, cy, badge, .9f, tint);
            left += badge + pad();
        }
        if (row.toggle()) {
            int sw = muteSwitch.preferredWidth(font()), sh = muteSwitch.preferredHeight(font());
            right -= sw;
            muteSwitch.setValue(muted);
            muteSwitch.bounds(right, top + (h - sh) / 2, sw, sh);
            muteSwitch.render(g, x, y);
        } else if (row.enabled()) {
            int arrow = PhoneText.px(11);
            right -= arrow;
            ModernInbox.icon(g, 15, x + right + arrow / 2, cy, arrow, row.danger() ? color : ModernInbox.muted(), "›");
        }
        if (!row.value().isEmpty()) {
            int max = Math.clamp(right - left - pad() - labelSpace - 2, Math.max(1, (right - left) / 4),
                    Math.max(1, (right - left) / 2));
            float scale = PhoneText.scale(.82f);
            String value = PhoneText.truncate(font(), row.value(), max, scale);
            right -= PhoneText.width(font(), value, scale) + 2;
            ModernInk.draw(g, font(), value, x + right, cy - PhoneText.height(font(), scale) / 2f, ModernInbox.muted(), scale);
        }
        int available = right - left - pad();
        float scale = PhoneText.width(font(), row.label(), PhoneText.scale(.9f)) <= available ? .9f : .79f;
        ModernInbox.line(g, row.label(), x + left, cy, available, scale, color);
    }

    private boolean canEditAvatar() {
        return !avatarUploading && canEditScheduling() && GroupMediaClient.avatarsAvailable();
    }

    private void uploadAvatar(byte[] png) {
        if (!current() || !canEditAvatar()) return;
        if (png == null) {
            PhoneOverlay.showBubble(SpacePhonePage.tr("image_invalid"));
            return;
        }
        avatarUploading = true;
        GroupMediaClient.setAvatar(group.id(), png).whenComplete((unused, failure) -> {
            avatarUploading = false;
            if (!current()) return;
            if (failure != null) PhoneOverlay.showBubble(SpacePhonePage.tr("failed"));
            dirty();
        });
    }

    private void renderAvatarSources(GuiGraphics g, int x, int y, int w, int h) {
        g.fill(x, y, x + w, y + h, 0x82000000);
        int row = settingsRowHeight();
        int top = y + h - 2 * row;
        PhoneShapes.fillRoundedRect(g, x, top, w, 2 * row, pad(), colors().cardBg());
        PhoneText.drawCenteredIn(g, font(), SpacePhonePage.tr("profile.local"), x, top,
                w, row, colors().textPrimary(), PhoneText.scale(1.0f));
        PhoneText.drawCenteredIn(g, font(), SpacePhonePage.tr("profile.captures"), x, top + row,
                w, row, colors().textPrimary(), PhoneText.scale(1.0f));
    }

    private void clickAvatarSources(double y) {
        avatarSources = false;
        dirty();
        if (!canEditAvatar() || y < contentViewHeight() - 2 * settingsRowHeight()) return;
        if (y >= contentViewHeight() - settingsRowHeight()) {
            PhoneOverlay.pushPage(new GalleryPage(key -> {
                byte[] source = PhotoLibrary.readBytes(key);
                uploadAvatar(source == null ? null : PhotoLibrary.downscalePng(source, 480));
            }));
            return;
        }
        try {
            byte[] png = SpaceImagePicker.choose(SpacePhonePage.tr("profile.local"));
            if (png != null) uploadAvatar(png);
        } catch (IOException e) {
            PhoneOverlay.showBubble(SpacePhonePage.tr("image_invalid"));
        }
    }

    private int memberLinkX() { return settingsInset() + settingsWidth() * 2 / 5; }

    private void renderMemberCard(GuiGraphics g, int x, int y) {
        int top = scrollY(settingsTop());
        drawSettingsCard(g, x, y + top, memberCardBottom() - settingsTop());
        int sizeOfGroup = avatarSize();
        int ax = x + avatarX();
        int ay = y + scrollY(avatarY());
        GroupAvatar.draw(g, group, ax, ay, sizeOfGroup);
        int nameLeft = ax + sizeOfGroup + pad();
        int nameWidth = width() - (nameLeft - x) - 2 * pad();
        if (ChatPage.modern()) {
            drawModernMemberCard(g, x, y, nameLeft, ay, nameWidth);
            return;
        }
        float nameScale = PhoneText.scale(1.0f);
        PhoneText.drawLeftIn(g, font(), PhoneText.truncate(font(), group.name(), nameWidth, nameScale), nameLeft,
                ay, nameWidth, sizeOfGroup, 0, colors().textPrimary(), nameScale);
        top = scrollY(memberHeaderY());
        int link = memberLinkX();
        int inset = settingsInset() + pad();
        float scale = PhoneText.scale(0.85f);
        PhoneText.drawLeftIn(g, font(), PhoneText.truncate(font(), tr("settings_members"), link - inset - pad(), scale),
                x + inset, y + top, link - inset, settingsRowHeight(), 0, colors().textPrimary(), scale);
        int linkWidth = settingsInset() + settingsWidth() - link - pad();
        String view = PhoneText.truncate(font(), tr("view_members", group.members().size()) + " ›", linkWidth, scale);
        int linkTextWidth = PhoneText.width(font(), view, scale);
        PhoneText.drawCenteredIn(g, font(), view, x + link + linkWidth - linkTextWidth, y + top,
                linkTextWidth, settingsRowHeight(), colors().textSecondary(), scale);

        int cell = settingsWidth() / gridColumns();
        int size = Math.min(cell, Math.max(ChatPage.AVATAR, gridCellHeight() - rowHeight() / 2));
        for (int index = 0; cell > 0 && index <= previewCount(); index++) {
            int avatarY = scrollY(memberGridY()) + index / gridColumns() * gridCellHeight();
            int left = x + settingsInset() + index % gridColumns() * cell;
            int iconX = left + (cell - size) / 2;
            Member member = index == previewCount() ? null : group.members().get(index);
            if (member == null) {
                PhoneShapes.fillRoundedRect(g, iconX, y + avatarY, size, size, size / 2, colors().pageBgList());
                PhoneText.drawCenteredIn(g, font(), "+", iconX, y + avatarY, size, size,
                        settingsEnabledInvite() ? colors().textPrimary() : colors().textMuted(), PhoneText.scale(1.2f));
            } else {
                GroupAvatar.drawRoundMember(g, member, iconX + avatarShake(settingsTarget(member)), y + avatarY, size);
            }
            float avatarScale = PhoneText.scale(0.69f);
            String name = PhoneText.truncate(font(), member == null ? tr("invite_short") : member.name(), cell, avatarScale);
            PhoneText.drawCenteredIn(g, font(), name, left, y + avatarY + size, cell, gridCellHeight() - size,
                    colors().textPrimary(), avatarScale);
        }
    }

    private boolean settingsEnabledInvite() { return idle() && group.members().size() < GroupChat.MAX_MEMBERS; }

    private void drawModernMemberCard(GuiGraphics g, int x, int y, int nameLeft, int ay, int nameWidth) {
        ModernInbox.line(g, group.name(), nameLeft + 2, ay + avatarSize() / 2, nameWidth - 2, 1.05f, ModernInbox.ink());
        int left = x + settingsInset(), link = x + memberLinkX();
        int cy = y + scrollY(memberHeaderY()) + settingsRowHeight() / 2;
        settingsDivider(g, x, y + scrollY(memberHeaderY()));

        int end = left + settingsWidth() - pad();
        int h = settingsRowHeight() - 2 * pad();
        int arrow = PhoneText.px(10);
        String view = tr("view_members", group.members().size());
        String title = tr("settings_members");
        int labelWidth = PhoneText.width(font(), title, PhoneText.scale(.81f));
        int extra = arrow + 2 * pad();
        int maxWidth = Math.min(end - link, end - left - labelWidth - 2 * pad());
        if (PhoneText.width(font(), view, PhoneText.scale(.79f)) + extra > maxWidth)
            view = Integer.toString(group.members().size());
        int w = Math.min(end - link, PhoneText.width(font(), view, PhoneText.scale(.79f)) + extra);
        ModernInbox.line(g, title, left + pad(), cy, end - w - left - 2 * pad(), .81f, ModernInbox.muted());
        PhoneShapes.fillRoundedRect(g, end - w, cy - h / 2, w, h, h / 3, com.huhutalk.client.theme.ThemeManager.modern(0xFFF9E6EF));
        ModernInbox.line(g, view, end - w + pad(), cy, w - arrow - pad(), .79f, ModernInbox.rose());
        ModernInbox.icon(g, 15, end - arrow / 2 - 1, cy, arrow, ModernInbox.rose(), "›");

        int cell = settingsWidth() / gridColumns();
        int size = Math.min(cell - 2, gridCellHeight() - PhoneText.px(14));
        for (int i = 0; size > 0 && i <= previewCount(); i++) {
            int top = y + scrollY(memberGridY()) + i / gridColumns() * gridCellHeight();
            int start = left + i % gridColumns() * cell;
            int ax = start + (cell - size) / 2;
            boolean invite = i == previewCount();
            Member member = invite ? null : group.members().get(i);
            int color = invite ? settingsEnabledInvite() ? ModernInbox.rose() : ModernInbox.muted() : ModernInbox.ink();
            if (invite) {
                PhoneShapes.fillRoundedRect(g, ax, top, size, size, size / 2,
                        settingsEnabledInvite() ? com.huhutalk.client.theme.ThemeManager.modern(0xFFF9E6EF) : 0xFFECE8EB);
                ModernInbox.icon(g, 4, ax + size / 2, top + size / 2, size * 2 / 3, color, "+");
            } else {
                g.flush();
                GroupAvatar.drawRoundMember(g, member, ax + avatarShake(settingsTarget(member)), top, size);
            }
            ModernProfile.center(g, invite ? tr("invite_short") : member.name(), start + 1,
                    top + (gridCellHeight() + size) / 2, cell - 2, .74f, color);
        }
    }

    private void renderAllMembers(GuiGraphics g, int x, int y, int w, int h) {
        int listY = settingsListY();
        input.bounds(settingsInset(), settingsTop(), settingsWidth(), input.preferredHeight(font()));
        input.render(g, x, y);
        if (callOrigin != null) {
            drawSettingsCard(g, x, y + callConfirmY(), settingsRowHeight());
            label(g, PhoneText.tr("gui.huhutalk.group_video.confirm_selection", callSelection.size()),
                    x + settingsInset(), y + callConfirmY(), settingsWidth(), settingsRowHeight());
        }
        if (h <= listY) return;
        var members = matchingMembers();
        g.enableScissor(x, y + listY, x + w, y + h);
        try {
            int top = scrollY(listY);
            drawSettingsCard(g, x, y + top, Math.max(1, members.size()) * settingsRowHeight());
            if (members.isEmpty()) label(g, tr("items.no_members"), x + settingsInset(), y + top,
                    settingsWidth(), settingsRowHeight());
            for (int i = 0; i < members.size(); i++) {
                if (i > 0) settingsDivider(g, x, y + top);
                drawMemberRow(g, members.get(i), x + settingsInset(), y + top);
                top += settingsRowHeight();
            }
        } finally {
            g.disableScissor();
        }
    }

    private void drawMemberRow(GuiGraphics g, Member member, int x, int y) {
        int height = settingsRowHeight();
        if (ChatPage.modern() && view == View.MEMBERS && callOrigin == null) {
            int size = height - PhoneText.px(6);
            int cy = y + height / 2;
            g.flush();
            GroupAvatar.drawRoundMember(g, member, x + pad() + avatarShake(settingsTarget(member)), cy - size / 2, size);
            int start = x + size + 2 * pad();
            int end = x + settingsWidth() - pad();
            String role = PhoneText.tr(member.actor().kind() == GroupChat.Kind.MAID
                    ? "gui.huhutalk.space.maid" : "gui.huhutalk.space.player");
            int badge = PhoneText.width(font(), role, PhoneText.scale(.74f)) + 2 * pad();
            if (end - start > badge + PhoneText.px(40)) {
                int h = PhoneText.px(15);
                end -= badge;
                PhoneShapes.fillRoundedRect(g, end, cy - h / 2, badge, h, h / 3, 0xFFF5ECF2);
                ModernProfile.center(g, role, end, cy, badge, .74f, ModernInbox.muted());
                ModernInbox.line(g, member.name(), start, cy, end - start - pad(), .94f, ModernInbox.ink());
            } else {
                ModernInbox.line(g, memberLabel(member), start, cy, end - start, .85f, ModernInbox.ink());
            }
            return;
        }
        int size = Math.min(height, Math.max(ChatPage.AVATAR, height - 2 * pad()));
        GroupAvatar.drawRoundMember(g, member, x + pad() + avatarShake(settingsTarget(member)),
                y + (height - size) / 2, size);
        int nameWidth = settingsWidth() - 3 * pad() - size;
        if (callOrigin != null) {
            nameWidth -= height;
            label(g, callSelection.contains(member.actor().id()) ? "\u2713" : "\u25CB",
                    x + settingsWidth() - height, y, height, height);
        }
        label(g, PhoneText.truncate(font(), memberLabel(member), nameWidth, PhoneText.scale(0.85f)),
                x + pad() + size, y, nameWidth + pad(), height);
    }

    private boolean clickSettings(double x, double y, int button) {
        if (y < 0 || y >= contentViewHeight()) return false;
        if (avatarSources) {
            clickAvatarSources(y);
            return true;
        }
        if (groupAvatarDrawer.active()) {
            boolean onAvatar = settingsView == SettingsView.OVERVIEW
                    && x >= settingsInset() && x < settingsInset() + settingsWidth()
                    && hit(avatarX(), avatarY(), avatarSize(), avatarSize(), x, logicalY(y));
            var avatar = GroupAvatar.custom(group);
            byte[] png = avatar == null ? null : avatar.png();
            groupAvatarDrawer.click(y, contentViewHeight(), settingsRowHeight(), onAvatar, canEditAvatar(), true,
                    png != null, () -> avatarSources = true, () -> ImageActionDrawer.download(png));
            dirty();
            return true;
        }
        if (editingName != null) return clickNameEditor(x, y, button);
        if (memberMenuMotion.active() || confirmation != null) {
            clickSettingsMenu(x, y);
            return true;
        }
        if (settingsView == SettingsView.ALL_MEMBERS) {
            if (input.mousePressed(x, y, button)) return true;
            if (callOrigin == null) return false;
            if (y >= callConfirmY() && y < settingsListY() && x >= settingsInset()
                    && x < settingsInset() + settingsWidth()) {
                var selected = callSelection.stream()
                        .filter(id -> group.members().stream().anyMatch(m -> m.actor().id().equals(id) && callEligible(m)))
                        .toList();
                if (!selected.isEmpty()) {
                    var origin = callOrigin;
                    PhoneOverlay.popPage();
                    if (PhoneOverlay.getCurrentPage() == origin && origin.sameSession() && !origin.removed
                            && group.members().equals(origin.group.members())) {
                        origin.groupDialFirstFrame = 0L;
                        origin.groupDial = new GroupDial(group, callVoice, selected);
                        dirty();
                    }
                }
                return true;
            }
            var member = settingsMemberAt(x, y);
            if (member != null) {
                if (!callSelection.remove(member.actor().id())) callSelection.add(member.actor().id());
                dirty();
                return true;
            }
            return false;
        }
        if (x < settingsInset() || x >= settingsInset() + settingsWidth()) return false;
        int logical = logicalY(y);
        if (settingsView == SettingsView.OVERVIEW) {
            if (hit(avatarX(), avatarY(), avatarSize(), avatarSize(), x, logical)) {
                groupAvatarDrawer.open();
                dirty();
                return true;
            }
            if (logical >= memberHeaderY() && logical < memberGridY() && x >= memberLinkX()) {
                showAllMembers();
                return true;
            }
            if (memberGridIndex(x, logical) == previewCount()) {
                if (settingsEnabledInvite()) PhoneOverlay.pushPage(new GroupChatPage(
                        supportsOptions() ? View.INVITE : View.ADD_MAIDS, group));
                return true;
            }
        }
        int top = sectionsY();
        boolean addPlan = inlinePlan();
        for (var section : settingsSections()) {
            top += sectionTitleHeight(section);
            for (var row : section.rows()) {
                if (logical >= top && logical < top + settingsRowHeight()) {
                    if (row.enabled()) row.activate().run();
                    dirty();
                    return true;
                }
                top += settingsRowHeight();
            }
            if (addPlan) {
                if (logical >= top && logical < top+panel.height()) {
                    if (idle() && button == GLFW.GLFW_MOUSE_BUTTON_LEFT) {
                        panel.click((int)x-settingsInset(),logical-top,settingsWidth());
                        setScrollOffset(scrollOffset());
                        dirty();
                    }
                    return true;
                }
                top += panel.height();
                addPlan = false;
            }
            top += settingsGap();
        }
        return false;
    }

    @Override protected boolean onDragReorderStart(double x,double y) {
        return inlinePlan() && idle() && y >= 0 && y < contentViewHeight() && !avatarSources
                && !groupAvatarDrawer.active() && !memberMenuMotion.active() && confirmation == null && editingName == null
                && panel.startDrag((int)x-settingsInset(),logicalY(y)-panelTop(),settingsWidth());
    }
    @Override protected void onDragReorderMove(double x,double y) {
        if (inlinePlan()) panel.move((int)x-settingsInset(),settingsWidth());
    }
    @Override protected void onDragReorderEnd(double x,double y) {
        onDragReorderMove(x,y);
        onDragReorderCancel();
    }
    @Override protected void onDragReorderCancel() { if (panel != null) panel.stop(); }

    private int memberGridIndex(double x, int logical) {
        int cell = settingsWidth() / gridColumns();
        if (cell == 0 || logical < memberGridY() || logical >= memberCardBottom() - pad()
                || x < settingsInset() || x >= settingsInset() + cell * gridColumns()) return -1;
        return (logical - memberGridY()) / gridCellHeight() * gridColumns() + (int) (x - settingsInset()) / cell;
    }

    private int nameEditorTop(int h) {
        return Math.max(0, (h - 3 * rowHeight() - nameInput.preferredHeight(font())) / 2);
    }

    private boolean clickNameEditor(double x, double y, int button) {
        if (nameInput.mousePressed(x, y, button)) return true;
        int save = nameEditorTop(contentViewHeight()) + rowHeight() + nameInput.preferredHeight(font());
        if (y >= save + rowHeight()) {
            editingName = null;
        } else if (y >= save && !nameInput.value().isBlank()) {
            request(editingName, group.id(), 0, nameInput.value().strip(), List.of(), false);
            editingName = null;
        }
        dirty();
        return true;
    }

    @Override public boolean beginPrimaryHold(double x, double y) {
        if (demo != null) return false;
        if (media != null && media.viewing()) return false;
        if (noticeVisible() && y - contentTop() >= noticeTop() && y - contentTop() < noticeTop() + AutonomyNotice.height(font(), width(), autonomyNotice, AutonomyClient.state())) return false;
        if (view == View.CHAT && extensions != null && GroupMediaClient.available() && !mediaSending
                && mentionStart < 0 && extensions.beginGroupVoiceHold(x, y - contentTop() - contentViewHeight())) {
            return true;
        }
        heldMember = callOrigin == null ? memberTargetAt(x, y - contentTop()) : null;
        heldMemberDuringMenuExit = heldMember != null && view == View.MEMBERS && memberMenuMotion.active();
        heldQuote = heldMember == null ? quoteAt(x, y - contentTop()) : null;
        heldX = x;
        heldY = y - contentTop();
        avatarShakeStarted = 0;
        return heldMember != null || heldQuote != null;
    }

    @Override public boolean updatePrimaryHold(double x, double y, boolean reachedThreshold) {
        if (demo != null) return false;
        if (primaryHoldTracksRelease()) return true;
        if (heldQuote != null) return heldQuote.equals(quoteAt(x, y - contentTop()));
        if (heldMember == null || !heldMember.equals(memberTargetAt(x, y - contentTop()))) return false;
        if (view == View.MEMBERS) {
            heldX = x;
            heldY = y - contentTop();
        }
        if (reachedThreshold && avatarShakeStarted == 0) {
            avatarShakeStarted = System.nanoTime();
            dirty();
        }
        return true;
    }

    @Override public boolean primaryHoldTracksRelease() {
        return extensions != null && extensions.primaryHoldTracksRelease();
    }

    @Override public void endPrimaryHold(boolean cancelled, boolean longPress) {
        if (demo != null) return;
        if (extensions != null && extensions.endSideVoiceHold(cancelled)) return;
        var target = heldMember;
        var quote = heldQuote;
        boolean startedDuringMenuExit = heldMemberDuringMenuExit;
        heldQuote = null;
        heldMember = null;
        heldMemberDuringMenuExit = false;
        avatarShakeStarted = 0;
        dirty();
        if (cancelled) return;
        if (quote != null && longPress) setDraftQuote(quote);
        if (quote != null && !longPress && view == View.CHAT && GroupMediaClient.available()) {
            var message = messages.get(quote.sequence());
            if (message != null && message.type().media()) clickChat(heldX, heldY);
        }
        if (target == null) return;
        var member = target.member();
        var actor = member.actor();
        if (!longPress) {
            if (startedDuringMenuExit) return;
            var subject = actor.kind() == GroupChat.Kind.MAID
                    ? SpaceSubject.maid(actor.id().toString()) : SpaceSubject.player(actor.id());
            PhoneOverlay.pushPage(new ContactInfoPage(subject, member.name()));
        } else if (!actor.equals(self())) {
            if (view == View.CHAT && supportsOptions() && group.member(actor) != null) {
                insertMention(member, mentions.cursor(), mentions.cursor());
            } else if (view == View.MEMBERS) {
                if (!memberMenuMotion.active() || !actor.equals(memberMenu.actor())) {
                    memberMenuMotion.reset();
                    memberAnchorX = (float) heldX;
                    memberAnchorY = (float) heldY;
                }
                memberMenu = member;
                memberMenuMotion.setOpen(true);
            }
        }
    }

    private MemberTarget memberTargetAt(double x, double y) {
        if (!idle() || removed || x < 0 || x >= width() || y < 0 || y >= contentViewHeight()) return null;
        if (view == View.CHAT && mentionStart < 0 && inHistory(y)) {
            int top = firstBubbleY(contentViewHeight());
            int clipTop = historyTop();
            for (var bubble : bubbles()) {
                int next = top + bubbleRowHeight(bubble);
                if (y >= next) {
                    top = next;
                    continue;
                }
                var message = bubble.message();
                int avatarLeft = ChatPage.textAvatarLeft(0, width(), message.sender().equals(self()));
                int body = avatarTop(bubble, top, clipTop);
                if ((!bubble.continuation() || top <= clipTop)
                        && (!ChatPage.modern() || message.type() != MessageType.CALL_RECORD)
                        && y >= body && y < body + ChatPage.avatarSize()
                        && x >= avatarLeft && x < avatarLeft + ChatPage.avatarSize()) {
                    var author = messageAuthor(message);
                    return author == null ? null : new MemberTarget(author, message.sequence(), bubble.part());
                }
                break;
            }
        } else if (view == View.MEMBERS && !avatarSources && !groupAvatarDrawer.active()
                && !memberMenuMotion.open() && confirmation == null && editingName == null) {
            Member member = settingsMemberAt(x, y);
            if (member != null) return settingsTarget(member);
        }
        return null;
    }

    private Quote quoteAt(double x, double y) {
        if (view != View.CHAT || !idle() || removed || mentionStart >= 0 || !ConversationArchivePage.available()
                || !inHistory(y)) return null;
        int top = firstBubbleY(contentViewHeight());
        for (var row : bubbles()) {
            var message = row.message();
            int body = top + headerHeight(row);
            int left = ChatPage.textBubbleLeft(0, width(), row.metrics().bubbleWidth(), message.sender().equals(self()));
            boolean text = y >= body && y < body + row.metrics().bubbleHeight()
                    && x >= left && x < left + row.metrics().bubbleWidth();
            boolean mediaBody = media.hitImage(message, x, y - body - imageOffset(row),
                    width(), message.sender().equals(self()));
            if (text || mediaBody) {
                var author = messageAuthor(message);
                return Quote.from(new ConversationArchive.Row(group.id() + ":" + message.sequence(), message.sequence(),
                        author == null ? message.sender().id().toString() : author.name(), GroupChat.archiveText(message)));
            }
            top += bubbleRowHeight(row);
            if (top > y) break;
        }
        return null;
    }

    private void setDraftQuote(Quote quote) {
        draftQuote = quote;
        dirty();
    }

    private static MemberTarget settingsTarget(Member member) {
        return new MemberTarget(member, 0, 0);
    }

    private static long shakeElapsedMillis(long started) {
        return TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started);
    }

    private int avatarShake(MemberTarget target) {
        if (avatarShakeStarted == 0 || !target.equals(heldMember)) return 0;
        double progress = (double) shakeElapsedMillis(avatarShakeStarted) / AVATAR_SHAKE_MS;
        if (progress >= 1) return 0;
        return (int) Math.round(2 * Math.sin(4 * Math.PI * progress) * (1 - progress));
    }

    private Member settingsMemberAt(double x, double y) {
        int logical = logicalY(y);
        if (settingsView == SettingsView.OVERVIEW) {
            int index = memberGridIndex(x, logical);
            return index >= 0 && index < previewCount() ? group.members().get(index) : null;
        }
        if (settingsView != SettingsView.ALL_MEMBERS || y < settingsListY()
                || x < settingsInset() || x >= settingsInset() + settingsWidth()) return null;
        int index = (logical - settingsListY()) / settingsRowHeight();
        var members = matchingMembers();
        return index < members.size() ? members.get(index) : null;
    }

    private void renderSettingsMenu(GuiGraphics g, int x, int y, int h) {
        if (confirmation != null || editingName != null) {
            g.fill(x, y, x + width(), y + h, 0x77000000);
        }
        int left = x + pad();
        if (editingName != null) {
            int top = nameEditorTop(h);
            int fieldHeight = nameInput.preferredHeight(font());
            PhoneShapes.fillRoundedRect(g, left, y + top, rowWidth(), 3 * rowHeight() + fieldHeight,
                    PhoneText.px(SettingsPage.CARD_R), colors().cardBg());
            label(g, tr(editingName == Action.RENAME ? "group_name" : "my_nickname"),
                    left, y + top, rowWidth(), rowHeight());
            nameInput.bounds(2 * pad(), top + rowHeight(), rowWidth() - 2 * pad(), fieldHeight);
            nameInput.render(g, x, y);
            int save = y + top + rowHeight() + fieldHeight;
            button(g, tr("save_name"), left, save, rowWidth(), !nameInput.value().isBlank());
            button(g, tr("cancel"), left, save + rowHeight(), rowWidth(), true);
            return;
        }
        int top = menuTop(h);
        if (confirmation != null) {
            drawSettingsOptions(g, left, y + top);
            return;
        }
        int height = menuRows() * rowHeight();
        int anchoredTop = Math.clamp(Math.round(memberAnchorY - rowHeight() / 2f), 0, Math.max(0, h - height));
        var layout = memberMenuMotion.frame(Math.clamp(memberAnchorX, 0, width()),
                Math.clamp(memberAnchorY, 0, h), pad(), anchoredTop, rowWidth(), height, h);
        if (layout == null) {
            if (!memberMenuMotion.active()) memberMenu = null;
            return;
        }
        g.fill(x, y, x + width(), y + h, 0x77000000);
        g.pose().pushPose();
        try {
            layout.translate(g, x, y);
            drawSettingsOptions(g, 0, 0);
        } finally {
            g.pose().popPose();
        }
    }

    private void drawSettingsOptions(GuiGraphics g, int left, int top) {
        String name = confirmation == null ? memberLabel(memberMenu) : switch (confirmation) {
            case CLEAR_HISTORY -> tr("confirm_clear");
            case LEAVE -> tr("confirm_leave");
            case KICK -> tr("confirm_kick", group.member(confirmTarget) == null
                    ? tr("unknown") : group.member(confirmTarget).name());
            default -> throw new IllegalStateException("Invalid confirmation");
        };
        if (ChatPage.modern()) {
            int h = rowHeight(), w = rowWidth();
            ModernProfile.card(g, left, top, w, menuRows() * h);
            ModernProfile.center(g, name, left + pad(), top + h / 2, w - 2 * pad(), .85f, ModernInbox.ink());
            if (confirmation != null) {
                modernMenuButton(g, left, top + h, tr("confirm_action"), true, false);
            } else {
                modernMenuButton(g, left, top + h, tr("private_chat"), false, false);
                if (canKick()) modernMenuButton(g, left, top + 2 * h, tr("kick"), true, false);
            }
            modernMenuButton(g, left, top + (menuRows() - 1) * h, tr("cancel"), false, true);
            return;
        }
        PhoneShapes.fillRoundedRect(g, left, top, rowWidth(), menuRows() * rowHeight(),
                PhoneText.px(SettingsPage.CARD_R), colors().cardBg());
        label(g, PhoneText.truncate(font(), name, rowWidth() - 2 * pad(), PhoneText.scale(0.85f)),
                left, top, rowWidth(), rowHeight());
        if (confirmation != null) {
            button(g, tr("confirm_action"), left, top + rowHeight(), rowWidth(), true);
        } else {
            button(g, tr("private_chat"), left, top + rowHeight(), rowWidth(), true);
            if (canKick()) button(g, tr("kick"), left, top + 2 * rowHeight(), rowWidth(), true);
        }
        button(g, tr("cancel"), left, top + (menuRows() - 1) * rowHeight(), rowWidth(), true);
    }

    private void modernMenuButton(GuiGraphics g, int x, int y, String label, boolean danger, boolean cancel) {
        int h = rowHeight(), w = rowWidth() - 2 * pad();
        int bg = cancel ? 0xFFF1EDF1 : danger ? 0xFFFFE7E8 : com.huhutalk.client.theme.ThemeManager.modern(0xFFF9E3ED);
        int ink = cancel ? ModernInbox.muted() : danger ? 0xFFB52640 : ModernInbox.rose();
        PhoneShapes.fillRoundedRect(g, x + pad(), y + 1, w, h - 3, Math.min(h / 3, PhoneText.px(5)), bg);
        ModernProfile.center(g, label, x + pad(), y + h / 2, w, .88f, ink);
    }

    private boolean canKick() { return supportsOptions() && canEditScheduling(); }
    private int menuRows() { return confirmation != null || !canKick() ? 3 : 4; }
    private int menuTop(int h) { return Math.max(0, (h - menuRows() * rowHeight()) / 2); }

    private void clickSettingsMenu(double x, double y) {
        int top = menuTop(contentViewHeight());
        int row = confirmation != null
                ? (y < top ? -1 : ((int) y - top) / rowHeight())
                : memberMenuMotion.rowAt(x, y, rowHeight(), width(), contentViewHeight());
        if (row == 0) return;
        if (confirmation != null && row == 1) {
            Action action = confirmation;
            List<Actor> targets = confirmTarget == null ? List.of() : List.of(confirmTarget);
            request(action, group.id(), action == Action.CLEAR_HISTORY ? latestSequence : 0, "", targets, false);
        } else if (confirmation == null && row == 1) {
            var member = memberMenu;
            memberMenuMotion.reset();
            memberMenu = null;
            PhoneOverlay.pushPage(member.actor().kind() == GroupChat.Kind.PLAYER
                    ? new ChatPage(member.actor().id(), member.name())
                    : new ChatPage(member.actor().id().toString(), member.name()));
        } else if (confirmation == null && row == 2 && canKick()) {
            confirmTarget = memberMenu.actor();
            confirmation = Action.KICK;
            memberMenu = null;
            memberMenuMotion.reset();
            dirty();
            return;
        }
        confirmation = null;
        confirmTarget = null;
        memberMenuMotion.setOpen(false);
        dirty();
    }

    @Override public boolean dragAxisHorizontal(double x, double y) {
        return demo == null && view == View.CHAT && GroupMediaClient.available() && mentionStart < 0
                && extensions.dragGroupExtensions(x, y - contentTop() - contentViewHeight());
    }

    @Override public boolean mouseScrolled(double x, double y, double delta) {
        if (media != null && media.viewing()) return true;
        if (demo != null) {
            refreshDemoRows();
            return super.mouseScrolled(x, y, delta);
        }
        if (avatarSources || groupAvatarDrawer.active() || memberMenuMotion.active() || confirmation != null || editingName != null) return true;
        if (mentionStart >= 0) {
            int composer = composerY(contentViewHeight());
            int count = mentionChoices().size();
            int max = Math.max(0, count - mentionRows(composer));
            mentionOffset = Math.clamp(mentionOffset - (int) Math.signum(delta), 0, max);
            dirty();
            return true;
        }
        if (view == View.CHAT && GroupMediaClient.available()
                && extensions.scrollGroupExtensions(x, y - contentTop() - contentViewHeight(), delta)) {
            dirty();
            return true;
        }
        if (view == View.CHAT && y - contentTop() >= composerY(contentViewHeight())
                && x >= composerLeft() && x < composerLeft() + composerWidth()) {
            int max = Math.max(0, composerLines().size() - ChatPage.MAX_VISIBLE_INPUT_LINES);
            if (max == 0) return false;
            draftStart = Math.clamp(draftStart - (int) Math.signum(delta), 0, max);
            dirty();
            return true;
        }
        if (view == View.CHAT && !inHistory(y - contentTop())
                && !(showOlderHint() && y >= contentTop() && y < contentTop() + historyTop())) return false;
        boolean handled = super.mouseScrolled(x, y, delta);
        if (jumpWindow) {
            if (delta > 0 && more && scrollOffset() == 0) loadTimeline(Direction.OLDER);
            if (delta < 0 && windowNewer && scrollOffset() == maxScroll()) loadTimeline(Direction.NEWER);
        }
        return handled;
    }

    private static String memberLabel(Member member) {
        return tr(member.actor().kind() == GroupChat.Kind.MAID ? "maid" : "player", member.name());
    }

    private void label(GuiGraphics g, String text, int x, int y, int w, int h) {
        PhoneText.drawLeftIn(g, font(), text, x, y, w, h, pad(), colors().textPrimary(), PhoneText.scale(0.85f));
    }

    private void headerButton(GuiGraphics g, String text, int x, int y, int w, boolean enabled) {
        button(g, text, x, y, w, enabled, headerHeight());
    }

    private void button(GuiGraphics g, String text, int x, int y, int w, boolean enabled) {
        button(g, text, x, y, w, enabled, rowHeight());
    }

    private void button(GuiGraphics g, String text, int x, int y, int w, boolean enabled, int height) {
        PhoneShapes.fillRoundedRect(g, x, y, w - 1, height - 1, pad(), ChatPage.modern() && (view == View.GROUPS || picker()) ? 0xFFFFFFFF : colors().cardBg());
        float scale = PhoneText.scale(0.85f);
        String visible = PhoneText.truncate(font(), text, Math.max(1, w - pad()), scale);
        PhoneText.drawCenteredIn(g, font(), visible, x, y, w, height,
                enabled ? colors().textPrimary() : colors().textMuted(), scale);
    }

    @Override protected boolean onContentClick(double x, double y, int button, int action) {
        if (hasSchedulingForm()) return clickSchedulingForm(x, y, button, action);
        if (demo != null) return clickDemoMedia(x, y, button, action);
        if (groupDial != null) {
            if (IncomingVideoCallScreen.cancelClicked(width(), contentViewHeight(), x, y, button, action)) {
                groupDial = null;
                dirty();
            }
            return true;
        }
        if (view == View.MEMBERS && (groupAvatarDrawer.active()
                || (memberMenuMotion.active() && confirmation == null && editingName == null && !avatarSources))
                && button == GLFW.GLFW_MOUSE_BUTTON_LEFT && action == GLFW.GLFW_PRESS
                && x >= 0 && x < width() && y >= 0 && y < contentViewHeight()) {
            if (current() && available() && pending == null) clickSettings(x, y, button);
            return true;
        }
        if (button != GLFW.GLFW_MOUSE_BUTTON_LEFT || action != GLFW.GLFW_PRESS || !current() || !available()
                || (pending != null && (view != View.CONTACT_CREATE || pending.action() != Action.CONTACTS))
                || x < pad() || x >= pad() + rowWidth()) return false;
        if (view == View.CHAT) return clickChat(x, y);
        if (view == View.MEMBERS) return clickSettings(x, y, button);
        if (groupSearch() && y >= pad() && y < pad() + input.preferredHeight(font())
                && x >= pad() + rowWidth() - headerHeight()) {
            input.value(""); setScrollOffset(0); dirty(); return true;
        }
        if (editing() && input.mousePressed(x, y, button)) return true;
        int controls = view == View.CONTACT_CREATE ? contentViewHeight() - headerHeight() - pad() : pad() + inputHeight();
        if (y >= controls && y < controls + headerHeight()) {
            clickControls(x - pad());
            return true;
        }
        if (supportsCreateGreeting() && pending == null && y >= createGreetingY()
                && y < createGreetingY() + headerHeight()
                && createGreetingY() + headerHeight() <= (view == View.CONTACT_CREATE ? controls : contentViewHeight())) {
            createGreeting = !createGreeting;
            dirty();
            return true;
        }
        if (y < rowsTop() || y >= (view == View.CONTACT_CREATE ? controls : contentViewHeight())) return false;
        if (view == View.SCHEDULING && clickScheduleControl(x, y, button)) return true;
        int offset = logicalY(y) - rowsTop();
        if (offset < 0) return false;
        int row = offset / rowHeight();
        if (ChatPage.modern() && view == View.GROUPS && offset % rowHeight() >= rowHeight() - PhoneText.px(3)) return false;
        if (view == View.GROUPS) {
            var visible = visibleGroups();
            if (row < visible.size()) {
                Group selectedGroup = visible.get(row);
                if (forwardPost != null) {
                    forwardTo(selectedGroup);
                } else if (traceQuery != null) {
                    PhoneOverlay.pushPage(new GroupTracePage(selectedGroup.id(),selectedGroup,traceQuery));
                } else if (repairTopic != null) {
                    if (assistantPicker && AskAiPage.inlineEnabled())
                        PhoneOverlay.pushPage(AskAiPage.diagnose(selectedGroup.id(),repairTopic));
                    else PhoneOverlay.pushPage(new GroupRepairPage(selectedGroup.id(),selectedGroup,repairTopic));
                } else if (guideRequest != null) {
                    if (guideRequest.item() == SettingsGuide.PAYER) GroupPlanPage.openModel(selectedGroup);
                    else if (guideRequest.value() == null || guideRequest.budget() == null) PhoneOverlay.pushPage(new GroupBudgetPage(selectedGroup.id()));
                    else PhoneOverlay.pushPage(new GroupBudgetPage(selectedGroup.id(),guideRequest,selectedGroup.name()));
                } else if (quickSetupQuestion != null) {
                    PhoneOverlay.pushPage(AskAiPage.forGroup(selectedGroup.id().toString(), quickSetupQuestion));
                } else if (selectForScheduling) {
                    if (managementPicker && supportsOptions()) PhoneOverlay.pushPage(new GroupChatPage(View.MEMBERS, selectedGroup));
                    else openScheduling(selectedGroup);
                } else {
                    PhoneOverlay.pushPage(chat(selectedGroup));
                }
            } else if (more && row == visible.size() && forwardAttempt == null) loadGroups();
        } else if (picker()) {
            var visible = visibleCandidates();
            if (row < visible.size()) toggle(visible.get(row).actor());
            else if (more && row == visible.size() && System.nanoTime() - nextCandidates >= 0) loadCandidates();
        } else if (view == View.SCHEDULING) {
            if (GroupOutingPage.available()) {
                if (row == 0) {
                    if (idle()) PhoneOverlay.pushPage(new GroupOutingPage(group));
                    return true;
                }
                row--;
            }
            if (row < historyRows()) {
                clickHistory(row, x - pad());
                return true;
            }
            row -= historyRows();
            if (row < autonomyRows()) {
                clickAutonomy(row, x - pad());
                return true;
            }
            row -= autonomyRows();
            if (row < textProfileRows()) {
                clickTextProfile(row, x - pad());
                return true;
            }
            row -= textProfileRows();
            var ordinary = schedulingParticipationRows();
            if (row < ordinary.size()) {
                var entry = ordinary.get(row);
                if (entry.checked() == null && entry.click() != null) entry.click().run();
                dirty();
                return true;
            }
            row -= ordinary.size();
            int legacyRows = legacySchedulingRows();
            if (row >= legacyRows) {
                int afterLegacy = row - legacyRows;
                if (afterLegacy < HIGH_BUDGET_ROWS) return true;
                int cadenceRow = afterLegacy - HIGH_BUDGET_ROWS;
                if (cadenceRow < cadenceRows()) {
                    if (cadenceRow == 3) editCadence();
                    if (cadenceRow == 4 && cadenceSnapshot != null
                            && cadenceSnapshot.source() == GroupAutonomyPayloads.CadenceSource.GROUP) {
                        sendCadence(cadenceSnapshot, null);
                    }
                    if (cadenceRow == 5) sendCadence(null, null);
                    return true;
                }
                int sourceRow = cadenceRow - cadenceRows();
                if (sourceRow < SPONSOR_SOURCE_ROWS) {
                    if (sourceRow == SPONSOR_SOURCE_ROWS - 1 && canOpenSponsorConfiguration())
                        GroupPlanPage.openModel(group);
                    return true;
                }
                int idleRow = sourceRow - SPONSOR_SOURCE_ROWS;
                if (idleRow < idleQuotaRows()) {
                    clickIdleQuota(idleRow, x - pad());
                    return true;
                }
                int waitPolicyRow = idleRow - idleQuotaRows();
                var waitRows = waitPolicyRows();
                if (waitPolicyRow == waitRows.size()) {
                    if (idle()) PhoneOverlay.pushPage(new GroupMediaOutletPage(group.id(), session));
                    return true;
                }
                if (waitPolicyRow == waitRows.size() + 1) {
                    if (groupSettingsAvailable()) {
                        PhoneOverlay.pushPage(AskAiPage.forGroup(group.id().toString()));
                    }
                    return true;
                }
                if (waitPolicyRow > waitRows.size()) return false;
                var click = waitRows.get(waitPolicyRow).click();
                if (click != null) click.run();
                return true;
            }
        }
        return true;
    }

    private boolean clickDemoMedia(double x, double y, int button, int action) {
        if (button != GLFW.GLFW_MOUSE_BUTTON_LEFT || action != GLFW.GLFW_PRESS) return false;
        if (media.viewing()) {
            if (y >= contentViewHeight() - rowHeight()) media.closeViewer();
            return true;
        }
        if (!inHistory(y)) return false;
        int top = firstBubbleY(contentViewHeight());
        for (var row : bubbles()) {
            var message = row.message();
            int imageY = top + headerHeight(row) + imageOffset(row);
            if (media.hitImage(message, x, y - imageY, width(), message.sender().id().equals(demo.self()))) {
                media.open(message);
                return true;
            }
            top += bubbleRowHeight(row);
            if (top > y) break;
        }
        return false;
    }

    private void clickControls(double x) {
        switch (view) {
            case GROUPS -> {
                if (forwardAttempt != null) return;
                if (forwardPost == null && !selectForScheduling && x < rowWidth() / 2) PhoneOverlay.pushPage(new GroupChatPage(View.CREATE, null));
                else reloadGroups();
            }
            case CREATE, ADD_MAIDS, INVITE -> {
                if (!canCommit()) return;
                boolean create = view == View.CREATE;
                request(create ? Action.CREATE : view == View.INVITE ? Action.INVITE : Action.ADD_MAIDS,
                        create ? null : group.id(), 0,
                        create ? input.value().strip() : "", List.copyOf(selected), true);
            }
            case CONTACT_CREATE -> {
                if (canCommit()) request(Action.CREATE_FROM_CONTACTS, null, 0, "", List.copyOf(selected), true);
            }
            case NEARBY -> {
                if (!canCommit()) return;
                Action action = roomExpires != 0 ? Action.NEARBY_FINISH
                        : x < rowWidth() / 2 ? Action.NEARBY_OPEN : Action.NEARBY_JOIN;
                request(action, null, 0, input.value(), List.of(), true);
            }
            case SCHEDULING -> {
                if (!canEditScheduling() || x < rowWidth() / 2) {
                    loadScheduling();
                } else if (canSaveScheduling()) {
                    send(new Request(UUID.randomUUID(), Action.UPDATE_SCHEDULING, group.id(), 0, "", List.of(),
                            savedScheduling, draftScheduling));
                }
            }
            case CHAT, MEMBERS -> { }
        }
    }

    private void toggleLegacyOpening() {
        var settings = draftScheduling;
        draftScheduling = new Scheduling(!settings.opening(), settings.playerRounds(), settings.autonomousRounds());
        status = "";
    }

    private void setLegacyRounds(boolean forPlayer, int rounds) {
        var settings = draftScheduling;
        if (settings == null || !canEditScheduling() || !idle()) return;
        draftScheduling = new Scheduling(settings.opening(), forPlayer ? rounds : settings.playerRounds(),
                forPlayer ? settings.autonomousRounds() : rounds);
        status = "";
    }

    private void drawLegacyRounds(GuiGraphics g, int x, int y, int top, PhoneDropdown menu, int value,
                                  String key, boolean editable) {
        String[] options = java.util.stream.IntStream.rangeClosed(0, GroupChat.MAX_ROUNDS)
                .mapToObj(rounds -> tr(key, rounds)).toArray(String[]::new);
        menu.options(options).selected(value);
        menu.setEnabled(editable);
        drawScheduleRow(g, x, y, top, new OrdinaryRow("", null, null, menu));
    }

    private void drawScheduleRow(GuiGraphics g, int x, int y, int top, OrdinaryRow row) {
        if (row.menu() != null) {
            var menu = row.menu();
            menu.bounds(pad(), top, rowWidth(), rowHeight());
            menu.colors(colors().cardBg(), menu.enabled() ? colors().textPrimary() : colors().textMuted(),
                    colors().cardBg(), colors().accentSoft());
            if (!menu.enabled() && menu.expanded()) menu.setExpanded(false).finishExpansion();
            scheduleMenus.add(menu);
            if (!menu.expanded() && !menu.animating()) menu.render(g, x - pad(), y);
        } else if (row.checked() != null) {
            drawScheduleSwitchAbsolute(g, row.text(), x, y + top, row.checked(), row.click() != null);
            if (row.click() != null) scheduleSwitches.add(new ScheduleSwitch(pad() + scheduleSwitchLeft(),
                    top + (rowHeight() - scheduleSwitch.preferredHeight(font())) / 2,
                    scheduleSwitch.preferredWidth(font()), scheduleSwitch.preferredHeight(font()), row.click()));
        } else if (row.click() == null) {
            label(g, row.text(), x, y + top, rowWidth(), rowHeight());
        } else {
            button(g, row.text(), x, y + top, rowWidth(), true);
        }
    }

    private int scheduleSwitchLeft() {
        return rowWidth() - pad() - scheduleSwitch.preferredWidth(font());
    }

    private void drawScheduleSwitchAbsolute(GuiGraphics g, String text, int x, int y, boolean checked) {
        drawScheduleSwitchAbsolute(g, text, x, y, checked, true);
    }

    private void drawScheduleSwitchAbsolute(GuiGraphics g, String text, int x, int y, boolean checked, boolean enabled) {
        int height = scheduleSwitch.preferredHeight(font());
        int left = scheduleSwitchLeft();
        label(g, text, x, y, left - pad(), rowHeight());
        scheduleSwitch.setValue(checked);
        scheduleSwitch.colors(enabled ? colors().accent() : colors().textMuted(), colors().neutralBg());
        scheduleSwitch.bounds(left, (rowHeight() - height) / 2, scheduleSwitch.preferredWidth(font()), height);
        scheduleSwitch.render(g, x, y);
    }

    private boolean clickScheduleControl(double x, double y, int button) {
        for (var menu : scheduleMenus) {
            if (!menu.expanded()) continue;
            if (!menu.mousePressed(x, y, button)) menu.setExpanded(false);
            dirty();
            return true;
        }
        for (var menu : scheduleMenus) {
            if (menu.mousePressed(x, y, button)) {
                dirty();
                return true;
            }
        }
        for (var toggle : scheduleSwitches) {
            if (hit(toggle.x(), toggle.y(), toggle.width(), toggle.height(), x, y)) {
                toggle.click().run();
                dirty();
                return true;
            }
        }
        return false;
    }

    private boolean groupSettingsAvailable() {
        return current() && !removed && (savedScheduling != null || textSnapshot != null
                || ordinarySnapshot != null || highSnapshot != null || autonomySnapshot != null
                || historySnapshot != null || cadenceSnapshot != null || idleRoster != null
                || idleQuotaSnapshot != null || waitPolicySnapshot != null);
    }

    private String groupSettingsSummary() {
        var facts = new ArrayList<String>();
        facts.add(tr("advanced_page.group", group.name()));
        boolean legacy = showsLegacyGroupControls();
        boolean smart = smartGroupControls();
        if (savedScheduling != null) {
            facts.add(tr("scheduling_opening", tr(savedScheduling.opening() ? "scheduling_on" : "scheduling_off")));
            if (legacy) facts.add(tr("scheduling_autonomous_rounds", savedScheduling.autonomousRounds()));
        }
        if (textSnapshot != null && legacy) {
            facts.add(tr("text_profile_n", textSnapshot.profile().participants(), GroupChat.MAX_MEMBERS));
            facts.add(tr("text_profile_r", textSnapshot.profile().repliesPerParticipant()));
        }
        if (ordinarySnapshot != null) {
            facts.add(ordinarySnapshot.mode() == OrdinaryMode.SMART ? tr("ordinary_page.smart_limits")
                    : tr("ordinary_applied", ordinaryModeName(ordinarySnapshot.mode()), ordinarySnapshot.capacity()));
        }
        if (smart) facts.add(tr("continuation_page.smart_help"));
        if (highSnapshot != null && legacy) {
            facts.add(tr("directory.continuation") + " " + tr(highSnapshot.effective() ? "high_effective"
                    : highSnapshot.enabled() ? "high_limited" : "high_off"));
        }
        if (autonomySnapshot != null) {
            var profile = autonomySnapshot.profile();
            facts.add(tr("autonomy_idle", profile.openingIdleSeconds()));
            facts.add(autonomyGreeting(profile));
        }
        if (idleRoster != null) facts.add(tr("idle_roster_applied", ordinaryModeName(idleRoster.mode())));
        if (waitPolicySnapshot != null && legacy) facts.add(continuationPolicyName(waitPolicySnapshot.policy()));
        if (cadenceSnapshot != null && (smart || legacy)) {
            facts.add(tr(smart ? "advanced_page.smart_interval" : "advanced_page.saved_interval", cadenceSnapshot.seconds()));
        }
        if (legacy && idleQuotaSnapshot != null && idleQuotaSnapshot.profile() != null) {
            var profile = idleQuotaSnapshot.profile();
            facts.add(tr("advanced_page.saved_opening_count", profile.participants(), profile.repliesPerParticipant()));
        }
        if (historySnapshot != null) {
            var history = historySnapshot.profile();
            facts.add(tr("advanced_page.saved_history", history.compressionTokens() == 0
                    ? tr("history_auto") : tr("advanced_page.size_value", history.compressionTokens()), history.recentMessages()));
        }
        return String.join("\n", facts);
    }

    private void toggle(Actor actor) {
        int occupied = group == null ? 1 : group.members().size();
        if (!selected.remove(actor) && occupied + selected.size() < GroupChat.MAX_MEMBERS) selected.add(actor);
        dirty();
    }

    private static void dirty() { PhoneScreenTarget.markDirty(); }
}
