package com.huhutalk.debug;

import com.github.tartaricacid.touhoulittlemaid.ai.manager.entity.LLMCallback;
import com.github.tartaricacid.touhoulittlemaid.ai.manager.response.ResponseChat;
import com.github.tartaricacid.touhoulittlemaid.ai.manager.site.AvailableSites;
import com.github.tartaricacid.touhoulittlemaid.ai.service.llm.LLMClient;
import com.github.tartaricacid.touhoulittlemaid.ai.service.llm.LLMMessage;
import com.github.tartaricacid.touhoulittlemaid.ai.service.llm.openai.LLMOpenAISite;
import com.github.tartaricacid.touhoulittlemaid.ai.service.llm.openai.response.Message;
import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import com.github.tartaricacid.touhoulittlemaid.client.renderer.entity.EntityMaidRenderer;
import com.github.tartaricacid.touhoulittlemaid.client.renderer.entity.GeckoEntityMaidRenderer;
import com.github.tartaricacid.touhoulittlemaid.client.resource.CustomPackLoader;
import com.github.tartaricacid.touhoulittlemaid.geckolib3.geo.animated.AnimatedGeoModel;
import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.huhutalk.api.phone.ui.PhoneText;
import com.huhutalk.client.ChatHistoryStorage;
import com.huhutalk.client.PhotoLibrary;
import com.huhutalk.common.voice.MaidSelfieFraming;
import com.huhutalk.core.chat.HuhuTalkChatCallback;
import com.huhutalk.core.chat.MaidChatHandler;
import com.huhutalk.core.chat.TakeMaidSelfieTool;
import com.huhutalk.integration.maid.mixin.targets.EntityMaidVideoRendererAccessor;
import com.huhutalk.phone.PhoneOverlay;
import com.huhutalk.phone.pages.ChatPage;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Difficulty;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.phys.Vec3;

import javax.imageio.ImageIO;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/** Runs after the initial chat/call checks, on the same phone page and integrated server. */
final class GroupSelfieAcceptance {
    static final String GROUP = "selfie-group-near";
    static final String SOLO = "selfie-solo";
    static final String FAR = "selfie-group-too-far";
    static final String OCCLUDED = "selfie-group-occluded";
    static final String OTHER_DIMENSION = "selfie-group-other-dimension";
    private static final String SITE = "huhutalk_group_selfie_acceptance";
    private static final String PORTRAIT_MODEL = "geckolib:winefox";
    private static final double GROUP_LIMIT = MaidSelfieFraming.GROUP_MAX_DISTANCE;
    private static final int TIMEOUT_TICKS = 300;
    private static final int SETTLE_TICKS = 40;

    private static final List<Scenario> SCENARIOS = List.of(
            new Scenario(GROUP, "你能和我一起拍一张合影吗？", MaidSelfieFraming.GROUP, null),
            new Scenario(SOLO, "请给我发一张你自己的自拍。", MaidSelfieFraming.PORTRAIT, null),
            new Scenario(FAR, "我们离得比较远，还能拍张合影吗？", MaidSelfieFraming.GROUP,
                    "gui.huhutalk.chat.selfie.group_too_far"),
            new Scenario(OCCLUDED, "隔着墙也能和我拍一张合影吗？", MaidSelfieFraming.GROUP,
                    "gui.huhutalk.chat.selfie.group_failed"),
            new Scenario(OTHER_DIMENSION, "我到了另一个维度，还能一起拍合影吗？", MaidSelfieFraming.GROUP,
                    "message.huhutalk.chat.selfie_unavailable"));

    private record Scenario(String id, String prompt, MaidSelfieFraming framing, String noticeKey) {}

    private record Subject(UUID uuid, int entityId, String dimension, Vec3 position) {
        static Subject read(Entity entity) {
            return new Subject(entity.getUUID(), entity.getId(),
                    entity.level().dimension().location().toString(), entity.position());
        }
    }

    private record Scene(Subject player, Subject maid) {
        boolean sameDimension() {
            return player.dimension().equals(maid.dimension());
        }

        double distance() {
            return player.position().distanceTo(maid.position());
        }
    }

