package com.huhutalk.debug;

import com.github.tartaricacid.touhoulittlemaid.entity.chatbubble.implement.TextChatBubbleData;
import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.huhutalk.HuhuTalk;
import com.huhutalk.common.MaidStableIdHelper;
import com.huhutalk.common.chat.GroupChat.Actor;
import com.huhutalk.common.chat.GroupChat.Group;
import com.huhutalk.core.contact.PlayerContactBook;
import com.huhutalk.core.social.GroupChatService;
import com.huhutalk.core.social.GroupReminderService;
import com.huhutalk.core.social.SocialPolicyStore;
import com.huhutalk.core.space.SpaceService;
import com.huhutalk.network.GroupChatPayloads.Action;
import com.huhutalk.network.GroupChatPayloads.ReadThrough;
import com.huhutalk.network.GroupChatPayloads.Reminder;
import com.huhutalk.network.GroupChatPayloads.Request;
import com.huhutalk.network.GroupChatPayloads.Response;
import com.huhutalk.network.GroupChatPayloads.Status;
import com.huhutalk.network.SocialSettingsPayloads;
import com.huhutalk.phone.PhoneOverlay;
import com.huhutalk.phone.pages.GroupChatPage;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInboundHandlerAdapter;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.common.ClientboundCustomPayloadPacket;
import net.minecraft.network.protocol.common.ServerboundCustomPayloadPacket;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Difficulty;
import net.minecraft.world.level.block.Blocks;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.event.entity.EntityJoinLevelEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentLinkedQueue;

import static com.huhutalk.debug.SocialLifeFactsAcceptanceDriver.expectedWorld;
import static com.huhutalk.debug.SocialLifeFactsAcceptanceDriver.readRequests;
import static com.huhutalk.debug.SocialLifeFactsAcceptanceDriver.world;

@EventBusSubscriber(modid = HuhuTalk.MOD_ID, value = Dist.CLIENT)
public final class NightReminderAcceptanceDriver {
    private static final String PROFILE = "night-reminder";
    private static final String OBSERVER = "huhutalk_night_reminder_acceptance";
    private static final List<String> CHECKS = List.of("unread-member", "in-person", "deduplication");
    private static final Gson JSON = new GsonBuilder().setPrettyPrinting().create();
    private static final ConcurrentLinkedQueue<Object> PACKETS = new ConcurrentLinkedQueue<>();
    private static volatile Group openGroup;
    private static volatile UUID clientBubble;
    private static volatile boolean clientReady;
    private static volatile boolean done;
    private static Run run;

    private NightReminderAcceptanceDriver() {}

    private static boolean enabled() {
        return PROFILE.equals(System.getProperty("huhutalk.acceptanceProfile"))
                && !System.getProperty("huhutalk.acceptanceOutput", "").isBlank()
                && !System.getProperty("huhutalk.voiceBubbleSmokeWorld", "").isBlank();
    }

    @SubscribeEvent(priority = EventPriority.HIGHEST)
    public static void onJoin(EntityJoinLevelEvent event) {
        if (enabled() && event.getEntity() instanceof EntityMaid maid
                && event.getLevel() instanceof net.minecraft.server.level.ServerLevel level
                && !level.getServer().isDedicatedServer() && world(level.getServer()).equals(expectedWorld())
                && (run == null || !run.spawned.contains(maid.getUUID()))) event.setCanceled(true);
    }

