package com.huhutalk.debug;

import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import com.github.tartaricacid.touhoulittlemaid.entity.task.TaskManager;
import com.google.gson.*;
import com.huhutalk.common.MaidStableIdHelper;
import com.huhutalk.common.chat.GroupChat.*;
import com.huhutalk.core.social.*;
import com.huhutalk.core.social.GroupActivity.*;
import com.huhutalk.core.social.GroupChatService.OutingPolicy;
import com.huhutalk.core.social.SocialPolicyStore.Activity;
import com.huhutalk.core.social.SocialPolicyStore.ActivityPermissions;
import com.huhutalk.core.social.SocialPolicyStore.Scope;
import com.huhutalk.core.social.SocialPolicyStore.WorldPolicy;
import com.huhutalk.core.social.groupdialogue.GroupPaymentService.PayerType;
import com.huhutalk.core.social.groupdialogue.GroupPaymentService.Stage;
import com.huhutalk.core.space.SpaceService;
import com.huhutalk.integration.maid.MaidPicnicMovement;
import com.huhutalk.network.GroupChatPayloads;
import com.huhutalk.network.GroupChatPayloads.Action;
import com.huhutalk.network.GroupChatPayloads.Request;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraft.world.phys.Vec3;

final class GroupDialoguePicnicOutletScenario {
    static final String CHECK = "group-picnic-bounded-outlet";
    static final String RECALL_CHECK = "group-picnic-paid-recall-context";
    static final boolean PAID_RECALL = Boolean.getBoolean("huhutalk.acceptancePicnicPaidRecall");
    private static final String RECALL_QUESTION = "Did the outing end after your owner's recall?";
    private static final String RECALL_REPLY = "The outing was recalled and both participants returned.";
    private static final String PREFIX = "FixturePicnic";
    private static final int SECONDS = 35;
    private final List<Trial> trials = new ArrayList<>();
    private volatile Trial trial;
    private BlockPos stageAnchor;
    private CompletableFuture<Boolean> sample;
    private boolean submitted;
    private boolean replayed;
    private boolean replayConfirmed;
    private final GroupDialoguePicnicOwnerPhone ownerPhone = new GroupDialoguePicnicOwnerPhone();

    UUID group() {
        var current = trial;
        return current == null ? null : current.group;
    }

    GroupDialoguePicnicOwnerPhone ownerPhone() { return ownerPhone; }

    boolean tick(ServerPlayer owner, ServerPlayer player, DiamondCoopLocalPlayer peer,
                 NightGroupVideoMediaProbe host, NightGroupVideoMediaProbe other) throws IOException {
        try {
            return tickPhone(owner, player, peer, host, other);
        } catch (ReflectiveOperationException failure) {
            throw new IllegalStateException("Could not drive the actual owner outing phone", failure);
        }
    }

