package com.huhutalk.core.social;

import com.huhutalk.common.chat.GroupChat.*;
import com.huhutalk.common.chat.PaceProfile;
import org.junit.Test;
import org.junit.Rule;
import org.junit.rules.TemporaryFolder;
import java.util.*;
import static org.junit.Assert.*;
import static com.huhutalk.core.social.GroupPacePolicy.*;

/** Rotated synthetic traces with the historical marginal counts. No provider or real payer. */
public class GroupPaceComparisonTest {
    @Rule public TemporaryFolder temp=new TemporaryFolder();

    @Test public void replay() throws Exception {
        for(var p:PaceProfile.values()) for(String mode:List.of("old","capOnly","paced","quiet","aligned")){
            int judged=0, opened=0, calls=0, finalHour=0;
            for(int offset=0;offset<46;offset++){
                boolean old=mode.equals("old"), paced=!old&&!mode.equals("capOnly");
                int max=old?new int[]{1,3,8}[p.ordinal()]:p.events;
                int limit=Math.min(new int[]{20,50,100}[p.ordinal()],old?new int[]{12,32,80}[p.ordinal()]:p.calls);
                var world=temp.newFolder().toPath();
                var store=new SocialPolicyStore(world);
                var budget=store.groupEvents();
                var alice=new Member(Actor.player(UUID.randomUUID()),"Alice",null);
                var first=new Member(Actor.maid(UUID.randomUUID()),"Maid",alice.actor().id());
                var chat=new GroupChatStore(world);
                boolean ledger=offset==0;
                if(ledger){
                    store.setWorld(store.world().withBudget(limit,false,false));
                    budget.setLimit(max);
                }
                var group=ledger?chat.create(alice,UUID.randomUUID(),"Budget",List.of(first.actor()),ignored->first).group().id():UUID.randomUUID();
                var scope=new SocialPolicyStore.Scope(first.owner(),first.actor().id().toString());
                var director=new SocialPolicyStore.GroupScope(group,null);
                var clock=Progress.fresh(1);
                int used=0,events=0;
                long now=1700000000000L;
                for(int i=0;i<46 && used<limit && events<max;i++){
                    if(old && p==PaceProfile.SAVE) break; // old preset disabled proactive chat
                    int pos=(i+offset)%46;
                    boolean reply=pos%9==4, extra=pos==4;
                    int seconds=(i+1)*313;
                    clock=clock.advance(1,seconds-clock.online());
                    var slot=clock.slot(p);
                    boolean signal=!mode.equals("quiet") && (i%3==1 || mode.equals("aligned") && reply);
                    var hint=clock.select(p,signal?List.of(new Message(i+1,alice.actor(),"test",now-300000)):List.of(),now,false,false);
                    if(paced){
                        if(hint==null) continue;
                        clock=Objects.requireNonNull(clock.debit(slot,hint,true,false));
                    }
                    judged++;
                    var ticket=ledger?budget.reserve(UUID.randomUUID(),group,now):null;
                    var turn=UUID.randomUUID();
                    for(int k=0;k<(reply?(extra?3:2):1) && used<limit;k++){
                        boolean send=reply && k==(extra?2:1);
                        if(k>0 && paced){
                            if(clock.left(slot)==0) break;
                            clock=clock.debit(slot,null,false,send);
                            assertNotNull(clock);
                        }
                        if(ledger){
                            if(send){
                                assertNotNull(store.reserveGroupModel(scope,SocialPolicyStore.Stage.GROUP_OPENING,group,turn,UUID.randomUUID(),now).request());
                                assertTrue(budget.bind(ticket,turn));
                                chat.send(group,first.actor(),first.owner(),turn,"Reply "+i);
                            }else assertNotNull(store.reserveGroupModel(director,SocialPolicyStore.Stage.GROUP_JUDGMENT,k==0?turn:UUID.randomUUID(),UUID.randomUUID(),now).request());
                        }
                        if(send){
                            events++;
                            if(seconds>=10800) finalHour++;
                        }
                        used++;
                    }
                    if(ledger) budget.reconcile(ticket,chat,true);
                }
                if(ledger){
                    assertEquals(used,store.usedToday(now));
                    assertEquals(max-events,budget.balance(now).remaining());
                }
                if(paced) assertEquals(used,clock.total());
                calls+=used;
                opened+=events;
            }
            System.out.printf("PACE %s %s %d %d %d %d%n",p,mode,judged,opened,calls,finalHour);
        }
    }
}
