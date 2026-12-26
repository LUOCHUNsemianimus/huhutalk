package com.huhutalk.phone.pages;

import com.huhutalk.api.phone.ui.PhonePage;
import com.huhutalk.client.assist.AskAiClient;
import com.huhutalk.client.social.SocialSettingsClient.Session;
import java.util.Objects;
import static com.huhutalk.phone.pages.SettingsGuide.*;
import com.huhutalk.api.phone.ui.PhoneText;
import com.huhutalk.client.chat.GroupInboxClient;
import com.huhutalk.integration.maid.MaidModPresence;
import com.huhutalk.phone.PhoneOverlay;
import net.minecraft.client.gui.GuiGraphics;
import org.lwjgl.glfw.GLFW;

import java.util.ArrayList;
import java.util.List;

import static com.huhutalk.phone.pages.SpaceSettingsLayout.*;

final class SettingsGuidePage extends PhonePage {
    private record Destination(String title, String value, String reason, Runnable open) {
        Destination(String title, String reason, Runnable open) {
            this(title, "", reason, open);
        }

        Row row() {
            if (open == null) return note(title);
            if (!reason.isEmpty()) return control(title, reason, null).enabled(false);
            return nav(title, () -> value, open);
        }
    }

    static void search(String query) {
        var current = PhoneOverlay.getCurrentPage();
        net.minecraft.client.Minecraft.getInstance().setScreen(new SettingsSearchScreen(query, text -> {
            if (PhoneOverlay.getCurrentPage() == current) PhoneOverlay.pushPage(new SettingsGuidePage(text));
        }));
    }

    static void open(SettingsGuide item) {
        if (!reason(item).isEmpty()) return;
        switch (item) {
            case AUTONOMY -> AutonomyPage.open(com.huhutalk.core.social.AutonomyService.WORLD);
            case BUTTONS -> PhoneOverlay.pushPage(new SettingsGuidePage());
            case GROUP -> GroupChatPage.openSchedulingPicker();
            case BUDGET, PAYER -> PhoneOverlay.pushPage(new SettingsGuidePage(item));
            case PERSONAL -> GroupDialoguePaymentPage.open(null);
            case WORLD -> PhoneOverlay.pushPage(new SocialSettingsPage(SocialSettingsPage.Scope.WORLD));
            case OWNER -> PhoneOverlay.pushPage(new SocialSettingsPage(SocialSettingsPage.Scope.OWNER));
            case MAID -> PhoneOverlay.pushPage(new MaidSocialSettingsPickerPage());
            case PRIVACY -> SpacePrivacySettingsPage.open();
            case SPACE -> SpaceParticipationSettingsPage.open();
            case VISION -> PhoneOverlay.pushPage(new VisionModelSettingsPage());
            case VOICE -> PhoneOverlay.pushPage(new VoicePlatformSettingsPage());
            case AI -> PhoneOverlay.pushPage(new AskAiPage());
            case DESKTOP -> PhoneOverlay.pushPage(new DesktopIconPage());
            case INK, ASPECT, SIZE, FONT, LIGHT -> PhoneOverlay.pushPage(new DisplayRenderSettingsPage());
            default -> PhoneOverlay.pushPage(new SettingsPage(item));
        }
    }

    private final List<String> notes;
    private final String query;
    private SettingsGuide groupItem;
    private net.minecraft.client.multiplayer.ClientPacketListener groupConnection;
    private List<?> groupRows;
    private String groupReason;

    private SettingsGuidePage() {
        query = "";
        notes = List.of(tr("approveHelp"), tr("groupHelp"), tr("limitHelp"), tr("pauseHelp"), tr("sourceHelp"));
        destinations = List.of(new Destination(SettingsGuide.tr("search"), "", () -> search("")));
    }

    private SettingsGuidePage(SettingsGuide item) {
        groupItem = item;
        groupConnection = net.minecraft.client.Minecraft.getInstance().getConnection();
        query = "";
        notes = switch (item) {
            case GROUP -> List.of(SettingsGuide.tr("groupHelp"));
            case BUDGET -> List.of(SettingsGuide.tr("limitHelp"));
            case PAYER -> List.of(SettingsGuide.tr("pauseHelp"));
            case AUTONOMY -> List.of();
            default -> throw new IllegalArgumentException();
        };
        if (reason(SettingsGuide.GROUP).isEmpty()) GroupInboxClient.refresh();
        updateGroups();
    }

