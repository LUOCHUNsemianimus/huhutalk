package com.huhutalk.core.social;

import com.huhutalk.common.chat.GroupChat.*;
import com.huhutalk.core.social.GroupChatWorldSnapshot.*;
import com.huhutalk.core.social.GroupPacePolicy.*;
import org.junit.Test;
import java.util.*;
import static org.junit.Assert.*;
import static com.huhutalk.core.social.GroupChatPerspective.*;

public class GroupChatPerspectiveTest {
    private final Member owner=new Member(Actor.player(UUID.randomUUID()),"Player",null);
    private final Member one=new Member(Actor.maid(UUID.randomUUID()),"Maid",owner.actor().id());
    private final Member two=new Member(Actor.maid(UUID.randomUUID()),"Maid",owner.actor().id());
    private final Group group=new Group(UUID.randomUUID(),"test",List.of(owner,one,two));

    private ActorState state(Member member, Behavior behavior) {
        return new ActorState(member.actor(),Readiness.READY,"private-task",behavior,
                behavior==Behavior.FOLLOWING_OWNER,null,null,null,1);
    }

    @Test public void swapWorkersAndSpeakersWithIdenticalNames() {
        for (var worker:List.of(one,two)) {
            var other=worker==one?two:one;
            var facts=List.of(observe(group,owner.actor(),worker,state(worker,Behavior.WORKING)),
                    observe(group,owner.actor(),other,state(other,Behavior.FOLLOWING_OWNER)));
            var work=topics(facts,new Hint(Topic.WORKING,0));
            var follow=topics(facts,new Hint(Topic.FOLLOWING_OWNER,0));
            assertEquals(1,work.size());
            assertEquals(worker.actor(),work.getFirst().actor());
            assertEquals(other.actor(),follow.getFirst().actor());
            assertEquals(Relation.SELF,view(worker.actor(),work,facts).topicSubjects().getFirst().relation());
            assertEquals(Relation.OTHER_MAID,view(other.actor(),work,facts).topicSubjects().getFirst().relation());
            assertEquals(Relation.SELF,view(other.actor(),follow,facts).topicSubjects().getFirst().relation());
            assertEquals(Relation.OTHER_MAID,view(worker.actor(),follow,facts).topicSubjects().getFirst().relation());
            assertFalse(new com.google.gson.Gson().toJson(work).contains("private-task"));
        }
    }

    @Test public void noStaleStateOrReassignmentAfterSwap() {
        var before=observe(group,owner.actor(),one,state(one,Behavior.WORKING));
        var now=List.of(observe(group,owner.actor(),one,state(one,Behavior.RESTING)),
                observe(group,owner.actor(),two,state(two,Behavior.WORKING)));
        assertTrue(view(one.actor(),List.of(before),now).topicSubjects().isEmpty());
        assertTrue(view(two.actor(),List.of(before),List.of()).topicSubjects().isEmpty());
        assertTrue(topics(now,new Hint(Topic.PUBLIC_TALK,1)).isEmpty());
        assertTrue(topics(now,null).isEmpty());
    }

    @Test public void noPlayerOrHiddenState() {
        var stranger=new Member(Actor.player(UUID.randomUUID()),"Other",null);
        var shared=new Group(group.id(),group.name(),List.of(owner,one,two,stranger));
        var work=state(one,Behavior.WORKING);
        assertNull(observe(group,owner.actor(),two,work));
        assertNull(observe(group,owner.actor(),owner,state(owner,Behavior.WORKING)));
        assertNull(observe(group,stranger.actor(),one,work));
        assertNull(observe(shared,owner.actor(),one,work));
        assertNull(observe(group,owner.actor(),one,ActorState.unknown(one.actor(),"hidden",1)));
    }

    @Test public void twoWorkersRetainIndependentIdentities() {
        var both=List.of(observe(group,owner.actor(),one,state(one,Behavior.WORKING)),
                observe(group,owner.actor(),two,state(two,Behavior.WORKING)));
        var result=view(two.actor(),topics(both,new Hint(Topic.WORKING,0)),both);
        assertEquals(List.of(Relation.OTHER_MAID,Relation.SELF),result.topicSubjects().stream()
                .map(Attribution::relation).toList());
    }
}