    @SubscribeEvent
    public static void onClient(ClientTickEvent.Post event) {
        if (!enabled()) return;
        var mc = Minecraft.getInstance();
        if (done) {
            mc.stop();
            return;
        }
        var listener = mc.getConnection();
        if (listener == null || mc.player == null) return;
        var channel = listener.getConnection().channel();
        if (channel.pipeline().get(OBSERVER) == null) {
            channel.pipeline().addBefore("packet_handler", OBSERVER, new ChannelInboundHandlerAdapter() {
                @Override public void channelRead(ChannelHandlerContext context, Object data) throws Exception {
                    if (data instanceof ClientboundCustomPayloadPacket wrapper) {
                        var payload = wrapper.payload();
                        if (payload instanceof Response || payload instanceof ReadThrough || payload instanceof Reminder) {
                            PACKETS.add(payload);
                        }
                    }
                    super.channelRead(context, data);
                }
            });
        }
        clientReady = true;
        try {
            Group group = openGroup;
            if (group != null && mc.screen == null) {
                if (!PhoneOverlay.isVisible()) PhoneOverlay.toggle();
                PhoneOverlay.pushPage(chatPage(group));
                openGroup = null;
            }
            for (Object payload : PACKETS) {
                if (payload instanceof Reminder notice
                        && mc.player.level().getEntity(notice.maidEntity()) instanceof EntityMaid maid
                        && maid.getUUID().equals(notice.maidUuid())
                        && maid.getChatBubbleManager().getChatBubbleDataCollection().chatBubbles().values().stream()
                                .anyMatch(TextChatBubbleData.class::isInstance)) clientBubble = maid.getUUID();
            }
        } catch (ReflectiveOperationException | RuntimeException failure) {
            PACKETS.add(failure);
        }
    }

    /** Enter the actual chat page from an authorized group response. The page requests and renders its own history. */
    private static GroupChatPage chatPage(Group group) throws ReflectiveOperationException {
        Class<?> view = Class.forName(GroupChatPage.class.getName() + "$View");
        var constructor = GroupChatPage.class.getDeclaredConstructor(view, Group.class);
        constructor.setAccessible(true);
        for (Object value : view.getEnumConstants()) {
            if (value.toString().equals("CHAT")) return constructor.newInstance(value, group);
        }
        throw new IllegalStateException("group_chat_page_missing");
    }

    @SubscribeEvent
    public static void onServer(ServerTickEvent.Pre event) {
        var server = event.getServer();
        if (!enabled() || !clientReady || done || server.isDedicatedServer() || !world(server).equals(expectedWorld())
                || server.getPlayerList().getPlayers().size() != 1 || server.getTickCount() % 5 != 0) return;
        try {
            if (run == null) run = new Run(server, server.getPlayerList().getPlayers().getFirst());
            run.tick();
        } catch (IOException | ReflectiveOperationException | RuntimeException failure) {
            HuhuTalk.LOGGER.error("Night reminder acceptance failed", failure);
            finish(failure.toString());
        }
    }

    private enum Phase { SETUP, FIRST_GROUP, ADD_MEMBER, SECOND_GROUP, READ, REVOKED, FAR, NEAR, REPLAY }

    private static final class Run {
        final MinecraftServer server;
        final ServerPlayer owner;
        final Path root;
        final List<UUID> spawned = new ArrayList<>();
        final List<Response> peerPushes = new ArrayList<>();
        final Map<String, Object> checks = new LinkedHashMap<>();
        final SocialPolicyStore policy;
        SocialGroupAcceptanceDriver.ControlledPlayer peer;
        EntityMaid nearbyNonMember;
        EntityMaid speaker;
        BlockPos center;
        Group first;
        Group second;
        UUID pending;
        UUID sourceId;
        long readSequence;
        long sourceSequence;
        long due;
        long phaseAfter;
        final long deadline = System.nanoTime() + Duration.ofMinutes(4).toNanos();
        Phase phase = Phase.SETUP;

        Run(MinecraftServer server, ServerPlayer owner) throws IOException {
            this.server = server;
            this.owner = owner;
            root = world(server).toRealPath();
            require(root.equals(expectedWorld().toRealPath()) && owner.serverLevel() == server.overworld(),
                    "isolated_world_mismatch");
            policy = SpaceService.socialPolicy(server);
        }