    static SettingsGuidePage autonomyGroups() {
        return new SettingsGuidePage(SettingsGuide.AUTONOMY);
    }

    static SettingsGuidePage sensitive(SettingsGuide item) {
        return switch (item) {
            case GROUP, BUDGET, PAYER -> new SettingsGuidePage(item);
            case WORLD -> new SettingsGuidePage(item.key(), "", true);
            default -> new SettingsGuidePage(item.key());
        };
    }

    private void updateGroups() {
        if (groupItem == null) return;
        var connection = net.minecraft.client.Minecraft.getInstance().getConnection();
        String unavailable = groupReason(connection);
        var groups = connection == groupConnection ? GroupInboxClient.rows() : List.<com.huhutalk.network.GroupChatPayloads.Summary>of();
        if (groups.equals(groupRows) && unavailable.equals(groupReason)) return;
        groupRows = groups;
        groupReason = unavailable;
        var results = new java.util.ArrayList<Destination>();
        results.add(new Destination(PhoneText.tr("gui.huhutalk.group_chat.refresh"), unavailable, GroupInboxClient::refresh));
        if (unavailable.isEmpty()) {
            results.add(new Destination(SettingsGuide.tr("open_inbox"), "", () -> PhoneOverlay.pushPage(GroupChatPage.inbox())));
        }
        if (groups.isEmpty()) results.add(new Destination(SettingsGuide.tr("nogroups"), "", null));
        for (var row : groups) {
            var group = row.group();
            results.add(new Destination(group.name(), unavailable, () -> {
                switch (groupItem) {
                    case AUTONOMY -> {
                        if (reason(SettingsGuide.AUTONOMY).isEmpty()) AutonomyPage.open(group.id());
                    }
                    case GROUP -> GroupChatPage.openMembers(group);
                    case BUDGET -> PhoneOverlay.pushPage(new GroupBudgetPage(group.id()));
                    case PAYER -> GroupDialoguePaymentPage.open(group.id());
                    default -> throw new IllegalArgumentException();
                }
            }));
        }
        destinations = List.copyOf(results);
    }

    private String groupReason(net.minecraft.client.multiplayer.ClientPacketListener connection) {
        if (connection != groupConnection) return SettingsGuide.tr("offline");
        if (groupItem == SettingsGuide.AUTONOMY && !reason(SettingsGuide.GROUP).isEmpty())
            return reason(SettingsGuide.GROUP);
        return reason(groupItem);
    }

    private static Row shortcut(SettingsGuide item, String label) {
        String disabled = reason(item);
        if (!disabled.isEmpty()) return control(label, disabled, null).enabled(false);
        return nav(label, () -> {
            var value = item.read();
            return value == null ? "" : item.format(value);
        }, () -> open(item));
    }

    static List<Group> home() {
        List<Group> groups = new ArrayList<>();
        groups.add(group("",List.of(nav(tr("search"), () -> tr("find"), () -> search("")),
                nav(tr("help"), () -> tr("ask"), () -> PhoneOverlay.pushPage(new SettingsGuidePage("")))),List.of()));
        var issues = new ArrayList<Row>();
        if (DND.read() == 1) issues.add(shortcut(DND,tr("quiet")));
        if (LIGHT.read() < 15) issues.add(shortcut(LIGHT,tr("dim")));
        if (!AskAiClient.hasKey() && !(MaidModPresence.isLoaded() && AskAiClient.canUseLocalSite()))
            issues.add(shortcut(AI,tr("missing")));
        if (MaidModPresence.isLoaded() && com.huhutalk.client.settings.HuhuTalkClientSettings.getEffectiveVisionModel().isBlank())
            issues.add(shortcut(VISION,tr("novision")));
        if (!issues.isEmpty()) groups.add(group(tr("fix"),issues,List.of()));
        var common = new ArrayList<Row>();
        for (var item : List.of(GROUP,STYLE,DND,FPS,FONT)) common.add(shortcut(item,item.label()));
        groups.add(group(tr("common"),common,List.of()));
        return groups;
    }