    private boolean tickPhone(ServerPlayer owner, ServerPlayer player, DiamondCoopLocalPlayer peer,
                              NightGroupVideoMediaProbe host, NightGroupVideoMediaProbe other)
            throws IOException, ReflectiveOperationException {
        if (sample == null) {
            sample = owner.server.submit(() -> {
                try {
                    if (trial == null) {
                        if (stageAnchor == null) stageAnchor = owner.blockPosition();
                        trial = new Trial(owner, player, stageAnchor, trials.size());
                        trials.add(trial);
                        return false;
                    }
                    if (trial.recallRequest != null) return trial.observePaidRecall();
                    return trial.observe(replayConfirmed, ownerPhone.recallSent());
                } catch (IOException failure) {
                    throw new UncheckedIOException(failure);
                }
            });
            return false;
        }
        if (!sample.isDone()) return false;
        boolean done = sample.join();
        sample = null;
        var current = trial;
        if (current.kind == 1) {
            if (!ownerPhone.open(current.groupSnapshot, current.savedSettings.policy(), current.savedSettings.version()))
                return false;
            ownerPhone.allowApproval(peer, current.group, current.proposal, current.waitedForOwner);
            ownerPhone.observeApproval(current.proposal, current.latestPlan);
            if (current.active && ownerPhone.approvedAndReplayed()) ownerPhone.recall(current.group, current.latestPlan);
        }
        if (!submitted && System.nanoTime() - current.created >= 150_000_000L) {
            peer.sendPayload(current.anchor.payload());
            submitted = true;
        }
        if (current.kind == 1 && current.planned && !replayed) {
            var original = other.takeResponse(current.anchor.id());
            if (original != null) {
                require(original.status() == GroupChatPayloads.Status.OK, "Original picnic anchor failed");
                peer.sendPayload(current.anchor.payload());
                replayed = true;
            }
        } else if (replayed && !replayConfirmed) {
            var response = other.takeResponse(current.anchor.id());
            if (response != null) {
                require(response.status() == GroupChatPayloads.Status.OK, "Picnic replay failed");
                replayConfirmed = true;
            }
        }
        if (!done) return false;
        if (host.groupMessages().stream().noneMatch(row -> row.sender().equals(current.actors.getFirst())
                && row.text().equals(current.name))
                || other.groupMessages().stream().noneMatch(row -> row.sender().equals(current.actors.getFirst())
                && row.text().equals(current.name))) return false;
        if (current.kind == 1) {
            if (!ownerPhone.verifyReturn()) return false;
            current.evidence.put("ownerPhone", ownerPhone.evidence());
            if (PAID_RECALL) {
                if (current.recallRequest == null) {
                    current.recallRequest = new Request(UUID.randomUUID(), Action.SEND_QUOTE, current.group, 0,
                            RECALL_QUESTION, List.of(), null, null, List.of(),
                            current.group + ":" + current.initialReply.sequence());
                    peer.sendPayload(current.recallRequest.payload());
                    return false;
                }
                if (current.recallAck == null) current.recallAck = other.takeResponse(current.recallRequest.id());
                if (current.recallAck == null || !host.groupMessages().contains(current.recallReply)
                        || !other.groupMessages().contains(current.recallReply)) return false;
                require(current.recallAck.status() == GroupChatPayloads.Status.OK
                        && current.recallAck.messages().equals(List.of(current.recallQuote)), "Real recall quote was not acknowledged");
                current.evidence.put("recallQuoteAck", current.recallAck);
            }
        }
        if (trials.size() == 3) return true;
        trial = null;
        submitted = replayed = replayConfirmed = false;
        return false;
    }

    static boolean handles(JsonObject prompt) {
        return prompt.has("character") && prompt.get("character").getAsString().startsWith(PREFIX);
    }

    JsonObject reply(String account, JsonObject prompt, String instruction) {
        var current = trial;
        require(current != null && "peer".equals(account)
                && current.name.equals(prompt.get("character").getAsString()), "Unexpected picnic supplier request");
        if (current.recallRequest != null) return current.replyPaidRecall(account, prompt, instruction);
        var answer = new JsonObject();
        answer.addProperty("mode", "public");
        answer.addProperty("text", current.name);
        answer.addProperty("dialogueDecision", PAID_RECALL && current.kind == 1 ? "wait_for_player_v1" : "end_v1");
        answer.addProperty("picnic", true);
        current.owner.server.submit(() -> {
            try {
                require(!current.http && instruction.contains("picnic: true") == (current.kind != 0),
                        "Unexpected picnic availability or duplicate supplier call");
                current.evidence.put("http", Map.of("account", account, "prompt", prompt, "answer", answer));
                current.evidence.put("liveProposalReadiness", GroupPayerSmokeAccess.picnicReadiness(
                        current.owner, current.group, current.actors.getFirst()));
                if (current.kind == 2) {
                    var before = GroupChatService.readOutingSettings(current.owner, current.group);
                    require(current.outings().isEmpty(), "Outing existed before HTTP settled");
                    current.evidence.put("inFlightRevocation", GroupChatService.updateOutingSettings(
                            current.owner, current.group, before.version(), current.policy(false)));
                }
                current.http = true;
            } catch (IOException failure) {
                throw new UncheckedIOException(failure);
            }
        }).join();
        return answer;
    }

    List<Map<String, Object>> evidence() {
        return trials.stream().map(run -> {
            var details = new LinkedHashMap<>(run.evidence);
            if (run.kind == 1) details.put("ownerPhone", ownerPhone.evidence());
            return Map.copyOf(details);
        }).toList();
    }

