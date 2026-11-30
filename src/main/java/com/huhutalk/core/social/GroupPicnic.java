package com.huhutalk.core.social;

import com.huhutalk.common.SystemText;
import com.huhutalk.HuhuTalk;
import com.huhutalk.common.chat.GroupChat.Actor;
import com.huhutalk.common.chat.GroupChat.Group;
import com.huhutalk.common.chat.GroupChat.Kind;
import com.huhutalk.common.chat.GroupChat.Member;
import com.huhutalk.common.chat.GroupChat.Message;
import com.huhutalk.core.social.GroupActivity.Consent;
import com.huhutalk.core.social.GroupActivity.End;
import com.huhutalk.core.social.GroupActivity.Participation;
import com.huhutalk.core.social.GroupActivity.Phase;
import com.huhutalk.core.social.GroupActivity.Place;
import com.huhutalk.core.social.GroupActivity.Plan;
import com.huhutalk.core.social.GroupActivity.Priority;
import com.huhutalk.core.social.GroupActivityService.Delivery;
import com.huhutalk.core.social.GroupActivityService.Gathering;
import com.huhutalk.core.archive.ArchiveException;
import com.huhutalk.core.archive.ArchiveService;
import com.huhutalk.core.social.SocialPolicyStore.Scope;
import com.huhutalk.core.space.SpaceService;
import com.huhutalk.integration.maid.MaidGroupChatMembers;
import com.huhutalk.integration.maid.MaidModPresence;
import com.huhutalk.integration.maid.MaidPicnicMovement;
import com.huhutalk.integration.maid.MaidSocialModel;
import com.huhutalk.integration.maid.MaidSpacePublishing;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;

/** Applies the picnic journal to live navigation and settles observed gatherings. */
public final class GroupPicnic {
    private static final String PREFIX = "gui.huhutalk.group_chat.picnic.";
    private static final String COMMAND = "/picnic";
    private static final int DEPARTURE_DELAY = 30;
    private static final int DURATION = 20 * 120;

    private GroupPicnic() {}

    static boolean isCommand(Group group, String body) {
        return MaidModPresence.isLoaded() && group.members().stream().anyMatch(member -> member.actor().kind() == Kind.MAID)
                && (body.strip().equals(COMMAND) || body.strip().startsWith(COMMAND + " "));
    }

    static void handle(ServerPlayer player, Group group, long sequence, String body) throws IOException {
        var words = body.strip().split("\\s+");
        var server = player.getServer();
        var service = SpaceService.groupActivities(server);
        if (words.length == 1) {
            UUID id = proposalId(group.id(), sequence);
            var current = service.find(id);
            if (current.isPresent()) return;
            propose(player, group, service, id);
            return;
        }
        if (words.length > 3 || !List.of("status", "contact", "recall", "cancel").contains(words[1])) {
            tell(player, "help");
            return;
        }
        var activity = select(service, group, words.length == 3 ? words[2] : null);
        if (activity == null) {
            tell(player, "unavailable");
            return;
        }
        if (words[1].equals("cancel")) {
            tell(player, service.cancel(activity.plan().id(), player.getUUID()) ? "cancelled" : "unavailable");
            return;
        }
        if (words[1].equals("recall")) {
            boolean recalled = false;
            for (var member : activity.members()) {
                if (member.consent() != Consent.ACCEPTED || !member.scope().owner().equals(player.getUUID())) continue;
                recalled |= service.recall(activity.plan().id(), player.getUUID(), member.scope());
            }
            tell(player, recalled ? "recalled" : "unavailable");
            return;
        }
        boolean contacted = false;
        for (var member : activity.members()) {
            if (!member.scope().owner().equals(player.getUUID()) || !member.occupied()) continue;
            Entity maid = live(server, member);
            if (maid == null || !MaidSpacePublishing.hasPhone(maid)) continue;
            boolean returning = member.participation() == Participation.RETURNING;
            if (returning && words[1].equals("contact")) continue;
            var place = MaidPicnicMovement.position(maid);
            var status = returning ? "returning"
                    : MaidPicnicMovement.arrived(maid, activity.plan().destination()) ? "arrived" : "walking";
            GroupChatService.sendAsMaid(server, maid, group.id(), key(group.id(), "position/" + sequence),
                    SystemText.of(PREFIX + status, place.position().x(), place.position().y(), place.position().z(), place.dimension()));
            contacted = true;
        }
        if (!contacted) tell(player, "unavailable");
    }

    private static GroupActivity select(GroupActivityService service, Group group, String id) {
        if (id == null) {
            return service.inProgress().stream().filter(activity -> activity.plan().groupId().equals(group.id()))
                    .max(Comparator.comparingLong((GroupActivity activity) -> activity.plan().startsAt())
                            .thenComparing(activity -> activity.plan().id())).orElse(null);
        }
        try {
            return service.find(UUID.fromString(id)).filter(activity -> activity.plan().groupId().equals(group.id()))
                    .orElse(null);
        } catch (IllegalArgumentException invalidId) {
            return null;
        }
    }

