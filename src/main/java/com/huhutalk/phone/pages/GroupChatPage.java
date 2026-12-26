package com.huhutalk.phone.pages;

import com.huhutalk.common.chat.ConversationArchive;
import com.huhutalk.common.chat.ConversationArchive.Direction;
import com.huhutalk.network.ConversationTimelinePayloads.GroupWindow;
import com.huhutalk.api.phone.ui.PhoneList;
import com.huhutalk.api.phone.ui.PhonePage;
import com.huhutalk.client.chat.GroupDialoguePaymentClient;
import com.huhutalk.api.phone.ui.PhoneShapes;
import com.huhutalk.api.phone.ui.PhoneText;
import com.huhutalk.api.phone.ui.PhoneTextInput;
import com.huhutalk.api.phone.ui.PhoneTextEditable;
import com.huhutalk.client.theme.ThemeManager;
import com.huhutalk.client.chat.GroupInboxClient;
import com.huhutalk.client.chat.GroupMediaClient;
import com.huhutalk.client.network.ServerFeatureClient;
import com.huhutalk.client.voice.PlayerVoiceRecorder;
import com.huhutalk.client.settings.HuhuTalkClientSettings;
import com.huhutalk.common.chat.GroupChat;
import com.huhutalk.common.chat.GroupChat.Actor;
import com.huhutalk.common.chat.GroupChat.Group;
import com.huhutalk.common.chat.GroupChat.Member;
import com.huhutalk.common.chat.GroupChat.Message;
import com.huhutalk.common.chat.GroupChat.MessageType;
import com.huhutalk.common.space.SpaceSubject;
import com.huhutalk.init.HuhuTalkSounds;
import com.huhutalk.network.GroupChatPayloads.*;
import com.huhutalk.network.transport.PacketDistributor;
import com.huhutalk.phone.PhoneOverlay;
import com.huhutalk.phone.PhoneTextCaptureScreen;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.TreeMap;
import java.util.UUID;
import com.huhutalk.network.GroupItemPayloads;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.player.Player;
import org.lwjgl.glfw.GLFW;
import com.huhutalk.core.social.AutonomyService;

public final class GroupChatPage extends PhonePage {
    static void openMembers(Group group) {
        PhoneOverlay.pushPage(new GroupChatPage(Mode.MEMBERS, group));
    }

    static void openAdvancedScheduling(Group group) {
        var session = Minecraft.getInstance().getConnection();
        boolean supported = GroupDiagnostics.supported(
                com.huhutalk.client.social.SocialSettingsClient.Session.current());
        var home = new GroupSchedulingHomePage(group, session);
        home.sections(List.of(
                new GroupSchedulingHomePage.Section("arrangement", List.of(
                        new GroupSchedulingHomePage.Entry("ordinary", supported
                            ? () -> openSchedulingForm(group, GroupSchedulingPage.Form.ORDINARY) : null),
                        new GroupSchedulingHomePage.Entry("opening", supported
                            ? () -> openSchedulingForm(group, GroupSchedulingPage.Form.OPENING) : null))),
                new GroupSchedulingHomePage.Section("conversation", List.of(
                        new GroupSchedulingHomePage.Entry("continuation", supported
                            ? () -> openSchedulingForm(group, GroupSchedulingPage.Form.CONTINUATION) : null),
                        new GroupSchedulingHomePage.Entry("history", supported
                                ? () -> openSchedulingForm(group, GroupSchedulingPage.Form.HISTORY) : null))),
                new GroupSchedulingHomePage.Section("other", List.of(
                        new GroupSchedulingHomePage.Entry("payment",
                                GroupDialoguePaymentClient.available(session) && GroupDialoguePaymentClient.secure(session)
                                        ? home::openPayment : null,
                                GroupDialoguePaymentClient.available(session)
                                        ? "payment.help.insecure" : "payment.help.outdated")
                                .withValue(home::sponsorValue),
                        new GroupSchedulingHomePage.Entry("sharing", supported
                                ? () -> PhoneOverlay.pushPage(new GroupMediaOutletPage(group.id(), session)) : null),
                        new GroupSchedulingHomePage.Entry("outing", GroupOutingPage.available()
                                ? () -> PhoneOverlay.pushPage(new GroupOutingPage(group)) : null),
                        new GroupSchedulingHomePage.Entry("ask", supported
                                ? () -> PhoneOverlay.pushPage(AskAiPage.forGroup(group, "")) : null))),
                new GroupSchedulingHomePage.Section("members", List.of(
                        new GroupSchedulingHomePage.Entry("member_list", () -> openMembers(group))))));
        PhoneOverlay.pushPage(home);
    }

    private static void openSchedulingForm(Group group, GroupSchedulingPage.Form form) {
        PhoneOverlay.pushPage(new GroupSchedulingPage(group, form));
    }

    static void openBudgetOpening(Group group) {
        openSchedulingForm(group, GroupSchedulingPage.Form.OPENING);
    }

    public static void tickSchedulingDirectory() {
        if (PhoneOverlay.getCurrentPage() instanceof GroupDialoguePaymentPage payment) payment.tickReadRetry();
        if (PhoneOverlay.getCurrentPage() instanceof GroupBudgetPage budget) budget.tick();
        GroupSchedulingHomePage.tickVisible();
    }

    private enum Mode { INBOX, CHAT, MEMBERS, NEARBY }

    static GroupChatPage creation(boolean nearby) {
        var page = new GroupChatPage(nearby ? Mode.NEARBY : Mode.MEMBERS, null);
        page.contacts = !nearby;
        return page;
    }

    private boolean contacts;
    private long roomExpires;
    private String roomCode = "";
    private boolean createGreeting;
    private Request retryCreation;
    private boolean retryGreeting;
    private long retryStarted;
    private String submittedRoomCode = "";

    private record Row(String title, String text, Group group, Member member, Message message) {}

    private static final Row AUTONOMY_ROW = new Row("", "", null, null, null);
    private AutonomyService.State autonomyState;

    private static final HashMap<UUID, Long> observedSequences = new HashMap<>();
    private static ClientPacketListener noticeConnection;
    private static UUID pendingOuterNotice;

    private final Mode mode;
    private Group group;
    final PhoneGoalControls goalControls = new PhoneGoalControls();

    static String tr(String key, Object... args) {
        return com.huhutalk.api.phone.ui.PhoneText.tr("gui.huhutalk.group_chat." + key, args);
    }

    void tickGoalControls() {
        if (mode == Mode.CHAT && !removed) goalControls.tick(group.id(), "");
        else goalControls.reset();
        if (mode == Mode.CHAT && demoGroup == null) updateAutonomyNotice();
        if (contacts && more && pending == null && feedback.isEmpty() && !candidateStalled
                && System.nanoTime() - nextCandidates >= 0) requestCandidates();
    }
    private final List<Row> rows = new ArrayList<>();
    private final IdentityHashMap<Row, GroupChatMediaLayout> mediaLayouts = new IdentityHashMap<>();
    private final IdentityHashMap<Row, ChatPage.TextBubbleMetrics> textBubbles = new IdentityHashMap<>();
    private record TextLayoutKey(Font font, int width, float scale, boolean modern, String language) {}
    private TextLayoutKey textLayoutKey;
    private final GroupItemPreviews itemPreviews = new GroupItemPreviews();
    private ClientPacketListener itemSession;
    private UUID itemGroup;
    private int chatViewportTop;
    private int chatViewportBottom;
    private final TreeMap<Long, Message> messages = new TreeMap<>();
    private final GroupChatPlayback playback = new GroupChatPlayback();
    private boolean historyLoaded;
    private final ConversationTimeline timeline = new ConversationTimeline();
    private Direction retryWindow;
    private boolean retryResume;
    private boolean itemSentWhileCovered;
    private boolean resumeRequested;
    private long coveredLatest = Long.MAX_VALUE;
    private final net.minecraft.client.multiplayer.ClientPacketListener chatConnection =
            Minecraft.getInstance().getConnection();
    private ConversationArchive.Row anchor;
    private boolean centerAnchor;
    private ConversationArchive.Quote draftQuote;
    private ConversationArchive.Quote submittedQuote;
    private ClientPacketListener quoteConnection;
    private GroupChatPage composer;

    static GroupChatPage openAt(Group group, ConversationArchive.Row anchor) {
        var page = new GroupChatPage(Mode.CHAT, group);
        page.anchor = anchor;
        return page;
    }

    private ConversationArchive.Quote currentQuote() {
        return !removed && ConversationArchivePage.available()
                && quoteConnection == Minecraft.getInstance().getConnection() ? draftQuote : null;
    }

    private void openArchive() {
        var scope = new ConversationArchive.Scope(ConversationArchive.Kind.GROUP, group.id().toString());
        var owner = mode == Mode.CHAT ? this : composer;
        var entry = this;
        PhoneOverlay.pushPage(new ConversationArchivePage(scope, group.name(), owner == null ? null : quote -> {
            PhoneOverlay.popPage();
            if (PhoneOverlay.getCurrentPage() != entry) return;
            if (entry != owner) PhoneOverlay.popPage();
            if (PhoneOverlay.getCurrentPage() != owner || owner.removed
                    || !owner.group.id().toString().equals(scope.id())) return;
            owner.draftQuote = quote;
            owner.quoteConnection = Minecraft.getInstance().getConnection();
        }));
    }

    private void loadWindow(Direction direction) {
        loadWindow(direction, false);
    }

    private boolean activeGroup(UUID id) {
        var minecraft = Minecraft.getInstance();
        return PhoneOverlay.isVisible() && PhoneOverlay.getCurrentPage() == this
                && chatConnection != null && chatConnection == minecraft.getConnection()
                && !removed && group.id().equals(id) && minecraft.player != null
                && group.member(Actor.player(minecraft.player.getUUID())) != null;
    }

    private long inboxLatest() {
        var summary = GroupInboxClient.row(group.id());
        return summary == null || summary.latest() == null ? 0 : summary.latest().sequence();
    }

    private void loadWindow(Direction direction, boolean resume) {
        long sequence = direction == Direction.AROUND ? anchor.sequence() : messages.isEmpty() || direction == Direction.LATEST ? 0
                : direction == Direction.OLDER ? messages.firstKey() : messages.lastKey();
        var id = group.id();
        timeline.request(new ConversationArchive.Scope(ConversationArchive.Kind.GROUP, id.toString()),
                direction, sequence, direction == Direction.AROUND ? anchor.id() : null, result -> {
                    if (!activeGroup(id)) return;
                    if (resume) {
                        resumeRequested = false;
                        itemSentWhileCovered = false;
                    }
                    if (!(result.data() instanceof GroupWindow data) || !data.group().id().equals(id)) {
                        retryWindow = direction;
                        retryResume = resume;
                        feedback = direction == Direction.AROUND ? ConversationArchivePage.tr("unavailable")
                                : PhoneText.tr("gui.huhutalk.timeline.retry");
                        return;
                    }
                    retryWindow = null;
                    retryResume = false;
                    feedback = "";
                    if (resume && !messages.isEmpty()) {
                        applyResumedWindow(data);
                        return;
                    }
                    chatPop.reset();
                    int oldHeight = list.totalHeight();
                    int oldOffset = list.scrollOffset();
                    int oldOrigin = list.itemY(0) + oldOffset;
                    group = data.group();
                    if (direction == Direction.LATEST) messages.clear();
                    for (var message : data.window().rows()) {
                        if (message.sequence() > cleared) messages.put(message.sequence(), message);
                    }
                    timeline.update(data.window(), direction);
                    more = timeline.older;
                    historyLoaded = true;
                    rebuildMessages();
                    if (direction == Direction.OLDER) {
                        int newOrigin = list.itemY(0) + list.scrollOffset();
                        list.setScrollOffset(oldOffset + list.totalHeight() - oldHeight + newOrigin - oldOrigin);
                    }
                    if (direction == Direction.LATEST) scrollToLatest = true;
                    if (direction == Direction.AROUND) centerAnchor = true;
                });
    }

    private void applyResumedWindow(GroupWindow data) {
        group = data.group();
        var incoming = data.window().rows();
        long tail = messages.lastKey();
        if (incoming.isEmpty() || incoming.get(incoming.size() - 1).sequence() < tail) return;
        boolean follow = anchor == null && !timeline.newer
                && (scrollToLatest || list.scrollOffset() >= list.maxScroll());
        boolean connected = incoming.get(0).sequence() <= tail;
        if (!connected && !follow) {
            timeline.newer = true;
            return;
        }
        int offset = list.scrollOffset();
        int origin = list.itemY(0) + offset;
        if (!connected) {
            messages.clear();
            more = timeline.older = data.window().older();
        }
        for (var message : incoming) {
            if (message.sequence() > cleared && (message.sequence() > tail || messages.containsKey(message.sequence()))) {
                messages.put(message.sequence(), message);
            }
        }
        timeline.newer = data.window().newer();
        rebuildMessages();
        if (follow) scrollToLatest = true;
        else list.setScrollOffset(offset + list.itemY(0) + list.scrollOffset() - origin);
    }

    private boolean revealSound;
    private final LinkedHashSet<Actor> selected = new LinkedHashSet<>();
    private final PhoneTextInput input = new PhoneTextInput();
    private UUID pending;
    private Action pendingAction;
    private long pendingUntil;
    private long candidateCursor;
    private long nextCandidates;
    private boolean candidateStalled;
    private long marked;
    private long cleared;
    private boolean more;
    private final ChatPop chatPop = new ChatPop();
    private boolean scrollToLatest;
    private boolean removed;
    private String feedback = "";
    private final GroupChatMedia media;
    private final PlayerVoiceRecorder recorder;
    private ChatPage.VoiceSource voiceSource;
    private boolean voiceReleased;
    private byte[] capturedVoice;
    private long voiceGeneration;
    private final ChatPage extensions;
    private final SpaceForwardBubble forwardBubbles = new SpaceForwardBubble();
    private int mediaClipTop;
    private int mediaClipBottom;
    private DemoSpacePages demoOwner;
    private com.huhutalk.client.space.DemoGroupSource.View demoGroup;
    private int demoRows;
    private boolean schedulingPicker;

    private GroupChatPage(Mode mode, Group group) {
        this.mode = mode;
        this.group = group;
        this.media = mode == Mode.CHAT ? new GroupChatMedia(this, group.id()) : null;
        this.recorder = mode == Mode.CHAT ? new PlayerVoiceRecorder() : null;
        this.extensions = mode == Mode.CHAT ? new ChatPage(this) : null;
    }

    GroupChatPage(DemoSpacePages owner, com.huhutalk.client.space.DemoGroupSource.View group) {
        mode = Mode.CHAT;
        this.group = null;
        demoOwner = owner;
        demoGroup = group;
        media = new GroupChatMedia(this, group.definition().id(), group::image);
        recorder = null;
        extensions = null;
        owner.ownGroupMedia(media);
    }

    public boolean belongsTo(DemoSpacePages owner) { return demoOwner == owner; }

    boolean showsDemo(DemoSpacePages owner, com.huhutalk.client.space.DemoGroupSource.View group) {
        return demoOwner == owner && demoGroup == group;
    }

    public static GroupChatPage inbox() {
        return new GroupChatPage(Mode.INBOX, null);
    }

    public static void openSchedulingPicker() {
        var picker = inbox();
        picker.schedulingPicker = true;
        PhoneOverlay.pushPage(picker);
    }

    @Override protected String title() {
        if (demoGroup != null) return demoGroup.definition().title();
        if (mode == Mode.NEARBY) return tr("nearby");
        if (detail()) return switch (detailView) {
            case MEMBERS -> tr("detail.members");
            case INVITE -> label("invite");
            default -> label("details");
        };
        if (mode == Mode.MEMBERS) return contacts ? tr("create") : label(group == null ? "new" : "details");
        return group == null ? label("title") : group.name();
    }

    boolean settingsText() { return mode == Mode.MEMBERS || mode == Mode.INBOX || schedulingPicker; }

    @Override protected int pageBackground() {
        if (settingsText() && ChatPage.modern()) return ModernProfile.background();
        return mode == Mode.MEMBERS ? colors().pageBgList() : super.pageBackground();
    }

    @Override protected int topBarHeight() {
        return mode == Mode.CHAT && ChatPage.modern()
                ? Math.min(Math.max(1, height() / 5), Math.max(PhoneText.px(32), topBarLineHeight() + PhoneText.px(20))) : super.topBarHeight();
    }

    private int navActionWidth() { return Math.min(bar(), Math.max(0, width() - PhoneText.px(27))); }

    private int navAvatarSize() {
        return net.minecraft.util.Mth.clamp(PhoneText.px(20), 14, 24);
    }

    private ChatNavLayout modernChatNav(int width, int action) {
        int avatar = navAvatarSize();
        int portrait = demoGroup == null && avatar <= topBarHeight()
                ? ChatNavLayout.portraitSpace(width, avatar, PhoneText.px(142), PhoneText.px(7)) : 0;
        return new ChatNavLayout(width, PhoneText.px(27), action, action > 0, false, portrait);
    }