    private static final class Trial {
        final ServerPlayer owner;
        final ServerPlayer peer;
        final int kind;
        final String name;
        final UUID group;
        final Request anchor;
        final Group groupSnapshot;
        final GroupChatService.OutingSettingsSnapshot savedSettings;
        final List<EntityMaid> maids = new ArrayList<>();
        final List<Actor> actors = new ArrayList<>();
        final List<BlockPos> starts = new ArrayList<>();
        final Map<String, Object> evidence = new LinkedHashMap<>();
        final long created;
        final SocialPolicyStore policy;
        final WorldPolicy prior;
        UUID planId;
        GroupActivity.Plan proposal;
        GroupActivity.Plan latestPlan;
        boolean waitedForOwner;
        boolean http;
        boolean planned;
        boolean active;
        boolean returning;
        boolean finished;
        Message initialReply;
        List<com.huhutalk.core.social.groupdialogue.GroupPaymentService.Entry> initialPayment;
        volatile Request recallRequest;
        GroupChatPayloads.Response recallAck;
        Message recallQuote;
        Message recallReply;
        volatile Map<String, Object> recallWire;
        final java.util.concurrent.CopyOnWriteArrayList<JsonObject> recallPrompts =
                new java.util.concurrent.CopyOnWriteArrayList<>();

        Trial(ServerPlayer owner, ServerPlayer peer, BlockPos stageAnchor, int kind) throws IOException {
            this.owner = owner;
            this.peer = peer;
            this.kind = kind;
            name = PREFIX + kind;
            var level = owner.serverLevel();
            var origin = stageAnchor.east(40).south(32 + 32 * kind).above(3);
            for (int x = -4; x <= 19; x++) {
                for (int z = -5; z <= 5; z++) {
                    level.setBlockAndUpdate(origin.offset(x, -1, z), Blocks.GRASS_BLOCK.defaultBlockState());
                    for (int y = 0; y < 4; y++) {
                        level.setBlockAndUpdate(origin.offset(x, y, z), Blocks.AIR.defaultBlockState());
                    }
                }
            }
            // Awake maids in follow mode need their real owner within the arena before they spawn.
            NightGroupVideoAcceptanceDriver.place(owner, owner, Vec3.atBottomCenterOf(origin.offset(2, 0, 1)));
            NightGroupVideoAcceptanceDriver.place(peer, owner, Vec3.atBottomCenterOf(origin.offset(3, 0, -3)));
            evidence.put("arenaPlacement", Map.of("origin", origin, "owner", owner.position(),
                    "peer", peer.position()));
            policy = SpaceService.socialPolicy(owner.server);
            prior = policy.world();
            policy.setWorld(prior.withActivity(Activity.ACTIVE).withFreeWorld(true)
                    .withActivityPermissions(new ActivityPermissions(true, true)));
            for (int i = 0; i < 3; i++) {
                var start = origin.south(2 * (i - 1));
                var maid = NightGroupVideoAcceptanceDriver.spawnMaid(owner, start, i == 0 ? name : name + "Member" + i);
                maid.setHomeModeEnable(false);
                maid.setTask(TaskManager.getIdleTask());
                maid.setNoAi(false);
                maid.getSchedulePos().setIdlePos(origin.east(12));
                maid.getSchedulePos().setDimension(level.dimension().location());
                maids.add(maid);
                starts.add(start);
                var actor = Actor.maid(UUID.fromString(MaidStableIdHelper.getOrCreateStableId(maid)));
                actors.add(actor);
                var scope = new Scope(owner.getUUID(), actor.id().toString());
                policy.setMaidRestrictions(scope, policy.maidRestrictions(scope)
                        .withActivityPermissions(new ActivityPermissions(i < 2, false)));
            }
            var roster = new ArrayList<>(actors);
            roster.addFirst(Actor.player(peer.getUUID()));
            var create = UUID.randomUUID();
            group = UUID.nameUUIDFromBytes(("huhutalk:group:" + owner.getUUID() + ":" + create)
                    .getBytes(StandardCharsets.UTF_8));
            GroupChatService.handle(owner, new Request(create, Action.CREATE, null, 0, name, roster));
            groupSnapshot = GroupPayerSmokeAccess.persistedGroup(owner.server, group);
            require(groupSnapshot.members().size() == 5, "Picnic roster was not persisted");
            require(GroupChatScheduler.payments(owner.server).hasPersonalDialoguePath(peer, peer.getUUID()),
                    "Picnic peer lacks PERSONAL payment path");
            var file = owner.server.getWorldPath(LevelResource.ROOT).resolve("huhutalk_group_scheduling.json");
            var settings = GroupDialogueHighProfileScenario.configure(owner.server, group, false);
            var overrides = settings.getAsJsonObject("groupOverrides");
            if (overrides == null) {
                overrides = new JsonObject();
                settings.add("groupOverrides", overrides);
            }
            overrides.add(group.toString(), new Gson().toJsonTree(new Scheduling(true,
                    settings.get("playerRounds").getAsInt(), 2)));
            Files.writeString(file, settings.toString());
            var original = GroupChatService.readOutingSettings(owner, group);
            require(!original.policy().enabled(), "New picnic group enabled by default");
            try {
                GroupChatService.updateOutingSettings(peer, group, original.version(), policy(true));
                throw new AssertionError("Non-controller edited picnic policy");
            } catch (SecurityException expected) {
                evidence.put("peerRejected", expected.getMessage());
            }
            var saved = GroupChatService.updateOutingSettings(owner, group, original.version(), policy(kind != 0));
            try {
                GroupChatService.updateOutingSettings(owner, group, original.version(), policy(false));
                throw new AssertionError("Stale picnic policy was accepted");
            } catch (IllegalStateException expected) {
                require("Group outing settings changed".equals(expected.getMessage()), "Unexpected stale-write error");
                evidence.put("staleRejected", expected.getMessage());
            }
            require(saved.equals(GroupChatService.readOutingSettings(owner, group)), "Picnic policy readback differs");
            evidence.put("group", group);
            evidence.put("defaultPolicy", original);
            savedSettings = saved;
            evidence.put("savedPolicy", saved);
            anchor = new Request(UUID.randomUUID(), Action.SEND_MENTIONS, group, 0,
                    "@" + name + " Shall we take a short picnic nearby?", List.of(), null, null,
                    List.of(new Mention(actors.getFirst(), 0)));
            created = System.nanoTime();
        }

