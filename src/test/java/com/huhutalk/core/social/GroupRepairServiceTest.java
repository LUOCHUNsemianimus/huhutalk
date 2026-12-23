package com.huhutalk.core.social;

import com.huhutalk.common.chat.GroupChat.*;
import com.huhutalk.core.social.GroupRepairService.*;
import com.huhutalk.core.social.groupdialogue.GroupPaymentService.*;
import com.huhutalk.network.GroupRepairPayloads.*;
import com.huhutalk.network.GroupRepairPayloads.Request;
import com.huhutalk.network.GroupRepairPayloads.Status;
import com.huhutalk.phone.pages.GroupRepairPage;
import net.minecraft.core.RegistryAccess;
import net.minecraft.network.RegistryFriendlyByteBuf;
import io.netty.buffer.Unpooled;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import java.util.*;
import java.nio.file.Path;
import static org.junit.Assert.*;
import static com.huhutalk.core.social.GroupRepairService.*;

public class GroupRepairServiceTest {
    @Rule public TemporaryFolder temp = new TemporaryFolder();
    private final UUID owner = UUID.randomUUID(), id = UUID.randomUUID();
    private final Group group = new Group(id,"Test",List.of(new Member(Actor.player(owner),"A",null),
            new Member(Actor.maid(UUID.randomUUID()),"M",owner)));
    private final LimitKey payer = new LimitKey(owner,0,1,1,50,false);

    @Test public void intentAndScope() {
        assertEquals(Topic.REPLIES,GroupRepairPage.intent("群里的女仆怎么不回复？",false));
        assertEquals(Topic.OPENING,GroupRepairPage.intent("她为什么不主动发言",true));
        assertEquals(Topic.REPLIES,GroupRepairPage.intent("group not replying",false));
        assertNull(GroupRepairPage.intent("私聊不回复",true));
        assertNull(GroupRepairPage.intent("群里 @ 女仆不回复",true));
        assertNull(GroupRepairPage.intent("怎么不回复",false));
        assertNull(GroupRepairPage.intent("帮我配置群聊",false));
    }

    @Test public void noRepairForOtherBlockers() {
        Scheduling old = new Scheduling(false,0,0);
        assertEquals(Fix.START_ONE,propose(Topic.OPENING,Set.of(Check.OFF),TextState.READY,false,old));
        assertEquals(Fix.START,propose(Topic.OPENING,Set.of(Check.OFF),TextState.READY,true,old));
        assertEquals(Fix.ONE_REPLY,propose(Topic.REPLIES,Set.of(Check.ZERO),TextState.READY,false,old));
        assertEquals(Fix.NONE,propose(Topic.REPLIES,Set.of(Check.ZERO),TextState.READY,true,old));
        for (var c : Check.values()) {
            if (c == Check.OFF || c == Check.ZERO) continue;
            assertEquals(c.name(),Fix.NONE,propose(Topic.OPENING,Set.of(Check.OFF,c),TextState.READY,false,old));
            assertEquals(c.name(),Fix.NONE,propose(Topic.REPLIES,Set.of(Check.ZERO,c),TextState.READY,false,old));
        }
        for (var s : TextState.values()) if (s!=TextState.READY)
            assertEquals(Fix.NONE,propose(Topic.OPENING,Set.of(Check.OFF),s,true,old));
    }

    private Guard guard(Path path,Fix fix,LimitKey key) throws Exception {
        var s = GroupChatSchedulingSettings.load(path,false);
        return new Guard(group,fix==Fix.ONE_REPLY?Topic.REPLIES:Topic.OPENING,s.forGroup(id),s.textSnapshot(id),
                GroupChatSchedulingSettings.ordinaryScope(path,id),s.idleScope(id),s.idleTextSnapshot(id),
                s.autonomySnapshot(id),key,fix,null);
    }

    @Test public void ticketRejectsReplayContextAndExpiredApproval() throws Exception {
        var path = temp.newFolder().toPath();
        var token = UUID.randomUUID();
        var t = new Ticket(token,500,guard(path,Fix.START,payer));
        var r = new Request(UUID.randomUUID(),id,Topic.OPENING,token);
        assertTrue(t.matches(r,499));
        assertFalse(t.matches(r,500));
        assertFalse(t.matches(new Request(r.id(),UUID.randomUUID(),r.topic(),token),1));
        assertFalse(t.matches(new Request(r.id(),id,Topic.REPLIES,token),1));
        assertFalse(t.matches(new Request(r.id(),id,Topic.OPENING,UUID.randomUUID()),1));
    }

    @Test public void changeOnlyAuthorizedField() throws Exception {
        var path = temp.newFolder().toPath();
        var s = GroupChatSchedulingSettings.load(path,false);
        GroupChatSchedulingSettings.update(path,id,s.forGroup(id),new Scheduling(false,0,2));
        var g = guard(path,Fix.ONE_REPLY,payer);
        var paused = guard(path,Fix.ONE_REPLY,new LimitKey(owner,0,1,1,50,true));
        var other = guard(path,Fix.ONE_REPLY,new LimitKey(UUID.randomUUID(),0,1,1,50,false));
        assertThrows(IllegalStateException.class,() -> apply(path,g,paused));
        assertThrows(IllegalStateException.class,() -> apply(path,paused,paused));
        assertThrows(IllegalStateException.class,() -> apply(path,other,other));
        apply(path,g,g);
        var h = guard(path,Fix.START,payer);
        assertEquals(1,h.text().profile().participants());
        assertEquals(g.schedule(),h.schedule());
        assertThrows(IllegalStateException.class,() -> apply(path,g,h));
        apply(path,h,h);
        var updated = guard(path,Fix.NONE,payer);
        assertEquals(new Scheduling(true,0,2),updated.schedule());
        assertEquals(h.text(),updated.text());
        assertEquals(h.timing().profile().openingIdleSeconds(),updated.timing().profile().openingIdleSeconds());
        assertEquals(h.timing().profile().greeting(),updated.timing().profile().greeting());
    }

    @Test public void wireRoundTrip() {
        var b = new RegistryFriendlyByteBuf(Unpooled.buffer(),RegistryAccess.EMPTY);
        try {
            for (var topic : Topic.values()) for (var fix : Fix.values()) {
                var token = fix==Fix.NONE?null:UUID.randomUUID();
                var req = new Request(UUID.randomUUID(),id,topic,token);
                Request.CODEC.encode(b,req);
                assertEquals(req,Request.CODEC.decode(b));
                var report = new Report("Test",Funding.SOLE,TextState.MISSING_CREDENTIAL,EnumSet.allOf(Check.class),
                        0,1,-1,120,0,fix,token);
                var r = new Result(req.id(),id,topic,Status.OK,report);
                Result.CODEC.encode(b,r);
                assertEquals(r,Result.CODEC.decode(b));
                assertFalse(b.isReadable());
            }
        } finally { b.release(); }
    }
}
