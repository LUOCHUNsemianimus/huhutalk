package com.huhutalk.phone.pages;

import com.huhutalk.HuhuTalk;
import com.huhutalk.client.assist.AskAiMaidDirectory;
import com.huhutalk.client.assist.AskAiMaidSettingsRead;
import com.huhutalk.client.assist.AskAiMaidVoiceRead;
import com.huhutalk.network.AskAiMaidDirectoryPayloads.Contact;
import net.minecraft.client.multiplayer.ClientLevel;
import java.util.regex.Pattern;
import com.huhutalk.client.assist.AskAiGroupDirectory;
import com.huhutalk.client.assist.AskAiGroupSettingsRead;
import com.huhutalk.client.chat.GroupInboxClient;
import com.huhutalk.client.network.ServerFeatureClient;
import com.huhutalk.common.assist.AskAiNamedTarget;
import com.huhutalk.common.assist.HelpCatalog;
import com.huhutalk.common.chat.GroupChat.Actor;
import com.huhutalk.common.chat.GroupChat.Group;
import com.huhutalk.network.GroupChatPayloads;
import com.huhutalk.network.GroupQuickSetupPayloads;
import com.huhutalk.network.GroupTextSchedulingPayloads;
import com.huhutalk.network.transport.PacketDistributor;
import com.huhutalk.network.transport.PacketTransport;
import net.minecraft.world.entity.player.Player;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import com.huhutalk.api.phone.ui.PhonePage;
import com.huhutalk.api.phone.ui.PhoneShapes;
import com.huhutalk.client.theme.ThemeManager;
import net.minecraft.util.FormattedCharSequence;
import com.huhutalk.api.phone.ui.PhoneText;
import com.huhutalk.api.phone.ui.PhoneTextArea;
import com.huhutalk.api.phone.ui.PhoneTextInput;
import com.huhutalk.client.assist.AskAiClient;
import com.huhutalk.client.assist.AskAiConversationStore;
import com.huhutalk.client.assist.AskAiManualSources;
import com.huhutalk.client.assist.AskAiSettingKnowledge;
import com.huhutalk.client.settings.HuhuTalkClientSettings;
import com.huhutalk.client.render.DesktopIconTexture;
import com.huhutalk.integration.maid.MaidModPresence;
import com.huhutalk.phone.PhoneOverlay;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraftforge.fml.ModList;
import org.lwjgl.glfw.GLFW;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

public final class AskAiPage extends PhonePage {
    private boolean lookupAllowed;

    private void toggleLookup() {
        lookupAllowed = !lookupAllowed;
        PhoneOverlay.requestRedraw();
    }

    static final ResourceLocation ICON = new ResourceLocation(HuhuTalk.MOD_ID, "textures/icon/ask_ai.png");
    static final int ICON_SIZE = 1254;
    private boolean shortcutsOpen, showSources;
    private record Tool(com.huhutalk.network.GroupRepairPayloads.Topic topic, String trace) {}
    private Tool groupTool;
    private static Contact recentMaid;
    private static UUID recentGroup;

    private record Action(int x, int y, int width, int height, Runnable run) {}
    private record Session(UUID player, String world, ClientPacketListener connection, ClientLevel level) {
        static Session current() {
            var client = Minecraft.getInstance();
            return client.player == null || client.level == null || client.getConnection() == null
                    || !client.getConnection().getConnection().isConnected() ? null : new Session(client.player.getUUID(),
                    AskAiConversationStore.currentWorldKey(), client.getConnection(), client.level);
        }

        List<AskAiClient.Turn> load(String scope) {
            return AskAiConversationStore.clientStore().load(player.toString(), world, scope);
        }

        List<AskAiClient.Turn> append(String scope, AskAiClient.Turn turn) {
            return AskAiConversationStore.clientStore().append(player.toString(), world, scope, turn);
        }
    }

    private final PhoneTextArea question = new PhoneTextArea()
            .maxLength(AskAiConversationStore.MAX_QUESTION_LENGTH).visibleLines(2);
    private final PhoneTextInput key = new PhoneTextInput().masked(true).maxLength(256)
            .onCommit(this::saveKey);
    private final List<Action> actions = new ArrayList<>();
    private record ConversationOwner(UUID player, String world,
                                     java.lang.ref.WeakReference<ClientPacketListener> connection,
                                     java.lang.ref.WeakReference<ClientLevel> level) {
        ConversationOwner(Session session) {
            this(session.player(), session.world(), new java.lang.ref.WeakReference<>(session.connection()),
                    new java.lang.ref.WeakReference<>(session.level()));
        }

        boolean matches(Session session) {
            return session != null && player.equals(session.player()) && java.util.Objects.equals(world, session.world())
                    && connection.get() == session.connection() && level.get() == session.level();
        }
    }

    private static ConversationOwner conversationOwner;
    private static final Map<String, AskAiSession> CONVERSATIONS = new LinkedHashMap<>();
    private AskAiSession conversation;
    private List<AskAiClient.Turn> history = List.of();
    private boolean conversationMenu;
    private boolean toolsOpen;
    private AutonomyGuide.Result autonomyGuide;
    private LocalSettingChange localChange;
    private record LocalCard(int after, String title, String body, LocalSettingChange change,
                             String button, Runnable review) {}
    private final List<LocalCard> cards = new ArrayList<>();
    private GroupRepairPage diagnosis;
    private com.huhutalk.network.GroupRepairPayloads.Topic diagnosticTopic;
    private Group diagnosticGroup;

    GroupRepairPage activeDiagnosis() {
        return isCurrent() && ChatPage.modern() ? diagnosis : null;
    }

    private void closeDiagnosis() {
        if (diagnosis != null) diagnosis.onClose();
        diagnosis = null;
        diagnosticGroup = null;
    }

    private void updateDiagnosis() {
        if (diagnosis == null) return;
        if (activeDiagnosis() == null) { closeDiagnosis(); return; }
        diagnosis.tick();
        if (diagnosis.waiting()) return;
        var target = diagnosticGroup;
        var topic = diagnosticTopic;
        String summary = diagnosis.summary();
        closeDiagnosis();
        status = "";
        addCard(new LocalCard(history.size(), GroupRepairPage.tr(topic.name()), summary, null, "details_group",
                () -> openLocalPage(new GroupRepairPage(target.id(), target, topic))));
    }

    private void addCard(LocalCard card) {
        if (cards.size() >= AskAiConversationStore.MAX_TURNS) cards.remove(0);
        cards.add(card);
        shortcutsOpen = toolsOpen = showExamples = false;
        latest = true;
        PhoneOverlay.requestRedraw();
    }
    private List<AskAiClient.Source> help = List.of();
    private List<HelpCatalog.Destination> destinations = List.of();
    private CompletableFuture<AskAiClient.Reply> pending;
    private enum GroupOperation { DIRECTORY, READ, SETUP }

    private final Group group;
    private final Contact maid;
    private CompletableFuture<?> settingsRead;
    private List<Contact> maidChoices = List.of();
    private String maidQuestion = "";
    private String localVoice = "";
    private final java.util.Map<ProviderContext, List<AskAiClient.Turn>> pageHistory = new java.util.HashMap<>();

    private record ProviderContext(AskAiMaidSettingsRead.Topic social, boolean voice) {}
    private record ContextSelection(ProviderContext provider, boolean reuse) {}
    private static final ProviderContext NORMAL = new ProviderContext(null, false);
    private AskAiMaidSettingsRead.Topic lastSocial;
    private boolean lastVoice;
    private Runnable settingsLink;
    private Runnable voiceSettingsLink;
    private Session localPageOwner;
    private String entryQuestion = "";
    private boolean entrySetup;
    private boolean setupAfterRead;
    private String choiceQuestion = "";
    private boolean choiceSetup;
    private final Map<UUID, Group> directory = new LinkedHashMap<>();
    private List<Group> choices = List.of();
    private UUID groupRequest;
    private long groupDeadline;
    private GroupOperation groupOperation;
    private boolean owner;
    private String groupSummary = "";
    private boolean sponsorshipLink;
    private boolean credentialLink;
    private Session session;

    public AskAiPage() {
        this(null, null);
    }

    private AskAiPage(Group group) {
        this(group, null);
    }

    private AskAiPage(Group group, Contact maid) {
        this.group = group;
        this.maid = maid;
    }

    static AskAiPage forMaid(String id, String name, String text) {
        var page = new AskAiPage(null, new Contact(id, name));
        page.question.value(text);
        return page;
    }