        OutingPolicy policy(boolean enabled) {
            return new OutingPolicy(enabled, Set.of(actors.get(0).id(), actors.get(1).id()), 2, 24, SECONDS, 120, false);
        }

        List<GroupActivity> outings() throws IOException {
            return GroupPayerSmokeAccess.picnicOutings(owner.server, group);
        }

        boolean observe(boolean replayConfirmed, boolean recallSent) throws IOException {
            if (finished) return true;
            if (!http) return false;
            var rows = outings();
            var maid = maids.getFirst();
            var facts = GroupPayerSmokeAccess.picnicEvidence(owner.server, maid, group);
            if (!facts.has("receipts")) return false;
            var receipts = facts.getAsJsonArray("receipts");
            require(facts.getAsJsonArray("spaceReceipts").isEmpty(), "Picnic generated a Space outlet receipt");
            require(maids.getLast().getTask() != MaidPicnicMovement.TASK, "Unlisted maid took picnic task");
            if (kind != 1) {
                require(rows.isEmpty() && maids.stream().noneMatch(m -> m.getTask() == MaidPicnicMovement.TASK),
                        "Disabled or revoked outing began");
                if (kind == 2 && (receipts.isEmpty()
                        || !"REJECTED".equals(receipts.get(0).getAsJsonObject().get("state").getAsString()))) return false;
                if (kind == 0) require(receipts.isEmpty(), "Disabled picnic accepted the unsolicited tool field");
            } else {
                if (rows.isEmpty()) {
                    if (receipts.asList().stream().anyMatch(row ->
                            "REJECTED".equals(row.getAsJsonObject().get("state").getAsString()))) {
                        evidence.put("positiveRejection", facts);
                        evidence.put("rejectedReadiness",
                                GroupPayerSmokeAccess.picnicReadiness(owner, group, actors.getFirst()));
                        throw new IllegalStateException("Enabled picnic was rejected before planning");
                    }
                    return false;
                }
                require(rows.size() == 1, "Duplicate durable picnic plan");
                var outing = rows.getFirst();
                var plan = outing.plan();
                latestPlan = plan;
                if (!planned) {
                    require(outing.phase() == GroupActivity.Phase.PLANNED && plan.awaitingOwnerApproval(),
                            "Missed actual unapproved PLANNED state");
                    proposal = plan;
                    planId = plan.id();
                    require(plan.invitees().stream().map(Scope::maidId).collect(java.util.stream.Collectors.toSet())
                            .equals(Set.of(actors.get(0).id().toString(), actors.get(1).id().toString())),
                            "Unexpected picnic invitees");
                    var destination = plan.destination().position();
                    for (var start : starts.subList(0, 2)) {
                        double distance = start.distSqr(new BlockPos(destination.x(), destination.y(), destination.z()));
                        require(distance >= 25 && distance <= 24 * 24, "Picnic destination outside bounds");
                    }
                    require(plan.startsAt() - plan.outingOrigin().proposedAt() == 30
                            && plan.endsAt() - plan.startsAt() == SECONDS * 20L, "Unexpected picnic time window");
                    var history = GroupPayerSmokeAccess.persistedMessages(owner, group);
                    require(history.stream().anyMatch(row -> row.sequence() == plan.outingOrigin().sequence()
                            && row.sender().equals(actors.getFirst()) && row.text().equals(name)),
                            "Plan source did not bind the committed reply");
                    require(plan.groupId().equals(group) && plan.organizer().maidId().equals(actors.getFirst().id().toString())
                            && plan.destination().dimension().equals(maid.level().dimension().location().toString())
                            && plan.invitees().size() == 2, "Unexpected persisted picnic plan identity");
                    var journal = JsonParser.parseString(Files.readString(owner.server.getWorldPath(LevelResource.ROOT)
                            .resolve("huhutalk_social/group_activities.json"))).getAsJsonObject();
                    require(journal.getAsJsonObject("activities").has(plan.id().toString()), "Plan absent from disk");
                    evidence.put("planned", outing);
                    planned = true;
                }
                require(planId.equals(plan.id()), "Replay replaced the picnic plan");
                if (plan.awaitingOwnerApproval()) {
                    require(outing.phase() == GroupActivity.Phase.PLANNED && outing.members().stream().allMatch(member ->
                                    member.consent() == Consent.PENDING && member.participation() == Participation.NONE)
                                    && maids.stream().noneMatch(m -> m.getTask() == MaidPicnicMovement.TASK),
                            "Unapproved proposal occupied a participant or departed");
                    long tick = owner.server.overworld().getGameTime();
                    if (!waitedForOwner && tick >= proposal.startsAt() + 3) {
                        evidence.put("pastOriginalStartWithoutApproval", Map.of("serverTick", tick,
                                "originalStart", proposal.startsAt(), "journal", outing));
                        waitedForOwner = true;
                    }
                    return false;
                }
                require(waitedForOwner && plan.outingOrigin().ownerApprovedAt() != null,
                        "An outing departed before authenticated approval");
                if (outing.members().size() == 2 && outing.members().stream().allMatch(m -> m.consent() == Consent.ACCEPTED))
                    evidence.putIfAbsent("accepted", outing);
                if (outing.phase() == GroupActivity.Phase.ACTIVE && replayConfirmed
                        && maids.subList(0, 2).stream().allMatch(m -> m.getTask() == MaidPicnicMovement.TASK)
                        && (maids.get(0).getNavigation().getPath() != null || maids.get(1).getNavigation().getPath() != null)
                        && maids.get(0).blockPosition().distSqr(starts.get(0)) >= 2
                        && maids.get(1).blockPosition().distSqr(starts.get(1)) >= 2) {
                    evidence.put("active", outing);
                    evidence.put("activePositions", maids.subList(0, 2).stream().map(EntityMaid::blockPosition).toList());
                    active = true;
                }
                if (outing.phase() == GroupActivity.Phase.RETURNING) {
                    returning = true;
                    evidence.putIfAbsent("returning", outing);
                }
                if (!recallSent || !returning || outing.phase() != GroupActivity.Phase.CANCELLED) return false;
                require(active && evidence.containsKey("accepted") && outing.members().stream().allMatch(m ->
                        m.participation() == Participation.RESTORED || m.participation() == Participation.RELEASED)
                        && maids.stream().noneMatch(m -> m.getTask() == MaidPicnicMovement.TASK),
                        "Recalled picnic failed to release members");
                var status = new JsonObject();
                status.addProperty("source", plan.outingOrigin().sequence());
                status.addProperty("state", "CANCELLED");
                var visible = facts.getAsJsonArray("visible");
                require(visible.size() == 1 && visible.get(0).equals(status), "Group outing status exceeds source and state");
                evidence.put("terminal", outing);
            }
            var payments = GroupChatScheduler.payments(owner.server).ledger().stream()
                    .filter(row -> group.equals(row.group())).toList();
            if (payments.isEmpty() || payments.stream().anyMatch(row -> row.settledAt() == null)) return false;
            require(payments.size() == 1 && payments.stream().allMatch(row -> row.status() == com.huhutalk.core.social.groupdialogue.GroupPaymentService.Status.SUCCEEDED
                    && row.stage() == Stage.REPLY && row.payerType() == PayerType.PERSONAL
                    && row.payer().equals(peer.getUUID()) && row.maid().equals(actors.getFirst().id())
                    && row.submittedAt() != null), "Unexpected picnic payment ledger");
            var history = GroupPayerSmokeAccess.persistedMessages(owner, group);
            var reply = history.stream().filter(row -> row.sender().equals(actors.getFirst()) && row.text().equals(name))
                    .findFirst().orElse(null);
            if (reply == null) return false;
            if (kind != 0) {
                require(receipts.size() == 1, "Unexpected outing ticket count");
                var ticket = receipts.get(0).getAsJsonObject();
                require(ticket.get("source").getAsLong() == reply.sequence()
                        && ticket.getAsJsonObject("originAuthor").get("id").getAsString().equals(peer.getUUID().toString())
                        && history.stream().anyMatch(row -> row.sequence() == ticket.get("origin").getAsLong()
                            && row.sender().equals(Actor.player(peer.getUUID()))),
                        "Outing ticket has no authorized same-group origin");
            }
            var spaceFile = owner.server.getWorldPath(LevelResource.ROOT).resolve("huhutalk_space/space.json");
            if (Files.exists(spaceFile)) {
                var space = JsonParser.parseString(Files.readString(spaceFile)).getAsJsonObject();
                require(space.getAsJsonArray("posts").asList().stream().noneMatch(row -> {
                    var author = row.getAsJsonObject().getAsJsonObject("post").getAsJsonObject("author");
                    return actors.stream().anyMatch(actor -> actor.id().toString().equals(author.get("id").getAsString()));
                }), "Picnic generated a Space post");
            }
            evidence.put("payments", payments);
            evidence.put("outlet", facts);
            if (PAID_RECALL && kind == 1) {
                var cycle = readCycle();
                require("WAITING_FOR_PLAYER".equals(cycle.get("state").getAsString())
                                && cycle.get("committedThrough").getAsLong() == reply.sequence()
                                && cycle.get("id").getAsString().equals(rows.getFirst().plan().outingOrigin().cycle().toString()),
                        "The committed outing did not retain its real paid reply wait");
                initialReply = reply;
                initialPayment = payments;
                evidence.put("originalWait", cycle);
            } else {
                restoreWorld();
            }
            finished = true;
            return true;
        }

