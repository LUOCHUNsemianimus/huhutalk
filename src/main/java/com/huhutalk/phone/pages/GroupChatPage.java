package com.huhutalk.phone.pages;

import com.huhutalk.common.chat.ConversationArchive;
import com.huhutalk.common.chat.ConversationArchive.Direction;
import com.huhutalk.network.ConversationTimelinePayloads.GroupWindow;
import com.huhutalk.api.phone.ui.PhoneList;
import com.huhutalk.api.phone.ui.PhonePage;
import com.huhutalk.api.phone.ui.PhoneText;
import com.huhutalk.api.phone.ui.PhoneTextInput;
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
import com.huhutalk.init.HuhuTalkSounds;
import com.huhutalk.network.GroupChatPayloads.*;
import com.huhutalk.network.transport.PacketDistributor;
import com.huhutalk.phone.PhoneOverlay;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.TreeMap;
import java.util.UUID;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.network.chat.Component;
import net.minecraft.util.FormattedCharSequence;
import net.minecraft.world.entity.player.Player;
import org.lwjgl.glfw.GLFW;

public final class GroupChatPage extends PhonePage {
    private enum Mode { INBOX, CHAT, MEMBERS }

    private record Row(String title, String text, Group group, Member member, Message message) {}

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
    }
    private final List<Row> rows = new ArrayList<>();
    private final TreeMap<Long, Message> messages = new TreeMap<>();
    private final GroupChatPlayback playback = new GroupChatPlayback();
    private boolean historyLoaded;
    private final ConversationTimeline timeline = new ConversationTimeline();
    private Direction retryWindow;
    private ConversationArchive.Row anchor;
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
        long sequence = direction == Direction.AROUND ? anchor.sequence() : messages.isEmpty() || direction == Direction.LATEST ? 0
                : direction == Direction.OLDER ? messages.firstKey() : messages.lastKey();
        var id = group.id();
        timeline.request(new ConversationArchive.Scope(ConversationArchive.Kind.GROUP, id.toString()),
                direction, sequence, direction == Direction.AROUND ? anchor.id() : null, result -> {
                    if (PhoneOverlay.getCurrentPage() != this || removed || !group.id().equals(id)) return;
                    if (!(result.data() instanceof GroupWindow data) || !data.group().id().equals(id)) {
                        retryWindow = direction;
                        feedback = direction == Direction.AROUND ? ConversationArchivePage.tr("unavailable")
                                : PhoneText.tr("gui.huhutalk.timeline.retry");
                        return;
                    }
                    retryWindow = null;
                    feedback = "";
                    int oldHeight = list.totalHeight();
                    int oldOffset = list.scrollOffset();
                    group = data.group();
                    if (direction == Direction.LATEST) messages.clear();
                    for (var message : data.window().rows()) {
                        if (message.sequence() > cleared) messages.put(message.sequence(), message);
                    }
                    timeline.update(data.window(), direction);
                    more = timeline.older;
                    historyLoaded = true;
                    rebuildMessages();
                    if (direction == Direction.OLDER) list.setScrollOffset(oldOffset + list.totalHeight() - oldHeight);
                    if (direction == Direction.LATEST) scrollToLatest = true;
                    if (direction == Direction.AROUND) {
                        for (int i = 0; i < rows.size(); i++) {
                            if (rows.get(i).message().sequence() == anchor.sequence()) {
                                list.setScrollOffset(list.itemY(i) + list.scrollOffset() - bar());
                                break;
                            }
                        }
                    }
                });
    }

    private boolean revealSound;
    private final LinkedHashSet<Actor> selected = new LinkedHashSet<>();
    private final PhoneTextInput input = new PhoneTextInput();
    private UUID pending;
    private Action pendingAction;
    private long pendingUntil;
    private long candidateCursor;
    private long marked;
    private long cleared;
    private boolean more;
    private boolean scrollToLatest;
    private boolean removed;
    private String feedback = "";
    private final GroupChatMedia media;
    private final PlayerVoiceRecorder recorder;
    private boolean recording;
    private int mediaClipTop;
    private int mediaClipBottom;
    private DemoSpacePages demoOwner;
    private com.huhutalk.client.space.DemoGroupSource.View demoGroup;
    private int demoRows;

    private GroupChatPage(Mode mode, Group group) {
        this.mode = mode;
        this.group = group;
        this.media = mode == Mode.CHAT ? new GroupChatMedia(this, group.id()) : null;
        this.recorder = mode == Mode.CHAT ? new PlayerVoiceRecorder() : null;
    }

    GroupChatPage(DemoSpacePages owner, com.huhutalk.client.space.DemoGroupSource.View group) {
        mode = Mode.CHAT;
        this.group = null;
        demoOwner = owner;
        demoGroup = group;
        media = new GroupChatMedia(this, group.definition().id(), group::image);
        recorder = null;
        owner.ownGroupMedia(media);
    }

    public boolean belongsTo(DemoSpacePages owner) { return demoOwner == owner; }

    boolean showsDemo(DemoSpacePages owner, com.huhutalk.client.space.DemoGroupSource.View group) {
        return demoOwner == owner && demoGroup == group;
    }

    public static GroupChatPage inbox() {
        return new GroupChatPage(Mode.INBOX, null);
    }

    @Override protected String title() {
        if (demoGroup != null) return demoGroup.definition().title();
        if (mode == Mode.MEMBERS) return label(group == null ? "new" : "details");
        return group == null ? label("title") : group.name();
    }

    static String label(String key) {
        return PhoneText.tr("gui.huhutalk.forge_groups." + key);
    }

    private int bar() { return PhoneText.px(24); }
    private float rowScale() { return PhoneText.scale(0.85f); }

    private List<FormattedCharSequence> lines(Row row) {
        int lineWidth = Math.max(1, (int) ((width() - PhoneText.px(14)) / rowScale()));
        return row.text().isEmpty() ? List.of() : font().split(Component.literal(row.text()), lineWidth);
    }

    private final PhoneList<Row> list = new PhoneList<>() {
        @Override protected List<Row> items() { return rows; }

        @Override protected int itemHeight(int index) {
            if (mode != Mode.CHAT) {
                return index >= 0 && !rows.get(index).text().isEmpty()
                        ? bar() + PhoneText.height(font(), rowScale()) : bar();
            }
            Row row = rows.get(index);
            return Math.max(bar(), PhoneText.px(8) + (1 + lines(row).size())
                    * PhoneText.height(font(), rowScale()) + GroupChatMedia.height(row.message()));
        }

        @Override protected void renderItem(GuiGraphics graphics, int index, Row row,
                                            int x, int y, int width, int height, boolean hovered) {
            int padding = PhoneText.px(6);
            float scale = rowScale();
            if (hovered && mode != Mode.CHAT) graphics.fill(x, y, x + width, y + height, colors().cardBg());
            if (mode == Mode.CHAT && row.message().type() == MessageType.SPACE_POST) {
                graphics.fill(x + padding / 2, y + 1, x + width - padding / 2, y + height - 1, colors().cardBg());
            }
            int textY = y + padding;
            String title = row.member() != null && selected.contains(row.member().actor()) ? "✓ " + row.title() : row.title();
            int textInset = padding;
            if (mode == Mode.INBOX && row.group() != null) {
                int size = PhoneText.px(18);
                GroupAvatar.draw(graphics, row.group(), x + padding, y + (height - size) / 2, size, colors().cardBg());
                textInset += size + padding;
            }
            PhoneText.draw(graphics, font(), PhoneText.truncate(font(), title, width - textInset - padding, scale),
                    x + textInset, textY, colors().textPrimary(), scale);
            if (mode == Mode.INBOX && !row.text().isEmpty()) {
                PhoneText.draw(graphics, font(), PhoneText.truncate(font(), row.text(), width - textInset - padding, scale),
                        x + textInset, textY + PhoneText.height(font(), scale), colors().textSecondary(), scale);
            }
            if (mode == Mode.CHAT) {
                for (var line : lines(row)) {
                    textY += PhoneText.height(font(), scale);
                    PhoneText.draw(graphics, font(), line, x + padding, textY, colors().textSecondary(), scale);
                }
                Message message = row.message();
                if (demoGroup == null && playback.revealNotice(message.sequence())) revealSound = true;
                if (message.type().media()) {
                    var player = Minecraft.getInstance().player;
                    boolean own = demoGroup == null ? player != null && Actor.player(player.getUUID()).equals(message.sender())
                            : message.sender().id().equals(demoGroup.self());
                    media.draw(graphics, font(), message, x, textY + PhoneText.height(font(), scale),
                            width, own, mediaClipTop, mediaClipBottom);
                }
            }
        }

        @Override protected void onItemClick(int index, Row row) {
            if (mode == Mode.INBOX && row.group() != null) {
                PhoneOverlay.pushPage(new GroupChatPage(Mode.CHAT, row.group()));
            } else if (mode == Mode.MEMBERS && row.member() != null) {
                Actor actor = row.member().actor();
                int capacity = Math.max(0, GroupChat.MAX_MEMBERS - (group == null ? 1 : group.members().size()));
                if (!selected.remove(actor) && selected.size() < capacity) selected.add(actor);
            } else if (mode == Mode.CHAT && canShowMedia(row.message())) {
                media.open(row.message());
            } else if (mode == Mode.CHAT && !removed && SpaceForwardBubble.clickable(row.message())) {
                PhoneOverlay.pushPage(new SpacePostPage(row.message().attachment(), null));
            } else if (mode == Mode.CHAT && !removed && row.message().type() == MessageType.ITEM) {
                PhoneOverlay.pushPage(GroupItemPage.inspect(group, row.message().attachment()));
            }
        }
    };

    @Override public void onOpen() {
        if (demoGroup != null) return;
        historyLoaded = false;
        switch (mode) {
            case INBOX -> GroupInboxClient.refresh();
            case CHAT -> {
                if (ConversationTimeline.available()) {
                    if (messages.isEmpty()) loadWindow(anchor == null ? Direction.LATEST : Direction.AROUND);
                    else historyLoaded = true;
                } else request(Action.HISTORY, 0, "", List.of());
            }
            case MEMBERS -> requestCandidates();
        }
    }

    @Override public void onClose() {
        if (demoGroup != null) {
            media.clear();
            return;
        }
        timeline.clear();
        goalControls.reset();
        playback.discardNotices();
        if (playback.flush()) rebuildMessages();
        if (media != null) media.clear();
        if (recorder != null) recorder.cancel();
        recording = false;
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

    private boolean visionPicker;

    void sendMedia(MessageType type, byte[] bytes) {
        if (removed || PhoneOverlay.getCurrentPage() != this) return;
        String caption = type == MessageType.IMAGE ? input.value() : "";
        boolean vision = type == MessageType.IMAGE && visionPicker;
        visionPicker = false;
        if (vision && (!hasImageVisionRow() || !ServerFeatureClient.imageVision())) {
            PhoneOverlay.showBubble(label("media.vision_unavailable"));
            return;
        }
        GroupMediaClient.send(group.id(), type, caption, bytes, vision).whenComplete((result, failure) -> {
            if (PhoneOverlay.getCurrentPage() != this) return;
            if (failure != null) {
                groupMediaFailed();
            } else if (type == MessageType.IMAGE && input.value().equals(caption)) {
                input.value("");
            }
            PhoneOverlay.requestRedraw();
        });
    }

    private void toggleRecording() {
        if (recording) {
            recording = false;
            recorder.finish();
            return;
        }
        recording = recorder.start(new PlayerVoiceRecorder.Listener() {
            @Override public void onAudio(byte[] wav) {
                recording = false;
                sendMedia(MessageType.VOICE, wav);
            }

            @Override public void onFailure(PlayerVoiceRecorder.Failure failure) {
                recording = false;
                groupMediaFailed();
            }
        });
        if (!recording) groupMediaFailed();
    }

    private void request(Action action, long cursor, String text, List<Actor> actors) {
        if (pending != null || removed) return;
        pending = UUID.randomUUID();
        pendingAction = action;
        pendingUntil = System.nanoTime() + 8_000_000_000L;
        feedback = "";
        submittedQuote = action == Action.SEND_QUOTE ? currentQuote() : null;
        PacketDistributor.sendToServer(new Request(pending, action, group == null ? null : group.id(),
                cursor, text, actors, null, null, List.of(),
                submittedQuote == null ? null : submittedQuote.id()).payload());
    }

    private void requestCandidates() {
        request(group == null ? Action.CANDIDATES : Action.INVITE_CANDIDATES, candidateCursor, "", List.of());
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
            if (update.notice() != Notice.NONE && !page.removed && PhoneOverlay.isVisible()) {
                page.playback.authorizeBatch();
                PhoneOverlay.requestRedraw();
            } else if (update.muted()) {
                page.playback.discardNotices();
            }
            if (update.removed()) {
                page.removeMembership();
            } else if (update.clearedThrough() > page.cleared) {
                page.cleared = update.clearedThrough();
                page.messages.headMap(page.cleared, true).clear();
                page.playback.clearThrough(page.cleared);
                if (page.media != null) page.media.clear();
            }
            if (page.mode == Mode.CHAT) page.rebuildMessages();
        }
    }

    private void removeMembership() {
        removed = true;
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
            if (matched) {
                if (mode == Mode.CHAT && pendingAction == Action.HISTORY && response.status() == Status.DENIED) {
                    removeMembership();
                    rebuildMessages();
                } else {
                    feedback = label("status." + response.status().name().toLowerCase(Locale.ROOT));
                }
            }
            return;
        }
        if (mode == Mode.MEMBERS && matched) {
            if (pendingAction == Action.CREATE && !response.groups().isEmpty()) {
                Group created = response.groups().get(0);
                PhoneOverlay.popPage();
                PhoneOverlay.pushPage(new GroupChatPage(Mode.CHAT, created));
            } else if (pendingAction == Action.INVITE) {
                PhoneOverlay.popPage();
            } else {
                for (Member member : response.candidates()) rows.add(new Row(member.name(), "", null, member, null));
                candidateCursor += response.candidates().size();
                more = response.more();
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
        boolean sent = matched && (pendingAction == Action.SEND || pendingAction == Action.SEND_QUOTE);
        if (sent) {
            input.value("");
            if (submittedQuote != null && submittedQuote == currentQuote()) draftQuote = null;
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

    private void rebuildMessages() {
        rows.clear();
        for (Message message : messages.values()) {
            if (playback.waiting(message.sequence()) && message.sequence() != playback.nextSequence()) continue;
            Member author = group.member(message.sender());
            String text = switch (message.type()) {
                case VOICE -> label("media.play");
                case SPACE_POST -> SpaceForwardBubble.label(message);
                case CALL_RECORD -> callDuration(message);
                case ITEM -> PhoneText.tr("gui.huhutalk.group_chat.items.timeline")
                        + (message.text().isBlank() ? "" : "\n" + message.text());
                default -> message.text();
            };
            if (playback.waiting(message.sequence())) text = PhoneText.tr("gui.huhutalk.chat.typing");
            rows.add(new Row(author == null ? label("former_member") : author.name(), text, null, null, message));
        }
        list.invalidateLayout();
        PhoneOverlay.requestRedraw();
    }

    @Override protected void renderContent(GuiGraphics graphics, int x, int y, int width, int height, float partialTick) {
        if (demoGroup != null) {
            renderDemo(graphics, x, y, width, height);
            return;
        }
        timeline.tick();
        if (pending != null && System.nanoTime() - pendingUntil >= 0) {
            pending = null;
            feedback = label("timeout");
        }
        if (mode == Mode.INBOX) {
            rows.clear();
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
        int footer = mode == Mode.INBOX ? 0 : mode == Mode.CHAT ? (hasImageVisionRow() ? 3 : 2) * bar + goalControls.height() : bar;
        int top = mode == Mode.MEMBERS && group != null ? bar * (ConversationArchivePage.available() ? 4 : 3) : bar;
        if (media != null) {
            boolean atEnd = scrollToLatest || list.scrollOffset() >= list.maxScroll();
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
            mediaClipTop = y + top;
            mediaClipBottom = y + height - footer;
        }
        list.setViewport(0, top, width, Math.max(0, height - top - footer));
        if (scrollToLatest) {
            list.setScrollOffset(Integer.MAX_VALUE);
            scrollToLatest = false;
        }
        revealSound = false;
        list.render(graphics, x, y);
        if (revealSound) HuhuTalkSounds.playMsgReceiveUi();
        if (media != null && PhoneOverlay.getCurrentPage() == this) media.tick();
        if (mode == Mode.INBOX) {
            button(graphics, "new", x, y, width);
        } else if (mode == Mode.CHAT) {
            if (!removed) goalControls.render(graphics, font(), x, y + height - footer, width);
            int third = width / 3;
            button(graphics, "details", x, y, third);
            button(graphics, "call", x + third, y, third);
            if (retryWindow != null) {
                PhoneText.drawCenteredIn(graphics, font(), PhoneText.tr("gui.huhutalk.timeline.retry_short"),
                        x + third * 2, y, width - third * 2, bar, colors().textPrimary(), PhoneText.scale(0.8f));
            } else if (currentQuote() != null || ConversationArchivePage.available() && !more) {
                PhoneText.drawCenteredIn(graphics, font(), ConversationArchivePage.tr(currentQuote() == null
                                ? "title" : "clear_quote"), x + third * 2, y, width - third * 2, bar,
                        colors().accent(), rowScale());
            } else if (more) button(graphics, "older", x + third * 2, y, width - third * 2);
            if (!removed) {
                int quarter = width / 4;
                button(graphics, "media.gallery", x, y + height - 2 * bar, quarter);
                button(graphics, "media.stickers", x + quarter, y + height - 2 * bar, quarter);
                button(graphics, recording ? "media.finish" : "media.record", x + quarter * 2,
                        y + height - 2 * bar, quarter);
                button(graphics, "media.items", x + quarter * 3, y + height - 2 * bar, width - quarter * 3);
            }
            if (hasImageVisionRow()) {
                int visionY = y + height - 3 * bar;
                if (ServerFeatureClient.imageVision()) {
                    button(graphics, "media.vision_send", x, visionY, width);
                } else {
                    PhoneText.drawCenteredIn(graphics, font(), label("media.vision_unavailable"),
                            x, visionY, width, bar, colors().textSecondary(), PhoneText.scale(0.85f));
                }
            }
            input.placeholder(label("message"));
            input.maxLength(GroupChat.MAX_TEXT).bounds(0, height - bar, width * 3 / 4, bar);
            input.render(graphics, x, y);
            button(graphics, "send", x + width * 3 / 4, y + height - bar, width - width * 3 / 4);
            if (!messages.isEmpty() && messages.lastKey() > marked) {
                marked = messages.lastKey();
                PacketDistributor.sendToServer(new ReadThrough(group.id(), marked));
            }
        } else {
            if (group == null) {
                input.placeholder(label("name"));
                input.maxLength(GroupChat.MAX_NAME).bounds(0, 0, width, bar);
                input.render(graphics, x, y);
            } else {
                int half = width / 2;
                button(graphics, "scheduling", x, y, half);
                graphics.fill(x + half + 1, y + 1, x + width - 1, y + bar - 1, colors().cardBg());
                PhoneText.drawCenteredIn(graphics, font(), GroupDialoguePaymentPage.tr("sponsor"),
                        x + half, y, width - half, bar, colors().accent(), rowScale());
                button(graphics, "ask_ai", x, y + 2 * bar, width);
                if (ConversationArchivePage.available()) {
                    graphics.fill(x + 1, y + 3 * bar + 1, x + width - 1, y + 4 * bar - 1, colors().cardBg());
                    PhoneText.drawCenteredIn(graphics, font(), ConversationArchivePage.tr("title"),
                            x, y + 3 * bar, width, bar, colors().accent(), rowScale());
                }
                int size = PhoneText.px(20);
                GroupAvatar.draw(graphics, group, x + 2, y + bar + (bar - size) / 2, size, colors().cardBg());
                boolean canEdit = GroupAvatar.canEdit(group);
                boolean canDownload = GroupAvatar.canDownload(group);
                int start = size + 4;
                int actionWidth = canEdit && canDownload ? (width - start) / 2 : width - start;
                if (canEdit) button(graphics, "avatar.edit", x + start, y + bar, actionWidth);
                if (canDownload) {
                    int offset = canEdit ? start + actionWidth : start;
                    button(graphics, "avatar.save", x + offset, y + bar, width - offset);
                }
            }
            button(graphics, group == null ? "create" : "invite", x, y + height - bar, width / 2);
            if (more) button(graphics, "more", x + width / 2, y + height - bar, width - width / 2);
        }
        if (!feedback.isEmpty()) PhoneText.drawCenteredIn(graphics, font(), feedback, x, y + top,
                width, bar, colors().textSecondary(), rowScale());
    }

    private void renderDemo(GuiGraphics graphics, int x, int y, int width, int height) {
        var history = demoGroup.messages();
        boolean appended = demoRows < history.size();
        while (demoRows < history.size()) {
            var message = history.get(demoRows++);
            String name = demoOwner.name(demoOwner.source.subject(message.sender().id()));
            rows.add(new Row(name, message.text(), null, null, message));
        }
        if (appended) list.invalidateLayout();
        mediaClipTop = y;
        mediaClipBottom = y + height;
        if (media.viewing()) {
            media.drawViewer(graphics, font(), x, y, width, height, bar());
            return;
        }
        list.setViewport(0, 0, width, height);
        if (appended) list.setScrollOffset(list.maxScroll());
        list.render(graphics, x, y);
    }

    private void button(GuiGraphics graphics, String key, int x, int y, int width) {
        graphics.fill(x + 1, y + 1, x + width - 1, y + bar() - 1, colors().cardBg());
        PhoneText.drawCenteredIn(graphics, font(), label(key), x, y, width, bar(), colors().accent(), rowScale());
    }

    @Override protected boolean onContentClick(double x, double y, int button, int action) {
        if (button != GLFW.GLFW_MOUSE_BUTTON_LEFT || action != GLFW.GLFW_PRESS) return false;
        if (demoGroup != null) return media.viewing() ? media.closeViewer() : list.mouseClicked(x, y, button, action);
        int footer = contentViewHeight() - bar();
        if (media != null && media.viewing()) return media.closeViewer();
        if (mode == Mode.CHAT && !removed
                && goalControls.click(x, y - (footer - (hasImageVisionRow() ? 2 : 1) * bar() - goalControls.height()), width())) return true;
        if (mode == Mode.MEMBERS && group != null && y >= bar() && y < 2 * bar()) {
            int start = PhoneText.px(20) + 4;
            boolean canEdit = GroupAvatar.canEdit(group);
            boolean canDownload = GroupAvatar.canDownload(group);
            int split = canEdit && canDownload ? start + (width() - start) / 2 : width();
            if (x >= start && canEdit && x < split) GroupAvatar.openPicker(group);
            else if (x >= start && canDownload) GroupAvatar.download(group);
            return true;
        }
        if (mode == Mode.MEMBERS && group != null && ConversationArchivePage.available()
                && y >= 3 * bar() && y < 4 * bar()) {
            openArchive();
            return true;
        }
        if (mode == Mode.MEMBERS && group != null && y >= 2 * bar() && y < 3 * bar()) {
            PhoneOverlay.pushPage(AskAiPage.forGroup(group, ""));
            return true;
        }
        if (mode == Mode.INBOX && y < bar()) {
            PhoneOverlay.pushPage(new GroupChatPage(Mode.MEMBERS, null));
            return true;
        }
        if (mode == Mode.CHAT && !removed && y < bar()) {
            int third = width() / 3;
            if (x < third) {
                var settings = new GroupChatPage(Mode.MEMBERS, group);
                settings.composer = this;
                PhoneOverlay.pushPage(settings);
            }
            else if (x < third * 2) PhoneOverlay.pushPage(new GroupCallPage(group));
            else if (retryWindow != null) loadWindow(retryWindow);
            else if (currentQuote() != null) draftQuote = null;
            else if (!more && ConversationArchivePage.available()) openArchive();
            else if (more && !messages.isEmpty()) {
                playback.discardNotices();
                if (playback.flush()) rebuildMessages();
                if (ConversationTimeline.available()) loadWindow(Direction.OLDER);
                else request(Action.HISTORY, messages.firstKey(), "", List.of());
            }
            return true;
        }
        if (hasImageVisionRow() && y >= footer - 2 * bar() && y < footer - bar()) {
            if (ServerFeatureClient.imageVision()) {
                visionPicker = true;
                PhoneOverlay.pushPage(new GroupAttachmentPickerPage(this, MessageType.IMAGE));
            }
            return true;
        }
        if (mode == Mode.CHAT && !removed && y >= footer - bar() && y < footer) {
            int quarter = width() / 4;
            if (x < quarter * 2) {
                MessageType type = x < quarter ? MessageType.IMAGE : MessageType.STICKER;
                visionPicker = false;
                PhoneOverlay.pushPage(new GroupAttachmentPickerPage(this, type));
            } else if (x < quarter * 3) {
                toggleRecording();
            } else {
                String caption = input.value();
                PhoneOverlay.pushPage(GroupItemPage.send(group, caption, () -> {
                    if (input.value().equals(caption)) input.value("");
                }));
            }
            PhoneOverlay.requestRedraw();
            return true;
        }
        if (mode == Mode.CHAT && !removed && y >= footer && x >= width() * 3 / 4.0) {
            if (!input.value().isBlank() && pending == null) {
                if (playback.flush()) rebuildMessages();
                if (goalControls.typed(input.value())) input.value("");
                else request(currentQuote() == null ? Action.SEND : Action.SEND_QUOTE,
                        0, input.value(), List.of());
            }
            return true;
        }
        if (mode == Mode.MEMBERS && group != null && y < bar()) {
            if (x < width() / 2.0) PhoneOverlay.pushPage(new GroupSchedulingPage(group));
            else GroupDialoguePaymentPage.open(group.id());
            return true;
        }
        if (mode == Mode.MEMBERS && y >= footer) {
            if (x < width() / 2.0) {
                if (!selected.isEmpty()) request(group == null ? Action.CREATE : Action.INVITE,
                        0, input.value(), List.copyOf(selected));
            } else if (more) requestCandidates();
            return true;
        }
        if (!removed && mode != Mode.INBOX && input.mousePressed(x, y, button)) return true;
        return list.mouseClicked(x, y, button, action);
    }

    @Override public boolean mouseScrolled(double x, double y, double delta) {
        if (y < contentTop()) return false;
        boolean handled = list.mouseScrolled(delta);
        if (demoGroup == null && mode == Mode.CHAT && !removed && !media.viewing()
                && historyLoaded && ConversationTimeline.available()) {
            if (delta > 0 && more && list.scrollOffset() == 0) loadWindow(Direction.OLDER);
            if (delta < 0 && timeline.newer && list.scrollOffset() == list.maxScroll()) loadWindow(Direction.NEWER);
        }
        return handled;
    }
}
