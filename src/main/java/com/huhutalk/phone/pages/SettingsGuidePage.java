package com.huhutalk.phone.pages;

import com.huhutalk.api.phone.ui.PhonePage;
import com.huhutalk.client.assist.AskAiClient;
import com.huhutalk.client.chat.GroupDialoguePaymentClient;
import com.huhutalk.client.social.SocialSettingsClient.Session;
import com.huhutalk.integration.maid.MaidModPresence;
import com.huhutalk.phone.PhoneOverlay;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import org.lwjgl.glfw.GLFW;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import static com.huhutalk.phone.pages.SettingsGuide.*;
import static com.huhutalk.phone.pages.SpaceSettingsLayout.*;

final class SettingsGuidePage extends PhonePage {
    private final Session session = Session.current();
    private final Request request;
    private final String query;
    private Integer original, proposal;
    private String status = "";
    private long expires;

    SettingsGuidePage(String query) {
        this.query = query;
        this.request = null;
    }

    SettingsGuidePage(Request request) {
        this.query = "";
        this.request = request;
        if (request != null) AskAiSession.client().topic("general").setting = request.item();
        if (request.value() != null && request.budget() == null) preview(request.value());
    }

    static void search(String query) {
        var current = PhoneOverlay.getCurrentPage();
        Minecraft.getInstance().setScreen(new SettingsSearchScreen(query, text -> {
            if (PhoneOverlay.getCurrentPage() == current)
                PhoneOverlay.pushPage(new SettingsGuidePage(text));
        }));
    }

    static void open(SettingsGuide item, Request request) {
        if (!reason(item).isEmpty()) return;
        AskAiSession.client().topic("general").setting = item;
        if (item.section == -2) PhoneOverlay.pushPage(new DisplayRenderSettingsPage());
        else if (item.section >= 2) PhoneOverlay.pushPage(new SettingsPage(item.section));
        else switch (item) {
            case AUTONOMY -> AutonomyPage.open(com.huhutalk.core.social.AutonomyService.WORLD);
            case GROUP -> GroupChatPage.openSchedulingPicker();
            case BUDGET, PAYER -> GroupChatPage.openGuidePicker(request == null ? new Request(item,null,null) : request);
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
            default -> throw new IllegalArgumentException();
        }
    }

    static String reason(SettingsGuide item) {
        var session = Session.current();
        if (item == VISION && !MaidModPresence.isLoaded()) return tr("needmaid");
        if (switch (item) {
            case AUTONOMY,GROUP,BUDGET,PAYER,PERSONAL,WORLD,OWNER,MAID,SPACE,PRIVACY -> true;
            default -> false;
        } && (session.connection() == null || !session.connection().getConnection().isConnected())) return tr("offline");
        if (item == BUDGET && !GroupBudgetPage.supported(session)) return tr("recheck");
        if (item == AUTONOMY && !AutonomyClient.available()) return tr("recheck");
        if ((item == PAYER || item == PERSONAL) && (!GroupDialoguePaymentClient.available(session.connection())
                || !GroupDialoguePaymentClient.secure(session.connection()))) return tr("recheck");
        return "";
    }