        void tick() throws IOException, ReflectiveOperationException {
            require(System.nanoTime() < deadline, "timeout_" + phase);
            for (Object packet : PACKETS) {
                if (packet instanceof Exception failure) throw new IllegalStateException("client_phone_failure", failure);
            }
            switch (phase) {
                case SETUP -> setup();
                case FIRST_GROUP -> {
                    Response reply = reply();
                    if (reply == null) return;
                    first = reply.groups().getFirst();
                    var added = peer.ask(request(Action.ADD_MAIDS, first.id(), "", List.of(actor(nearbyNonMember))));
                    require(added.status() == Status.OK, "peer_maid_not_admitted");
                    first = added.groups().getFirst();
                    phaseAfter = System.nanoTime() + Duration.ofMillis(300).toNanos();
                    phase = Phase.ADD_MEMBER;
                }
                case ADD_MEMBER -> {
                    if (System.nanoTime() < phaseAfter) return;
                    ask(request(Action.CREATE, null, "Reminder private group", List.of(actor(speaker))));
                    phase = Phase.SECOND_GROUP;
                }
                case SECOND_GROUP -> {
                    Response reply = reply();
                    if (reply == null) return;
                    second = reply.groups().getFirst();
                    seed();
                    phase = Phase.READ;
                }
                case READ -> {
                    if (PACKETS.stream().noneMatch(packet -> packet instanceof ReadThrough read
                            && read.group().equals(first.id()) && read.sequence() == readSequence)) return;
                    require(readCursor(first) == readSequence && readCursor(second) == 0, "read_cursor_isolation");
                    require(groupFile(first).getAsJsonArray("reminders").asList().stream().noneMatch(value ->
                                    value.getAsJsonObject().get("recipient").getAsString().equals(owner.getUUID().toString())), "read_reminder_still_pending");
                    var remaining = groupFile(second).getAsJsonArray("reminders");
                    require(remaining.size() == 1 && remaining.get(0).getAsJsonObject().get("sequence").getAsLong() == sourceSequence,
                            "resolved_or_nonmember_source_left_pending");
                    checks.put("unread-member", Map.of("firstGroup", first.id(), "secondGroup", second.id(),
                            "participantsInFirstGroup", first.members(), "phoneReadThrough", readSequence,
                            "secondGroupReadThrough", 0, "remainingSource", remaining.get(0),
                            "offlineAndReconnectedPeerHistory", true, "nonmemberWriteAndReadReceiptDenied", true));
                    // B stays physically near, but its live owner no longer matches this group's grant.
                    speaker.setOwnerUUID(peer.player.getUUID());
                    phase = Phase.REVOKED;
                }
                case REVOKED -> {
                    if (System.currentTimeMillis() < due + 7_000) return;
                    require(notices().isEmpty() && receipts().isEmpty(), "revoked_or_nonmember_maid_reminded");
                    speaker.setOwnerUUID(owner.getUUID());
                    place(speaker, 12);
                    phaseAfter = System.nanoTime() + Duration.ofSeconds(7).toNanos();
                    phase = Phase.FAR;
                }
                case FAR -> {
                    if (System.nanoTime() < phaseAfter) return;
                    require(notices().isEmpty() && receipts().isEmpty(), "out_of_range_maid_reminded");
                    place(speaker, 2);
                    phase = Phase.NEAR;
                }
                case NEAR -> {
                    if (notices().isEmpty() || clientBubble == null) return;
                    require(notices().size() == 1, "multiple_initial_notices");
                    var notice = notices().getFirst();
                    require(notice.maidUuid().equals(speaker.getUUID()) && notice.maidUuid().equals(clientBubble)
                            && notice.group().equals(second.id()) && notice.sequence() == sourceSequence,
                            "in_person_receipt_mismatch");
                    require(readCursor(second) == 0, "reminder_changed_read_cursor");
                    checks.put("in-person", Map.of("recipient", owner.getUUID(), "packet", notice,
                            "liveDistance", speaker.distanceTo(owner), "visibleClientBubbleData", clientBubble,
                            "excludedOutOfRange", true, "excludedRevokedAndNonMemberMaids", true));
                    GroupReminderService.stop(server);
                    var same = GroupChatService.sendAsMaid(server, speaker, second.id(), sourceId, sourceText());
                    require(same.sequence() == sourceSequence, "source_retry_appended");
                    phaseAfter = System.nanoTime() + Duration.ofSeconds(8).toNanos();
                    phase = Phase.REPLAY;
                }
                case REPLAY -> {
                    if (System.nanoTime() < phaseAfter) return;
                    var receipts = receipts();
                    require(notices().size() == 1 && receipts.size() == 1
                            && receipts.getFirst().status() == SocialPolicyStore.Status.SUCCEEDED
                            && groupFile(second).getAsJsonArray("reminders").isEmpty(), "duplicate_after_recovery");
                    var diskPolicy = new SocialPolicyStore(root);
                    require(diskPolicy.receipt(receipts.getFirst().id()).isPresent(), "budget_receipt_not_persisted");
                    require(readRequests(root).size() == 1 && receipts.getFirst().usage() == null,
                            "unexpected_model_request_or_usage");
                    checks.put("deduplication", Map.of("sourceRetrySequence", sourceSequence,
                            "packetCount", notices().size(), "diskReceipt", receipts.getFirst(),
                            "restartMethod", "clear reminder scheduler state and re-read group and policy files in same JVM",
                            "modelRequests", 0, "reason", "deterministic targeting and delivery"));
                    finish(null);
                }
            }
        }

