package com.huhutalk.debug;

import com.github.tartaricacid.touhoulittlemaid.ai.agent.tool.ITool;
import com.github.tartaricacid.touhoulittlemaid.ai.agent.tool.ToolRegister;
import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;
import com.huhutalk.HuhuTalk;
import com.huhutalk.common.MaidStableIdHelper;
import com.huhutalk.common.space.SpaceModels.Post;
import com.huhutalk.common.space.SpaceSubject;
import com.huhutalk.core.chat.HuhuTalkChatCallback;
import com.huhutalk.core.contact.MaidContactBook;
import com.huhutalk.core.social.SocialPolicyStore;
import com.huhutalk.core.space.SpaceService;
import com.huhutalk.integration.maid.MaidSpacePublishing;
import com.huhutalk.network.S2CSpacePacket;
import com.mojang.serialization.JsonOps;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.ModList;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.server.ServerStartedEvent;
import net.neoforged.neoforge.event.server.ServerStoppingEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;
import net.neoforged.neoforge.network.registration.NetworkRegistry;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

@EventBusSubscriber(modid = HuhuTalk.MOD_ID, value = Dist.DEDICATED_SERVER)
public final class MaidSpacePrivacyFixtureServer {
    static final String PROFILE = "maid-space-privacy";
    static final String MAID_NAME = "Copper Bell";
    static final String OLD_TEXT = "Copper Bell: first photograph";
    static final String NEW_TEXT = "Copper Bell: new posts only";
    static final String PUBLIC_COMMENT = "Bob can see the copper bell.";
    private static final String TOOL = "huhutalk_set_maid_space_visibility";
    private static final Gson JSON = new GsonBuilder().setPrettyPrinting().create();
    private static Run run;

    private MaidSpacePrivacyFixtureServer() {}

    record MissingPost(UUID postId) {}

    record Scene(String stableId, UUID maid, UUID owner, UUID visitor, String tlmVersion) {
        SpaceSubject author() { return SpaceSubject.maid(stableId); }
    }

    record Narrowing(String tool, String choice, String callId, String result, long appliedAtMillis) {}

    private enum Step { JOIN, FIRST_POST, NARROW, NEXT_POST, AUTO_COMMENT, COMMENT, FORWARD, SETTINGS, HOME_OUTING, FINISHED }

    @SubscribeEvent
    public static void onStarted(ServerStartedEvent event) {
        if (Boolean.getBoolean("huhutalk.maidSpacePrivacyFixture")) {
            run = new Run(event.getServer(), output("huhutalk.maidSpaceFixtureOutput"));
        }
    }

    @SubscribeEvent
    public static void onStopping(ServerStoppingEvent event) {
        if (run != null && run.server == event.getServer()) run.closeModels();
    }

    @SubscribeEvent
    public static void onTick(ServerTickEvent.Post event) {
        if (run == null || run.server != event.getServer() || run.step == Step.FINISHED) return;
        try {
            run.tick();
        } catch (Exception failure) {
            run.closeModels();
            HuhuTalk.LOGGER.error("Maid space privacy server fixture failed in {}", run.step, failure);
            try {
                Map<String, Object> evidence = new LinkedHashMap<>();
                evidence.put("step", run.step);
                evidence.put("reason", failure.toString());
                evidence.put("tlmLoaded", ModList.get().isLoaded("touhou_little_maid"));
                evidence.put("observations", run.observations);
                if (run.outing != null) {
                    var outingState = run.outing.failureState();
                    evidence.put("homeOuting", outingState);
                    HuhuTalk.LOGGER.error("Social HOME outing fixture state {}", outingState);
                }
                write(run.output.resolve("failure.json"), evidence);
            } catch (IOException | RuntimeException evidenceFailure) {
                HuhuTalk.LOGGER.error("Could not save maid space server failure", evidenceFailure);
            }
            run.step = Step.FINISHED;
        }
    }