    private static void propose(ServerPlayer player, Group group, GroupActivityService service, UUID id) throws IOException {
        var server = player.getServer();
        var policy = SpaceService.socialPolicy(server);
        var roster = group.members().stream().filter(member -> member.actor().kind() == Kind.MAID).toList();
        if (roster.size() < GroupActivity.MIN_PARTICIPANTS
                || service.inProgress().stream().anyMatch(activity -> activity.plan().groupId().equals(group.id()))) {
            tell(player, "unavailable");
            return;
        }
        var willing = willingMaids(server, policy, roster);
        var host = willing.entrySet().stream().filter(entry -> entry.getKey().owner().equals(player.getUUID()))
                .findFirst().orElse(null);
        if (host == null) {
            tell(player, "unavailable");
            return;
        }
        var destination = choosePlace(host.getValue(), willing, 1);
        if (destination == null) {
            tell(player, "no_place");
            return;
        }
        var plan = plan(server, group.id(), id, host.getKey(), roster, destination);
        if (!service.propose(plan)) {
            tell(player, "unavailable");
            return;
        }
        var target = destination.position();
        GroupChatService.sendAsMaid(server, host.getValue(), group.id(), key(id, "invite"),
                SystemText.of(PREFIX + "invite", target.x(), target.y(), target.z(), id.toString()));
        decide(server, group, service, service.find(id).orElseThrow());
    }

    record Opportunity(Member organizer, List<Member> invitees, Place destination) {}

    static boolean allowsAutonomous(GroupChatSchedulingSettings settings, Group group, Member organizer,
                                    SocialPolicyStore policy) {
        return organizer.equals(group.member(organizer.actor())) && organizer.actor().kind() == Kind.MAID
                && settings.allows(group.id(), true) && !settings.disabledMaids().contains(organizer.actor().id())
                && policy.activityPermissions(scope(organizer)).autonomousOuting();
    }

    static Opportunity autonomousOpportunity(MinecraftServer server, Group group, Member organizer, Entity host,
                                             GroupChatSchedulingSettings settings, SocialPolicyStore policy)
            throws IOException {
        if (!allowsAutonomous(settings, group, organizer, policy)) return null;
        var service = SpaceService.groupActivities(server);
        var activities = service.inProgress();
        if (activities.stream().anyMatch(activity -> activity.plan().groupId().equals(group.id()))) return null;
        var reserved = activities.stream().flatMap(activity -> activity.members().stream().filter(member ->
                        member.occupied() || (activity.phase() == Phase.PLANNED
                        && (member.consent() == Consent.PENDING || member.consent() == Consent.ACCEPTED))))
                .map(member -> member.scope().maidId()).collect(Collectors.toSet());
        var eligible = group.members().stream().filter(member -> member.actor().kind() == Kind.MAID
                && !settings.disabledMaids().contains(member.actor().id())
                && !reserved.contains(member.actor().id().toString())).toList();
        if (eligible.size() < GroupActivity.MIN_PARTICIPANTS) return null;

        var willing = willingMaids(server, policy, eligible);
        willing.entrySet().removeIf(entry -> !service.observes(scope(entry.getKey()), entry.getValue().getUUID()));
        if (willing.get(organizer) != host || willing.size() < GroupActivity.MIN_PARTICIPANTS) return null;
        var destination = choosePlace(host, willing, GroupActivity.MIN_PARTICIPANTS);
        return destination == null ? null : new Opportunity(organizer, List.copyOf(willing.keySet()), destination);
    }

    static void recordAutonomous(MinecraftServer server, Group group, Message message, Opportunity opportunity)
            throws IOException {
        if (!message.sender().equals(opportunity.organizer().actor())) {
            throw new SecurityException("Picnic proposal must come from its organizer");
        }
        UUID id = proposalId(group.id(), message.sequence());
        var service = SpaceService.groupActivities(server);
        if (service.find(id).isPresent()) return;
        var plan = plan(server, group.id(), id, opportunity.organizer(), opportunity.invitees(), opportunity.destination());
        if (!service.propose(plan)) throw new SecurityException("Picnic organizer is no longer eligible");
        decide(server, group, service, service.find(id).orElseThrow());
    }

    private static Plan plan(MinecraftServer server, UUID group, UUID id, Member organizer, List<Member> invitees,
                             Place destination) {
        long startsAt = server.overworld().getGameTime() + DEPARTURE_DELAY;
        return new Plan(id, GroupActivity.Source.SIMULATED, group, scope(organizer),
                invitees.stream().map(GroupPicnic::scope).toList(), destination, startsAt, startsAt + DURATION);
    }

