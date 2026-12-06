package com.huhutalk.debug;

import com.huhutalk.common.MaidStableIdHelper;
import com.huhutalk.common.chat.ConversationArchive.Direction;
import com.huhutalk.common.chat.GroupChat.Member;
import com.huhutalk.common.chat.GroupChat.Actor;
import com.huhutalk.common.chat.GroupChat.Mention;
import com.huhutalk.common.chat.GroupChat.Message;
import com.huhutalk.core.social.GroupChatScheduler;
import com.huhutalk.core.social.GroupChatService;
import com.huhutalk.core.social.groupdialogue.GroupPaymentService.*;
import com.huhutalk.core.social.groupdialogue.GroupPayerSmokePayments;
import com.huhutalk.core.social.SocialPolicyStore;
import com.huhutalk.core.space.SpaceService;
import com.huhutalk.integration.maid.MaidGroupChatMembers;
import com.huhutalk.network.GroupChatPayloads;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import net.minecraft.server.MinecraftServer;
import net.neoforged.neoforge.network.PacketDistributor;

final class GroupDialogueTextSourceScenario {
    static final String NAME = "S03PayerAster";
    static final String CHECK = "group-text-model-source";
    static final String MISSING = "huhutalk.group.dialogue.source.missing_credential";
    static final String DISABLED = "huhutalk.group.dialogue.source.sponsor_disabled";
    static final String READY_MARKER = "S03 ready ";
    static final String ANSWER = "S03 personal fixture reply.";

    private record Snapshot(int tick, UUID group, UUID maid, UUID peer, boolean ordinaryAllowed,
                            boolean worldAllowed, boolean loadedPhoneContact, boolean busy, TextState personal,
                            boolean sponsorEnabled, TextState sponsor, List<Message> messages, List<Entry> ledger) {}
    private record Observation(UUID request, String input, int httpRequests, List<String> notices,
                               List<String> peerNotices, Snapshot snapshot) {}

    private final UUID host;
    private final DiamondCoopLocalPlayer peer;
    private Member candidate;
    private Actor maid;
    private final UUID create = UUID.randomUUID();
    private final UUID group;
    private final List<Observation> observations = new ArrayList<>();
    private int step;
    private int httpStart;
    private int noticeStart;
    private int peerNoticeStart;
    private Message source;
    private GroupChatPayloads.Request request;
    private CompletableFuture<Void> setup;
    private CompletableFuture<Snapshot> sample;

    GroupDialogueTextSourceScenario(UUID host, DiamondCoopLocalPlayer peer) {
        this.host = host;
        this.peer = peer;
        group = UUID.nameUUIDFromBytes(("huhutalk:group:" + host + ":" + create).getBytes(StandardCharsets.UTF_8));
    }

    UUID group() {
        return group;
    }

    List<Observation> evidence() {
        return List.copyOf(observations);
    }

    boolean tick(MinecraftServer server, NightGroupVideoMediaProbe media,
                 NightGroupVideoMediaProbe peerMedia, int http, java.util.function.Predicate<String> supplierMatched) {
        if (setup == null) {
            setup = server.submit(() -> configure(server));
            return false;
        }
        if (!setup.isDone()) return false;
        setup.join();
        if (request == null) {
            UUID id = UUID.randomUUID();
            request = switch (step) {
                case 0 -> mention(id, "S03 missing " + id);
                case 1 -> new GroupChatPayloads.Request(id, GroupChatPayloads.Action.SEND, group, 0,
                        "S03 ordinary context " + id, List.of());
                default -> mention(id, READY_MARKER + id);
            };
            httpStart = http;
            noticeStart = media.textSourceNotices().size();
            peerNoticeStart = peer.textSourceNotices().size();
            PacketDistributor.sendToServer(request.payload());
            return false;
        }
        if (source == null) {
            var response = media.takeResponse(request.id());
            if (response == null) return false;
            require(response.status() == GroupChatPayloads.Status.OK && response.messages().size() == 1,
                    "S03 group send failed");
            source = response.messages().getFirst();
            require(source.sender().equals(Actor.player(host)) && source.text().equals(request.text()),
                    "S03 acknowledgement did not match submitted text");
        }
        String expected = step == 0 ? MISSING : DISABLED;
        if (!peerMedia.groupMessages().contains(source)) return false;
        if (sample == null) {
            sample = server.submit(() -> snapshot(server));
        }
        if (!sample.isDone()) return false;
        Snapshot state = sample.join();
        sample = null;
        require(state.messages().contains(source), "S03 source missing from server history");
        var posts = state.messages().stream().filter(row -> row.sequence() > source.sequence()).toList();
        var notices = media.textSourceNotices().stream().skip(noticeStart).toList();
        var peerNotices = peer.textSourceNotices().stream().skip(peerNoticeStart).toList();
        int count = http - httpStart;
        if (observations.size() == step) observations.add(null);
        observations.set(step, new Observation(request.id(), request.text(), count, notices, peerNotices, state));
        require(state.personal() == (step == 0 ? TextState.MISSING_CREDENTIAL : TextState.READY),
                "Unexpected host personal source");
        require(!state.sponsorEnabled() && state.sponsor() == TextState.SPONSOR_DISABLED,
                "Unexpected S03 sponsor source");
        require(state.ordinaryAllowed() && state.worldAllowed() && state.loadedPhoneContact() && !state.busy(),
                "S03 maid lacks required policy or entity eligibility");
        require(peerNotices.isEmpty(), "S03 source diagnostic reached the other member");
        if (step < 2) {
            if (notices.isEmpty()) return false;
            require(notices.equals(List.of(expected)) && count == 0 && state.ledger().isEmpty() && posts.isEmpty(),
                    "Unexpected S03 negative outcome at step " + step);
        } else {
            if (posts.isEmpty() || !supplierMatched.test(READY_MARKER + request.id())
                    || !media.groupMessages().contains(posts.getFirst())
                    || !peerMedia.groupMessages().contains(posts.getFirst())) return false;
            require(notices.isEmpty() && count == 1 && posts.size() == 1
                    && posts.getFirst().sender().equals(maid) && ANSWER.equals(posts.getFirst().text())
                    && state.ledger().size() == 1, "Unexpected S03 ready outcome");
            Entry entry = state.ledger().getFirst();
            if (entry.status() == Status.RESERVED) return false;
            require(entry.status() == Status.SUCCEEDED && entry.submittedAt() != null
                    && entry.payerType() == PayerType.PERSONAL && host.equals(entry.payer())
                    && host.equals(entry.requester()) && maid.id().equals(entry.maid())
                    && entry.event().sequence() == source.sequence() && entry.stage() == Stage.REPLY
                    && "dashscope-llm".equals(entry.provider()), "S03 reply ledger or payer mismatch");
            return true;
        }
        step++;
        setup = null;
        request = null;
        source = null;
        return false;
    }

