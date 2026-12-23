package com.huhutalk.phone.pages;

import com.huhutalk.api.phone.ui.PhonePage;
import com.huhutalk.api.phone.ui.PhoneText;
import com.huhutalk.client.chat.GroupDialoguePaymentClient;
import com.huhutalk.client.social.SocialSettingsClient.Session;
import com.huhutalk.common.chat.GroupChat.Group;
import com.huhutalk.core.social.groupdialogue.GroupPaymentService.Funding;
import com.huhutalk.core.social.groupdialogue.GroupPaymentService.TextState;
import com.huhutalk.network.GroupRepairPayloads.*;
import com.huhutalk.phone.PhoneOverlay;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.world.entity.player.Player;
import net.neoforged.neoforge.network.PacketDistributor;
import net.neoforged.neoforge.network.registration.NetworkRegistry;
import org.lwjgl.glfw.GLFW;
import static com.huhutalk.phone.pages.SpaceSettingsLayout.*;

public final class GroupRepairPage extends PhonePage {
    private final Session session = Session.current();
    private final UUID id;
    private final Group selected;
    private Topic topic;
    private UUID pending;
    private long deadline;
    private Report report;
    private boolean reviewing;
    private String notice = "";

    GroupRepairPage(UUID id, Group selected, Topic topic) {
        this.id = id;
        this.selected = selected;
        this.topic = topic;
    }

    public static Topic intent(String question, boolean scoped) {
        String q = question.toLowerCase(Locale.ROOT).replace(" ", "");
        if (!scoped && !q.contains("群") && !q.contains("group")) return null;
        if (q.contains("@") || q.contains("＠") || q.contains("私聊") || q.contains("privatechat")) return null;
        if (List.of("不主动","不自己","不会主动","不再主动","不发起","不开聊","没有主动","不自动发言",
                "不主动发言","neverstarts","notstarting","notproactive","doesntstart","doesn'tstart").stream().anyMatch(q::contains))
            return Topic.OPENING;
        if (List.of("不回","没回","没反应","不理","不说话","不发言","不聊天","不答","没有回复","无回复",
                "不响应","notreplying","notresponding","norepl","silent","doesn'treply","won'treply").stream().anyMatch(q::contains))
            return Topic.REPLIES;
        return null;
    }

    static String tr(String key,Object... args) { return PhoneText.tr("gui.huhutalk.repair."+key,args); }
    private boolean live() {
        var c = session.connection();
        return session.equals(Session.current()) && c != null && c.getConnection().isConnected()
                && NetworkRegistry.hasChannel(c,Request.TYPE.id()) && NetworkRegistry.hasChannel(c,Result.TYPE.id());
    }

    @Override public void onOpen() { if (topic != null) send(false); }
    @Override public void onClose() { pending = null; report = null; reviewing = false; }
    private void reset(String key) {
        onClose();
        notice = key;
        setScrollOffset(0);
        PhoneOverlay.requestRedraw();
    }
    private void select(Topic choice) {
        if (id == null) GroupChatPage.openRepairPicker(choice);
        else { topic = choice; send(false); }
    }
    // Embedded diagnosis can only issue a read. Writes still require this full page.
    void readFor(AskAiPage owner) {
        if (owner != PhoneOverlay.getCurrentPage() || owner.activeDiagnosis() != this
                || pending != null || topic == null || id == null) return;
        if (!live()) { reset("unsupported"); return; }
        request(null);
    }

    boolean waiting() { return pending != null; }

    String summary() {
        if (report == null) return tr(notice.isEmpty() ? "ERROR" : notice);
        var lines = new ArrayList<String>();
        lines.add(tr("target",report.name()));
        if (report.source()!=TextState.READY) lines.add(model());
        for (Check c : Check.values()) {
            if (!report.checks().contains(c) || c == Check.NOT_CREATOR || c == Check.NOT_PAYER || c == Check.UNTRUSTED) continue;
            lines.add(c == Check.WAITING ? GroupDiagnostics.tr("seconds",report.waitSeconds()) : tr(c.name()));
        }
        if (lines.size()==1) lines.add(tr("possible"));
        if (report.checks().contains(Check.NOT_CREATOR)) lines.add(tr("NOT_CREATOR"));
        else if (report.checks().contains(Check.UNTRUSTED)) lines.add(tr("UNTRUSTED"));
        else if (report.checks().contains(Check.NOT_PAYER) && report.source()==TextState.READY)
            lines.add(tr("NOT_PAYER"));
        lines.add(tr("counts",report.available(),report.total()));
        if (topic == Topic.OPENING) lines.add(tr("time",report.idleSeconds(),report.events()));
        lines.add(funding());
        return String.join("\n",lines);
    }

