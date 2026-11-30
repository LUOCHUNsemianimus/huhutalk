package com.huhutalk.phone.pages;

import com.huhutalk.HuhuTalk;
import com.huhutalk.api.phone.ui.PhonePage;
import com.huhutalk.api.phone.ui.PhoneRow;
import com.huhutalk.api.phone.ui.PhoneShapes;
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
import com.huhutalk.common.chat.GroupChat;
import com.huhutalk.common.chat.GroupChat.Actor;
import com.huhutalk.common.chat.GroupChat.Group;
import com.huhutalk.common.chat.GroupChat.Member;
import com.huhutalk.common.chat.GroupChat.Message;
import com.huhutalk.common.chat.GroupChat.MessageType;
import com.huhutalk.common.chat.GroupChat.Scheduling;
import com.huhutalk.common.space.SpaceSubject;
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
import net.neoforged.neoforge.network.PacketDistributor;
import net.neoforged.neoforge.network.registration.NetworkRegistry;
import org.lwjgl.glfw.GLFW;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

@EventBusSubscriber(modid = HuhuTalk.MOD_ID, value = Dist.CLIENT)
public final class GroupChatPage extends PhonePage {
    private enum View { GROUPS, CREATE, CONTACT_CREATE, NEARBY, ADD_MAIDS, INVITE, CHAT, MEMBERS, SCHEDULING }
    private enum SettingsView { OVERVIEW, ALL_MEMBERS, MANAGE }

    private final View view;
    private final PhoneTextArea input;
    private final ChatPage extensions;
    private final GroupChatMedia media;
    private boolean mediaSending;
    private final Map<UUID, Group> groups = new LinkedHashMap<>();
    private final Map<Actor, Member> candidates = new LinkedHashMap<>();
    private final LinkedHashSet<String> pendingMaidAvatars = new LinkedHashSet<>();
    private Group avatarGroup;
    private final Set<Actor> selected = new LinkedHashSet<>();
    private final TreeMap<Long, Message> messages = new TreeMap<>();
    private final GroupChatPlayback playback = new GroupChatPlayback();
    private Group group;
    private UUID groupCursor;
    private long candidateCursor;
    private boolean more = true;
    private boolean historyLoaded;
    private long renderedThrough;
    private long acknowledgedThrough;
    private long nextReadAttempt;
    private ClientPacketListener session;
    private Request pending;
    private Response deferred;
    private Request retry;
    private Scheduling savedScheduling;
    private Scheduling draftScheduling;
    private long deadline;
    private long nextCandidates;
    private long roomExpires;
    private String status = "";
    private final GroupMentionDraft mentions = new GroupMentionDraft();
    private final GroupMentionEditBox.Clipboard mentionClipboard = new GroupMentionEditBox.Clipboard();
    private final Map<Actor, Member> former = new LinkedHashMap<>();
    private record MessageBubble(Message message, ChatPage.TextBubbleMetrics metrics, int part, boolean last) {}
    private List<MessageBubble> wraps;
    private long latestSequence;
    private long clearedThrough;
    private boolean muted;
    private boolean optionsLoaded;
    private boolean removed;
    private int mentionStart = -1;
    private int mentionOffset;
    private Member memberMenu;
    private record MemberTarget(Member member, long sequence, int part) {}
    private static final long AVATAR_SHAKE_MS = 220;
    private MemberTarget heldMember;
    private long avatarShakeStarted;
    private Action confirmation;
    private Actor confirmTarget;
    private SettingsView settingsView = SettingsView.OVERVIEW;
    private SettingsView memberListBack = SettingsView.OVERVIEW;
    private final PhoneSwitch muteSwitch = new PhoneSwitch();
    private final PhoneTextArea nameInput = new PhoneTextArea().visibleLines(1).maxLength(GroupChat.MAX_NAME);
    private Action editingName;
    private int wrapWidth;
    private float wrapScale;

    public GroupChatPage() { this(View.GROUPS, null); }

    static GroupChatPage chat(Group group) { return new GroupChatPage(View.CHAT, group); }

    static GroupChatPage creation(boolean nearby) {
        return new GroupChatPage(nearby ? View.NEARBY : View.CONTACT_CREATE, null);
    }