    private record Placement(Scene scene, Map<String, String> occlusion) {}
    private record Bubble(Object text, Object image, boolean player, boolean error, Object gameTime) {}
    private record Snapshot(List<ChatHistoryStorage.ChatMessageEntry> history, List<Bubble> bubbles) {}
    private record ModelResult(Scene scene, String toolResult) {}

    private final MinecraftServer server;
    private final ChatPage chat;
    private final String stableId;
    private final Path output;
    private final Gson gson = new Gson();

    private int index;
    private int ticks;
    private int settledTicks;
    private int receiptTicks;
    private CompletableFuture<Placement> placement;
    private CompletableFuture<Void> restoration;
    private Snapshot before;
    private boolean shotRequested;
    private volatile Scenario submitted;
    private volatile ModelResult modelResult;
    private volatile RuntimeException modelError;

    // World and fake-site changes stay on the integrated server thread.
    private EntityMaid maid;
    private ServerLevel home;
    private BlockPos stage;
    private Vec3 originalMaidPosition;
    private Vec3 originalPlayerPosition;
    private float originalPlayerYaw;
    private float originalPlayerPitch;
    private boolean originalNoAi;
    private boolean forcedMaidChunk;
    private String originalSite;
    private String originalModel;

    GroupSelfieAcceptance(MinecraftServer server, ChatPage chat, String stableId, Path output) {
        this.server = server;
        this.chat = chat;
        this.stableId = stableId;
        this.output = output;
    }

    boolean tick(Minecraft mc, boolean uiSettled) {
        if (index == SCENARIOS.size()) {
            if (restoration == null) restoration = server.submit(this::restore);
            if (!restoration.isDone()) return false;
            try {
                restoration.join();
            } catch (RuntimeException exception) {
                ChatCallUiAcceptanceDriver.put(OTHER_DIMENSION, "restorationError", exception.toString());
                ChatCallUiAcceptanceDriver.mark(OTHER_DIMENSION, false, "Isolated position/site restoration failed");
            }
            return true;
        }
        Scenario scenario = SCENARIOS.get(index);
        try {
            if (placement == null) {
                put(scenario, "stableId", stableId);
                put(scenario, "prompt", scenario.prompt());
                put(scenario, "framing", scenario.framing().id());
                put(scenario, "expectedNoticeKey", scenario.noticeKey());
                placement = server.submit(() -> place(scenario));
            }
            if (placement.isDone()) {
                Placement arranged = placement.join();
                Scene scene = arranged.scene();
                put(scenario, "serverPlacement", scene);
                put(scenario, "occlusion", arranged.occlusion());
                if (before == null) {
                    settledTicks = ready(mc, scene, uiSettled, scenario) ? settledTicks + 1 : 0;
                    if (settledTicks >= 12) {
                        put(scenario, "display", ChatCallUiAcceptanceDriver.display(mc));
                        before = snapshot();
                        put(scenario, "historyBefore", before.history());
                        put(scenario, "bubblesBefore", before.bubbles());
                        submitted = scenario;
                        chat.onInputFinished(scenario.prompt(), true);
                        ticks = 0;
                    }
                } else if (observe(mc, scenario)) {
                    complete(scenario, true, "Observed the expected new chat receipt and saved its rendered bubble");
                    return false;
                }
            }
            if (++ticks >= TIMEOUT_TICKS) {
                if (scenario.id().equals(SOLO)) recordPortraitState(mc, scenario);
                complete(scenario, false, before == null
                        ? "Timed out waiting for the isolated scene and original chat page"
                        : "Timed out waiting for the tool receipt in the original chat");
            }
        } catch (Exception exception) {
            complete(scenario, false, exception.toString());
        }
        return false;
    }