    static AskAiPage forGroup(Group group, String text) {
        var page = new AskAiPage(group);
        page.question.value(text);
        return page;
    }
    private void openGroup(Group target, String text, boolean setup) {
        var page = forGroup(target, text);
        page.entryQuestion = setup ? "" : text;
        page.entrySetup = setup;
        PhoneOverlay.pushPage(page);
    }

    private String scope() {
        if (maid != null) return "maid:" + maid.stableId();
        return group == null ? "general" : "group:" + group.id();
    }

    private String status = "";
    private String submittedDraft = "";
    private String pendingQuestion = "";
    private boolean settings;
    private boolean showExamples;
    private boolean latest;
    private int bodyHeight;
    private Action composerAction;
    private int renderedScroll;

    @Override
    protected String title() {
        return PhoneText.tr("gui.huhutalk.app.ask_ai");
    }

    @Override
    public void onOpen() {
        toolsOpen = settings = conversationMenu = shortcutsOpen = showSources = false;
        autonomyGuide = null;
        session = Session.current();
        pageHistory.clear();
        if (conversationOwner == null || !conversationOwner.matches(session)) {
            CONVERSATIONS.clear();
            recentGroup = null;
            recentMaid = null;
            conversationOwner = session == null ? null : new ConversationOwner(session);
        }
        conversation = session == null ? null : CONVERSATIONS.computeIfAbsent(scope(),
                topic -> new AskAiSession(session.load(topic), group != null));
        history = conversation == null ? List.of() : conversation.display();
        if (session != null && (maid != null || group != null)) {
            recentGroup = group == null ? null : group.id();
            recentMaid = maid;
        }
        latest = !history.isEmpty();
        clearGroupWork();
        help = List.of();
        destinations = List.of();
        status = "";
        if (group != null && session != null && !session.equals(localPageOwner)) {
            readGroup(entryQuestion, entrySetup);
            entryQuestion = "";
            entrySetup = false;
        }
        localPageOwner = null;
        showExamples = false;
        setScrollOffset(0);
    }

    @Override
    public void onClose() {
        lookupAllowed = false;
        clearLocalChange();
        cancelRequest();
        session = null;
        key.value("");
    }

    @Override
    public void onPhoneHidden() {
        toolsOpen = settings = conversationMenu = false;
        clearLocalChange();
        if (pending != null || settingsRead != null) {
            status = "cancelled";
            latest = true;
        }
        cancelRequest();
        key.value("");
        PhoneOverlay.requestRedraw();
    }

    private boolean isCurrent() {
        return session != null && session.equals(Session.current())
                && PhoneOverlay.isVisible() && PhoneOverlay.getCurrentPage() == this;
    }

    private void saveKey(String value) {
        if (isCurrent()) {
            status = AskAiClient.setKey(value) ? "key_configured" : "invalid_key";
            latest = true;
        }
        key.value("");
        PhoneOverlay.requestRedraw();
    }

    private static boolean canUseLocalSite() {
        return MaidModPresence.isLoaded() && AskAiClient.canUseLocalSite();
    }

    private void cancelRequest() {
        closeDiagnosis();
        clearGroupWork();
        var read = settingsRead;
        settingsRead = null;
        if (read != null) read.cancel(false);
        maidChoices = List.of();
        lastSocial = null;
        lastVoice = false;
        pageHistory.clear();
        localVoice = "";
        var request = pending;
        pending = null;
        pendingQuestion = "";
        if (request != null) request.cancel(true);
    }

    private void openLocalPage(PhonePage page) {
        clearLocalChange();
        localPageOwner = session;
        PhoneOverlay.pushPage(page);
    }

    private void clearLocalChange() {
        localChange = null;
        cards.clear();
    }

    private void previewSetting(SettingsGuide.Request request) {
        var item = request.item();
        conversation.setting = item;
        localChange = LocalSettingChange.eligible(request) ? LocalSettingChange.offer(request) : null;
        question.value("");
        String detail = SettingsGuide.tr(item.key() + ".help");
        if (localChange != null) {
            for (var card : cards) {
                if (card.change() != null && card.change().item == item) card.change().invalidate();
            }
            addCard(new LocalCard(history.size(), item.label(), detail, localChange, null, null));
        } else {
            Integer before = item.read();
            if (before != null) detail += "\n" + SettingsGuide.tr("before", item.format(before));
            if (request.value() != null && item.valid(request.value())) {
                detail += "\n" + SettingsGuide.tr("after", item.format(request.value())) + "\n" + tr("not_applied");
            }
            addCard(new LocalCard(history.size(), item.label(), detail, null,
                    request.value() == null ? "details_local" : "review_local",
                    () -> openLocalPage(SettingsGuidePage.detail(item))));
        }
    }

    private int renderSettingChange(GuiGraphics graphics, int x, int y, int width, int next, LocalCard card) {
        int pad = PhoneText.px(7);
        var change = card.change();
        if (change == null) {
            next = card(graphics, x + pad, y, width - 2 * pad, next, card.title(), card.body(), true);
            return busy() ? next : rowButton(graphics, x, y, width, next, card.button(), () -> {
                if (isCurrent() && !busy() && cards.contains(card)) card.review().run();
            });
        }
        var state = change.state();
        String before = change.originalLabel(), after = change.item.format(change.target);
        String body = switch (state) {
            case OFFER -> card.body() + "\n" + SettingsGuide.tr("before", before) + "\n" + SettingsGuide.tr("after", after) + "\n" + tr("local_scope");
            case APPLIED -> tr("local_done", after) + "\n" + tr("local_restore", before);
            case CLOSED -> tr("local_done", after) + "\n" + tr("local_closed");
            case EXPIRED -> tr("local_expired");
            case CANCELLED -> tr("local_cancelled");
            case UNDONE -> tr("local_undone", before);
            case UNKNOWN -> tr("local_unknown");
            case SAME -> SettingsGuide.tr("same") + " " + after;
        };
        next = card(graphics, x + pad, y, width - 2 * pad, next, change.item.label(), body, true);
        if (busy()) return next;
        if (state == LocalSettingChange.State.OFFER) {
            return pair(graphics, x, y, width, next, "local_apply", () -> act(change, state, false),
                    "local_cancel", () -> act(change, state, true), true);
        }
        if (state == LocalSettingChange.State.APPLIED)
            return rowButton(graphics, x, y, width, next, "local_undo", () -> act(change, state, false));
        return next;
    }

    private void act(LocalSettingChange change, LocalSettingChange.State expected, boolean cancel) {
        if (!isCurrent() || busy() || cards.stream().noneMatch(c -> c.change() == change) || change.state() != expected) return;
        if (cancel) change.cancel();
        else change.commit(expected == LocalSettingChange.State.APPLIED);
        latest = true;
    }

    private void resetConversation(boolean fresh) {
        lookupAllowed = false;
        clearLocalChange();
        cancelRequest();
        GroupFollowUp.clear();
        if (fresh) conversation.reset(true);
        else {
            CONVERSATIONS.values().forEach(topic -> topic.reset(false));
            recentGroup = null;
            recentMaid = null;
        }
        conversationMenu = toolsOpen = shortcutsOpen = showExamples = false;
        autonomyGuide = null;
        submittedDraft = "";
        latest = true;
        history = conversation.display();
        help = List.of();
        destinations = List.of();
        status = fresh ? "session_started" : "session_cleared";
        settingsLink = null;
        voiceSettingsLink = null;
        question.value("");
        PhoneOverlay.requestRedraw();
    }

    private boolean supportsGroups() {
        var connection = session == null ? null : session.connection();
        return connection != null && connection.getConnection().isConnected()
                && PacketTransport.supports(connection.getConnection());
    }

    private void clearGroupWork() {
        groupRequest = null;
        groupOperation = null;
        groupTool = null;
        directory.clear();
        choices = List.of();
        choiceQuestion = "";
        choiceSetup = false;
        setupAfterRead = false;
        pendingQuestion = "";
        owner = false;
        groupSummary = "";
        sponsorshipLink = false;
        credentialLink = false;
    }

    private UUID beginGroupOperation(GroupOperation operation, String waiting, String timeout) {
        UUID id = UUID.randomUUID();
        groupRequest = id;
        groupOperation = operation;
        groupDeadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(8);
        status = waiting;
        latest = true;
        var client = Minecraft.getInstance();
        CompletableFuture.delayedExecutor(8, TimeUnit.SECONDS).execute(() -> client.execute(() -> {
            if (!matches(id, operation)) return;
            if (isCurrent()) finishGroupOperation(timeout);
            else clearGroupWork();
        }));
        return id;
    }