    private void send(boolean write) {
        if (pending != null || topic == null || id == null || PhoneOverlay.getCurrentPage() != this) return;
        if (!live()) { reset("unsupported"); return; }
        if (write && (!reviewing || report == null || report.fix() == Fix.NONE || report.token() == null)) return;
        request(write ? report.token() : null);
    }
    private void request(UUID token) {
        reset(token != null ? "saving" : "reading");
        pending = UUID.randomUUID();
        deadline = System.nanoTime()+8_000_000_000L;
        PacketDistributor.sendToServer(new Request(pending,id,topic,token));
    }
    void tick() {
        if (pending != null && System.nanoTime()-deadline >= 0) reset("ERROR");
        else if ((pending != null || report != null) && !live()) reset("STALE");
    }

    public static void receive(Result result,Player player) {
        if (PhoneOverlay.getCurrentPage() instanceof GroupBudgetPage budget) {
            budget.receiveTarget(result,player);
            return;
        }
        var current = PhoneOverlay.getCurrentPage();
        GroupRepairPage page = current instanceof GroupRepairPage full ? full
                : current instanceof AskAiPage ask ? ask.activeDiagnosis() : null;
        if (page == null || !result.id().equals(page.pending) || player != page.session.player()
                || !result.group().equals(page.id) || result.topic() != page.topic || !page.live()) return;
        page.reset(result.status() == Status.OK ? "" : result.status() == Status.BUSY ? "throttled" : result.status().name());
        page.report = current instanceof AskAiPage && result.status() != Status.OK ? null : result.data();
        if (page.report != null && result.status() == Status.OK) GroupFollowUp.remember(page.id,page.topic,0);
        else if (result.status() == Status.DENIED && GroupFollowUp.current(page.id.toString()) != null)
            GroupFollowUp.clear();
        PhoneOverlay.requestRedraw();
    }

    @Override public boolean onBackPressed() {
        if (!reviewing) return false;
        review(false);
        return true;
    }
    @Override protected void onBack() { if (!onBackPressed()) super.onBack(); }
    private void review(boolean value) {
        reviewing = value;
        setScrollOffset(0);
        PhoneOverlay.requestRedraw();
    }

    @Override protected String title() { return tr(reviewing ? "confirm" : topic == null ? "title" : topic.name()); }
    @Override protected int pageBackground() { return ChatPage.modern() ? com.huhutalk.client.theme.ThemeManager.modern(0xFFF7F2F5) : colors().pageBgList(); }
    @Override protected void renderTopBar(GuiGraphics g,int x,int y,int w) {
        if (ChatPage.modern()) ChatPage.drawModernNav(g,font(),x,y,w,topBarHeight(),title(),"",0,0);
        else super.renderTopBar(g,x,y,w);
    }
    @Override protected int topBarBackground() { return BRAND_TOPBAR_BG; }
    @Override protected double scrollSpeed() { return SettingsPage.SCROLL_SPEED; }
    @Override protected int contentHeight() { return layout().totalHeight(); }

    private String funding() {
        return GroupDiagnostics.tr("payer_"+report.funding().name().toLowerCase(Locale.ROOT));
    }
    private String model() {
        return GroupDiagnostics.tr(switch (report.source()) {
            case READY -> "ready";
            case DAILY_LIMIT -> "limit";
            case MISSING_CREDENTIAL -> "key";
            case SPONSOR_REVOKED -> "revoked";
            case SPONSOR_DISABLED -> report.funding() == Funding.PAUSED ? "paused"
                    : report.funding() == Funding.UNAVAILABLE ? "offline" : "required";
        });
    }

