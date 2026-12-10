package com.huhutalk.debug;

import com.huhutalk.api.phone.ui.PhoneDropdown;
import com.huhutalk.api.phone.ui.PhonePage;
import com.huhutalk.api.phone.ui.PhoneSwitch;
import com.huhutalk.api.phone.ui.PhoneStepper;
import com.huhutalk.api.phone.ui.PhoneText;
import com.huhutalk.api.phone.ui.PhoneTextArea;
import com.huhutalk.client.assist.AskAiClient;
import com.huhutalk.client.assist.AskAiConversationStore;
import com.huhutalk.core.contact.MaidContactBook;
import com.huhutalk.core.social.groupdialogue.GroupPaymentService.CredentialStatus;
import com.huhutalk.core.social.groupdialogue.GroupPaymentService.SponsorStatus;
import com.huhutalk.core.vision.VisionSites;
import com.huhutalk.core.voice.VoiceSettingsService;
import com.huhutalk.network.GroupDialoguePaymentPayloads.Receipt;
import com.huhutalk.network.GroupDialoguePaymentPayloads.Result;
import com.huhutalk.phone.pages.AskAiPage;
import com.huhutalk.common.chat.GroupChat.Actor;
import com.huhutalk.common.chat.GroupChat.Group;
import com.huhutalk.common.chat.GroupChat.Member;
import com.huhutalk.common.chat.GroupChat.Scheduling;
import com.huhutalk.common.chat.GroupChat.TextProfile;
import com.huhutalk.common.chat.GroupChat.TextProfileSnapshot;
import com.huhutalk.core.social.GroupChatService;
import com.huhutalk.core.social.GroupChatService.OrdinaryMode;
import com.huhutalk.core.social.GroupChatService.OutingPolicy;
import com.huhutalk.network.GroupAutonomyPayloads.CadenceSnapshot;
import com.huhutalk.network.GroupAutonomyPayloads.CadenceSource;
import com.huhutalk.network.GroupMediaOutletPayloads;
import com.huhutalk.network.GroupOrdinaryParticipationPayloads.Snapshot;
import com.huhutalk.network.GroupOutingPayloads.Plan;
import org.lwjgl.glfw.GLFW;
import com.huhutalk.network.GroupAutonomyPayloads;
import com.huhutalk.network.GroupAutonomyPayloads.HistorySnapshot;
import com.huhutalk.network.GroupAutonomyPayloads.WaitPolicy;
import com.huhutalk.network.GroupAutonomyPayloads.WaitPolicySnapshot;
import com.huhutalk.network.GroupChatPayloads.Action;
import com.huhutalk.network.GroupChatPayloads.Request;
import com.huhutalk.network.GroupChatPayloads.Response;
import com.huhutalk.network.GroupChatPayloads.Status;
import com.huhutalk.network.GroupChatPayloads.Summary;
import com.huhutalk.network.GroupOrdinaryParticipationPayloads;
import com.huhutalk.network.GroupTextSchedulingPayloads;
import com.huhutalk.phone.IPhonePage;
import com.huhutalk.phone.PhoneOverlay;
import com.huhutalk.phone.PhoneTextCaptureScreen;
import com.huhutalk.phone.pages.GroupChatPage;
import com.huhutalk.phone.pages.MainPage;
import com.huhutalk.phone.pages.MessageListPage;
import com.huhutalk.phone.pages.SettingsAppPage;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.network.Connection;
import net.minecraft.network.ConnectionProtocol;
import net.minecraft.server.MinecraftServer;
import net.neoforged.neoforge.network.registration.ChannelAttributes;
import net.neoforged.neoforge.network.registration.NetworkPayloadSetup;
import net.neoforged.neoforge.network.registration.NetworkRegistry;
import net.minecraft.server.level.ServerPlayer;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.Function;
import java.util.function.Supplier;

import static com.huhutalk.debug.GroupPhoneUiAcceptanceDriver.*;

final class GroupPhonePerGroupSettingsScenario {
    static final String CHECK = "per-group-settings-scope";
    static final List<String> SHOTS = List.of("per-group-a-directory", "per-group-a-saved",
            "per-group-b-unchanged", "per-group-member-readonly", "per-group-opening",
            "per-group-continuation", "per-group-history", "per-group-ask",
            "per-group-owner-opening", "per-group-owner-wait", "per-group-owner-history",
            "per-group-model-costs", "per-group-sharing", "per-group-outing", "per-group-legacy-fallback",
            "per-group-unavailable", "per-group-ordinary-roster", "per-group-idle-roster", "per-group-cadence-restored",
            "per-group-save-conflict", "per-group-quota-refreshed", "per-group-payment-credential",
            "per-group-payment-enabled", "per-group-ask-draft", "per-group-ask-history",
            "per-group-ask-desktop-group", "per-group-ask-desktop-maid");
    private static final String PREFIX = "gui.huhutalk.group_chat.";
    private static final String OUTLETS = PREFIX + "media_outlets.";
    private static final String DIRECTORY_PREFIX = PREFIX + "directory.";
    private static final String MANAGE_TITLE = "gui.huhutalk.group_chat.manage_title";
    private static final String PAYMENT = "gui.huhutalk.group_payment.";
    private static final String ASK_AI = "gui.huhutalk.ask_ai.";
    private static final String SYNTHETIC_DEEPSEEK = "sk-fixture-synthetic-deepseek-not-a-real-key";
    private static final String ASK_QUESTION = "请总结这个群的赞助与会话设置";
    private static final String ASK_ANSWER = "赞助在管理页打开，会话范围只包含当前群。";
    private static final AskAiClient.Turn SEEDED_TURN = new AskAiClient.Turn(ASK_QUESTION, ASK_ANSWER);
    private static final String ASK_DRAFT = "这是一个很长的草稿：核对输入框对齐、气泡内容和群作用域，然后保留草稿不发送。 "
            + "long ascii draft keeps the composer wrapped across several lines.";
    private static final String DESKTOP_GROUP_QUESTION = "群 “Fixture A” 当前的文字回复设置";
    private static final String DESKTOP_MAID_QUESTION = "女仆 “%s” 现在用哪个音色？";
    private static final String FIXTURE_VOICE = "fixture-voice-one";
    private static final TextProfile A = new TextProfile(2, 1);
    private static final TextProfile UPDATED_A = new TextProfile(2, 2);
    private static final TextProfile B = new TextProfile(3, 4);
    private static final TextProfile COMPETING_A = new TextProfile(2, 4);
    private static final TextProfile CONFLICT_DRAFT_A = new TextProfile(2, 3);
    private static final List<String> DIRECTORY = List.of("ordinary", "opening", "continuation", "history",
            "payment", "sharing", "outing", "ask", "member_list");

    private enum Step {
        PREPARE, INBOX, CHAT, GROUP_SETTINGS, HOME_A, OPEN_A, EDIT_A, CANCEL_A, REEDIT_A,
        SAVE_A, VERIFY_A, ORDINARY_MENU, ORDINARY_OPTION, ORDINARY_MAID, ORDINARY_SAVE, ORDINARY_ROSTER_CHECK,
        ORDINARY_CANCEL_TOGGLE, ORDINARY_CANCEL,
        OWNER_OPENING, OWNER_OPENING_TOGGLE, OWNER_OPENING_SAVE, OWNER_OPENING_CHECK,
        IDLE_MENU, IDLE_OPTION, IDLE_MAID, IDLE_SAVE, IDLE_ROSTER_CHECK, IDLE_CANCEL_TOGGLE, IDLE_CANCEL,
        ORDINARY_REOPEN, ORDINARY_RECHECK,
        STALE_WRITE, CONFLICT_DRAFT, CONFLICT_SAVE, CONFLICT_WAIT, CONFLICT_REFRESH, CONFLICT_READBACK,
        CADENCE_OPEN, CADENCE_EDIT, CADENCE_SAVED, CADENCE_RESTORE, CADENCE_RESTORED,
        OWNER_CONTINUATION, OWNER_WAIT_MENU, OWNER_WAIT_OPTION, OWNER_WAIT_CHECK,
        OWNER_HISTORY, OWNER_HISTORY_EDIT, OWNER_HISTORY_SAVE, OWNER_HISTORY_CHECK,
        OWNER_PAYMENT, OWNER_PAYMENT_CHECK, OWNER_SHARING, OWNER_SHARING_CHECK, OWNER_SHARING_TOGGLE,
        OWNER_SHARING_SAVE, OWNER_OUTING, OWNER_OUTING_CHECK, OWNER_OUTING_TOGGLE, OWNER_OUTING_SAVE,
        BACK_A, DESKTOP, SETTINGS, PICK_B, HOME_B, OPEN_B, VERIFY_B,
        RETURN_B, PICK_MEMBER, HOME_MEMBER, OPEN_MEMBER, VERIFY_MEMBER, RETURN_MEMBER,
        OPEN_OPENING, CHECK_OPENING, OPEN_CONTINUATION, CHECK_CONTINUATION, OPEN_HISTORY, CHECK_HISTORY,
        OPEN_ASK, CHECK_ASK, LEGACY_ENTER, LEGACY_HOME, LEGACY_INCREMENT, LEGACY_SAVE, LEGACY_CHECK, NO_CONNECTION, DONE
    }