    private static final class Run {
        private final MinecraftServer server;
        private final Path output;
        private final long joinStartedAt = System.nanoTime();
        private final long joinBudget = Duration.ofSeconds(360).toNanos();
        private final long businessBudgetSeconds = SocialHomeOutingFixture.ENABLED ? 360 : 240;
        private long businessDeadline;
        private final Map<String, Object> observations = new LinkedHashMap<>();
        private Step step = Step.JOIN;
        private Scene scene;
        private EntityMaid maid;
        private MaidSpaceCommentFixtureServer comment;
        private MaidAutoCommentFixtureServer automatic;
        private SpacePrivacySettingsFixtureServer settings;
        private MaidSpaceForwardFixture forward;
        private SocialHomeOutingFixture outing;

        Run(MinecraftServer server, Path output) {
            this.server = server;
            this.output = output;
        }

        void tick() throws Exception {
            if (step == Step.JOIN) {
                require(System.nanoTime() - joinStartedAt < joinBudget,
                        "Server JOIN timed out waiting for two connected space clients");
                ServerPlayer owner = server.getPlayerList().getPlayerByName("HuhuAlice");
                ServerPlayer visitor = server.getPlayerList().getPlayerByName("HuhuBob");
                if (owner == null || visitor == null
                        || !owner.connection.getConnection().isConnected()
                        || !visitor.connection.getConnection().isConnected()
                        || !NetworkRegistry.hasChannel(owner.connection, S2CSpacePacket.TYPE.id())
                        || !NetworkRegistry.hasChannel(visitor.connection, S2CSpacePacket.TYPE.id())) return;
                prepare(owner, visitor);
                long businessStartedAt = System.nanoTime();
                long joinElapsed = businessStartedAt - joinStartedAt;
                require(joinElapsed < joinBudget, "Server JOIN timed out preparing the fixture");
                observations.put("joinElapsedMillis", Duration.ofNanos(joinElapsed).toMillis());
                observations.put("businessBudgetSeconds", businessBudgetSeconds);
                businessDeadline = businessStartedAt + Duration.ofSeconds(businessBudgetSeconds).toNanos();
                step = Step.FIRST_POST;
                write(output.resolve("server-observations.json"), observations);
                write(output.resolve("scene.json"), scene);
                return;
            }
            require(System.nanoTime() - businessDeadline < 0, "Server business window timed out in " + step);
            ServerPlayer owner = server.getPlayerList().getPlayer(scene.owner());
            ServerPlayer visitor = server.getPlayerList().getPlayer(scene.visitor());
            require(owner != null && visitor != null && !visitor.hasPermissions(2) && maid.isOwnedBy(owner)
                    && MaidStableIdHelper.findMaid(server, scene.stableId()) == maid,
                    "Fixture lost the original owner, visitor or real maid");
            switch (step) {
                case FIRST_POST -> {
                    if (!signal("alice", "initial-public")) return;
                    publish("old-post", OLD_TEXT, photograph());
                    step = Step.NARROW;
                }
                case NARROW -> {
                    if (!signal("alice", "owner-open") || !signal("bob", "public-open")) return;
                    narrow(owner);
                    step = Step.NEXT_POST;
                }
                case NEXT_POST -> {
                    if (!signal("alice", "future-public")) return;
                    publish("new-post", NEW_TEXT, null);
                    step = MaidAutoCommentFixtureServer.ENABLED ? Step.AUTO_COMMENT
                            : MaidSpaceCommentFixtureServer.ENABLED ? Step.COMMENT : afterBaseline();
                }
                case AUTO_COMMENT -> {
                    if (automatic == null) {
                        if (!signal("alice", "privacy-checked") || !signal("bob", "history-checked")) return;
                        automatic = new MaidAutoCommentFixtureServer(server, output, scene, maid, owner);
                    }
                    if (automatic.tick()) {
                        automatic.close();
                        step = MaidSpaceCommentFixtureServer.ENABLED ? Step.COMMENT : afterBaseline();
                    }
                }
                case COMMENT -> {
                    if (comment == null) {
                        if (!signal("alice", "privacy-checked") || !signal("bob", "history-checked")) return;
                        comment = new MaidSpaceCommentFixtureServer(server, output, scene, maid,
                                Post.class.cast(observations.get("new-post")));
                    }
                    if (comment.tick()) {
                        comment.close();
                        step = afterBaseline();
                    }
                }
                case SETTINGS -> {
                    if (!signal("alice", "privacy-checked") || !signal("bob", "history-checked")) return;
                    if (settings == null) settings = new SpacePrivacySettingsFixtureServer(server, output, owner, visitor);
                    if (settings.tick(owner, visitor)) step = afterSettings();
                }
                case FORWARD -> {
                    if (!signal("alice", "privacy-checked") || !signal("bob", "history-checked")) return;
                    if (forward == null) forward = new MaidSpaceForwardFixture(server, output, scene, maid,
                            Post.class.cast(observations.get("new-post")));
                    if (!forward.verify() || !signal("bob", "forward-checked")) return;
                    Path publication = output.resolveSibling("alice").resolve("owner-forward-publication.json");
                    if (!Files.isRegularFile(publication)) return;
                    if (!Files.isRegularFile(output.resolve("owner-forward-ready.json"))) {
                        forward.prepareOwnerPost(read(publication, Post.class));
                        return;
                    }
                    Path missing = output.resolveSibling("alice").resolve("missing-forward-checked.json");
                    if (!Files.isRegularFile(missing)) return;
                    forward.verifyDenied(read(missing, MissingPost.class).postId());
                    forward.close();
                    step = SpacePrivacySettingsFixtureServer.ENABLED ? Step.SETTINGS : afterSettings();
                    write(output.resolve("forward-finished.json"), Map.of("complete", true));
                }
                case HOME_OUTING -> {
                    if (outing == null) outing = new SocialHomeOutingFixture(server, output, owner, visitor);
                    if (outing.tick(owner, visitor)) step = Step.FINISHED;
                }
                default -> throw new IllegalStateException("Unexpected server step " + step);
            }
        }

