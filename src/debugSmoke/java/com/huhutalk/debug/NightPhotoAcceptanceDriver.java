package com.huhutalk.debug;

import com.github.tartaricacid.touhoulittlemaid.ai.service.llm.openai.LLMOpenAISite;
import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import com.github.tartaricacid.touhoulittlemaid.ai.manager.entity.MaidAIChatSerializable;
import com.google.gson.Gson;
import com.huhutalk.HuhuTalk;
import com.huhutalk.api.phone.camera.PhoneCameraPage;
import com.huhutalk.api.phone.camera.PhotoOrientation;
import com.huhutalk.client.CameraAppRegistration;
import com.huhutalk.client.ChatHistoryStorage;
import com.huhutalk.client.PhotoLibrary;
import com.huhutalk.client.render.ProPhoneHandRenderer;
import com.huhutalk.client.render.SelfieCameraTarget;
import com.huhutalk.client.render.VideoCallView;
import com.huhutalk.common.MaidStableIdHelper;
import com.huhutalk.init.HuhuTalkItems;
import com.huhutalk.integration.maid.MaidModPresence;
import com.huhutalk.phone.PhoneOverlay;
import com.huhutalk.phone.pages.ChatPage;
import net.minecraft.client.CameraType;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Difficulty;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.properties.SlabType;
import net.minecraft.world.level.block.SlabBlock;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraft.world.phys.Vec3;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.RenderFrameEvent;
import net.neoforged.neoforge.client.event.RenderHandEvent;
import net.neoforged.neoforge.client.event.RenderLevelStageEvent;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

@EventBusSubscriber(modid = HuhuTalk.MOD_ID, value = Dist.CLIENT)
public final class NightPhotoAcceptanceDriver {
    private static final String PROFILE = "free-night-photo";
    private static final String MODEL = "deepseek-v4-flash";
    private static final String MAID_MODEL = "geckolib:winefox";
    private static final String MAID_NAME = "小枫";
    private static final String PAIR = "player-selfie";
    private static final String MAIDS = "three-maids";
    private static final String WIDE = "landscape-preview";
    private static final String TALL = "portrait-preview";
    private static final List<String> IDS = List.of(PAIR, MAIDS, WIDE, TALL);
    private static final Map<String, Object> checks = new LinkedHashMap<>();
    private static final Set<String> oldImages = new HashSet<>();

    private enum Phase { CONNECT, SETTLE, CHAT, PAIR, MAIDS, LANDSCAPE, PORTRAIT, VERIFY }

    private record Scene(String stableId, int playerId, List<Integer> maidIds, List<Integer> bystanders,
                         List<Vec3> positions) {}
    private record RenderedPhoto(Set<Integer> actors, Map<Integer, List<Double>> offsets,
                                 Map<Integer, List<Float>> gaze) {}

    private static Phase phase = Phase.CONNECT;
    private static long phaseStarted;
    private static int readyTicks;
    private static int readyFrames;
    private static boolean renderedHand;
    private static boolean completed;
    private static CompletableFuture<Scene> preparing;
    private static CompletableFuture<List<Vec3>> finalPositions;
    private static Scene scene;
    private static ChatPage chat;
    private static PhoneCameraPage camera;
    private static RenderedPhoto renderedPhoto;
    private static BufferedImage landscape;

    private NightPhotoAcceptanceDriver() {}

    private static boolean enabled() {
        return PROFILE.equals(System.getProperty("huhutalk.acceptanceProfile"))
                && !System.getProperty("huhutalk.acceptanceOutput", "").isBlank();
    }

    private static Path output() {
        return Path.of(System.getProperty("huhutalk.acceptanceOutput"));
    }