        void setup() throws IOException, ReflectiveOperationException {
            server.setDifficulty(Difficulty.PEACEFUL, true);
            policy.setWorld(new SocialPolicyStore.WorldPolicy(SocialPolicyStore.Activity.DAILY, 5));
            require(readRequests(root).isEmpty(), "world_template_has_social_requests");
            var settings = new SocialSettingsPayloads.Request(UUID.randomUUID(), owner.level().dimension().location(),
                    "", SocialSettingsPayloads.Field.GROUP_REMINDER, 1);
            owner.connection.handleCustomPayload(new ServerboundCustomPayloadPacket(settings));
            require(policy.ownerRestrictions(owner.getUUID()).groupReminder(), "owner_setting_not_persisted");

            peer = new SocialGroupAcceptanceDriver.ControlledPlayer(server, owner.serverLevel(), peerPushes);
            PlayerContactBook.get(server).addOrRefresh(server, owner, peer.player.getUUID());
            var origin = owner.blockPosition();
            center = origin.atY(Math.min(owner.level().getMaxBuildHeight() - 8, Math.max(95, origin.getY() + 10)));
            for (var pos : BlockPos.betweenClosed(center.offset(-2, -1, -2), center.offset(13, -1, 2))) {
                owner.serverLevel().setBlockAndUpdate(pos, Blocks.GRASS_BLOCK.defaultBlockState());
            }
            owner.teleportTo(center.getX() + 0.5, center.getY(), center.getZ() + 0.5);
            nearbyNonMember = maid(peer.player, "Nearby nonmember", 1);
            speaker = maid(owner, "Reminder maid", 2);
            ask(request(Action.CREATE, null, "Four member group", List.of(Actor.player(peer.player.getUUID()), actor(speaker))));
            phase = Phase.FIRST_GROUP;
        }

        void seed() throws IOException, ReflectiveOperationException {
            require(first.members().size() == 4 && second.members().size() == 2, "unexpected_group_members");
            var profile = peer.player.getGameProfile();
            peer.close();
            require(server.getPlayerList().getPlayer(profile.getId()) == null, "peer_still_connected");
            String name = owner.getGameProfile().getName();
            var broadcast = GroupChatService.sendAsMaid(server, speaker, first.id(), UUID.randomUUID(),
                    "@" + name + " @GroupPeer, please check the group.");
            readSequence = broadcast.sequence();
            peer = new SocialGroupAcceptanceDriver.ControlledPlayer(server, owner.serverLevel(), peerPushes, profile);
            var history = peer.ask(request(Action.HISTORY, first.id(), "", List.of()));
            require(history.status() == Status.OK && history.messages().contains(broadcast), "peer_reconnect_history_missing");
            var denied = peer.ask(request(Action.SEND, second.id(), "@" + name + " forbidden", List.of()));
            require(denied.status() == Status.DENIED, "nonmember_send_not_denied");
            require(!GroupChatService.markRead(peer.player, second.id(), 1), "nonmember_read_receipt_not_denied");

            var resolved = GroupChatService.sendAsMaid(server, speaker, second.id(), UUID.randomUUID(),
                    name + ", is the chest full?");
            GroupChatService.sendAsMaid(server, speaker, second.id(), UUID.randomUUID(), "resolved #" + resolved.sequence());
            sourceId = UUID.randomUUID();
            var source = GroupChatService.sendAsMaid(server, speaker, second.id(), sourceId, sourceText());
            sourceSequence = source.sequence();
            due = source.timestampMillis() + Duration.ofMinutes(2).toMillis();
            require(readCursor(first) == 0 && readCursor(second) == 0, "background_delivery_marked_read");
            openGroup = first;
        }

