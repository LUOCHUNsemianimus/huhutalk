package com.huhutalk.debug;

import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.huhutalk.HuhuTalk;
import com.huhutalk.api.phone.ui.PhoneGrid;
import com.huhutalk.api.phone.ui.PhonePage;
import com.huhutalk.client.chat.GroupMediaClient;
import com.huhutalk.client.voice.PlayerIncomingCallUi;
import com.huhutalk.common.MaidStableIdHelper;
import com.huhutalk.common.chat.GroupChat.Actor;
import com.huhutalk.common.chat.GroupChat.Group;
import com.huhutalk.common.chat.GroupChat.Member;
import com.huhutalk.common.chat.GroupChat.Mention;
import com.huhutalk.common.chat.GroupChat.Message;
import com.huhutalk.common.space.SpaceSubject;
import com.huhutalk.core.social.GroupChatService;
import com.huhutalk.event.ClientModEvents;
import com.huhutalk.network.GroupChatPayloads.Action;
import com.huhutalk.network.GroupChatPayloads.Request;
import com.huhutalk.phone.PhoneOverlay;
import com.huhutalk.phone.PhoneTextCaptureScreen;
import com.huhutalk.phone.pages.ChatPage;
import com.huhutalk.phone.pages.FileTransferPage;
import com.huhutalk.phone.pages.GroupChatPage;
import com.huhutalk.phone.pages.GroupItemPage;
import com.huhutalk.phone.pages.MainPage;
import com.huhutalk.phone.pages.MessageListPage;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Difficulty;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameType;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.RenderFrameEvent;
import net.neoforged.neoforge.client.event.RenderGuiEvent;
import net.neoforged.neoforge.event.entity.EntityJoinLevelEvent;
import org.lwjgl.glfw.GLFW;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

import static com.huhutalk.debug.SocialLifeFactsAcceptanceDriver.expectedWorld;
import static com.huhutalk.debug.SocialLifeFactsAcceptanceDriver.world;

@EventBusSubscriber(modid = HuhuTalk.MOD_ID, value = Dist.CLIENT)
public final class GroupPhoneUiAcceptanceDriver {
    private static final String PROFILE = "group-phone-ui";
    private static final String FIRST_MAID = "酒狐";
    private static final String SECOND_MAID = "禾苗";
    private static final String INCOMING = "野餐篮准备好了。";
    private static final int ITEM_SLOT = 8;
    private static final long STEP_TIMEOUT = Duration.ofSeconds(45).toNanos();
    private static final Gson JSON = new GsonBuilder().setPrettyPrinting().create();
    private static final List<String> CHECKS = List.of("inbox-menu", "create-picker", "group-chat",
            "group-settings", "group-avatar-gestures", "recipient-picker", "group-file-home");
    private static final List<EntityMaid> FIXTURE_MAIDS = new ArrayList<>();
    private static final Map<String, Object> PASSED = new LinkedHashMap<>();

    private enum Step {
        SETUP, OPEN_PHONE, OPEN_TALK, OPEN_MENU, OPEN_NEARBY, BACK_TO_MENU, CREATE_PICKER,
        SELECT_CONTACTS, CREATE_GROUP, CHAT_READY, CHAT_AVATAR, CHAT_PROFILE_BACK,
        TYPE_MENTION, SELECT_MENTION, SEND_MESSAGE, CHAT_CAPTURE, OPEN_SETTINGS, SETTINGS_CAPTURE,
        PREVIEW_HOLD, PREVIEW_RELEASE, PREVIEW_TAP, PREVIEW_PROFILE_BACK,
        OPEN_MEMBERS, SEARCH_MEMBERS, MEMBER_TAP, MEMBER_PROFILE_BACK, COLLAPSE_MEMBERS, BACK_TO_CHAT,
        OPEN_ATTACHMENTS, OPEN_ITEM_TOOL, PICK_ITEM, OPEN_RECIPIENTS, SEARCH_RECIPIENTS, SELECT_RECIPIENT,
        RECIPIENT_CAPTURE, APPLY_RECIPIENT, FILE_HOME_CAPTURE, DONE
    }

    private record Fixture(Actor first, Actor second) {}
    private record Shot(PhonePage page, String file, Map<String, ?> details) {}

    private static Step step = Step.SETUP;
    private static long stepSince = System.nanoTime();
    private static boolean finished;
    private static boolean phoneLayerRendered;
    private static boolean phoneRenderedLastFrame;
    private static Throwable tickFailure;
    private static Shot shot;
    private static int stableShotFrames;
    private static CompletableFuture<Fixture> setup;
    private static CompletableFuture<Message> incoming;
    private static Fixture fixture;
    private static Group group;
    private static Request sent;
    private static long shakeStarted;

    private GroupPhoneUiAcceptanceDriver() {}

    private static boolean enabled() {
        return PROFILE.equals(System.getProperty("huhutalk.acceptanceProfile"))
                && !System.getProperty("huhutalk.acceptanceOutput", "").isBlank()
                && !System.getProperty("huhutalk.voiceBubbleSmokeWorld", "").isBlank();
    }

    @SubscribeEvent(priority = EventPriority.HIGHEST)
    public static void onJoin(EntityJoinLevelEvent event) {
        if (!enabled() || !(event.getLevel() instanceof ServerLevel level)
                || !(event.getEntity() instanceof EntityMaid maid)) return;
        var server = level.getServer();
        if (!server.isDedicatedServer() && world(server).equals(expectedWorld()) && !FIXTURE_MAIDS.contains(maid)) {
            event.setCanceled(true);
        }
    }