        private Step afterBaseline() {
            return Step.FORWARD;
        }

        private Step afterSettings() {
            return SocialHomeOutingFixture.ENABLED ? Step.HOME_OUTING : Step.FINISHED;
        }

        private void closeModels() {
            if (automatic != null) automatic.close();
            if (comment != null) comment.close();
            if (forward != null) forward.close();
            if (outing != null) outing.close();
        }

        private void prepare(ServerPlayer owner, ServerPlayer visitor) throws IOException {
            String version = tlmVersion();
            require(ToolRegister.getTool(TOOL) != null, "The TLM registry is missing " + TOOL);
            require(!owner.getUUID().equals(visitor.getUUID()) && !visitor.hasPermissions(2),
                    "Expected a distinct ordinary visitor");
            maid = spawnMaid(owner, MAID_NAME, true);
            scene = new Scene(MaidStableIdHelper.getOrCreateStableId(maid), maid.getUUID(),
                    owner.getUUID(), visitor.getUUID(), version);
            SpaceService.socialPolicy(server).setMaidRestrictions(new SocialPolicyStore.Scope(scene.owner(), scene.stableId()),
                    new SocialPolicyStore.Restrictions(true, false));
            observations.put("scene", scene);
            observations.put("pid", ProcessHandle.current().pid());
            observations.put("dedicated", true);
            observations.put("visitorPermissionLevelBelowTwo", true);
        }

        private void publish(String id, String body, byte[] png) throws IOException {
            Post post = SpaceService.publishMaid(server, maid, UUID.randomUUID(), body, png);
            require(post.author().equals(scene.author()) && post.text().equals(body)
                            && (post.image() != null) == (png != null),
                    "Unexpected publication receipt for " + id);
            observations.put(id, post);
            if (png != null) Files.write(output.resolve("source-photo.png"), png);
            write(output.resolve("server-observations.json"), observations);
            write(output.resolve(id + ".json"), post);
        }

        private void narrow(ServerPlayer owner) throws Exception {
            // Keep the server on this tick until Bob has queued real network requests.
            // The handlers can run once the tool has applied the policy and sent invalidation.
            write(output.resolve("narrow-armed.json"), Map.of("tick", server.getTickCount()));
            long until = System.nanoTime() + Duration.ofSeconds(8).toNanos();
            while (!signal("bob", "requests-sent")) {
                require(System.nanoTime() < until, "Bob did not queue the in-flight requests");
                Thread.sleep(25);
            }
            var callback = new FixtureCallback(maid, owner, scene.stableId());
            String callId = "maid-space-privacy-restrict";
            String choice = "owner_only";
            var args = new JsonObject();
            args.addProperty("visibility", choice);
            call(ToolRegister.getTool(TOOL), callId, args, callback);
            var message = callback.getMessages().getLast();
            var receipt = new Narrowing(TOOL, choice, callId, message.message(), System.currentTimeMillis());
            observations.put("narrowing", receipt);
            require(callId.equals(message.toolCallId())
                            && receipt.result().equals("Space visibility choice applied: " + choice),
                    "Maid tool returned " + receipt.result());
            write(output.resolve("server-observations.json"), observations);
            write(output.resolve("narrowed.json"), receipt);
        }

