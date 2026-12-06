package com.huhutalk.debug;

import static com.huhutalk.debug.GroupPhoneUiAcceptanceDriver.click;
import static com.huhutalk.debug.GroupPhoneUiAcceptanceDriver.clickGroupSetting;
import static com.huhutalk.debug.GroupPhoneUiAcceptanceDriver.clickSchedulingRow;
import static com.huhutalk.debug.GroupPhoneUiAcceptanceDriver.field;
import static com.huhutalk.debug.GroupPhoneUiAcceptanceDriver.layout;
import static com.huhutalk.debug.GroupPhoneUiAcceptanceDriver.method;
import static com.huhutalk.debug.GroupPhoneUiAcceptanceDriver.positionScheduling;
import static com.huhutalk.debug.GroupPhoneUiAcceptanceDriver.width;

import com.huhutalk.common.chat.GroupChat.Group;
import com.huhutalk.network.GroupAutonomyPayloads.HistoryProfile;
import com.huhutalk.network.GroupAutonomyPayloads.HistoryRequest;
import com.huhutalk.network.GroupAutonomyPayloads.HistorySnapshot;
import com.huhutalk.phone.IPhonePage;
import com.huhutalk.phone.PhoneOverlay;
import com.huhutalk.phone.pages.GroupChatPage;
import com.huhutalk.phone.pages.GroupOutingPage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;

final class GroupDialogueHistoryPhone {
    static final String CHECK = "group-history-advanced-phone";
    static final String DEFAULTS = "group-history-advanced-defaults.png";
    static final String CONTROLS = "group-history-advanced-controls.png";
    static final String CAPACITY = "group-history-advanced-capacity.png";
    static final HistoryProfile TARGET = new HistoryProfile(2048, 33);
    private enum Step { OPEN, CHAT, SETTINGS, MANAGE, SCHEDULING, RECENT, APPLY, CONFIRM, CAPACITY, REOPEN, READBACK, DONE }

    private Step step = Step.OPEN;
    private IPhonePage drawnPage;
    private GroupChatPage chat;
    private GroupChatPage scheduling;
    private HistorySnapshot original, accepted;
    private HistoryRequest save;
    private boolean defaultsCaptured;
    private final Map<String, Object> evidence = new LinkedHashMap<>();

    void observeDraw() {
        if (PhoneOverlay.isFloatingScreen() && !PhoneOverlay.hasActiveAnimation())
            drawnPage = PhoneOverlay.getCurrentPage();
    }

    boolean tick(Group group) throws IOException {
        try {
            return tickPhone(group);
        } catch (ReflectiveOperationException failure) {
            throw new IllegalStateException("Cannot exercise the real advanced history screen", failure);
        }
    }