    @Override protected void renderTopBar(GuiGraphics g, int x, int y, int w) {
        if (mode != Mode.CHAT) { super.renderTopBar(g, x, y, w); return; }
        int action = demoGroup == null && !removed ? navActionWidth() : 0;
        if (ChatPage.modern()) {
            int avatar = navAvatarSize();
            var nav = modernChatNav(w, action);
            int count = demoGroup == null ? group.members().size() : demoGroup.definition().memberIds().size();
            String status = tr("member_count", count);
            float scale = Math.min(PhoneText.scale(.76f), (float) topBarHeight() / font().lineHeight);
            if (PhoneText.width(font(), status, scale) > nav.textWidth()) {
                status = tr("member_count_short", count);
            }
            ChatPage.drawModernNav(g, font(), x, y, topBarHeight(), title(), status, nav);
            if (nav.portraitWidth() > 0) {
                GroupAvatar.draw(g, group, x + nav.back, y + (topBarHeight() - avatar) / 2, avatar, colors().cardBg());
            }
        } else {
            super.renderTopBar(g, x, y, w - action);
            if (action > 0) {
                g.fill(x + w - action, y, x + w, y + topBarHeight(), topBarBackground());
                PhoneText.drawCenteredIn(g, font(), "⚙", x + w - action, y, action, topBarHeight(), colors().topBarText(), PhoneText.scale(1.0f));
            }
        }
    }

    @Override protected boolean onTopBarClick(double x, double y, int button, int action) {
        if (mode != Mode.CHAT) return false;
        if (button != GLFW.GLFW_MOUSE_BUTTON_LEFT || action != GLFW.GLFW_PRESS) return true;
        int right = demoGroup == null && !removed ? navActionWidth() : 0;
        var nav = ChatPage.modern() ? modernChatNav(width(), right) : null;
        if (nav != null ? nav.actionAt(x) : right > 0 && x >= width() - right && x < width()) {
            var settings = new GroupChatPage(Mode.MEMBERS, group);
            settings.composer = this;
            PhoneOverlay.pushPage(settings);
        } else {
            int back = Math.min(BACK_HIT_WIDTH, (width() - right) / 2);
            if (nav != null ? nav.backAt(x) : x >= 0 && x < back) onBack();
        }
        return true;
    }

    private boolean showOlderHint() {
        return !removed && historyLoaded && more && feedback.isEmpty()
                && (list.scrollOffset() == 0 || list.maxScroll() == 0);
    }

    private String chatHint() {
        if (removed) return feedback;
        if (retryWindow != null) return PhoneText.tr("gui.huhutalk.timeline.retry_short");
        if (!feedback.isEmpty()) return feedback;
        if (showOlderHint()) return label("older");
        return "";
    }

    static String label(String key) {
        return PhoneText.tr("gui.huhutalk.forge_groups." + key);
    }

    private int bar() {
        if (mode != Mode.CHAT) return PhoneText.px(24);
        return Math.max(1, Math.min(PhoneText.px(13), contentViewHeight() / 5));
    }

    private record ChatDock(GroupChatLayout.Dock dock, GroupChatComposerLayout field, List<String> lines, int rows,
                            ChatQuoteDock quoteDock, ConversationArchive.Quote quote, int hintHeight) {
        int messageBottom() { return dock.goalY() - quoteDock.height(); }
    }

    private String wrappedDraft;
    private int wrappedWidth;
    private List<String> draftLines;
    private final GroupMentionDraft mentions = new GroupMentionDraft();
    private final GroupMentionEditBox.Clipboard mentionClipboard = new GroupMentionEditBox.Clipboard();
    private int mentionStart = -1;
    private boolean mentionFromButton;
    private int mentionOffset;
    private GroupMentionDraft.Fragment submittedDraft;
    private GroupMentionDraft.Fragment acknowledgedDraft;
    private ConversationArchive.Quote acknowledgedQuote;


    private final PhoneTextEditable draftCapture = new PhoneTextEditable() {
        @Override public String value() { return input.value(); }
        @Override public int maxLengthValue() { return GroupChat.MAX_TEXT; }
        @Override public boolean focused() { return input.focused(); }
        @Override public void beginEdit() {
            input.maxLength(GroupChat.MAX_TEXT).beginEdit();
            mentions.beginEdit();
        }
        @Override public void updateEditingText(String text, int cursor) {
            input.updateEditingText(text, cursor);
            mentions.cursor(cursor);
            PhoneOverlay.requestRedraw();
        }
        @Override public void endEdit(boolean commit) {
            if (!input.focused()) return;
            input.endEdit(commit);
            mentions.endEdit(input.value(), commit);
            clearAcknowledgedDraft();
            PhoneOverlay.requestRedraw();
        }
    };

    private ChatDock chatDock(int width, int height) {
        syncMentionDraft();
        goalControls.rowHeightLimit(Math.max(1, (height / 5 - PhoneText.px(4)) / 2));
        int goals = removed ? 0 : goalControls.height();
        boolean modern = ChatPage.modern();
        var quote = removed ? null : currentQuote();
        int hint = chatHint().isEmpty() ? 0 : quote == null ? bar() : Math.min(bar(), Math.max(1, height / 8));
        int gap = PhoneText.px(5);
        int padding = PhoneText.px(modern ? 7 : 4);
        int fontHeight = font().lineHeight;
        float scale = PhoneText.scale(1.0f);
        int quoteBudget = extensions.groupPanelOpen()
                ? GroupChatComposerLayout.expandedQuoteBudget(width, height, hint, goals, gap, padding, fontHeight, scale)
                : height;
        var quoteDock = ChatQuoteDock.fit(width, height, quoteBudget, quote);
        int reserved = goals + quoteDock.height();
        var spacing = GroupChatComposerLayout.panelSpacing(width, height, hint, reserved, gap, padding,
                fontHeight, scale, !removed && extensions.groupPanelOpen(), extensions.preferredGroupBar(height));
        int extensionHeight = removed ? 0 : extensions.layoutGroupExtensions(height,
                GroupChatComposerLayout.extensionBudget(width, height, hint, reserved, spacing, fontHeight, scale));
        var field = GroupChatComposerLayout.fit(width, height, hint, reserved, extensionHeight,
                spacing, fontHeight, scale, modern);
        if (modern && demoGroup == null && !removed && !mentionChoices().isEmpty()) {
            field = field.withMentionSlot(PhoneText.px(26), Math.max(36, PhoneText.px(32)));
        }
        int wrapWidth = Math.max(1, (int) (field.textWidth() / field.scale()));
        if (!input.value().equals(wrappedDraft) || wrappedWidth != wrapWidth) {
            wrappedDraft = input.value();
            wrappedWidth = wrapWidth;
            draftLines = ChatPage.wrapToLines(font(), wrappedDraft, wrapWidth);
        }
        int rows = field.visibleRows(Math.max(draftLines.size(), imageVisionChoice() ? 2 : 1));
        var dock = GroupChatLayout.dock(height, field.fieldHeight(rows) + field.gap(), goals, extensionHeight);
        return new ChatDock(dock, field, draftLines, rows, quoteDock, quote, hint);
    }

    private GroupMentionDraft.Fragment draftSnapshot() {
        return mentions.copy(new GroupMentionDraft.Range(0, mentions.text().length()));
    }

    private void clearDraft() {
        input.value("");
        mentions.clear();
        mentionStart = -1;
    }

    private void clearSubmittedDraft() {
        submittedDraft = null;
        submittedQuote = null;
    }

    private void clearAcknowledgedDraft() {
        if (acknowledgedDraft == null || input.focused()) return;
        if (input.value().equals(acknowledgedDraft.text()) && draftSnapshot().equals(acknowledgedDraft)
                && java.util.Objects.equals(acknowledgedQuote, currentQuote())) {
            clearDraft();
            draftQuote = null;
        }
        acknowledgedDraft = null;
        acknowledgedQuote = null;
    }

    private boolean imageVisionChoice() {
        return extensions != null && extensions.hasGroupImage() && GroupMediaClient.available()
                && hasImageVisionRow() && ServerFeatureClient.imageVision();
    }

    private void sendSelectedImage(boolean vision) {
        if (!canSendDraft() || vision && !imageVisionChoice()) return;
        if (currentQuote() != null) {
            PhoneOverlay.showBubble(ConversationArchivePage.tr("text_only"));
            return;
        }
        syncMentionDraft();
        var draft = draftSnapshot();
        byte[] selection = extensions.groupImageSelection();
        imageSending = true;
        GroupMediaClient.send(group.id(), MessageType.IMAGE, input.value(), extensions.groupImage(), vision)
                .whenComplete((result, failure) -> {
                    imageSending = false;
                    if (failure == null) {
                        syncMentionDraft();
                        if (draft.equals(draftSnapshot())) clearDraft();
                        if (extensions.groupImageSelection() == selection) extensions.clearGroupImage();
                    } else if (PhoneOverlay.getCurrentPage() == this) {
                        groupMediaFailed();
                    }
                    PhoneOverlay.requestRedraw();
                });
    }

    private void sendDraft() {
        if (extensions != null && extensions.hasGroupImage()) {
            sendSelectedImage(false);
            return;
        }
        if (!canSendDraft()) return;
        syncMentionDraft();
        if (playback.flush()) rebuildMessages();
        var targets = mentions.mentions(group);
        var quote = currentQuote();
        if (targets.isEmpty() && quote == null && goalControls.typed(input.value())) {
            clearDraft();
            return;
        }
        Request request = GroupChatSend.request(UUID.randomUUID(), group.id(), input.value(), targets,
                quote == null ? null : quote.id());
        beginRequest(request);
        submittedDraft = draftSnapshot();
        submittedQuote = quote;
        PacketDistributor.sendToServer(request.payload());
    }

    private boolean hitsMentionButton(ChatDock chat, double x, double y) {
        return x >= chat.field().gap() && x < chat.field().left()
                && y >= chat.dock().inputY() && y < chat.dock().inputY() + chat.field().fieldHeight(chat.rows());
    }

    private void openMentionPicker(int cursor, boolean fromButton) {
        if (mentionChoices().isEmpty()) return;
        mentionFromButton = fromButton;
        mentionStart = cursor;
        mentionOffset = 0;
        PhoneOverlay.requestRedraw();
    }

    private int cursorAt(ChatDock chat, double x, double y) {
        var field = chat.field();
        int line = ChatPage.cursorIndexToLineCol(chat.lines(), mentions.cursor())[0];
        int start = Math.max(0, line - chat.rows() + 1);
        int row = net.minecraft.util.Mth.clamp(start + (int) Math.max(0,
                y - chat.dock().inputY() - field.padding()) / field.lineHeight(), start, start + chat.rows() - 1);
        int pixels = (int) Math.max(0, (x - field.left() - field.textPadding()) / field.scale());
        int column = font().plainSubstrByWidth(chat.lines().get(row), pixels).length();
        int position = ChatPage.lineColToCursorIndex(chat.lines(), row, column);
        return mentions.snap(position, position);
    }

    private void editDraft(ChatDock chat, double x, double y) {
        syncMentionDraft();
        mentions.cursor(cursorAt(chat, x, y));
        captureDraft();
    }