    private record Seed(Group a, Group b, Group member) {}
    private record GroupProbe(TextProfile actual, TextProfile other) {}
    private record MaidProbe(String bookName, String voice) {}
    private final Actor maid;
    private final Actor secondMaid;
    private Step step = Step.PREPARE;
    private Seed seed;
    private CompletableFuture<Seed> setup;
    private CompletableFuture<List<TextProfile>> readback;
    private CompletableFuture<Void> competingWrite;
    private int historyCount;
    private CadenceSnapshot originalCadence;
    private int targetCadence;
    private NetworkPayloadSetup originalSetup;
    private Connection fixtureConnection;
    private int legacyRounds;
    private boolean sharingEnabled;
    private long sharingVersion;
    private boolean outingPauseWork;
    private Plan outingPlan;
    private int askStage;
    private CompletableFuture<GroupProbe> desktopGroupRead;
    private CompletableFuture<MaidProbe> desktopMaidRead;
    private MaidProbe desktopMaidProbe;
    private boolean externalSendsStopped;
    private PaymentStage paymentStage = PaymentStage.ROWS;
    private boolean paymentInput;
    private long paymentCredentialVersion;
    private long paymentSponsorVersion;

    private enum PaymentStage { ROWS, CREDENTIAL, CREDENTIAL_WAIT, CAP, ENTER_LIMIT, CONFIRM, ENABLED, DONE }

    GroupPhonePerGroupSettingsScenario(Actor maid, Actor secondMaid) {
        this.maid = maid;
        this.secondMaid = secondMaid;
    }

    boolean settingsTextEditing() {
        return step == Step.CADENCE_EDIT || (step == Step.CHECK_ASK && askStage == 2);
    }