    private boolean matches(UUID id, GroupOperation operation) {
        return groupOperation == operation && id.equals(groupRequest);
    }

    private boolean awaits(UUID id, GroupOperation operation) {
        return matches(id, operation) && System.nanoTime() - groupDeadline < 0;
    }

    private void finishGroupOperation(String result) {
        groupRequest = null;
        groupOperation = null;
        directory.clear();
        setupAfterRead = false;
        pendingQuestion = "";
        status = result;
        latest = true;
        PhoneOverlay.requestRedraw();
    }

    private void readGroup(String text, boolean setup) {
        if (!isCurrent() || busy()) return;
        submittedDraft = question.value();
        pendingQuestion = text;
        setupAfterRead = setup;
        help = List.of();
        destinations = List.of();
        owner = false;
        groupSummary = "";
        if (!supportsGroups()) {
            finishGroupOperation("group_read_missing_channel");
            return;
        }
        UUID id = beginGroupOperation(GroupOperation.READ, "group_reading", "group_read_failed");
        PacketDistributor.sendToServer(new GroupTextSchedulingPayloads.Request(id, group.id(), null, null));
    }

    private void chooseGroup(Group target) {
        if (!isCurrent() || busy()) return;
        var tool = groupTool;
        groupTool = null;
        if (tool == null) openGroup(target, choiceQuestion, choiceSetup);
        else if (tool.trace() != null) openLocalPage(new GroupTracePage(target.id(), target, tool.trace()));
        else if (ChatPage.modern() && tool.topic() != null) {
            diagnosticGroup = target;
            diagnosticTopic = tool.topic();
            choices = List.of();
            status = "";
            diagnosis = new GroupRepairPage(target.id(), target, tool.topic());
            diagnosis.readFor(this);
            latest = true;
        } else openLocalPage(new GroupRepairPage(target.id(), target, tool.topic()));
    }

    private void groupTool(com.huhutalk.network.GroupRepairPayloads.Topic topic, String trace) {
        if (!isCurrent() || busy()) return;
        if (!supportsGroups()) {
            finishGroupOperation("group_read_missing_channel");
            return;
        }
        groupTool = new Tool(topic, trace);
        choices = List.of();
        maidChoices = List.of();
        directory.clear();
        help = List.of();
        destinations = List.of();
        shortcutsOpen = showExamples = false;
        if (group != null) chooseGroup(group);
        else directoryPage(null);
    }

    private void directoryPage(UUID after) {
        UUID id = beginGroupOperation(GroupOperation.DIRECTORY, "group_directory_reading", "group_directory_expired");
        GroupInboxClient.requestDirectoryPage(id, after);
    }

    private void quickSetup() {
        if (!isCurrent() || busy()) return;
        if (!owner || !ServerFeatureClient.groupQuickSetup()) {
            finishGroupOperation(owner ? "quick_setup_unavailable" : "group_setup_owner");
            return;
        }
        sponsorshipLink = false;
        credentialLink = false;
        UUID id = beginGroupOperation(GroupOperation.SETUP, "quick_setup_saving", "quick_setup_unknown");
        PacketDistributor.sendToServer(new GroupQuickSetupPayloads.Request(id, group.id()));
    }

    private static AskAiPage activePage(Player player) {
        if (player == Minecraft.getInstance().player && PhoneOverlay.getCurrentPage() instanceof AskAiPage page
                && page.isCurrent() && page.supportsGroups()) return page;
        return null;
    }

    public static void receiveDirectory(GroupChatPayloads.Response reply, Player player) {
        var page = activePage(player);
        if (page == null || !page.awaits(reply.request(), GroupOperation.DIRECTORY)) return;
        if (reply.status() != GroupChatPayloads.Status.OK || reply.more() && reply.groups().isEmpty()) {
            page.finishGroupOperation("group_directory_failed");
            return;
        }
        int previousSize = page.directory.size();
        for (var entry : reply.groups()) page.directory.put(entry.id(), entry);
        if (reply.more() && page.directory.size() == previousSize) {
            page.finishGroupOperation("group_directory_failed");
            return;
        }
        if (page.directory.size() > 512) {
            page.finishGroupOperation("group_directory_cap");
        } else if (reply.more()) {
            page.directoryPage(reply.groups().get(reply.groups().size() - 1).id());
        } else {
            String text = page.pendingQuestion;
            page.pendingQuestion = "";
            boolean setup = AskAiNamedTarget.quickSetupCommand(text);
            var groups = List.copyOf(page.directory.values());
            if (page.groupTool != null) {
                page.choices = groups;
                page.finishGroupOperation(groups.isEmpty() ? "group_directory_no_match" : "choose_group");
                if (groups.size() == 1) page.chooseGroup(groups.get(0));
                return;
            }
            if (setup) {
                var actor = Actor.player(page.session.player());
                boolean generic = AskAiNamedTarget.genericQuickSetup(text);
                page.choices = groups.stream()
                        .filter(candidate -> candidate.members().get(0).actor().equals(actor))
                        .filter(candidate -> generic || AskAiNamedTarget.matchesQuickSetupTarget(text, candidate.name()))
                        .toList();
                page.choiceSetup = true;
                page.choiceQuestion = "";
                page.finishGroupOperation(page.choices.isEmpty() ? "group_setup_no_owned_match" : "group_setup_choose");
                return;
            }
            var selection = AskAiGroupDirectory.resolve(text, groups);
            var matches = selection.groups();
            page.directory.clear();
            if (matches.size() == 1 && !selection.unknownReference()) {
                page.finishGroupOperation("");
                page.openGroup(matches.get(0), text, false);
            } else if (matches.isEmpty() && !selection.unknownReference()) {
                page.finishGroupOperation("");
                page.askGeneral(text);
            } else {
                page.choices = selection.unknownReference() ? List.of() : matches;
                page.choiceQuestion = text;
                page.choiceSetup = false;
                page.finishGroupOperation(page.choices.isEmpty() ? "group_directory_no_match" : "group_directory_ambiguous");
            }
        }
    }

    public static void receiveGroupSettings(GroupTextSchedulingPayloads.Result reply, Player player) {
        var page = activePage(player);
        if (page == null || !page.awaits(reply.id(), GroupOperation.READ) || !page.group.id().equals(reply.group())) return;
        var snapshot = reply.snapshot();
        if (reply.status() != GroupChatPayloads.Status.OK || snapshot == null) {
            page.finishGroupOperation(switch (reply.status()) {
                case DENIED -> "group_read_unavailable";
                case INVALID -> "group_read_invalid";
                case ERROR -> "group_read_storage_error";
                default -> "group_read_failed";
            });
            return;
        }
        page.owner = reply.canEdit();
        page.groupSummary = tr("group_read_summary", AskAiGroupSettingsRead.summary(snapshot,
                tr("group_read_source." + snapshot.source().name().toLowerCase(Locale.ROOT)),
                tr(snapshot.disabled() ? "group_fact.disabled" : "group_fact.enabled")));
        String text = page.pendingQuestion;
        boolean setup = page.setupAfterRead;
        page.finishGroupOperation("");
        if (setup) {
            page.quickSetup();
        } else if (!text.isEmpty()) {
            String language = Minecraft.getInstance().getLanguageManager().getSelected();
            page.help = AskAiGroupSettingsRead.sources(text, language, snapshot);
            page.sendQuestion(text, language);
        }
    }

    public static void receiveQuickSetup(GroupQuickSetupPayloads.Reply reply, Player player) {
        var page = activePage(player);
        if (page == null || !page.awaits(reply.request(), GroupOperation.SETUP) || !page.group.id().equals(reply.group())) return;
        page.sponsorshipLink = switch (reply.result()) {
            case NEEDS_KEY, OTHER_SPONSOR -> true;
            default -> false;
        };
        page.credentialLink = reply.result() == com.huhutalk.core.social.GroupChatService.QuickSetup.NEEDS_KEY;
        page.groupSummary = "";
        page.finishGroupOperation(switch (reply.result()) {
            case READY -> "quick_setup_ready";
            case NEEDS_KEY -> "quick_setup_needs_key";
            case OTHER_SPONSOR -> "quick_setup_other_sponsor";
            case DENIED -> "quick_setup_denied";
            case UNAVAILABLE -> "quick_setup_unknown";
        });
        if (reply.result() == com.huhutalk.core.social.GroupChatService.QuickSetup.DENIED) page.owner = false;
    }