    private boolean ready(Minecraft mc, Scene scene, boolean uiSettled, Scenario scenario) {
        if (mc.screen != null || mc.player == null || mc.level == null || !uiSettled
                || !PhoneOverlay.isVisible() || PhoneOverlay.getCurrentPage() != chat
                || !chat.matchesMaid(stableId) || !near(mc.player, scene.player())) return false;
        if (!scene.sameDimension()) return true;
        Entity subject = mc.level.getEntity(scene.maid().entityId());
        if (!(subject instanceof EntityMaid clientMaid) || !near(subject, scene.maid())) return false;
        if (scenario.id().equals(SOLO)) {
            float[] angles = lookAt(mc.player.getEyePosition(), clientMaid.getEyePosition());
            mc.player.setYRot(angles[0]);
            mc.player.setXRot(angles[1]);
            mc.player.setYHeadRot(angles[0]);
            var info = CustomPackLoader.MAID_MODELS.getInfo(PORTRAIT_MODEL);
            boolean registered = info.isPresent() && info.get().isGeckoModel();
            AnimatedGeoModel model = null;
            var renderer = mc.getEntityRenderDispatcher().getRenderer(clientMaid);
            if (registered && PORTRAIT_MODEL.equals(clientMaid.getModelId())
                    && renderer instanceof EntityMaidRenderer wrapper) {
                GeckoEntityMaidRenderer<Mob> gecko =
                        ((EntityMaidVideoRendererAccessor) wrapper).huhutalk$geckoEntityMaidRenderer();
                if (gecko != null && gecko.getAnimatableEntity(clientMaid) != null) {
                    var animatable = gecko.getAnimatableEntity(clientMaid);
                    animatable.setMaidInfo(info.get());
                    model = animatable.getCurrentModel();
                }
            }
            boolean attachment = model != null && !model.rightHandBones().isEmpty()
                    && model.bones().containsKey("RightArm") && model.bones().containsKey("RightForeArm");
            put(scenario, "portraitResource", Map.of("requestedModel", PORTRAIT_MODEL,
                    "clientModel", clientMaid.getModelId(), "registeredGecko", registered,
                    "animatedModelLoaded", model != null, "handAttachmentPresent", attachment));
            if (!attachment) return false;
        }
        return mc.levelRenderer.isSectionCompiled(subject.blockPosition())
                && mc.levelRenderer.isSectionCompiled(mc.player.blockPosition());
    }

    private static float[] lookAt(Vec3 eye, Vec3 target) {
        double dx = target.x - eye.x;
        double dz = target.z - eye.z;
        double horizontal = Math.sqrt(dx * dx + dz * dz);
        return new float[]{(float) (Math.atan2(-dx, dz) * (180.0D / Math.PI)),
                (float) (-Math.atan2(target.y - eye.y, horizontal) * (180.0D / Math.PI))};
    }

    private void recordPortraitState(Minecraft mc, Scenario scenario) {
        Map<String, Object> state = new LinkedHashMap<>();
        state.put("clientYaw", mc.player == null ? null : mc.player.getYRot());
        state.put("clientPitch", mc.player == null ? null : mc.player.getXRot());
        Entity subject = mc.level == null || placement == null || !placement.isDone()
                || placement.isCompletedExceptionally() ? null : mc.level.getEntity(placement.join().scene().maid().entityId());
        state.put("targetPresent", subject instanceof EntityMaid);
        if (mc.player != null && subject instanceof EntityMaid clientMaid) {
            float[] angles = lookAt(mc.player.getEyePosition(), clientMaid.getEyePosition());
            state.put("targetYaw", angles[0]);
            state.put("targetPitch", angles[1]);
            var renderer = mc.getEntityRenderDispatcher().getRenderer(clientMaid);
            state.put("renderer", renderer.getClass().getName());
            state.put("clientModel", clientMaid.getModelId());
            var info = CustomPackLoader.MAID_MODELS.getInfo(PORTRAIT_MODEL);
            state.put("registeredGecko", info.isPresent() && info.get().isGeckoModel());
            AnimatedGeoModel model = null;
            boolean animatablePresent = false;
            if (renderer instanceof EntityMaidRenderer wrapper) {
                var gecko = ((EntityMaidVideoRendererAccessor) wrapper).huhutalk$geckoEntityMaidRenderer();
                if (gecko != null) {
                    var animatable = gecko.getAnimatableEntity(clientMaid);
                    animatablePresent = animatable != null;
                    if (animatable != null) model = animatable.getCurrentModel();
                }
            }
            state.put("animatablePresent", animatablePresent);
            state.put("animatedModelLoaded", model != null);
            state.put("rightHandBones", model == null ? null : model.rightHandBones().size());
            state.put("rightArm", model != null && model.bones().containsKey("RightArm"));
            state.put("rightForeArm", model != null && model.bones().containsKey("RightForeArm"));
        }
        put(scenario, "portraitTimeout", state);
    }