    boolean tick(Minecraft mc, IPhonePage top) throws ReflectiveOperationException {
        switch (step) {
            case PREPARE -> {
                var server = mc.getSingleplayerServer();
                UUID owner = mc.player.getUUID();
                if (setup == null) {
                    seedDeepSeekSite();
                    setup = CompletableFuture.supplyAsync(() -> seed(server, owner), server);
                    return false;
                }
                if (!setup.isDone()) return false;
                seed = setup.join();
                if (!(top instanceof MainPage)) return false;
                clickApp(MainPage.SLOT_TALK);
                step = Step.INBOX;
            }
            case INBOX -> {
                if (!(top instanceof MessageListPage inbox)) return false;
                List<?> rows = field(inbox, "conversationIds", List.class);
                int height = layout(inbox, "itemH");
                int offset = layout(field(inbox, "list", Object.class), "scrollOffset");
                for (int n = 0; n < rows.size(); n++) {
                    var summary = field(rows.get(n), "group", Summary.class);
                    if (summary != null && summary.group().id().equals(seed.a().id())) {
                        if (clickVisible(inbox, width() / 2, n * height + height / 2 - offset)) step = Step.CHAT;
                        return false;
                    }
                }
            }
            case CHAT -> {
                if (!(top instanceof GroupChatPage page) || !view(page, "CHAT")
                        || !field(page, "historyLoaded", Boolean.class)) return false;
                matches(page, seed.a());
                click(width() - layout(page, "rowHeight") / 2, layout(page, "topBarHeight") / 2);
                step = Step.GROUP_SETTINGS;
            }
            case GROUP_SETTINGS -> {
                if (!(top instanceof GroupChatPage page) || !view(page, "MEMBERS")) return false;
                if (field(page, "optionsLoaded", Boolean.class) && clickGroupSetting(page, "manage")) step = Step.HOME_A;
            }
            case HOME_A -> {
                var page = directory(top, seed.a());
                require(directoryKeys(page).equals(DIRECTORY), "Manage page differs from the nine approved destinations");
                require(directoryKeys(page).size() == 9, "Manage page must expose exactly nine destinations");
                capture(page, SHOTS.get(0), Map.of("group", seed.a().id(), "origin", "chat",
                        "rows", directoryKeys(page), "title", method(top.getClass(), "title").invoke(top)));
                step = Step.OPEN_A;
            }
            case OPEN_A -> {
                if (clickDirectory(directory(top, seed.a()), "ordinary")) step = Step.EDIT_A;
            }
            case EDIT_A, REEDIT_A -> {
                var page = form(top, seed.a(), "ORDINARY");
                if (!hasProfile(page, A)) return false;
                if (clickNumber(page, "ordinary_page.max_replies")) step = step == Step.EDIT_A ? Step.CANCEL_A : Step.SAVE_A;
            }
            case CANCEL_A, SAVE_A -> {
                var page = form(top, seed.a(), "ORDINARY");
                require(UPDATED_A.equals(field(page, "textDraft", TextProfile.class)), "Minimum reply value did not step to 2");
                String key = step == Step.CANCEL_A ? "cancel" : "ordinary_page.save_quota";
                if (clickAction(page, key)) {
                    if (step == Step.CANCEL_A) require(A.equals(field(page, "textDraft", TextProfile.class)), "Cancel retained unsaved value");
                    step = step == Step.CANCEL_A ? Step.REEDIT_A : Step.VERIFY_A;
                }
            }
            case VERIFY_A -> {
                var page = form(top, seed.a(), "ORDINARY");
                if (!hasProfile(page, UPDATED_A)) return false;
                var server = mc.getSingleplayerServer();
                UUID actor = mc.player.getUUID();
                if (readback == null) {
                    readback = CompletableFuture.supplyAsync(() -> {
                        var owner = server.getPlayerList().getPlayer(actor);
                        return List.of(read(owner, seed.a()).profile(), read(owner, seed.b()).profile());
                    }, server);
                    return false;
                }
                if (!readback.isDone()) return false;
                require(readback.join().equals(List.of(UPDATED_A, B)), "Saving A changed another group's values");
                capture(page, SHOTS.get(1), Map.of("groupA", seed.a().id(), "savedA", UPDATED_A,
                        "groupB", seed.b().id(), "confirmedB", B));
                step = Step.ORDINARY_MENU;
            }
            case ORDINARY_MENU, ORDINARY_OPTION, ORDINARY_MAID, ORDINARY_SAVE, ORDINARY_ROSTER_CHECK,
                 ORDINARY_CANCEL_TOGGLE, ORDINARY_CANCEL -> {
                var page = form(top, seed.a(), "ORDINARY");
                var saved = field(page, "ordinarySnapshot", Snapshot.class);
                if (saved == null) return false;
                switch (step) {
                    case ORDINARY_MENU -> {
                        if (openDropdown(page, "ordinary_page.mode")) step = Step.ORDINARY_OPTION;
                    }
                    case ORDINARY_OPTION -> {
                        if (pickDropdown(page, "ordinary_page.mode", OrdinaryMode.SELECTED.ordinal())) step = Step.ORDINARY_MAID;
                    }
                    case ORDINARY_MAID -> {
                        if (clickToggle(page, rosterLabel(saved, member(seed.a(), maid)))) step = Step.ORDINARY_SAVE;
                    }
                    case ORDINARY_SAVE -> {
                        if (clickAction(page, "ordinary_page.save_people")) step = Step.ORDINARY_ROSTER_CHECK;
                    }
                    case ORDINARY_ROSTER_CHECK -> {
                        if (saved.mode() != OrdinaryMode.SELECTED || !saved.selected().equals(List.of(maid.id()))) return false;
                        step = Step.ORDINARY_CANCEL_TOGGLE;
                    }
                    case ORDINARY_CANCEL_TOGGLE -> {
                        require(ordinaryDraft(page).equals(Set.of(maid.id())), "Ordinary draft lost the saved maid");
                        if (clickToggle(page, rosterLabel(saved, member(seed.a(), maid)))) step = Step.ORDINARY_CANCEL;
                    }
                    case ORDINARY_CANCEL -> {
                        require(ordinaryDraft(page).isEmpty(), "Ordinary toggle did not change the draft selection");
                        require(saved.selected().equals(List.of(maid.id())), "Unsaved ordinary toggle changed the applied roster");
                        if (clickAction(page, "cancel")) {
                            require(ordinaryDraft(page).equals(Set.of(maid.id())), "Cancel did not restore the ordinary draft");
                            require(switchValue(page, rosterLabel(saved, member(seed.a(), maid))),
                                    "Cancel did not revert the ordinary switch");
                            require(saved.selected().equals(List.of(maid.id())), "Cancel changed the applied ordinary roster");
                            capture(page, SHOTS.get(16), Map.of("group", seed.a().id(), "ordinaryRoster", saved.selected(),
                                    "draftRestored", ordinaryDraft(page)));
                            step = Step.OWNER_OPENING;
                        }
                    }
                    default -> throw new AssertionError();
                }
            }
            case OWNER_OPENING, OWNER_CONTINUATION, OWNER_HISTORY, OWNER_PAYMENT, OWNER_SHARING, OWNER_OUTING,
                 ORDINARY_REOPEN -> {
                if (!(top instanceof PhonePage page && page.getClass().getSimpleName().equals("GroupSchedulingHomePage"))) {
                    back();
                    return false;
                }
                String key = switch (step) {
                    case OWNER_OPENING -> "opening";
                    case OWNER_CONTINUATION -> "continuation";
                    case OWNER_HISTORY -> "history";
                    case OWNER_PAYMENT -> "payment";
                    case OWNER_SHARING -> "sharing";
                    case OWNER_OUTING -> "outing";
                    case ORDINARY_REOPEN -> "ordinary";
                    default -> throw new AssertionError();
                };
                if (clickDirectory(directory(top, seed.a()), key)) step = switch (step) {
                    case OWNER_OPENING -> Step.OWNER_OPENING_TOGGLE;
                    case OWNER_CONTINUATION -> Step.OWNER_WAIT_MENU;
                    case OWNER_HISTORY -> Step.OWNER_HISTORY_EDIT;
                    case OWNER_PAYMENT -> Step.OWNER_PAYMENT_CHECK;
                    case OWNER_SHARING -> Step.OWNER_SHARING_CHECK;
                    case OWNER_OUTING -> Step.OWNER_OUTING_CHECK;
                    case ORDINARY_REOPEN -> Step.ORDINARY_RECHECK;
                    default -> throw new AssertionError();
                };
            }
            case OWNER_OPENING_TOGGLE -> {
                var page = form(top, seed.a(), "OPENING");
                var saved = field(page, "savedScheduling", Scheduling.class);
                if (saved == null) return false;
                require(!saved.opening(), "Opening fixture should start disabled");
                var sw = field(row(page, "opening_page.allow"), "widget", PhoneSwitch.class);
                if (clickVisible(page, sw.x() + sw.width() / 2, sw.y() + sw.height() / 2)) step = Step.OWNER_OPENING_SAVE;
            }
            case OWNER_OPENING_SAVE -> {
                var page = form(top, seed.a(), "OPENING");
                require(field(page, "draftScheduling", Scheduling.class).opening(), "Opening toggle did not change its draft");
                if (clickAction(page, "opening_page.save_open")) step = Step.OWNER_OPENING_CHECK;
            }
            case OWNER_OPENING_CHECK -> {
                var page = form(top, seed.a(), "OPENING");
                if (!field(page, "savedScheduling", Scheduling.class).opening()) return false;
                capture(page, SHOTS.get(8), Map.of("group", seed.a().id(), "openingSaved", true));
                step = Step.IDLE_MENU;
            }
            case IDLE_MENU, IDLE_OPTION, IDLE_MAID, IDLE_SAVE, IDLE_ROSTER_CHECK, IDLE_CANCEL_TOGGLE, IDLE_CANCEL -> {
                var page = form(top, seed.a(), "OPENING");
                var saved = field(page, "idleRoster", Snapshot.class);
                if (saved == null) return false;
                switch (step) {
                    case IDLE_MENU -> {
                        require(saved.mode() == OrdinaryMode.ALL && saved.selected().isEmpty(),
                                "Ordinary roster leaked into the initial opening roster");
                        if (openDropdown(page, "opening_page.mode")) step = Step.IDLE_OPTION;
                    }
                    case IDLE_OPTION -> {
                        if (pickDropdown(page, "opening_page.mode", 1)) step = Step.IDLE_MAID;
                    }
                    case IDLE_MAID -> {
                        if (clickToggle(page, rosterLabel(saved, member(seed.a(), secondMaid)))) step = Step.IDLE_SAVE;
                    }
                    case IDLE_SAVE -> {
                        if (clickAction(page, "opening_page.save_people")) step = Step.IDLE_ROSTER_CHECK;
                    }
                    case IDLE_ROSTER_CHECK -> {
                        if (saved.mode() != OrdinaryMode.SELECTED
                                || !saved.selected().equals(List.of(secondMaid.id()))) return false;
                        step = Step.IDLE_CANCEL_TOGGLE;
                    }
                    case IDLE_CANCEL_TOGGLE -> {
                        require(idleDraft(page).equals(Set.of(secondMaid.id())), "Opening draft lost the saved maid");
                        if (clickToggle(page, rosterLabel(saved, member(seed.a(), secondMaid)))) step = Step.IDLE_CANCEL;
                    }
                    case IDLE_CANCEL -> {
                        require(idleDraft(page).isEmpty(), "Opening toggle did not change the draft selection");
                        require(saved.selected().equals(List.of(secondMaid.id())), "Unsaved opening toggle changed the applied roster");
                        if (clickAction(page, "cancel")) {
                            require(idleDraft(page).equals(Set.of(secondMaid.id())), "Cancel did not restore the opening draft");
                            require(switchValue(page, rosterLabel(saved, member(seed.a(), secondMaid))),
                                    "Cancel did not revert the opening switch");
                            require(saved.selected().equals(List.of(secondMaid.id())), "Cancel changed the applied opening roster");
                            capture(page, SHOTS.get(17), Map.of("group", seed.a().id(), "idleRoster", saved.selected(),
                                    "mode", saved.mode(), "draftRestored", idleDraft(page)));
                            step = Step.ORDINARY_REOPEN;
                        }
                    }
                    default -> throw new AssertionError();
                }
            }
            case ORDINARY_RECHECK -> {
                var page = form(top, seed.a(), "ORDINARY");
                var saved = field(page, "ordinarySnapshot", Snapshot.class);
                if (saved == null) return false;
                require(saved.mode() == OrdinaryMode.SELECTED && saved.selected().equals(List.of(maid.id())),
                        "Editing the opening roster changed the ordinary roster");
                step = Step.STALE_WRITE;
            }
            case STALE_WRITE -> {
                var page = form(top, seed.a(), "ORDINARY");
                if (!hasProfile(page, UPDATED_A)) return false;
                var server = mc.getSingleplayerServer();
                UUID actor = mc.player.getUUID();
                if (competingWrite == null) {
                    competingWrite = CompletableFuture.runAsync(
                            () -> write(server.getPlayerList().getPlayer(actor), seed.a(), COMPETING_A), server);
                    return false;
                }
                if (!competingWrite.isDone()) return false;
                competingWrite.join();
                step = Step.CONFLICT_DRAFT;
            }
            case CONFLICT_DRAFT -> {
                var page = form(top, seed.a(), "ORDINARY");
                if (!hasProfile(page, UPDATED_A)) return false;
                if (clickNumber(page, "ordinary_page.max_replies")) step = Step.CONFLICT_SAVE;
            }
            case CONFLICT_SAVE -> {
                var page = form(top, seed.a(), "ORDINARY");
                require(CONFLICT_DRAFT_A.equals(field(page, "textDraft", TextProfile.class)),
                        "Local quota draft did not become the conflicting value");
                if (clickAction(page, "ordinary_page.save_quota")) step = Step.CONFLICT_WAIT;
            }
            case CONFLICT_WAIT -> {
                var page = form(top, seed.a(), "ORDINARY");
                String conflict = PhoneText.tr(PREFIX + "scheduling_conflict");
                require(!conflict.isEmpty(), "Conflict note is missing from the locale resources");
                if (field(page, "textSnapshot", TextProfileSnapshot.class) != null
                        || !conflict.equals(field(page, "textStatus", String.class))) return false;
                capture(page, SHOTS.get(19), Map.of("group", seed.a().id(), "staleExpected", UPDATED_A,
                        "localDraft", CONFLICT_DRAFT_A, "authoritativeSaved", COMPETING_A,
                        "conflictNote", conflict, "snapshotCleared", true));
                step = Step.CONFLICT_REFRESH;
            }
            case CONFLICT_REFRESH -> {
                var page = form(top, seed.a(), "ORDINARY");
                // The ordinary roster's refresh comes first; the quota refresh is the last enabled one.
                if (clickLastAction(page, PhoneText.tr(PREFIX + "refresh"))) step = Step.CONFLICT_READBACK;
            }
            case CONFLICT_READBACK -> {
                var page = form(top, seed.a(), "ORDINARY");
                if (!hasProfile(page, COMPETING_A)) return false;
                var saved = field(page, "ordinarySnapshot", Snapshot.class);
                require(saved != null && saved.mode() == OrdinaryMode.SELECTED
                                && saved.selected().equals(List.of(maid.id())),
                        "Refreshing the conflicted quota changed the saved ordinary roster");
                capture(page, SHOTS.get(20), Map.of("group", seed.a().id(), "refreshedQuota", COMPETING_A,
                        "ordinaryRosterUnchanged", saved.selected(), "mode", saved.mode()));
                step = Step.OWNER_CONTINUATION;
            }
            case OWNER_WAIT_MENU, OWNER_WAIT_OPTION -> {
                var page = form(top, seed.a(), "CONTINUATION");
                var wait = field(page, "waitPolicySnapshot", WaitPolicySnapshot.class);
                if (wait == null) return false;
                var menu = field(row(page, "continuation_page.choice"), "widget", PhoneDropdown.class);
                require(menu != null && menu.enabled(), "Group owner cannot choose a waiting policy");
                if (step == Step.OWNER_WAIT_MENU) {
                    if (clickVisible(page, menu.x() + menu.width() / 2, menu.y() + menu.height() / 2)) {
                        menu.finishExpansion();
                        step = Step.OWNER_WAIT_OPTION;
                    }
                } else {
                    int index = WaitPolicy.START_NEW_TOPIC.ordinal();
                    int y = menu.y() + menu.height() + index * menu.rowHeight() + menu.rowHeight() / 2;
                    if (clickVisible(page, menu.x() + menu.width() / 2, y)) step = Step.OWNER_WAIT_CHECK;
                }
            }
            case OWNER_WAIT_CHECK -> {
                var page = form(top, seed.a(), "CONTINUATION");
                var wait = field(page, "waitPolicySnapshot", WaitPolicySnapshot.class);
                if (wait == null || wait.policy() != WaitPolicy.START_NEW_TOPIC) return false;
                capture(page, SHOTS.get(9), Map.of("group", seed.a().id(), "savedPolicy", wait.policy()));
                step = Step.CADENCE_OPEN;
            }
            case CADENCE_OPEN -> {
                var page = form(top, seed.a(), "CONTINUATION");
                var saved = field(page, "cadenceSnapshot", CadenceSnapshot.class);
                if (saved == null) return false;
                originalCadence = saved;
                targetCadence = saved.seconds() + 3;
                Object row = row(page, "continuation_page.minimum");
                if (clickVisible(page, width() / 2, layout(row, "y") + layout(row, "height") / 2)) step = Step.CADENCE_EDIT;
            }
            case CADENCE_EDIT -> {
                require(mc.screen != null, "Cadence input did not open");
                mc.screen.keyPressed(GLFW.GLFW_KEY_END, 0, 0);
                for (char ignored : Integer.toString(originalCadence.seconds()).toCharArray())
                    mc.screen.keyPressed(GLFW.GLFW_KEY_BACKSPACE, 0, 0);
                for (char digit : Integer.toString(targetCadence).toCharArray())
                    require(mc.screen.charTyped(digit, 0), "Cadence input did not accept the new value");
                require(mc.screen.keyPressed(GLFW.GLFW_KEY_ENTER, 0, 0), "Cadence input did not confirm");
                step = Step.CADENCE_SAVED;
            }
            case CADENCE_SAVED -> {
                var page = form(top, seed.a(), "CONTINUATION");
                var saved = field(page, "cadenceSnapshot", CadenceSnapshot.class);
                if (!saved.equals(new CadenceSnapshot(targetCadence, CadenceSource.GROUP))) return false;
                step = Step.CADENCE_RESTORE;
            }
            case CADENCE_RESTORE -> {
                if (clickAction(form(top, seed.a(), "CONTINUATION"), "ordinary_page.use_default"))
                    step = Step.CADENCE_RESTORED;
            }
            case CADENCE_RESTORED -> {
                var page = form(top, seed.a(), "CONTINUATION");
                var saved = field(page, "cadenceSnapshot", CadenceSnapshot.class);
                if (!saved.equals(originalCadence)) return false;
                capture(page, SHOTS.get(18), Map.of("group", seed.a().id(), "editedSeconds", targetCadence,
                        "restoredSeconds", saved.seconds(), "source", saved.source()));
                step = Step.OWNER_HISTORY;
            }
            case OWNER_HISTORY_EDIT -> {
                var page = form(top, seed.a(), "HISTORY");
                var saved = field(page, "historySnapshot", HistorySnapshot.class);
                if (saved == null) return false;
                historyCount = saved.profile().recentMessages() + 1;
                if (clickNumber(page, "advanced_page.recent")) step = Step.OWNER_HISTORY_SAVE;
            }
            case OWNER_HISTORY_SAVE -> {
                var page = form(top, seed.a(), "HISTORY");
                if (clickAction(page, "advanced_page.save_history")) step = Step.OWNER_HISTORY_CHECK;
            }
            case OWNER_HISTORY_CHECK -> {
                var page = form(top, seed.a(), "HISTORY");
                var saved = field(page, "historySnapshot", HistorySnapshot.class);
                if (saved == null || saved.profile().recentMessages() != historyCount) return false;
                capture(page, SHOTS.get(10), Map.of("group", seed.a().id(), "recentMessages", historyCount));
                step = Step.OWNER_PAYMENT;
            }
            case OWNER_PAYMENT_CHECK -> {
                if (ownerPayment(mc, top)) step = Step.OWNER_SHARING;
            }
            case OWNER_SHARING_CHECK -> {
                var page = sharing(top);
                var saved = field(page, "snapshot", GroupMediaOutletPayloads.Snapshot.class);
                if (saved == null) return false;
                sharingVersion = saved.version();
                sharingEnabled = saved.profile().privateOutlet().enabled();
                var sw = field(rowWithLabel(page, "settingsLayout", PhoneText.tr(OUTLETS + "PRIVATE_label")),
                        "widget", PhoneSwitch.class);
                if (clickVisible(page, sw.x() + sw.width() / 2, sw.y() + sw.height() / 2))
                    step = Step.OWNER_SHARING_TOGGLE;
            }
            case OWNER_SHARING_TOGGLE -> {
                var page = sharing(top);
                var sw = field(rowWithLabel(page, "settingsLayout", PhoneText.tr(OUTLETS + "PRIVATE_label")),
                        "widget", PhoneSwitch.class);
                require(sw.value() != sharingEnabled, "Sharing switch did not change its draft");
                if (clickAction(page, "settingsLayout", PhoneText.tr(OUTLETS + "apply")))
                    step = Step.OWNER_SHARING_SAVE;
            }
            case OWNER_SHARING_SAVE -> {
                var page = sharing(top);
                var saved = field(page, "snapshot", GroupMediaOutletPayloads.Snapshot.class);
                if (saved == null || saved.version() <= sharingVersion
                        || saved.profile().privateOutlet().enabled() == sharingEnabled) return false;
                capture(page, SHOTS.get(12), Map.of("group", seed.a().id(), "route", "sharing",
                        "privateEnabledBefore", sharingEnabled,
                        "privateEnabledSaved", saved.profile().privateOutlet().enabled(),
                        "versionBefore", sharingVersion, "versionSaved", saved.version()));
                step = Step.OWNER_OUTING;
            }
            case OWNER_OUTING_CHECK -> {
                var page = outing(top);
                var saved = field(page, "saved", OutingPolicy.class);
                if (saved == null) return false;
                outingPauseWork = saved.pauseWork();
                outingPlan = field(page, "plan", Plan.class);
                var sw = field(rowWithLabel(page, "settingsLayout", PhoneText.tr(PREFIX + "outing_pause_yes")),
                        "widget", PhoneSwitch.class);
                if (clickVisible(page, sw.x() + sw.width() / 2, sw.y() + sw.height() / 2))
                    step = Step.OWNER_OUTING_TOGGLE;
            }
            case OWNER_OUTING_TOGGLE -> {
                var page = outing(top);
                var sw = field(rowWithLabel(page, "settingsLayout", PhoneText.tr(PREFIX + "outing_pause_yes")),
                        "widget", PhoneSwitch.class);
                require(sw.value() != outingPauseWork, "Outing pause switch did not change its draft");
                if (clickAction(page, "settingsLayout", PhoneText.tr(PREFIX + "outing_apply")))
                    step = Step.OWNER_OUTING_SAVE;
            }
            case OWNER_OUTING_SAVE -> {
                var page = outing(top);
                var saved = field(page, "saved", OutingPolicy.class);
                if (saved == null || saved.pauseWork() == outingPauseWork) return false;
                require(!saved.enabled(), "Outing fixture unexpectedly enabled outings");
                require(java.util.Objects.equals(field(page, "plan", Plan.class), outingPlan),
                        "Saving pause-work changed the existing outing plan");
                capture(page, SHOTS.get(13), Map.of("group", seed.a().id(), "route", "outing",
                        "pauseWorkBefore", outingPauseWork, "pauseWorkSaved", saved.pauseWork(),
                        "planUnchanged", true));
                step = Step.BACK_A;
            }
            case BACK_A -> {
                back();
                directory(PhoneOverlay.getCurrentPage(), seed.a());
                back();
                require(PhoneOverlay.getCurrentPage() instanceof GroupChatPage page && view(page, "MEMBERS"),
                        "Chat path did not return to group settings");
                step = Step.DESKTOP;
            }
            case DESKTOP -> {
                if (!(top instanceof MainPage)) {
                    back();
                    return false;
                }
                var icon = MainPage.desktopSlots().stream().filter(entry -> MainPage.KEY_SETTINGS.equals(entry.key)).findFirst().orElseThrow();
                clickApp(icon.slot);
                step = Step.SETTINGS;
            }
            case SETTINGS -> {
                if (!(top instanceof SettingsAppPage page)) return false;
                boolean root = field(page, "titleKey", String.class).equals("gui.huhutalk.settings.title");
                var grid = method(SettingsAppPage.class, "layout", Font.class).invoke(page, mc.font);
                int y = (int) method(SettingsAppPage.class, "rowY", grid.getClass(), int.class, int.class)
                        .invoke(null, grid, root ? 1 : 0, root ? 0 : 2);
                if (clickVisible(page, width() / 2, y + layout(page, "rowH") / 2 - layout(page, "scrollOffset"))
                        && !root) step = Step.PICK_B;
            }
            case PICK_B, PICK_MEMBER -> {
                if (!(top instanceof GroupChatPage page) || !view(page, "GROUPS")) return false;
                require(field(page, "selectForScheduling", Boolean.class), "Desktop did not return to the group picker");
                var group = step == Step.PICK_B ? seed.b() : seed.member();
                int index = List.copyOf(field(page, "groups", Map.class).keySet()).indexOf(group.id());
                if (index >= 0 && clickSchedulingRow(page, index, width() / 2)) step = step == Step.PICK_B ? Step.HOME_B : Step.HOME_MEMBER;
            }
            case HOME_B -> step = Step.OPEN_B;
            case OPEN_B -> {
                if (clickDirectory(directory(top, seed.b()), "ordinary")) step = Step.VERIFY_B;
            }
            case VERIFY_B -> {
                var page = form(top, seed.b(), "ORDINARY");
                if (!hasProfile(page, B)) return false;
                capture(page, SHOTS.get(2), Map.of("group", seed.b().id(), "readback", B, "origin", "desktop"));
                step = Step.RETURN_B;
            }
            case RETURN_B -> {
                back();
                directory(PhoneOverlay.getCurrentPage(), seed.b());
                back();
                require(PhoneOverlay.getCurrentPage() instanceof GroupChatPage page && view(page, "GROUPS"),
                        "Desktop path did not return to group picker");
                step = Step.PICK_MEMBER;
            }
            case HOME_MEMBER -> step = Step.OPEN_MEMBER;
            case OPEN_MEMBER -> {
                if (clickDirectory(directory(top, seed.member()), "ordinary")) step = Step.VERIFY_MEMBER;
            }
            case VERIFY_MEMBER -> {
                var page = form(top, seed.member(), "ORDINARY");
                var snapshot = field(page, "textSnapshot", TextProfileSnapshot.class);
                if (snapshot == null) return false;
                require(!field(page, "textCanEdit", Boolean.class), "Member unexpectedly received edit permission");
                Object valueRow = row(page, "ordinary_page.max_replies");
                require(field(valueRow, "widget", Object.class) == null
                        && field(valueRow, "action", Object.class) == null, "Read-only value appears editable");
                require(((Supplier<?>) field(valueRow, "value", Supplier.class)).get().toString()
                        .equals(Integer.toString(snapshot.profile().repliesPerParticipant())), "Incorrect read-only value");
                capture(page, SHOTS.get(3), Map.of("group", seed.member().id(), "shown", snapshot.profile(), "writeAllowed", false));
                step = Step.RETURN_MEMBER;
            }
            case RETURN_MEMBER -> {
                back();
                step = Step.OPEN_OPENING;
            }
            case OPEN_OPENING, OPEN_CONTINUATION, OPEN_HISTORY, OPEN_ASK -> {
                if (top instanceof GroupChatPage page && view(page, "SCHEDULING")) {
                    back();
                    return false;
                }
                var page = directory(top, seed.member());
                if (step == Step.OPEN_ASK) seedAskHistory(mc);
                String key = switch (step) {
                    case OPEN_OPENING -> "opening";
                    case OPEN_CONTINUATION -> "continuation";
                    case OPEN_HISTORY -> "history";
                    case OPEN_ASK -> "ask";
                    default -> throw new AssertionError();
                };
                if (clickDirectory(page, key)) step = switch (step) {
                    case OPEN_OPENING -> Step.CHECK_OPENING;
                    case OPEN_CONTINUATION -> Step.CHECK_CONTINUATION;
                    case OPEN_HISTORY -> Step.CHECK_HISTORY;
                    case OPEN_ASK -> Step.CHECK_ASK;
                    default -> throw new AssertionError();
                };
            }
            case CHECK_OPENING, CHECK_CONTINUATION, CHECK_HISTORY -> {
                String expected = switch (step) {
                    case CHECK_OPENING -> "OPENING";
                    case CHECK_CONTINUATION -> "CONTINUATION";
                    case CHECK_HISTORY -> "HISTORY";
                    default -> throw new AssertionError();
                };
                var page = form(top, seed.member(), expected);
                String snapshot = switch (step) {
                    case CHECK_OPENING -> "autonomySnapshot";
                    case CHECK_CONTINUATION -> "highSnapshot";
                    default -> "historySnapshot";
                };
                if (field(page, snapshot, Object.class) == null) return false;
                int picture = step == Step.CHECK_OPENING ? 4 : step == Step.CHECK_CONTINUATION ? 5 : 6;
                if (layout(page, "scrollOffset") == 0 && field(page, "pending", Object.class) == null) {
                    capture(page, SHOTS.get(picture), Map.of("group", seed.member().id(), "form", expected));
                    // Wait for capture before leaving the page.
                    step = switch (step) {
                        case CHECK_OPENING -> Step.OPEN_CONTINUATION;
                        case CHECK_CONTINUATION -> Step.OPEN_HISTORY;
                        case CHECK_HISTORY -> Step.OPEN_ASK;
                        default -> throw new AssertionError();
                    };
                }
            }
            case CHECK_ASK -> {
                if (askFlow(mc, top)) step = Step.LEGACY_ENTER;
            }
            case LEGACY_ENTER -> {
                back();
                directory(PhoneOverlay.getCurrentPage(), seed.member());
                fixtureConnection = mc.getConnection().getConnection();
                originalSetup = ChannelAttributes.getPayloadSetup(fixtureConnection);
                var channels = new java.util.EnumMap<>(originalSetup.channels());
                var play = new java.util.HashMap<>(originalSetup.getChannels(ConnectionProtocol.PLAY));
                for (var type : List.of(GroupTextSchedulingPayloads.Request.TYPE, GroupTextSchedulingPayloads.Result.TYPE,
                        GroupOrdinaryParticipationPayloads.Request.TYPE, GroupOrdinaryParticipationPayloads.Result.TYPE,
                        GroupAutonomyPayloads.HistoryRequest.TYPE, GroupAutonomyPayloads.HistoryResult.TYPE,
                        GroupAutonomyPayloads.HighRequest.TYPE, GroupAutonomyPayloads.HighResult.TYPE,
                        GroupAutonomyPayloads.CadenceRequest.TYPE, GroupAutonomyPayloads.CadenceResult.TYPE,
                        GroupAutonomyPayloads.WaitPolicyRequest.TYPE, GroupAutonomyPayloads.WaitPolicyResult.TYPE)) {
                    play.remove(type.id());
                }
                channels.put(ConnectionProtocol.PLAY, play);
                ChannelAttributes.setPayloadSetup(fixtureConnection, new NetworkPayloadSetup(channels));
                require(!NetworkRegistry.hasChannel(mc.getConnection(), GroupTextSchedulingPayloads.Request.TYPE.id())
                        && NetworkRegistry.hasChannel(mc.getConnection(), Request.TYPE.id()),
                        "Did not create a legacy-capability client");
                method(GroupChatPage.class, "openScheduling", Group.class).invoke(null, seed.a());
                step = Step.LEGACY_HOME;
            }
            case LEGACY_HOME -> {
                var page = directory(top, seed.a());
                require(!directoryEnabled(page, "history") && !directoryEnabled(page, "continuation"),
                        "Missing modern channels still appeared as available");
                if (clickDirectory(page, "ordinary")) step = Step.LEGACY_INCREMENT;
            }
            case LEGACY_INCREMENT -> {
                var page = form(top, seed.a(), "ORDINARY");
                var saved = field(page, "savedScheduling", Scheduling.class);
                if (saved == null) return false;
                require(field(page, "textSnapshot", TextProfileSnapshot.class) == null,
                        "Fallback unexpectedly read the modern text profile");
                legacyRounds = saved.playerRounds() + 1;
                if (clickNumber(page, "ordinary_page.compat_count")) step = Step.LEGACY_SAVE;
            }
            case LEGACY_SAVE -> {
                var page = form(top, seed.a(), "ORDINARY");
                require(field(page, "draftScheduling", Scheduling.class).playerRounds() == legacyRounds,
                        "Fallback stepper did not update its draft");
                if (clickAction(page, "ordinary_page.save_quota")) step = Step.LEGACY_CHECK;
            }
            case LEGACY_CHECK -> {
                var page = form(top, seed.a(), "ORDINARY");
                var saved = field(page, "savedScheduling", Scheduling.class);
                if (saved.playerRounds() != legacyRounds) return false;
                capture(page, SHOTS.get(14), Map.of("group", seed.a().id(), "legacyRounds", legacyRounds,
                        "usedLegacyChannel", true, "newerChannelsMaskedInFixture", true));
                step = Step.NO_CONNECTION;
            }
            case NO_CONNECTION -> {
                restoreChannels();
                back();
                var page = directory(PhoneOverlay.getCurrentPage(), seed.a());
                var connection = page.getClass().getDeclaredField("connection");
                connection.setAccessible(true);
                connection.set(page, null);
                for (String key : DIRECTORY) require(!directoryEnabled(page, key), "Disconnected entry stayed active: " + key);
                capture(page, SHOTS.get(15), Map.of("group", seed.a().id(),
                        "connectionRemovedFromViewInFixture", true, "enabledEntries", 0));
                step = Step.DONE;
            }
            case DONE -> {
                restoreChannels();
                return true;
            }
        }
        return false;
    }