    private static Map<Member, Entity> willingMaids(MinecraftServer server, SocialPolicyStore policy,
                                                   List<Member> roster) {
        var willing = new LinkedHashMap<Member, Entity>();
        for (Member member : roster) {
            Entity maid = MaidGroupChatMembers.find(server, member);
            if (maid != null && willing(server, policy, member, maid)) willing.put(member, maid);
        }
        return willing;
    }

    private static Place choosePlace(Entity host, Map<Member, Entity> willing, int minimum) {
        Place best = null;
        int bestCount = 0;
        for (Place place : MaidPicnicMovement.candidates(host)) {
            if (!MaidPicnicMovement.canReach(host, place)) continue;
            int count = 1;
            for (Entity maid : willing.values()) {
                if (maid != host && MaidPicnicMovement.canReach(maid, place)) count++;
            }
            if (count == willing.size()) return place;
            if (count > bestCount) {
                best = place;
                bestCount = count;
            }
        }
        return bestCount >= minimum ? best : null;
    }

    private static boolean willing(MinecraftServer server, SocialPolicyStore policy, Member member, Entity maid) {
        var scope = scope(member);
        var permission = policy.activityPermissions(scope);
        if (!permission.autonomousOuting() || !MaidPicnicMovement.canLeave(maid)
                || MaidGroupChatMembers.busy(server, member, maid)) return false;
        Priority priority = MaidSpacePublishing.observeGroupActivity(maid).priority();
        var persona = MaidSocialModel.roleTemplate(maid).flatMap(role -> policy.persona(scope, SocialPersona.fingerprint(role)));
        return accepts(priority, permission.pauseWork(), persona.orElse(null));
    }

    static boolean accepts(Priority priority, boolean pauseWork, SocialPersona persona) {
        if (priority == Priority.PLAYER || (priority == Priority.WORK && !pauseWork)) return false;
        if (persona == null) return true;
        double willingness = 0.6 * persona.groupParticipation() + 0.25 * persona.adventureInclination()
                + 0.15 * (1.0 - persona.homeInclination());
        return willingness >= (priority == Priority.WORK ? 0.65 : 0.45);
    }

    private static void decide(MinecraftServer server, Group group, GroupActivityService service,
                               GroupActivity activity) throws IOException {
        var plan = activity.plan();
        var policy = SpaceService.socialPolicy(server);
        for (var member : activity.members()) {
            if (member.consent() != Consent.PENDING) continue;
            var entry = group.member(Actor.maid(UUID.fromString(member.scope().maidId())));
            Entity maid = entry == null || !member.scope().owner().equals(entry.owner())
                    ? null : MaidGroupChatMembers.find(server, entry);
            boolean accepts = maid != null && willing(server, policy, entry, maid)
                    && MaidPicnicMovement.canReach(maid, plan.destination());
            var decision = accepts ? Consent.ACCEPTED : Consent.DECLINED;
            if (service.consent(plan.id(), member.scope(), decision) && maid != null) {
                GroupChatService.sendAsMaid(server, maid, group.id(), key(plan.id(), "consent"),
                        SystemText.of(PREFIX + (accepts ? "accept" : "decline")));
            }
        }
    }

    public static void tick(MinecraftServer server, GroupActivityService service) throws IOException {
        var store = GroupChatService.store(server);
        long now = server.overworld().getGameTime();
        for (var current : service.inProgress()) {
            var plan = current.plan();
            if (current.phase() == Phase.PLANNED && now >= plan.startsAt()) {
                var group = store.group(plan.groupId());
                if (group == null) continue;
                if (current.members().stream().anyMatch(member -> member.consent() == Consent.PENDING)) {
                    decide(server, group, service, current);
                }
                service.start(plan.id());
            }
            var activity = service.find(plan.id()).orElseThrow();
            var present = new LinkedHashMap<Scope, Place>();
            for (var member : activity.members()) {
                if (!member.occupied()) continue;
                Entity maid = MaidPicnicMovement.find(server, member.scope(), member.original());
                if (maid == null) continue;
                boolean sameOwner = MaidPicnicMovement.matchesOwner(maid, member.scope());
                if (member.participation() == Participation.ACTIVE) {
                    if (!sameOwner || MaidPicnicMovement.hasNewPriority(maid, plan.id(), member.original())) {
                        service.yieldToPlayer(plan.id(), member.scope());
                    } else if (service.activeMember(plan.id(), member.scope()).isPresent()
                            && MaidPicnicMovement.travel(maid, plan.id(), member.original(), plan.destination())
                            && MaidPicnicMovement.arrived(maid, plan.destination())) {
                        present.put(member.scope(), MaidPicnicMovement.position(maid));
                    }
                } else if (member.participation() == Participation.RETURNING) {
                    boolean mayReturn = sameOwner && member.release() != End.PLAYER_PRIORITY;
                    var outcome = MaidPicnicMovement.release(maid, plan.id(), member.original(), mayReturn);
                    if (outcome != Participation.RETURNING) {
                        service.acknowledgeReturn(plan.id(), member.scope(), outcome, MaidPicnicMovement.position(maid));
                    }
                }
            }
            if (present.size() >= GroupActivity.MIN_PARTICIPANTS) service.recordGathering(plan.id(), present);
        }
        if (server.getTickCount() % 20 == 0) {
            for (UUID id : service.pendingSettlements()) settle(server, service, service.find(id).orElseThrow(), service.gathering(id));
        }
    }

