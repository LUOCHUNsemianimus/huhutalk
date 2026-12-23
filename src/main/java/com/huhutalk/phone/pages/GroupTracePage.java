package com.huhutalk.phone.pages;

import com.huhutalk.api.phone.ui.PhonePage;
import com.huhutalk.api.phone.ui.PhoneText;
import com.huhutalk.network.GroupRepairPayloads.Topic;
import com.huhutalk.client.social.SocialSettingsClient.Session;
import com.huhutalk.common.chat.GroupChat.Group;
import com.huhutalk.network.GroupTracePayloads.*;
import com.huhutalk.phone.PhoneOverlay;
import java.util.ArrayList;
import java.util.List;
import com.huhutalk.common.chat.ConversationArchive;
import java.util.UUID;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.world.entity.player.Player;
import net.neoforged.neoforge.network.PacketDistributor;
import net.neoforged.neoforge.network.registration.NetworkRegistry;
import org.lwjgl.glfw.GLFW;
import static com.huhutalk.phone.pages.SpaceSettingsLayout.*;

public final class GroupTracePage extends PhonePage {
    private final Session session = Session.current();
    private final UUID id;
    private final Group selected;
    private UUID pending;
    private long deadline;
    private List<com.huhutalk.network.GroupTracePayloads.Row> rows = List.of();
    private com.huhutalk.network.GroupTracePayloads.Row detail;
    private String notice = "";
    private static final java.time.format.DateTimeFormatter TIME = java.time.format.DateTimeFormatter
            .ofPattern("HH:mm:ss").withZone(java.time.ZoneId.systemDefault());

    private final ConversationTimeline timeline = new ConversationTimeline();
    private String query;
    private java.util.Map<Long,String> previews = java.util.Map.of();
    private String jumpNotice = "";

    GroupTracePage(UUID id,Group selected) { this(id,selected,""); }

    GroupTracePage(UUID id,Group selected,String query) {
        this.id = id;
        this.selected = selected;
        this.query = query;
    }

    static boolean intent(String question, boolean scoped) {
        return GroupTraceMatcher.intent(question,scoped);
    }

    static String tr(String key,Object... args) { return PhoneText.tr("gui.huhutalk.trace."+key,args); }
    private boolean live() {
        var c = session.connection();
        return session.equals(Session.current()) && c != null && c.getConnection().isConnected()
                && NetworkRegistry.hasChannel(c,Request.TYPE.id()) && NetworkRegistry.hasChannel(c,Result.TYPE.id());
    }


    @Override public void onOpen() { refresh(); }
    @Override public void onClose() {
        timeline.clear();
        jumpNotice = "";
        previews = java.util.Map.of();
        pending = null;
        rows = List.of();
        detail = null;
    }
    private void reset(String key) {
        onClose();
        notice = key;
        setScrollOffset(0);
        PhoneOverlay.requestRedraw();
    }
    private void refresh() {
        if (pending != null || PhoneOverlay.getCurrentPage() != this) return;
        if (!live()) { reset("unsupported"); return; }
        reset("reading");
        pending = UUID.randomUUID();
        deadline = System.nanoTime()+8_000_000_000L;
        var request = new Request(pending,id);
        if (query.isEmpty()) PacketDistributor.sendToServer(request);
        else if (NetworkRegistry.hasChannel(session.connection(),Find.TYPE.id())
                && NetworkRegistry.hasChannel(session.connection(),Candidates.TYPE.id()))
            PacketDistributor.sendToServer(new Find(request));
        else reset("unsupported");
    }
    void tick() {
        timeline.pending();
        if (pending != null && System.nanoTime()-deadline >= 0 || (!rows.isEmpty() || pending != null) && !live())
            reset("error");
    }
    public static void receive(Result result,Player player) { receive(result,player,null); }
    public static void receive(Candidates found,Player player) { receive(found.result(),player,found.texts()); }

    private static void receive(Result result,Player player,List<String> texts) {
        if (!(PhoneOverlay.getCurrentPage() instanceof GroupTracePage page)
                || !result.id().equals(page.pending) || player != page.session.player()
                || !result.group().equals(page.id) || !page.live()) return;
        if ((texts == null) != page.query.isEmpty()) return;
        page.reset(!result.available() ? "error" : result.rows().isEmpty() ? "empty" : "");
        if (texts == null || !page.notice.isEmpty()) {
            page.rows = result.rows();
            return;
        }
        var indices = GroupTraceMatcher.rank(page.query,texts);
        var previews = new java.util.HashMap<Long,String>();
        for (int i : indices) {
            String body = com.huhutalk.client.assist.AskAiClient.redact(texts.get(i)).replaceAll("\\s+"," ").strip();
            if (body.codePointCount(0,body.length()) > 42) body = body.substring(0,body.offsetByCodePoints(0,42))+"…";
            previews.put(result.rows().get(i).sequence(),body);
        }
        page.previews = previews;
        page.rows = indices.stream().map(result.rows()::get).toList();
        if (page.rows.isEmpty()) page.notice = "no_match";
    }