    private Seed seed(MinecraftServer server, UUID ownerId) {
        try {
            var owner = server.getPlayerList().getPlayer(ownerId);
            Group a = create(owner, "Fixture A", List.of(maid, secondMaid));
            Group b = create(owner, "Fixture B", List.of(maid));
            write(owner, a, A);
            write(owner, b, B);
            var store = method(GroupChatService.class, "store", MinecraftServer.class).invoke(null, server);
            var creator = new Member(Actor.player(UUID.randomUUID()), "Fixture host", null);
            var member = new Member(Actor.player(ownerId), owner.getGameProfile().getName(), null);
            Function<Actor, Member> authorize = actor -> actor.equals(member.actor()) ? member : null;
            Object change = method(store.getClass(), "create", Member.class, UUID.class, String.class, List.class, Function.class)
                    .invoke(store, creator, UUID.randomUUID(), "Fixture read-only", List.of(member.actor()), authorize);
            Group readOnly = (Group) method(change.getClass(), "group").invoke(change);
            var denied = GroupChatService.textScheduling(owner, new GroupTextSchedulingPayloads.Request(UUID.randomUUID(),
                    readOnly.id(), read(owner, readOnly), UPDATED_A));
            require(denied.status() == Status.DENIED, "Server accepted write from a regular member");
            return new Seed(a, b, readOnly);
        } catch (ReflectiveOperationException ex) {
            throw new IllegalStateException("Per-group fixture setup failed", ex);
        }
    }