    /** The entity's last chunk save can predate an already committed return. */
    public static void recoverSavedMovement(GroupActivityService service, Entity maid) {
        UUID id = MaidPicnicMovement.pendingActivity(maid);
        if (id == null) return;
        service.find(id).ifPresent(activity -> {
            for (var member : activity.members()) {
                if (member.original() == null || !maid.getUUID().equals(member.original().entity()) || member.occupied()) continue;
                boolean mayReturn = member.participation() == Participation.RESTORED
                        && MaidPicnicMovement.matchesOwner(maid, member.scope());
                MaidPicnicMovement.release(maid, id, member.original(), mayReturn);
            }
        });
    }

    private static void settle(MinecraftServer server, GroupActivityService service, GroupActivity activity,
                               Gathering gathering) throws IOException {
        UUID id = activity.plan().id();
        String text = SystemText.of(PREFIX + "gathered", gathering.attendees().size());
        var speaker = activity.members().stream()
                .filter(member -> gathering.attendees().getFirst().equals(member.scope())).findFirst().orElseThrow();
        Entity maid = MaidPicnicMovement.find(server, speaker.scope(), speaker.original());
        if (maid != null) {
            share(server, service, activity, gathering, speaker.scope(), maid, text, Delivery.GROUP);
            share(server, service, activity, gathering, speaker.scope(), maid, text, Delivery.SPACE);
        }
        for (var member : activity.members()) {
            var scope = member.scope();
            if (!gathering.attendees().contains(scope) || gathering.archived().contains(scope)) continue;
            var owner = server.getPlayerList().getPlayer(scope.owner());
            if (owner == null) continue;
            try {
                ArchiveService.recordMaidPicnic(server, owner, scope, key(id, "archive/" + scope.maidId()), text);
                service.acknowledgeDelivery(id, Delivery.ARCHIVE, scope);
            } catch (ArchiveException | IOException failure) {
                HuhuTalk.LOGGER.warn("Could not archive picnic {} for maid {}", id, scope.maidId(), failure);
            }
        }
    }

    private static void share(MinecraftServer server, GroupActivityService service, GroupActivity activity,
                              Gathering gathering, Scope speaker, Entity maid, String text, Delivery delivery) {
        if (gathering.shared().contains(delivery)) return;
        UUID id = activity.plan().id();
        try {
            if (MaidPicnicMovement.matchesOwner(maid, speaker) && MaidSpacePublishing.hasPhone(maid)) {
                if (delivery == Delivery.GROUP) {
                    var group = GroupChatService.store(server).group(activity.plan().groupId());
                    if (group != null && gathering.attendees().stream().allMatch(scope -> {
                        var member = group.member(Actor.maid(UUID.fromString(scope.maidId())));
                        return member != null && scope.owner().equals(member.owner());
                    }) && SpaceService.socialPolicy(server).effective(speaker).social()) {
                        GroupChatService.sendAsMaid(server, maid, group.id(), key(id, "share/group"), text);
                    }
                } else {
                    SpaceService.publishPicnic(server, maid, speaker, key(id, "share/space"), text);
                }
            }
            service.acknowledgeDelivery(id, delivery, speaker);
        } catch (IOException | SecurityException failure) {
            HuhuTalk.LOGGER.warn("Could not settle picnic {} in {}", id, delivery, failure);
        }
    }

    private static Entity live(MinecraftServer server, GroupActivity.Member member) {
        Entity maid = MaidPicnicMovement.find(server, member.scope(), member.original());
        return MaidPicnicMovement.matchesOwner(maid, member.scope()) ? maid : null;
    }

    private static Scope scope(Member member) {
        return new Scope(member.owner(), member.actor().id().toString());
    }

    static UUID proposalId(UUID group, long sequence) {
        return key(group, "proposal/" + sequence);
    }

    private static UUID key(UUID id, String step) {
        return UUID.nameUUIDFromBytes(("huhutalk:picnic/" + id + "/" + step).getBytes(StandardCharsets.UTF_8));
    }

    private static void tell(ServerPlayer player, String key) {
        player.sendSystemMessage(Component.translatable(PREFIX + key));
    }
}