    private static boolean near(Entity entity, Subject subject) {
        return entity.getUUID().equals(subject.uuid())
                && entity.level().dimension().location().toString().equals(subject.dimension())
                && entity.position().distanceToSqr(subject.position()) < 0.25D;
    }

    private boolean observe(Minecraft mc, Scenario scenario) throws Exception {
        Snapshot after = snapshot();
        List<ChatHistoryStorage.ChatMessageEntry> history = added(before.history(), after.history());
        List<Bubble> bubbles = added(before.bubbles(), after.bubbles());
        put(scenario, "historyAdded", history);
        put(scenario, "bubblesAdded", bubbles);
        put(scenario, "historyCountAfter", after.history().size());
        put(scenario, "bubbleCountAfter", after.bubbles().size());
        if (modelError != null) throw modelError;
        ModelResult result = modelResult;
        if (result == null) return false;
        put(scenario, "modelReceipt", result);
        put(scenario, "distanceAtToolCall", result.scene().sameDimension() ? result.scene().distance() : null);
        require(result.toolResult().startsWith("Selfie queued"), "Tool did not queue this turn");
        require(PhoneOverlay.getCurrentPage() == chat && PhoneOverlay.isVisible(),
                "The original conversation is no longer visible");
        require(mc.player != null && near(mc.player, result.scene().player()), "Chat player moved during capture");
        List<ChatHistoryStorage.ChatMessageEntry> images = history.stream().filter(e -> e.image() != null).toList();
        List<Bubble> imageBubbles = bubbles.stream().filter(e -> e.image() != null).toList();
        boolean prompted = history.stream().anyMatch(e -> e.isPlayer() && scenario.prompt().equals(e.text()))
                && bubbles.stream().anyMatch(e -> e.player() && scenario.prompt().equals(e.text()));
        require(prompted, "The normal text send did not appear in the live chat and history");
        if (scenario.noticeKey() == null) {
            require(images.size() <= 1 && imageBubbles.size() <= 1, "Duplicate image receipt");
            if (images.isEmpty() || imageBubbles.isEmpty()) return false;
            var image = images.getFirst();
            String key = image.image();
            require(!image.isPlayer() && !image.isError() && !image.pending()
                            && !imageBubbles.getFirst().player() && !imageBubbles.getFirst().error()
                            && key.equals(imageBubbles.getFirst().image())
                            && before.history().stream().noneMatch(e -> key.equals(e.image()))
                            && before.bubbles().stream().noneMatch(e -> key.equals(e.image())),
                    "The live and persisted receipts must identify one new maid image");
            if (receiptTicks == 0) savePhoto(scenario, key);
        } else {
            require(images.isEmpty() && imageBubbles.isEmpty(), "A failed photo request delivered an image");
            String expected = PhoneText.tr(scenario.noticeKey());
            put(scenario, "expectedNotice", expected);
            if (bubbles.stream().noneMatch(e -> e.error() && !e.player() && expected.equals(e.text()))) return false;
            if (!scenario.id().equals(OTHER_DIMENSION)
                    && history.stream().noneMatch(e -> e.isError() && !e.isPlayer() && expected.equals(e.text()))) {
                return false;
            }
        }
        String screenshot = scenario.id() + "-chat";
        if (++receiptTicks < 6) return false;
        if (!shotRequested) {
            ChatCallUiAcceptanceDriver.requestShot(screenshot, scenario.id());
            shotRequested = true;
            settledTicks = 0;
            return false;
        }
        if (!ChatCallUiAcceptanceDriver.isShotDone()) return false;
        require(Files.isRegularFile(output.resolve(screenshot + ".png")), "Chat screenshot was not written");
        return ++settledTicks >= SETTLE_TICKS;
    }

