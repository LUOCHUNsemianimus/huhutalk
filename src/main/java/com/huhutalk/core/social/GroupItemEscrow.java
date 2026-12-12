package com.huhutalk.core.social;

import com.huhutalk.common.chat.GroupChat.Actor;
import com.huhutalk.common.chat.GroupChat.Group;
import com.huhutalk.common.chat.GroupChat.Member;
import com.huhutalk.common.chat.PlayerItemMessage;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

record GroupItemEscrow(UUID id, UUID request, Actor sender, long expires, String text, List<Integer> slots,
                       List<Member> targets, List<PlayerItemMessage.Stack> stacks, Stage stage, Delivery delivery,
                       UUID parent, boolean split) {
    GroupItemEscrow(UUID id, UUID request, Actor sender, long expires, String text, List<Integer> slots,
                    List<Member> targets, List<PlayerItemMessage.Stack> stacks, Stage stage, Delivery delivery) {
        this(id, request, sender, expires, text, slots, targets, stacks, stage, delivery, null, false);
    }
    static final long LIFETIME = 72_000;

    enum Stage { PREPARED, OPEN, CLAIMING, RETURN, RETURNING, CLAIMED, RETURNED }

    /** The physical entity identifies the exact inventory involved even if a maid is reincarnated. */
    record Delivery(Member recipient, UUID entity, UUID receipt) {
        Delivery {
            Objects.requireNonNull(recipient);
            Objects.requireNonNull(entity);
            Objects.requireNonNull(receipt);
        }
    }

    GroupItemEscrow {
        Objects.requireNonNull(id);
        Objects.requireNonNull(request);
        Objects.requireNonNull(sender);
        Objects.requireNonNull(text);
        Objects.requireNonNull(stage);
        slots = List.copyOf(slots);
        targets = List.copyOf(targets);
        stacks = List.copyOf(stacks);
        if (parent != null && (split || targets.size() != 1 || stage == Stage.PREPARED)
                || slots.isEmpty() || stacks.size() != slots.size()
                || ((stage == Stage.CLAIMING || stage == Stage.RETURNING) != (delivery != null))) {
            throw new IllegalArgumentException("Invalid group item escrow");
        }
    }

    static UUID id(UUID group, Actor sender, UUID request) {
        return UUID.nameUUIDFromBytes(("huhutalk:group-item:" + group + ":" + sender.id() + ":" + request)
                .getBytes(StandardCharsets.UTF_8));
    }

    GroupItemEscrow advance(Stage next, Delivery intent) {
        return new GroupItemEscrow(id, request, sender, expires, text, slots, targets, stacks, next, intent, parent, split);
    }

    static UUID shareRequest(UUID parent, Actor recipient) {
        return UUID.nameUUIDFromBytes(("huhutalk:item-share:" + parent + ":" + recipient.id())
                .getBytes(StandardCharsets.UTF_8));
    }

    List<GroupItemEscrow> shares(UUID group) {
        var result = new ArrayList<GroupItemEscrow>();
        int recipients = targets.size();
        int offset = 0;
        for (int i = 0; i < recipients; i++) {
            var member = targets.get(i);
            var contents = new ArrayList<PlayerItemMessage.Stack>();
            var sourceSlots = new ArrayList<Integer>();
            for (int j = 0; j < stacks.size(); j++) {
                var stack = stacks.get(j);
                int count = stack.count() / recipients
                        + (Math.floorMod(i - offset, recipients) < stack.count() % recipients ? 1 : 0);
                offset = (offset + stack.count() % recipients) % recipients;
                if (count == 0) continue;
                contents.add(new PlayerItemMessage.Stack(stack.itemId(), count, stack.stackNbt()));
                sourceSlots.add(slots.get(j));
            }
            if (contents.isEmpty()) throw new IllegalArgumentException("Too few items for selected maids");
            UUID child = shareRequest(id, member.actor());
            result.add(new GroupItemEscrow(id(group, sender, child), child, sender, expires, text,
                    sourceSlots, List.of(member), contents, Stage.OPEN, null, id, false));
            offset = 0;
        }
        return List.copyOf(result);
    }

    boolean expired(long gameTime) { return gameTime >= expires; }

    boolean eligible(Group group, Member member) {
        var current = group.member(member.actor());
        return current != null && Objects.equals(current.owner(), member.owner())
                && (targets.isEmpty() || targets.stream().anyMatch(target -> target.actor().equals(member.actor())
                        && Objects.equals(target.owner(), member.owner())));
    }

    boolean active() { return stage != Stage.CLAIMED && stage != Stage.RETURNED; }
}