    private GroupChatPage(View view, Group group) {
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
                    case MEMBERS -> "search_members";
                    case NEARBY -> "nearby_code";
                    default -> "name";
                }))
                .onCommit(ignored -> {
                    if (view == View.CONTACT_CREATE) setScrollOffset(0);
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
        if (session != null && session != Minecraft.getInstance().getConnection()) return;
        session = Minecraft.getInstance().getConnection();
        if (!available()) return;
        if (removed) return;
        queueMaidAvatars(candidates.values());
        switch (view) {
            case GROUPS -> reloadGroups();
            case CREATE, CONTACT_CREATE, ADD_MAIDS, INVITE -> loadCandidates();
            case CHAT -> {
                GroupAvatar.refreshStickers();
                extensions.showSelectedGroupImage();
                messages.clear();
                playback.clearThrough(Long.MAX_VALUE);
                wraps = null;
                historyLoaded = false;
                renderedThrough = acknowledgedThrough = nextReadAttempt = 0;
                more = true;
                loadHistory();
            }
            case MEMBERS -> {
                GroupAvatar.refreshStickers();
                optionsLoaded = false;
                if (supportsOptions()) request(Action.OPTIONS, group.id(), 0, "", List.of(), false);
            }
            case NEARBY -> { }
            case SCHEDULING -> loadScheduling();
        }
    }

    @Override public void onClose() {
        flushPlayback();
        heldMember = null;
        avatarShakeStarted = 0;
        if (extensions != null) {
            extensions.closeGroupExtensions();
            media.clear();
        }
        pending = null;
        deferred = null;
        pendingMaidAvatars.clear();
        avatarGroup = null;
        mentionStart = -1;
        memberMenu = null;
        confirmation = null;
        confirmTarget = null;
        editingName = null;
    }

    @SubscribeEvent
    public static void tick(ClientTickEvent.Post event) {
        GroupInboxClient.tick();
        GroupMediaClient.tick();
        GroupItemPage.tick();
        if (!(PhoneOverlay.getCurrentPage() instanceof GroupChatPage page) || !page.sameSession()) return;
        if (page.view == View.CHAT) page.advancePlayback();
        if (!page.current()) return;
        if (page.removed) {
            PhoneOverlay.popPage();
            return;
        }
        if (page.deferred != null) {
            Response receipt = page.deferred;
            page.deferred = null;
            page.accept(receipt);
        }
        page.prepareMaidAvatar();
        if (page.pending != null && System.nanoTime() - page.deadline >= 0) {
            page.pending = null;
            page.status = tr("timeout");
            dirty();
        }
        long now = System.nanoTime();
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
        if (page.view == View.CHAT && page.historyLoaded && page.more && page.idle()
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
        if (player == Minecraft.getInstance().player
                && PhoneOverlay.getCurrentPage() instanceof GroupChatPage page && page.sameSession()) {
            if (page.current() || response.request() == null) page.accept(response);
            else if (page.pending != null && page.pending.id().equals(response.request())) page.deferred = response;
        }
    }

    public static void receiveOptions(OptionsUpdate update, Player player) {
        if (player != Minecraft.getInstance().player) return;
        var row = GroupInboxClient.row(update.group());
        GroupInboxClient.receive(update, player);
        var current = PhoneOverlay.getCurrentPage();
        if (current instanceof GroupChatPage page && page.sameSession()) page.applyOptions(update);
        if (update.notice() == Notice.NONE || row == null
                || com.huhutalk.client.settings.HuhuTalkClientSettings.isDndEnabled()) return;
        boolean open = PhoneOverlay.isPhoneEntered() && current instanceof GroupChatPage page
                && page.view == View.CHAT && page.group.id().equals(update.group());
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
            pending = null;
            return;
        }
        muted = update.muted();
        latestSequence = Math.max(latestSequence, update.latest());
        optionsLoaded = true;
        if (update.clearedThrough() > clearedThrough) {
            clearedThrough = update.clearedThrough();
            messages.headMap(clearedThrough, true).clear();
            playback.clearThrough(clearedThrough);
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
        return session != null && session == Minecraft.getInstance().getConnection();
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
                group = updated;
                if (!response.messages().isEmpty()) {
                    latestSequence = Math.max(latestSequence, response.messages().getLast().sequence());
                }
                if (view == View.CHAT) mergeMessages(response.messages(), false, false, true);
            }
            dirty();
            return;
        }
        if (pending == null || !pending.id().equals(response.request())) return;
        Request request = pending;
        pending = null;
        if (response.status() != Status.OK) {
            status = tr(response.status().name().toLowerCase(Locale.ROOT));
            if (response.status() == Status.DENIED && ((request.action() == Action.HISTORY && request.cursor() == 0)
                    || request.action() == Action.OPTIONS)) {
                removed = true;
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
            }
            case SEND, SEND_MENTIONS -> {
                retry = null;
                mentions.clear();
                draftStart = 0;
                input.value("");
                group = response.groups().getFirst();
                mergeMessages(response.messages(), true, false, false);
            }
            case SCHEDULING, UPDATE_SCHEDULING -> {
                group = response.groups().getFirst();
                savedScheduling = draftScheduling = response.scheduling();
                if (request.action() == Action.UPDATE_SCHEDULING) status = tr("scheduling_saved");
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
        boolean atEnd = scrollOffset() >= maxScroll();
        int oldHeight = contentHeight();
        long previous = messages.isEmpty() ? 0 : messages.lastKey();
        for (Message message : additions) {
            long sequence = message.sequence();
            if (sequence <= clearedThrough || messages.putIfAbsent(sequence, message) != null) continue;
            boolean newTail = !older && sequence > previous;
            if (newTail) playback.flush();
            if (message.type() == MessageType.TEXT && !message.sender().equals(self())) {
                var parts = ChatPage.messageSegments(displayMessage(message));
                boolean animate = live && historyLoaded && newTail && parts.size() > 1;
                playback.show(sequence, parts, animate ? ChatPage.typingSchedule(parts, System.currentTimeMillis()) : List.of());
            }
            previous = Math.max(previous, sequence);
        }
        latestSequence = Math.max(latestSequence, additions.getLast().sequence());
        wraps = null;
        if (older) setScrollOffset(scrollOffset() + contentHeight() - oldHeight);
        else if (latest || atEnd) setScrollOffset(Integer.MAX_VALUE);
    }

    private void advancePlayback() {
        if (!playback.active()) return;
        boolean atEnd = scrollOffset() >= maxScroll();
        boolean changed = HuhuTalkClientSettings.isMessageAnimationEnabled()
                ? playback.advance(System.currentTimeMillis()) : playback.flush();
        if (changed) refreshPlayback(atEnd);
    }

    private void flushPlayback() {
        if (!playback.active()) return;
        boolean atEnd = scrollOffset() >= maxScroll();
        if (playback.flush()) refreshPlayback(atEnd);
    }

    private void refreshPlayback(boolean atEnd) {
        wraps = null;
        if (atEnd) setScrollOffset(Integer.MAX_VALUE);
        dirty();
    }

    private boolean idle() { return pending == null && current() && available(); }

    private void request(Action action, UUID id, long cursor, String text, List<Actor> members, boolean mutation) {
        if (!idle()) return;
        Request request = new Request(UUID.randomUUID(), action, id, cursor, text, members);
        if (mutation) {
            if (retry != null && action == retry.action() && text.equals(retry.text())
                    && cursor == retry.cursor() && Set.copyOf(members).equals(Set.copyOf(retry.selected()))) request = retry;
            retry = request;
        }
        send(request);
    }

    private void sendMessage() {
        if (!canCommit()) return;
        flushPlayback();
        if (GroupMediaClient.available() && extensions.hasGroupImage()) {
            sendGroupMedia(MessageType.IMAGE, input.value(), extensions.groupImage());
            return;
        }
        var targets = supportsOptions() ? mentions.mentions(group) : List.<GroupChat.Mention>of();
        if (targets.isEmpty()) {
            request(Action.SEND, group.id(), 0, input.value(), List.of(), true);
            return;
        }
        Request request = retry;
        if (request == null || request.action() != Action.SEND_MENTIONS || !request.text().equals(input.value())
                || !request.mentions().equals(targets)) {
            request = new Request(UUID.randomUUID(), Action.SEND_MENTIONS, group.id(), 0,
                    input.value(), List.of(), null, null, targets);
        }
        retry = request;
        send(request);
    }

    private void send(Request request) {
        pending = request;
        status = "";
        deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(8);
        PacketDistributor.sendToServer(request.payload());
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
        return session != null && NetworkRegistry.hasChannel(session, SchedulingRequest.TYPE.id());
    }

    private void loadScheduling() {
        if (supportsScheduling()) request(Action.SCHEDULING, group.id(), 0, "", List.of(), false);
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
    private boolean editing() { return view == View.CREATE || view == View.CONTACT_CREATE || view == View.CHAT || view == View.NEARBY; }
    private int pad() { return PhoneText.px(5); }
    private int rowHeight() { return topBarLineHeight() + 2 * pad(); }
    private int inputHeight() { return editing() ? input.preferredHeight(font()) + pad() : 0; }
    private int rowsTop() { return pad() + inputHeight() + (view == View.CONTACT_CREATE ? 1 : 2) * rowHeight() + pad(); }
    private int rowWidth() { return Math.max(1, width() - 2 * pad()); }

    private List<Member> visibleCandidates() {
        String search = view == View.CONTACT_CREATE ? input.value().strip().toLowerCase(Locale.ROOT) : "";
        return candidates.values().stream()
                .filter(member -> member.name().toLowerCase(Locale.ROOT).contains(search)).toList();
    }

    @Override protected String title() {
        return switch (view) {
            case GROUPS -> tr("title");
            case CREATE, CONTACT_CREATE -> tr("create");
            case NEARBY -> tr("nearby");
            case ADD_MAIDS -> tr("add_maids");
            case INVITE -> tr("invite");
            case CHAT -> group.name();
            case MEMBERS -> tr(switch (settingsView) {
                case OVERVIEW -> "settings";
                case ALL_MEMBERS -> "settings_members";
                case MANAGE -> "manage";
            });
            case SCHEDULING -> tr("scheduling");
        };
    }

    @Override protected int topBarBackground() { return BRAND_TOPBAR_BG; }

    @Override protected int pageBackground() {
        return view == View.MEMBERS ? colors().pageBgList() : super.pageBackground();
    }

    @Override protected double scrollSpeed() {
        return view == View.MEMBERS ? SettingsPage.SCROLL_SPEED : super.scrollSpeed();
    }

    @Override protected void renderTopBar(GuiGraphics g, int x, int y, int w) {
        if (view != View.CHAT) {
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
        if (!dismissOverlay()) super.onBack();
    }

    @Override public boolean onBackPressed() {
        return dismissOverlay();
    }

    private boolean dismissOverlay() {
        if (mentionStart >= 0 || memberMenu != null || confirmation != null || editingName != null) {
            mentionStart = -1;
            memberMenu = null;
            confirmation = null;
            confirmTarget = null;
            editingName = null;
            dirty();
            return true;
        }
        if (view == View.MEMBERS && settingsView != SettingsView.OVERVIEW) {
            showSettings(settingsView == SettingsView.ALL_MEMBERS ? memberListBack : SettingsView.OVERVIEW);
            return true;
        }
        return false;
    }

    @Override protected boolean onTopBarClick(double x, double y, int button, int action) {
        if (view != View.CHAT || x < width() - rowHeight() || button != GLFW.GLFW_MOUSE_BUTTON_LEFT
                || action != GLFW.GLFW_PRESS || !idle()) return false;
        PhoneOverlay.pushPage(new GroupChatPage(View.MEMBERS, group));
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
            case GROUPS -> groups.size() + (more ? 1 : 0);
            case CREATE, CONTACT_CREATE, ADD_MAIDS, INVITE -> visibleCandidates().size() + (more ? 1 : 0);
            case NEARBY -> 0;
            case MEMBERS -> group.members().size();
            case SCHEDULING -> draftScheduling == null ? 0 : 3;
            case CHAT -> messages.size();
        };
    }

    @Override protected int contentHeight() {
        if (view == View.CONTACT_CREATE) return rowsTop() + rowCount() * rowHeight() + rowHeight() + pad();
        if (view == View.MEMBERS) return settingsHeight();
        if (view != View.CHAT) return rowsTop() + rowCount() * rowHeight();
        return chatRowsHeight() + rowHeight() + composerHeight() + pad() + extensionHeight();
    }

    @Override protected void renderContent(GuiGraphics g, int x, int y, int w, int h, float tick) {
        if (!current() || !available()) {
            label(g, tr("unavailable"), x + pad(), y + pad(), rowWidth(), rowHeight());
            return;
        }
        if (view == View.CHAT) {
            renderChat(g, x, y, w, h);
            return;
        }
        if (view == View.MEMBERS) {
            renderSettings(g, x, y, w, h);
            return;
        }
        if (editing()) {
            input.setEnabled((pending == null || view == View.CONTACT_CREATE) && roomExpires == 0);
            input.bounds(pad(), pad(), rowWidth(), input.preferredHeight(font()));
            input.render(g, x, y);
        }
        int controls = view == View.CONTACT_CREATE ? h - rowHeight() - pad() : pad() + inputHeight();
        renderControls(g, x + pad(), y + controls);
        String info = pending != null && view != View.CONTACT_CREATE ? tr("loading") : status;
        if (info.isEmpty() && view == View.GROUPS && groups.isEmpty() && !more) info = tr("empty");
        if (info.isEmpty() && picker() && visibleCandidates().isEmpty() && !more) info = tr("no_candidates");
        if (info.isEmpty() && view == View.NEARBY) info = tr("nearby_help");
        if (info.isEmpty() && view == View.CHAT && historyLoaded && messages.isEmpty()) info = tr("no_messages");
        if (info.isEmpty() && view == View.SCHEDULING && !canEditScheduling()) info = tr("scheduling_read_only");
        int infoY = pad() + inputHeight() + (view == View.CONTACT_CREATE ? 0 : rowHeight());
        if (view == View.NEARBY) {
            float scale = PhoneText.scale(0.85f);
            var lines = font().split(Component.literal(info), Math.max(1, (int) ((rowWidth() - pad()) / scale)));
            for (var line : lines) {
                PhoneText.draw(g, font(), line, x + 2 * pad(), y + infoY, colors().textPrimary(), scale);
                infoY += PhoneText.height(font(), scale) + 2;
            }
            return;
        }
        label(g, info, x + pad(), y + infoY, rowWidth(), rowHeight());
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
                button(g, tr("create"), x, y, half, idle());
                button(g, tr("refresh"), x + half, y, rowWidth() - half, idle());
            }
            case CREATE, ADD_MAIDS, INVITE -> button(g, tr("confirm", selected.size()), x, y, rowWidth(), canCommit());
            case CONTACT_CREATE -> button(g, tr("create_now", selected.size()), x, y, rowWidth(), canCommit());
            case NEARBY -> {
                if (roomExpires != 0) button(g, tr("nearby_finish"), x, y, rowWidth(), canCommit());
                else {
                    button(g, tr("nearby_open"), x, y, half, canCommit());
                    button(g, tr("nearby_join"), x + half, y, rowWidth() - half, canCommit());
                }
            }
            case SCHEDULING -> {
                if (canEditScheduling()) {
                    button(g, tr("refresh"), x, y, half, idle());
                    button(g, tr("scheduling_save"), x + half, y, rowWidth() - half, canSaveScheduling());
                } else {
                    button(g, tr("refresh"), x, y, rowWidth(), idle());
                }
            }
            case CHAT, MEMBERS -> { }
        }
    }

    private void renderRows(GuiGraphics g, int x, int y, int h) {
        int top = scrollY(rowsTop());
        switch (view) {
            case GROUPS -> {
                for (Group listed : groups.values()) {
                    label(g, listed.name(), x, y + top, rowWidth(), rowHeight());
                    top += rowHeight();
                }
            }
            case CREATE, CONTACT_CREATE, ADD_MAIDS, INVITE -> {
                for (Member member : visibleCandidates()) {
                    if (view == View.CONTACT_CREATE) {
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
                if (draftScheduling == null) return;
                String[] rows = {
                        tr("scheduling_opening", tr(draftScheduling.opening() ? "scheduling_on" : "scheduling_off")),
                        tr("scheduling_player_rounds", draftScheduling.playerRounds()),
                        tr("scheduling_autonomous_rounds", draftScheduling.autonomousRounds())
                };
                for (String row : rows) {
                    if (canEditScheduling()) button(g, row, x, y + top, rowWidth(), idle());
                    else label(g, row, x, y + top, rowWidth(), rowHeight());
                    top += rowHeight();
                }
            }
            case CHAT, MEMBERS -> { }
        }
        if ((view == View.GROUPS || picker()) && more) button(g, tr("more"), x, y + top, rowWidth(), idle());
    }

    private void drawContact(GuiGraphics g, Member member, int x, int y) {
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

    private int sendWidth() { return Math.max(40, width() / 4); }
    private int toolsWidth() { return !GroupMediaClient.available() && GroupItemPage.available() ? rowHeight() : 0; }
    private int extensionHeight() { return GroupMediaClient.available() ? extensions.extensionHeight() : 0; }
    private int composerLeft() { return pad() + toolsWidth(); }
    private int composerWidth() { return Math.max(1, rowWidth() - sendWidth() - pad() - toolsWidth()); }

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

    private int composerHeight() { return ChatPage.composerHeight(composerLines()); }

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

    private List<MessageBubble> bubbles() {
        int width = Math.max(40, width());
        float scale = PhoneText.scale(1.0f);
        if (wraps == null || wrapWidth != width || wrapScale != scale) {
            wrapWidth = width;
            wrapScale = scale;
            wraps = new ArrayList<>();
            for (Message message : messages.values()) {
                var parts = playback.visibleParts(message.sequence(), displayMessage(message));
                for (int part = 0; part < parts.size(); part++) {
                    var metrics = ChatPage.measureTextBubble(font(), parts.get(part), width, false);
                    wraps.add(new MessageBubble(message, metrics, part,
                            playback.complete(message.sequence()) && part == parts.size() - 1));
                }
            }
        }
        return wraps;
    }

    static String displayMessage(Message message) {
        if (message.type() == GroupChat.MessageType.ITEM) {
            String label = tr("items.timeline");
            return message.text().isBlank() ? label : label + "\n" + message.text();
        }
        if (message.type().media()) {
            String label = tr("media." + message.type().name().toLowerCase(Locale.ROOT));
            return message.text().isBlank() ? label : label + "\n" + message.text();
        }
        return message.sender().kind() == GroupChat.Kind.MAID ? PhoneText.system(message.text()) : message.text();
    }

    private int authorHeight() { return PhoneText.height(font(), PhoneText.scale(0.78f)) + PhoneText.px(2); }
    private int bubbleRowHeight(MessageBubble bubble) {
        return authorHeight() + Math.max(ChatPage.AVATAR,
                bubble.metrics().bubbleHeight() + GroupChatMedia.height(bubble.message())) + 4;
    }
    private int chatRowsHeight() {
        int height = 0;
        for (var bubble : bubbles()) height += bubbleRowHeight(bubble);
        return height;
    }

    private int firstBubbleY(int h) {
        return scrollY(Math.max(rowHeight(), composerY(h) - chatRowsHeight()));
    }

    private void renderChat(GuiGraphics g, int x, int y, int w, int h) {
        int composer = composerY(h);
        g.fill(x, y, x + w, y + h, ChatPage.CHAT_BACKGROUND);
        int top = firstBubbleY(h);
        if (composer > rowHeight()) {
            g.enableScissor(x, y + rowHeight(), x + w, y + composer);
            try {
                for (var bubble : bubbles()) {
                    int height = bubbleRowHeight(bubble);
                    if (top + height > rowHeight() && top < composer) {
                        drawBubble(g, bubble, x, y + top, w);
                        if (historyLoaded && bubble.last() && top + authorHeight() >= rowHeight()
                                && top + authorHeight() < composer && PhoneOverlay.isPhoneEntered()
                                && PhoneOverlay.getCurrentPage() == this && mentionStart < 0) {
                            renderedThrough = Math.max(renderedThrough, bubble.message().sequence());
                        }
                    }
                    top += height;
                    if (top >= composer) break;
                }
            } finally {
                g.disableScissor();
            }
        }
        String info = mediaSending ? tr("media.sending") : pending != null ? tr("loading") : status;
        if (info.isEmpty() && historyLoaded && messages.isEmpty()) info = tr("no_messages");
        if (info.isEmpty() && more && historyLoaded && scrollOffset() == 0) info = tr("older");
        PhoneText.drawCenteredIn(g, font(), info, x + pad(), y, rowWidth(), rowHeight(),
                0xFF6D5963, PhoneText.scale(0.85f));

        var lines = composerLines();
        draftStart = composerStart(lines);
        String placeholder = group.members().stream().anyMatch(member -> member.actor().kind() == GroupChat.Kind.MAID)
                ? tr("picnic.placeholder") : tr("text_or_resolve");
        int tools = toolsWidth();
        if (tools > 0) {
            PhoneText.drawCenteredIn(g, font(), "+", x + pad(), y + composer, tools, composerHeight(),
                    0xFF503C51, PhoneText.scale(1.1f));
        }
        ChatPage.drawComposer(g, font(), x + composerLeft(), y + composer, composerWidth(), composerHeight(), input.value(),
                placeholder, lines, draftStart, input.focused(), mentions.cursor());
        int sendHeight = Math.min(composerHeight(), authorHeight() + 2 * pad());
        ChatPage.drawSendButton(g, font(), x + w - pad() - sendWidth(), y + composer + (composerHeight() - sendHeight) / 2,
                sendWidth(), sendHeight, canCommit());
        if (GroupMediaClient.available()) extensions.renderGroupExtensions(g, font(), x, y + h, w);
        if (mentionStart >= 0) renderMentionPicker(g, x, y, composer);
    }

    private void drawBubble(GuiGraphics g, MessageBubble row, int x, int y, int w) {
        var message = row.message();
        var bubble = row.metrics();
        boolean own = message.sender().equals(self());
        int left = ChatPage.textBubbleLeft(x, w, bubble.bubbleWidth(), own);
        Member author = messageAuthor(message);
        String name = author == null ? tr("unknown") : memberLabel(author);
        float scale = PhoneText.scale(0.78f);
        int nameWidth = Math.max(1, w / 2);
        name = PhoneText.truncate(font(), name, nameWidth, scale);
        int nameLeft = own ? left + bubble.bubbleWidth() - Math.round(font().width(name) * scale) : left;
        PhoneText.draw(g, font(), name, nameLeft, y, 0xFF6D5963, scale);
        int bodyY = y + authorHeight();
        ChatPage.drawTextBubbleBackground(g, left, bodyY, bubble, ChatPage.textBubbleColor(own));
        ChatPage.drawTextBubbleLines(g, font(), left, bodyY + PhoneText.px(2), bubble, 0xFFFFFFFF);
        media.draw(g, font(), message, x, bodyY + bubble.bubbleHeight(), w, own);
        int avatarX = ChatPage.textAvatarLeft(x, w, own);
        if (author != null) {
            avatarX += avatarShake(new MemberTarget(author, message.sequence(), row.part()));
            GroupAvatar.drawMember(g, author, avatarX, bodyY, ChatPage.AVATAR);
        }
        else g.fill(avatarX, bodyY, avatarX + ChatPage.AVATAR, bodyY + ChatPage.AVATAR, 0xFFB0BEC5);
    }

    private Member messageAuthor(Message message) {
        Member author = group.member(message.sender());
        return author == null ? former.get(message.sender()) : author;
    }

    private boolean clickChat(double x, double y) {
        int composer = composerY(contentViewHeight());
        if (mentionStart >= 0) {
            clickMentionPicker(x, y, composer);
            return true;
        }
        if (GroupMediaClient.available() && y >= contentViewHeight() - extensionHeight()) {
            if (!mediaSending) extensions.clickGroupExtensions(x, y - contentViewHeight());
            dirty();
            return true;
        }
        if (y >= composer && y < contentViewHeight() - pad() - extensionHeight()) {
            if (isSendHit(x, y)) sendMessage();
            else if (toolsWidth() > 0 && x >= pad() && x < composerLeft() && idle()) openItemPicker();
            else if (isComposerHit(x, y)) editMessage(composerCursorAt(x, y));
            return true;
        }
        if (y >= 0 && y < rowHeight() && more) {
            loadHistory();
        } else if (y >= rowHeight() && y < composer && idle()) {
            int top = firstBubbleY(contentViewHeight());
            for (var row : bubbles()) {
                var message = row.message();
                var bubble = row.metrics();
                int left = ChatPage.textBubbleLeft(0, width(), bubble.bubbleWidth(), message.sender().equals(self()));
                int bodyY = top + authorHeight();
                boolean body = y >= bodyY && y < bodyY + bubble.bubbleHeight()
                        && x >= left && x < left + bubble.bubbleWidth();
                if (body && message.type() == MessageType.ITEM && GroupItemPage.available()) {
                    PhoneOverlay.pushPage(GroupItemPage.inspect(group, message.attachment()));
                    break;
                }
                if (message.type().media() && GroupMediaClient.available() && (body || GroupChatMedia.hitImage(
                        message, x, y - bodyY - bubble.bubbleHeight(), width(), message.sender().equals(self())))) {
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
        if (!canSendGroupMedia()) return;
        flushPlayback();
        status = "";
        mediaSending = true;
        GroupMediaClient.send(group.id(), type, caption, bytes).whenComplete((ignored, failure) -> {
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
        if (!groupToolTargets(ChatPage.EXTRA_TOOL_AUDIO_CALL).isEmpty()) {
            tools.add(ChatPage.EXTRA_TOOL_AUDIO_CALL);
            tools.add(ChatPage.EXTRA_TOOL_VIDEO_CALL);
        }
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

            @Override public boolean mouseClicked(double mouseX, double mouseY, int button) {
                if (button == GLFW.GLFW_MOUSE_BUTTON_LEFT) {
                    double x = mouseX - PhoneOverlay.getPhoneX();
                    double y = mouseY - PhoneOverlay.getPhoneY() - PhoneOverlay.getStatusBarHeight() - contentTop();
                    if (isSendHit(x, y)) {
                        confirmEditing();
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
                    mentionStart = mentions.cursor() - 1;
                    mentionOffset = 0;
                    onClose();
                    dirty();
                }
                return handled;
            }
        });
    }

    private List<Member> mentionChoices() {
        return group.members().stream().filter(member -> !member.actor().equals(self())).toList();
    }

    private int mentionRows(int composer) {
        return Math.clamp(composer / rowHeight() - 2, 1, 5);
    }

    private int mentionPickerTop(int composer, int count) {
        return composer - (Math.min(mentionRows(composer), count) + 1) * rowHeight();
    }

    private void renderMentionPicker(GuiGraphics g, int x, int y, int composer) {
        var choices = mentionChoices();
        int rows = Math.min(mentionRows(composer), choices.size());
        mentionOffset = Math.clamp(mentionOffset, 0, choices.size() - rows);
        int top = mentionPickerTop(composer, choices.size());
        int left = x + pad();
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

    private void clickMentionPicker(double x, double y, int composer) {
        var choices = mentionChoices();
        int rows = Math.min(mentionRows(composer), choices.size());
        mentionOffset = Math.clamp(mentionOffset, 0, choices.size() - rows);
        int top = mentionPickerTop(composer, choices.size());
        if (y < top || y >= composer) {
            mentionStart = -1;
        } else {
            int row = ((int) y - top) / rowHeight();
            if (row < rows) {
                insertMention(choices.get(mentionOffset + row), mentionStart, mentionStart + 1);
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

    private record SettingRow(String label, String value, boolean toggle, boolean enabled, Runnable activate) {}
    private record SettingSection(String title, List<SettingRow> rows) {}

    private int settingsInset() { return PhoneText.px(SettingsPage.CARD_PAD); }
    private int settingsWidth() { return Math.max(1, width() - 2 * settingsInset()); }
    private int settingsRowHeight() { return PhoneText.px(SettingsPage.ROW_H); }
    private int settingsTop() { return PhoneText.px(SettingsPage.TOP_PAD); }
    private int settingsGap() { return PhoneText.px(SettingsPage.SECTION_GAP); }
    private int gridColumns() { return 4; }
    private int gridCellHeight() { return Math.max(rowHeight() + pad(), settingsRowHeight()); }
    private int memberGridY() { return settingsTop() + settingsRowHeight(); }
    private int previewCount() { return Math.min(group.members().size(), 2 * gridColumns() - 1); }
    private int memberCardBottom() {
        return memberGridY() + Math.ceilDiv(previewCount() + 1, gridColumns()) * gridCellHeight() + pad();
    }

    private int settingsListY() { return settingsTop() + input.preferredHeight(font()) + pad(); }

    private List<Member> matchingMembers() {
        String search = input.value().strip().toLowerCase(Locale.ROOT);
        return group.members().stream()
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
        return new SettingRow(tr(key), value, false, enabled, activate);
    }

    private List<SettingSection> settingsSections() {
        if (settingsView == SettingsView.MANAGE) {
            var rows = new ArrayList<SettingRow>();
            if (supportsScheduling()) rows.add(settingsLink("scheduling", "", idle(),
                    () -> PhoneOverlay.pushPage(new GroupChatPage(View.SCHEDULING, group))));
            if (canKick()) rows.add(new SettingRow(tr("view_members", group.members().size()), "", false, idle(),
                    this::showAllMembers));
            return List.of(new SettingSection("", rows));
        }
        var info = new ArrayList<SettingRow>();
        info.add(settingsLink("group_name", group.name(), idle() && supportsNames() && canEditScheduling(),
                () -> editName(Action.RENAME, group.name())));
        info.add(settingsLink("my_nickname", ownNickname(), idle() && supportsNames() && group.member(self()) != null,
                () -> editName(Action.SET_NICKNAME, ownNickname())));
        if (supportsScheduling() || canKick()) info.add(settingsLink("manage", "", idle(),
                () -> showSettings(SettingsView.MANAGE)));
        var sections = new ArrayList<SettingSection>();
        sections.add(new SettingSection(tr("group_info"), info));
        if (supportsOptions()) {
            sections.add(new SettingSection(tr("conversation"), List.of(
                    new SettingRow(tr("mute_switch"), "", true, idle() && optionsLoaded,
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
        int bottom = sectionsY();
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
            for (var section : settingsSections()) {
                PhoneText.draw(g, font(), section.title(), x + PhoneText.px(SettingsPage.TITLE_PAD), y + top,
                        colors().textMuted(), PhoneText.scale(SettingsPage.GROUP_SCALE));
                top += sectionTitleHeight(section);
                drawSettingsCard(g, x, y + top, section.rows().size() * settingsRowHeight());
                for (int i = 0; i < section.rows().size(); i++) {
                    if (i > 0) settingsDivider(g, x, y + top);
                    drawSettingRow(g, section.rows().get(i), x, y, top);
                    top += settingsRowHeight();
                }
                top += settingsGap();
            }
            label(g, settingsStatus(), x + settingsInset(), y + top, settingsWidth(), settingsRowHeight());
        }
        if (memberMenu != null || confirmation != null || editingName != null) renderSettingsMenu(g, x, y, h);
    }

    private void drawSettingsCard(GuiGraphics g, int x, int y, int h) {
        if (h > 0) PhoneShapes.fillRoundedRect(g, x + settingsInset(), y, settingsWidth(), h,
                PhoneText.px(SettingsPage.CARD_R), colors().cardBg());
    }

    private void settingsDivider(GuiGraphics g, int x, int y) {
        int inset = settingsInset() + PhoneText.px(SettingsPage.DIVIDER_PAD);
        g.fill(x + inset, y, x + width() - inset, y + 1, colors().divider());
    }

    private void drawSettingRow(GuiGraphics g, SettingRow row, int x, int y, int top) {
        int inset = PhoneText.px(SettingsPage.ROW_PAD);
        int color = row.enabled() ? colors().textPrimary() : colors().textMuted();
        if (row.toggle()) muteSwitch.setValue(muted);
        float scale = PhoneText.scale(1.0f);
        float detailScale = PhoneText.scale(0.8f);
        String value = row.value().isEmpty() ? (row.enabled() ? "›" : "") : row.value() + (row.enabled() ? "  ›" : "");
        int available = Math.max(1, settingsWidth() - 2 * inset);
        value = PhoneText.truncate(font(), value, available / 2, detailScale);
        int valueWidth = PhoneText.width(font(), value, detailScale);
        int controlWidth = row.toggle() ? muteSwitch.preferredWidth(font()) : valueWidth;
        String label = PhoneText.truncate(font(), row.label(), Math.max(1, available - controlWidth - pad()), scale);
        var line = (row.toggle() ? PhoneRow.of(label, muteSwitch) : PhoneRow.of(label))
                .pad(SettingsPage.ROW_PAD).rowHeight(SettingsPage.ROW_H).labelColor(color).labelScale(1.0f);
        line.layout(font(), settingsInset(), top, settingsWidth()).render(g, x, y);
        if (!row.toggle()) PhoneText.drawCenteredIn(g, font(), value,
                x + settingsInset() + settingsWidth() - inset - valueWidth, y + top, valueWidth, settingsRowHeight(),
                colors().textSecondary(), detailScale);
    }

    private int memberLinkX() { return settingsInset() + settingsWidth() * 2 / 5; }

    private void renderMemberCard(GuiGraphics g, int x, int y) {
        int top = scrollY(settingsTop());
        drawSettingsCard(g, x, y + top, memberCardBottom() - settingsTop());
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

    private void renderAllMembers(GuiGraphics g, int x, int y, int w, int h) {
        int listY = settingsListY();
        input.bounds(settingsInset(), settingsTop(), settingsWidth(), input.preferredHeight(font()));
        input.render(g, x, y);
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
        int size = Math.min(height, Math.max(ChatPage.AVATAR, height - 2 * pad()));
        GroupAvatar.drawRoundMember(g, member, x + pad() + avatarShake(settingsTarget(member)),
                y + (height - size) / 2, size);
        int nameWidth = settingsWidth() - 3 * pad() - size;
        label(g, PhoneText.truncate(font(), memberLabel(member), nameWidth, PhoneText.scale(0.85f)),
                x + pad() + size, y, nameWidth + pad(), height);
    }

    private boolean clickSettings(double x, double y, int button) {
        if (y < 0 || y >= contentViewHeight()) return false;
        if (editingName != null) return clickNameEditor(x, y, button);
        if (memberMenu != null || confirmation != null) {
            clickSettingsMenu(y);
            return true;
        }
        if (settingsView == SettingsView.ALL_MEMBERS) return input.mousePressed(x, y, button);
        if (x < settingsInset() || x >= settingsInset() + settingsWidth()) return false;
        int logical = logicalY(y);
        if (settingsView == SettingsView.OVERVIEW) {
            if (logical >= settingsTop() && logical < memberGridY() && x >= memberLinkX()) {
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
            top += settingsGap();
        }
        return false;
    }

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
        heldMember = memberTargetAt(x, y - contentTop());
        avatarShakeStarted = 0;
        return heldMember != null;
    }

    @Override public boolean updatePrimaryHold(double x, double y, boolean reachedThreshold) {
        if (heldMember == null || !heldMember.equals(memberTargetAt(x, y - contentTop()))) return false;
        if (reachedThreshold && avatarShakeStarted == 0) {
            avatarShakeStarted = System.nanoTime();
            dirty();
        }
        return true;
    }

    @Override public void endPrimaryHold(boolean cancelled, boolean longPress) {
        var target = heldMember;
        heldMember = null;
        avatarShakeStarted = 0;
        dirty();
        if (cancelled || target == null) return;
        var member = target.member();
        var actor = member.actor();
        if (!longPress) {
            var subject = actor.kind() == GroupChat.Kind.MAID
                    ? SpaceSubject.maid(actor.id().toString()) : SpaceSubject.player(actor.id());
            PhoneOverlay.pushPage(new ContactInfoPage(subject, member.name()));
        } else if (!actor.equals(self())) {
            if (view == View.CHAT && supportsOptions() && group.member(actor) != null) {
                insertMention(member, mentions.cursor(), mentions.cursor());
            } else if (view == View.MEMBERS) {
                memberMenu = member;
            }
        }
    }

    private MemberTarget memberTargetAt(double x, double y) {
        if (!idle() || removed || x < 0 || x >= width() || y < 0 || y >= contentViewHeight()) return null;
        if (view == View.CHAT && mentionStart < 0 && y >= rowHeight() && y < composerY(contentViewHeight())) {
            int top = firstBubbleY(contentViewHeight());
            for (var bubble : bubbles()) {
                var message = bubble.message();
                int avatarLeft = ChatPage.textAvatarLeft(0, width(), message.sender().equals(self()));
                int body = top + authorHeight();
                if (y >= body && y < body + ChatPage.AVATAR && x >= avatarLeft && x < avatarLeft + ChatPage.AVATAR) {
                    var author = messageAuthor(message);
                    return author == null ? null : new MemberTarget(author, message.sequence(), bubble.part());
                }
                top += bubbleRowHeight(bubble);
                if (top > y) break;
            }
        } else if (view == View.MEMBERS && memberMenu == null && confirmation == null && editingName == null) {
            Member member = settingsMemberAt(x, y);
            if (member != null) return settingsTarget(member);
        }
        return null;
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
        g.fill(x, y, x + width(), y + h, 0x77000000);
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
        PhoneShapes.fillRoundedRect(g, left, y + top, rowWidth(), menuRows() * rowHeight(),
                PhoneText.px(SettingsPage.CARD_R), colors().cardBg());
        String name = confirmation == null ? memberLabel(memberMenu) : switch (confirmation) {
            case CLEAR_HISTORY -> tr("confirm_clear");
            case LEAVE -> tr("confirm_leave");
            case KICK -> tr("confirm_kick", group.member(confirmTarget) == null
                    ? tr("unknown") : group.member(confirmTarget).name());
            default -> throw new IllegalStateException("Invalid confirmation");
        };
        label(g, PhoneText.truncate(font(), name, rowWidth() - 2 * pad(), PhoneText.scale(0.85f)),
                left, y + top, rowWidth(), rowHeight());
        if (confirmation != null) {
            button(g, tr("confirm_action"), left, y + top + rowHeight(), rowWidth(), true);
        } else {
            button(g, tr("private_chat"), left, y + top + rowHeight(), rowWidth(), true);
            if (canKick()) button(g, tr("kick"), left, y + top + 2 * rowHeight(), rowWidth(), true);
        }
        button(g, tr("cancel"), left, y + top + (menuRows() - 1) * rowHeight(), rowWidth(), true);
    }

    private boolean canKick() { return supportsOptions() && canEditScheduling(); }
    private int menuRows() { return confirmation != null || !canKick() ? 3 : 4; }
    private int menuTop(int h) { return Math.max(0, (h - menuRows() * rowHeight()) / 2); }

    private void clickSettingsMenu(double y) {
        int top = menuTop(contentViewHeight());
        int row = y < top ? -1 : ((int) y - top) / rowHeight();
        if (row == 0) return;
        if (confirmation != null && row == 1) {
            Action action = confirmation;
            List<Actor> targets = confirmTarget == null ? List.of() : List.of(confirmTarget);
            request(action, group.id(), action == Action.CLEAR_HISTORY ? latestSequence : 0, "", targets, false);
        } else if (confirmation == null && row == 1) {
            var member = memberMenu;
            PhoneOverlay.pushPage(member.actor().kind() == GroupChat.Kind.PLAYER
                    ? new ChatPage(member.actor().id(), member.name())
                    : new ChatPage(member.actor().id().toString(), member.name()));
        } else if (confirmation == null && row == 2 && canKick()) {
            confirmTarget = memberMenu.actor();
            confirmation = Action.KICK;
            memberMenu = null;
            dirty();
            return;
        }
        confirmation = null;
        confirmTarget = null;
        memberMenu = null;
        dirty();
    }

    @Override public boolean dragAxisHorizontal(double x, double y) {
        return view == View.CHAT && GroupMediaClient.available() && mentionStart < 0
                && extensions.dragAxisHorizontal(x, y);
    }

    @Override public boolean mouseScrolled(double x, double y, double delta) {
        if (memberMenu != null || confirmation != null || editingName != null) return true;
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
        return super.mouseScrolled(x, y, delta);
    }

    private static String memberLabel(Member member) {
        return tr(member.actor().kind() == GroupChat.Kind.MAID ? "maid" : "player", member.name());
    }

    private void label(GuiGraphics g, String text, int x, int y, int w, int h) {
        PhoneText.drawLeftIn(g, font(), text, x, y, w, h, pad(), colors().textPrimary(), PhoneText.scale(0.85f));
    }

    private void button(GuiGraphics g, String text, int x, int y, int w, boolean enabled) {
        PhoneShapes.fillRoundedRect(g, x, y, w - 1, rowHeight() - 1, pad(), colors().cardBg());
        float scale = PhoneText.scale(0.85f);
        String visible = PhoneText.truncate(font(), text, Math.max(1, w - pad()), scale);
        PhoneText.drawCenteredIn(g, font(), visible, x, y, w, rowHeight(),
                enabled ? colors().textPrimary() : colors().textMuted(), scale);
    }

    @Override protected boolean onContentClick(double x, double y, int button, int action) {
        if (button != GLFW.GLFW_MOUSE_BUTTON_LEFT || action != GLFW.GLFW_PRESS || !current() || !available()
                || (pending != null && (view != View.CONTACT_CREATE || pending.action() != Action.CONTACTS))
                || x < pad() || x >= pad() + rowWidth()) return false;
        if (view == View.CHAT) return clickChat(x, y);
        if (view == View.MEMBERS) return clickSettings(x, y, button);
        if (editing() && input.mousePressed(x, y, button)) return true;
        int controls = view == View.CONTACT_CREATE ? contentViewHeight() - rowHeight() - pad() : pad() + inputHeight();
        if (y >= controls && y < controls + rowHeight()) {
            clickControls(x - pad());
            return true;
        }
        if (y < rowsTop() || y >= (view == View.CONTACT_CREATE ? controls : contentViewHeight())) return false;
        int row = (logicalY(y) - rowsTop()) / rowHeight();
        if (view == View.GROUPS) {
            if (row < groups.size()) PhoneOverlay.pushPage(new GroupChatPage(View.CHAT, new ArrayList<>(groups.values()).get(row)));
            else if (more && row == groups.size()) loadGroups();
        } else if (picker()) {
            var visible = visibleCandidates();
            if (row < visible.size()) toggle(visible.get(row).actor());
            else if (more && row == visible.size() && System.nanoTime() - nextCandidates >= 0) loadCandidates();
        } else if (view == View.SCHEDULING && draftScheduling != null && canEditScheduling() && row < 3) {
            var settings = draftScheduling;
            draftScheduling = switch (row) {
                case 0 -> new Scheduling(!settings.opening(), settings.playerRounds(), settings.autonomousRounds());
                case 1 -> new Scheduling(settings.opening(), nextRound(settings.playerRounds()), settings.autonomousRounds());
                case 2 -> new Scheduling(settings.opening(), settings.playerRounds(), nextRound(settings.autonomousRounds()));
                default -> settings;
            };
            status = "";
            dirty();
        }
        return true;
    }

    private void clickControls(double x) {
        switch (view) {
            case GROUPS -> {
                if (x < rowWidth() / 2) PhoneOverlay.pushPage(new GroupChatPage(View.CREATE, null));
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

    private static int nextRound(int current) {
        return (current + 1) % (GroupChat.MAX_ROUNDS + 1);
    }

    private void toggle(Actor actor) {
        int occupied = group == null ? 1 : group.members().size();
        if (!selected.remove(actor) && occupied + selected.size() < GroupChat.MAX_MEMBERS) selected.add(actor);
        dirty();
    }

    private static void dirty() { PhoneScreenTarget.markDirty(); }
}