    @SubscribeEvent
    public static void onTick(ClientTickEvent.Post event) {
        if (!enabled()) return;
        Minecraft mc = Minecraft.getInstance();
        if (completed) {
            mc.stop();
            return;
        }
        try {
            if (phaseStarted == 0) phaseStarted = System.nanoTime();
            require(System.nanoTime() - phaseStarted < Duration.ofSeconds(phase == Phase.CONNECT ? 120 : 80).toNanos(),
                    "Timeout at " + phase);
            if (phase == Phase.CONNECT) {
                connect(mc);
                return;
            }
            require(mc.level != null && mc.player != null && mc.getSingleplayerServer() != null, "Lost the isolated game");
            switch (phase) {
                case SETTLE -> {
                    if (!preparing.isDone()) return;
                    scene = preparing.join();
                    if (!worldReady(mc)) {
                        readyTicks = 0;
                        return;
                    }
                    if (++readyTicks < 25) return;
                    PhoneOverlay.openChatApp();
                    chat = new ChatPage(scene.stableId(), MAID_NAME);
                    PhoneOverlay.pushPage(chat);
                    enter(Phase.CHAT);
                }
                case CHAT -> {
                    if (PhoneOverlay.getCurrentPage() != chat || PhoneOverlay.hasActiveAnimation()) return;
                    request(Phase.PAIR, "我们站得很近，请你用真实自拍工具和我拍一张贴贴合影，照片里要同时有我和你。");
                }
                case PAIR -> {
                    if (receivePhoto(PAIR, Set.of(scene.playerId(), scene.maidIds().getFirst()))) {
                        request(Phase.MAIDS, "我们旁边还有两位同行女仆，请用同一个自拍工具拍你们三位女仆的合照，"
                                + "只拍女仆，不要带上我。");
                    }
                }
                case MAIDS -> {
                    if (receivePhoto(MAIDS, Set.copyOf(scene.maidIds()))) {
                        camera = new PhoneCameraPage();
                        PhoneOverlay.launchDesktopApp(camera, CameraAppRegistration.CAMERA_SLOT);
                        enter(Phase.LANDSCAPE);
                    }
                }
                case VERIFY -> {
                    if (finalPositions == null) {
                        var server = mc.getSingleplayerServer();
                        finalPositions = server.submit(() -> positions(server));
                    }
                    if (!finalPositions.isDone()) return;
                    require(scene.positions().equals(finalPositions.join()), "An actor's server position changed during capture");
                    finish(null);
                }
                default -> { }
            }
        } catch (IOException | RuntimeException failure) {
            finish(failure);
        }
    }

    private static void connect(Minecraft mc) {
        require(MaidModPresence.isLoaded(), "TLM is missing from the isolated Minecraft client");
        var server = mc.getSingleplayerServer();
        if (server == null || mc.player == null || mc.level == null || mc.screen != null) return;
        Path expected = Path.of(System.getProperty("huhutalk.voiceBubbleSmokeWorld")).toAbsolutePath().normalize();
        require(server.getWorldPath(LevelResource.ROOT).toAbsolutePath().normalize()
                .equals(expected), "Unexpected save opened by Quick Play");
        mc.options.setCameraType(CameraType.FIRST_PERSON);
        mc.options.hideGui = false;
        preparing = server.submit(() -> prepare(server));
        enter(Phase.SETTLE);
    }

    private static Scene prepare(MinecraftServer server) {
        ServerPlayer owner = server.getPlayerList().getPlayers().getFirst();
        var level = owner.serverLevel();
        server.setDifficulty(Difficulty.PEACEFUL, true);
        owner.setGameMode(GameType.SURVIVAL);
        level.setDayTime(6000);
        level.setWeatherParameters(6000, 0, false, false);
        BlockPos origin = owner.blockPosition();
        int height = origin.getY();
        for (BlockPos block : BlockPos.betweenClosed(origin.offset(-5, 0, -5), origin.offset(5, 0, 5))) {
            height = Math.max(height, level.getHeight(Heightmap.Types.MOTION_BLOCKING, block.getX(), block.getZ()));
        }
        // Keep the seeded maids outside the stage while exercising two nearby distractors.
        BlockPos stage = new BlockPos(origin.getX(), height + 12, origin.getZ());
        for (BlockPos block : BlockPos.betweenClosed(stage.offset(-5, -1, -5), stage.offset(5, -1, 5))) {
            level.setBlockAndUpdate(block, Blocks.GRASS_BLOCK.defaultBlockState());
        }
        for (int dx : new int[]{-4, 4}) {
            for (int dz : new int[]{-4, 4}) {
                level.setBlockAndUpdate(stage.offset(dx, 0, dz), Blocks.POPPY.defaultBlockState());
            }
        }

        Vec3 anchor = Vec3.atBottomCenterOf(stage);
        Vec3 player = anchor.add(-0.68, 0, 0);
        owner.teleportTo(level, player.x, player.y, player.z, Set.of(), -25.0F, 7.0F);
        owner.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(HuhuTalkItems.PHONE_SMART.get()));