    private void savePhoto(Scenario scenario, String key) throws Exception {
        Path source = PhotoLibrary.chatImageDir().resolve(key);
        var image = ImageIO.read(source.toFile());
        require(image != null && image.getWidth() == 400 && image.getHeight() == 600, "Expected a decodable 400x600 photo");
        String file = scenario.id() + "-photo.png";
        Files.copy(source, output.resolve(file));
        put(scenario, "photo", Map.of("imageKey", key, "file", file, "width", image.getWidth(),
                "height", image.getHeight(), "bytes", Files.size(source)));
        ChatCallUiAcceptanceDriver.addEvidence(scenario.id(), file);
    }

    private Snapshot snapshot() throws Exception {
        Object value = ChatCallUiAcceptanceDriver.fieldValue(chat, "messages");
        if (!(value instanceof List<?> messages)) throw new IllegalStateException("Chat bubble list is unavailable");
        List<Bubble> bubbles = new ArrayList<>();
        for (Object entry : messages) {
            bubbles.add(new Bubble(ChatCallUiAcceptanceDriver.fieldValue(entry, "text"),
                    ChatCallUiAcceptanceDriver.fieldValue(entry, "image"),
                    Boolean.TRUE.equals(ChatCallUiAcceptanceDriver.fieldValue(entry, "isPlayer")),
                    Boolean.TRUE.equals(ChatCallUiAcceptanceDriver.fieldValue(entry, "isError")),
                    ChatCallUiAcceptanceDriver.fieldValue(entry, "gameTime")));
        }
        return new Snapshot(List.copyOf(ChatHistoryStorage.getMessages(stableId)), bubbles);
    }

    private static <T> List<T> added(List<T> before, List<T> after) {
        require(after.size() >= before.size() && after.subList(0, before.size()).equals(before),
                "Earlier messages changed while waiting for the current photo");
        return List.copyOf(after.subList(before.size(), after.size()));
    }

    private void complete(Scenario scenario, boolean ok, String reason) {
        ChatCallUiAcceptanceDriver.mark(scenario.id(), ok, reason);
        index++;
        placement = null;
        before = null;
        submitted = null;
        modelResult = null;
        modelError = null;
        shotRequested = false;
        ticks = settledTicks = receiptTicks = 0;
    }

    void finish(Minecraft mc) {
        if (index < SCENARIOS.size()) {
            Scenario scenario = SCENARIOS.get(index);
            put(scenario, "interrupted", true);
            if (before != null && mc != null) {
                try {
                    Snapshot after = snapshot();
                    put(scenario, "historyAtExit", after.history());
                    put(scenario, "bubblesAtExit", after.bubbles());
                } catch (Exception exception) {
                    put(scenario, "exitSnapshotError", exception.toString());
                }
            }
            if (restoration == null) restoration = server.submit(this::restore);
        }
    }