    private Group create(ServerPlayer owner, String name, List<Actor> members) throws ReflectiveOperationException {
        var r = (Response) method(GroupChatService.class, "handleRequest", ServerPlayer.class, Request.class)
                .invoke(null, owner, new Request(UUID.randomUUID(), Action.CREATE, null, 0, name, members));
        require(r.status() == Status.OK, "Unable to create fixture group: " + name + " / " + r.status());
        return r.groups().getFirst();
    }

    private static void write(ServerPlayer owner, Group group, TextProfile profile) {
        var r = GroupChatService.textScheduling(owner, new GroupTextSchedulingPayloads.Request(UUID.randomUUID(),
                group.id(), read(owner, group), profile));
        require(r.status() == Status.OK, "Unable to seed group quota");
    }

    private static TextProfileSnapshot read(ServerPlayer owner, Group group) {
        var r = GroupChatService.textScheduling(owner, new GroupTextSchedulingPayloads.Request(UUID.randomUUID(),
                group.id(), null, null));
        require(r.status() == Status.OK, "Unable to read group quota");
        return r.snapshot();
    }

    private static void clickApp(int slot) {
        var icon = MainPage.appIconCenterScreen(slot);
        require(icon != null, "Missing phone desktop icon");
        clickLocal(icon[0] - PhoneOverlay.getPhoneX(), icon[1] - PhoneOverlay.getPhoneY());
    }