    private void submit() {
        if (!isCurrent() || busy()) return;
        String input = question.value().strip();
        var sensitive = SettingsGuide.sensitiveDestination(input);
        // Quota guidance stays local. Never forward a sensitive request to a model.
        var quotaGuide = maid == null && (sensitive == SettingsGuide.BUDGET || sensitive == SettingsGuide.WORLD)
                ? AutonomyGuide.match(input, group != null) : null;
        if (sensitive != null && (quotaGuide == null || !quotaGuide.quotaControls()
                || quotaGuide.scope() != AutonomyGuide.Scope.WORLD)) {
            question.value("");
            openLocalPage(SettingsGuidePage.sensitive(sensitive));
            return;
        }
        var text = AskAiClient.redact(input);
        if (text.isEmpty()) return;
        autonomyGuide = null;
        toolsOpen = settings = conversationMenu = showExamples = shortcutsOpen = showSources = false;
        key.value("");
        choices = List.of();
        maidChoices = List.of();
        groupTool = null;
        status = "";
        help = List.of();
        destinations = List.of();
        submittedDraft = "";
        if (quotaGuide == null && AskAiUpdates.matches(text)) {
            question.value("");
            openLocalPage(new AskAiUpdates(AskAiUpdates.socialIntent(text)));
            return;
        }
        String guideQuery = SettingsGuidePage.searchQuery(text);
        if (quotaGuide == null && guideQuery != null) {
            question.value("");
            openLocalPage(new SettingsGuidePage(guideQuery));
            return;
        }
        if (maid == null && (autonomyGuide = quotaGuide != null ? quotaGuide : AutonomyGuide.match(text, group != null)) != null) {
            question.value("");
            clearLocalChange();
            choices = List.of();
            maidChoices = List.of();
            settingsLink = null;
            voiceSettingsLink = null;
            localVoice = "";
            status = pendingQuestion = "";
            help = List.of();
            destinations = List.of();
            latest = true;
            PhoneOverlay.requestRedraw();
            return;
        }
        if (group != null && GroupBudgetPage.supported(
                com.huhutalk.client.social.SocialSettingsClient.Session.current())) {
            var target = GroupFollowUp.current(group.id().toString());
            if (target != null) {
                var follow = GroupFollowUp.parse(text, target.field());
                if (follow != null) {
                    openLocalPage(new GroupBudgetPage(target, follow));
                    return;
                }
            }
        }
        var localRequest = SettingsGuide.parse(text);
        if (localRequest != null) {
            if (group != null && localRequest.item() == SettingsGuide.BUDGET
                    && GroupBudgetPage.supported(com.huhutalk.client.social.SocialSettingsClient.Session.current())) {
                openLocalPage(new GroupBudgetPage(group.id(), localRequest, group.name()));
            } else if (ChatPage.modern() && localRequest.budget() == null && localRequest.preset() == null) {
                previewSetting(localRequest);
            } else {
                question.value("");
                openLocalPage(SettingsGuidePage.detail(localRequest.item()));
            }
            return;
        }
        boolean setup = AskAiNamedTarget.quickSetupCommand(text);
        if (!setup && group == null && maid == null && !AskAiNamedTarget.explicitlyNamed(AskAiNamedTarget.normalize(text))) {
            var topic = com.huhutalk.network.GroupRepairPayloads.intent(text, false);
            if (GroupTracePage.intent(text, false)) {
                groupTool(null, GroupTraceMatcher.extract(text));
                return;
            }
            if (topic != null) {
                groupTool(topic, null);
                return;
            }
        }
        if (group != null) {
            if (!setup && GroupTracePage.intent(text, true)) {
                PhoneOverlay.pushPage(new GroupTracePage(group.id(), group, GroupTraceMatcher.extract(text)));
                return;
            }
            var repair = com.huhutalk.network.GroupRepairPayloads.intent(text, true);
            if (!setup && repair != null) {
                groupTool(repair, null);
                return;
            }
            if (setup && !AskAiNamedTarget.genericQuickSetup(text)
                    && !AskAiNamedTarget.matchesQuickSetupTarget(text, group.name())) {
                finishGroupOperation("group_setup_target_mismatch");
                return;
            }
            readGroup(setup ? "" : text, setup);
            return;
        }
        choices = List.of();
        maidChoices = List.of();
        settingsLink = null;
        voiceSettingsLink = null;
        localVoice = "";
        if (maid != null) {
            askScoped(text);
            return;
        }
        var target = MAID_NAME.matcher(text);
        if (!setup && target.find()) {
            findMaid(target.group(1) != null ? target.group(1) : target.group(2), text);
            return;
        }
        if (setup && (!supportsGroups() || !ServerFeatureClient.groupQuickSetup())) {
            finishGroupOperation("quick_setup_unavailable");
            return;
        }
        String named = AskAiNamedTarget.normalize(text);
        if (supportsGroups() && (setup || AskAiNamedTarget.explicitlyNamed(named)
                || !AskAiGroupDirectory.resolve(text, GroupInboxClient.rows().stream().map(row -> row.group()).toList()).groups().isEmpty()
                || named.contains("群") || named.contains("group") || named.contains("\""))) {
            choices = List.of();
            directory.clear();
            submittedDraft = question.value();
            pendingQuestion = text;
            directoryPage(null);
            return;
        }
        if (!setup && (AskAiMaidSettingsRead.topic(text, true) != null || AskAiMaidVoiceRead.wantsState(text))
                && AskAiMaidSettingsRead.topic(text, false) == null) {
            findMaid(null, text);
            return;
        }
        askScoped(text);
    }

    private static final Pattern MAID_NAME = Pattern.compile(
            "(?iu)(?:女仆|\\bmaid)\\s*[\"“「]([^\"”」]+)[\"”」]|[\"“「]([^\"”」]+)[\"”」]\\s*女仆");

    private void findMaid(String name, String text) {
        help = List.of();
        destinations = List.of();
        var request = AskAiMaidDirectory.read();
        settingsRead = request;
        status = "live_settings_reading";
        request.whenComplete((result, error) -> Minecraft.getInstance().execute(() -> {
            if (!finishRead(request)) return;
            if (error != null || result.outcome() != AskAiMaidDirectory.Outcome.OK) {
                status = error == null && result.outcome() == AskAiMaidDirectory.Outcome.MISSING_CHANNEL
                        ? "live_settings_missing" : "live_settings_read_failed";
                return;
            }
            var match = name == null ? AskAiMaidDirectory.matchQuestion(text, result.contacts())
                    : AskAiMaidDirectory.match(name, result.contacts());
            maidQuestion = text;
            switch (match.state()) {
                case UNIQUE -> openMaid(match.candidates().get(0));
                case AMBIGUOUS -> {
                    maidChoices = match.candidates();
                    status = "live_maid_choose";
                }
                case NO_MATCH -> status = "live_maid_no_match";
            }
        }));
    }

    private void openMaid(Contact contact) {
        if (!isCurrent()) return;
        var page = forMaid(contact.stableId(), contact.name(), maidQuestion);
        PhoneOverlay.pushPage(page);
        page.submit();
    }

    private boolean finishRead(CompletableFuture<?> request) {
        if (settingsRead != request) return false;
        settingsRead = null;
        latest = true;
        PhoneOverlay.requestRedraw();
        return isCurrent();
    }

    private String scopedQuery(String text) {
        return maid == null ? text : AskAiMaidDirectory.stripName(text.replace(maid.stableId(), ""), maid.name());
    }

    private ContextSelection scopedContext(String query) {
        boolean followUp = AskAiMaidVoiceRead.shortFollowUp(query);
        var topic = followUp ? lastSocial : AskAiMaidSettingsRead.topic(query, maid != null);
        boolean voice = maid != null && (AskAiMaidVoiceRead.wantsState(query) || followUp && lastVoice);
        return topic == null && !voice
                ? new ContextSelection(NORMAL, true)
                : new ContextSelection(new ProviderContext(topic, voice), followUp);
    }