    @SubscribeEvent(priority = EventPriority.LOWEST)
    public static void onTick(ClientTickEvent.Post event) {
        if (!enabled() || finished || tickFailure != null) return;
        var mc = Minecraft.getInstance();
        try {
            require(System.nanoTime() - stepSince < STEP_TIMEOUT, "Timed out waiting for " + step);
            var server = mc.getSingleplayerServer();
            if (shot != null || mc.player == null || mc.level == null || server == null
                    || !world(server).equals(expectedWorld())) return;
            if (step != Step.SETUP && mc.screen != null) return;
            if (step != Step.SETUP && step != Step.OPEN_PHONE && !phoneReady()) return;
            tick(mc);
        } catch (IOException | ReflectiveOperationException | RuntimeException failure) {
            tickFailure = failure;
        }
    }

    @SubscribeEvent
    public static void onHudRender(RenderGuiEvent.Post event) {
        if (enabled() && !finished && PhoneOverlay.isFloatingScreen()) {
            phoneLayerRendered = true;
        }
    }

    @SubscribeEvent
    public static void onFrame(RenderFrameEvent.Post event) {
        if (!enabled() || finished) return;
        phoneRenderedLastFrame = phoneLayerRendered;
        phoneLayerRendered = false;
        var mc = Minecraft.getInstance();
        if (tickFailure != null) {
            finish(mc, tickFailure);
            return;
        }
        if (shot == null) return;
        try {
            if (!phoneReady()) {
                stableShotFrames = 0;
                return;
            }
            require(mc.screen == null && PhoneOverlay.isFloatingScreen()
                    && PhoneOverlay.getCurrentPage() == shot.page(), "Phone page changed before screenshot");
            if (++stableShotFrames < 2) return;
            saveShot(mc, shot);
            shot = null;
            stepSince = System.nanoTime();
        } catch (IOException | ReflectiveOperationException | RuntimeException failure) {
            finish(mc, failure);
        }
    }

    private static boolean phoneReady() throws ReflectiveOperationException {
        // Only wait for animations that gate input on the phone itself.
        return phoneRenderedLastFrame && PhoneOverlay.isFloatingScreen()
                && PlayerIncomingCallUi.fullscreen() == null
                && field(PhoneOverlay.class, null, "containerTween", Object.class) == null
                && field(PhoneOverlay.class, null, "transTween", Object.class) == null
                && !field(PhoneOverlay.class, null, "launchActive", Boolean.class);
    }

