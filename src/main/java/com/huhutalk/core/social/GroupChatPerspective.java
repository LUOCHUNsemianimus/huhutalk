package com.huhutalk.core.social;

import com.huhutalk.common.chat.GroupChat.Actor;
import com.huhutalk.common.chat.GroupChat.Group;
import com.huhutalk.common.chat.GroupChat.Kind;
import com.huhutalk.common.chat.GroupChat.Member;
import com.huhutalk.core.social.GroupChatWorldSnapshot.ActorState;
import com.huhutalk.core.social.GroupChatWorldSnapshot.Behavior;
import java.util.List;

/** Transient attribution for the text director. Never infer a player's state from a maid. */
final class GroupChatPerspective {
    private GroupChatPerspective() {}

    static final String DIRECTOR = """
            Each state belongs only to its actorId. topicSubjects are observations, not assigned speakers.
            For a work or following topic, prefer the subject sharing their own experience. Name the subject
            and viewpoint in purpose. Another speaker may react to that named maid. No player state is implied.
            Do not assume a specific job from WORKING or a completed event from a task setting.
            """;
    static final String SPEAKER = """
            You are perspective.speaker, never the player. Only selfState or worldState.actor describes YOU.
            When your own work is the topic, use first person (我) for your work or a wish for your break.
            Keep the player's actual question first. Do not turn unrelated replies into work updates.
            SELF marks your own observation. OTHER_MAID is a different maid: name her, never transfer
            her state to yourself or the player. If no player observation is given, their activity is unknown.
            FOLLOWING_OWNER means the maid follows her owner. Ownership does not imply the owner is busy.
            Never project your own activities or feelings onto the addressee. The current state overrides the director's purpose.
            With no supporting facts, share a preference or wish instead. Never expose internal IDs.
            """;

    record Subject(Actor actor, String name, Behavior behavior) {}
    enum Relation { SELF, OTHER_MAID }
    record Attribution(Subject subject, Relation relation) {}
    record View(Actor speaker, List<Attribution> topicSubjects) {}

    static Subject observe(Group group, Actor viewer, Member member, ActorState facts) {
        if (member.actor().kind()!=Kind.MAID || !member.actor().equals(facts.actor())
                || !ActorState.permits(group,viewer,member) || facts.behavior()==Behavior.UNKNOWN) return null;
        return new Subject(member.actor(),member.name(),facts.behavior());
    }

    static List<Subject> topics(List<Subject> observed, GroupPacePolicy.Hint hint) {
        if (hint==null) return List.of();
        return observed.stream().filter(s -> switch(hint.kind()) {
            case WORKING -> s.behavior()==Behavior.WORKING;
            case FOLLOWING_OWNER -> s.behavior()==Behavior.FOLLOWING_OWNER;
            default -> false;
        }).toList();
    }

    // Keep only subjects still observed with the same identity and behavior at generation time.
    static View view(Actor speaker, List<Subject> planned, List<Subject> current) {
        return new View(speaker,planned.stream().filter(current::contains)
                .map(s -> new Attribution(s,s.actor().equals(speaker) ? Relation.SELF : Relation.OTHER_MAID))
                .toList());
    }
}
