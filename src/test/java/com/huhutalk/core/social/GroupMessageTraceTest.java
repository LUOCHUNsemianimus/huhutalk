package com.huhutalk.core.social;

import com.huhutalk.network.GroupTracePayloads.*;
import java.util.UUID;
import org.junit.Test;
import static org.junit.Assert.*;

public class GroupMessageTraceTest {
    private final GroupMessageTrace traces = new GroupMessageTrace();
    private final UUID group = UUID.randomUUID(), player = UUID.randomUUID(), other = UUID.randomUUID();

    @Test public void isolatedAndBounded() {
        for (int i=1;i<=20;i++) traces.begin(group,player,i,i,0);
        assertTrue(traces.read(other,player,1).isEmpty());
        assertTrue(traces.read(group,other,1).isEmpty());
        var list = traces.read(group,player,1);
        assertEquals(8,list.size());
        assertEquals(20,list.getFirst().sequence());
        assertEquals(13,list.getLast().sequence());
        for (int i=0;i<256;i++) traces.begin(UUID.randomUUID(),player,1,1,1);
        assertTrue(traces.read(group,player,1).isEmpty());
    }

    @Test public void revokedAndExpiredCallbacksCannotRestoreRows() {
        var old = traces.begin(group,player,1,1,0);
        traces.forget(group);
        old.mark(State.PUBLISHED);
        assertTrue(traces.read(group,player,1).isEmpty());
        var next = traces.begin(group,player,2,2,0);
        next.mark(State.QUEUED);
        assertEquals(State.UNCONFIRMED,traces.read(group,player,90_000_000_000L).getFirst().state());
        assertTrue(traces.read(group,player,600_000_000_000L).isEmpty());
        traces.expire(600_000_000_000L);
        next.mark(State.FAILED);
        assertTrue(traces.read(group,player,0).isEmpty());
    }

    @Test public void preferEvidenceOverSupersessionAndSuccessOverPartialFailure() {
        var a = traces.begin(group,player,1,1,0);
        a.mark(State.QUEUED);
        a.mark(State.MISSING_CREDENTIAL);
        a.mark(State.REPLACED);
        assertEquals(State.MISSING_CREDENTIAL,a.snapshot(1).state());
        a.mark(State.PUBLISHED);
        a.mark(State.FAILED);
        assertEquals(State.PUBLISHED,a.snapshot(2).state());
    }

    @Test public void noPayloadText() {
        assertEquals(3,Row.class.getRecordComponents().length);
        assertEquals(2,Request.class.getRecordComponents().length);
        assertThrows(IllegalArgumentException.class,() -> new Result(player,group,true,
                java.util.Collections.nCopies(9,new Row(1,1,State.PUBLISHED))));
    }

    @Test public void candidatesCarryOnlyValidatedRows() {
        var b = new net.minecraft.network.RegistryFriendlyByteBuf(io.netty.buffer.Unpooled.buffer(),
                net.minecraft.core.RegistryAccess.EMPTY);
        try {
            var result = new Result(player,group,true,java.util.List.of(new Row(42,1,State.SILENT)));
            var candidates = new Candidates(result,java.util.List.of("marker text"));
            assertFalse(candidates.toString().contains("marker"));
            Candidates.CODEC.encode(b,candidates);
            assertEquals(candidates,Candidates.CODEC.decode(b));
            assertFalse(b.isReadable());
            assertThrows(IllegalArgumentException.class,() -> new Candidates(result,java.util.List.of()));
            assertThrows(IllegalArgumentException.class,() -> new Candidates(
                    new Result(player,group,false,java.util.List.of()),java.util.List.of("hidden")));
        } finally { b.release(); }
    }

    @Test public void revalidateSourceAndVisibility() throws Exception {
        var path = java.nio.file.Files.createTempDirectory("trace-owner");
        var store = new GroupChatStore(path);
        var alice = new com.huhutalk.common.chat.GroupChat.Member(
                com.huhutalk.common.chat.GroupChat.Actor.player(player),"Alice",null);
        var bob = new com.huhutalk.common.chat.GroupChat.Member(
                com.huhutalk.common.chat.GroupChat.Actor.player(other),"Bob",null);
        var id = store.create(alice,UUID.randomUUID(),"Trace",java.util.List.of(bob.actor()),ignored -> bob).group().id();
        var message = store.send(id,alice.actor(),null,UUID.randomUUID(),"private test marker").message();
        var row = new Row(message.sequence(),message.timestampMillis(),State.QUEUED);
        var rows = java.util.List.of(row);
        assertEquals(message.text(),store.traceTexts(id,alice.actor(),rows).get(row.sequence()));
        assertTrue(store.traceTexts(id,bob.actor(),rows).isEmpty());
        assertTrue(store.traceTexts(id,alice.actor(),java.util.List.of(new Row(row.sequence(),1,State.QUEUED))).isEmpty());
        assertThrows(SecurityException.class,() -> store.traceTexts(id,
                com.huhutalk.common.chat.GroupChat.Actor.player(UUID.randomUUID()),rows));
        store.clear(id,alice.actor(),row.sequence());
        assertTrue(store.traceTexts(id,alice.actor(),rows).isEmpty());
    }
}