    private void details(List<SpaceSettingsLayout.Group> groups) {
        var rows = new ArrayList<Row>();
        boolean modern = AskAiPage.modernAssistant();
        rows.add(text(tr("target",report.name())));
        if (reviewing) {
            rows.add(modern ? emphasis(tr(report.fix().name())) : note(tr(report.fix().name())));
            rows.add(note(funding()));
            rows.add(modern ? text(tr("cost")) : note(tr("cost")));
            rows.add(formButton(tr(modern ? "apply_once" : "allow"),() -> send(true),true));
            rows.add(formButton(tr("cancel"),() -> review(false),false));
            groups.add(group(tr("confirm"),rows,List.of()));
            return;
        }
        boolean problem = report.source()!=TextState.READY;
        if (problem) rows.add(modern ? emphasis(model()) : note(model()));
        for (var c : Check.values()) {
            if (!report.checks().contains(c) || c == Check.NOT_CREATOR || c == Check.NOT_PAYER || c == Check.UNTRUSTED) continue;
            if (c != Check.HIGH) problem = true;
            String finding = c == Check.WAITING ? GroupDiagnostics.tr("seconds",report.waitSeconds()) : tr(c.name());
            rows.add(modern && c != Check.HIGH ? emphasis(finding) : note(finding));
        }
        if (!problem) rows.add(note(tr("possible")));
        if (modern) {
            groups.add(group(tr("findings"),rows,List.of()));
            rows = new ArrayList<>();
        }
        rows.add(note(tr("counts",report.available(),report.total())));
        if (topic == Topic.OPENING) rows.add(note(tr("time",report.idleSeconds(),report.events())));
        groups.add(group(tr(modern ? "activity" : "findings"),rows,List.of()));
        rows = new ArrayList<>();
        if (report.fix() != Fix.NONE && report.token() != null) {
            rows.add(modern ? emphasis(tr(report.fix().name())) : note(tr(report.fix().name())));
            rows.add(formButton(tr("preview"),() -> review(true),true));
        } else if (report.checks().contains(Check.NOT_CREATOR)) rows.add(note(tr("NOT_CREATOR")));
        else if (report.checks().contains(Check.UNTRUSTED)) rows.add(note(tr("UNTRUSTED")));
        else if (report.checks().contains(Check.NOT_PAYER) && report.source()==TextState.READY)
            rows.add(note(tr("NOT_PAYER")));
        if (report.source()!=TextState.READY && GroupDialoguePaymentClient.available(session.connection())
                && GroupDialoguePaymentClient.secure(session.connection()))
            rows.add(nav(GroupBudgetPage.tr("payment"),() -> GroupDialoguePaymentPage.open(id)));
        if (GroupBudgetPage.supported(session)) rows.add(nav(GroupBudgetPage.tr("hubTitle"),
                () -> PhoneOverlay.pushPage(new GroupBudgetPage(id))));
        if (selected != null) rows.add(nav(tr("settings"),() -> GroupChatPage.repairSettings(selected,topic)));
        else rows.add(nav(tr("choose"),GroupChatPage::openAssistantSchedulingPicker));
        if (topic == Topic.REPLIES) rows.add(nav(GroupTracePage.tr("title"),
                () -> PhoneOverlay.pushPage(new GroupTracePage(id,selected))));
        rows.add(nav(tr(topic == Topic.OPENING ? "REPLIES" : "OPENING"),
                () -> select(topic == Topic.OPENING ? Topic.REPLIES : Topic.OPENING)));
        rows.add(nav(GroupFollowUp.tr("ask"),() -> GroupFollowUp.ask(id)));
        groups.add(group(tr("steps"),rows,List.of()));
        groups.add(group(tr("payer"),List.of(note(funding()),note(GroupDiagnostics.tr("direct"))),List.of()));
    }

    private Layout layout() {
        var groups = new ArrayList<SpaceSettingsLayout.Group>();
        if (topic == null) {
            groups.add(group(tr("title"),List.of(note(tr("intro")),nav(tr("REPLIES"),() -> select(Topic.REPLIES)),
                    nav(tr("OPENING"),() -> select(Topic.OPENING))),List.of()));
        } else {
            if (!notice.isEmpty()) groups.add(group("",List.of(note(tr(notice))),List.of()));
            if (report != null) details(groups);
            if (!reviewing && pending == null) groups.add(group("",List.of(
                    formButton(GroupDiagnostics.tr("refresh"),() -> send(false),false)),List.of()));
        }
        return groupLayout(font(),width(),scrollOffset(),groups);
    }

    @Override protected void renderContent(GuiGraphics g,int x,int y,int w,int h,float tick) {
        SpaceSettingsLayout.render(g,font(),layout(),x,y,colors());
    }
    @Override protected boolean onContentClick(double x,double y,int button,int action) {
        if (action!=GLFW.GLFW_PRESS || button!=GLFW.GLFW_MOUSE_BUTTON_LEFT || y<0 || y>=contentViewHeight()) return false;
        for (var row : layout().rows()) if (row.action()!=null && row.hit(x,y)) { row.action().run(); return true; }
        return false;
    }
}