    private void askScoped(String text) {
        String language = Minecraft.getInstance().getLanguageManager().getSelected();
        String query = scopedQuery(text);
        var selection = scopedContext(query);
        var topic = selection.provider().social();
        boolean voice = selection.provider().voice();
        help = AskAiManualSources.sourcesFor(query, language);
        if (topic == null && !voice) {
            sendQuestion(query, language);
            return;
        }
        if (voice) voiceSettingsLink = () -> PhoneOverlay.pushPage(new MaidVoiceSettingsPage(maid.stableId(), maid.name()));
        if (topic != null) settingsLink = () -> PhoneOverlay.pushPage(maid == null
                        ? new SocialSettingsPage(topic.world() ? SocialSettingsPage.Scope.WORLD : SocialSettingsPage.Scope.OWNER)
                        : new SocialSettingsPage(maid.stableId(), maid.name()));
        status = "live_settings_reading";
        CompletableFuture<com.huhutalk.network.SocialSettingsPayloads.Receipt> social = topic == null ? CompletableFuture.completedFuture(null)
                : AskAiMaidSettingsRead.request(maid == null ? "" : maid.stableId());
        var request = social.thenCompose(receipt -> {
            if (topic != null && AskAiMaidSettingsRead.failure(receipt) != null || !voice || !isCurrent()) {
                return CompletableFuture.completedFuture(new SettingsResult(receipt, null));
            }
            return AskAiMaidVoiceRead.request(maid.stableId()).thenApply(reply -> new SettingsResult(receipt, reply));
        }).orTimeout(10, TimeUnit.SECONDS);
        settingsRead = request;
        request.whenComplete((result, error) -> Minecraft.getInstance().execute(() -> {
            if (!finishRead(request)) return;
            if (error != null) {
                status = "live_settings_read_failed";
                return;
            }
            String failure = topic == null ? null : AskAiMaidSettingsRead.failure(result.social());
            var voiceFact = voice ? AskAiMaidVoiceRead.project(result.voice()) : null;
            if (failure != null || voice && voiceFact == null) {
                status = failure == null ? "live_settings_voice_unavailable" : failure;
                return;
            }
            var sources = new ArrayList<>(help);
            if (topic != null) sources.add(new AskAiClient.Source(shippedFactLabel(language, "live_settings_current", "Current social settings"),
                    AskAiMaidSettingsRead.project(result.social().snapshot(), topic)));
            if (voiceFact != null) {
                localVoice = tr(voiceFact.source()) + " · " + voiceFact.id();
                sources.add(new AskAiClient.Source(shippedFactLabel(language, "live_settings_voice", "Voice settings"),
                        shippedFactLabel(language, voiceFact.source(), "Voice source unavailable")));
            }
            help = List.copyOf(sources);
            sendQuestion(query, language, selection.provider(), selection.reuse());
        }));
    }

    private record SettingsResult(com.huhutalk.network.SocialSettingsPayloads.Receipt social,
                                  com.huhutalk.client.voice.VoiceSettingsClient.Reply voice) {}

    private void askGeneral(String text) {
        var client = Minecraft.getInstance();
        String language = client.getLanguageManager().getSelected();
        var sources = new ArrayList<>(AskAiManualSources.sourcesFor(text, language));
        help = List.copyOf(sources);
        sendQuestion(text, language);
    }

    private static String videoSettingValue(String id) {
        return switch (id) {
            case "settings.video.quality" -> HuhuTalkClientSettings.getVideoCallQuality().id();
            case "settings.video.group_quality" -> Boolean.toString(HuhuTalkClientSettings.isGroupVideoBestPerformance());
            case "settings.video.shaders" ->
                    "private_player=" + HuhuTalkClientSettings.isVideoShadersEnabled(false, false) +
                    ", private_maid=" + HuhuTalkClientSettings.isVideoShadersEnabled(false, true) +
                    ", group_player=" + HuhuTalkClientSettings.isVideoShadersEnabled(true, false) +
                    ", group_maid=" + HuhuTalkClientSettings.isVideoShadersEnabled(true, true);
            default -> null;
        };
    }

    private void sendQuestion(String text, String language) {
        sendQuestion(text, language, NORMAL, true);
    }

    private List<AskAiClient.Turn> requestContext(ProviderContext providerContext, boolean reuseContext) {
        if (group != null || providerContext.equals(NORMAL)) return conversation.context();
        return reuseContext ? pageHistory.getOrDefault(providerContext, List.of()) : List.of();
    }

    private String sessionNote() {
        String subject = tr(group != null ? "session_group" : maid != null ? "session_maid" : "session_general");
        if (conversation == null) return tr("session_note_empty", subject);
        String draft = AskAiClient.redact(question.value().strip());
        var selection = group != null || draft.isEmpty()
                ? new ContextSelection(NORMAL, true) : scopedContext(scopedQuery(draft));
        int count = requestContext(selection.provider(), selection.reuse()).size();
        if (group == null && !selection.provider().equals(NORMAL)) {
            // AskAiClient serializes only the last four turns from provider history.
            count = Math.min(count, 4);
        }
        return count == 0 ? tr("session_note_empty", subject) : tr("session_note", subject, count);
    }

    private void sendQuestion(String text, String language, ProviderContext providerContext, boolean reuseContext) {
        if (!isCurrent()) return;
        var sources = new ArrayList<>(help);
        sources.addAll(AskAiSettingKnowledge.sourcesFor(text, language,
                group != null || providerContext.equals(NORMAL) ? AskAiPage::videoSettingValue : id -> null));
        var context = requestContext(providerContext, reuseContext);
        com.huhutalk.client.assist.AskAiSocialKnowledge.append(sources, text, context, language,
                group == null && maid == null && providerContext.equals(NORMAL) ? help.size() : 0);
        AskAiControls.append(sources, text, context, language);
        help = List.copyOf(sources);
        destinations = HelpCatalog.search(text).stream().map(HelpCatalog.Topic::destination)
                .filter(d -> destinationKey(d) != null).distinct().toList();
        var client = Minecraft.getInstance();
        latest = true;
        submittedDraft = question.value();
        boolean personal = AskAiClient.hasKey();
        if (!personal && !canUseLocalSite()) {
            status = "no_key";
            return;
        }
        var version = ModList.get().getModContainerById(HuhuTalk.MOD_ID)
                .map(mod -> mod.getModInfo().getVersion().toString()).orElse("");
        var lookup = lookupAllowed ? new AskAiLookup(language, () -> lookupAllowed
                && isCurrent() && personal == AskAiClient.hasKey()
                && (personal || AskAiClient.canUseLocalSite())) : null;
        var plan = lookup == null ? new AskAiLookup.Plan(help, null)
                : lookup.plan(text, context, help);
        var request = personal
                ? AskAiClient.askWithHistory(text, context, plan.sources(), version, language, MaidModPresence.isLoaded(), plan.fallback())
                : AskAiClient.askUsingLocalSiteWithHistory(text, context, plan.sources(), version, language, plan.fallback());
        pendingQuestion = text;
        status = "waiting";
        pending = request;
        request.whenComplete((reply, error) -> client.execute(() -> {
            if (pending != request || !isCurrent()) return;
            pending = null;
            pendingQuestion = "";
            status = error != null ? "network" : reply.status().name().toLowerCase(Locale.ROOT);
            if (error == null && reply.status() == AskAiClient.Status.OK) {
                var turn = new AskAiClient.Turn(reply.question(), reply.answer());
                if (group == null && !providerContext.equals(NORMAL)) {
                    var currentTurns = new ArrayList<>(context);
                    currentTurns.add(turn);
                    pageHistory.put(providerContext, List.copyOf(currentTurns.subList(
                            Math.max(0, currentTurns.size() - AskAiConversationStore.MAX_TURNS), currentTurns.size())));
                    lastSocial = providerContext.social();
                    lastVoice = providerContext.voice();
                }
                var stored = session.append(scope(), turn);
                conversation.completed(turn, stored, group != null || providerContext.equals(NORMAL));
                history = conversation.display();
                question.value("");
                showSources = false;
                status = "answered";
            }
            latest = true;
            PhoneOverlay.requestRedraw();
        }));
    }

    @Override
    protected int contentHeight() {
        return bodyHeight;
    }

    @Override
    protected int bottomInset() {
        return question.preferredHeight(font()) + 2 * composerGap();
    }

    private int composerGap() {
        return PhoneText.px(5);
    }

    @Override
    protected int pageBackground() {
        return ChatPage.modern() ? ModernProfile.background() : super.pageBackground();
    }