    static String reason(SettingsGuide item) {
        if (!MaidModPresence.isLoaded() && switch (item) {
            case MAID, VISION, VOICE, WHISPER, IMMERSIVE, RESCUE, SUPPLY -> true;
            default -> false;
        }) return SettingsGuide.tr("needmaid");
        var listener = net.minecraft.client.Minecraft.getInstance().getConnection();
        if (item == SettingsGuide.AUTONOMY) {
            if (listener == null || !listener.getConnection().isConnected()) return SettingsGuide.tr("offline");
            return AutonomyClient.available() ? "" : SettingsGuide.tr("recheck");
        }
        if (switch (item) {
            case GROUP, BUDGET, PAYER, PERSONAL, WORLD, OWNER, MAID, SPACE, PRIVACY -> true;
            default -> false;
        }) {
            if (listener == null || !listener.getConnection().isConnected()) return SettingsGuide.tr("offline");
            if (!com.huhutalk.network.transport.PacketTransport.supports(listener.getConnection()))
                return SettingsGuide.tr("recheck");
        }
        if ((item == SettingsGuide.PAYER || item == SettingsGuide.PERSONAL)
                && !com.huhutalk.client.chat.GroupDialoguePaymentClient.secure(listener))
            return SettingsGuide.tr("recheck");
        return "";
    }

    private List<Destination> destinations;

    SettingsGuidePage(String search) {
        this(search, "");
    }

    SettingsGuidePage(String search, String note) {
        this(search, note, false);
    }

    private SettingsGuidePage(String search, String note, boolean worldQuota) {
        this.query = search;
        this.notes = note.isEmpty() ? List.of() : List.of(note);
        var results = new java.util.ArrayList<Destination>();
        results.add(new Destination(SettingsGuide.tr("search"), search, "", () -> search(search)));
        if (worldQuota) {
            results.add(new Destination(GroupBudgetPage.tr("world"), reason(SettingsGuide.WORLD), () -> {
                if (reason(SettingsGuide.WORLD).isEmpty())
                    PhoneOverlay.pushPage(new GroupBudgetPage(com.huhutalk.network.GroupBudgetPayloads.WORLD_ID));
            }));
        }
        for (var item : SettingsGuide.find(search)) {
            var value = item.read();
            boolean direct = item == BUTTONS || !search.isEmpty() && item == BUDGET;
            results.add(new Destination(item.label(), value == null ? "" : item.format(value),
                    direct ? reason(item) : "", () -> {
                        if (direct) open(item);
                        else PhoneOverlay.pushPage(detail(item));
                    }));
        }
        if (results.size() == 1) results.add(new Destination(SettingsGuide.tr("empty"), "", null));
        destinations = List.copyOf(results);
    }

    static String searchQuery(String text) {
        String question = text.strip();
        if (question.equals("设置指南") || question.equalsIgnoreCase("settings guide")) return "";
        if (question.startsWith("查找设置 ")) return question.substring("查找设置 ".length());
        String english = "find setting ";
        if (question.regionMatches(true, 0, english, 0, english.length())) {
            return question.substring(english.length());
        }
        return null;
    }

    private SettingsGuide detail;
    private Session session;
    private Integer original, proposal;
    private long expires;
    private String status = "";

    static SettingsGuidePage detail(SettingsGuide item) {
        var page = new SettingsGuidePage();
        page.detail = item;
        page.session = Session.current();
        return page;
    }

    @Override protected String title() { return tr(proposal == null ? "help" : "review"); }

    @Override public void onClose() { proposal = null; }

    private void preview(int value) {
        original = detail.read();
        if (original == null || !detail.valid(value)) status = "bad";
        else if (original == value) status = "same";
        else {
            proposal = value;
            status = "";
            expires = System.nanoTime() + 90_000_000_000L;
        }
        setScrollOffset(0);
        PhoneOverlay.requestRedraw();
    }

    private void authorize() {
        if (proposal == null || PhoneOverlay.getCurrentPage() != this) return;
        int next = proposal;
        proposal = null;
        if (System.nanoTime() - expires >= 0 || session == null || !session.equals(Session.current())
                || !reason(detail).isEmpty() || !Objects.equals(original, detail.read()) || !detail.valid(next)) {
            status = "expired";
        } else {
            detail.apply(next);
            status = Objects.equals(detail.read(), next) ? "done" : "recheck";
        }
        setScrollOffset(0);
        PhoneOverlay.requestRedraw();
    }