    private static boolean hasProfile(GroupChatPage page, TextProfile expected) throws ReflectiveOperationException {
        var snapshot = field(page, "textSnapshot", TextProfileSnapshot.class);
        return snapshot != null && snapshot.profile().equals(expected);
    }

    private static boolean view(GroupChatPage page, String expected) throws ReflectiveOperationException {
        return field(page, "view", Object.class).toString().equals(expected);
    }

    private static void matches(Object page, Group group) throws ReflectiveOperationException {
        require(field(page, "group", Group.class).id().equals(group.id()), "Page bound to the wrong group");
    }

    private static PhonePage directory(IPhonePage top, Group group) throws ReflectiveOperationException {
        require(top instanceof PhonePage && top.getClass().getSimpleName().equals("GroupSchedulingHomePage"), "Missing group manage page");
        matches(top, group);
        require(method(top.getClass(), "title").invoke(top).equals(PhoneText.tr(MANAGE_TITLE, group.name())),
                "Wrong manage page title");
        return (PhonePage) top;
    }

    private static GroupChatPage form(IPhonePage top, Group group, String form) throws ReflectiveOperationException {
        require(top instanceof GroupChatPage page && view(page, "SCHEDULING")
                && field(page, "schedulingForm", Object.class).toString().equals(form), "Expected " + form + " form");
        matches(top, group);
        return (GroupChatPage) top;
    }

    private static List<?> manageRows(PhonePage page) throws ReflectiveOperationException {
        var layout = method(page.getClass(), "layout").invoke(page);
        return (List<?>) method(layout.getClass(), "rows").invoke(layout);
    }

    private static String directoryLabel(String key) {
        return PhoneText.tr(DIRECTORY_PREFIX + key);
    }

    private static Object directoryRow(PhonePage page, String key) throws ReflectiveOperationException {
        String label = directoryLabel(key);
        for (Object row : manageRows(page)) {
            if (field(row, "label", Supplier.class).get().equals(label)) return row;
        }
        throw new IllegalStateException("Missing manage destination " + key);
    }

    private static List<String> directoryKeys(PhonePage page) throws ReflectiveOperationException {
        var keys = new java.util.ArrayList<String>();
        for (Object row : manageRows(page)) {
            String label = (String) field(row, "label", Supplier.class).get();
            String found = null;
            for (String key : DIRECTORY) if (directoryLabel(key).equals(label)) found = key;
            require(found != null, "Unexpected manage row " + label);
            keys.add(found);
        }
        return keys;
    }

    void restoreChannels() {
        if (fixtureConnection != null && originalSetup != null) {
            ChannelAttributes.setPayloadSetup(fixtureConnection, originalSetup);
            fixtureConnection = null;
            originalSetup = null;
        }
    }

    private static boolean directoryEnabled(PhonePage page, String key) throws ReflectiveOperationException {
        var row = directoryRow(page, key);
        return (boolean) method(row.getClass(), "enabled").invoke(row);
    }

    private static boolean clickDirectory(PhonePage page, String key) throws ReflectiveOperationException {
        var row = directoryRow(page, key);
        require((boolean) method(row.getClass(), "enabled").invoke(row), "Manage destination disabled: " + key);
        int y = layout(row, "y") + layout(row, "height") / 2;
        int viewport = layout(page, "contentViewHeight");
        if (y >= 0 && y < viewport) {
            clickContent(page, width() / 2, y);
            return true;
        }
        int before = layout(page, "scrollOffset");
        scroll(page, 0, viewport, y < 0 ? 1 : -1);
        require(layout(page, "scrollOffset") != before, "Unable to bring manage destination into view: " + key);
        return false;
    }

    boolean paymentEditing() {
        return paymentInput;
    }

    void typePaymentInput(Minecraft mc) {
        require(paymentInput && mc.screen instanceof PhoneTextCaptureScreen, "Unexpected payment editor");
        if (paymentStage == PaymentStage.ENTER_LIMIT) {
            require(mc.screen.charTyped('3', 0), "Sponsor cap editor rejected the limit");
            require(mc.screen.keyPressed(GLFW.GLFW_KEY_ENTER, 0, 0) && mc.screen == null,
                    "Sponsor cap editor did not commit");
            paymentStage = PaymentStage.CONFIRM;
        } else {
            require(paymentStage == PaymentStage.CREDENTIAL_WAIT, "Unexpected credential editor stage");
            for (char character : SYNTHETIC_DEEPSEEK.toCharArray())
                require(mc.screen.charTyped(character, 0), "DeepSeek editor rejected the synthetic key");
            require(mc.screen.keyPressed(GLFW.GLFW_KEY_ENTER, 0, 0) && mc.screen == null,
                    "DeepSeek editor did not commit");
        }
        paymentInput = false;
    }

    private static void seedDeepSeekSite() {
        VisionSites.ensureDefaults();
        require(VisionSites.applyEdit("deepseek", SYNTHETIC_DEEPSEEK,
                        "https://api.deepseek.com/chat/completions"),
                "Could not seed the synthetic official DeepSeek site");
    }

    private void seedAskHistory(Minecraft mc) {
        String player = mc.player.getUUID().toString();
        String world = AskAiConversationStore.currentWorldKey();
        String scope = "group:" + seed.member().id();
        var store = AskAiConversationStore.clientStore();
        var existing = store.load(player, world, scope);
        if (existing.isEmpty() || !SEEDED_TURN.equals(existing.getLast())) {
            require(store.append(player, world, scope, SEEDED_TURN) != null,
                    "Could not seed the scoped Ask AI conversation");
        }
    }