        private JsonObject readCycle() throws IOException {
            var path = owner.server.getWorldPath(LevelResource.ROOT).resolve("huhutalk_group_chat").resolve(group + ".json");
            return JsonParser.parseString(Files.readString(path)).getAsJsonObject().getAsJsonObject("cycle");
        }

        JsonObject replyPaidRecall(String account, JsonObject prompt, String instruction) {
            require(PAID_RECALL && kind == 1 && recallPrompts.isEmpty() && "peer".equals(account),
                    "Unexpected or duplicate paid recall provider request");
            var status = new JsonObject();
            status.addProperty("source", initialReply.sequence());
            status.addProperty("state", "CANCELLED");
            var statuses = prompt.getAsJsonArray("outingStatuses");
            require(prompt.has("waitingQuestionSequence")
                            && prompt.get("waitingQuestionSequence").getAsLong() == initialReply.sequence()
                            && statuses != null && statuses.size() == 1 && statuses.get(0).equals(status)
                            && instruction.contains("picnic: true"),
                    "Next supplier did not receive the exact scoped durable recall result");
            recallPrompts.add(prompt.deepCopy());
            var answer = new JsonObject();
            answer.addProperty("mode", "public");
            answer.addProperty("text", RECALL_REPLY);
            answer.addProperty("dialogueDecision", "end_v1");
            answer.addProperty("picnic", true);
            recallWire = Map.of("account", account, "prompt", prompt.deepCopy(), "answer", answer.deepCopy());
            return answer;
        }

