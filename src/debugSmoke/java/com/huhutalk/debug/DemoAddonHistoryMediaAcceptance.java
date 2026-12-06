package com.huhutalk.debug;

import com.huhutalk.api.phone.demo.DemoPhoneHost;
import com.huhutalk.api.phone.demo.DemoPhoneHost.*;
import com.huhutalk.client.space.DemoSpaceSource;
import com.huhutalk.common.space.SpaceModels;
import com.huhutalk.phone.PhoneOverlay;
import com.huhutalk.phone.pages.ChatPage;
import com.huhutalk.phone.pages.MessageListPage;
import java.util.*;
import java.io.ByteArrayOutputStream;
import java.awt.image.BufferedImage;
import javax.imageio.ImageIO;
import net.minecraft.client.Minecraft;
import static com.huhutalk.debug.ChatCallUiAcceptanceDriver.*;
import static com.huhutalk.debug.DemoHostAcceptance.geometry;
import static com.huhutalk.debug.DemoHostAcceptance.read;

/** Real host rendering/input check. Add-on capture/timeline are tested separately. */
final class DemoAddonHistoryMediaAcceptance {
    static final String CHECK = "ui-demo-history-media";
    private Session session;
    private DemoSpaceSource source;
    private final UUID local = UUID.randomUUID(), post = UUID.randomUUID(), root = UUID.randomUUID();
    private final List<UUID> peers = new ArrayList<>();
    private final Map<UUID,List<String>> expected = new HashMap<>();
    private final List<Map<String,Object>> events = new ArrayList<>();
    private String phase = "start";
    private long since = System.nanoTime(), lastFrame = -1;
    private int contact, event;
    private Media photo, sticker;
    private UUID selectedConversation;
    private boolean done;