    private GroupChatPayloads.Request mention(UUID id, String marker) {
        return new GroupChatPayloads.Request(id, GroupChatPayloads.Action.SEND_MENTIONS,
                group, 0, "@" + NAME + " " + marker, List.of(), null, null, List.of(new Mention(maid, 0)));
    }

    private void configure(MinecraftServer server) {
        try {
            var player = server.getPlayerList().getPlayer(host);
            var payments = GroupChatScheduler.payments(server);
            require(GroupChatScheduler.paymentConnection(player), "S03 requires trusted host");
            if (step == 0) {
                var other = peer.joinedPlayer();
                require(other != null && !host.equals(other.getUUID()), "S03 requires a distinct connected member");
                var entity = NightGroupVideoAcceptanceDriver.spawnMaid(player, player.blockPosition().north(3), NAME);
                MaidStableIdHelper.getOrCreateStableId(entity);
                candidate = MaidGroupChatMembers.authenticated(server, entity);
                maid = candidate.actor();
                GroupChatService.handle(player, new GroupChatPayloads.Request(create, GroupChatPayloads.Action.CREATE,
                        null, 0, "S03 text source fixture", List.of(Actor.player(other.getUUID()), maid)));
                require(GroupChatScheduler.paymentGroupMember(player, group)
                        && GroupChatScheduler.paymentGroupMember(other, group), "S03 group creation failed");
                payments.clear(player, Slot.LLM);
            } else if (step == 1) {
                payments.set(player, Slot.LLM, "dashscope-llm", GroupPayerSmokePayments.key("host", "llm"));
            }
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
    }

    private Snapshot snapshot(MinecraftServer server) {
        try {
            var player = server.getPlayerList().getPlayer(host);
            var payments = GroupChatScheduler.payments(server);
            var history = GroupChatService.timeline(player, group, Direction.LATEST, 0, null);
            var other = peer.joinedPlayer();
            require(other != null && GroupChatScheduler.paymentGroupMember(other, group),
                    "S03 peer must remain connected and in the group");
            var sponsor = payments.sponsorStatus(player, group, GroupChatScheduler.paymentGroupMember(player, group));
            var policyStore = SpaceService.socialPolicy(server);
            var policy = policyStore.effective(new SocialPolicyStore.Scope(host, maid.id().toString()));
            var contact = MaidGroupChatMembers.replyContact(server, candidate);
            return new Snapshot(server.getTickCount(), group, maid.id(), other.getUUID(),
                    policy.social(), policyStore.hasBudgetForNewRequest(System.currentTimeMillis()), contact.maid() != null,
                    contact.maid() != null && MaidGroupChatMembers.busy(server, candidate, contact.maid()),
                    payments.personalTextSource(player).state(), sponsor.enabled(), sponsor.textSource().state(),
                    history.window().rows(), payments.ledger().stream().filter(entry -> group.equals(entry.group())).toList());
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new IllegalStateException(message);
    }
}