    @Override
    protected void renderTopBar(GuiGraphics g, int x, int y, int width) {
        if (!usesModernTopBar()) {
            super.renderTopBar(g, x, y, width);
            return;
        }
        ChatPage.drawModernNav(g, font(), x, y, width, topBarHeight(), title(), "", 0, toolsWidth());
        if (AskAiUpdates.unread()) {
            drawUpdateDot(g, x + width - PhoneText.px(5) - 2, y + 2);
        }
    }

    private int toolsWidth() {
        return Math.min(26, PhoneText.px(24));
    }

    @Override
    protected int modernTopBarExtrasWidth(net.minecraft.client.gui.Font font, int width, int barHeight) {
        return toolsWidth();
    }

    @Override
    protected void renderTopBarExtras(GuiGraphics g, int x, int y, int w, int barHeight, int textY) {
        int left = x + w - toolsWidth();
        int inset = Math.max(1, PhoneText.px(2));
        g.fill(left + inset, y + inset, x + w - inset, y + barHeight - inset, colors().accentSoft());
        PhoneText.drawCenteredIn(g, font(), toolsOpen ? "×" : "…", left, y,
                toolsWidth(), barHeight, colors().textPrimary(), PhoneText.scale(0.9f));
        if (AskAiUpdates.unread()) drawUpdateDot(g, x + w - inset - PhoneText.px(5), y + inset);
    }

    @Override
    protected boolean onTopBarClick(double x, double y, int button, int action) {
        if (button != GLFW.GLFW_MOUSE_BUTTON_LEFT || action != GLFW.GLFW_PRESS || !isCurrent()
                || !hit(width() - toolsWidth(), 0, toolsWidth(), topBarHeight(), x, y)) return false;
        toolsOpen = !toolsOpen;
        conversationMenu = settings = showExamples = false;
        key.value("");
        latest = false;
        setScrollOffset(0);
        PhoneOverlay.requestRedraw();
        return true;
    }

    private void drawUpdateDot(GuiGraphics g, int x, int y) {
        int size = Math.max(3, PhoneText.px(5));
        int radius = ChatPage.modern() ? size / 2 : 0;
        PhoneShapes.fillRoundedRect(g, x - 1, y - 1, size + 2, size + 2, radius + 1, 0xFFFFF4F4);
        PhoneShapes.fillRoundedRect(g, x, y, size, size, radius, 0xFFE52D3C);
    }

    private int renderUpdatesButton(GuiGraphics g, int x, int y, int width, int top) {
        boolean unread = AskAiUpdates.unread();
        int bottom = rowButton(g, x, y, width, top, unread ? "updates_unread" : "updates",
                () -> openLocalPage(new AskAiUpdates()));
        if (unread) drawUpdateDot(g, x + width - PhoneText.px(12), y + top + PhoneText.px(5));
        return bottom;
    }

    private int renderAutonomyGuide(GuiGraphics g, int x, int y, int width, int top) {
        var guide = autonomyGuide;
        int pad = PhoneText.px(7);
        top = card(g, x + pad, y, width - 2 * pad, top, tr("autonomy_title"), tr("autonomy_body"), true);
        boolean world = guide.scope() == AutonomyGuide.Scope.WORLD;
        String reason = autonomyUnavailable(world);
        if (reason.isEmpty()) {
            top = rowButton(g, x, y, width, top, "autonomy_open", () -> {
                if (autonomyGuide != guide || !autonomyUnavailable(world).isEmpty()) return;
                if (guide.scope() == AutonomyGuide.Scope.GROUP_RHYTHM) {
                    if (group != null) GroupChatPage.openMembers(group);
                    else GroupChatPage.openSchedulingPicker();
                } else if (world && guide.quotaControls()) SocialSettingsPage.openQuotaControls();
                else if (world) AutonomyPage.open(com.huhutalk.core.social.AutonomyService.WORLD);
                else if (group != null) AutonomyPage.open(group.id());
                else openLocalPage(SettingsGuidePage.autonomyGroups());
            });
        } else {
            top = paragraph(g, x + pad, y, width - 2 * pad, top, tr(reason));
        }
        return top;
    }

    private String autonomyUnavailable(boolean world) {
        if (!AutonomyClient.available()) return "autonomy_unavailable";
        return !world && group == null && !supportsGroups() ? "autonomy_picker_unavailable" : "";
    }

    @Override
    protected void renderContent(GuiGraphics g, int x, int y, int width, int height, float partialTick) {
        updateDiagnosis();
        actions.clear();
        composerAction = null;
        renderedScroll = scrollOffset();
        int pad = PhoneText.px(7);
        int view = contentViewHeight();
        int resultTop;
        if (!isCurrent()) {
            clearGroupWork();
            paragraph(g, x + pad, y, width - 2 * pad, pad, tr("group_directory_session_lost"));
            return;
        }
        g.enableScissor(x, y, x + width, y + view);
        try {
            resultTop = layoutContent(g, x, y, width, view, pad);
        } finally {
            g.disableScissor();
        }
        if (latest) {
            latest = false;
            // Keep offline results readable from their first line.
            boolean showHelp = !help.isEmpty() && !status.equals("answered") && !busy();
            if (!choices.isEmpty() || !maidChoices.isEmpty()) setScrollOffset(0);
            else setScrollOffset(showHelp ? resultTop : maxScroll());
            PhoneOverlay.requestRedraw();
        }
        renderComposer(g, x, y, width, view);
    }