    private boolean askFlow(Minecraft mc, IPhonePage top) throws ReflectiveOperationException {
        switch (askStage) {
            case 0 -> {
                if (!(top instanceof AskAiPage page)) return false;
                String groupId = field(page, "groupId", String.class);
                require(seed.member().id().toString().equals(groupId),
                        "Ask AI is not scoped to the active group");
                require(method(page.getClass(), "title").invoke(page)
                                .equals(PhoneText.tr("gui.huhutalk.app.ask_ai")),
                        "Ask AI page title changed");
                require(!page.messages().isEmpty() && SEEDED_TURN.equals(page.latestTurn()),
                        "Seeded Ask AI history was not scoped to the active group");
                capture(page, SHOTS.get(7), Map.of("group", seed.member().id(), "groupId", groupId,
                        "messages", page.messages()));
                askStage = 1;
            }
            case 1 -> {
                if (!(top instanceof PhonePage page) || !page.getClass().getSimpleName().equals("AskAiPage"))
                    return false;
                clickAskComposer(page);
                require(mc.screen instanceof PhoneTextCaptureScreen, "Ask AI composer did not open for editing");
                askStage = 2;
            }
            case 2 -> {
                require(mc.screen instanceof PhoneTextCaptureScreen, "Ask AI composer editor closed unexpectedly");
                for (char character : ASK_DRAFT.toCharArray())
                    require(mc.screen.charTyped(character, 0), "Ask AI composer rejected draft input");
                require(mc.screen.keyPressed(GLFW.GLFW_KEY_ENTER, 0, 0) && mc.screen == null,
                        "Ask AI draft Enter did not confirm the keyboard");
                if (!(top instanceof AskAiPage page)) return false;
                var composer = field(page, "composer", PhoneTextArea.class);
                require(ASK_DRAFT.equals(composer.value()), "Ask AI draft was not preserved in the composer");
                require(SEEDED_TURN.equals(page.latestTurn()), "Typing a draft sent an Ask AI question");
                capture(top, "per-group-ask-draft", Map.of("group", seed.member().id(),
                        "draft", composer.value(), "messages", page.messages().size()));
                askStage = 3;
            }
            case 3 -> {
                if (top instanceof PhonePage page && page.getClass().getSimpleName().equals("AskAiPage")) {
                    back();
                    return false;
                }
                if (top instanceof GroupChatPage page && view(page, "SCHEDULING")) {
                    back();
                    return false;
                }
                var page = directory(top, seed.member());
                if (clickDirectory(page, "ask")) askStage = 4;
            }
            case 4 -> {
                if (!(top instanceof AskAiPage page)) return false;
                require(!page.messages().isEmpty() && SEEDED_TURN.equals(page.latestTurn()),
                        "Reopened Ask AI lost the scoped history");
                capture(top, "per-group-ask-history", Map.of("group", seed.member().id(),
                        "messages", page.messages()));
                askStage = 5;
            }
            case 5 -> {
                // The sponsor check already used the synthetic DeepSeek site. Stop both possible
                // external send paths before the desktop probes so they can only read locally.
                if (!externalSendsStopped) {
                    AskAiClient.setKey("");
                    require(VisionSites.applyEdit("deepseek", "", null),
                            "Could not clear the synthetic DeepSeek site");
                    require(!VisionSites.hasKey("deepseek"),
                            "Synthetic DeepSeek site still has an active key");
                    externalSendsStopped = true;
                }
                if (!(top instanceof AskAiPage page)
                        || !seed.member().id().toString().equals(field(page, "groupId", String.class))) {
                    return false;
                }
                if (desktopGroupRead == null) {
                    var server = mc.getSingleplayerServer();
                    UUID ownerId = mc.player.getUUID();
                    desktopGroupRead = CompletableFuture.supplyAsync(() -> {
                        var owner = server.getPlayerList().getPlayer(ownerId);
                        return new GroupProbe(read(owner, seed.a()).profile(), read(owner, seed.b()).profile());
                    }, server);
                }
                if (!desktopGroupRead.isDone()) return false;
                var general = new AskAiPage();
                PhoneOverlay.pushPage(general);
                field(general, "composer", PhoneTextArea.class).value(DESKTOP_GROUP_QUESTION);
                method(AskAiPage.class, "ask").invoke(general);
                askStage = 6;
            }
            case 6 -> {
                if (!(top instanceof AskAiPage page)) return false;
                if (!seed.a().id().toString().equals(field(page, "groupId", String.class))) {
                    String status = field(page, "status", String.class);
                    require(!status.startsWith("group_directory_")
                                    || "group_directory_reading".equals(status),
                            "Desktop group Ask did not enter Fixture A: " + status);
                    return false;
                }
                if (desktopGroupRead == null || !desktopGroupRead.isDone()) return false;
                String facts = field(page, "liveSettings", String.class);
                if (facts.isBlank()) {
                    String status = field(page, "status", String.class);
                    require(status.isEmpty() || "waiting".equals(status) || "no_key".equals(status),
                            "Desktop group Ask read failed: " + status);
                    return false;
                }
                var probe = desktopGroupRead.join();
                require(!probe.actual().equals(probe.other()),
                        "Fixture A and Fixture B have identical text profiles");
                require(facts.contains(groupFact("participants", probe.actual().participants())),
                        "Desktop group Ask did not report the actual participants");
                require(facts.contains(groupFact("replies", probe.actual().repliesPerParticipant())),
                        "Desktop group Ask did not report the actual reply count");
                if (probe.actual().participants() != probe.other().participants()) {
                    require(!facts.contains(groupFact("participants", probe.other().participants())),
                            "Desktop group Ask included Fixture B facts");
                }
                capture(page, "per-group-ask-desktop-group", Map.of("group", seed.a().id(),
                        "groupId", field(page, "groupId", String.class),
                        "actual", probe.actual(), "otherGroup", seed.b().id(),
                        "liveSettings", facts));
                askStage = 7;
            }
            case 7 -> {
                if (!(top instanceof AskAiPage scoped)) return false;
                require(seed.a().id().toString().equals(field(scoped, "groupId", String.class)),
                        "Desktop group Ask page is not scoped to Fixture A");
                back();
                if (!(PhoneOverlay.getCurrentPage() instanceof AskAiPage root)) return false;
                require(field(root, "groupId", String.class).isEmpty()
                                && field(root, "maidId", String.class).isEmpty(),
                        "General Ask root was not restored");
                back();
                if (!(PhoneOverlay.getCurrentPage() instanceof AskAiPage restored)) return false;
                require(seed.member().id().toString().equals(field(restored, "groupId", String.class)),
                        "Original member Ask page was not restored");
                askStage = 8;
            }
            case 8 -> {
                if (desktopMaidRead == null) {
                    var server = mc.getSingleplayerServer();
                    UUID ownerId = mc.player.getUUID();
                    String maidId = maid.id().toString();
                    desktopMaidRead = CompletableFuture.supplyAsync(() -> {
                        var owner = server.getPlayerList().getPlayer(ownerId);
                        var entry = MaidContactBook.get(server).getEntry(maidId);
                        require(entry != null && entry.getName() != null && !entry.getName().isBlank(),
                                "Fixture maid is missing from the owned contact book");
                        require(owner.getUUID().toString().equals(entry.getOwnerUuid()),
                                "Fixture maid is not owned by the local player");
                        VoiceSettingsService.setMaidSettings(owner, maidId, FIXTURE_VOICE, null);
                        var snapshot = VoiceSettingsService.snapshot(owner, maidId);
                        require(snapshot.canEditMaid() && FIXTURE_VOICE.equals(snapshot.effectiveVoiceId()),
                                "Seeded maid voice was not readable as the effective voice");
                        return new MaidProbe(entry.getName(), snapshot.effectiveVoiceId());
                    }, server);
                    return false;
                }
                if (!desktopMaidRead.isDone()) return false;
                desktopMaidProbe = desktopMaidRead.join();
                var general = new AskAiPage();
                PhoneOverlay.pushPage(general);
                field(general, "composer", PhoneTextArea.class)
                        .value(DESKTOP_MAID_QUESTION.formatted(desktopMaidProbe.bookName()));
                method(AskAiPage.class, "ask").invoke(general);
                askStage = 9;
            }
            case 9 -> {
                if (!(top instanceof AskAiPage page)) return false;
                String maidId = field(page, "maidId", String.class);
                if (!maid.id().toString().equals(maidId)) {
                    String status = field(page, "status", String.class);
                    require(!status.startsWith("maid_directory_")
                                    || "maid_directory_reading".equals(status),
                            "Desktop maid Ask did not enter the fixture maid: " + status);
                    return false;
                }
                require(desktopMaidProbe != null, "Maid desktop probe was not prepared");
                String expected = PhoneText.tr("gui.huhutalk.ask_ai.maid_voice_fact.effective",
                        desktopMaidProbe.voice());
                String facts = field(page, "liveSettings", String.class);
                if (!facts.contains(expected)) {
                    String status = field(page, "status", String.class);
                    require(!status.startsWith("maid_voice_read_") && !status.startsWith("maid_read_"),
                            "Desktop maid Ask read failed: " + status);
                    return false;
                }
                require(FIXTURE_VOICE.equals(desktopMaidProbe.voice()),
                        "Actual maid voice is not the seeded fixture voice");
                capture(page, "per-group-ask-desktop-maid", Map.of("maid", maid.id(),
                        "maidId", maidId, "bookName", desktopMaidProbe.bookName(),
                        "voice", desktopMaidProbe.voice(), "liveSettings", facts));
                askStage = 10;
            }
            case 10 -> {
                if (!(top instanceof AskAiPage scoped)) return false;
                require(maid.id().toString().equals(field(scoped, "maidId", String.class)),
                        "Desktop maid Ask page is not scoped to the fixture maid");
                back();
                if (!(PhoneOverlay.getCurrentPage() instanceof AskAiPage root)) return false;
                require(field(root, "maidId", String.class).isEmpty()
                                && field(root, "groupId", String.class).isEmpty(),
                        "General Ask root was not restored");
                back();
                if (!(PhoneOverlay.getCurrentPage() instanceof AskAiPage restored)) return false;
                require(seed.member().id().toString().equals(field(restored, "groupId", String.class)),
                        "Original member Ask page was not restored");
                askStage = 11;
            }
            default -> {
                return true;
            }
        }
        return false;
    }

    private static String groupFact(String field, Object value) {
        return PhoneText.tr("gui.huhutalk.ask_ai.group_fact." + field, value);
    }

    private void clickAskComposer(PhonePage page) throws ReflectiveOperationException {
        int view = layout(page, "contentViewHeight");
        int composerHeight = (int) method(page.getClass(), "composerHeight").invoke(page);
        int localY = PhoneOverlay.getStatusBarHeight() + layout(page, "contentTop")
                + view + composerHeight / 2;
        clickLocal(width() / 2, localY);
    }

    private PhonePage sponsorPage(IPhonePage top) throws ReflectiveOperationException {
        require(top instanceof PhonePage && top.getClass().getSimpleName().equals("GroupDialoguePaymentPage"),
                "Sponsor page missing");
        require(seed.a().id().equals(field(top, "group", UUID.class)),
                "Sponsor page bound to the wrong group");
        return (PhonePage) top;
    }

    private boolean ownerPayment(Minecraft mc, IPhonePage top) throws ReflectiveOperationException {
        var page = sponsorPage(top);
        switch (paymentStage) {
            case ROWS -> {
                var receipt = field(page, "state", Receipt.class);
                var personal = field(page, "personalState", Receipt.class);
                if (receipt == null || personal == null || personal.llm() == null) return false;
                require(receipt.result() == Result.OK && receipt.token() != null && receipt.sponsor() != null,
                        "Sponsor page did not read an authenticated group receipt");
                CredentialStatus llm = personal.llm();
                require(llm.present() && llm.inherited() && "deepseek-llm".equals(llm.provider()),
                        "DeepSeek credential was not inherited from the synthetic official site");
                var llmRow = paymentRow(page, PhoneText.tr(PAYMENT + "llm_label"));
                require(paymentRowEnabled(llmRow), "Inherited DeepSeek credential has no enabled action");
                var ttsRow = paymentRow(page, PhoneText.tr(PAYMENT + "tts_label"));
                require(paymentRowEnabled(ttsRow) || !paymentValue(ttsRow).isBlank(),
                        "TTS row is neither actionable nor showing a status");
                var sponsorRow = paymentRow(page, PhoneText.tr(PAYMENT + "this_group_sponsor"));
                var capRow = paymentRow(page, PhoneText.tr(PAYMENT + "this_group_cap"));
                require(paymentRowEnabled(sponsorRow) && paymentRowEnabled(capRow),
                        "Group sponsor permission did not enable both sponsor actions");
                capture(page, SHOTS.get(11), Map.of("group", seed.a().id(), "llm", llm,
                        "tts", String.valueOf(personal.tts()), "sponsor", String.valueOf(receipt.sponsor()),
                        "llmLabel", PhoneText.tr(PAYMENT + "llm_label"),
                        "ttsLabel", PhoneText.tr(PAYMENT + "tts_label"),
                        "sponsorLabel", PhoneText.tr(PAYMENT + "this_group_sponsor"),
                        "capLabel", PhoneText.tr(PAYMENT + "this_group_cap")));
                paymentStage = PaymentStage.CREDENTIAL;
            }
            case CREDENTIAL -> {
                if (!clickPaymentRow(page, PhoneText.tr(PAYMENT + "llm_label"))) return false;
                require(mc.screen instanceof PhoneTextCaptureScreen, "DeepSeek credential editor did not open");
                paymentCredentialVersion = field(page, "personalState", Receipt.class).llm().version();
                paymentInput = true;
                paymentStage = PaymentStage.CREDENTIAL_WAIT;
            }
            case CREDENTIAL_WAIT -> {
                var personal = field(page, "personalState", Receipt.class);
                if (personal == null || personal.llm() == null
                        || personal.llm().version() == paymentCredentialVersion) return false;
                require(personal.llm().present() && !personal.llm().inherited()
                                && "deepseek-llm".equals(personal.llm().provider()),
                        "Synthetic DeepSeek credential edit was not stored");
                capture(page, "per-group-payment-credential", Map.of("group", seed.a().id(),
                        "provider", personal.llm().provider(), "version", personal.llm().version()));
                paymentStage = PaymentStage.CAP;
            }
            case CAP -> {
                if (!(boolean) method(page.getClass(), "ready").invoke(page)) return false;
                if (clickPaymentRow(page, PhoneText.tr(PAYMENT + "this_group_cap")))
                    paymentStage = PaymentStage.ENTER_LIMIT;
            }
            case ENTER_LIMIT -> {
                if (clickPaymentRow(page, PhoneText.tr(PAYMENT + "enter_limit"))) {
                    require(mc.screen instanceof PhoneTextCaptureScreen, "Sponsor cap editor did not open");
                    paymentInput = true;
                }
            }
            case CONFIRM -> {
                if (mc.screen != null) return false;
                String label = PhoneText.tr(PAYMENT + "confirm_cap", PhoneText.tr(PAYMENT + "count", 3));
                if (clickPaymentRow(page, label)) {
                    paymentSponsorVersion = field(page, "state", Receipt.class).sponsor().version();
                    paymentStage = PaymentStage.ENABLED;
                }
            }
            case ENABLED -> {
                var receipt = field(page, "state", Receipt.class);
                if (receipt == null || receipt.sponsor() == null
                        || receipt.sponsor().version() == paymentSponsorVersion) return false;
                require(receipt.result() == Result.OK && receipt.sponsor().enabled()
                                && receipt.sponsor().dailyLimit() == 3,
                        "Sponsor cap did not enable the group with the entered limit");
                capture(page, "per-group-payment-enabled", Map.of("group", seed.a().id(),
                        "sponsor", receipt.sponsor(),
                        "personal", field(page, "personalState", Receipt.class)));
                paymentStage = PaymentStage.DONE;
            }
            case DONE -> {
                back();
                directory(PhoneOverlay.getCurrentPage(), seed.a());
                return true;
            }
        }
        return false;
    }