        boolean observePaidRecall() throws IOException {
            if (recallReply != null) return true;
            var history = GroupPayerSmokeAccess.persistedMessages(owner, group);
            var response = history.stream().filter(row -> row.text().equals(RECALL_REPLY)).findFirst().orElse(null);
            if (response == null) return false;
            var ack = history.stream().filter(row -> row.text().equals(RECALL_QUESTION)).findFirst().orElseThrow();
            var payments = GroupChatScheduler.payments(owner.server).ledger().stream()
                    .filter(row -> group.equals(row.group())).toList();
            if (payments.size() == 2 && payments.stream().anyMatch(row -> row.settledAt() == null)) return false;
            require(ack.sender().equals(Actor.player(peer.getUUID())) && ack.quote() != null
                            && ack.quote().sequence() == initialReply.sequence()
                            && response.sender().equals(actors.getFirst()) && response.quote() != null
                            && response.quote().sequence() == ack.sequence()
                            && history.stream().filter(row -> row.text().equals(RECALL_REPLY)).count() == 1,
                    "Paid recall did not use the actual same-payer current group quote");
            var cycle = readCycle();
            var rows = outings();
            require(rows.size() == 1 && planId.equals(rows.getFirst().plan().id())
                            && rows.getFirst().phase() == GroupActivity.Phase.CANCELLED
                            && cycle.get("id").getAsString().equals(rows.getFirst().plan().outingOrigin().cycle().toString()),
                    "Rephrased outing duplicated the stable event or left the same cycle");
            var result = GroupPayerSmokeAccess.picnicEvidence(owner.server, maids.getFirst(), group);
            require(result.getAsJsonArray("receipts").size() == 1 && result.getAsJsonArray("spaceReceipts").isEmpty(),
                    "Paid recall caused a duplicate event or a Space side effect");
            require(recallPrompts.size() == 1 && payments.size() == 2 && payments.containsAll(initialPayment),
                    "Original charge changed or a duplicate paid reply settled");
            var next = payments.stream().filter(row -> !initialPayment.contains(row)).findFirst().orElseThrow();
            require(next.stage() == Stage.REPLY && next.status() == com.huhutalk.core.social.groupdialogue.GroupPaymentService.Status.SUCCEEDED
                            && next.payerType() == PayerType.PERSONAL && peer.getUUID().equals(next.payer())
                            && peer.getUUID().equals(next.requester()) && actors.getFirst().id().equals(next.maid())
                            && next.event().sequence() == ack.sequence() && next.submittedAt() != null
                            && next.settledAt() != null && !next.operationId().equals(initialPayment.getFirst().operationId()),
                    "Recall follow-up did not settle one genuine new same-payer operation");
            evidence.put("paidRecallWire", recallWire);
            evidence.put("paidRecall", Map.of("requests", payments, "cycle", cycle, "outlet", result,
                    "quote", ack, "reply", response, "retainedActivity", rows.getFirst().plan().id()));
            recallQuote = ack;
            recallReply = response;
            restoreWorld();
            return true;
        }

        private void restoreWorld() throws IOException {
            policy.setWorld(prior);
            maids.forEach(EntityMaid::discard);
        }
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new IllegalStateException(message);
    }
}