    private static void tick(Minecraft mc) throws IOException, ReflectiveOperationException {
        var page = PhoneOverlay.getCurrentPage();
        switch (step) {
            case SETUP -> {
                if (mc.screen != null || !GroupChatPage.available()) return;
                var server = mc.getSingleplayerServer();
                if (setup == null) {
                    UUID owner = mc.player.getUUID();
                    setup = CompletableFuture.supplyAsync(() -> prepare(server.getPlayerList().getPlayer(owner)), server);
                }
                if (!setup.isDone()) return;
                fixture = setup.join();
                Files.createDirectories(output());
                mc.options.guiScale().set(2);
                mc.options.fov().set(70);
                mc.options.hideGui = false;
                mc.getWindow().setWindowed(1920, 1200);
                method(Minecraft.class, "resizeDisplay").invoke(mc);
                mc.player.setXRot(0);
                advance(Step.OPEN_PHONE);
            }
            case OPEN_PHONE -> {
                // The isolated world's first phone session should start on the normal desktop.
                if (page != null && !(page instanceof MainPage)) PhoneOverlay.resetForNewWorld();
                if (!PhoneOverlay.isFloatingScreen()) KeyMapping.click(ClientModEvents.TOGGLE_PHONE.getKey());
                advance(Step.OPEN_TALK);
            }
            case OPEN_TALK -> {
                if (!(page instanceof MainPage)) return;
                var icon = MainPage.appIconCenterScreen(MainPage.SLOT_TALK);
                require(icon != null, "HuhuTalk desktop icon is missing");
                clickLocal(icon[0] - PhoneOverlay.getPhoneX(), icon[1] - PhoneOverlay.getPhoneY());
                require(PhoneOverlay.getCurrentPage() instanceof MessageListPage,
                        "HuhuTalk desktop icon did not open the inbox");
                advance(Step.OPEN_MENU);
            }
            case OPEN_MENU -> {
                if (!(page instanceof MessageListPage inbox)) return;
                int bar = layout(inbox, "topBarHeight");
                click(width() - bar / 2, bar / 2);
                require(field(inbox, "createMenu", Boolean.class), "Inbox plus did not open the group menu");
                capture(inbox, "inbox-menu", Map.of("entries", List.of(
                        Component.translatable("gui.huhutalk.group_chat.create").getString(),
                        Component.translatable("gui.huhutalk.group_chat.nearby").getString())));
                advance(Step.OPEN_NEARBY);
            }
            case OPEN_NEARBY -> {
                if (!(page instanceof MessageListPage inbox)) return;
                clickContent(inbox, width() - layout(inbox, "menuWidth") / 2, 3 * layout(inbox, "menuRowHeight") / 2);
                require(PhoneOverlay.getCurrentPage() instanceof GroupChatPage nearby
                        && field(nearby, "view", Enum.class).name().equals("NEARBY"),
                        "Second menu entry did not open nearby group creation");
                advance(Step.BACK_TO_MENU);
            }
            case BACK_TO_MENU -> {
                int y = PhoneOverlay.getStatusBarHeight() + 2;
                PhoneOverlay.handlePhoneLocalMouse(2, y, GLFW.GLFW_MOUSE_BUTTON_RIGHT, GLFW.GLFW_PRESS);
                PhoneOverlay.handlePhoneLocalMouse(2, y, GLFW.GLFW_MOUSE_BUTTON_RIGHT, GLFW.GLFW_RELEASE);
                require(PhoneOverlay.getCurrentPage() instanceof MessageListPage, "Back did not return to the inbox");
                advance(Step.CREATE_PICKER);
            }
            case CREATE_PICKER -> {
                if (!(page instanceof MessageListPage inbox)) return;
                int bar = layout(inbox, "topBarHeight");
                click(width() - bar / 2, bar / 2);
                require(field(inbox, "createMenu", Boolean.class), "Inbox plus did not reopen the group menu");
                clickContent(inbox, width() - layout(inbox, "menuWidth") / 2, layout(inbox, "menuRowHeight") / 2);
                require(PhoneOverlay.getCurrentPage() instanceof GroupChatPage picker
                        && field(picker, "view", Enum.class).name().equals("CONTACT_CREATE"),
                        "Create menu entry did not open the group contact picker");
                advance(Step.SELECT_CONTACTS);
            }
            case SELECT_CONTACTS -> {
                if (!(page instanceof GroupChatPage picker)) return;
                var candidates = members(picker, "visibleCandidates");
                int first = indexOf(candidates, fixture.first());
                int second = indexOf(candidates, fixture.second());
                if (first < 0 || second < 0) return;
                clickRow(picker, "rowsTop", first);
                clickRow(picker, "rowsTop", second);
                require(field(picker, "selected", Set.class).equals(Set.of(fixture.first(), fixture.second())),
                        "Contact picker did not keep both selections");
                capture(picker, "create-picker", Map.of("selected", List.of(FIRST_MAID, SECOND_MAID)));
                advance(Step.CREATE_GROUP);
            }
            case CREATE_GROUP -> {
                if (!(page instanceof GroupChatPage picker) || field(picker, "pending", Request.class) != null) return;
                clickContent(picker, width() / 2,
                        layout(picker, "contentViewHeight") - layout(picker, "pad") - layout(picker, "rowHeight") / 2);
                var request = field(picker, "pending", Request.class);
                require(request != null && request.action() == Action.CREATE_FROM_CONTACTS,
                        "Create button did not submit the selected contacts");
                advance(Step.CHAT_READY);
            }
            case CHAT_READY -> {
                if (!(page instanceof GroupChatPage chat) || !field(chat, "historyLoaded", Boolean.class)
                        || !field(chat, "optionsLoaded", Boolean.class)) return;
                group = field(chat, "group", Group.class);
                require(group.members().size() == 3 && group.member(fixture.first()) != null
                        && group.member(fixture.second()) != null
                        && group.member(Actor.player(mc.player.getUUID())) != null,
                        "The created group does not contain the player and both selected maids");
                var server = mc.getSingleplayerServer();
                UUID id = group.id();
                incoming = CompletableFuture.supplyAsync(() -> {
                    try {
                        return GroupChatService.sendAsMaid(server, FIXTURE_MAIDS.getFirst(), id, UUID.randomUUID(), INCOMING);
                    } catch (IOException failure) {
                        throw new UncheckedIOException(failure);
                    }
                }, server);
                advance(Step.CHAT_AVATAR);
            }
            case CHAT_AVATAR -> {
                if (!(page instanceof GroupChatPage chat) || !incoming.isDone() || !hasMessage(chat, incoming.join())
                        || field(chat, "pending", Request.class) != null) return;
                int avatarSize = field(ChatPage.class, null, "AVATAR", Integer.class);
                int left = (int) method(ChatPage.class, "textAvatarLeft", int.class, int.class, boolean.class)
                        .invoke(null, 0, width(), false);
                int y = (int) method(GroupChatPage.class, "firstBubbleY", int.class)
                        .invoke(chat, layout(chat, "contentViewHeight")) + layout(chat, "authorHeight") + avatarSize / 2;
                pressAtContent(chat, left + avatarSize - 1, y);
                var move = method(PhoneOverlay.class, "moveCursor", float.class, float.class);
                move.invoke(null, 2f, 0f);
                move.invoke(null, -2f, 0f);
                releasePrimary();
                require(PhoneOverlay.getCurrentPage() == chat, "Leaving the avatar hitbox opened a profile");
                pressAtContent(chat, left + avatarSize / 2, y);
                move.invoke(null, 5f, 0f);
                releasePrimary();
                require(PhoneOverlay.getCurrentPage() == chat, "Dragging an avatar opened a profile");
                pressAtContent(chat, left + avatarSize / 2, y);
                releasePrimary();
                requireProfile(SpaceSubject.maid(fixture.first().id().toString()));
                advance(Step.CHAT_PROFILE_BACK);
            }
            case CHAT_PROFILE_BACK -> {
                back();
                advance(Step.TYPE_MENTION);
            }
            case TYPE_MENTION -> {
                if (!(page instanceof GroupChatPage chat) || !incoming.isDone() || !hasMessage(chat, incoming.join())) return;
                clickComposer(chat, layout(chat, "composerLeft") + layout(chat, "composerWidth") / 2);
                require(mc.screen instanceof PhoneTextCaptureScreen, "Group composer did not open the keyboard");
                require(mc.screen.charTyped('@', 0) && mc.screen == null
                        && field(chat, "mentionStart", Integer.class) == 0, "Typing @ did not open the mention picker");
                capture(chat, "group-mention", Map.of("choices", List.of(FIRST_MAID, SECOND_MAID)));
                advance(Step.SELECT_MENTION);
            }
            case SELECT_MENTION -> {
                if (!(page instanceof GroupChatPage chat)) return;
                var choices = members(chat, "mentionChoices");
                int row = indexOf(choices, fixture.first());
                require(row >= 0, "Mention picker is missing " + FIRST_MAID);
                int top = (int) method(chat.getClass(), "mentionPickerTop", int.class, int.class)
                        .invoke(chat, composerY(chat), choices.size());
                clickContent(chat, width() / 2, top + layout(chat, "rowHeight") * row + layout(chat, "rowHeight") / 2);
                require(field(chat, "mentionStart", Integer.class) == -1, "Mention picker did not close on selection");
                advance(Step.SEND_MESSAGE);
            }
            case SEND_MESSAGE -> {
                if (!(page instanceof GroupChatPage chat)) return;
                clickComposer(chat, layout(chat, "composerLeft") + layout(chat, "composerWidth") / 2);
                require(mc.screen instanceof PhoneTextCaptureScreen, "Mention draft did not reopen for editing");
                mc.screen.keyPressed(GLFW.GLFW_KEY_END, 0, 0);
                require(mc.screen.charTyped('!', 0), "Could not edit the mention draft");
                confirmKeyboard(mc);
                sent = field(chat, "pending", Request.class);
                require(sent != null && sent.action() == Action.SEND_MENTIONS
                        && sent.mentions().equals(List.of(new Mention(fixture.first(), 0))) && sent.text().endsWith("!"),
                        "Enter did not submit the edited structured mention for " + FIRST_MAID);
                advance(Step.CHAT_CAPTURE);
            }
            case CHAT_CAPTURE -> {
                if (!(page instanceof GroupChatPage chat) || field(chat, "pending", Request.class) != null) return;
                Map<?, ?> messages = field(chat, "messages", Map.class);
                var self = Actor.player(mc.player.getUUID());
                var outgoing = messages.values().stream().filter(Message.class::isInstance).map(Message.class::cast)
                        .filter(message -> message.sender().equals(self) && message.text().equals(sent.text())).findFirst();
                if (outgoing.isEmpty() || field(chat, "renderedThrough", Long.class) < outgoing.get().sequence()) return;
                require(hasMessage(chat, incoming.join()) && field(chat, "historyLoaded", Boolean.class),
                        "Chat history is missing the fixed incoming message");
                capture(chat, "group-chat", Map.of("group", group.name(), "incoming", incoming.join(),
                        "outgoing", outgoing.get(), "mentionTarget", FIRST_MAID));
                advance(Step.OPEN_SETTINGS);
            }
            case OPEN_SETTINGS -> {
                if (!(page instanceof GroupChatPage chat)) return;
                click(width() - layout(chat, "rowHeight") / 2, layout(chat, "topBarHeight") / 2);
                require(PhoneOverlay.getCurrentPage() instanceof GroupChatPage settings && settings != chat,
                        "Group settings button did not open the member page");
                advance(Step.SETTINGS_CAPTURE);
            }
            case SETTINGS_CAPTURE -> {
                if (!(page instanceof GroupChatPage settings) || !field(settings, "optionsLoaded", Boolean.class)) return;
                var members = field(settings, "group", Group.class).members();
                require(members.size() == 3 && indexOf(members, fixture.first()) >= 0 && indexOf(members, fixture.second()) >= 0,
                        "Settings did not receive the created group's members");
                require(mode(settings, "OVERVIEW") && layout(settings, "previewCount") == 3,
                        "Settings did not open with the compact member preview");
                capture(settings, "group-settings", Map.of("preview", members));
                advance(Step.PREVIEW_HOLD);
            }
            case PREVIEW_HOLD -> {
                if (!(page instanceof GroupChatPage settings)) return;
                pressPreview(settings, fixture.first());
                require(field(settings, "avatarShakeStarted", Long.class) == 0L
                        && field(settings, "memberMenu", Member.class) == null, "Long-press feedback fired on press");
                shakeStarted = 0;
                advance(Step.PREVIEW_RELEASE);
            }
            case PREVIEW_RELEASE -> {
                if (!(page instanceof GroupChatPage settings)) return;
                long started = field(settings, "avatarShakeStarted", Long.class);
                require(field(settings, "memberMenu", Member.class) == null, "Member menu opened before release");
                if (started == 0) return;
                if (shakeStarted == 0) shakeStarted = started;
                require(shakeStarted == started, "Avatar feedback restarted during the same hold");
                if (System.nanoTime() - started < Duration.ofMillis(250).toNanos()) return;
                releasePrimary();
                require(group.member(fixture.first()).equals(field(settings, "memberMenu", Member.class)),
                        "Member menu did not open for the held avatar after release");
                back();
                advance(Step.PREVIEW_TAP);
            }
            case PREVIEW_TAP -> {
                if (!(page instanceof GroupChatPage settings)) return;
                pressPreview(settings, Actor.player(mc.player.getUUID()));
                releasePrimary();
                requireProfile(SpaceSubject.player(mc.player.getUUID()));
                advance(Step.PREVIEW_PROFILE_BACK);
            }
            case PREVIEW_PROFILE_BACK -> {
                back();
                advance(Step.OPEN_MEMBERS);
            }
            case OPEN_MEMBERS -> {
                if (!(page instanceof GroupChatPage settings) || !field(settings, "optionsLoaded", Boolean.class)) return;
                int x = (layout(settings, "memberLinkX") + width() - layout(settings, "settingsInset")) / 2;
                clickContent(settings, x, layout(settings, "settingsTop") + layout(settings, "settingsRowHeight") / 2);
                require(mode(settings, "ALL_MEMBERS") && members(settings, "matchingMembers").size() == 3,
                        "View members did not reveal the full member list");
                advance(Step.SEARCH_MEMBERS);
            }
            case SEARCH_MEMBERS -> {
                if (!(page instanceof GroupChatPage settings)) return;
                int top = layout(settings, "settingsTop");
                clickContent(settings, width() / 2, (top + layout(settings, "settingsListY")) / 2);
                searchFor(mc, FIRST_MAID);
                var matches = members(settings, "matchingMembers");
                require(matches.size() == 1 && indexOf(matches, fixture.first()) == 0,
                        "The full group member list did not filter by search");
                capture(settings, "group-members-search", Map.of("query", FIRST_MAID, "results", matches));
                advance(Step.MEMBER_TAP);
            }
            case MEMBER_TAP -> {
                if (!(page instanceof GroupChatPage settings)) return;
                pressAtContent(settings, width() / 2, layout(settings, "settingsListY")
                        + layout(settings, "settingsRowHeight") / 2);
                releasePrimary();
                requireProfile(SpaceSubject.maid(fixture.first().id().toString()));
                advance(Step.MEMBER_PROFILE_BACK);
            }
            case MEMBER_PROFILE_BACK -> {
                back();
                markPassed("group-avatar-gestures", List.of());
                advance(Step.COLLAPSE_MEMBERS);
            }
            case COLLAPSE_MEMBERS -> {
                if (!(page instanceof GroupChatPage settings)) return;
                back();
                require(PhoneOverlay.getCurrentPage() == page && mode(settings, "OVERVIEW"),
                        "Back did not return to the compact group settings");
                markPassed("group-settings", List.of("group-settings", "group-members-search"));
                advance(Step.BACK_TO_CHAT);
            }
            case BACK_TO_CHAT -> {
                back();
                require(PhoneOverlay.getCurrentPage() instanceof GroupChatPage && PhoneOverlay.getCurrentPage() != page,
                        "Back click did not return from group settings");
                advance(Step.OPEN_ATTACHMENTS);
            }
            case OPEN_ATTACHMENTS -> {
                if (!(page instanceof GroupChatPage chat) || !field(chat, "historyLoaded", Boolean.class)) return;
                if (GroupMediaClient.available()) {
                    var extensions = field(chat, "extensions", ChatPage.class);
                    int columns = field(ChatPage.class, null, "BOTTOM_ICONS", String[].class).length;
                    int slotWidth = width() / columns;
                    clickContent(chat, slotWidth * (columns - 1) + slotWidth / 2,
                            layout(chat, "contentViewHeight") - layout(extensions, "singleLineH") / 2);
                    require(field(extensions, "bottomPanelOpen", Boolean.class), "Chat plus did not open attachment tools");
                    advance(Step.OPEN_ITEM_TOOL);
                } else {
                    clickComposer(chat, layout(chat, "pad") + layout(chat, "toolsWidth") / 2);
                    require(PhoneOverlay.getCurrentPage() instanceof GroupItemPage,
                            "Group composer did not open the item picker");
                    advance(Step.PICK_ITEM);
                }
            }
            case OPEN_ITEM_TOOL -> {
                if (!(page instanceof GroupChatPage chat)) return;
                var extensions = field(chat, "extensions", ChatPage.class);
                int toolId = field(ChatPage.class, null, "EXTRA_TOOL_FILE_TRANSFER", Integer.class);
                int[] tools = (int[]) method(ChatPage.class, "visibleExtraTools").invoke(extensions);
                int index = 0;
                while (index < tools.length && tools[index] != toolId) index++;
                require(index < tools.length, "Attachment panel did not show the item tool");
                var grid = method(ChatPage.class, "extraToolLayout").invoke(extensions);
                int size = layout(grid, "tileS");
                int panelTop = (int) method(ChatPage.class, "panelTop", int.class).invoke(extensions, 0);
                int x = (int) method(grid.getClass(), "gridX", int.class).invoke(grid, index);
                int y = (int) method(grid.getClass(), "gridY", int.class, int.class).invoke(grid, index, panelTop);
                clickContent(chat, x + size / 2,
                        layout(chat, "contentViewHeight") - layout(extensions, "phoneH") + y + size / 2);
                require(PhoneOverlay.getCurrentPage() instanceof GroupItemPage,
                        "Attachment tool did not open the item picker");
                advance(Step.PICK_ITEM);
            }
            case PICK_ITEM -> {
                if (!(page instanceof GroupItemPage items)) return;
                var grid = field(FileTransferPage.class, items, "backpackGrid", PhoneGrid.class);
                int cell = layout(items, "cell");
                int y = grid.cellY(ITEM_SLOT) + cell / 2;
                int top = layout(items, "backpackGridTop");
                int bottom = layout(items, "queueBarTop");
                if (y < top || y >= bottom) {
                    int offset = grid.scrollOffset();
                    scroll(items, top, bottom, y < top ? 1 : -1);
                    require(grid.scrollOffset() != offset, "Could not scroll the shared inventory grid to the fixture slot");
                    return;
                }
                clickContent(items, grid.cellX(ITEM_SLOT) + cell / 2, y);
                var queue = field(items, "composer", ChatPage.class);
                require(queue.transferCount() == 1 && queue.transferSlot(0) == ITEM_SLOT,
                        "Clicking the backpack grid did not place the item in the send queue");
                advance(Step.OPEN_RECIPIENTS);
            }
            case OPEN_RECIPIENTS -> {
                if (!(page instanceof GroupItemPage items)) return;
                require(field(items, "targets", Set.class).isEmpty(), "Group files did not default to all members");
                clickRecipientHeader(items);
                require(field(items, "selectingTargets", Boolean.class), "Attachment audience control did not open");
                advance(Step.SEARCH_RECIPIENTS);
            }
            case SEARCH_RECIPIENTS -> {
                if (!(page instanceof GroupItemPage items)) return;
                int top = layout(items, "pad") + layout(items, "rowHeight");
                clickContent(items, width() / 2, (top + layout(items, "header") - layout(items, "pad")) / 2);
                searchFor(mc, SECOND_MAID);
                var matches = members(items, "matchingMembers");
                require(matches.size() == 1 && indexOf(matches, fixture.second()) == 0,
                        "File recipient search did not filter by member name");
                advance(Step.SELECT_RECIPIENT);
            }
            case SELECT_RECIPIENT -> {
                if (!(page instanceof GroupItemPage items)) return;
                int row = indexOf(members(items, "matchingMembers"), fixture.second());
                require(row >= 0, "Attachment picker is missing " + SECOND_MAID);
                if (!clickItemRow(items, row + 1)) return;
                require(field(items, "targets", Set.class).equals(Set.of(fixture.second())),
                        "Attachment recipient selection did not keep " + SECOND_MAID);
                advance(Step.RECIPIENT_CAPTURE);
            }
            case RECIPIENT_CAPTURE -> {
                if (!(page instanceof GroupItemPage items)) return;
                capture(items, "recipient-picker", Map.of("recipient", SECOND_MAID, "inventorySlot", ITEM_SLOT));
                advance(Step.APPLY_RECIPIENT);
            }
            case APPLY_RECIPIENT -> {
                if (!(page instanceof GroupItemPage items)) return;
                clickRecipientHeader(items);
                require(!field(items, "selectingTargets", Boolean.class)
                        && field(items, "targets", Set.class).equals(Set.of(fixture.second())),
                        "Confirming the attachment audience did not retain the chosen recipient");
                var queue = field(items, "composer", ChatPage.class);
                require(queue.transferCount() == 1 && queue.transferSlot(0) == ITEM_SLOT,
                        "Recipient selection changed the queued inventory slot");
                markPassed("recipient-picker", List.of("recipient-picker"));
                advance(Step.FILE_HOME_CAPTURE);
            }
            case FILE_HOME_CAPTURE -> {
                if (!(page instanceof GroupItemPage items)) return;
                capture(items, "group-file-home", Map.of("recipient", SECOND_MAID, "inventorySlot", ITEM_SLOT));
                advance(Step.DONE);
            }
            case DONE -> finish(mc, null);
        }
    }