    private void captureDraft() {
        Minecraft.getInstance().setScreen(new PhoneTextCaptureScreen(draftCapture) {
            @Override protected GroupMentionEditBox createEditBox() {
                return new GroupMentionEditBox(font, mentions, mentionClipboard);
            }

            @Override protected int initialCursor() { return mentions.cursor(); }

            @Override public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
                if (keyCode == GLFW.GLFW_KEY_ESCAPE || keyCode == GLFW.GLFW_KEY_ENTER
                        || keyCode == GLFW.GLFW_KEY_KP_ENTER) {
                    finish(true);
                    if (keyCode != GLFW.GLFW_KEY_ESCAPE) sendDraft();
                    return true;
                }
                return super.keyPressed(keyCode, scanCode, modifiers);
            }

            @Override public boolean mouseClicked(double mouseX, double mouseY, int button) {
                if (button == GLFW.GLFW_MOUSE_BUTTON_LEFT) {
                    double localX = mouseX - PhoneOverlay.getPhoneX();
                    double localY = mouseY - PhoneOverlay.getPhoneY() - PhoneOverlay.getStatusBarHeight() - contentTop();
                    var layout = chatDock(width(), contentViewHeight());
                    var field = layout.field();
                    int top = layout.dock().inputY();
                    if (hitsComposerSend(layout, localX, localY)) {
                        finish(true);
                        sendComposerAt(layout, localY);
                        return true;
                    }
                    if (hitsMentionButton(layout, localX, localY)) {
                        finish(true);
                        openMentionPicker(mentions.cursor(), true);
                        return true;
                    }
                    if (localX >= field.left() && localX < field.left() + field.width()
                            && localY >= top && localY < top + field.fieldHeight(layout.rows())) {
                        moveCursor(cursorAt(layout, localX, localY));
                        return true;
                    }
                }
                return super.mouseClicked(mouseX, mouseY, button);
            }

            @Override public boolean charTyped(char character, int modifiers) {
                String before = input.value();
                boolean handled = super.charTyped(character, modifiers);
                int cursor = mentions.cursor();
                if (handled && (character == '@' || character == '＠') && !before.equals(input.value())
                        && cursor > 0 && input.value().charAt(cursor - 1) == character && !mentionChoices().isEmpty()) {
                    finish(true);
                    openMentionPicker(cursor - 1, false);
                }
                return handled;
            }
        });
    }

    private void syncMentionDraft() {
        if (mentions.text().equals(input.value())) return;
        mentions.clear();
        mentions.replace(new GroupMentionDraft.Range(0, 0), GroupMentionDraft.Fragment.plain(input.value()));
        mentionStart = -1;
    }

    private List<Member> mentionChoices() {
        var player = Minecraft.getInstance().player;
        if (group == null || player == null || removed) return List.of();
        var self = Actor.player(player.getUUID());
        return group.members().stream().filter(member -> !member.actor().equals(self)).toList();
    }

    private int mentionAvatarSize() {
        return net.minecraft.util.Mth.clamp(PhoneText.px(20), 14, 24);
    }

    private int mentionRowHeight() {
        return ChatPage.modern() ? Math.max(bar(), mentionAvatarSize() + PhoneText.px(9)) : bar();
    }

    private int mentionHeader(int composer) {
        return ChatPage.modern() && composer - bar() >= mentionRowHeight() + bar() * 2 + PhoneText.px(5) ? bar() : 0;
    }

    private int mentionRows(int composer) {
        return net.minecraft.util.Mth.clamp((composer - 2 * bar() - mentionHeader(composer)) / mentionRowHeight(), 1, 5);
    }

    private int mentionPickerTop(int composer, int count) {
        return composer - bar() - Math.min(mentionRows(composer), count) * mentionRowHeight();
    }

    private void scrollMentionPicker(double delta, int composer) {
        int max = Math.max(0, mentionChoices().size() - mentionRows(composer));
        mentionOffset = net.minecraft.util.Mth.clamp(mentionOffset - (int) Math.signum(delta), 0, max);
        PhoneOverlay.requestRedraw();
    }

    private void renderMentionPicker(GuiGraphics g, int x, int y, int composer) {
        var choices = mentionChoices();
        if (choices.isEmpty()) {
            mentionStart = -1;
            return;
        }
        int rows = Math.min(mentionRows(composer), choices.size());
        mentionOffset = net.minecraft.util.Mth.clamp(mentionOffset, 0, Math.max(0, choices.size() - rows));
        int top = mentionPickerTop(composer, choices.size());
        int left = x + PhoneText.px(5);
        if (ChatPage.modern()) {
            drawMentionSheet(g, left, y, composer, top, choices, rows);
            return;
        }
        g.fill(left, y + top, left + Math.max(1, width() - 2 * PhoneText.px(5)), y + composer, colors().cardBg());
        for (int row = 0; row < rows; row++) {
            fittedLabel(g, choices.get(mentionOffset + row).name(), left, y + top + row * bar(), width() - 2 * PhoneText.px(5), bar(), colors().accent(), rowScale());
        }
        int controls = y + top + rows * bar();
        int third = Math.max(1, width() - 2 * PhoneText.px(5)) / 3;
        mentionAction(g, left, controls, third, "↑", mentionOffset > 0);
        mentionAction(g, left + third, controls, third, Component.translatable("gui.cancel").getString(), true);
        mentionAction(g, left + third * 2, controls, Math.max(1, width() - 2 * PhoneText.px(5)) - third * 2, "↓", mentionOffset + rows < choices.size());
    }

    private void drawMentionSheet(GuiGraphics g, int left, int y, int composer, int top, List<Member> choices, int rows) {
        int w = Math.max(1, width() - 2 * PhoneText.px(5));
        int header = mentionHeader(composer);
        int h = mentionRowHeight();
        int inset = PhoneText.px(5);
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
            int size = mentionAvatarSize();
            int avatarX = left + inset;
            int nameX = avatarX + size + inset;
            int icon = Math.min(size, PhoneText.px(16));
            int right = left + w - inset;
            if (i != 0) g.fill(nameX, rowY, right, rowY + 1, 0xFFF0E8ED);
            int avatarY = cy - size / 2;
            drawActorAvatar(g, member.actor(), avatarX, avatarY, size, true);
            ModernInbox.line(g, member.name(), nameX, cy, right - nameX - icon - inset, .92f, ModernInbox.ink());
            PhoneShapes.fillRoundedRect(g, right - icon, cy - icon / 2, icon, icon, icon / 2, com.huhutalk.client.theme.ThemeManager.modern(0xFFF9E4EC));
            ModernProfile.center(g, "@", right - icon, cy, icon, .85f, ModernInbox.rose());
        }
        int controls = y + composer - bar();
        int third = w / 3;
        mentionAction(g, left, controls, third, "↑", mentionOffset > 0);
        mentionAction(g, left + third, controls, third, Component.translatable("gui.cancel").getString(), true);
        mentionAction(g, left + 2 * third, controls, w - 2 * third, "↓", mentionOffset + rows < choices.size());
    }

    private void drawActorAvatar(GuiGraphics g, Actor actor, int x, int y, int size, boolean round) {
        if (size <= 0) return;
        var subject = new SpaceSubject(actor.kind() == GroupChat.Kind.PLAYER
                ? SpaceSubject.Kind.PLAYER : SpaceSubject.Kind.MAID, actor.id().toString());
        if (actor.kind() == GroupChat.Kind.MAID
                && com.huhutalk.client.MaidAvatarManager.getOrLoadTexture(subject.id()) == null) {
            var member = group == null ? null : group.member(actor);
            String name = member == null ? "" : member.name().strip();
            String initial = name.isEmpty() ? "?" : name.substring(0, name.offsetByCodePoints(0, 1));
            int color = switch (Math.floorMod(actor.id().hashCode(), 5)) {
                case 0 -> 0xFF526B88;
                case 1 -> 0xFF716086;
                case 2 -> 0xFF8B535B;
                case 3 -> 0xFF4D7165;
                default -> 0xFF805E45;
            };
            PhoneShapes.fillRoundedRect(g, x, y, size, size, round ? size / 2 : 0, color);
            float scale = Math.min(1f, (size - 2f) / Math.max(font().lineHeight, font().width(initial)));
            PhoneText.drawCenteredIn(g, font(), initial, x, y, size, size, 0xFFFFFFFF, Math.max(.1f, scale));
            return;
        }
        if (round) {
            ModernInbox.round(g, x, y, size, () -> GroupAvatar.drawMemberPortrait(g, subject, x, y, size, colors().cardBg()));
        } else {
            GroupAvatar.drawMemberPortrait(g, subject, x, y, size, colors().cardBg());
        }
    }

    private void mentionAction(GuiGraphics g, int x, int y, int w, String text, boolean enabled) {
        int h = bar();
        int inset = Math.max(1, PhoneText.px(2));
        PhoneShapes.fillRoundedRect(g, x + inset, y + inset, w - inset * 2, h - inset * 2,
                Math.min(PhoneText.px(6), h / 3), enabled ? com.huhutalk.client.theme.ThemeManager.modern(0xFFF9E4EC) : 0xFFF3EFF1);
        float scale = Math.min(.85f, (w - inset * 3f) / Math.max(1, PhoneText.width(font(), text, PhoneText.scale(1f))));
        ModernProfile.center(g, text, x, y + h / 2, w, scale, enabled ? ModernInbox.rose() : 0xFFAA9CA6);
    }

    private void clickMentionPicker(double x, double y, int composer) {
        var choices = mentionChoices();
        if (choices.isEmpty()) {
            mentionStart = -1;
            return;
        }
        int rows = Math.min(mentionRows(composer), choices.size());
        mentionOffset = net.minecraft.util.Mth.clamp(mentionOffset, 0, Math.max(0, choices.size() - rows));
        int top = mentionPickerTop(composer, choices.size());
        if (x < PhoneText.px(5) || x >= width() - PhoneText.px(5) || y < top || y >= composer) {
            mentionStart = -1;
        } else {
            int row = ((int) y - top) / mentionRowHeight();
            if (row < rows) {
                insertMention(choices.get(mentionOffset + row), mentionStart, mentionFromButton ? mentionStart : mentionStart + 1);
                mentionStart = -1;
                captureDraft();
            } else if (x - PhoneText.px(5) < Math.max(1, width() - 2 * PhoneText.px(5)) / 3) {
                mentionOffset = Math.max(0, mentionOffset - 1);
            } else if (x - PhoneText.px(5) >= 2 * (Math.max(1, width() - 2 * PhoneText.px(5)) / 3)) {
                mentionOffset = Math.min(Math.max(0, choices.size() - rows), mentionOffset + 1);
            } else {
                mentionStart = -1;
            }
        }
        PhoneOverlay.requestRedraw();
    }

    private void insertMention(Member member, int start, int end) {
        input.value(mentions.insert(member, start, end));
    }

    private boolean canSendDraft() {
        return !removed && pending == null && !imageSending
                && (extensions != null && extensions.hasGroupImage()
                    ? GroupMediaClient.available() : !input.value().isBlank());
    }

    private void renderComposer(GuiGraphics g, int x, int y, int width, int height, ChatDock chat) {
        var field = chat.field();
        int left = x + field.left();
        int top = y + chat.dock().inputY();
        int w = field.width(), h = field.fieldHeight(chat.rows());
        boolean modern = ChatPage.modern();
        if (modern) g.fill(x, top, x + width, y + height, ModernInbox.paper());
        ChatPage.drawComposerFrame(g, left, top, w, h, input.focused());
        int textX = left + field.textPadding();
        var lines = chat.lines();
        int cursor = Math.min(mentions.cursor(), input.value().length());
        int[] caret = ChatPage.cursorIndexToLineCol(lines, cursor);
        int start = Math.max(0, caret[0] - chat.rows() + 1);
        int textY = top + (input.value().isEmpty() ? (h - field.textHeight()) / 2 : field.padding());
        g.enableScissor(left, top, left + w, top + h);
        try {
            if (input.value().isEmpty()) {
                String label = label("message");
                float scale = Math.min(field.scale(), (float) field.textWidth() / Math.max(1, font().width(label)));
                ModernInk.draw(g, font(), label, textX, top + (h - PhoneText.height(font(), scale)) / 2,
                        modern ? 0xFF816F7C : 0xBF9E9E9E, scale);
            } else {
                for (int i = start; i < Math.min(lines.size(), start + chat.rows()); i++) {
                    ModernInk.draw(g, font(), lines.get(i), textX, textY + (i - start) * field.lineHeight(),
                            0xFF4A3F44, field.scale());
                }
            }
            if (input.focused() && System.currentTimeMillis() % 1000 < 500) {
                int caretX = textX + (int) (font().width(lines.get(caret[0]).substring(0, caret[1])) * field.scale());
                int caretY = textY + (caret[0] - start) * field.lineHeight();
                g.fill(caretX, caretY, caretX + 1, caretY + field.textHeight(), 0xFF8A6A6A);
            }
        } finally {
            g.disableScissor();
        }
        int mention = field.left() - field.gap();
        if (mention > 0) {
            int side = Math.min(mention - 3, h);
            int cy = top + h / 2;
            int buttonX = x + field.gap();
            boolean selected = mentionStart >= 0;
            PhoneShapes.fillRoundedRect(g, buttonX, cy - side / 2, side, side, side / 2,
                    selected ? ModernInbox.rose() : ThemeManager.modern(0xFFF9E4EC));
            ModernProfile.center(g, "@", buttonX, cy, side, 1.15f, selected ? -1 : ModernInbox.rose());
        }
        if (imageVisionChoice()) {
            int half = h / 2;
            drawImageButton(g, x + field.sendX(), top, field.sendWidth(), half, "media.send_image");
            drawImageButton(g, x + field.sendX(), top + half, field.sendWidth(), h - half, "media.show_maids");
        } else {
            ChatPage.drawGroupSendButton(g, font(), x + field.sendX(), y + field.sendY(chat.dock().inputY(), chat.rows()),
                    field.sendWidth(), field.fieldHeight(1), canSendDraft());
        }
        if (mentionStart >= 0) renderMentionPicker(g, x, y, chat.dock().inputY());
    }

    private void drawImageButton(GuiGraphics g, int x, int y, int w, int h, String key) {
        if (h <= 0) return;
        boolean enabled = canSendDraft();
        String text = label(key);
        PhoneShapes.fillRoundedRect(g, x, y, w, h, h / 2, enabled ? ModernInbox.rose() : 0xFFEFE7ED);
        float scale = Math.min(PhoneText.scale(0.9f), Math.min((float) Math.max(1, h - 2) / font().lineHeight,
                (float) Math.max(1, w - 4) / Math.max(1, font().width(text))));
        PhoneText.drawCenteredIn(g, font(), text, x, y, w, h, enabled ? -1 : 0xFF887380, scale);
    }

    private boolean hitsComposerSend(ChatDock chat, double x, double y) {
        var field = chat.field();
        int top = chat.dock().inputY();
        if (!imageVisionChoice()) return field.hitsSend(x, y, top, chat.rows());
        return x >= field.sendX() && x < field.sendX() + field.sendWidth()
                && y >= top && y < top + field.fieldHeight(chat.rows());
    }

    private void sendComposerAt(ChatDock chat, double y) {
        if (imageVisionChoice() && y >= chat.dock().inputY() + chat.field().fieldHeight(chat.rows()) / 2) {
            sendSelectedImage(true);
        } else {
            sendDraft();
        }
    }

    private float rowScale() { return PhoneText.scale(0.85f); }

    private final List<Row> contactRows = new ArrayList<>();
    private final List<Row> memberRows = new ArrayList<>();
    private enum DetailView { OVERVIEW, MEMBERS, INVITE, EDIT, CONFIRM }
    private DetailView detailView = DetailView.OVERVIEW;
    private DetailView confirmationBack;
    private Action detailAction;
    private Member kickTarget;
    private final AnchoredMenuMotion memberMenuMotion = new AnchoredMenuMotion();
    private Actor menuActor;
    private float menuAnchorX, menuAnchorY;
    private boolean menuShowsKick;
    private OptionsUpdate detailOptions;
    private boolean detailReady;
    private final java.util.Map<Row, Runnable> detailActions = new java.util.IdentityHashMap<>();
    private final java.util.Set<Row> detailHeadings = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
    private final PhoneTextInput memberSearch = new PhoneTextInput();
    private String renderedMemberQuery = "";
    private Row detailClear;
    private Row detailLeave;
    private static final Row DETAIL_MUTE = new Row("", "", null, null, null);

    private final com.huhutalk.api.phone.ui.PhoneSwitch detailMute =
            new com.huhutalk.api.phone.ui.PhoneSwitch();
    private static final Row DETAIL_PLAN = new Row("", "", null, null, null);
    private GroupPlanPanel inlinePanel;
    private UUID inlinePlanGroup;

    GroupPlanPanel inlineRhythmPanel() {
        return inlinePlanEligible() && group.id().equals(inlinePlanGroup) ? inlinePanel : null;
    }

    private boolean inlinePlanEligible() {
        return detail() && !removed && detailView == DetailView.OVERVIEW
                && detailSelf() != null && GroupPlanPage.hasMaid(group) && AutonomyClient.supportsUnified();
    }

    private void resetInlinePlan() {
        if (inlinePanel != null) inlinePanel.stop();
        inlinePanel = null;
        inlinePlanGroup = null;
    }

    private void updateInlinePlan() {
        if (PhoneOverlay.getCurrentPage() != this || !PhoneOverlay.isVisible()) return;
        if (!inlinePlanEligible()) {
            resetInlinePlan();
            return;
        }
        if (inlineRhythmPanel() == null) {
            resetInlinePlan();
            inlinePlanGroup = group.id();
            inlinePanel = new GroupPlanPanel(new GroupPlanHost(() -> group, this::scrollToInlinePlan, () -> null), group);
            inlinePanel.refresh();
        }
        inlinePanel.tick();
    }

    private void scrollToInlinePlan() {
        int index = inlinePlanIndex();
        if (index < 0) return;
        list.invalidateLayout();
        list.setScrollOffset(list.itemY(index) - list.itemY(0));
    }

    private int inlinePlanIndex() {
        for (int i = 0; i < memberRows.size(); i++) {
            if (memberRows.get(i) == DETAIL_PLAN) return i;
        }
        return -1;
    }

    private SpaceSettingsLayout.Layout inlineConfirmation(int width) {
        var rows = new ArrayList<SpaceSettingsLayout.Row>();
        inlinePanel.confirmationRows(rows);
        return SpaceSettingsLayout.groupLayout(font(), width, 0,
                List.of(SpaceSettingsLayout.group(null, rows, List.of())));
    }

    private boolean inlinePlanBack() {
        var panel = inlineRhythmPanel();
        return panel != null && panel.back();
    }

    private static final Row DETAIL_PREVIEW = new Row("", "", null, null, null);

    private boolean detail() { return mode == Mode.MEMBERS && group != null; }

    private Member detailSelf() {
        var player = Minecraft.getInstance().player;
        return player == null ? null : group.member(Actor.player(player.getUUID()));
    }

    private boolean detailIdle() {
        return detailReady && detailOptions != null && !removed && pending == null && detailSelf() != null;
    }

    private boolean detailOwner() {
        return detailIdle() && group.members().get(0).equals(detailSelf());
    }

    private void detailView(DetailView view) {
        if (view == DetailView.MEMBERS && detailView != DetailView.CONFIRM) memberSearch.value("");
        if (view != DetailView.OVERVIEW) resetInlinePlan();
        detailView = view;
        list.setScrollOffset(0);
        PhoneOverlay.requestRedraw();
    }

    private boolean dismissMemberMenu() {
        if (!memberMenuMotion.active()) return false;
        memberMenuMotion.setOpen(false);
        return true;
    }

    @Override protected void onBack() {
        if (dismissMemberMenu()) return;
        if (inlinePlanBack()) return;
        if (detail() && detailView != DetailView.OVERVIEW) {
            detailView(detailView == DetailView.CONFIRM ? confirmationBack : DetailView.OVERVIEW);
        } else if (!detail() || pending == null || pendingAction == Action.OPTIONS) {
            super.onBack();
        }
    }

    @Override public boolean onBackPressed() {
        if (dismissMemberMenu()) return true;
        if (inlinePlanBack()) return true;
        if (!detail() || detailView == DetailView.OVERVIEW && (pending == null || pendingAction == Action.OPTIONS)) return false;
        onBack();
        return true;
    }

    private void detailRefresh() {
        detailReady = false;
        detailOptions = null;
        request(Action.OPTIONS, 0, "", List.of());
    }

    private void confirmDetail(Action action, Member target) {
        confirmationBack = detailView;
        detailAction = action;
        kickTarget = target;
        detailView(DetailView.CONFIRM);
    }

    private void editDetail(Action action, String value) {
        detailAction = action;
        input.value(value);
        detailView(DetailView.EDIT);
    }

    private void detailHeading(String title) {
        var row = new Row(title, "", null, null, null);
        detailHeadings.add(row);
        memberRows.add(row);
    }

    private Row detailRow(String title, boolean enabled, Runnable action) {
        return detailRow(title, "", enabled, action);
    }

    private Row detailRow(String title, String value, boolean enabled, Runnable action) {
        var row = new Row(title, value, null, null, null);
        memberRows.add(row);
        if (enabled) detailActions.put(row, action);
        return row;
    }

    private void prepareDetail() {
        memberRows.clear();
        detailActions.clear();
        detailHeadings.clear();
        if (removed) {
            detailHeading(label("removed"));
        } else if (detailView == DetailView.MEMBERS) {
            String query = GroupMemberGridLayout.query(memberSearch.value());
            if (!query.equals(renderedMemberQuery)) list.setScrollOffset(0);
            renderedMemberQuery = query;
            for (Member member : group.members()) {
                if (GroupMemberGridLayout.matches(member.name(), query)) {
                    memberRows.add(new Row(member.name(), "", group, member, null));
                }
            }
            if (memberRows.isEmpty()) detailHeading(tr("items.no_members"));
        } else if (detailView == DetailView.INVITE) {
            detailHeading(label("invite"));
            for (Row row : rows) if (group.member(row.member().actor()) == null) memberRows.add(row);
            if (more) detailRow(label("more"), detailIdle(), this::requestCandidates);
            if (memberRows.size() == 1 && pending == null) detailHeading(tr("no_candidates"));
        } else if (detailView == DetailView.OVERVIEW) {
            memberRows.add(DETAIL_PREVIEW);
            detailHeading(tr("detail.info"));
            boolean ready = detailIdle();
            detailRow(tr("detail.advanced"), ready, () -> openAdvancedScheduling(group));
            if (inlineRhythmPanel() != null) memberRows.add(DETAIL_PLAN);
            boolean budget = GroupBudgetPage.supported(com.huhutalk.client.social.SocialSettingsClient.Session.current());
            detailRow(GroupBudgetPage.tr("hubTitle"), ready && budget, () -> PhoneOverlay.pushPage(new GroupBudgetPage(group.id())));
            detailRow(tr("detail.name"), group.name(), detailOwner(), () -> { if (detailOwner()) editDetail(Action.RENAME, group.name()); });
            String nickname = detailSelf() == null ? "" : detailSelf().name();
            detailRow(tr("detail.nickname"), nickname, ready, () -> editDetail(Action.SET_NICKNAME, nickname));
            if (ConversationArchivePage.available()) detailRow(ConversationArchivePage.tr("title"), ready, this::openArchive);
            detailRow(label("avatar.edit"), detailOwner() && GroupAvatar.canEdit(group), () -> { if (detailOwner()) GroupAvatar.openPicker(group); });
            if (GroupAvatar.canDownload(group)) detailRow(label("avatar.save"), ready, () -> GroupAvatar.download(group));
            detailHeading(tr("detail.conversation"));
            memberRows.add(DETAIL_MUTE);
            if (ready) detailActions.put(DETAIL_MUTE,
                    () -> request(Action.SET_MUTED, detailOptions.muted() ? 0 : 1, "", List.of()));
            detailRow(label("call"), ready, () -> PhoneOverlay.pushPage(new GroupCallPage(group)));
            detailRow(label("ask_ai"), ready, () -> PhoneOverlay.pushPage(AskAiPage.forGroup(group, "")));
            detailRow(label("diagnostics"), ready, () -> PhoneOverlay.pushPage(new GroupDiagnosticPage(group)));
            detailRow(tr("short_sponsor"), ready, () -> GroupPlanPage.openPayment(group, null));
            detailHeading(tr("detail.other"));
            detailClear = detailRow(tr("detail.clear"), ready, () -> confirmDetail(Action.CLEAR_HISTORY, null));
            detailLeave = detailRow(tr("detail.leave"), ready, () -> confirmDetail(Action.LEAVE, null));
            if (!ready && pending == null) detailRow(tr("detail.refresh"), true, this::detailRefresh);
        }
        list.invalidateLayout();
    }

    private boolean canInviteDetail() {
        return detailIdle() && group.members().size() < GroupChat.MAX_MEMBERS;
    }

    private void openDetailInvite() {
        if (!canInviteDetail()) return;
        selected.clear();
        rows.clear();
        candidateCursor = 0;
        more = false;
        detailView(DetailView.INVITE);
        requestCandidates();
    }

    private GroupMemberGridLayout memberGrid(int width) {
        return GroupMemberGridLayout.create(width, creationPad(), 2 * bar(), PhoneText.px(24),
                Math.max(PhoneText.px(14), PhoneText.height(font(), rowScale()) + 2),
                group.members().size(), PhoneText.width(font(), "MMMMMMMM", rowScale()));
    }

    private static final Row MORE_CONTACTS = new Row("", "", null, null, null);
    private String contactSearch = "";

    private final PhoneList<Row> list = new PhoneList<>() {
        @Override protected List<Row> items() { return contacts ? contactRows : mode == Mode.MEMBERS && group != null ? memberRows : rows; }

        @Override protected boolean alignToBottom() { return mode == Mode.CHAT; }

        @Override protected int separatorColor(int index) {
            return mode == Mode.CHAT || detail() && detailView == DetailView.OVERVIEW
                    ? 0 : super.separatorColor(index);
        }

        @Override protected int itemHeight(int index) {
            if (items().get(index) == DETAIL_PLAN && inlinePanel != null)
                return inlinePanel.confirming() ? inlineConfirmation(width()).totalHeight() : inlinePanel.height();
            if (detail() && items().get(index) == DETAIL_PREVIEW) return memberGrid(width()).height();
            if (detail() && detailView == DetailView.OVERVIEW) return bar();
            if (detail() && items().get(index).member() != null) {
                return Math.max(bar(), PhoneText.height(font(), rowScale()) + 2);
            }
            if (contacts) return ChatPage.modern() ? Math.max(bar(), PhoneText.px(38)) : bar();
            if (ChatPage.modern() && mode == Mode.INBOX) return ModernInbox.avatar() + PhoneText.px(12);
            if (mode != Mode.CHAT) {
                return index >= 0 && !items().get(index).text().isEmpty()
                        ? bar() + PhoneText.height(font(), rowScale()) : bar();
            }
            Row row = rows.get(index);
            if (row == AUTONOMY_ROW) {
                return AutonomyNotice.height(font(), width(), autonomyState.notice(), autonomyState);
            }
            if (row.message().type() == MessageType.CALL_RECORD) return bar();
            var bubble = textBubble(row);
            var body = messageBody(row, bubble);
            return textHeaderHeight(index, row) + Math.max(bubble.avatar(), body.height() + GroupChatPage.this.itemHeight(row)) + textBubbleGap();
        }

        @Override protected void renderItem(GuiGraphics graphics, int index, Row row,
                                            int x, int y, int width, int height, boolean hovered) {
            if (contacts) {
                if (row == MORE_CONTACTS) nearbyButton(graphics, "more", x, y, width);
                else drawContact(graphics, row.member(), x, y, width, height);
                return;
            }
            if (mode == Mode.MEMBERS && group != null && row.member() == null) {
                renderMemberAction(graphics, index, row, x, y, width, hovered);
                return;
            }
            if (row == AUTONOMY_ROW) {
                AutonomyNotice.draw(graphics, font(), x, y, width, autonomyState.notice(), autonomyState);
                return;
            }
            int padding = PhoneText.px(6);
            float scale = rowScale();
            if (ChatPage.modern() && mode == Mode.INBOX && row.group() != null) {
                int size = ModernInbox.avatar();
                ModernInbox.row(graphics, x, y, width, height, false);
                GroupAvatar.draw(graphics, row.group(), x + padding, y + (height - size) / 2,
                        size, ModernInbox.bubble(false));
                ModernInbox.conversation(graphics, x, y, width, height, row.title(), row.text(), 0, 0, false, false);
                return;
            }
            if (mode == Mode.CHAT) {
                if (row.message().type() == MessageType.CALL_RECORD) {
                    fittedLabel(graphics, row.text(), x + padding, y, width - 2 * padding, height,
                            colors().textSecondary(), scale);
                    if (demoGroup == null && playback.revealNotice(row.message().sequence())) revealSound = true;
                } else {
                    renderBubbleRow(graphics, index, row, x, y, width, height);
                }
                return;
            }
            if (hovered) graphics.fill(x, y, x + width, y + height, colors().cardBg());
            int textY = y + padding;
            String title = row.member() != null && selected.contains(row.member().actor()) ? "✓ " + row.title() : row.title();
            int textInset = padding;
            if (mode == Mode.INBOX && row.group() != null) {
                int size = PhoneText.px(18);
                GroupAvatar.draw(graphics, row.group(), x + padding, y + (height - size) / 2, size, colors().cardBg());
                textInset += size + padding;
            }
            if (detail() && row.member() != null) {
                var avatar = detailAvatar(x, y, height);
                drawActorAvatar(graphics, row.member().actor(), avatar.x() + avatarShake(row.member().actor(), -1),
                        avatar.y(), avatar.size(), ChatPage.modern());
                textInset += avatar.size() + padding;
                if (width > textInset + padding) {
                    if (ChatPage.modern()) {
                        ModernInbox.line(graphics, title, x + textInset, y + height / 2,
                                width - textInset - padding, .95f, ModernInbox.ink());
                    } else {
                        PhoneText.drawLeftIn(graphics, font(), title, x + textInset, y,
                                width - textInset - padding, height, 0, colors().textPrimary(), scale);
                    }
                }
                return;
            }
            ModernInk.draw(graphics, font(), PhoneText.truncate(font(), title, width - textInset - padding, scale),
                    x + textInset, textY, colors().textPrimary(), scale);
            if (mode == Mode.INBOX && !row.text().isEmpty()) {
                ModernInk.draw(graphics, font(), PhoneText.truncate(font(), row.text(), width - textInset - padding, scale),
                        x + textInset, textY + PhoneText.height(font(), scale), colors().textSecondary(), scale);
            }
        }

        @Override protected void onItemClick(int index, Row row) {
            if (contacts && row == MORE_CONTACTS) { if (pending == null) requestCandidates(); return; }
            if (row == AUTONOMY_ROW) return;
            if (mode == Mode.INBOX && row.group() != null) {
                if (schedulingPicker) openMembers(row.group());
                else PhoneOverlay.pushPage(new GroupChatPage(Mode.CHAT, row.group()));
            } else if (mode == Mode.MEMBERS && row.group() == null && row.member() != null) {
                Actor actor = row.member().actor();
                int capacity = Math.max(0, GroupChat.MAX_MEMBERS - (group == null ? 1 : group.members().size()));
                if (!selected.remove(actor) && selected.size() < capacity
                        && (group == null || group.member(actor) == null)) selected.add(actor);
            }
        }
    };

    private void drawContact(GuiGraphics g, Member member, int x, int y, int width, int height) {
        int pad = PhoneText.px(5);
        int box = ChatPage.modern() ? PhoneText.px(14) : Math.max(4, (height - 2 * pad) * 2 / 3);
        int by = y + (height - box) / 2;
        boolean checked = selected.contains(member.actor());
        boolean modern = ChatPage.modern();
        PhoneShapes.fillRoundedRect(g, x, by, box, box, modern ? PhoneText.px(4) : box / 2,
                checked ? (modern ? ModernInbox.rose() : colors().accent()) : (modern ? 0xFFBCAEB7 : colors().textSecondary()));
        if (!checked) PhoneShapes.fillRoundedRect(g, x + 1, by + 1, box - 2, box - 2,
                modern ? PhoneText.px(3) : box / 2, modern ? 0xFFFFFFFF : colors().cardBg());
        else if (!modern || !ModernInk.icon(g, 20, x + box / 2f, by + box / 2f, box, 0xFFFFFFFF)) {
            PhoneText.drawCenteredIn(g, font(), "✓", x, by, box, box, 0xFFFFFFFF, PhoneText.scale(0.65f));
        }
        int size = Math.max(1, height - (ChatPage.modern() ? PhoneText.px(8) : 2));
        int ax = x + box + pad;
        var actor = member.actor();
        var subject = new com.huhutalk.common.space.SpaceSubject(
                actor.kind() == GroupChat.Kind.PLAYER ? com.huhutalk.common.space.SpaceSubject.Kind.PLAYER
                        : com.huhutalk.common.space.SpaceSubject.Kind.MAID, actor.id().toString());
        int avatarY = y + (height - size) / 2;
        ModernInbox.round(g, ax, avatarY, size, () -> GroupAvatar.drawMemberPortrait(g, subject, ax, avatarY, size, colors().cardBg()));
        int left = ax + size + pad;
        if (modern) ModernInbox.line(g, member.name(), left, y + height / 2, x + width - left, .95f, ModernInbox.ink());
        else PhoneText.drawLeftIn(g, font(), member.name(), left, y, Math.max(1, x + width - left), height,
                0, colors().textPrimary(), rowScale());
    }

    private void refreshContactRows() {
        String search = input.value().strip().toLowerCase(Locale.ROOT);
        if (!search.equals(contactSearch)) { contactSearch = search; list.setScrollOffset(0); }
        contactRows.clear();
        for (Row row : rows) if (row.member() != null && row.member().name().toLowerCase(Locale.ROOT).contains(search)) contactRows.add(row);
        if (more) contactRows.add(MORE_CONTACTS);
    }

    private int creationPad() { return PhoneText.px(5); }
    private int creationHeader() { return topBarLineHeight() + 2 * creationPad(); }
    private int creationInputHeight() { return input.preferredHeight(font()) + creationPad(); }
    private int creationRowsTop() { return creationPad() + creationInputHeight() + 2 * creationHeader() + creationPad(); }

    private static boolean isTextRow(Row row) {
        return row.message() != null && row.message().type() == MessageType.TEXT;
    }

    private void refreshTextLayout(int width) {
        var key = new TextLayoutKey(font(), width, PhoneText.scale(1.0f), ChatPage.modern(),
                Minecraft.getInstance().getLanguageManager().getSelected());
        if (!key.equals(textLayoutKey)) {
            textLayoutKey = key;
            textBubbles.clear();
            mediaLayouts.clear();
            list.invalidateLayout();
        }
    }

    private ChatPage.TextBubbleMetrics textBubble(Row row) {
        return textBubbles.computeIfAbsent(row, key -> ChatPage.measureTextBubble(font(), key.text(),
                width(), key.message().quote() != null));
    }

    private boolean continuesText(int index, Row row) {
        if (!isTextRow(row) || !ChatPage.modern() || index == 0 || row.message().quote() != null) return false;
        Row previous = rows.get(index - 1);
        if (!isTextRow(previous) || previous.message().quote() != null
                || !previous.message().sender().equals(row.message().sender())) return false;
        long elapsed = row.message().timestampMillis() - previous.message().timestampMillis();
        return elapsed >= 0 && elapsed <= 60_000L;
    }

    private float senderScale() { return PhoneText.scale(ChatPage.modern() ? .86f : .78f); }

    private int textHeaderHeight(int index, Row row) {
        if (continuesText(index, row)) return 0;
        return PhoneText.height(font(), senderScale()) + (ChatPage.modern() ? 2 * PhoneText.px(4) : PhoneText.px(2));
    }

    private int textBubbleGap() { return ChatPage.modern() ? PhoneText.px(5) : 4; }

    private void renderBubbleRow(GuiGraphics g, int index, Row row, int x, int y, int width, int height) {
        Message message = row.message();
        boolean own = ownMessage(message);
        var bubble = textBubble(row);
        var body = messageBody(row, bubble);
        int left = ChatPage.textBubbleLeft(x, width, body.width(), own, bubble.inset());
        int header = textHeaderHeight(index, row);
        int top = y + header;
        var snapshot = isItem(row) ? itemPreviews.snapshot(message.attachment()) : null;
        var previews = itemPreview(snapshot);
        var item = isItem(row) ? itemMetrics(previews, snapshot, x, width, bubble, own) : null;
        if (item != null) left = item.left();
        boolean forward = message.type() == MessageType.SPACE_POST;
        var card = forward ? forwardBounds(row, bubble, x, top, width, own) : null;
        if (card != null) left = card.left();
        if (anchor != null && message.sequence() == anchor.sequence()) {
            int bodyHeight = body.height() + itemHeight(row);
            int bodyWidth = item != null ? item.width() : card != null ? card.width() : body.width();
            if (bodyHeight > 0 && bodyWidth > 0) {
                PhoneShapes.fillRoundedRect(g, left - 2, top - 2, bodyWidth + 4, bodyHeight + 4, 4, ChatPage.FOCUS_COLOR);
            }
        }
        boolean modern = ChatPage.modern();
        if (header > 0) {
            float scale = senderScale();
            int edge = own ? left + (item != null ? item.width() : body.width()) : left;
            int inset = modern ? PhoneText.px(2) : 0;
            int limit = modern ? (own ? edge - x : x + width - edge) - bubble.inset() : width / 2;
            String name = PhoneText.truncate(font(), row.title(), Math.max(1, limit - inset), scale);
            int nameX = own ? edge - inset - PhoneText.width(font(), name, scale) : edge + inset;
            int ownColor = HuhuTalkClientSettings.getModernPaletteId().equals("pearl_pink")
                    ? 0xFF9D4165 : colors().accent();
            int color = !modern ? 0xFF6D5963 : own ? ownColor : 0xFF745467;
            ModernInk.draw(g, font(), name, nameX, y + (modern ? PhoneText.px(4) : 0), color, scale);
        }
        if (item != null) {
            int ink = own ? 0xFFE4EEF8 : 0xFFD8DCE6;
            int stateInk = previews != null && snapshot.result().state() == GroupItemPayloads.State.CLAIMED
                    ? 0xFF7FE08A : 0xFFFFE08A;
            ChatItemBubble.draw(g, font(), item, top, ChatPage.textBubbleColor(own), ink, stateInk, i -> {
                var preview = previews.get(i);
                var id = ResourceLocation.tryParse(preview.item());
                return id == null ? ItemStack.EMPTY : new ItemStack(BuiltInRegistries.ITEM.get(id), preview.count());
            });
        }
        if (body.control() != null) {
            var control = body.control();
            int controlLeft = ChatPage.textBubbleLeft(x, width, control.bubbleWidth(), own, bubble.inset());
            if (message.type() == MessageType.VOICE && media.voicePlaying(message)) {
                ChatPage.drawTextBubbleBackground(g, controlLeft, top, control, ChatPage.chatTextFill(own));
                fittedLabel(g, label("media.pause"), controlLeft + control.pad(), top,
                        Math.max(1, control.bubbleWidth() - 2 * control.pad()), control.bubbleHeight(),
                        ChatPage.bubbleInk(own), rowScale());
            } else {
                drawMessageBody(g, controlLeft, top, control, own, null);
            }
        }
        if (card != null) {
            if (message.quote() != null) {
                PhoneShapes.fillRoundedRect(g, left, top, card.width(), card.top() - top,
                        PhoneText.px(4), ChatPage.chatTextFill(own));
                ChatPage.drawConversationQuote(g, font(), message.quote(), left, card.width(),
                        top + ChatPage.textPadY(), own);
            }
            forwardBubbles.draw(g, font(), card, message.attachment(), own, demoGroup == null && !removed
                    && PhoneOverlay.getCurrentPage() == this && PhoneOverlay.isPhoneEntered(),
                    mediaClipTop, mediaClipBottom);
        } else if (body.captionHeight() > 0) {
            int captionTop = top + body.captionOffset() + itemHeight(row);
            int captionLeft = item != null ? item.left()
                    : ChatPage.textBubbleLeft(x, width, bubble.bubbleWidth(), own, bubble.inset());
            boolean animated = modern && item == null && chatPop.begin(g, message.sequence(), own,
                    captionLeft, captionTop, bubble.bubbleWidth(), bubble.bubbleHeight());
            try {
                drawMessageBody(g, captionLeft, captionTop, bubble, own, message.quote());
            } finally {
                if (animated) g.pose().popPose();
            }
        }
        if (GroupChatMedia.isImage(message)) {
            media.draw(g, font(), message, x, top + body.imageOffset(), width, own, bubble.inset(),
                    mediaClipTop, mediaClipBottom);
        }
        var avatar = messageAvatar(x, y, width, height, header, bubble, own, mediaClipTop);
        if (avatar != null) {
            int size = avatar.size();
            int avatarX = avatar.x() + avatarShake(message.sender(), message.sequence());
            if (modern) {
                PhoneShapes.fillRoundedRect(g, avatarX - 1, avatar.y() - 1, size + 2, size + 2,
                        size / 2 + 1, 0xFFFFFFFF);
            }
            drawMessageAvatar(g, message.sender(), avatarX, avatar.y(), size, modern);
        }
        if (demoGroup == null && playback.revealNotice(message.sequence())) revealSound = true;
    }

    private boolean isItem(Row row) {
        return demoGroup == null && row.message() != null && row.message().type() == MessageType.ITEM
                && row.message().attachment() != null;
    }

    private int itemHeight(Row row) {
        return isItem(row) ? ChatItemBubble.height(font()) : 0;
    }

    private List<GroupItemPayloads.Preview> itemPreview(GroupItemPreviews.Snapshot snapshot) {
        var result = snapshot == null ? null : snapshot.result();
        return result != null && result.result() == GroupItemPayloads.Result.OK && result.state() != null
                ? result.previews() : null;
    }

    private ChatItemBubble.Metrics itemMetrics(List<GroupItemPayloads.Preview> previews, GroupItemPreviews.Snapshot snapshot,
                                               int x, int width, ChatPage.TextBubbleMetrics bubble, boolean own) {
        var result = snapshot == null ? null : snapshot.result();
        String status = previews != null
                ? result.state() == GroupItemPayloads.State.OPEN && result.claimants().isEmpty()
                    ? "waiting" : result.state().name().toLowerCase(java.util.Locale.ROOT)
                : snapshot == null && GroupItemPage.available() ? "loading" : "unavailable";
        int count = previews == null ? 0 : previews.size();
        return ChatItemBubble.measure(font(), x, width, own, bubble.inset(), count, count,
                tr("items.bubble_" + status), bubble.bubbleWidth());
    }

    private ChatItemBubble.Metrics itemMetrics(Row row, ChatPage.TextBubbleMetrics bubble, boolean own) {
        var snapshot = itemPreviews.snapshot(row.message().attachment());
        return itemMetrics(itemPreview(snapshot), snapshot, 0, width(), bubble, own);
    }

    private boolean canPreviewItems() {
        return mode == Mode.CHAT && demoGroup == null && group != null && !removed && !media.viewing()
                && PhoneOverlay.isPhoneEntered() && GroupItemPage.available();
    }

    void tickItemPreviews() {
        var session = Minecraft.getInstance().getConnection();
        UUID groupId = group == null ? null : group.id();
        if (session != itemSession || !java.util.Objects.equals(groupId, itemGroup) || !canPreviewItems()) {
            itemPreviews.clear();
            itemSession = session;
            itemGroup = groupId;
        }
        if (!canPreviewItems()) return;
        var visible = new LinkedHashSet<UUID>();
        int first = Math.max(0, list.indexAt(0, chatViewportTop));
        for (int i = first; i < rows.size() && list.itemY(i) < chatViewportBottom; i++) {
            Row row = rows.get(i);
            if (!isItem(row)) continue;
            int top = list.itemY(i) + textHeaderHeight(i, row);
            if (top < chatViewportBottom && top + itemHeight(row) > chatViewportTop) {
                visible.add(row.message().attachment());
            }
        }
        if (itemPreviews.retainVisible(visible)) PhoneOverlay.requestRedraw();
        long now = System.nanoTime();
        if (itemPreviews.expire(now)) PhoneOverlay.requestRedraw();
        UUID attachment = itemPreviews.next(visible, now);
        if (attachment == null || !GroupItemPage.reserveRequest(now)) return;
        UUID request = UUID.randomUUID();
        itemPreviews.begin(request, attachment, now);
        PacketDistributor.sendToServer(new GroupItemPayloads.TransferRequest(request, groupId,
                GroupItemPayloads.Operation.INSPECT, attachment, "", List.of(), List.of(), null));
    }

    void receiveItemPreview(GroupItemPayloads.TransferResult response) {
        if (canPreviewItems() && itemSession == Minecraft.getInstance().getConnection()
                && group.id().equals(itemGroup) && itemGroup.equals(response.group())
                && itemPreviews.receive(response, System.nanoTime())) PhoneOverlay.requestRedraw();
    }

    private boolean ownMessage(Message message) {
        var player = Minecraft.getInstance().player;
        return demoGroup == null ? player != null && Actor.player(player.getUUID()).equals(message.sender())
                : message.sender().id().equals(demoGroup.self());
    }

    private int forwardQuoteHeight(Row row, ChatPage.TextBubbleMetrics bubble) {
        return row.message().quote() == null ? 0 : bubble.headerBlock() + ChatPage.textPadY();
    }

    private SpaceForwardBubble.Bounds forwardBounds(Row row, ChatPage.TextBubbleMetrics bubble,
                                                    int x, int top, int width, boolean own) {
        return SpaceForwardBubble.bounds(x, top + forwardQuoteHeight(row, bubble), width,
                bubble.inset(), SpaceForwardBubble.height(font()), own);
    }

    private GroupChatMediaLayout messageBody(Row row, ChatPage.TextBubbleMetrics caption) {
        return mediaLayouts.computeIfAbsent(row, key -> {
            Message message = key.message();
            if (message.type() == MessageType.SPACE_POST) {
                var card = forwardBounds(key, caption, 0, 0, width(), false);
                return new GroupChatMediaLayout(null, card.width(), card.top() + card.height(), 0, 0);
            }
            String action = switch (message.type()) {
                case VOICE -> label("media.play");
                default -> "";
            };
            var control = action.isEmpty() ? null : ChatPage.measureTextBubble(font(), action, width(), false);
            boolean hasCaption = !key.text().isBlank() || message.quote() != null || isTextRow(key);
            return new GroupChatMediaLayout(control, hasCaption ? caption.bubbleWidth() : 0,
                    hasCaption ? caption.bubbleHeight() : 0, GroupChatMedia.height(message), PhoneText.px(3));
        });
    }

    private void drawMessageBody(GuiGraphics g, int left, int top, ChatPage.TextBubbleMetrics bubble,
                                 boolean own, ConversationArchive.Quote quote) {
        ChatPage.drawTextBubbleBackground(g, left, top, bubble, ChatPage.chatTextFill(own));
        int textY = top + ChatPage.textPadY();
        if (quote != null) {
            textY = ChatPage.drawConversationQuote(g, font(), quote, left, bubble.bubbleWidth(), textY, own);
        }
        ChatPage.drawTextBubbleLines(g, font(), left, textY, bubble, ChatPage.bubbleInk(own));
    }

    private record AvatarBounds(int x, int y, int size) {
        boolean contains(double mouseX, double mouseY) {
            return GroupChatMediaLayout.contains(x, y, size, size, mouseX, mouseY);
        }
    }

    private static AvatarBounds detailAvatar(int x, int y, int height) {
        int size = Math.min(height, PhoneText.px(18));
        return new AvatarBounds(x + PhoneText.px(6), y + (height - size) / 2, size);
    }

    private AvatarBounds messageAvatar(int x, int y, int width, int height, int header,
                                       ChatPage.TextBubbleMetrics bubble, boolean own, int clipTop) {
        int size = bubble.avatar();
        if (size <= 0 || header == 0 && y > clipTop) return null;
        int left = own ? x + width - bubble.edge() - size : x + bubble.edge();
        int top = y + header;
        if (ChatPage.modern()) {
            top = y + (header > 0 ? PhoneText.px(4) : 0);
            top = GroupChatLayout.clampAvatarTop(top, clipTop, y + height - textBubbleGap() - size);
        }
        return new AvatarBounds(left, top, size);
    }

    private record MemberTarget(Actor actor, String name, long sequence) {}
    private static final long AVATAR_SHAKE_NANOS = 220_000_000L;
    private MemberTarget heldMember;
    private long shakeStart;

    public boolean beginMemberHold(double x, double y) {
        heldMember = memberTargetAt(x, y - contentTop());
        shakeStart = 0;
        return heldMember != null;
    }

    public boolean updateMemberHold(double x, double y, boolean thresholdReached) {
        if (heldMember == null || !heldMember.equals(memberTargetAt(x, y - contentTop()))) return false;
        if (thresholdReached && shakeStart == 0 && HuhuTalkClientSettings.isUiAnimationEnabled()) {
            shakeStart = System.nanoTime();
            PhoneOverlay.requestRedraw();
        }
        return true;
    }

    public void endMemberHold() {
        heldMember = null;
        if (shakeStart != 0) PhoneOverlay.requestRedraw();
        shakeStart = 0;
    }

    private int avatarShake(Actor actor, long sequence) {
        if (shakeStart == 0 || heldMember == null || heldMember.sequence() != sequence
                || !heldMember.actor().equals(actor) || !HuhuTalkClientSettings.isUiAnimationEnabled()) return 0;
        double progress = (System.nanoTime() - shakeStart) / (double) AVATAR_SHAKE_NANOS;
        if (progress >= 1) return 0;
        PhoneOverlay.requestRedraw();
        return (int) Math.round(2 * Math.sin(4 * Math.PI * progress) * (1 - progress));
    }

    private MemberTarget memberTargetAt(double x, double y) {
        if (memberMenuMotion.active() || demoGroup != null || group == null || removed || pending != null || contacts
                || media != null && media.viewing()) return null;
        int index = list.indexAt(x, y);
        if (index < 0) return null;
        int rowY = list.itemY(index);
        if (mode == Mode.MEMBERS) {
            Row row = memberRows.get(index);
            if (row == DETAIL_PREVIEW) {
                var grid = memberGrid(width());
                int slot = grid.slotAt(x, y - rowY);
                if (slot < 0 || slot >= grid.previewCount()) return null;
                Member member = group.members().get(slot);
                return new MemberTarget(member.actor(), member.name(), -1);
            }
            Member member = row.member();
            if (row.group() != null && member != null
                    && detailAvatar(0, rowY, list.itemY(index + 1) - rowY).contains(x, y)) {
                return new MemberTarget(member.actor(), member.name(), -1);
            }
        } else if (mode == Mode.CHAT && mentionStart < 0) {
            Row row = rows.get(index);
            Message message = row.message();
            if (message == null || message.type() == MessageType.CALL_RECORD) return null;
            var bubble = textBubble(row);
            int header = textHeaderHeight(index, row);
            int height = list.itemY(index + 1) - rowY;
            var avatar = messageAvatar(0, rowY, width(), height, header, bubble, ownMessage(message), chatViewportTop);
            if (avatar != null && avatar.contains(x, y)) return new MemberTarget(message.sender(), row.title(), message.sequence());
        }
        return null;
    }

    private ConversationArchive.Quote quoteAt(double x, double y) {
        if (!ConversationArchivePage.available()) return null;
        int index = list.indexAt(x, y);
        if (index < 0) return null;
        Row row = rows.get(index);
        Message message = row.message();
        if (message == null || message.type() == MessageType.CALL_RECORD) return null;
        var bubble = textBubble(row);
        var body = messageBody(row, bubble);
        int top = list.itemY(index) + textHeaderHeight(index, row);
        boolean own = ownMessage(message);
        var control = body.control();
        boolean hit = control != null && GroupChatMediaLayout.contains(
                ChatPage.textBubbleLeft(0, width(), control.bubbleWidth(), own, bubble.inset()),
                top, control.bubbleWidth(), control.bubbleHeight(), x, y);
        var item = isItem(row) ? itemMetrics(row, bubble, own) : null;
        hit |= item != null && GroupChatMediaLayout.contains(item.left(), top, item.width(), itemHeight(row), x, y);
        int captionLeft = item != null ? item.left()
                : ChatPage.textBubbleLeft(0, width(), body.captionWidth(), own, bubble.inset());
        hit |= GroupChatMediaLayout.contains(captionLeft,
                top + itemHeight(row) + body.captionOffset(), body.captionWidth(), body.captionHeight(), x, y);
        hit |= GroupChatMedia.isImage(message) && media.hitImage(message, x, y - top - body.imageOffset(),
                width(), own, bubble.inset());
        return hit ? ConversationArchive.Quote.from(new ConversationArchive.Row(
                group.id() + ":" + message.sequence(), message.sequence(), row.title(), GroupChat.archiveText(message))) : null;
    }

    @Override public boolean onLongPress(double x, double y) {
        if (memberMenuMotion.active()) return true;
        if (detail()) {
            MemberTarget target = memberTargetAt(x, y - contentTop());
            if (target == null || !detailIdle() || group.member(target.actor()) == null) return false;
            if (target.actor().equals(detailSelf().actor())) return true;
            menuActor = target.actor();
            menuShowsKick = detailOwner();
            menuAnchorX = (float) x;
            menuAnchorY = (float) (y - contentTop());
            memberMenuMotion.setOpen(true);
            return true;
        }
        if (mode != Mode.CHAT || demoGroup != null || removed || pending != null
                || mentionStart >= 0 || media.viewing()) return false;
        double localY = y - contentTop();
        if (localY >= chatDock(width(), contentViewHeight()).messageBottom()) return false;
        var target = memberTargetAt(x, localY);
        if (target != null) {
            Member member = group.member(target.actor());
            var player = Minecraft.getInstance().player;
            if (member != null && player != null && !Actor.player(player.getUUID()).equals(target.actor())) {
                syncMentionDraft();
                int cursor = mentions.cursor();
                insertMention(member, cursor, cursor);
                captureDraft();
            }
            return true;
        }
        var quote = quoteAt(x, localY);
        if (quote == null) return false;
        draftQuote = quote;
        quoteConnection = Minecraft.getInstance().getConnection();
        PhoneOverlay.requestRedraw();
        return true;
    }

    private boolean openMemberAt(double x, double y) {
        var target = memberTargetAt(x, y);
        if (target == null) return false;
        Actor actor = target.actor();
        var player = Minecraft.getInstance().player;
        if (player != null && Actor.player(player.getUUID()).equals(actor)) {
            SelfProfilePage.open();
        } else {
            var subject = actor.kind() == GroupChat.Kind.MAID
                    ? SpaceSubject.maid(actor.id().toString()) : SpaceSubject.player(actor.id());
            PhoneOverlay.pushPage(new ContactInfoPage(subject, target.name()));
        }
        return true;
    }

    private boolean clickChatRow(double x, double y) {
        int index = list.indexAt(x, y);
        if (index < 0) return false;
        Row row = rows.get(index);
        Message message = row.message();
        if (message == null || message.type() == MessageType.CALL_RECORD) return true;
        var bubble = textBubble(row);
        var body = messageBody(row, bubble);
        boolean own = ownMessage(message);
        int top = list.itemY(index) + textHeaderHeight(index, row);
        if (message.type() == MessageType.SPACE_POST) {
            if (demoGroup == null && !removed) {
                forwardBubbles.click(forwardBounds(row, bubble, 0, top, width(), own), message.attachment(), x, y);
            }
            return true;
        }
        if (GroupChatMedia.isImage(message)) {
            if (canShowMedia(message) && media.hitImage(message, x, y - top - body.imageOffset(),
                    width(), own, bubble.inset())) media.open(message);
            return true;
        }
        if (isItem(row)) {
            var item = itemMetrics(row, bubble, own);
            if (!removed && GroupChatMediaLayout.contains(item.left(), top, item.width(), itemHeight(row), x, y)) {
                PhoneOverlay.pushPage(GroupItemPage.inspect(group, message.attachment()));
            }
            return true;
        }
        var target = body.control() == null ? bubble : body.control();
        int left = ChatPage.textBubbleLeft(0, width(), target.bubbleWidth(), own, bubble.inset());
        if (GroupChatMediaLayout.contains(left, top, target.bubbleWidth(), target.bubbleHeight(), x, y)) {
            if (message.type() == MessageType.VOICE && canShowMedia(message)) media.open(message);
        }
        return true;
    }

    private void drawMessageAvatar(GuiGraphics g, Actor actor, int x, int y, int size, boolean modern) {
        if (demoGroup == null) {
            drawActorAvatar(g, actor, x, y, size, modern);
            return;
        }
        if (size <= 0) return;
        var subject = demoOwner.source.subject(actor.id());
        if (subject == null) {
            if (modern) ModernInbox.initial(g, x, y, size, "?");
            else g.fill(x, y, x + size, y + size, colors().cardBg());
        } else if (modern && subject.kind() == SpaceSubject.Kind.PLAYER) {
            ModernInbox.round(g, x, y, size, () -> demoOwner.avatar(g, subject, x, y, size, colors().cardBg()));
        } else if (modern) {
            ModernInbox.initial(g, x, y, size, demoOwner.name(subject));
        } else {
            demoOwner.avatar(g, subject, x, y, size, colors().cardBg());
        }
    }

    @Override public void onOpen() {
        itemPreviews.clear();
        resetInlinePlan();
        chatPop.reset();
        if (extensions != null) extensions.showSelectedGroupImage();
        if (demoGroup != null) return;
        historyLoaded = false;
        switch (mode) {
            case INBOX -> GroupInboxClient.refresh();
            case CHAT -> {
                if (!activeGroup(group.id())) break;
                if (ConversationTimeline.available()) {
                    long tail = messages.isEmpty() ? cleared : messages.lastKey();
                    if (GroupChatResume.refresh(itemSentWhileCovered || resumeRequested,
                            inboxLatest(), coveredLatest, tail)) {
                        historyLoaded = !messages.isEmpty();
                        resumeRequested = true;
                        loadWindow(Direction.LATEST, true);
                    } else if (messages.isEmpty()) loadWindow(anchor == null ? Direction.LATEST : Direction.AROUND);
                    else historyLoaded = true;
                } else request(Action.HISTORY, 0, "", List.of());
            }
            case MEMBERS -> { if (detail()) detailRefresh(); else requestCandidates(); }
            case NEARBY -> { }
        }
    }

    @Override public void onClose() {
        memberMenuMotion.reset();
        menuActor = null;
        endMemberHold();
        itemPreviews.clear();
        forwardBubbles.close();
        resetInlinePlan();
        if (extensions != null) extensions.closeGroupExtensions();
        if (demoGroup != null) {
            media.clear();
            return;
        }
        if (mode == Mode.CHAT && activeGroup(group.id())) coveredLatest = inboxLatest();
        timeline.clear();
        goalControls.reset();
        playback.discardNotices();
        if (playback.flush()) rebuildMessages();
        if (media != null) media.clear();

    }

    boolean canShowMedia(Message message) {
        if (demoGroup != null) return message != null && GroupChatMedia.isImage(message)
                && demoGroup.messages().contains(message) && PhoneOverlay.getCurrentPage() == this;
        return message != null && message.type().media() && !removed && message.equals(messages.get(message.sequence()))
                && PhoneOverlay.isVisible() && PhoneOverlay.getCurrentPage() == this;
    }

    void groupMediaFailed() {
        feedback = label("media.failed");
        PhoneOverlay.showBubble(feedback);
        PhoneOverlay.requestRedraw();
    }

    private boolean hasImageVisionRow() {
        return mode == Mode.CHAT && !removed && group.members().stream()
                .anyMatch(member -> member.actor().kind() == GroupChat.Kind.MAID);
    }

    private boolean imageSending;

    enum GroupTool {
        ITEMS(com.huhutalk.client.render.CallIcon.FILE, "gui.huhutalk.file_transfer.title"),
        VOICE(com.huhutalk.client.render.CallIcon.ANSWER, "gui.huhutalk.chat.tool_audio_call"),
        VIDEO(com.huhutalk.client.render.CallIcon.VIDEO, "gui.huhutalk.chat.tool_video_call");

        final com.huhutalk.client.render.CallIcon icon;
        final String labelKey;

        GroupTool(com.huhutalk.client.render.CallIcon icon, String labelKey) {
            this.icon = icon;
            this.labelKey = labelKey;
        }
    }

    List<GroupTool> groupExtraTools() {
        var tools = new ArrayList<GroupTool>();
        tools.add(GroupTool.ITEMS);
        if (com.huhutalk.client.voice.GroupVideoClient.voiceAvailable()) tools.add(GroupTool.VOICE);
        if (com.huhutalk.client.voice.GroupVideoClient.available()) tools.add(GroupTool.VIDEO);
        return tools;
    }

    void openGroupTool(GroupTool tool) {
        switch (tool) {
            case ITEMS -> {
                if (!activeGroup(group.id())) return;
                String caption = input.value();
                UUID id = group.id();
                PhoneOverlay.pushPage(GroupItemPage.send(extensions, group, caption, () -> {
                    if (removed || !group.id().equals(id)
                            || chatConnection != Minecraft.getInstance().getConnection()) return;
                    itemSentWhileCovered = true;
                    if (input.value().equals(caption)) input.value("");
                }));
            }
            case VOICE, VIDEO -> PhoneOverlay.pushPage(new GroupCallPage(group, tool == GroupTool.VOICE));
        }
    }

    void sendMedia(MessageType type, byte[] bytes) {
        if (removed || PhoneOverlay.getCurrentPage() != this) return;
        String caption = type == MessageType.IMAGE ? input.value() : "";
        GroupMediaClient.send(group.id(), type, caption, bytes).whenComplete((result, failure) -> {
            if (PhoneOverlay.getCurrentPage() != this) return;
            if (failure != null) {
                groupMediaFailed();
            } else if (type == MessageType.IMAGE && input.value().equals(caption)) {
                input.value("");
            }
            PhoneOverlay.requestRedraw();
        });
    }

    boolean voiceRecording() {
        return voiceSource != null && !voiceReleased && capturedVoice == null;
    }

    boolean voiceProcessing() {
        return voiceSource != null && !voiceRecording();
    }

    private boolean canRecordVoice() {
        return !removed && GroupMediaClient.available() && !imageSending
                && PhoneOverlay.isVisible() && PhoneOverlay.getCurrentPage() == this
                && Minecraft.getInstance().isWindowActive() && Minecraft.getInstance().screen == null;
    }

    public boolean beginGroupVoice(double x, double y, ChatPage.VoiceSource source) {
        if (extensions == null || media.viewing() || mentionStart >= 0
                || !extensions.hitsGroupVoiceButton(x, y - contentTop() - contentViewHeight())) return false;
        if (voiceSource != null) return true;
        if (!canRecordVoice()) {
            groupMediaFailed();
            return true;
        }
        long generation = ++voiceGeneration;
        if (recorder.start(new PlayerVoiceRecorder.Listener() {
            @Override public void onAudio(byte[] wav) {
                if (generation != voiceGeneration) return;
                capturedVoice = wav;
                if (voiceReleased) submitGroupVoice();
                PhoneOverlay.requestRedraw();
            }

            @Override public void onFailure(PlayerVoiceRecorder.Failure failure) {
                if (generation != voiceGeneration) return;
                cancelGroupVoice();
                showVoiceFailure();
            }
        })) {
            voiceSource = source;
            HuhuTalkSounds.playVoiceHold();
        } else {
            showVoiceFailure();
        }
        PhoneOverlay.requestRedraw();
        return true;
    }

    public void endGroupVoice(ChatPage.VoiceSource source, boolean cancelled) {
        if (voiceSource != source || voiceReleased) return;
        if (cancelled || !canRecordVoice()) {
            cancelGroupVoice();
        } else {
            voiceReleased = true;
            if (capturedVoice == null) recorder.finish();
            else submitGroupVoice();
            PhoneOverlay.requestRedraw();
        }
    }

    private void submitGroupVoice() {
        byte[] wav = capturedVoice;
        cancelGroupVoice();
        if (canRecordVoice()) sendMedia(MessageType.VOICE, wav);
    }

    public boolean cancelGroupVoice() {
        if (voiceSource == null) return false;
        ++voiceGeneration;
        voiceSource = null;
        voiceReleased = false;
        capturedVoice = null;
        recorder.cancel();
        PhoneOverlay.requestRedraw();
        return true;
    }

    private void showVoiceFailure() {
        PhoneOverlay.showBubble(PhoneText.tr("gui.huhutalk.chat.voice_recording_failed"));
    }

    @Override public void onPhoneHidden() {
        itemPreviews.clear();
        forwardBubbles.close();
        if (extensions != null) extensions.closeGroupExtensions();
    }

    private void request(Action action, long cursor, String text, List<Actor> actors) {
        if (pending != null || removed) return;
        boolean creation = action == Action.NEARBY_OPEN || action == Action.NEARBY_JOIN
                || action == Action.NEARBY_FINISH || action == Action.CREATE_FROM_CONTACTS;
        boolean greeting = action == Action.CREATE_FROM_CONTACTS && createGreeting;
        Request request = creation && retryCreation != null && retryCreation.action() == action
                && retryCreation.text().equals(text) && retryCreation.selected().equals(actors)
                && retryGreeting == greeting ? retryCreation
                : new Request(UUID.randomUUID(), action, group == null ? null : group.id(),
                        cursor, text, actors, null, null, List.of(), null);
        if (creation && request != retryCreation) {
            retryCreation = request;
            retryGreeting = greeting;
            retryStarted = System.nanoTime();
        }
        if (action == Action.NEARBY_OPEN) submittedRoomCode = text;
        if (detail() && (action == Action.SET_MUTED || action == Action.CLEAR_HISTORY)) detailOptions = null;
        beginRequest(request);
        if (greeting) {
            PacketDistributor.sendToServer(new com.huhutalk.network.GroupAutonomyPayloads.CreateGreetingRequest(request));
        } else {
            PacketDistributor.sendToServer(request.payload());
        }
    }

    private void beginRequest(Request request) {
        pending = request.id();
        pendingAction = request.action();
        pendingUntil = System.nanoTime() + 8_000_000_000L;
        feedback = "";
    }

    private void requestCandidates() {
        nextCandidates = System.nanoTime() + 200_000_000L;
        candidateStalled = false;
        request(group == null ? (contacts ? Action.CONTACTS : Action.CANDIDATES) : Action.INVITE_CANDIDATES, candidateCursor, "", List.of());
    }

    private static void checkNoticeConnection() {
        var connection = Minecraft.getInstance().getConnection();
        if (connection != noticeConnection) {
            noticeConnection = connection;
            pendingOuterNotice = null;
            observedSequences.clear();
        }
    }

    public static void receive(Response response, Player player) {
        if (player == null || player != Minecraft.getInstance().player) return;
        GroupSchedulingPage.receiveScheduling(response, player);
        checkNoticeConnection();
        if (noticeConnection != null && response.request() == null && response.status() == Status.OK
                && response.groups().size() == 1) {
            // The live push precedes its recipient-specific OptionsUpdate.
            pendingOuterNotice = null;
            UUID id = response.groups().get(0).id();
            var row = GroupInboxClient.row(id);
            long latest = observedSequences.getOrDefault(id, 0L);
            if (row != null && row.latest() != null) latest = Math.max(latest, row.latest().sequence());
            long newest = latest;
            var self = Actor.player(player.getUUID());
            for (Message message : response.messages()) {
                newest = Math.max(newest, message.sequence());
                if (message.sequence() > latest && message.type() != MessageType.CALL_RECORD
                        && !message.sender().equals(self)) pendingOuterNotice = id;
            }
            if (newest > latest) observedSequences.put(id, newest);
        }
        if (PhoneOverlay.getCurrentPage() instanceof GroupChatPage page && page.demoGroup == null) page.apply(response);
    }

    public static void receive(OptionsUpdate update, Player player) {
        if (player == null || player != Minecraft.getInstance().player) return;
        checkNoticeConnection();
        if (update.group().equals(pendingOuterNotice)) {
            pendingOuterNotice = null;
            boolean open = PhoneOverlay.isVisible() && PhoneOverlay.getCurrentPage() instanceof GroupChatPage page
                    && page.mode == Mode.CHAT && !page.removed && page.group != null
                    && page.group.id().equals(update.group());
            if (!open && !update.removed() && !update.muted() && update.notice() != Notice.NONE) {
                HuhuTalkSounds.playMsgReceiveOuter();
            }
        }
        if (PhoneOverlay.getCurrentPage() instanceof GroupChatPage page && page.group != null
                && page.group.id().equals(update.group())) {
            if (page.detail() && !update.removed()) page.detailOptions = update;
            if (page.detail() && page.composer != null) page.composer.applyHistoryOptions(update);
            if (update.notice() != Notice.NONE && !page.removed && PhoneOverlay.isVisible()) {
                page.playback.authorizeBatch();
                PhoneOverlay.requestRedraw();
            } else if (update.muted()) {
                page.playback.discardNotices();
            }
            page.applyHistoryOptions(update);
        }
    }

    private void applyHistoryOptions(OptionsUpdate update) {
        if (update.removed()) {
            removeMembership();
        } else if (update.clearedThrough() > cleared) {
            cleared = update.clearedThrough();
            messages.headMap(cleared, true).clear();
            playback.clearThrough(cleared);
            if (media != null) media.clear();
        }
        if (mode == Mode.CHAT) rebuildMessages();
        PhoneOverlay.requestRedraw();
    }

    private void removeMembership() {
        cancelGroupVoice();
        removed = true;
        forwardBubbles.close();
        mentionStart = -1;
        playback.discardNotices();
        messages.clear();
        playback.flush();
        if (media != null) media.clear();
        feedback = label("removed");
    }

    private void apply(Response response) {
        boolean matched = pending != null && pending.equals(response.request());
        if (!matched && response.request() != null) return;
        if (matched) pending = null;
        if (response.status() != Status.OK) {
            if (matched) clearSubmittedDraft();
            if (matched && response.status() != Status.BUSY && response.status() != Status.ERROR) retryCreation = null;
            if (matched) {
                if (mode == Mode.NEARBY && pendingAction == Action.NEARBY_JOIN && response.status() == Status.DENIED) {
                    feedback = tr("nearby_missing");
                } else if (mode == Mode.NEARBY && pendingAction == Action.NEARBY_FINISH && response.status() == Status.CONFLICT) {
                    feedback = tr("nearby_no_participants");
                } else if (mode == Mode.NEARBY && pendingAction == Action.NEARBY_FINISH && response.status() == Status.DENIED) {
                    feedback = tr("nearby_unavailable");
                } else if (mode == Mode.CHAT && pendingAction == Action.HISTORY && response.status() == Status.DENIED) {
                    removeMembership();
                    rebuildMessages();
                } else {
                    feedback = label("status." + response.status().name().toLowerCase(Locale.ROOT));
                }
            }
            return;
        }
        if (mode == Mode.NEARBY && matched) {
            retryCreation = null;
            if (pendingAction == Action.NEARBY_OPEN) {
                roomExpires = retryStarted + 60_000_000_000L;
                roomCode = submittedRoomCode;
                feedback = tr("nearby_opened");
            } else if (pendingAction == Action.NEARBY_JOIN) {
                feedback = tr("nearby_joined");
            } else if (pendingAction == Action.NEARBY_FINISH && !response.groups().isEmpty()) {
                retryCreation = null;
                Group created = response.groups().get(0);
                PhoneOverlay.popPage();
                PhoneOverlay.pushPage(new GroupChatPage(Mode.CHAT, created));
            }
            return;
        }
        if (detail()) {
            for (Group updated : response.groups()) {
                if (!updated.id().equals(group.id())) continue;
                group = updated;
                selected.removeIf(actor -> updated.member(actor) != null);
                if (composer != null) {
                    if (!matched) composer.apply(response);
                    else composer.group = updated;
                }
                if (detailSelf() == null) removeMembership();
            }
            if (matched && pendingAction == Action.OPTIONS) detailReady = detailOptions != null;
            if (matched && pendingAction == Action.LEAVE) {
                removeMembership();
                if (composer != null && !composer.removed) composer.removeMembership();
                PhoneOverlay.popPage();
            } else if (matched && pendingAction == Action.INVITE) {
                detailView(DetailView.OVERVIEW);
            } else if (matched && pendingAction == Action.INVITE_CANDIDATES) {
                for (Member candidate : response.candidates()) rows.add(new Row(candidate.name(), "", null, candidate, null));
                candidateCursor += response.candidates().size();
                more = response.more() && !response.candidates().isEmpty();
            }
            PhoneOverlay.requestRedraw();
            return;
        }
        if (mode == Mode.MEMBERS && matched) {
            if ((pendingAction == Action.CREATE || pendingAction == Action.CREATE_FROM_CONTACTS) && !response.groups().isEmpty()) {
                Group created = response.groups().get(0);
                PhoneOverlay.popPage();
                PhoneOverlay.pushPage(new GroupChatPage(Mode.CHAT, created));
            } else {
                for (Member member : response.candidates()) rows.add(new Row(member.name(), "", null, member, null));
                candidateCursor += response.candidates().size();
                more = response.more();
                if (contacts && more && response.candidates().isEmpty()) candidateStalled = true;
                list.invalidateLayout();
            }
            return;
        }
        if (mode != Mode.CHAT || removed || response.groups().isEmpty()
                || !response.groups().get(0).id().equals(group.id())) return;
        Group updated = response.groups().get(0);
        var player = Minecraft.getInstance().player;
        if (player == null || updated.member(Actor.player(player.getUUID())) == null) {
            removeMembership();
            rebuildMessages();
            return;
        }
        group = updated;
        boolean firstHistory = !historyLoaded && messages.isEmpty();
        if (matched && pendingAction == Action.HISTORY) chatPop.reset();
        boolean live = !matched && historyLoaded && PhoneOverlay.isVisible() && !media.viewing();
        boolean animate = live && HuhuTalkClientSettings.isMessageAnimationEnabled();
        long previous = messages.isEmpty() ? cleared : messages.lastKey();
        long now = playback.now();
        boolean atEnd = scrollToLatest || list.scrollOffset() >= list.maxScroll();
        if (!matched) playback.startBatch();
        for (Message message : response.messages()) {
            long sequence = message.sequence();
            if (sequence <= cleared) continue;
            var existing = messages.putIfAbsent(sequence, message);
            if (existing != null) {
                if (message.type() == MessageType.SPACE_POST || existing.type() == MessageType.SPACE_POST) {
                    messages.put(sequence, message);
                }
                continue;
            }
            if (sequence <= previous || matched && pendingAction == Action.HISTORY) continue;
            previous = sequence;
            if (message.type() == MessageType.CALL_RECORD) continue;
            if (live && atEnd && !message.sender().equals(Actor.player(player.getUUID()))) {
                playback.addToBatch(sequence);
            }
            if (message.sender().kind() == GroupChat.Kind.PLAYER) {
                playback.flush();
            } else if (live && message.sender().kind() == GroupChat.Kind.MAID) {
                if (animate && message.type() == MessageType.TEXT) {
                    playback.enqueue(sequence, message.text(), now,
                            HuhuTalkClientSettings.getCharTypingMs(), HuhuTalkClientSettings.getMaxTypingMs());
                }
            }
        }
        if (matched && pendingAction == Action.HISTORY) {
            historyLoaded = true;
            more = response.more();
        }
        boolean sent = matched && GroupChatSend.isSend(pendingAction);
        if (sent) {
            acknowledgedDraft = submittedDraft;
            acknowledgedQuote = submittedQuote;
            clearSubmittedDraft();
            clearAcknowledgedDraft();
        }
        scrollToLatest = firstHistory || !matched && atEnd || sent;
        rebuildMessages();
    }

    public boolean isMaidTyping(String stableId) {
        if (demoGroup != null) return false;
        if (mode != Mode.CHAT || removed || media.viewing()
                || !HuhuTalkClientSettings.isMessageAnimationEnabled()) return false;
        var message = messages.get(playback.nextSequence());
        return message != null && message.sender().kind() == GroupChat.Kind.MAID
                && message.sender().id().toString().equals(stableId);
    }

    private static String callDuration(Message message) {
        return PhoneText.tr("gui.huhutalk.call.history.duration", message.text());
    }

    private void updateAutonomyNotice() {
        AutonomyService.State next = null;
        if (!removed && PhoneOverlay.getCurrentPage() == this && PhoneOverlay.isPhoneEntered()
                && AutonomyClient.bind(group.id())) {
            AutonomyClient.pending();
            AutonomyClient.poll();
            if (!timeline.newer && AutonomyClient.notice() != AutonomyService.Notice.NONE) {
                next = AutonomyClient.state();
            }
        }
        if (java.util.Objects.equals(autonomyState, next)) return;
        boolean follow = autonomyState == null && next != null && list.scrollOffset() >= list.maxScroll();
        autonomyState = next;
        rows.remove(AUTONOMY_ROW);
        if (next != null) rows.add(AUTONOMY_ROW);
        list.invalidateLayout();
        scrollToLatest |= follow;
        PhoneOverlay.requestRedraw();
    }

    private boolean clickAutonomyNotice(double x, double y) {
        int index = list.indexAt(x, y);
        if (index < 0 || rows.get(index) != AUTONOMY_ROW) return false;
        var shown = autonomyState.notice();
        if (removed || !AutonomyClient.bind(group.id()) || AutonomyClient.notice() != shown) return true;
        int hit = AutonomyNotice.hit(font(), width(), list.itemY(index), x, y, shown, autonomyState);
        if (hit == 0 || AutonomyNotice.allowed(AutonomyClient.state(), shown, hit)) {
            AutonomyClient.dismissNotice(shown);
            updateAutonomyNotice();
            if (hit > 0) AutonomyPage.openConfirm(group.id(), AutonomyNotice.action(shown, hit));
        }
        return true;
    }

    private void rebuildMessages() {
        rows.clear();
        textBubbles.clear();
        mediaLayouts.clear();
        for (Message message : messages.values()) {
            if (playback.waiting(message.sequence()) && message.sequence() != playback.nextSequence()) continue;
            Member author = group.member(message.sender());
            String text = switch (message.type()) {
                case SPACE_POST -> "";
                case CALL_RECORD -> callDuration(message);
                case TEXT -> message.sender().kind() == GroupChat.Kind.MAID && message.replyTurn() == null
                        ? PhoneText.system(message.text()) : message.text();
                default -> message.text();
            };
            if (playback.waiting(message.sequence())) text = PhoneText.tr("gui.huhutalk.chat.typing");
            rows.add(new Row(author == null ? label("former_member") : author.name(), text, null, null, message));
        }
        if (autonomyState != null) rows.add(AUTONOMY_ROW);
        list.invalidateLayout();
        PhoneOverlay.requestRedraw();
    }

    @Override protected void renderContent(GuiGraphics graphics, int x, int y, int width, int height, float partialTick) {
        if (demoGroup != null) {
            renderDemo(graphics, x, y, width, height);
            return;
        }
        boolean followComposerResize = mode == Mode.CHAT && !timeline.newer && list.scrollOffset() >= list.maxScroll();
        if (mode == Mode.CHAT) refreshTextLayout(width);
        timeline.tick();
        if (pending != null && System.nanoTime() - pendingUntil >= 0) {
            pending = null;
            if (detail()) detailReady = false;
            clearSubmittedDraft();
            feedback = label("timeout");
        }
        if (mode == Mode.INBOX) {
            rows.clear();
            textBubbles.clear();
            mediaLayouts.clear();
            for (Summary row : GroupInboxClient.rows()) {
                String name = row.group().name();
                if (row.unread() > 0) name += " (" + row.unread() + ")";
                var latest = row.latest();
                String preview = latest != null && latest.type() == MessageType.CALL_RECORD ? callDuration(latest) : "";
                rows.add(new Row(name, preview, row.group(), null, null));
            }
            list.invalidateLayout();
        }
        int bar = bar();
        ChatDock chat = mode == Mode.CHAT ? chatDock(width, height) : null;
        GroupChatLayout.Dock dock = chat == null ? null : chat.dock();
        if (mode == Mode.NEARBY || contacts) {
            renderCreation(graphics, x, y, width, height);
            return;
        }
        if (detail()) {
            renderDetail(graphics, x, y, width, height);
            if (memberMenuMotion.active()) renderMemberMenu(graphics, x, y, width, height);
            return;
        }
        int footer = mode == Mode.INBOX ? 0 : mode == Mode.CHAT ? height - chat.messageBottom() : bar;
        int top = schedulingPicker ? 0 : mode == Mode.MEMBERS && group != null ? 0 : contacts ? 2 * bar : bar;
        if (media != null) {
            boolean atEnd = scrollToLatest || followComposerResize
                    || list.scrollOffset() >= list.maxScroll();
            if (!atEnd || media.viewing() || !PhoneOverlay.isVisible() || PhoneOverlay.getCurrentPage() != this) {
                playback.discardNotices();
            }
            boolean changed = PhoneOverlay.getCurrentPage() == this && PhoneOverlay.isVisible()
                    && !media.viewing() && HuhuTalkClientSettings.isMessageAnimationEnabled()
                    ? playback.advance(playback.now()) : playback.flush();
            if (changed) {
                scrollToLatest = atEnd;
                rebuildMessages();
            }
            if (media.viewing()) {
                media.drawViewer(graphics, font(), x, y, width, height, bar);
                return;
            }
            media.beginFrame();
        }
        if (mode == Mode.CHAT) updateAutonomyNotice();
        String hint = mode == Mode.CHAT ? chatHint() : "";
        if (mode == Mode.CHAT) {
            top = chat.hintHeight();
            graphics.fill(x, y, x + width, y + height, ChatPage.chatBackground());
            setChatViewport(y, width, top, height - footer);
        } else {
            list.setViewport(0, top, width, Math.max(0, height - top - footer));
        }
        if (centerAnchor && anchor != null && mode == Mode.CHAT && chatViewportBottom > chatViewportTop) {
            for (int i = 0; i < rows.size(); i++) {
                Row row = rows.get(i);
                if (row.message() == null || row.message().sequence() != anchor.sequence()) continue;
                int center = (list.itemY(i) + list.itemY(i + 1)) / 2;
                list.setScrollOffset(list.scrollOffset() + center - (chatViewportTop + chatViewportBottom) / 2);
                break;
            }
            centerAnchor = false;
            scrollToLatest = false;
        } else if (scrollToLatest || followComposerResize) {
            list.setScrollOffset(Integer.MAX_VALUE);
            scrollToLatest = false;
        }
        if (mode == Mode.CHAT) {
            int size = rows.size() - (autonomyState == null ? 0 : 1);
            // The typing placeholder shares its sequence with the eventual message.
            // Only count a new bubble once its body is actually visible.
            if (size > 0 && playback.waiting(rows.get(size - 1).message().sequence())) size--;
            chatPop.observe(size, size == 0 ? null : rows.get(size - 1).message().sequence(),
                    historyLoaded && PhoneOverlay.getCurrentPage() == this
                            && list.scrollOffset() >= list.maxScroll() && !timeline.newer && retryWindow == null);
        }
        revealSound = false;
        list.render(graphics, x, y);
        if (revealSound) HuhuTalkSounds.playMsgReceiveUi();
        if (media != null && PhoneOverlay.getCurrentPage() == this) media.tick();
        if (mode == Mode.INBOX) {
            if (!schedulingPicker) button(graphics, "new", x, y, width);
        } else if (mode == Mode.CHAT) {
            if (!removed) goalControls.render(graphics, font(), x, y + height - footer, width);
            if (top > 0) fittedLabel(graphics, hint, x, y, width, top, colors().textSecondary(), rowScale());
            renderComposer(graphics, x, y, width, height, chat);
            chat.quoteDock().render(graphics, font(), x, y + dock.inputY(), chat.quote());
            if (!removed) extensions.renderGroupExtensions(graphics, font(), x, y + height, width);
            if (!messages.isEmpty() && messages.lastKey() > marked) {
                marked = messages.lastKey();
                PacketDistributor.sendToServer(new ReadThrough(group.id(), marked));
            }
        } else {
            if (group == null) {
                if (contacts) nearbyButton(graphics, createGreeting ? "create_greeting_on" : "create_greeting_off", x, y + bar, width);
                input.placeholder(label("name"));
                input.maxLength(GroupChat.MAX_NAME).bounds(0, 0, width, bar);
                input.render(graphics, x, y);
            }
            button(graphics, group == null ? "create" : "invite", x, y + height - bar, width / 2);
            if (more) button(graphics, "more", x + width / 2, y + height - bar, width - width / 2);
        }
        if (mode != Mode.CHAT && !feedback.isEmpty()) PhoneText.drawCenteredIn(graphics, font(), feedback, x, y + top,
                width, bar, colors().textSecondary(), rowScale());
    }

    private void renderMemberAction(GuiGraphics g, int index, Row row, int x, int y, int width, boolean hovered) {
        if (row == DETAIL_PLAN) {
            var panel = inlineRhythmPanel();
            if (panel != null) {
                if (panel.confirming())
                    SpaceSettingsLayout.render(g, font(), inlineConfirmation(width), x, y, colors());
                else panel.render(g, x, y, width, colors());
            }
            return;
        }
        if (row == DETAIL_PREVIEW) {
            var grid = memberGrid(width);
            int pad = grid.inset();
            ModernProfile.card(g, x, y, width, grid.height());
            int identitySize = Math.min(grid.avatarSize(), bar());
            GroupAvatar.draw(g, group, x + pad, y + (bar() - identitySize) / 2, identitySize, colors().cardBg());
            int nameWidth = Math.max(0, width - 3 * pad - identitySize - 4);
            String groupName = PhoneText.truncate(font(), group.name(), nameWidth, rowScale());
            PhoneText.drawCenteredIn(g, font(), groupName, x + 2 * pad + identitySize, y,
                    nameWidth, bar(), colors().textPrimary(), rowScale());
            int link = grid.linkX();
            fittedLabel(g, tr("detail.members"), x, y + bar(), link, bar(), colors().textSecondary(), rowScale());
            fittedLabel(g, tr("detail.all", group.members().size()) + " ›", x + link, y + bar(),
                    width - link, bar(), colors().accent(), rowScale());
            for (int slot = 0; slot <= grid.previewCount(); slot++) {
                int left = x + grid.left(slot);
                int top = y + grid.top(slot);
                int size = grid.avatarSize();
                int avatarX = left + (grid.cellWidth() - size) / 2;
                boolean invite = slot == grid.previewCount();
                String name;
                int color = colors().textPrimary();
                if (invite) {
                    name = label("invite");
                    color = canInviteDetail() ? colors().accent() : colors().textMuted();
                    PhoneShapes.fillRoundedRect(g, avatarX, top, size, size, size / 2, colors().divider());
                    fittedLabel(g, "+", avatarX, top, size, size, color, rowScale());
                } else {
                    var member = group.members().get(slot);
                    name = member.name();
                    drawActorAvatar(g, member.actor(), avatarX + avatarShake(member.actor(), -1), top, size, true);
                }
                fittedLabel(g, name, left, top + size, grid.cellWidth(), grid.cellHeight() - size, color, rowScale());
            }
            return;
        }
        if (detailHeadings.contains(row)) {
            if (detailView == DetailView.OVERVIEW) {
                int pad = Math.min(creationPad(), width / 3);
                ModernInbox.line(g, row.title(), x + pad, y + bar() / 2,
                        width - 2 * pad, .83f, ModernInbox.muted());
            } else {
                fittedLabel(g, row.title(), x, y, width, bar(), colors().textSecondary(), rowScale());
            }
            return;
        }
        if (detailView == DetailView.OVERVIEW) {
            renderDetailSetting(g, index, row, x, y, width, hovered);
        } else {
            creationButton(g, row.title(), x + 2, y, Math.max(1, width - 4), bar(), detailActions.containsKey(row));
        }
    }

    private GroupSettingsRowLayout detailSettingLayout(int width, int controlWidth, int valueWidth) {
        return GroupSettingsRowLayout.create(width, creationPad(), controlWidth, valueWidth);
    }

    private GroupSettingsRowLayout detailMuteLayout(int width) {
        return detailSettingLayout(width, detailMute.preferredWidth(font()), 0);
    }

    private void renderDetailSetting(GuiGraphics g, int index, Row row, int x, int y, int width, boolean hovered) {
        boolean enabled = detailActions.containsKey(row);
        boolean mute = row == DETAIL_MUTE;
        boolean danger = row == detailClear || row == detailLeave;
        String arrow = "\u203a";
        float scale = PhoneText.scale(.9f);
        var layout = mute ? detailMuteLayout(width) : detailSettingLayout(width,
                PhoneText.width(font(), arrow, scale), PhoneText.width(font(), row.text(), scale));
        int pad = layout.inset();
        boolean first = index == 0 || detailHeadings.contains(memberRows.get(index - 1))
                || memberRows.get(index - 1) == DETAIL_PLAN || memberRows.get(index - 1) == DETAIL_PREVIEW;
        boolean last = index + 1 == memberRows.size() || detailHeadings.contains(memberRows.get(index + 1))
                || memberRows.get(index + 1) == DETAIL_PLAN;
        int fill = enabled && hovered ? ModernInbox.bubble(false) : ModernInbox.paper();
        int radius = Math.min(PhoneText.px(10), bar() / 2);
        PhoneShapes.fillRoundedRect(g, x + pad, y, width - 2 * pad, bar(), radius, fill);
        if (!last) g.fill(x + pad, y + bar() / 2, x + width - pad, y + bar(), fill);
        if (!first) {
            g.fill(x + pad, y, x + width - pad, y + bar() / 2, fill);
            g.fill(x + pad, y, x + width - pad, y + 1, ModernInbox.bubble(false));
        }
        int ink = !enabled ? ModernInbox.muted() : danger ? colors().dangerBg() : ModernInbox.ink();
        ModernInbox.line(g, mute ? tr("detail.mute") : row.title(), x + pad * 2, y + bar() / 2,
                layout.labelWidth(), .9f, ink);
        if (mute) {
            int sh = Math.min(bar(), Math.min(layout.controlWidth() / 2, detailMute.preferredHeight(font())));
            detailMute.colors(enabled ? ModernInbox.rose() : colors().textMuted(),
                    enabled ? colors().textMuted() : colors().divider());
            detailMute.setValue(detailOptions != null && detailOptions.muted());
            detailMute.bounds(layout.controlX(), (bar() - sh) / 2, layout.controlWidth(), sh);
            detailMute.render(g, x, y);
        } else {
            String value = PhoneText.truncate(font(), row.text(), layout.valueWidth(), scale);
            ModernInbox.line(g, value, x + layout.valueX() + layout.valueWidth() - PhoneText.width(font(), value, scale),
                    y + bar() / 2, layout.valueWidth(), .9f, ModernInbox.muted());
            ModernInbox.line(g, arrow, x + layout.controlX(), y + bar() / 2, layout.controlWidth(), .9f, ink);
        }
    }

    private Member menuMember() {
        if (menuActor == null || !detail() || !detailIdle() || menuActor.equals(detailSelf().actor())
                || menuShowsKick != detailOwner()) return null;
        return group.member(menuActor);
    }

    private void renderMemberMenu(GuiGraphics g, int x, int y, int width, int height) {
        Member member = menuMember();
        if (member == null) {
            memberMenuMotion.reset();
            menuActor = null;
            return;
        }
        int pad = creationPad(), w = Math.max(1, width - 2 * pad);
        int row = bar(), count = menuShowsKick ? 4 : 3;
        int h = count * row;
        int top = Math.max(0, Math.min(Math.round(menuAnchorY - row / 2f), height - h));
        var layout = memberMenuMotion.frame(menuAnchorX, menuAnchorY, pad, top, w, h, height);
        if (layout == null) {
            if (!memberMenuMotion.active()) menuActor = null;
            return;
        }
        g.fill(x, y, x + width, y + height, 0x77000000);
        g.pose().pushPose();
        try {
            layout.translate(g, x, y);
            if (ChatPage.modern()) ModernProfile.card(g, 0, 0, w, h);
            else PhoneShapes.fillRoundedRect(g, 0, 0, w, h, pad, colors().cardBg());
            fittedLabel(g, member.name(), pad, 0, w - 2 * pad, row,
                    ChatPage.modern() ? ModernInbox.ink() : colors().textPrimary(), PhoneText.scale(.85f));
            for (int i = 1; i < count; i++) {
                boolean cancel = i == count - 1, danger = i == 2 && !cancel;
                String label = tr(cancel ? "cancel" : danger ? "kick" : "private_chat");
                if (ChatPage.modern()) {
                    int bg = cancel ? 0xFFF1EDF1 : danger ? 0xFFFFE7E8 : ThemeManager.modern(0xFFF9E3ED);
                    int ink = cancel ? ModernInbox.muted() : danger ? 0xFFB52640 : ModernInbox.rose();
                    PhoneShapes.fillRoundedRect(g, pad, i * row + 1, w - 2 * pad, row - 3,
                            Math.min(row / 3, PhoneText.px(5)), bg);
                    ModernProfile.center(g, label, pad, i * row + row / 2, w - 2 * pad, .88f, ink);
                } else creationButton(g, label, pad, i * row, w - 2 * pad, row, true);
            }
        } finally {
            g.pose().popPose();
        }
    }

    private boolean clickMemberMenu(double x, double y) {
        if (!memberMenuMotion.active()) return false;
        int row = memberMenuMotion.rowAt(x, y, bar(), width(), contentViewHeight());
        if (row == 0) return true;
        Member member = menuMember();
        if (member != null && (row == 1 || row == 2 && menuShowsKick)) {
            memberMenuMotion.reset();
            menuActor = null;
            if (row == 1) {
                Actor actor = member.actor();
                PhoneOverlay.pushPage(actor.kind() == GroupChat.Kind.PLAYER
                        ? new ChatPage(actor.id(), member.name())
                        : new ChatPage(actor.id().toString(), member.name()));
            } else confirmDetail(Action.KICK, member);
        } else dismissMemberMenu();
        return true;
    }

    private void renderDetail(GuiGraphics g, int x, int y, int w, int h) {
        updateInlinePlan();
        prepareDetail();
        int footer = Math.max(0, h - bar());
        if (!removed && (detailView == DetailView.EDIT || detailView == DetailView.CONFIRM)) {
            if (detailView == DetailView.EDIT) {
                input.maxLength(GroupChat.MAX_NAME).bounds(2, 0, Math.max(1, w - 4), bar());
                input.render(g, x, y);
            } else {
                String title = tr(detailAction == Action.KICK ? "detail.kick" :
                        detailAction == Action.LEAVE ? "detail.leave" : "detail.clear",
                        kickTarget == null ? "" : kickTarget.name());
                fittedLabel(g, title, x, y, w, bar(), colors().textPrimary(), rowScale());
            }
            creationButton(g, tr("detail.cancel"), x, y + footer, w / 2, bar(), true);
            creationButton(g, tr("detail.confirm"), x + w / 2, y + footer, w - w / 2, bar(), canSubmitDetail());
        } else {
            boolean invite = !removed && detailView == DetailView.INVITE;
            boolean status = pending != null || !feedback.isEmpty();
            int bottom = invite ? footer : h;
            if (status) bottom = Math.max(0, bottom - bar());
            int top = 0;
            if (!removed && detailView == DetailView.MEMBERS) {
                int pad = Math.min(creationPad(), Math.max(0, (w - 1) / 2));
                int searchHeight = memberSearch.preferredHeight(font());
                memberSearch.placeholder(tr("detail.search_members"));
                top = Math.min(bottom, searchHeight);
                memberSearch.maxLength(GroupChat.MAX_NAME).bounds(pad, 0, w - 2 * pad,
                        top == searchHeight ? searchHeight : 0);
                if (top == searchHeight) memberSearch.render(g, x, y);
            }
            list.setViewport(0, top, w, bottom - top);
            list.render(g, x, y);
            if (status) fittedLabel(g, pending == null ? feedback : tr("loading"), x, y + bottom,
                    w, bar(), colors().textSecondary(), rowScale());
            if (invite) creationButton(g, label("invite") + " (" + selected.size() + ")",
                    x, y + footer, w, bar(), detailIdle() && inviteSelectionReady());
        }
    }

    private boolean inviteSelectionReady() {
        return !selected.isEmpty() && selected.size() <= GroupChat.MAX_MEMBERS - group.members().size();
    }

    private boolean canSubmitDetail() {
        if (!detailIdle()) return false;
        return switch (detailAction) {
            case KICK -> detailOwner() && group.member(kickTarget.actor()) != null
                    && !kickTarget.actor().equals(detailSelf().actor());
            case RENAME -> detailOwner() && !input.value().isBlank();
            case SET_NICKNAME -> !input.value().isBlank();
            default -> true;
        };
    }

    private boolean clickDetail(double x, double y, int button, int action) {
        boolean footer = y >= Math.max(0, contentViewHeight() - bar());
        if (removed) return true;
        if (detailView == DetailView.EDIT || detailView == DetailView.CONFIRM) {
            if (detailView == DetailView.EDIT && !footer && detailIdle()) input.mousePressed(x, y, button);
            if (footer && x < width() / 2.0) onBack();
            else if (footer && canSubmitDetail()) {
                request(detailAction, detailAction == Action.CLEAR_HISTORY ? detailOptions.latest() : 0,
                        detailView == DetailView.EDIT ? input.value().strip() : "",
                        detailAction == Action.KICK ? List.of(kickTarget.actor()) : List.of());
                detailView(detailView == DetailView.CONFIRM ? confirmationBack : DetailView.OVERVIEW);
            }
            return true;
        }
        if (detailView == DetailView.INVITE && footer) {
            if (detailIdle() && inviteSelectionReady()) request(Action.INVITE, 0, "", List.copyOf(selected));
            return true;
        }
        if (detailView == DetailView.MEMBERS && memberSearch.mousePressed(x, y, button)) return true;
        int index = list.indexAt(x, y);
        if (index >= 0) {
            if (memberRows.get(index) == DETAIL_PLAN) {
                var panel = inlineRhythmPanel();
                if (panel != null && detailIdle()) {
                    int rowY = (int) (y - list.itemY(index));
                    if (panel.confirming()) {
                        for (var row : inlineConfirmation(width()).rows()) {
                            if (row.action() != null && row.hit(x, rowY)) {
                                row.action().run();
                                break;
                            }
                        }
                    } else panel.click((int) x, rowY, width());
                    list.invalidateLayout();
                    PhoneOverlay.requestRedraw();
                }
                return true;
            }
            if (memberRows.get(index) == DETAIL_PREVIEW) {
                var grid = memberGrid(width());
                double rowY = y - list.itemY(index);
                if (grid.hitsLink(x, rowY)) detailView(DetailView.MEMBERS);
                else if (grid.slotAt(x, rowY) == grid.previewCount()) openDetailInvite();
                else openMemberAt(x, y);
                return true;
            }
            var run = detailActions.get(memberRows.get(index));
            Row row = memberRows.get(index);
            if (run != null && (detailIdle()
                    || pending == null && row.title().equals(tr("detail.refresh")))) {
                if (row != DETAIL_MUTE || detailMuteLayout(width()).hitsControl(x)) run.run();
            }
            else if (detailView == DetailView.MEMBERS) openMemberAt(x, y);
            else if (detailView == DetailView.INVITE && detailIdle()) list.mouseClicked(x, y, button, action);
        }
        return true;
    }

    private void renderCreation(GuiGraphics g, int x, int y, int width, int height) {
        int pad = creationPad(), header = creationHeader(), rowWidth = Math.max(1, width - 2 * pad);
        if (mode == Mode.NEARBY && roomExpires != 0 && System.nanoTime() - roomExpires >= 0) {
            roomExpires = 0; feedback = tr("nearby_expired");
        }
        input.placeholder(tr(contacts ? "search_contacts" : "nearby_code"));
        input.maxLength(contacts ? GroupChat.MAX_NAME : 4).bounds(pad, pad, rowWidth, input.preferredHeight(font()));
        input.render(g, x, y);
        int controls = contacts ? height - header - pad : pad + creationInputHeight();
        boolean enabled = pending == null && (contacts ? !selected.isEmpty() : input.value().matches("[0-9]{4}"));
        if (contacts) {
            refreshContactRows();
            creationButton(g, tr("create_now", selected.size()), x + pad, y + controls, rowWidth, header, enabled);
            String info = feedback.isEmpty() && contactRows.isEmpty() ? tr("no_candidates") : feedback;
            PhoneText.drawLeftIn(g, font(), info, x + pad, y + pad + creationInputHeight(), rowWidth, header, pad, colors().textPrimary(), rowScale());
            int greetingY = creationRowsTop() - pad - header;
            if (greetingY + header <= controls) creationButton(g, tr(createGreeting ? "create_greeting_on" : "create_greeting_off"), x + pad, y + greetingY, rowWidth, header, pending == null);
            list.setViewport(pad, creationRowsTop(), rowWidth, Math.max(0, controls - creationRowsTop()));
            list.render(g, x, y);
        } else {
            int half = rowWidth / 2;
            if (roomExpires != 0) creationButton(g, tr("nearby_finish"), x + pad, y + controls, rowWidth, header, enabled);
            else {
                creationButton(g, tr("nearby_open"), x + pad, y + controls, half, header, enabled);
                creationButton(g, tr("nearby_join"), x + pad + half, y + controls, rowWidth - half, header, enabled);
            }
            String info = pending != null ? tr("loading") : feedback.isEmpty() ? tr("nearby_help") : feedback;
            int lineY = y + pad + creationInputHeight() + header;
            for (var line : font().split(Component.literal(info), Math.max(1, (int) ((rowWidth - pad) / rowScale())))) {
                PhoneText.draw(g, font(), line, x + 2 * pad, lineY, colors().textPrimary(), rowScale());
                lineY += PhoneText.height(font(), rowScale()) + 2;
            }
        }
    }

    private void creationButton(GuiGraphics g, String text, int x, int y, int width, int height, boolean enabled) {
        PhoneShapes.fillRoundedRect(g, x, y, Math.max(0, width - 1), Math.max(0, height - 1), creationPad(), colors().cardBg());
        PhoneText.drawCenteredIn(g, font(), text, x, y, width, height, enabled ? colors().accent() : colors().textSecondary(), rowScale());
    }

    private void setChatViewport(int y, int width, int top, int bottom) {
        chatViewportTop = top;
        chatViewportBottom = Math.max(top, bottom);
        mediaClipTop = y + chatViewportTop;
        mediaClipBottom = y + chatViewportBottom;
        list.setViewport(0, chatViewportTop, width, chatViewportBottom - chatViewportTop);
    }

    private void renderDemo(GuiGraphics graphics, int x, int y, int width, int height) {
        boolean atEnd = list.scrollOffset() >= list.maxScroll();
        refreshTextLayout(width);
        var history = demoGroup.messages();
        boolean appended = demoRows < history.size();
        while (demoRows < history.size()) {
            var message = history.get(demoRows++);
            String name = demoOwner.name(demoOwner.source.subject(message.sender().id()));
            rows.add(new Row(name, message.text(), null, null, message));
        }
        if (appended) list.invalidateLayout();
        if (media.viewing()) {
            media.drawViewer(graphics, font(), x, y, width, height, bar());
            return;
        }
        graphics.fill(x, y, x + width, y + height, ChatPage.chatBackground());
        setChatViewport(y, width, 0, height);
        if (appended || atEnd) list.setScrollOffset(list.maxScroll());
        list.render(graphics, x, y);
    }

    private void nearbyButton(GuiGraphics graphics, String key, int x, int y, int width) {
        graphics.fill(x + 1, y + 1, x + width - 1, y + bar() - 1, colors().cardBg());
        PhoneText.drawCenteredIn(graphics, font(), tr(key), x, y, width, bar(), colors().accent(), rowScale());
    }

    private void button(GuiGraphics graphics, String key, int x, int y, int width) {
        graphics.fill(x + 1, y + 1, x + width - 1, y + bar() - 1, colors().cardBg());
        fittedLabel(graphics, label(key), x, y, width, bar(), colors().accent(), rowScale());
    }

    private void fittedLabel(GuiGraphics g, String text, int x, int y, int width, int height, int color, float preferred) {
        float scale = GroupChatLayout.textScale(font().width(text), font().lineHeight,
                Math.max(0, width - 4), Math.max(0, height - 2), preferred);
        if (scale <= 0 || text.isEmpty()) return;
        ModernInk.draw(g, font(), text, x + (width - PhoneText.width(font(), text, scale)) / 2f,
                y + (height - PhoneText.height(font(), scale)) / 2f, color, scale);
    }

    @Override protected boolean onDragReorderStart(double x, double y) {
        var panel = inlineRhythmPanel();
        if (panel == null || !detailIdle()) return false;
        int index = list.indexAt(x, y);
        return index >= 0 && memberRows.get(index) == DETAIL_PLAN
                && panel.startDrag((int) x, (int) (y - list.itemY(index)), width());
    }

    @Override protected void onDragReorderMove(double x, double y) {
        var panel = inlineRhythmPanel();
        if (panel != null && detailIdle()) panel.move((int) x, width());
    }

    @Override protected void onDragReorderEnd(double x, double y) {
        onDragReorderMove(x, y);
        onDragReorderCancel();
    }

    @Override protected void onDragReorderCancel() {
        if (inlinePanel != null) inlinePanel.stop();
    }

    @Override protected boolean onContentClick(double x, double y, int button, int action) {
        if (button != GLFW.GLFW_MOUSE_BUTTON_LEFT || action != GLFW.GLFW_PRESS) return false;
        if (clickMemberMenu(x, y)) return true;
        if (demoGroup != null) return media.viewing() ? media.closeViewer() : clickChatRow(x, y);
        if (mode == Mode.NEARBY || contacts) {
            int pad = creationPad(), header = creationHeader(), rowWidth = Math.max(1, width() - 2 * pad);
            if (x < pad || x >= pad + rowWidth) return false;
            if ((contacts || pending == null && roomExpires == 0) && input.mousePressed(x, y, button)) return true;
            int controls = contacts ? contentViewHeight() - header - pad : pad + creationInputHeight();
            if (y >= controls && y < controls + header) {
                if (pending == null && (contacts ? !selected.isEmpty() : input.value().matches("[0-9]{4}"))) {
                    if (contacts) request(Action.CREATE_FROM_CONTACTS, 0, "", List.copyOf(selected));
                    else request(roomExpires != 0 ? Action.NEARBY_FINISH : x - pad < rowWidth / 2 ? Action.NEARBY_OPEN : Action.NEARBY_JOIN,
                            0, roomExpires != 0 ? roomCode : input.value(), List.of());
                }
                return true;
            }
            int greetingY = creationRowsTop() - pad - header;
            if (contacts && pending == null && greetingY + header <= controls && y >= greetingY && y < greetingY + header) {
                createGreeting = !createGreeting; return true;
            }
            return contacts && list.mouseClicked(x, y, button, action);
        }
        int footer = contentViewHeight() - bar();
        if (media != null && media.viewing()) return media.closeViewer();
        if (mode == Mode.CHAT && clickAutonomyNotice(x, y)) return true;
        ChatDock chat = mode == Mode.CHAT ? chatDock(width(), contentViewHeight()) : null;
        GroupChatLayout.Dock dock = chat == null ? null : chat.dock();
        if (mode == Mode.CHAT && !removed && goalControls.click(x, y - chat.messageBottom(), width())) return true;
        if (detail()) return clickDetail(x, y, button, action);
        if (mode == Mode.INBOX && !schedulingPicker && y < bar()) {
            PhoneOverlay.pushPage(new GroupChatPage(Mode.MEMBERS, null));
            return true;
        }
        if (mode == Mode.CHAT && mentionStart >= 0) {
            clickMentionPicker(x, y, dock.inputY());
            return true;
        }
        if (mode == Mode.CHAT && !removed && y >= 0 && y < chatViewportTop) {
            if (retryWindow != null) loadWindow(retryWindow, retryResume);
            else if (showOlderHint() && !messages.isEmpty()) {
                playback.discardNotices();
                if (playback.flush()) rebuildMessages();
                if (ConversationTimeline.available()) loadWindow(Direction.OLDER);
                else request(Action.HISTORY, messages.firstKey(), "", List.of());
            }
            return true;
        }
        if (mode == Mode.CHAT && chat.quoteDock().contains(x, y, dock.inputY())) {
            if (chat.quoteDock().cancelAt(x, y, dock.inputY())) {
                draftQuote = null;
                PhoneOverlay.requestRedraw();
            }
            return true;
        }
        if (mode == Mode.CHAT && !removed && y >= dock.panelY() && y < contentViewHeight()) {
            if (extensions.clickGroupExtensions(x, y - contentViewHeight())) PhoneOverlay.requestRedraw();
            return true;
        }
        if (mode == Mode.CHAT && !removed && hitsMentionButton(chat, x, y)) {
            openMentionPicker(mentions.cursor(), true);
            return true;
        }
        if (mode == Mode.CHAT && !removed && hitsComposerSend(chat, x, y)) {
            sendComposerAt(chat, y);
            return true;
        }
        if (mode == Mode.MEMBERS && y >= footer) {
            if (x < width() / 2.0) {
                if (!selected.isEmpty()) request(group == null ? (contacts ? Action.CREATE_FROM_CONTACTS : Action.CREATE) : Action.INVITE,
                        0, input.value(), List.copyOf(selected));
            } else if (more) requestCandidates();
            return true;
        }
        if (mode == Mode.CHAT) {
            var field = chat.field();
            if (!removed && x >= field.left() && x < field.left() + field.width()
                    && y >= dock.inputY() && y < dock.inputY() + field.fieldHeight(chat.rows())) {
                editDraft(chat, x, y);
                return true;
            }
            if (y >= chat.messageBottom()) return false;
        }
        if (!removed && mode == Mode.MEMBERS && group == null && input.mousePressed(x, y, button)) return true;
        if (openMemberAt(x, y)) return true;
        return mode == Mode.CHAT ? clickChatRow(x, y) : list.mouseClicked(x, y, button, action);
    }

    @Override public boolean dragAxisHorizontal(double x, double y) {
        int height = contentViewHeight();
        double localY = y - contentTop();
        return extensions != null && !removed && !media.viewing() && localY < height
                && localY >= chatDock(width(), height).dock().panelY()
                && extensions.dragGroupExtensions(x, localY - height);
    }

    @Override public boolean mouseScrolled(double x, double y, double delta) {
        if (memberMenuMotion.active()) return true;
        double localY = y - contentTop();
        if (localY < 0) return false;
        if (mode == Mode.CHAT && demoGroup == null && !media.viewing()) {
            int height = contentViewHeight();
            var chat = chatDock(width(), height);
            var dock = chat.dock();
            if (mentionStart >= 0) {
                scrollMentionPicker(delta, dock.inputY());
                return true;
            }
            if (!removed && localY >= dock.panelY() && localY < height) {
                if (extensions.scrollGroupExtensions(x, localY - height, delta)) PhoneOverlay.requestRedraw();
                return true;
            }
            if (localY >= chat.messageBottom()) return false;
        }
        if (mode == Mode.CHAT && (x < 0 || x >= width()
                || localY < chatViewportTop || localY >= chatViewportBottom)) return false;
        boolean handled = list.mouseScrolled(delta);
        if (demoGroup == null && mode == Mode.CHAT && !removed && !media.viewing()
                && historyLoaded && ConversationTimeline.available()) {
            if (delta > 0 && more && list.scrollOffset() == 0) loadWindow(Direction.OLDER);
            if (delta < 0 && timeline.newer && list.scrollOffset() == list.maxScroll()) loadWindow(Direction.NEWER);
        }
        return handled;
    }
}
