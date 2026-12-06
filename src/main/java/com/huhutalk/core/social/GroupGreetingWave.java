package com.huhutalk.core.social;

import com.huhutalk.common.chat.GroupChat.Actor;
import com.huhutalk.common.chat.GroupChat.Group;
import com.huhutalk.common.chat.GroupChat.Member;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.stream.Stream;

/** A committed join and its original participant scope, ordered by the membership commit. */
record GroupGreetingWave(UUID group, UUID initiator, UUID request, long joinedAfter,
                         List<Member> newcomers, List<Member> existing, boolean invalidated, boolean creationOrigin) {
    GroupGreetingWave(UUID group, UUID initiator, UUID request, long joinedAfter,
                      List<Member> newcomers, List<Member> existing, boolean invalidated) {
        this(group, initiator, request, joinedAfter, newcomers, existing, invalidated, false);
    }

    GroupGreetingWave {
        newcomers = List.copyOf(newcomers);
        existing = List.copyOf(existing);
    }

    UUID id() {
        return UUID.nameUUIDFromBytes(((creationOrigin ? "huhutalk:create-greeting:" : "huhutalk:greeting:") + group + ":" + initiator + ":" + request)
                .getBytes(StandardCharsets.UTF_8));
    }

    UUID step(Actor actor) {
        return UUID.nameUUIDFromBytes((id() + ":greeting-step:" + actor.id())
                .getBytes(StandardCharsets.UTF_8));
    }

    Stream<Member> scope() {
        return Stream.concat(newcomers.stream(), existing.stream());
    }

    boolean matches(Group current) {
        return group.equals(current.id()) && scope().allMatch(member -> {
            var present = current.member(member.actor());
            return present != null && Objects.equals(member.owner(), present.owner());
        });
    }

    GroupGreetingWave invalidate() {
        return invalidated ? this : new GroupGreetingWave(group, initiator, request, joinedAfter,
                newcomers, existing, true, creationOrigin);
    }
}