    private Placement place(Scenario scenario) {
        ServerPlayer player = server.getPlayerList().getPlayers().getFirst();
        if (home == null) prepare(player);
        maid.setModelId(scenario.id().equals(SOLO) ? PORTRAIT_MODEL : originalModel);
        put(scenario, "serverModel", maid.getModelId());
        Map<String, String> occlusion = Map.of();
        if (scenario.id().equals(OTHER_DIMENSION)) {
            ServerLevel nether = Objects.requireNonNull(server.getLevel(Level.NETHER), "Nether unavailable");
            BlockPos landing = new BlockPos(0, 120, 0);
            for (BlockPos block : BlockPos.betweenClosed(landing.offset(-1, -1, -1), landing.offset(1, 2, 1))) {
                boolean inside = block.getX() == landing.getX() && block.getZ() == landing.getZ()
                        && block.getY() >= landing.getY() && block.getY() < landing.getY() + 2;
                nether.setBlockAndUpdate(block, (inside ? Blocks.AIR : Blocks.STONE).defaultBlockState());
            }
            BlockPos maidBlock = maid.blockPosition();
            forcedMaidChunk = home.setChunkForced(maidBlock.getX() >> 4, maidBlock.getZ() >> 4, true);
            movePlayer(player, nether, Vec3.atBottomCenterOf(landing), 0, 0);
        } else {
            BlockPos maidStand = stage.east();
            BlockPos playerStand = scenario.id().equals(FAR) ? stage.east(12) : stage.west();
            if (scenario.id().equals(OCCLUDED)) {
                for (BlockPos block : BlockPos.betweenClosed(stage.offset(-2, 0, -1), stage.offset(2, 2, 1))) {
                    boolean pocket = block.getY() < stage.getY() + 2 && block.getZ() == stage.getZ()
                            && Math.abs(block.getX() - stage.getX()) == 1;
                    if (!pocket) home.setBlockAndUpdate(block, Blocks.STONE.defaultBlockState());
                }
                occlusion = Map.of("solidShellMin", stage.offset(-2, 0, -1).toShortString(),
                        "solidShellMax", stage.offset(2, 2, 1).toShortString(),
                        "playerPocket", playerStand.toShortString(), "maidPocket", maidStand.toShortString());
            }
            var stand = Vec3.atBottomCenterOf(maidStand);
            maid.moveTo(stand.x, stand.y, stand.z, 0, 0);
            maid.setYHeadRot(0);
            maid.setYBodyRot(0);
            Vec3 playerPos = Vec3.atBottomCenterOf(playerStand);
            float[] angles = scenario.id().equals(SOLO)
                    ? lookAt(playerPos.add(0, player.getEyeHeight(), 0), maid.getEyePosition())
                    : new float[]{0, 0};
            movePlayer(player, home, playerPos, angles[0], angles[1]);
        }
        Scene scene = new Scene(Subject.read(player), Subject.read(maid));
        checkGeometry(scenario, scene);
        return new Placement(scene, occlusion);
    }

    private void prepare(ServerPlayer player) {
        require(chat != null && chat.matchesMaid(stableId), "The fixed UI checks did not leave the target chat open");
        maid = Objects.requireNonNull(MaidChatHandler.findMaidByStableId(server, stableId), "Test maid unavailable");
        require(maid.isOwnedBy(player) && maid.level() == player.level(), "Unexpected owner or initial dimension");
        originalMaidPosition = maid.position();
        originalPlayerPosition = player.position();
        originalPlayerYaw = player.getYRot();
        originalPlayerPitch = player.getXRot();
        originalNoAi = maid.isNoAi();
        originalSite = maid.getAiChatManager().llmSite;
        originalModel = maid.getModelId();
        ServerLevel level = player.serverLevel();
        BlockPos origin = player.blockPosition();
        int height = origin.getY();
        for (int dx = -6; dx <= 17; dx++) {
            for (int dz = -6; dz <= 6; dz++) {
                height = Math.max(height, level.getHeight(Heightmap.Types.MOTION_BLOCKING,
                        origin.getX() + dx, origin.getZ() + dz));
            }
        }
        stage = new BlockPos(origin.getX(), height + 4, origin.getZ());
        for (BlockPos block : BlockPos.betweenClosed(stage.offset(-6, -1, -6), stage.offset(17, -1, 6))) {
            level.setBlockAndUpdate(block, Blocks.STONE.defaultBlockState());
        }
        require(AvailableSites.LLM_SITES.putIfAbsent(SITE, new ToolSite()) == null, "Fixture model site already present");
        maid.getAiChatManager().llmSite = SITE;
        maid.setNoAi(true);
        home = level;
        server.setDifficulty(Difficulty.PEACEFUL, true);
    }

    private static void checkGeometry(Scenario scenario, Scene scene) {
        if (scenario.id().equals(OTHER_DIMENSION)) {
            require(!scene.sameDimension(), "Expected different dimensions");
        } else {
            require(scene.sameDimension(), "Expected the same dimension");
            if (scenario.id().equals(FAR)) {
                require(scene.distance() > GROUP_LIMIT, "Expected separation beyond the group limit");
            } else {
                require(scene.distance() > 1D && scene.distance() < GROUP_LIMIT, "Expected two nearby subjects");
            }
        }
    }