    private int layoutContent(GuiGraphics g, int x, int y, int width, int view, int pad) {
        int top = y - renderedScroll;
        int inner = width - 2 * pad;
        int next = pad;
        boolean showSettingChange = !cards.isEmpty();
        boolean modern = ChatPage.modern();
        boolean tools = !modern || toolsOpen || settings;
        boolean active = !history.isEmpty() || !pendingQuestion.isEmpty() || busy() || showSettingChange
                || autonomyGuide != null || !choices.isEmpty() || !maidChoices.isEmpty() || !status.isEmpty();
        next = renderUpdatesButton(g, x, top, width, next);
        if (tools) {
            if (modern && !busy() && !settings && !conversationMenu) {
                next = pair(g, x, top, width, next, "session_open", () -> conversationMenu = true,
                        "tools_link", this::toggleConnection, false);
            } else {
                if (!busy() && !settings) {
                    next = rowButton(g, x, top, width, next, conversationMenu ? "session_close" : "session_open",
                            () -> conversationMenu = !conversationMenu);
                    if (conversationMenu) {
                        next = paragraph(g, x + pad, top, inner, next, sessionNote());
                        if (group == null && maid == null && recentMaid != null) {
                            var contact = recentMaid;
                            next = rowButton(g, x, top, width, next, "resume_maid",
                                    () -> openLocalPage(forMaid(contact.stableId(), contact.name(), "")));
                        }
                        if (group == null && maid == null && recentGroup != null) {
                            var recent = GroupInboxClient.rows().stream().map(row -> row.group())
                                    .filter(candidate -> candidate.id().equals(recentGroup)).findFirst();
                            if (recent.isPresent()) next = rowButton(g, x, top, width, next, "resume_group",
                                    () -> openLocalPage(forGroup(recent.get(), "")));
                        }
                        if (conversation.setting != null) next = rowButton(g, x, top, width, next, "session_setting",
                                () -> openLocalPage(SettingsGuidePage.detail(conversation.setting)));
                        next = rowButton(g, x, top, width, next, "session_new", () -> resetConversation(true));
                        next = rowButton(g, x, top, width, next, "session_clear", () -> resetConversation(false));
                        next = paragraph(g, x + pad, top, inner, next, tr("lookup_note"));
                        next = rowButton(g, x, top, width, next, lookupAllowed ? "lookup_off" : "lookup_on", this::toggleLookup);
                        next = paragraph(g, x + pad, top, inner, next, tr("session_hint"));
                    }
                }
                next = rowButton(g, x, top, width, next, settings ? "close_connection" : "connection", this::toggleConnection);
            }
        }
        if (modern && !tools && active && !busy()) {
            next = rowButton(g, x, top, width, next, shortcutsOpen ? "quick_hide" : "quick_show", () -> {
                shortcutsOpen = !shortcutsOpen;
                showExamples = false;
                setScrollOffset(0);
            });
        }
        boolean quick = !busy() && !settings && (!modern || !tools && (!active || shortcutsOpen));
        if (quick && maid == null) {
            var target = GroupFollowUp.current(group == null ? "" : group.id().toString());
            if (target != null) {
                next = rowButton(g, x, top, width, next, "follow_budget", () -> openLocalPage(new GroupBudgetPage(target,
                        new GroupFollowUp.Question(target.field(), null, null, false, false))));
                next = rowButton(g, x, top, width, next, "forget_budget", GroupFollowUp::clear);
            }
            if (modern) {
                next = pair(g, x, top, width, next, "quick_replies",
                        () -> groupTool(com.huhutalk.network.GroupRepairPayloads.Topic.REPLIES, null),
                        "quick_opening", () -> groupTool(com.huhutalk.network.GroupRepairPayloads.Topic.OPENING, null), false);
                if (group == null) next = pair(g, x, top, width, next, "tools_trace", () -> groupTool(null, ""),
                        "quick_settings", () -> openLocalPage(new SettingsGuidePage("")), false);
                else next = rowButton(g, x, top, width, next, "tools_trace", () -> groupTool(null, ""));
            } else {
                next = rowButton(g, x, top, width, next, "repair_group", () -> groupTool(null, null));
                next = rowButton(g, x, top, width, next, "group_trace", () -> groupTool(null, ""));
                if (group == null) next = rowButton(g, x, top, width, next, "settings_guide",
                        () -> openLocalPage(new SettingsGuidePage("")));
            }
        }
        if (quick && (!active || shortcutsOpen)) {
            if (!active && !showExamples) {
                int examplesTop = view - pad - rowButtonStep();
                next = Math.max(examplesTop, drawWelcome(g, x + pad, top, inner, next, examplesTop));
            }
            next = rowButton(g, x, top, width, next, showExamples ? "hide_examples" : "show_examples",
                    () -> showExamples = !showExamples);
            if (showExamples) {
                String first = group != null ? "example_group_settings" : maid != null ? "example_maid_settings" : "example_social";
                for (String example : List.of(first, "example_voice", "example_maid")) {
                    next = rowButton(g, x, top, width, next, example, () -> {
                        if (!busy()) {
                            question.value(tr(example));
                            submit();
                        }
                    });
                }
            }
        }
        if (group != null) {
            next = paragraph(g, x + pad, top, inner, next, group.name());
            if (!groupSummary.isEmpty()) next = paragraph(g, x + pad, top, inner, next, groupSummary);
            if (!busy()) {
                next = rowButton(g, x, top, width, next, "group_read_button", () -> readGroup("", false));
                if (owner && ServerFeatureClient.groupQuickSetup()) {
                    next = rowButton(g, x, top, width, next, "group_setup_button", this::quickSetup);
                } else if (owner) {
                    next = paragraph(g, x + pad, top, inner, next, tr("quick_setup_unavailable"));
                } else if (!groupSummary.isEmpty()) {
                    next = paragraph(g, x + pad, top, inner, next, tr("group_setup_owner"));
                }
                if (credentialLink) {
                    next = rowButton(g, x, top, width, next, "group_setup_key",
                            () -> GroupDialoguePaymentPage.open(null));
                }
                if (sponsorshipLink) {
                    next = rowButton(g, x, top, width, next, "quick_setup_sponsor",
                            () -> GroupPlanPage.openPayment(group, null));
                }
            }
        }
        for (var choice : choices) {
            String label = choice.name() + " · " + choice.members().get(0).name()
                    + " · " + choice.id().toString().substring(0, 8);
            next = labeledButton(g, x, top, width, next, label,
                    () -> chooseGroup(choice));
        }
        if (maid != null) next = paragraph(g, x + pad, top, inner, next, maid.name());
        for (var contact : maidChoices) {
            String id = contact.stableId();
            next = labeledButton(g, x, top, width, next,
                    contact.name() + " · " + id.substring(0, Math.min(8, id.length())), () -> openMaid(contact));
        }
        if (!localVoice.isEmpty()) next = paragraph(g, x + pad, top, inner, next, tr("live_settings_voice") + " · " + localVoice);
        if (settingsLink != null) next = rowButton(g, x, top, width, next, "live_settings_open", settingsLink);
        if (voiceSettingsLink != null) next = rowButton(g, x, top, width, next, "live_settings_open_voice", voiceSettingsLink);
        if (settings) {
            int keyHeight = key.preferredHeight(font());
            key.placeholder(tr("key_placeholder")).bounds(pad, next, inner, keyHeight);
            key.render(g, x, top);
            next += keyHeight + pad;
            if (AskAiClient.hasKey()) {
                next = rowButton(g, x, top, width, next, "clear_key", () -> {
                    cancelRequest();
                    AskAiClient.setKey("");
                    status = "";
                });
            }
            next = paragraph(g, x + pad, top, inner, next, tr(AskAiClient.hasKey() ? "personal_connection"
                    : canUseLocalSite() ? "inherited_connection" : "personal_required") + "\n" + tr("connection_notice"));
        }
        for (int index = 0; index <= history.size(); index++) {
            for (var card : cards) {
                if (card.after() == index) next = renderSettingChange(g, x, top, width, next, card);
            }
            if (index == history.size()) break;
            var turn = history.get(index);
            next = bubble(g, x + pad, top, inner, next, turn.question(), true);
            next = bubble(g, x + pad, top, inner, next, turn.answer(), false);
        }
        if (diagnosis != null) next = paragraph(g, x + pad, top, inner, next, GroupRepairPage.tr("reading"));
        if (autonomyGuide != null) next = renderAutonomyGuide(g, x, top, width, next);
        if (!pendingQuestion.isEmpty()) {
            next = bubble(g, x + pad, top, inner, next, pendingQuestion, true);
        }
        int resultTop = next;
        if (!status.isEmpty()) next = paragraph(g, x + pad, top, inner, next, tr(status));
        if (!busy() && !submittedDraft.isBlank() && submittedDraft.equals(question.value()) && retryableStatus()) {
            next = rowButton(g, x, top, width, next, "retry", this::submit);
        }
        if (!busy() && (!help.isEmpty() || !destinations.isEmpty())) {
            if (!history.isEmpty()) next = rowButton(g, x, top, width, next,
                    showSources ? "hide_sources" : "show_sources", () -> showSources = !showSources);
            if (history.isEmpty() || showSources) {
                for (var source : help) {
                    next = card(g, x + pad, top, inner, next, source.title(), source.body(), false);
                }
                for (var destination : destinations) {
                    next = rowButton(g, x, top, width, next, destinationKey(destination), () -> open(destination));
                }
            }
        }
        bodyHeight = next;
        if (renderedScroll > maxScroll()) {
            setScrollOffset(maxScroll());
            PhoneOverlay.requestRedraw();
        }
        return resultTop;
    }

    private boolean busy() {
        return diagnosis != null || pending != null || settingsRead != null || groupRequest != null;
    }

    private boolean retryableStatus() {
        return switch (status) {
            case "no_key", "auth", "balance", "rate", "service", "network", "invalid_response" -> true;
            default -> false;
        };
    }

    private int drawWelcome(GuiGraphics g, int x, int y, int width, int top, int bottom) {
        int gap = Math.min(8, PhoneText.px(7));
        float scale = PhoneText.scale(1.05f);
        var lines = wrap(tr("intro"), width, scale);
        int lineHeight = PhoneText.height(font(), scale) + PhoneText.px(2);
        int textHeight = lines.size() * lineHeight;
        int available = bottom - top - 3 * gap - textHeight;
        int icon = Math.min(width, Math.min(PhoneText.px(56), Math.max(PhoneText.px(26), available)));
        int blockHeight = icon + gap + textHeight;
        int blockTop = top + Math.max(gap, (bottom - top - blockHeight) / 2);
        DesktopIconTexture.draw(g, ICON, x + (width - icon) / 2, y + blockTop,
                icon, icon, ICON_SIZE, ICON_SIZE);
        int textTop = y + blockTop + icon + gap;
        for (var line : lines) {
            PhoneText.draw(g, font(), line, x + (width - PhoneText.width(font(), line, scale)) / 2,
                    textTop, colors().textPrimary(), scale);
            textTop += lineHeight;
        }
        return blockTop + blockHeight + gap;
    }