    static Row shortcut(SettingsGuide item, String label) {
        String disabled = reason(item);
        if (!disabled.isEmpty()) return control(label, disabled, null).enabled(false);
        return nav(label, () -> {
            var value = item.read();
            return value == null ? "" : item.format(value);
        }, () -> open(item,null));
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

    @Override protected String title() { return tr(proposal == null ? "help" : "review"); }
    @Override protected int pageBackground() { return ChatPage.modern() ? com.huhutalk.client.theme.ThemeManager.modern(0xFFF7F2F5) : colors().pageBgList(); }
    @Override protected void renderTopBar(GuiGraphics g, int x, int y, int w) {
        if (ChatPage.modern()) ChatPage.drawModernNav(g,font(),x,y,w,topBarHeight(),title(),"",0,0);
        else super.renderTopBar(g,x,y,w);
    }
    @Override protected int topBarBackground() { return BRAND_TOPBAR_BG; }
    @Override protected double scrollSpeed() { return SettingsPage.SCROLL_SPEED; }
    @Override protected int contentHeight() { return layout().totalHeight(); }
    @Override public void onClose() { proposal = null; }

    private void preview(int value) {
        original = request.item().read();
        if (original == null || !request.item().valid(value)) { status = "bad"; return; }
        if (original == value) { status = "same"; return; }
        proposal = value;
        status = "";
        expires = System.nanoTime() + 90_000_000_000L;
    }

    private void authorize() {
        if (proposal == null || PhoneOverlay.getCurrentPage() != this) return;
        int next = proposal;
        proposal = null;
        var item = request.item();
        if (System.nanoTime() - expires >= 0 || !session.equals(Session.current()) || session.player() == null
                || session.connection() == null || !session.connection().getConnection().isConnected()
                || !Objects.equals(original,item.read()) || !item.valid(next)) status = "expired";
        else {
            item.apply(next);
            status = Objects.equals(item.read(),next) ? "done" : "recheck";
        }
        setScrollOffset(0);
        PhoneOverlay.requestRedraw();
    }

    private Layout layout() {
        var groups = new ArrayList<Group>();
        var rows = new ArrayList<Row>();
        if (request != null && request.item() == BUTTONS) {
            for (String key : List.of("approveHelp","groupHelp","limitHelp","pauseHelp","sourceHelp"))
                rows.add(note(tr(key)));
            rows.add(nav(tr("search"), () -> search("")));
            groups.add(group(tr("buttons"),rows,List.of()));
        } else if (request == null) {
            rows.add(nav(tr("search"), () -> query, () -> search(query)));
            if (query.isEmpty()) rows.add(note(tr("which")));
            groups.add(group(tr("local"), rows, List.of()));
            rows = new ArrayList<>();
            for (var item : find(query)) {
                if (!query.isEmpty() && item == BUDGET) {
                    rows.add(shortcut(item,item.label()));
                    continue;
                }
                Integer value = item.read();
                rows.add(nav(item.label(), () -> value == null ? "" : item.format(value),
                        () -> PhoneOverlay.pushPage(new SettingsGuidePage(new Request(item,null,null)))));
            }
            if (rows.isEmpty()) rows.add(note(tr("noresult")));
            groups.add(group(tr(query.isEmpty() ? "all" : "results"),rows,List.of()));
        } else {
            var item = request.item();
            if (!status.isEmpty()) rows.add(note(tr(status)));
            rows.add(note(tr(item.key()+".help")));
            Integer current = item.read();
            if (proposal != null) {
                rows.add(text(tr("before",item.format(original))));
                String proposed = tr("after",item.format(proposal));
                rows.add(AskAiPage.modernAssistant() ? emphasis(proposed) : text(proposed));
                if (AskAiPage.modernAssistant()) {
                    groups.add(group(item.label(),rows,List.of()));
                    rows = new ArrayList<>();
                }
                rows.add(note(tr("once")));
                rows.add(formButton(tr(AskAiPage.modernAssistant() ? "apply_once" : "authorize"),this::authorize,true));
                rows.add(formButton(tr("reject"),PhoneOverlay::popPage,false));
            } else {
                if (current != null) rows.add(text(tr("before",item.format(current))));
                if (request.budget() != null) {
                    rows.add(text(tr("after",GroupBudgetPage.tr(request.budget().name())+" "+request.value())));
                    rows.add(note(tr("budgetReview")));
                }
                String reason = reason(item);
                if (!reason.isEmpty()) rows.add(note(reason));
                else rows.add(nav(tr(request.budget()!=null ? "target" : "open"), () -> open(item,request)));
                if (item.toggle() || item == STYLE) {
                    int next = current == 1 ? 0 : 1;
                    rows.add(nav(tr("adjust"), () -> item.format(next), () -> {
                        preview(next);
                        setScrollOffset(0);
                        PhoneOverlay.requestRedraw();
                    }));
                } else if (item == FPS || item == GROUPFPS || item == FONT) {
                    for (int n : item == FONT ? new int[]{50,75,100,150,200} : new int[]{15,30,60,0})
                        rows.add(nav(tr("adjust"), () -> item.format(n), () -> {
                            preview(n);
                            setScrollOffset(0);
                            PhoneOverlay.requestRedraw();
                        }).enabled(n != current));
                } else if (current == null) rows.add(note(tr("manual")));
            }
            groups.add(group(proposal != null && AskAiPage.modernAssistant() ? tr("review_local") : item.label(),rows,List.of()));
            if (proposal == null) groups.add(group(tr("buttons"),List.of(note(tr(switch (item) {
                case GROUP -> "groupHelp";
                case BUDGET -> "limitHelp";
                case PAYER,WORLD -> "pauseHelp";
                case AI -> "sourceHelp";
                default -> "approveHelp";
            }))), List.of()));
        }
        return groupLayout(font(),width(),scrollOffset(),groups);
    }

    @Override protected void renderContent(GuiGraphics g,int x,int y,int w,int h,float tick) {
        SpaceSettingsLayout.render(g,font(),layout(),x,y,colors());
    }
    @Override protected boolean onContentClick(double x,double y,int button,int action) {
        if (action != GLFW.GLFW_PRESS || button != GLFW.GLFW_MOUSE_BUTTON_LEFT || y<0 || y>=contentViewHeight()) return false;
        for (var row : layout().rows()) if (row.action()!=null && row.hit(x,y)) {
            row.action().run();
            return true;
        }
        return false;
    }
}