    private void restore() {
        if (originalSite == null || !SITE.equals(maid.getAiChatManager().llmSite)) return;
        maid.getAiChatManager().llmSite = originalSite;
        maid.setModelId(originalModel);
        AvailableSites.LLM_SITES.remove(SITE);
        maid.setNoAi(originalNoAi);
        if (forcedMaidChunk) {
            BlockPos block = maid.blockPosition();
            home.setChunkForced(block.getX() >> 4, block.getZ() >> 4, false);
        }
        maid.teleportTo(originalMaidPosition.x, originalMaidPosition.y, originalMaidPosition.z);
        if (!server.getPlayerList().getPlayers().isEmpty()) {
            movePlayer(server.getPlayerList().getPlayers().getFirst(), home, originalPlayerPosition,
                    originalPlayerYaw, originalPlayerPitch);
        }
    }

    private static void movePlayer(ServerPlayer player, ServerLevel level, Vec3 pos, float yaw, float pitch) {
        require(player.teleportTo(level, pos.x, pos.y, pos.z, Set.of(), yaw, pitch), "Player teleport failed");
    }

    private static void put(Scenario scenario, String key, Object value) {
        ChatCallUiAcceptanceDriver.put(scenario.id(), key, value);
    }

    private static void require(boolean condition, String reason) {
        if (!condition) throw new IllegalStateException(reason);
    }

    private final class ToolSite extends LLMOpenAISite {
        ToolSite() {
            super(SITE, ResourceLocation.fromNamespaceAndPath("touhou_little_maid", "textures/gui/ai_chat/huhutalk_custom.png"),
                    "http://127.0.0.1:1/never", true, "", Map.of(), List.of(new ModelEntry("selfie-fixture")));
        }

        @Override
        public LLMClient client() {
            return new LLMClient() {
                private boolean issued;

                @Override
                public void chat(LLMCallback callback) {
                    Scenario scenario = submitted;
                    try {
                        require(callback instanceof HuhuTalkChatCallback && callback.isOnServerThread(),
                                "Expected the server's ordinary phone chat callback");
                        require(scenario != null, "Unexpected chat request outside the active fixture turn");
                        String user = lastMessage(callback, "USER");
                        require(scenario.prompt().equals(user), "Unexpected chat request: " + user);
                        if (!issued) {
                            issued = true;
                            callback.onFunctionCall(toolCall(scenario), this);
                        } else if (callback instanceof HuhuTalkChatCallback phone) {
                            Scene scene = new Scene(Subject.read(phone.getSender()), Subject.read(maid));
                            checkGeometry(scenario, scene);
                            require(stableId.equals(phone.getStableId()) && maid.isOwnedBy(phone.getSender()),
                                    "Tool callback did not belong to the active chat player and maid");
                            modelResult = new ModelResult(scene, lastMessage(callback, "TOOL"));
                            // Acknowledge the request without predicting the actual photo outcome.
                            callback.onSuccess(new ResponseChat("收到啦。", "收到啦。"));
                        }
                    } catch (RuntimeException exception) {
                        if (scenario == submitted) modelError = exception;
                        throw exception;
                    }
                }
            };
        }
    }

    private Message toolCall(Scenario scenario) {
        JsonObject arguments = new JsonObject();
        arguments.addProperty("framing", scenario.framing().id());
        JsonObject function = new JsonObject();
        function.addProperty("name", TakeMaidSelfieTool.TOOL_ID);
        function.addProperty("arguments", gson.toJson(arguments));
        JsonObject call = new JsonObject();
        call.addProperty("id", scenario.id());
        call.addProperty("type", "function");
        call.add("function", function);
        JsonArray calls = new JsonArray();
        calls.add(call);
        JsonObject response = new JsonObject();
        response.addProperty("role", "assistant");
        response.add("tool_calls", calls);
        return gson.fromJson(response, Message.class);
    }

    private static String lastMessage(LLMCallback callback, String role) {
        List<LLMMessage> messages = callback.getMessages();
        for (LLMMessage message : messages.reversed()) {
            if (role.equals(message.role().name())) return message.message();
        }
        throw new IllegalStateException("Missing " + role + " message");
    }
}
