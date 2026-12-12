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
    static final ResourceLocation ICON = new ResourceLocation(HuhuTalk.MOD_ID, "textures/icon/ask_ai.png");
    static final int ICON_SIZE = 1254;
    private static final List<String> EXAMPLES = List.of("example_social", "example_voice", "example_maid");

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
    private List<AskAiClient.Turn> history = List.of();
    private List<AskAiClient.Source> help = List.of();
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
    private static final ProviderContext NORMAL = new ProviderContext(null, false);
    private AskAiMaidSettingsRead.Topic lastSocial;
    private boolean lastVoice;
    private Runnable settingsLink;
    private Runnable voiceSettingsLink;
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
        session = Session.current();
        pageHistory.clear();
        history = session == null ? List.of() : session.load(scope());
        clearGroupWork();
        help = List.of();
        status = "";
        if (group != null) {
            readGroup(entryQuestion, entrySetup);
            entryQuestion = "";
            entrySetup = false;
        }
        showExamples = false;
        setScrollOffset(0);
    }

    @Override
    public void onClose() {
        cancelRequest();
        session = null;
        key.value("");
    }

    @Override
    public void onPhoneHidden() {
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

    private boolean supportsGroups() {
        var connection = session == null ? null : session.connection();
        return connection != null && connection.getConnection().isConnected()
                && PacketTransport.supports(connection.getConnection());
    }

    private void clearGroupWork() {
        groupRequest = null;
        groupOperation = null;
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
        if (!isCurrent() || pending != null || groupRequest != null || settingsRead != null) return;
        pendingQuestion = text;
        setupAfterRead = setup;
        help = List.of();
        owner = false;
        groupSummary = "";
        if (!supportsGroups()) {
            finishGroupOperation("group_read_missing_channel");
            return;
        }
        UUID id = beginGroupOperation(GroupOperation.READ, "group_reading", "group_read_failed");
        PacketDistributor.sendToServer(new GroupTextSchedulingPayloads.Request(id, group.id(), null, null));
    }

    private void directoryPage(UUID after) {
        UUID id = beginGroupOperation(GroupOperation.DIRECTORY, "group_directory_reading", "group_directory_expired");
        GroupInboxClient.requestDirectoryPage(id, after);
    }

    private void quickSetup() {
        if (!isCurrent() || groupRequest != null || pending != null) return;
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
        if (!isCurrent() || pending != null || groupRequest != null || settingsRead != null) return;
        var text = AskAiClient.redact(question.value().strip());
        if (text.isEmpty()) return;
        boolean setup = AskAiNamedTarget.quickSetupCommand(text);
        if (group != null) {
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

    private void askScoped(String text) {
        String language = Minecraft.getInstance().getLanguageManager().getSelected();
        String query = maid == null ? text : AskAiMaidDirectory.stripName(text.replace(maid.stableId(), ""), maid.name());
        boolean followUp = AskAiMaidVoiceRead.shortFollowUp(query);
        var topic = followUp ? lastSocial : AskAiMaidSettingsRead.topic(query, maid != null);
        boolean voice = maid != null && (AskAiMaidVoiceRead.wantsState(query) || followUp && lastVoice);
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
            sendQuestion(query, language, new ProviderContext(topic, voice), followUp);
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

    private void sendQuestion(String text, String language, ProviderContext providerContext, boolean reuseContext) {
        if (!isCurrent()) return;
        var sources = new ArrayList<>(help);
        sources.addAll(AskAiSettingKnowledge.sourcesFor(text, language,
                group != null || providerContext.equals(NORMAL) ? AskAiPage::videoSettingValue : id -> null));
        help = List.copyOf(sources);
        var client = Minecraft.getInstance();
        latest = true;
        boolean personal = AskAiClient.hasKey();
        if (!personal && !canUseLocalSite()) {
            status = "no_key";
            return;
        }
        var version = ModList.get().getModContainerById(HuhuTalk.MOD_ID)
                .map(mod -> mod.getModInfo().getVersion().toString()).orElse("");
        var context = group != null ? history : reuseContext
                ? pageHistory.getOrDefault(providerContext, List.of()) : List.<AskAiClient.Turn>of();
        var request = personal
                ? AskAiClient.askWithHistory(text, context, help, version, language, MaidModPresence.isLoaded())
                : AskAiClient.askUsingLocalSiteWithHistory(text, context, help, version, language);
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
                if (group == null) {
                    var currentTurns = new ArrayList<>(context);
                    currentTurns.add(turn);
                    pageHistory.put(providerContext, List.copyOf(currentTurns.subList(
                            Math.max(0, currentTurns.size() - AskAiConversationStore.MAX_TURNS), currentTurns.size())));
                    lastSocial = providerContext.social();
                    lastVoice = providerContext.voice();
                }
                var stored = session.append(scope(), turn);
                if (stored == null) {
                    var live = new ArrayList<>(history);
                    live.add(turn);
                    history = List.copyOf(live.subList(
                            Math.max(0, live.size() - AskAiConversationStore.MAX_TURNS), live.size()));
                } else {
                    history = stored;
                }
                question.value("");
                help = List.of();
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
        return question.preferredHeight(font()) + PhoneText.px(22);
    }

    @Override
    protected void renderContent(GuiGraphics g, int x, int y, int width, int height, float partialTick) {
        actions.clear();
        composerAction = null;
        renderedScroll = scrollOffset();
        int pad = PhoneText.px(4);
        int view = contentViewHeight();
        int next = pad;
        int resultTop = 0;
        if (!isCurrent()) {
            clearGroupWork();
            paragraph(g, x + pad, y, width - 2 * pad, next, tr("group_directory_session_lost"));
            return;
        }
        g.enableScissor(x, y, x + width, y + view);
        try {
            int top = y - renderedScroll;
            int inner = width - 2 * pad;
            boolean welcome = history.isEmpty() && pending == null && status.isEmpty() && !settings;
            if (welcome) {
                int iconSize = Math.min(inner, PhoneText.px(43));
                DesktopIconTexture.draw(g, ICON, x + (width - iconSize) / 2, top + next,
                        iconSize, iconSize, ICON_SIZE, ICON_SIZE);
                next += iconSize + pad;
            }
            next = paragraph(g, x + pad, top, inner, next, tr("intro"));
            next = paragraph(g, x + pad, top, inner, next, tr("offline_help"));
            next = button(g, x, top, width, next, "open_manual", () -> PhoneOverlay.pushPage(new ManualPage()));
            next = button(g, x, top, width, next, settings ? "close_connection" : "connection",
                    () -> settings = !settings);
            if (welcome) {
                next = button(g, x, top, width, next, showExamples ? "hide_examples" : "show_examples",
                        () -> showExamples = !showExamples);
                if (showExamples) {
                    for (String example : EXAMPLES) {
                        next = button(g, x, top, width, next, example, () -> {
                            question.value(tr(example));
                            submit();
                        });
                    }
                }
            }
            if (group != null) {
                next = paragraph(g, x + pad, top, inner, next, group.name());
                if (!groupSummary.isEmpty()) next = paragraph(g, x + pad, top, inner, next, groupSummary);
                if (groupRequest == null && pending == null) {
                    next = button(g, x, top, width, next, "group_read_button", () -> readGroup("", false));
                    if (owner && ServerFeatureClient.groupQuickSetup()) {
                        next = button(g, x, top, width, next, "group_setup_button", this::quickSetup);
                    } else if (owner) {
                        next = paragraph(g, x + pad, top, inner, next, tr("quick_setup_unavailable"));
                    } else if (!groupSummary.isEmpty()) {
                        next = paragraph(g, x + pad, top, inner, next, tr("group_setup_owner"));
                    }
                    if (credentialLink) {
                        next = button(g, x, top, width, next, "group_setup_key",
                                () -> GroupDialoguePaymentPage.open(null));
                    }
                    if (sponsorshipLink) {
                        next = button(g, x, top, width, next, "quick_setup_sponsor",
                                () -> GroupDialoguePaymentPage.open(group.id()));
                    }
                }
            }
            for (var choice : choices) {
                String label = choice.name() + " · " + choice.members().get(0).name()
                        + " · " + choice.id().toString().substring(0, 8);
                next = labeledButton(g, x, top, width, next, label,
                        () -> openGroup(choice, choiceQuestion, choiceSetup));
            }
            if (maid != null) next = paragraph(g, x + pad, top, inner, next, maid.name());
            for (var contact : maidChoices) {
                String id = contact.stableId();
                next = labeledButton(g, x, top, width, next,
                        contact.name() + " · " + id.substring(0, Math.min(8, id.length())), () -> openMaid(contact));
            }
            if (!localVoice.isEmpty()) next = paragraph(g, x + pad, top, inner, next, tr("live_settings_voice") + " · " + localVoice);
            if (settingsLink != null) next = button(g, x, top, width, next, "live_settings_open", settingsLink);
            if (voiceSettingsLink != null) next = button(g, x, top, width, next, "live_settings_open_voice", voiceSettingsLink);
            if (settings) {
                next = paragraph(g, x + pad, top, inner, next, tr(AskAiClient.hasKey() ? "personal_connection"
                        : canUseLocalSite() ? "inherited_connection" : "personal_required"));
                int keyHeight = key.preferredHeight(font());
                key.placeholder(tr("key_placeholder")).bounds(pad, next, inner, keyHeight);
                key.render(g, x, top);
                next += keyHeight + pad;
                if (AskAiClient.hasKey()) {
                    next = button(g, x, top, width, next, "clear_key", () -> {
                        AskAiClient.setKey("");
                        status = "";
                    });
                }
            }
            for (var turn : history) {
                next = paragraph(g, x + pad, top, inner, next, "> " + turn.question());
                next = paragraph(g, x + pad, top, inner, next, "Null · " + turn.answer());
            }
            if (!pendingQuestion.isEmpty()) {
                next = paragraph(g, x + pad, top, inner, next, "> " + pendingQuestion);
            }
            resultTop = next;
            if (!status.isEmpty()) next = paragraph(g, x + pad, top, inner, next, tr(status));
            if (!help.isEmpty()) {
                next = paragraph(g, x + pad, top, inner, next, tr("sources"));
                for (var source : help) {
                    next = paragraph(g, x + pad, top, inner, next, source.title() + "\n" + source.body());
                }
            }
        } finally {
            g.disableScissor();
        }
        bodyHeight = next;
        if (latest) {
            latest = false;
            // Keep offline results readable from their first line.
            setScrollOffset(help.isEmpty() ? maxScroll() : resultTop);
            PhoneOverlay.requestRedraw();
        }
        int questionHeight = question.preferredHeight(font());
        question.placeholder(tr("question")).bounds(pad, view + pad, width - 2 * pad, questionHeight);
        question.render(g, x, y);
        int actionTop = view + questionHeight + pad;
        button(g, x, y, width, actionTop, pending == null && settingsRead == null ? "send_short" : "cancel_short", () -> {
            if (pending == null && settingsRead == null) {
                submit();
            } else {
                cancelRequest();
                status = "cancelled";
                latest = true;
            }
        });
        composerAction = actions.remove(actions.size() - 1);
    }

    private int paragraph(GuiGraphics g, int x, int y, int width, int top, String text) {
        float scale = PhoneText.scale(0.9f);
        int lineHeight = PhoneText.height(font(), scale) + PhoneText.px(2);
        for (var line : font().split(Component.literal(text), Math.max(1, (int) (width / scale)))) {
            PhoneText.draw(g, font(), line, x, y + top, colors().textPrimary(), scale);
            top += lineHeight;
        }
        return top + PhoneText.px(4);
    }

    private int button(GuiGraphics g, int x, int y, int width, int top, String label, Runnable action) {
        return labeledButton(g, x, y, width, top, tr(label), action);
    }

    private int labeledButton(GuiGraphics g, int x, int y, int width, int top, String label, Runnable action) {
        int pad = PhoneText.px(4);
        int row = PhoneText.px(16);
        g.fill(x + pad, y + top, x + width - pad, y + top + row, colors().accentSoft());
        PhoneText.drawCenteredIn(g, font(), label, x + pad, y + top, width - 2 * pad, row,
                colors().textPrimary(), PhoneText.scale(0.85f));
        actions.add(new Action(pad, top, width - 2 * pad, row, action));
        return top + row + pad;
    }

    @Override
    protected boolean onContentClick(double x, double y, int button, int action) {
        if (button != GLFW.GLFW_MOUSE_BUTTON_LEFT || action != GLFW.GLFW_PRESS || !isCurrent()) return false;
        boolean footer = y >= contentViewHeight();
        if (footer) {
            return (pending == null && question.mousePressed(x, y, button)) || activate(composerAction, x, y);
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

    private static String shippedFactLabel(String language, String key, String fallback) {
        String value = ManualTextSource.shippedText(language, "gui.huhutalk.ask_ai." + key);
        return value == null ? fallback : value;
    }

    private static String tr(String key, Object... args) {
        return PhoneText.tr("gui.huhutalk.ask_ai." + key, args);
    }
}