    boolean tick(Minecraft mc, long frame) {
        if (done || frame == lastFrame) return done;
        lastFrame = frame;
        try {
            require(System.nanoTime() - since < 20_000_000_000L, "timeout " + phase);
            Object page = PhoneOverlay.getCurrentPage();
            switch (phase) {
                case "start" -> {
                    Class.forName("com.huhutalkdemo.demo.DemoPlayback").getMethod("cancel").invoke(null);
                    session = DemoPhoneHost.open();
                    session.putActor(new Actor(local, ActorKind.PLAYER, "演示者", null));
                    for (int i=0;i<12;i++) {
                        UUID id = UUID.randomUUID(); peers.add(id);
                        session.putActor(new Actor(id, i==0?ActorKind.MAID:ActorKind.PLAYER, "联系人"+(i+1), null));
                    }
                    long time = System.currentTimeMillis()-60_000;
                    List<Conversation> conversations = new ArrayList<>();
                    for (int i=0;i<3;i++) {
                        UUID id = UUID.randomUUID();
                        List<String> texts=List.of("联系人"+(i+1)+"的完整历史", "这是我的回复", "这一条也已存在");
                        expected.put(id,texts);
                        List<ConversationMessage> messages = new ArrayList<>();
                        for(int j=0;j<3;j++) messages.add(new ConversationMessage(UUID.randomUUID(),j==1?local:peers.get(i),MessageType.TEXT,texts.get(j),time+i*100+j));
                        conversations.add(new Conversation(id,local,peers.get(i),messages));
                    }
                    session.loadConversations(conversations);
                    source=(DemoSpaceSource)fieldValue(session,"source");
                    photo=new Media(png(0xff28b8c7,false),false); sticker=new Media(png(0xffffbd4a,true),true);
                    session.putPost(new Post(post,local,time,"图片、表情与逐人点赞",List.of(photo,photo)));
                    session.putComment(new Comment(root,post,peers.get(0),time+10,"",null,sticker));
                    for(int i=0;i<9;i++) session.like(post,peers.get(i));
                    session.preparePhone(session::openConversationList); session.openPreparedPhone();
                    put(CHECK,"scope","host real pages/input; add-on snapshot/timeline verified by separate 28-assertion production-jar probe");
                    put(CHECK,"display",Map.of("width",mc.getWindow().getWidth(),"height",mc.getWindow().getHeight(),"guiScale",mc.getWindow().getGuiScale(),"fov",mc.options.fov().get(),"pitch",mc.player.getXRot(),"mode",PhoneOverlay.getRenderMode().name()));
                    next("list");
                }
                case "list" -> {
                    if (!(page instanceof MessageListPage) || !uiSettled()) return false;
                    var rows=(List<?>)fieldValue(page,"demoRows");
                    require(rows.size()==3,"three contacts missing");
                    if(contact==0) { requestShot("demo-v5-contact-list",CHECK); next("list-shot"); }
                    else { clickContact(page,rows); next("chat"); }
                }
                case "list-shot" -> { if(!shot("demo-v5-contact-list")) return false; clickContact(page,(List<?>)fieldValue(page,"demoRows")); next("chat"); }
                case "chat" -> {
                    if (!(page instanceof ChatPage chat)) throw new IllegalStateException("contact click did not open chat");
                    require(!chat.isSplitting(),"static history is splitting");
                    var rows=(List<?>)fieldValue(chat,"messages");
                    require(rows.size()==3,"first observation did not contain full history");
                    List<String> texts=new ArrayList<>();
                    for(int j=0;j<3;j++) {texts.add((String)read(rows.get(j),"text"));require((boolean)read(rows.get(j),"isPlayer")== (j==1),"wrong side");}
                    require(texts.equals(expected.get(selectedConversation)),"crossed contact history");
                    put(CHECK,"contact-"+contact,texts);
                    if(contact==0){requestShot("demo-v5-full-history",CHECK);next("chat-shot");}
                    else backFromChat();
                }
                case "chat-shot" -> {if(!shot("demo-v5-full-history"))return false;backFromChat();}
                case "space" -> {
                    if(!named(page,"AuthorSpacePage")||!uiSettled())return false;
                    var rows=(List<?>)fieldValue(page,"rows"); require(rows.size()==1,"post missing");
                    var row=rows.getFirst(); var view=(SpaceModels.PostView)read(row,"view");
                    require(view.post().images().size()==2 && view.likeCount()==9,"post media/likes missing");
                    requestShot("demo-v5-space-media",CHECK);next("space-shot");
                }
                case "space-shot" -> {
                    if(!shot("demo-v5-space-media"))return false;
                    Object row=((List<?>)fieldValue(page,"rows")).getFirst();
                    clickAction(page,row,"comments",geometry(page,"listHeaderHeight")+geometry(page,"pad"));
                    next("detail");
                }
                case "detail" -> {
                    if(!named(page,"SpacePostPage")||!uiSettled())return false;
                    var rows=(List<?>)fieldValue(page,"commentRows");
                    require(rows.size()==1 && read(rows.getFirst(),"media")!=null,"media-only sticker comment missing");
                    put(CHECK,"mediaOnlyComment",true); next("timed");
                }
                case "timed" -> {
                    if(System.nanoTime()-since < 800_000_000L)return false;
                    if(event==0)session.putComment(new Comment(UUID.randomUUID(),post,peers.get(1),System.currentTimeMillis(),"第一条回复",root,photo));
                    if(event==1)session.like(post,peers.get(9));
                    if(event==2)session.like(post,peers.get(10));
                    if(event==3)session.putComment(new Comment(UUID.randomUUID(),post,peers.get(2),System.currentTimeMillis(),"第二条回复",root,sticker));
                    if(event==4)session.like(post,peers.get(10));
                    int count=source.likers(post).size(); require(count==new int[]{9,10,11,11,11}[event],"like count/duplicate differs");
                    require(source.comments(post).size()==(event<3?2:3),"reply sequence differs");
                    events.add(Map.of("event",event,"epochMillis",System.currentTimeMillis(),"likes",count,"comments",source.comments(post).size()));
                    event++; since=System.nanoTime();
                    if(event==5){ put(CHECK,"interleaved",List.copyOf(events));requestShot("demo-v5-replies-likes",CHECK);next("timed-shot");}
                }
                case "timed-shot" -> {
                    if(!shot("demo-v5-replies-likes"))return false;
                    Object card=fieldValue(page,"card");clickAction(page,card,"like",geometry(page,"pad")); next("likers");
                }
                case "likers" -> {
                    if(!named(page,"DemoLikePage"))return false;
                    require(((List<?>)fieldValue(page,"likers")).size()==11,"complete liker roster missing");
                    requestShot("demo-v5-liker-roster",CHECK);next("liker-shot");
                }
                case "liker-shot" -> { if(!shot("demo-v5-liker-roster"))return false; mark(CHECK,true,"three full static histories, media-only comment, timed host updates and complete liker roster");finish(mc); }
                default -> throw new IllegalStateException(phase);
            }
        } catch(Exception e){put(CHECK,"failureStage",phase);mark(CHECK,false,e.toString());finish(mc);}
        return done;
    }
    private void clickContact(Object page,List<?> rows)throws Exception{
        int index=contact==3?0:contact;
        selectedConversation=((Conversation)rows.get(index)).id();
        Object list=fieldValue(page,"list");
        var phoneList=(com.huhutalk.api.phone.ui.PhoneList<?>)list;
        int y=phoneList.itemY(index)+geometry(page,"itemH")/2;
        clickPhoneLocal(geometry(page,"width")/2,y+geometry(page,"contentTop")+PhoneOverlay.getStatusBarHeight());
    }
    private void backFromChat(){PhoneOverlay.popPage();contact++;if(contact==4){session.openSpace(local);next("space");}else next("list");}
    private void clickAction(Object page,Object card,String action,int top)throws Exception{
        Object bounds=read(read(card,"actions"),action);
        int pad=geometry(page,"pad");
        int x=pad+geometry(bounds,"left")+geometry(bounds,"width")/2;
        int y=top+geometry(card,"actionTop")+geometry(page,"controlHeight")/2-geometry(page,"scrollOffset");
        require(y>=0 && y<geometry(page,"contentViewHeight"),"action clipped: "+action);
        clickPhoneLocal(x,y+geometry(page,"contentTop")+PhoneOverlay.getStatusBarHeight());
    }
    void finish(Minecraft mc){if(done)return;done=true;try{if(session!=null)session.close();if(PhoneOverlay.isVisible())PhoneOverlay.toggle();}catch(Exception e){mark(CHECK,false,"cleanup: "+e);}}
    private boolean shot(String name){if(!isShotDone())return false;require(hasScenarioEvidence(CHECK,name+".png"),"missing shot "+name);return true;}
    private void next(String phase){this.phase=phase;since=System.nanoTime();}
    private static boolean named(Object page,String name){return page!=null&&page.getClass().getSimpleName().equals(name);}
    private static void require(boolean ok,String message){if(!ok)throw new IllegalStateException(message);}
    private static byte[] png(int color,boolean sticker)throws Exception{
        BufferedImage image=new BufferedImage(64,64,BufferedImage.TYPE_INT_ARGB);
        for(int y=0;y<64;y++)for(int x=0;x<64;x++)image.setRGB(x,y,sticker&&((x<8||x>55)||(y<8||y>55))?0:((x/8+y/8)%2==0?color:0xff283644));
        var output=new ByteArrayOutputStream();ImageIO.write(image,"png",output);return output.toByteArray();
    }
}