        private boolean signal(String role, String name) {
            return Files.isRegularFile(output.resolveSibling(role).resolve(name + ".json"));
        }
    }

    static EntityMaid spawnMaid(ServerPlayer owner, String name, boolean equip) {
        var server = owner.serverLevel().getServer();
        var level = owner.serverLevel();
        var maid = new EntityMaid(level);
        maid.setPos(owner.getX() + 2, owner.getY(), owner.getZ() + 1);
        maid.setTame(true, true);
        maid.setOwnerUUID(owner.getUUID());
        maid.setPersistenceRequired();
        maid.setNoAi(true);
        maid.setInvulnerable(true);
        maid.setCustomName(Component.literal(name));
        if (equip) MaidSpaceCommentFixtureServer.equip(maid);
        String stableId = MaidStableIdHelper.getOrCreateStableId(maid);
        require(level.addFreshEntity(maid) && maid.isTame() && maid.isOwnedBy(owner)
                        && MaidSpacePublishing.isEligible(maid) && MaidStableIdHelper.findMaid(server, stableId) == maid,
                "Could not add the tamed maid to Alice's world");
        var contacts = MaidContactBook.get(server);
        contacts.markOnline(stableId, name, level.dimension().location().toString(),
                level.getGameTime(), owner.getUUID().toString());
        require(owner.getUUID().toString().equals(contacts.getEntry(stableId).getOwnerUuid()),
                "Maid contact does not belong to Alice");
        return maid;
    }

    private static <T> void call(ITool<T> tool, String id, JsonObject args, FixtureCallback callback) {
        require(tool != null, "The registered visibility tool disappeared");
        T decoded = tool.codec().parse(JsonOps.INSTANCE, args).getOrThrow();
        require(tool.onCall(id, decoded, callback) == callback, "Tool returned a different phone callback");
    }

    private static final class FixtureCallback extends HuhuTalkChatCallback {
        FixtureCallback(EntityMaid maid, ServerPlayer owner, String stableId) {
            super(maid.getAiChatManager(), new ArrayList<>(), owner, stableId, false, null, true);
        }
    }

    static byte[] photograph() throws IOException {
        var image = new BufferedImage(120, 84, BufferedImage.TYPE_INT_RGB);
        var painter = image.createGraphics();
        try {
            painter.setColor(new java.awt.Color(0x204858));
            painter.fillRect(0, 0, 120, 84);
            painter.setColor(new java.awt.Color(0xf7b05c));
            painter.fillOval(37, 10, 46, 55);
            painter.fillRect(33, 56, 54, 9);
            painter.fillOval(54, 65, 12, 9);
        } finally {
            painter.dispose();
        }
        var bytes = new ByteArrayOutputStream();
        require(ImageIO.write(image, "png", bytes), "Could not encode the fixture photograph");
        return bytes.toByteArray();
    }

    static String tlmVersion() {
        return ModList.get().getModContainerById("touhou_little_maid").orElseThrow(
                () -> new IllegalStateException("The fixed host did not load TLM")).getModInfo().getVersion().toString();
    }

    static Path output(String property) {
        String value = System.getProperty(property);
        require(value != null && !value.isBlank(), "Missing fixture property " + property);
        return Path.of(value);
    }

    static void write(Path path, Object value) throws IOException {
        Files.createDirectories(path.getParent());
        Path temporary = path.resolveSibling(path.getFileName() + ".tmp");
        Files.writeString(temporary, JSON.toJson(value));
        Files.move(temporary, path, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
    }

    static <T> T read(Path path, Class<T> type) throws IOException {
        return JSON.fromJson(Files.readString(path), type);
    }

    static void require(boolean condition, String reason) {
        if (!condition) throw new IllegalStateException(reason);
    }
}