    private static List<?> paymentRows(PhonePage page) throws ReflectiveOperationException {
        var layout = method(page.getClass(), "sponsorLayout").invoke(page);
        return (List<?>) method(layout.getClass(), "rows").invoke(layout);
    }

    private static Object paymentRow(PhonePage page, String label) throws ReflectiveOperationException {
        for (Object row : paymentRows(page)) {
            if (field(row, "label", Supplier.class).get().equals(label)) return row;
        }
        throw new IllegalStateException("Payment page is missing row " + label);
    }

    private static boolean paymentRowEnabled(Object row) throws ReflectiveOperationException {
        return (boolean) method(row.getClass(), "enabled").invoke(row)
                && method(row.getClass(), "action").invoke(row) != null;
    }

    private static String paymentValue(Object row) throws ReflectiveOperationException {
        Supplier<String> value = field(row, "value", Supplier.class);
        return value == null ? "" : value.get();
    }

    private static boolean clickPaymentRow(PhonePage page, String label) throws ReflectiveOperationException {
        var row = paymentRow(page, label);
        require(paymentRowEnabled(row), "Payment row is not actionable: " + label);
        int y = layout(row, "y") + layout(row, "height") / 2;
        int viewport = layout(page, "contentViewHeight");
        if (y >= 0 && y < viewport) {
            clickContent(page, width() / 2, y);
            return true;
        }
        int before = layout(page, "scrollOffset");
        scroll(page, 0, viewport, y < 0 ? 1 : -1);
        require(layout(page, "scrollOffset") != before, "Unable to bring payment row into view: " + label);
        return false;
    }

    private PhonePage sharing(IPhonePage top) throws ReflectiveOperationException {
        require(top instanceof PhonePage && top.getClass().getSimpleName().equals("GroupMediaOutletPage"),
                "Sharing route missing");
        require(field(top, "group", UUID.class).equals(seed.a().id()), "Sharing page bound to the wrong group");
        return (PhonePage) top;
    }

    private PhonePage outing(IPhonePage top) throws ReflectiveOperationException {
        require(top instanceof PhonePage && top.getClass().getSimpleName().equals("GroupOutingPage"),
                "Outing route missing");
        require(field(top, "group", Group.class).id().equals(seed.a().id()), "Outing page bound to the wrong group");
        return (PhonePage) top;
    }

    private static Object row(GroupChatPage page, String key) throws ReflectiveOperationException {
        return rowWithLabel(page, "schedulingFormLayout", PhoneText.tr(PREFIX + key));
    }

    private static Object rowWithLabel(GroupChatPage page, String label) throws ReflectiveOperationException {
        return rowWithLabel(page, "schedulingFormLayout", label);
    }

    private static Object rowWithLabel(PhonePage page, String layoutMethod, String label)
            throws ReflectiveOperationException {
        var layout = method(page.getClass(), layoutMethod).invoke(page);
        for (Object row : (List<?>) method(layout.getClass(), "rows").invoke(layout)) {
            if (field(row, "label", Supplier.class).get().equals(label)) return row;
        }
        throw new IllegalStateException("Missing row " + label);
    }

    private static boolean openDropdown(GroupChatPage page, String key) throws ReflectiveOperationException {
        var menu = field(row(page, key), "widget", PhoneDropdown.class);
        if (!clickVisible(page, menu.x() + menu.width() / 2, menu.y() + menu.height() / 2)) return false;
        menu.finishExpansion();
        return true;
    }

    private static boolean pickDropdown(GroupChatPage page, String key, int index) throws ReflectiveOperationException {
        var menu = field(row(page, key), "widget", PhoneDropdown.class);
        int y = menu.y() + menu.height() + index * menu.rowHeight() + menu.rowHeight() / 2;
        return clickVisible(page, menu.x() + menu.width() / 2, y);
    }

    private static boolean clickToggle(GroupChatPage page, String label) throws ReflectiveOperationException {
        var sw = field(rowWithLabel(page, label), "widget", PhoneSwitch.class);
        return clickVisible(page, sw.x() + sw.width() / 2, sw.y() + sw.height() / 2);
    }

    private static Member member(Group group, Actor actor) {
        return group.members().stream().filter(member -> member.actor().equals(actor)).findFirst()
                .orElseThrow(() -> new IllegalStateException("Missing group member " + actor));
    }

    private static String rosterLabel(Snapshot snapshot, Member member) {
        String key = snapshot.eligible().contains(member.actor().id())
                ? "ordinary_page.eligible" : "ordinary_page.ineligible";
        return PhoneText.tr(PREFIX + key, member.name());
    }

    private static Set<UUID> ordinaryDraft(GroupChatPage page) throws ReflectiveOperationException {
        return field(page, "ordinarySelected", Set.class);
    }

    private static Set<UUID> idleDraft(GroupChatPage page) throws ReflectiveOperationException {
        return field(page, "idleRosterSelected", Set.class);
    }

    private static boolean switchValue(GroupChatPage page, String label) throws ReflectiveOperationException {
        var sw = field(rowWithLabel(page, label), "widget", PhoneSwitch.class);
        require(sw != null, "Missing roster switch: " + label);
        return sw.value();
    }

    private static boolean clickNumber(GroupChatPage page, String key) throws ReflectiveOperationException {
        var widget = field(row(page, key), "widget", PhoneStepper.class);
        require(widget != null && widget.enabled(), "Missing enabled numeric stepper: " + key);
        return clickVisible(page, widget.x() + widget.width() / 2, widget.y() + widget.height() / 4);
    }

    private static boolean clickAction(GroupChatPage page, String key) throws ReflectiveOperationException {
        return clickAction(page, "schedulingFormLayout", PhoneText.tr(PREFIX + key));
    }

    private static boolean clickAction(PhonePage page, String layoutMethod, String label)
            throws ReflectiveOperationException {
        var formLayout = method(page.getClass(), layoutMethod).invoke(page);
        for (Object row : (List<?>) method(formLayout.getClass(), "rows").invoke(formLayout)) {
            if (field(row, "label", Supplier.class).get().equals(label)
                    && (boolean) method(row.getClass(), "enabled").invoke(row)) {
                return clickVisible(page, layout(row, "actionX") + layout(row, "actionWidth") / 2,
                        layout(row, "actionY") + layout(row, "actionHeight") / 2);
            }
        }
        throw new IllegalStateException("Missing enabled action: " + label);
    }

    private static boolean clickLastAction(PhonePage page, String label) throws ReflectiveOperationException {
        var formLayout = method(page.getClass(), "schedulingFormLayout").invoke(page);
        Object target = null;
        for (Object row : (List<?>) method(formLayout.getClass(), "rows").invoke(formLayout)) {
            if (field(row, "label", Supplier.class).get().equals(label)
                    && (boolean) method(row.getClass(), "enabled").invoke(row)) target = row;
        }
        require(target != null, "Missing enabled action: " + label);
        return clickVisible(page, layout(target, "actionX") + layout(target, "actionWidth") / 2,
                layout(target, "actionY") + layout(target, "actionHeight") / 2);
    }

    private static boolean clickVisible(PhonePage page, int x, int y) throws ReflectiveOperationException {
        int viewport = layout(page, "contentViewHeight");
        if (y >= 0 && y < viewport) {
            clickContent(page, x, y);
            return true;
        }
        int before = layout(page, "scrollOffset");
        scroll(page, 0, viewport, y < 0 ? 1 : -1);
        require(layout(page, "scrollOffset") != before, "Unable to bring row into view at " + y);
        return false;
    }
}