        String sourceText() {
            return owner.getGameProfile().getName() + ", please check the new group request.";
        }

        EntityMaid maid(ServerPlayer maidOwner, String name, int offset) {
            var maid = new EntityMaid(owner.serverLevel());
            maid.setTame(true, true);
            maid.setOwnerUUID(maidOwner.getUUID());
            maid.setNoAi(true);
            maid.setPersistenceRequired();
            maid.setCustomName(Component.literal(name));
            maid.setModelId("geckolib:winefox");
            maid.getConfigManager().setChatBubbleShow(true);
            place(maid, offset);
            spawned.add(maid.getUUID());
            require(owner.serverLevel().addFreshEntity(maid), "maid_not_spawned");
            return maid;
        }

        void place(EntityMaid maid, int offset) {
            maid.teleportTo(center.getX() + offset + 0.5, center.getY(), center.getZ() + 0.5);
        }

        void ask(Request request) {
            pending = request.id();
            owner.connection.handleCustomPayload(new ServerboundCustomPayloadPacket(request.payload()));
        }

        Response reply() {
            for (Object packet : PACKETS) {
                if (packet instanceof Response response && pending.equals(response.request())) {
                    require(response.status() == Status.OK, "group_creation_" + response.status());
                    return response;
                }
            }
            return null;
        }

        long readCursor(Group group) throws IOException {
            var values = groupFile(group).getAsJsonObject("readThrough");
            var cursor = values.get(owner.getUUID().toString());
            return cursor == null ? 0 : cursor.getAsLong();
        }

        JsonObject groupFile(Group group) throws IOException {
            Path file = root.resolve("huhutalk_group_chat").resolve(group.id() + ".json");
            return JsonParser.parseString(Files.readString(file)).getAsJsonObject();
        }

        List<SocialPolicyStore.Request> receipts() throws IOException {
            return readRequests(root).stream().filter(entry -> entry.stage() == SocialPolicyStore.Stage.GROUP_REMINDER).toList();
        }
    }

    private static List<Reminder> notices() {
        return PACKETS.stream().filter(Reminder.class::isInstance).map(Reminder.class::cast).toList();
    }

    private static Actor actor(EntityMaid maid) {
        return Actor.maid(UUID.fromString(MaidStableIdHelper.getOrCreateStableId(maid)));
    }

    private static Request request(Action action, UUID group, String text, List<Actor> selected) {
        return new Request(UUID.randomUUID(), action, group, 0, text, selected);
    }

    private static void finish(String failure) {
        try {
            if (run != null && run.peer != null) run.peer.close();
            var checks = new LinkedHashMap<String, Object>();
            for (String id : CHECKS) {
                Object detail = run == null ? null : run.checks.get(id);
                String file = id + ".json";
                write(file, detail == null ? Map.of("status", "not_run", "failure", String.valueOf(failure)) : detail);
                checks.put(id, Map.of("status", detail == null ? "failed" : "passed", "evidence", List.of(file)));
            }
            var result = new LinkedHashMap<String, Object>();
            result.put("schema", 1);
            result.put("profile", PROFILE);
            result.put("completed", true);
            // Required by the fixed host profile. No model call is used by this feature.
            result.put("model", "deepseek-v4-flash");
            result.put("modelRequests", 0);
            result.put("checks", checks);
            result.put("failure", failure);
            write("acceptance.json", result);
        } catch (IOException | RuntimeException error) {
            HuhuTalk.LOGGER.error("Could not write reminder acceptance evidence", error);
        } finally {
            done = true;
        }
    }

    private static void write(String name, Object value) throws IOException {
        Path output = Path.of(System.getProperty("huhutalk.acceptanceOutput"));
        Files.createDirectories(output);
        Path temporary = Files.createTempFile(output, ".reminder-", ".tmp");
        try {
            Files.writeString(temporary, JSON.toJson(value));
            Files.move(temporary, output.resolve(name), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    private static void require(boolean condition, String failure) {
        if (!condition) throw new IllegalStateException(failure);
    }
}