    private boolean tickPhone(Group group) throws IOException, ReflectiveOperationException {
        if (step == Step.DONE) return true;
        if (!PhoneOverlay.isVisible()) {
            PhoneOverlay.toggle();
            return false;
        }
        if (!PhoneOverlay.isOperatingPhone() || PhoneOverlay.hasActiveAnimation()) return false;
        var current = PhoneOverlay.getCurrentPage();
        if (current != drawnPage) return false;

        switch (step) {
            case OPEN -> {
                chat = (GroupChatPage) method(GroupChatPage.class, "chat", Group.class).invoke(null, group);
                PhoneOverlay.pushPage(chat);
                advance(Step.CHAT);
            }
            case CHAT -> {
                require(current == chat, "The actual group chat did not open");
                click(width() - layout(chat, "rowHeight") / 2, layout(chat, "topBarHeight") / 2);
                advance(Step.SETTINGS);
            }
            case SETTINGS -> {
                if (!(current instanceof GroupChatPage page) || !view(page, "MEMBERS")
                        || !clickGroupSetting(page, "manage")) return false;
                advance(Step.MANAGE);
            }
            case MANAGE -> {
                if (!(current instanceof GroupChatPage page)
                        || !"MANAGE".equals(field(page, "settingsView", Enum.class).name())
                        || !clickGroupSetting(page, "scheduling")) return false;
                advance(Step.SCHEDULING);
            }
            case SCHEDULING -> {
                if (!(current instanceof GroupChatPage page) || !view(page, "SCHEDULING") || !canEdit(page)) return false;
                scheduling = page;
                original = read(page);
                require(original.profile().equals(new HistoryProfile(0, 32)), "Wrong actual default history settings");
                require(group.id().equals(field(page, "group", Group.class).id()), "Wrong default group");
                if (!defaultsCaptured) {
                    capture(DEFAULTS);
                    defaultsCaptured = true;
                }
                if (!clickHistoryRow(7, plusX())) return false;
                require(draft().equals(new HistoryProfile(TARGET.compressionTokens(), 32)),
                        "Threshold step did not set the draft");
                evidence.put("default", original);
                advance(Step.RECENT);
            }
            case RECENT -> {
                if (!clickHistoryRow(9, plusX())) return false;
                require(draft().equals(TARGET), "Recent retention step did not set the draft");
                advance(Step.APPLY);
            }
            case APPLY -> {
                if (!clickHistoryRow(10, width() / 2)) return false;
                save = field(scheduling, "pendingHistory", HistoryRequest.class);
                require(save != null && save.group().equals(group.id()) && save.expectedVersion() == original.version()
                        && TARGET.equals(save.next()), "Real history apply sent a different request");
                evidence.put("save", save);
                advance(Step.CONFIRM);
            }
            case CONFIRM -> {
                if (!canEdit(scheduling)) return false;
                accepted = read(scheduling);
                require(accepted.version() == original.version() + 1 && accepted.profile().equals(TARGET),
                        "Versioned history save was not reflected in the actual phone");
                evidence.put("clientReadback", accepted);
                capture(CONTROLS);
                advance(Step.CAPACITY);
            }
            case CAPACITY -> {
                if (!positionScheduling(scheduling, 0)) {
                    drawnPage = null;
                    return false;
                }
                capture(CAPACITY);
                PhoneOverlay.popPage();
                advance(Step.REOPEN);
            }
            case REOPEN -> {
                if (!(current instanceof GroupChatPage page)
                        || !"MANAGE".equals(field(page, "settingsView", Enum.class).name())
                        || !clickGroupSetting(page, "scheduling")) return false;
                advance(Step.READBACK);
            }
            case READBACK -> {
                if (!(current instanceof GroupChatPage page) || !view(page, "SCHEDULING") || !canEdit(page)) return false;
                require(page != scheduling && group.id().equals(field(page, "group", Group.class).id())
                        && accepted.equals(read(page)), "Reopened phone did not read the saved group and version");
                evidence.put("reopenedPhone", read(page));
                advance(Step.DONE);
            }
            case DONE -> { }
        }
        return step == Step.DONE;
    }

    HistorySnapshot accepted() { return accepted; }
    Map<String, Object> evidence() { return Map.copyOf(evidence); }

    private void advance(Step next) {
        step = next;
        drawnPage = null;
    }

    private boolean clickHistoryRow(int row, int x) throws ReflectiveOperationException {
        boolean outingVisible = Boolean.TRUE.equals(method(GroupOutingPage.class, "available").invoke(null));
        return clickSchedulingRow(scheduling, row + (outingVisible ? 1 : 0), x);
    }

    private int plusX() throws ReflectiveOperationException {
        return width() - layout(scheduling, "pad") - layout(scheduling, "textStepperWidth") / 2;
    }

    private HistoryProfile draft() throws ReflectiveOperationException {
        return field(scheduling, "historyDraft", HistoryProfile.class);
    }

    private static HistorySnapshot read(GroupChatPage page) throws ReflectiveOperationException {
        return field(page, "historySnapshot", HistorySnapshot.class);
    }

    private static boolean canEdit(GroupChatPage page) throws ReflectiveOperationException {
        return Boolean.TRUE.equals(method(GroupChatPage.class, "canEditHistory").invoke(page));
    }

    private static boolean view(GroupChatPage page, String expected) throws ReflectiveOperationException {
        return expected.equals(field(page, "view", Enum.class).name());
    }

    private static void capture(String file) throws IOException {
        var mc = Minecraft.getInstance();
        var path = Path.of(System.getProperty("huhutalk.acceptanceOutput")).resolve(file);
        Files.createDirectories(path.getParent());
        try (var image = Screenshot.takeScreenshot(mc.getMainRenderTarget())) {
            require(image != null, "The advanced history screen did not render");
            image.writeToFile(path);
            require(Files.size(path) > 0, "Advanced history frame is empty");
        }
    }

    private static void require(boolean condition, String detail) {
        if (!condition) throw new IllegalStateException(detail);
    }
}

