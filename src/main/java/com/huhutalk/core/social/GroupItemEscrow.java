package com.huhutalk.core.social;

import com.huhutalk.common.chat.GroupChat.Actor;
import com.huhutalk.common.chat.GroupChat.Group;
import com.huhutalk.common.chat.GroupChat.Member;
import com.huhutalk.common.chat.PlayerItemMessage;

import java.nio.charset.StandardCharsets;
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
        if (slots.isEmpty() || stacks.size() != slots.size()
                || parent != null && (targets.size() != 1 || split || stage == Stage.PREPARED)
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

    static UUID shareRequest(UUID parent, Actor target) {
        return UUID.nameUUIDFromBytes(("huhutalk:group-item-share:" + parent + ":" + target.id())
                .getBytes(StandardCharsets.UTF_8));
    }

    List<GroupItemEscrow> shares(UUID group) {
        var result = new java.util.ArrayList<GroupItemEscrow>();
        for (int target = 0; target < targets.size(); target++) {
            var portions = new java.util.ArrayList<PlayerItemMessage.Stack>();
            var portionSlots = new java.util.ArrayList<Integer>();
            int offset = 0;
            for (int slot = 0; slot < stacks.size(); slot++) {
                var stack = stacks.get(slot);
                int remainder = stack.count() % targets.size();
                int share = stack.count() / targets.size()
                        + (Math.floorMod(target - offset, targets.size()) < remainder ? 1 : 0);
                offset = (offset + remainder) % targets.size();
                if (share == 0) continue;
                portions.add(new PlayerItemMessage.Stack(stack.itemId(), share, stack.stackNbt()));
                portionSlots.add(slots.get(slot));
            }
            if (portions.isEmpty()) throw new IllegalArgumentException("Not enough items for every selected maid");
            var member = targets.get(target);
            UUID childRequest = shareRequest(id, member.actor());
            result.add(new GroupItemEscrow(id(group, sender, childRequest), childRequest, sender, expires,
                    text, portionSlots, List.of(member), portions, Stage.OPEN, null, id, false));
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