    private void renderComposer(GuiGraphics g, int x, int y, int width, int view) {
        String label = tr(busy() ? "cancel_short" : "send_short");
        int sendWidth = Math.max(PhoneText.px(30),
                PhoneText.width(font(), label, PhoneText.scale(.88f)) + 2 * PhoneText.px(7));
        var layout = AskAiComposerLayout.fit(width, PhoneText.px(7), PhoneText.px(4), sendWidth);
        int top = view + composerGap();
        int height = question.preferredHeight(font());
        g.fill(x, y + view, x + width, y + view + bottomInset(),
                ChatPage.modern() ? ModernInbox.paper() : colors().pageBg());
        g.fill(x, y + view, x + width, y + view + 1, colors().divider());
        boolean busy = busy();
        question.setEnabled(!busy);
        question.placeholder(tr("question_short")).bounds(layout.fieldX(), top, layout.fieldWidth(), height);
        question.render(g, x, y);
        Runnable run = busy ? this::cancelFromComposer : question.value().isBlank() ? null : this::submit;
        composerAction = buttonAt(g, x, y, layout.sendX(), top, layout.sendWidth(), height,
                label, !busy && run != null, run);
    }

    private void cancelFromComposer() {
        cancelRequest();
        status = "cancelled";
        latest = true;
    }

    private int bubble(GuiGraphics g, int x, int y, int width, int top, String text, boolean player) {
        if (text.isBlank()) return top;
        boolean modern = ChatPage.modern();
        int inset = Math.min(PhoneText.px(6), width / 8);
        float scale = PhoneText.scale(.92f);
        int lineHeight = PhoneText.height(font(), scale) + PhoneText.px(2);
        int cap = Math.round(width * (modern ? .91f : .84f));
        var lines = wrap(text, cap - 2 * inset, scale);
        int textWidth = 0;
        for (var line : lines) textWidth = Math.max(textWidth, PhoneText.width(font(), line, scale));
        int bubbleWidth = Math.min(cap, textWidth + 2 * inset);
        int height = lines.size() * lineHeight + 2 * inset;
        int left = player ? x + width - bubbleWidth : x;
        int background = modern ? (player ? ThemeManager.modern(0xFFFFDBE7) : ModernInbox.paper())
                : (player ? colors().playerBubble() : colors().maidBubble());
        int ink = modern ? ModernInbox.ink() : (player ? colors().playerText() : colors().maidText());
        PhoneShapes.fillRoundedRect(g, left, y + top, bubbleWidth, height, PhoneText.px(6), background);
        int lineY = y + top + inset;
        for (var line : lines) {
            PhoneText.draw(g, font(), line, left + inset, lineY, ink, scale);
            lineY += lineHeight;
        }
        return top + height + PhoneText.px(modern ? 8 : 5);
    }

    private List<FormattedCharSequence> wrap(String text, int width, float scale) {
        return font().split(Component.literal(text), Math.max(1, (int) (width / scale)));
    }

    private int card(GuiGraphics g, int x, int y, int width, int top, String heading, String text, boolean primary) {
        int inset = PhoneText.px(6);
        float scale = PhoneText.scale(0.92f);
        int lineHeight = Math.max(1, PhoneText.height(font(), scale)) + PhoneText.px(2);
        var body = wrap(text, width - 2 * inset, scale);
        List<FormattedCharSequence> title = heading == null ? List.of() : wrap(heading, width - 2 * inset, scale);
        int gap = title.isEmpty() ? 0 : PhoneText.px(3);
        int cardHeight = (body.size() + title.size()) * lineHeight + 2 * inset + gap;
        int dy = y + top;
        if (ChatPage.modern()) ModernProfile.card(g, x, dy, width, cardHeight);
        else PhoneShapes.fillRoundedRect(g, x, dy, width, cardHeight, inset, colors().cardBg());
        int lineY = dy + inset;
        for (var line : title) {
            PhoneText.draw(g, font(), line, x + inset, lineY, ChatPage.modern() ? ModernInbox.rose() : colors().accent(), scale);
            lineY += lineHeight;
        }
        lineY += gap;
        for (var line : body) {
            PhoneText.draw(g, font(), line, x + inset, lineY,
                    ChatPage.modern() ? ModernInbox.ink() : primary ? colors().textPrimary() : colors().textSecondary(), scale);
            lineY += lineHeight;
        }
        return top + cardHeight + PhoneText.px(5);
    }

    private int paragraph(GuiGraphics g, int x, int y, int width, int top, String text) {
        return card(g, x, y, width, top, null, text, false);
    }

    private int pair(GuiGraphics g, int x, int y, int w, int top, String a, Runnable left,
                     String b, Runnable right, boolean primary) {
        int pad = PhoneText.px(7), gap = PhoneText.px(4), half = (w - 2 * pad - gap) / 2;
        float scale = PhoneText.scale(.88f);
        boolean stacked = Math.max(PhoneText.width(font(), tr(a), scale), PhoneText.width(font(), tr(b), scale))
                + 2 * gap > half;
        int h = rowButtonStep() - gap;
        actions.add(buttonAt(g, x, y, pad, top, stacked ? w - 2 * pad : half, h, tr(a), primary, left));
        if (stacked) return rowButton(g, x, y, w, top + rowButtonStep(), b, right);
        actions.add(buttonAt(g, x, y, pad + half + gap, top, half, h, tr(b), false, right));
        return top + rowButtonStep();
    }

    private void toggleConnection() {
        settings = !settings;
        conversationMenu = false;
        key.value("");
        setScrollOffset(0);
    }

    private int rowButton(GuiGraphics g, int x, int y, int width, int top, String key, Runnable action) {
        return labeledButton(g, x, y, width, top, tr(key), action);
    }

    private int rowButtonStep() {
        return PhoneText.px(19) + PhoneText.px(4);
    }

    private int labeledButton(GuiGraphics g, int x, int y, int width, int top, String label, Runnable action) {
        int pad = Math.min(8, PhoneText.px(7));
        Action hit = buttonAt(g, x, y, pad, top, width - 2 * pad, PhoneText.px(19), label, false, action);
        if (hit != null) actions.add(hit);
        return top + rowButtonStep();
    }

    private Action buttonAt(GuiGraphics g, int x, int y, int left, int top, int width, int height,
                            String label, boolean primary, Runnable run) {
        int background = run == null ? colors().neutralBg() : primary ? colors().accentSoft() : colors().cardBg();
        int ink = run == null ? colors().textMuted() : colors().textPrimary();
        if (ChatPage.modern()) {
            background = run == null ? 0xFFEDE7EB : primary ? ModernInbox.rose() : ThemeManager.modern(0xFFFBE1EC);
            ink = run == null ? ModernInbox.muted() : primary ? -1 : ModernInbox.rose();
        }
        PhoneShapes.fillRoundedRect(g, x + left, y + top, width, height,
                Math.min(PhoneText.px(6), height / 2), background);
        float scale = Math.min(PhoneText.scale(.88f), (width - 2f) / Math.max(1, font().width(label)));
        scale = Math.max(.25f, scale);
        String fitted = PhoneText.truncate(font(), label, Math.max(1, width - 2), scale);
        PhoneText.drawCenteredIn(g, font(), fitted, x + left, y + top, width, height, ink, scale);
        return run == null ? null : new Action(left, top, width, height, run);
    }

    @Override
    protected boolean onContentClick(double x, double y, int button, int action) {
        if (y < 0 || button != GLFW.GLFW_MOUSE_BUTTON_LEFT || action != GLFW.GLFW_PRESS || !isCurrent()) return false;
        boolean footer = y >= contentViewHeight();
        if (footer) {
            if (!question.mousePressed(x, y, button)) activate(composerAction, x, y);
            return true;
        }
        double logical = y + renderedScroll;
        if (settings && key.mousePressed(x, logical, button)) return true;
        for (var item : actions) {
            if (activate(item, x, logical)) return true;
        }
        return false;
    }

    private boolean activate(Action item, double x, double y) {
        if (item == null || !hit(item.x(), item.y(), item.width(), item.height(), x, y)) return false;
        item.run().run();
        PhoneOverlay.requestRedraw();
        return true;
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
            case SOCIAL_GROUP -> GroupChatPage.openSchedulingPicker();
            case SPACE -> SpaceParticipationSettingsPage.open();
            case NONE -> { }
        }
    }

    private static String shippedFactLabel(String language, String key, String fallback) {
        String value = ManualTextSource.shippedText(language, "gui.huhutalk.ask_ai." + key);
        return value == null ? fallback : value;
    }

    private static String tr(String key, Object... args) {
        return PhoneText.tr("gui.huhutalk.ask_ai." + key, args);
    }
}