        BlockPos step = stage.offset(1, 0, -2);
        level.setBlockAndUpdate(step, Blocks.OAK_SLAB.defaultBlockState().setValue(SlabBlock.TYPE, SlabType.BOTTOM));
        EntityMaid first = spawn(owner, anchor.add(0.12, 0, 0), MAID_NAME, MAID_MODEL);
        EntityMaid second = spawn(owner, Vec3.atBottomCenterOf(step).add(0, 0.5, 0), "小铃", MAID_MODEL);
        EntityMaid third = spawn(owner, anchor.add(-0.90, 0, -2.00), "小桃", MAID_MODEL);
        EntityMaid resting = spawn(owner, anchor.add(-0.9, 0, 1.10), "Resting maid", MAID_MODEL);
        resting.setOrderedToSit(true);
        resting.setInSittingPose(true);
        EntityMaid visitor = spawn(owner, anchor.add(1.15, 0, 0.90), "Visiting maid", MAID_MODEL);
        visitor.setOwnerUUID(UUID.randomUUID());
        var ai = first.getAiChatManager();
        ai.llmSite = "deepseek";
        ai.llmModel = MODEL;
        ai.chatLanguage = "zh_cn";
        ai.ttsSite = MaidAIChatSerializable.NO_TTS_SITE;
        require(ai.getLLMSite() instanceof LLMOpenAISite site && site.enabled()
                && "https".equals(URI.create(site.url()).getScheme())
                && "api.deepseek.com".equals(URI.create(site.url()).getRawAuthority()) && MODEL.equals(ai.getLLMModel()),
                "The isolated client has no official DeepSeek Flash site");
        String stableId = MaidStableIdHelper.getOrCreateStableId(first);
        return new Scene(stableId, owner.getId(), List.of(first.getId(), second.getId(), third.getId()),
                List.of(resting.getId(), visitor.getId()),
                List.of(owner.position(), first.position(), second.position(), third.position()));
    }

    private static EntityMaid spawn(ServerPlayer owner, Vec3 position, String name, String model) {
        var level = owner.serverLevel();
        EntityMaid maid = new EntityMaid(level);
        maid.setTame(true, true);
        maid.setOwnerUUID(owner.getUUID());
        maid.setHomeModeEnable(false);
        maid.setInSittingPose(false);
        maid.setNoAi(true);
        maid.setPersistenceRequired();
        maid.setModelId(model);
        maid.setCustomName(Component.literal(name));
        maid.moveTo(position.x, position.y, position.z, 0, 0);
        maid.setYHeadRot(0);
        maid.setYBodyRot(0);
        maid.getMaidBauble().setStackInSlot(0, new ItemStack(HuhuTalkItems.PHONE_WATCH.get()));
        require(level.addFreshEntity(maid), "Could not spawn fixture maid " + name);
        return maid;
    }

    private static boolean worldReady(Minecraft mc) {
        if (mc.screen != null || !PhoneOverlay.hasModelScreen() || mc.getCameraEntity() != mc.player
                || mc.player.getId() != scene.playerId() || mc.player.position().distanceToSqr(scene.positions().getFirst()) > 0.01) {
            return false;
        }
        for (int id : scene.maidIds()) {
            if (!(mc.level.getEntity(id) instanceof EntityMaid maid) || !MAID_MODEL.equals(maid.getModelId())
                    || !mc.levelRenderer.isSectionCompiled(maid.blockPosition())) {
                return false;
            }
        }
        return mc.level.getEntity(scene.bystanders().getFirst()) instanceof EntityMaid resting
                && resting.isOwnedBy(mc.player) && resting.isMaidInSittingPose()
                && mc.level.getEntity(scene.bystanders().getLast()) instanceof EntityMaid visitor
                && !visitor.isOwnedBy(mc.player);
    }

    private static List<Vec3> positions(MinecraftServer server) {
        ServerPlayer owner = server.getPlayerList().getPlayers().getFirst();
        var level = owner.serverLevel();
        return java.util.stream.Stream.concat(java.util.stream.Stream.of(owner),
                scene.maidIds().stream().map(level::getEntity)).map(Entity::position).toList();
    }

    private static void request(Phase next, String message) {
        oldImages.clear();
        ChatHistoryStorage.getMessages(scene.stableId()).forEach(entry -> {
            if (entry.image() != null) oldImages.add(entry.image());
        });
        renderedPhoto = null;
        enter(next);
        chat.onInputFinished(message, true);
    }

    @SubscribeEvent
    public static void onEntities(RenderLevelStageEvent event) {
        if (!enabled() || (phase != Phase.PAIR && phase != Phase.MAIDS)
                || event.getStage() != RenderLevelStageEvent.Stage.AFTER_ENTITIES) return;
        var photo = VideoCallView.groupSnapshotPose();
        if (photo == null) return;
        Map<Integer, List<Double>> offsets = new LinkedHashMap<>();
        Map<Integer, List<Float>> gaze = new LinkedHashMap<>();
        photo.actors().forEach((actor, pose) -> {
            Vec3 shift = pose.offset();
            offsets.put(actor.getId(), List.of(shift.x, shift.y, shift.z));
            gaze.put(actor.getId(), List.of(pose.yaw(), pose.pitch()));
        });
        renderedPhoto = new RenderedPhoto(photo.rendered().stream().map(Entity::getId)
                .collect(java.util.stream.Collectors.toUnmodifiableSet()), offsets, gaze);
    }

    private static boolean receivePhoto(String id, Set<Integer> expectedActors) throws IOException {
        for (var entry : ChatHistoryStorage.getMessages(scene.stableId())) {
            if (entry.isPlayer() || entry.isError() || entry.image() == null || oldImages.contains(entry.image())) {
                continue;
            }
            require(renderedPhoto != null && expectedActors.equals(renderedPhoto.actors())
                            && expectedActors.equals(renderedPhoto.offsets().keySet()),
                    "Unexpected rendered group for " + id + ": " + renderedPhoto);
            Path source = PhotoLibrary.chatImageDir().resolve(entry.image());
            BufferedImage image = ImageIO.read(source.toFile());
            require(image != null && image.getWidth() == 400 && image.getHeight() == 600 && hasScene(image),
                    "Photo library did not receive a real portrait frame");
            Files.createDirectories(output());
            Files.copy(source, output().resolve(id + ".png"));
            evidence(id, Map.of("width", image.getWidth(), "height", image.getHeight(), "actors", renderedPhoto.actors(),
                    "expectedActors", expectedActors, "nearbyBystanders", scene.bystanders(),
                    "renderOffsets", renderedPhoto.offsets(), "yawPitch", renderedPhoto.gaze(),
                    "source", "phone chat photo"));
            return true;
        }
        return false;
    }

    @SubscribeEvent(priority = EventPriority.LOWEST, receiveCanceled = true)
    public static void onHand(RenderHandEvent event) {
        if (enabled() && (phase == Phase.LANDSCAPE || phase == Phase.PORTRAIT)
                && !SelfieCameraTarget.isRendering() && event.isCanceled()
                && event.getItemStack().is(HuhuTalkItems.PHONE_SMART.get()) && ProPhoneHandRenderer.isActive()) {
            renderedHand = true;
        }
    }

    @SubscribeEvent
    public static void onFrame(RenderFrameEvent.Post event) {
        if (!enabled() || completed || (phase != Phase.LANDSCAPE && phase != Phase.PORTRAIT)) return;
        Minecraft mc = Minecraft.getInstance();
        boolean handThisFrame = renderedHand;
        renderedHand = false;
        if (mc.screen != null || PhoneOverlay.getCurrentPage() != camera || !PhoneOverlay.hasModelScreen()
                || !mc.options.getCameraType().isFirstPerson() || PhoneOverlay.hasActiveAnimation()) return;
        try {
            boolean wide = phase == Phase.LANDSCAPE;
            if (wide && camera.cameraOrientation() == PhotoOrientation.PORTRAIT) {
                PhoneOverlay.toggleCameraOrientation();
                return;
            }
            if (!handThisFrame || (wide && !SelfieCameraTarget.isReady())) {
                readyFrames = 0;
                return;
            }
            require(camera.cameraOrientation() == (wide ? PhotoOrientation.LANDSCAPE : PhotoOrientation.PORTRAIT)
                    && PhoneOverlay.isLandscapeCameraPreview() == wide && !PhoneOverlay.isSelfieMode(),
                    "Unexpected held camera orientation");
            if (++readyFrames < 12) return;

            String id = wide ? WIDE : TALL;
            Path file = output().resolve(id + ".png");
            try (var image = Screenshot.takeScreenshot(mc.getMainRenderTarget())) {
                image.writeToFile(file);
            }
            BufferedImage hud = ImageIO.read(file.toFile());
            require(hud != null && hasScene(hud), "Empty held preview frame");
            if (wide) {
                landscape = hud;
            } else {
                require(landscape.getWidth() == hud.getWidth() && landscape.getHeight() == hud.getHeight()
                                && middleDiffers(landscape, hud),
                        "Held camera screenshots did not change after the orientation toggle");
            }
            evidence(id, Map.of("width", hud.getWidth(), "height", hud.getHeight(),
                    "guiScale", mc.getWindow().getGuiScale(), "fov", mc.options.fov().get(),
                    "pitch", mc.player.getXRot(), "orientation", camera.cameraOrientation().name(),
                    "camera", "rear", "source", "Minecraft HUD"));
            if (wide) {
                PhoneOverlay.toggleCameraOrientation();
                enter(Phase.PORTRAIT);
            } else {
                enter(Phase.VERIFY);
            }
        } catch (IOException | RuntimeException failure) {
            finish(failure);
        }
    }

    private static boolean hasScene(BufferedImage image) {
        Set<Integer> colors = new HashSet<>();
        for (int y = 1; y < 20; y++) {
            for (int x = 1; x < 20; x++) {
                colors.add(image.getRGB(x * image.getWidth() / 20, y * image.getHeight() / 20) & 0x00FFFFFF);
            }
        }
        return colors.size() > 20;
    }

    private static boolean middleDiffers(BufferedImage first, BufferedImage second) {
        int width = first.getWidth() / 2;
        int height = first.getHeight() / 2;
        int x = first.getWidth() / 4;
        int y = first.getHeight() / 4;
        return !Arrays.equals(first.getRGB(x, y, width, height, null, 0, width),
                second.getRGB(x, y, width, height, null, 0, width));
    }

    private static void evidence(String id, Map<String, Object> details) {
        checks.put(id, Map.of("status", "passed", "evidence", List.of(id + ".png"), "details", details));
        HuhuTalk.LOGGER.info("Free night photo evidence: {}", output().resolve(id + ".png"));
    }

    private static void enter(Phase next) {
        phase = next;
        phaseStarted = System.nanoTime();
        readyFrames = 0;
    }

    private static void finish(Exception failure) {
        completed = true;
        if (failure != null) {
            HuhuTalk.LOGGER.error("Free night photo fixture stopped at {}", phase, failure);
            if (phase == Phase.VERIFY) {
                checks.put(TALL, Map.of("status", "failed", "evidence", List.of(TALL + ".png"),
                        "details", "Server positions did not verify: " + failure));
            }
        }
        for (String id : IDS) {
            checks.putIfAbsent(id, Map.of("status", "failed", "evidence", List.of()));
        }
        try {
            Files.createDirectories(output());
            Files.writeString(output().resolve("acceptance.json"), new Gson().toJson(Map.of(
                    "schema", 1, "profile", PROFILE, "model", MODEL, "completed", true,
                    "checks", checks, "positionsUnchanged", failure == null,
                    "failure", failure == null ? "" : failure.toString())));
        } catch (IOException error) {
            HuhuTalk.LOGGER.error("Could not write free night photo acceptance receipt", error);
        }
    }

    private static void require(boolean value, String reason) {
        if (!value) throw new IllegalStateException(reason);
    }
}