    private static Fixture prepare(ServerPlayer owner) {
        require(owner != null, "Local player did not join the integrated server");
        var server = owner.getServer();
        require(!server.isDedicatedServer() && world(server).equals(expectedWorld()), "Unexpected fixture world");
        var level = owner.serverLevel();
        server.setDifficulty(Difficulty.PEACEFUL, true);
        owner.setGameMode(GameType.SURVIVAL);
        level.setDayTime(6000);
        owner.getInventory().setItem(ITEM_SLOT, new ItemStack(Items.BREAD, 3));
        try {
            // Disable both automatic openings and model replies to player messages in the isolated world.
            Files.writeString(world(server).resolve("huhutalk_group_scheduling.json"),
                    JSON.toJson(Map.of("autonomousEnabled", false, "playerRounds", 0, "autonomousRounds", 0,
                            "autonomousGroups", List.of(), "disabledGroups", List.of(), "disabledMaids", List.of())));
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
        return new Fixture(spawn(owner, FIRST_MAID, -1.5), spawn(owner, SECOND_MAID, 1.5));
    }

    private static Actor spawn(ServerPlayer owner, String name, double offset) {
        var maid = new EntityMaid(owner.serverLevel());
        maid.setTame(true, true);
        maid.setOwnerUUID(owner.getUUID());
        maid.setPersistenceRequired();
        maid.setNoAi(true);
        maid.setCustomName(Component.literal(name));
        maid.setPos(owner.getX() + offset, owner.getY(), owner.getZ() + 2.5);
        String id = MaidStableIdHelper.getOrCreateStableId(maid);
        FIXTURE_MAIDS.add(maid);
        require(owner.serverLevel().addFreshEntity(maid), "Could not spawn " + name);
        return Actor.maid(UUID.fromString(id));
    }

    private static void clickRecipientHeader(GroupItemPage items) throws ReflectiveOperationException {
        clickContent(items, width() / 2, layout(items, "pad") + layout(items, "rowHeight") / 2);
    }

    private static void clickRow(PhonePage page, String top, int row) throws ReflectiveOperationException {
        int height = layout(page, "rowHeight");
        int y = layout(page, top) + row * height - layout(page, "scrollOffset") + height / 2;
        clickContent(page, width() / 2, y);
    }

    private static boolean clickItemRow(GroupItemPage page, int row) throws ReflectiveOperationException {
        int top = layout(page, "header");
        int bottom = layout(page, "contentViewHeight") - layout(page, "footer");
        int offset = layout(page, "scrollOffset");
        int rowHeight = layout(page, "rowHeight");
        int y = top + row * rowHeight - offset + rowHeight / 2;
        require(top < bottom, "Item picker list has no visible rows");
        if (y >= top && y < bottom) {
            clickContent(page, width() / 2, y);
            return true;
        }
        scroll(page, top, bottom, y < top ? 1 : -1);
        require(layout(page, "scrollOffset") != offset, "Could not scroll the item picker to row " + row);
        return false;
    }

    private static void scroll(PhonePage page, int top, int bottom, int direction) throws ReflectiveOperationException {
        int y = PhoneOverlay.getPhoneY() + PhoneOverlay.getStatusBarHeight() + layout(page, "contentTop");
        PhoneOverlay.handleMouseScroll(PhoneOverlay.getPhoneX() + width() / 2.0, y + (top + bottom) / 2.0, direction);
        phoneRenderedLastFrame = false;
    }

    private static void back() {
        int y = PhoneOverlay.getStatusBarHeight() + 2;
        require(PhoneOverlay.handlePhoneLocalMouse(2, y, GLFW.GLFW_MOUSE_BUTTON_RIGHT, GLFW.GLFW_PRESS),
                "Phone did not handle the back click");
        PhoneOverlay.handlePhoneLocalMouse(2, y, GLFW.GLFW_MOUSE_BUTTON_RIGHT, GLFW.GLFW_RELEASE);
    }

    private static boolean mode(GroupChatPage settings, String expected) throws ReflectiveOperationException {
        return expected.equals(field(settings, "settingsView", Enum.class).name());
    }

    private static void searchFor(Minecraft mc, String query) {
        require(mc.screen instanceof PhoneTextCaptureScreen, "Search did not open the keyboard");
        for (char character : query.toCharArray()) require(mc.screen.charTyped(character, 0), "Search did not accept input");
        confirmKeyboard(mc);
    }

    private static void confirmKeyboard(Minecraft mc) {
        require(mc.screen.keyPressed(GLFW.GLFW_KEY_ENTER, 0, 0) && mc.screen == null,
                "Enter did not confirm and close the keyboard");
    }

    private static void clickComposer(GroupChatPage chat, int x) throws ReflectiveOperationException {
        clickContent(chat, x, composerY(chat) + layout(chat, "composerHeight") / 2);
    }

    private static int composerY(GroupChatPage chat) throws ReflectiveOperationException {
        return (int) method(chat.getClass(), "composerY", int.class).invoke(chat, layout(chat, "contentViewHeight"));
    }

    private static void clickContent(PhonePage page, int x, int y) throws ReflectiveOperationException {
        require(y >= 0 && y < layout(page, "contentViewHeight"), "Click is outside the content viewport");
        click(x, layout(page, "contentTop") + y);
    }

    private static int width() {
        return PhoneOverlay.getPhoneWidth();
    }

    private static void click(int x, int y) {
        clickLocal(x, PhoneOverlay.getStatusBarHeight() + y);
    }

    private static void clickLocal(int x, int y) {
        require(PhoneOverlay.handlePhoneLocalMouse(x, y, GLFW.GLFW_MOUSE_BUTTON_LEFT, GLFW.GLFW_PRESS),
                "Phone did not handle the click at " + x + ", " + y);
        PhoneOverlay.handlePhoneLocalMouse(x, y, GLFW.GLFW_MOUSE_BUTTON_LEFT, GLFW.GLFW_RELEASE);
    }

    private static void pressAtContent(PhonePage page, int x, int y) throws ReflectiveOperationException {
        int localY = PhoneOverlay.getStatusBarHeight() + layout(page, "contentTop") + y;
        int totalHeight = field(PhoneOverlay.class, null, "phoneTotalHeight", Integer.class);
        var cursorX = PhoneOverlay.class.getDeclaredField("cursorNX");
        var cursorY = PhoneOverlay.class.getDeclaredField("cursorNY");
        cursorX.setAccessible(true);
        cursorY.setAccessible(true);
        cursorX.setFloat(null, (float) x / width());
        cursorY.setFloat(null, (float) localY / totalHeight);
        PhoneOverlay.onPhoneSideButton(true, GLFW.GLFW_PRESS);
    }

    private static void pressPreview(GroupChatPage settings, Actor actor) throws ReflectiveOperationException {
        int index = indexOf(field(settings, "group", Group.class).members(), actor);
        require(index >= 0 && index < layout(settings, "previewCount"), "Member is missing from the preview");
        int columns = layout(settings, "gridColumns");
        int cell = layout(settings, "settingsWidth") / columns;
        int height = layout(settings, "gridCellHeight");
        pressAtContent(settings, layout(settings, "settingsInset") + index % columns * cell + cell / 2,
                layout(settings, "memberGridY") + index / columns * height + height / 3);
    }

    private static void releasePrimary() {
        PhoneOverlay.onPhoneSideButton(true, GLFW.GLFW_RELEASE);
    }

    private static void requireProfile(SpaceSubject expected) throws ReflectiveOperationException {
        var profile = PhoneOverlay.getCurrentPage();
        require(profile != null && profile.getClass().getSimpleName().equals("ContactInfoPage")
                && expected.equals(field(profile, "contact", SpaceSubject.class)), "Wrong member profile for " + expected);
    }

    private static List<Member> members(PhonePage page, String name) throws ReflectiveOperationException {
        var values = List.class.cast(method(page.getClass(), name).invoke(page));
        var members = new ArrayList<Member>();
        for (Object value : values) members.add(Member.class.cast(value));
        return members;
    }

    private static int indexOf(List<Member> members, Actor actor) {
        for (int i = 0; i < members.size(); i++) {
            if (members.get(i).actor().equals(actor)) return i;
        }
        return -1;
    }

    private static boolean hasMessage(GroupChatPage page, Message message) throws ReflectiveOperationException {
        return message.equals(field(page, "messages", Map.class).get(message.sequence()));
    }

    // Read the current layout and observed state without adding test seams to the release GUI.
    private static int layout(Object target, String name) throws ReflectiveOperationException {
        Class<?> type = target.getClass();
        while (type != null) {
            try {
                return (int) method(type, name).invoke(target);
            } catch (NoSuchMethodException absent) {
                type = type.getSuperclass();
            }
        }
        throw new NoSuchMethodException(name);
    }

    private static Method method(Class<?> type, String name, Class<?>... arguments) throws NoSuchMethodException {
        var method = type.getDeclaredMethod(name, arguments);
        method.setAccessible(true);
        return method;
    }

    private static <T> T field(Object target, String name, Class<T> valueType) throws ReflectiveOperationException {
        return field(target.getClass(), target, name, valueType);
    }

    private static <T> T field(Class<?> owner, Object target, String name, Class<T> valueType) throws ReflectiveOperationException {
        var field = owner.getDeclaredField(name);
        field.setAccessible(true);
        return valueType.cast(field.get(target));
    }

    private static void advance(Step next) {
        step = next;
        stepSince = System.nanoTime();
        phoneRenderedLastFrame = false;
    }

    private static void capture(PhonePage page, String file, Map<String, ?> details) {
        stableShotFrames = 0;
        shot = new Shot(page, file, details);
    }

    private static void saveShot(Minecraft mc, Shot capture) throws IOException {
        String file = capture.file();
        Path png = output().resolve(file + ".png");
        try (var image = Screenshot.takeScreenshot(mc.getMainRenderTarget())) {
            require(image != null, "Minecraft did not return a rendered frame");
            image.writeToFile(png);
            require(Files.size(png) > 0, "Screenshot is empty");
            var display = new LinkedHashMap<String, Object>();
            display.put("framebuffer", List.of(image.getWidth(), image.getHeight()));
            display.put("guiSize", List.of(mc.getWindow().getGuiScaledWidth(), mc.getWindow().getGuiScaledHeight()));
            display.put("guiScale", mc.getWindow().getGuiScale());
            display.put("guiScaleOption", mc.options.guiScale().get());
            display.put("fov", mc.options.fov().get());
            display.put("pitch", mc.player.getXRot());
            display.put("phone", List.of(PhoneOverlay.getPhoneX(), PhoneOverlay.getPhoneY(),
                    width(), PhoneOverlay.getPhoneHeight() + PhoneOverlay.getStatusBarHeight()));
            write(file + ".json", Map.of("screenshot", png.getFileName().toString(),
                    "display", display, "details", capture.details()));
        }
        switch (file) {
            case "inbox-menu", "create-picker", "group-file-home" -> markPassed(file, List.of(file));
            case "group-chat" -> markPassed(file, List.of(file, "group-mention"));
            default -> { }
        }
    }

    private static void markPassed(String check, List<String> files) {
        var evidence = new ArrayList<String>();
        for (String file : files) {
            evidence.add(file + ".png");
            evidence.add(file + ".json");
        }
        PASSED.put(check, Map.of("status", "passed", "evidence", evidence));
    }

    private static void finish(Minecraft mc, Throwable failure) {
        finished = true;
        var checks = new LinkedHashMap<String, Object>();
        for (String check : CHECKS) {
            checks.put(check, PASSED.getOrDefault(check, Map.of("status", "not_run", "evidence", List.of())));
        }
        var receipt = new LinkedHashMap<String, Object>();
        receipt.put("schema", 1);
        receipt.put("profile", PROFILE);
        receipt.put("completed", true);
        receipt.put("checks", checks);
        receipt.put("step", step.name());
        try {
            Files.createDirectories(output());
            if (failure != null) {
                var state = phoneState(mc);
                HuhuTalk.LOGGER.error("Group phone UI failed at {} with {}", step, state, failure);
                receipt.put("failure", failure.toString());
                receipt.put("phoneState", state);
                try (var image = Screenshot.takeScreenshot(mc.getMainRenderTarget())) {
                    require(image != null, "Minecraft did not return a failure frame");
                    image.writeToFile(output().resolve("failure.png"));
                    receipt.put("failureScreenshot", "failure.png");
                } catch (IOException | RuntimeException screenshotFailure) {
                    HuhuTalk.LOGGER.error("Could not capture the current group phone UI frame", screenshotFailure);
                    receipt.put("failureScreenshotError", screenshotFailure.toString());
                }
            }
            write("acceptance.json", receipt);
        } catch (IOException evidenceFailure) {
            HuhuTalk.LOGGER.error("Could not write group phone UI evidence", evidenceFailure);
        } finally {
            mc.stop();
        }
    }

    private static Map<String, Object> phoneState(Minecraft mc) {
        var state = new LinkedHashMap<String, Object>();
        var page = PhoneOverlay.getCurrentPage();
        state.put("page", page == null ? "none" : page.getClass().getSimpleName());
        state.put("screen", mc.screen == null ? "none" : mc.screen.getClass().getName());
        state.put("renderMode", PhoneOverlay.getRenderMode().name());
        state.put("visible", PhoneOverlay.isVisible());
        state.put("entered", PhoneOverlay.isPhoneEntered());
        state.put("holdingPhone", PhoneOverlay.isHoldingPhone());
        state.put("fullscreenIncomingCall", PlayerIncomingCallUi.fullscreen() != null);
        state.put("activeAnimation", PhoneOverlay.hasActiveAnimation());
        state.put("phoneLayerRendered", phoneRenderedLastFrame);
        state.put("hideGui", mc.options.hideGui);
        state.put("playerPresent", mc.player != null);
        state.put("pendingScreenshot", shot == null ? "none" : shot.file());
        return state;
    }

    private static Path output() {
        return Path.of(System.getProperty("huhutalk.acceptanceOutput"));
    }

    private static void write(String file, Object value) throws IOException {
        Files.writeString(output().resolve(file), JSON.toJson(value));
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new IllegalStateException(message);
    }
}