    private Layout detailLayout() {
        var groups = new ArrayList<Group>();
        var rows = new ArrayList<Row>();
        if (!status.isEmpty()) rows.add(note(tr(status)));
        rows.add(note(tr(detail.key() + ".help")));
        Integer current = detail.read();
        if (proposal != null) {
            rows.add(text(tr("before", detail.format(original))));
            String proposed = tr("after", detail.format(proposal));
            rows.add(ChatPage.modern() ? emphasis(proposed) : text(proposed));
            if (ChatPage.modern()) {
                groups.add(group(detail.label(), rows, List.of()));
                rows = new ArrayList<>();
            }
            rows.add(note(tr("once")));
            rows.add(formButton(tr(ChatPage.modern() ? "apply_once" : "authorize"), this::authorize, true));
            rows.add(formButton(tr("reject"), PhoneOverlay::popPage, false));
        } else {
            if (current != null) rows.add(text(tr("before", detail.format(current))));
            String reason = reason(detail);
            if (!reason.isEmpty()) rows.add(control(tr("open"), reason, null).enabled(false));
            else {
                rows.add(nav(tr("open"), () -> open(detail)));
                if (current != null && (detail.toggle() || detail == STYLE)) {
                    int next = current == 1 ? 0 : 1;
                    rows.add(nav(tr("adjust"), () -> detail.format(next), () -> preview(next)));
                } else if (detail == FPS || detail == GROUPFPS || detail == FONT) {
                    for (int n : detail == FONT ? new int[]{50,75,100,150,200} : new int[]{15,30,60,0}) {
                        rows.add(nav(tr("adjust"), () -> detail.format(n), () -> preview(n))
                                .enabled(!Objects.equals(n, current)));
                    }
                } else if (current == null) rows.add(note(tr("manual")));
            }
        }
        groups.add(group(proposal != null && ChatPage.modern() ? tr("review_local") : detail.label(), rows, List.of()));
        if (proposal == null) groups.add(group(tr("buttons"), List.of(note(tr(switch (detail) {
            case GROUP -> "groupHelp";
            case BUDGET -> "limitHelp";
            case PAYER, WORLD -> "pauseHelp";
            case AI -> "sourceHelp";
            default -> "approveHelp";
        }))), List.of()));
        return groupLayout(font(), width(), scrollOffset(), groups);
    }

    @Override protected int pageBackground() {
        return ChatPage.modern() ? ModernProfile.background() : colors().pageBgList();
    }

    @Override protected void renderTopBar(GuiGraphics g, int x, int y, int w) {
        if (ChatPage.modern()) ChatPage.drawModernNav(g, font(), x, y, w, topBarHeight(), title(), "", 0, 0);
        else super.renderTopBar(g, x, y, w);
    }

    @Override protected double scrollSpeed() { return SettingsPage.SCROLL_SPEED; }

    private Layout layout() {
        if (detail != null) return detailLayout();
        var groups = new ArrayList<Group>();
        if (!notes.isEmpty()) {
            groups.add(group("", notes.stream().map(SpaceSettingsLayout::note).toList(), List.of()));
        }
        if (groupItem != null) {
            groups.add(group(groupItem.label(), destinations.stream().map(Destination::row).toList(), List.of()));
        } else {
            var search = new ArrayList<Row>();
            search.add(destinations.get(0).row());
            if (query.isEmpty() && notes.isEmpty()) search.add(note(tr("which")));
            groups.add(group(tr("local"), search, List.of()));
            if (destinations.size() > 1) {
                var results = destinations.subList(1, destinations.size()).stream().map(Destination::row).toList();
                groups.add(group(SettingsGuide.tr(query.isEmpty() ? "all" : "results"), results, List.of()));
            }
        }
        return groupLayout(font(), width(), scrollOffset(), groups);
    }

    @Override protected int contentHeight() {
        updateGroups();
        return layout().totalHeight();
    }

    @Override protected void renderContent(GuiGraphics g, int x, int y, int w, int h, float tick) {
        SpaceSettingsLayout.render(g, font(), layout(), x, y, colors());
    }

    @Override protected boolean onContentClick(double x, double y, int button, int action) {
        if (button != GLFW.GLFW_MOUSE_BUTTON_LEFT || action != GLFW.GLFW_PRESS) return false;
        if (groupItem != null && !groupReason(net.minecraft.client.Minecraft.getInstance().getConnection()).isEmpty()) {
            updateGroups();
            PhoneOverlay.requestRedraw();
            return true;
        }
        return activate(layout().rows(), x, y, contentViewHeight());
    }

    static boolean activate(List<Row> rows, double x, double y, int viewHeight) {
        if (y < 0 || y >= viewHeight) return false;
        for (var row : rows) {
            if (row.action() != null && row.hit(x, y)) {
                row.action().run();
                return true;
            }
        }
        return false;
    }
}