    void receiveTimeline(com.huhutalk.network.ConversationTimelinePayloads.Result result) {
        timeline.receive(result);
    }

    private void original() {
        if (detail == null || !live() || timeline.pending()) return;
        var target = detail;
        String key = id+":"+target.sequence();
        jumpNotice = "reading";
        var scope = new ConversationArchive.Scope(ConversationArchive.Kind.GROUP,id.toString());
        if (!timeline.request(scope,ConversationArchive.Direction.AROUND,target.sequence(),key,result -> {
            if (PhoneOverlay.getCurrentPage() != this || !live() || detail != target) return;
            jumpNotice = "gone";
            if (result.status() == com.huhutalk.network.ConversationArchivePayloads.Status.OK
                    && result.data() instanceof com.huhutalk.network.ConversationTimelinePayloads.GroupWindow window
                    && id.equals(window.group().id()) && window.window().rows().stream().anyMatch(m ->
                    m.sequence() == target.sequence() && m.timestampMillis() == target.time()
                    && m.sender().equals(com.huhutalk.common.chat.GroupChat.Actor.player(session.player().getUUID())))) {
                jumpNotice = "";
                PhoneOverlay.pushPage(GroupChatPage.openAt(window,key,target.sequence()));
            }
        })) jumpNotice = "gone";
        PhoneOverlay.requestRedraw();
    }
    @Override public boolean onBackPressed() {
        if (detail == null) return false;
        timeline.clear();
        jumpNotice = "";
        detail = null;
        setScrollOffset(0);
        PhoneOverlay.requestRedraw();
        return true;
    }
    @Override protected void onBack() { if (!onBackPressed()) super.onBack(); }
    @Override protected String title() { return tr("title"); }
    @Override protected int pageBackground() { return ChatPage.modern() ? com.huhutalk.client.theme.ThemeManager.modern(0xFFF7F2F5) : colors().pageBgList(); }
    @Override protected void renderTopBar(GuiGraphics g,int x,int y,int w) {
        if (ChatPage.modern()) ChatPage.drawModernNav(g,font(),x,y,w,topBarHeight(),title(),"",0,0);
        else super.renderTopBar(g,x,y,w);
    }
    @Override protected int topBarBackground() { return BRAND_TOPBAR_BG; }
    @Override protected double scrollSpeed() { return SettingsPage.SCROLL_SPEED; }
    @Override protected int contentHeight() { return layout().totalHeight(); }


    private Layout layout() {
        var groups = new ArrayList<SpaceSettingsLayout.Group>();
        var entries = new ArrayList<SpaceSettingsLayout.Row>();
        if (detail == null) {
            if (!notice.isEmpty()) entries.add(note(tr(notice)));
            for (var item : rows) {
                String time = TIME.format(java.time.Instant.ofEpochMilli(item.time()));
                entries.add(nav(time+"  "+previews.getOrDefault(item.sequence(),tr(item.state().name())),() -> {
                    detail = item;
                    if (live()) GroupFollowUp.remember(id,Topic.REPLIES,item.sequence());
                    setScrollOffset(0);
                    PhoneOverlay.requestRedraw();
                }));
            }
            groups.add(group(tr(query.isEmpty() ? "scope" : "choose_match"),entries,List.of()));
        } else {
            if (previews.containsKey(detail.sequence())) entries.add(note(previews.get(detail.sequence())));
            entries.add(text(tr(detail.state().name())));
            entries.add(note(tr("help_"+detail.state().name())));
            groups.add(group("#"+detail.sequence()+"   "+TIME.format(java.time.Instant.ofEpochMilli(detail.time())),entries,List.of()));
        }
        var actions = new ArrayList<SpaceSettingsLayout.Row>();
        if (detail != null) {
            if (!jumpNotice.isEmpty()) actions.add(note(tr(jumpNotice)));
            else if (ConversationTimeline.available() && live()) actions.add(nav(tr("original"),this::original));
            else actions.add(note(tr("unsupported")));
            if (live()) actions.add(nav(GroupFollowUp.tr("ask"),() -> GroupFollowUp.ask(id)));
        } else if (!query.isEmpty() && pending == null) {
            actions.add(nav(tr("all_recent"),() -> { query = ""; refresh(); }));
        }
        if (live() && !notice.equals("error") && pending == null)
            actions.add(nav(tr("diagnose"),() -> PhoneOverlay.pushPage(new GroupRepairPage(id,selected,Topic.REPLIES))));
        if (pending == null) actions.add(formButton(GroupDiagnostics.tr("refresh"),this::refresh,false));
        actions.add(note(tr("cost")));
        groups.add(group("",actions,List.of()));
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
