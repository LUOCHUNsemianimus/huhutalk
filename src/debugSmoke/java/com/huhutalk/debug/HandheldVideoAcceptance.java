package com.huhutalk.debug;

import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import com.huhutalk.client.render.ProPhoneHandRenderer;
import com.huhutalk.client.render.SelfieCameraTarget;
import com.huhutalk.client.render.VideoCallView;
import com.huhutalk.client.voice.VoiceCallClient;
import com.huhutalk.event.ClientModEvents;
import com.huhutalk.init.HuhuTalkItems;
import com.huhutalk.network.S2CMaidVideoCameraFacingPacket;
import com.huhutalk.phone.PhoneOverlay;
import com.huhutalk.phone.pages.VideoCallPage;
import com.mojang.blaze3d.pipeline.TextureTarget;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Camera;
import net.minecraft.client.Screenshot;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.Mth;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.HumanoidArm;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.client.event.RenderArmEvent;
import net.neoforged.neoforge.client.event.RenderHandEvent;
import net.neoforged.neoforge.client.event.RenderLevelStageEvent;
import net.neoforged.neoforge.client.event.RenderPlayerEvent;
import net.neoforged.neoforge.client.event.ViewportEvent;
import net.neoforged.neoforge.network.PacketDistributor;
import org.lwjgl.glfw.GLFW;
import org.joml.Quaternionf;
import org.joml.Vector3f;

import java.lang.reflect.Field;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Opt-in checks using the real video feeds of the local animation fixture. */
final class HandheldVideoAcceptance {
    static final String CHECK = "handheld-video-cameras";
    private static final List<FrontScene> FRONT_SCENES = List.of(
            new FrontScene("frontDefault", HumanoidArm.RIGHT, InteractionHand.MAIN_HAND, false, false),
            new FrontScene("frontOffhand", HumanoidArm.RIGHT, InteractionHand.OFF_HAND, false, false),
            new FrontScene("frontOffhandWithItem", HumanoidArm.RIGHT, InteractionHand.OFF_HAND, true, false),
            new FrontScene("frontLeftMain", HumanoidArm.LEFT, InteractionHand.MAIN_HAND, false, false),
            new FrontScene("frontLeftOffhand", HumanoidArm.LEFT, InteractionHand.OFF_HAND, false, false),
            new FrontScene("frontAdjusted", HumanoidArm.RIGHT, InteractionHand.MAIN_HAND, false, true));
    private static final int REAR_OPEN = FRONT_SCENES.size();
    private static final int REAR_NEAR_WALL = REAR_OPEN + 1;
    private static final com.google.gson.Gson JSON = new com.google.gson.GsonBuilder().setPrettyPrinting().create();
    private final Map<String, Object> report = new LinkedHashMap<>();
    private final List<Map<String, Object>> progress = new ArrayList<>();
    private final List<String> evidence = new ArrayList<>();
    private final Map<InteractionHand, HandFrame> hands = new EnumMap<>(InteractionHand.class);
    private final Map<HumanoidArm, Integer> arms = new EnumMap<>(HumanoidArm.class);
    private int step;
    private int frames;
    private int playerPasses;
    private int maidPasses;
    private int maxMaidPasses;
    private ArmGeometry frontArm;
    private Double fov;
    private Map<String, Object> frontCamera;
    private Map<String, Object> maidCamera;
    private Map<String, Object> lastFrontCamera;
    private Map<String, Object> lastMaidCamera;
    private double previousYaw;
    private double previousPitch;
    private int stableFrames;
    private int frontFrames;
    private float frontBodyYaw;
    private float frontHeadYaw;
    private boolean inputPassed;
    private boolean completed;
    private Vec3 originalMaid;
    private final Map<BlockPos, BlockState> savedBlocks = new LinkedHashMap<>();
    private ItemStack originalMainItem;
    private ItemStack originalOffItem;
    private HumanoidArm originalMainArm;
    private Vec3 observerPosition;
    private float observerYaw;
    private float observerPitch;
    private volatile Vec3 playerPosition;
    private volatile Vec3 rearPosition;
    private volatile BlockPos wallPosition;
    private volatile Map<String, Object> serverState = Map.of("branch", "waiting-for-server");

    private record FrontScene(String name, HumanoidArm mainArm, InteractionHand phoneHand,
                              boolean mainItem, boolean dualPhone) {
        ItemStack mainStack() {
            if (phoneHand == InteractionHand.MAIN_HAND) return new ItemStack(HuhuTalkItems.PHONE_SMART.get());
            return mainItem ? new ItemStack(Items.DIAMOND_SWORD) : ItemStack.EMPTY;
        }

        ItemStack offStack() {
            return phoneHand == InteractionHand.OFF_HAND || dualPhone
                    ? new ItemStack(HuhuTalkItems.PHONE_SMART.get()) : ItemStack.EMPTY;
        }

        HumanoidArm phoneArm() {
            return phoneHand == InteractionHand.MAIN_HAND ? mainArm : mainArm.getOpposite();
        }
    }

    private record HandFrame(String item, boolean canceled, float equip) {}

    private record ArmGeometry(HumanoidArm arm, boolean visible, double liftFromHead,
                               double wristOutward, double oldWristOutward) {}

    void prepare(Minecraft mc, MinecraftServer server, EntityMaid maid) {
        UUID playerId = mc.player.getUUID();
        observerPosition = mc.player.position();
        observerYaw = mc.player.getYRot();
        observerPitch = mc.player.getXRot();
        report.put("progress", progress);
        report.put("window", List.of(mc.getWindow().getWidth(), mc.getWindow().getHeight()));
        report.put("guiScale", mc.options.guiScale().get());
        report.put("gameFov", mc.options.fov().get());
        report.put("comparisonTask", "dialogue-handheld-camera-25");
        report.put("comparisonImages", List.of("handheld-frontDefault.png", "handheld-frontDefault-page.png"));
        server.execute(() -> {
            var player = server.getPlayerList().getPlayer(playerId);
            if (player == null) {
                serverState = Map.of("branch", "server-player-missing");
                return;
            }
            originalMainItem = player.getMainHandItem().copy();
            originalOffItem = player.getOffhandItem().copy();
            originalMainArm = player.getMainArm();
            boolean modeChanged = player.setGameMode(GameType.CREATIVE);
            equip(player, FRONT_SCENES.getFirst());
            // The spectator observation point can be inside the fixture ledge.
            Vec3 position = new Vec3(observerPosition.x, maid.getY() + 2.0, observerPosition.z);
            player.getAbilities().flying = true;
            player.onUpdateAbilities();
            player.setDeltaMovement(Vec3.ZERO);
            player.teleportTo(player.serverLevel(), position.x, position.y, position.z, observerYaw, 0.0F);
            playerPosition = position;
            serverState = Map.of("branch", "creative-and-phone-sent", "modeChanged", modeChanged,
                    "creative", player.isCreative(), "mainHand", itemId(player.getMainHandItem()),
                    "position", vector(position), "menuId", player.containerMenu.containerId);
        });
    }

    void fov(ViewportEvent.ComputeFov event) {
        if (SelfieCameraTarget.isRendering()) fov = event.getFOV();
    }

    private static void equip(ServerPlayer player, FrontScene scene) {
        player.setMainArm(scene.mainArm());
        player.setItemSlot(EquipmentSlot.MAINHAND, scene.mainStack());
        player.setItemSlot(EquipmentSlot.OFFHAND, scene.offStack());
        player.containerMenu.broadcastChanges();
    }

    void handRendered(RenderHandEvent event) {
        if (!SelfieCameraTarget.isRendering()) {
            hands.put(event.getHand(), new HandFrame(itemId(event.getItemStack()),
                    event.isCanceled(), event.getEquipProgress()));
        }
    }

    void armRendered(RenderArmEvent event) {
        if (!SelfieCameraTarget.isRendering() && event.getPlayer() == Minecraft.getInstance().player
                && !event.isCanceled()) {
            arms.merge(event.getArm(), 1, Integer::sum);
        }
    }

    void playerRendered(RenderPlayerEvent.Post event) {
        var player = Minecraft.getInstance().player;
        if (!SelfieCameraTarget.isPlayerVideoFrontPass() || player == null || event.getEntity() != player
                || player.isSpectator()) return;
        HumanoidArm side = SelfieCameraTarget.selfieArm(player);
        if (side == null) return;
        var model = event.getRenderer().getModel();
        var arm = side == HumanoidArm.RIGHT ? model.rightArm : model.leftArm;
        float sign = side == HumanoidArm.RIGHT ? -1.0F : 1.0F;
        // Use the posed ModelPart's ZYX rotation and its 10-pixel shoulder-to-wrist vector.
        // Compare with card 25's yaw on the same rendered model and head angles.
        float oldYaw = model.head.yRot + sign * 0.15F;
        double wrist = new Vector3f(0.0F, 10.0F / 16.0F, 0.0F)
                .rotate(new Quaternionf().rotationZYX(arm.zRot, arm.yRot, arm.xRot)).x;
        double oldWrist = new Vector3f(0.0F, 10.0F / 16.0F, 0.0F)
                .rotate(new Quaternionf().rotationZYX(0.0F, oldYaw, arm.xRot)).x;
        frontArm = new ArmGeometry(side, arm.visible, arm.xRot - model.head.xRot,
                wrist * sign, oldWrist * sign);
    }

    void rendered(RenderLevelStageEvent event) {
        if (event.getStage() != RenderLevelStageEvent.Stage.AFTER_LEVEL) return;
        var camera = event.getCamera();
        if (SelfieCameraTarget.isPlayerVideoFrontPass()) {
            playerPasses++;
            var player = Minecraft.getInstance().player;
            if (player == null) return;
            var arm = SelfieCameraTarget.selfieArm(player);
            Vec3 eyes = player.getEyePosition(camera.getPartialTickTime());
            frontCamera = cameraFrame(camera);
            frontCamera.put("eyes", vector(eyes));
            frontCamera.put("eyeDistance", camera.getPosition().distanceTo(eyes));
            frontCamera.put("bodyYaw", Mth.rotLerp(camera.getPartialTickTime(), player.yBodyRotO, player.yBodyRot));
            frontCamera.put("headYaw", Mth.rotLerp(camera.getPartialTickTime(), player.yHeadRotO, player.yHeadRot));
            frontCamera.put("arm", arm == null ? "none" : arm.name());
            frontCamera.put("playerModelRendered", frontArm != null);
            frontCamera.put("armGeometry", frontArm);
            frontCamera.put("spectator", player.isSpectator());
            lastFrontCamera = frontCamera;
        } else if (SelfieCameraTarget.selfiePassSubject() instanceof EntityMaid maid) {
            maidPasses++;
            maidCamera = cameraFrame(camera);
            lastMaidCamera = maidCamera;
            boolean rear = VideoCallView.isMaidRearCamera(maid);
            maidCamera.put("rear", rear);
            maidCamera.put("entityPosition", vector(maid.position()));
            if (!rear) return;
            Vec3 eye = camera.getPosition();
            float partial = camera.getPartialTickTime();
            float yaw = maid.getViewYRot(partial);
            float pitch = maid.getViewXRot(partial);
            double straight = clearance(maid, eye, yaw, pitch);
            double actual = clearance(maid, eye, camera.getYRot(), camera.getXRot());
            double eyeError = eye.distanceTo(maid.getEyePosition(partial));
            double angle = Math.hypot(Mth.wrapDegrees(camera.getYRot() - yaw), camera.getXRot() - pitch);
            maidCamera.put("eyeError", eyeError);
            maidCamera.put("entityViewYaw", yaw);
            maidCamera.put("entityViewPitch", pitch);
            maidCamera.put("straightClearance", straight);
            maidCamera.put("actualClearance", actual);
            maidCamera.put("angleFromStraight", angle);
            Vec3 expected = rearPosition;
            boolean positioned = expected != null && maid.position().distanceTo(expected) < 0.04;
            BlockPos expectedWall = wallPosition;
            boolean wallVisible = expectedWall != null && maid.level().getBlockState(expectedWall).is(Blocks.STONE_BRICKS)
                    && maid.level().getBlockState(expectedWall.above()).is(Blocks.STONE_BRICKS);
            boolean openWallSpace = expectedWall != null && maid.level().isEmptyBlock(expectedWall)
                    && maid.level().isEmptyBlock(expectedWall.above());
            boolean facingScene = Math.abs(Mth.wrapDegrees(yaw - 180.0F)) < 1.0F && Math.abs(pitch) < 1.0F;
            boolean open = step == REAR_OPEN && positioned && facingScene && openWallSpace && straight > 0.52 && angle < 0.5
                    && eyeError < 0.08 && !camera.isDetached();
            boolean avoided = step == REAR_NEAR_WALL && positioned && facingScene && wallVisible && straight < 0.35
                    && actual > straight + 0.10 && eyeError < 0.08 && angle > 5 && !camera.isDetached();
            if (avoided) {
                double movement = Math.hypot(Mth.wrapDegrees(camera.getYRot() - previousYaw),
                        camera.getXRot() - previousPitch);
                stableFrames = movement < 0.5 ? stableFrames + 1 : 0;
                previousYaw = camera.getYRot();
                previousPitch = camera.getXRot();
            } else if (step == REAR_NEAR_WALL) {
                stableFrames = 0;
            }
            maidCamera.put("scenePositionConfirmed", positioned);
            maidCamera.put("sceneFacingConfirmed", facingScene);
            maidCamera.put("openWallSpace", openWallSpace);
            maidCamera.put("wallVisible", wallVisible);
            maidCamera.put("stableFrames", stableFrames);
            maidCamera.put("accepted", open || (avoided && stableFrames >= 4));
        }
    }

    private Map<String, Object> cameraFrame(Camera camera) {
        Map<String, Object> sample = new LinkedHashMap<>();
        sample.put("camera", vector(camera.getPosition()));
        sample.put("fov", fov);
        sample.put("yaw", camera.getYRot());
        sample.put("pitch", camera.getXRot());
        sample.put("detached", camera.isDetached());
        return sample;
    }

    private static double clearance(EntityMaid maid, Vec3 eye, float yaw, float pitch) {
        Vec3 end = eye.add(Vec3.directionFromRotation(pitch, yaw).scale(0.85));
        return maid.level().clip(new ClipContext(eye, end, ClipContext.Block.VISUAL,
                ClipContext.Fluid.NONE, maid)).getLocation().distanceTo(eye);
    }

    boolean afterFrame(Minecraft mc, MinecraftServer server, EntityMaid maid, Path output) throws Exception {
        frames++;
        maxMaidPasses = Math.max(maxMaidPasses, maidPasses);
        if (frames == 1 || frames % 30 == 0 || maidPasses > 1) recordProgress(mc, output, "waiting");
        if (maidPasses > 1) throw new IllegalStateException("Extra maid world pass: " + maidPasses);
        try {
            return captureFrame(mc, server, maid, output);
        } finally {
            frontCamera = null;
            maidCamera = null;
            fov = null;
            frontArm = null;
            hands.clear();
            arms.clear();
            playerPasses = 0;
            maidPasses = 0;
        }
    }

    private boolean captureFrame(Minecraft mc, MinecraftServer server, EntityMaid maid, Path output) throws Exception {
        boolean front = step < REAR_OPEN;
        Map<String, Object> camera = front ? frontCamera : maidCamera;
        Vec3 expected = playerPosition;
        if (expected == null || mc.player == null || !mc.player.isCreative()
                || mc.player.position().distanceTo(expected) >= 0.10 || !PhoneOverlay.isHoldingPhone()
                || !PhoneOverlay.isFloatingScreen() || !PhoneOverlay.isOperatingPhone()
                || !(PhoneOverlay.getCurrentPage() instanceof VideoCallPage page) || !page.hasActiveVideo()) {
            frontFrames = 0;
            return false;
        }
        if (camera == null) return false;
        if (front) {
            FrontScene scene = FRONT_SCENES.get(step);
            boolean adjusted = step == REAR_OPEN - 1;
            float bodyYaw = (float) camera.get("bodyYaw");
            float headYaw = (float) camera.get("headYaw");
            boolean visibleFront = !page.playerRearCamera() && Boolean.TRUE.equals(camera.get("playerModelRendered"))
                    && Boolean.TRUE.equals(camera.get("detached"))
                    && camera.get("armGeometry") instanceof ArmGeometry geometry
                    && geometry.arm() == scene.phoneArm() && geometry.visible()
                    && Math.abs(geometry.liftFromHead() + 1.3) < 0.001
                    && geometry.wristOutward() > geometry.oldWristOutward() + 0.02
                    && camera.get("eyeDistance") instanceof Double distance && distance > 0.3 && distance < 1.1
                    && Double.valueOf(adjusted ? 84.5 : 82.0).equals(camera.get("fov"))
                    && Math.abs(mc.player.getXRot()) < 0.1
                    && (step == 0 || (Math.abs(Mth.wrapDegrees(bodyYaw - frontBodyYaw)) < 1.0F
                        && Math.abs(Mth.wrapDegrees(headYaw - frontHeadYaw)) < 1.0F))
                    && matchesFirstPerson(mc, scene);
            frontFrames = visibleFront ? frontFrames + 1 : 0;
            if (frontFrames < 2) return false;
            camera.put("consecutiveRenderedFrontFrames", frontFrames);
            camera.put("firstPersonHands", new EnumMap<>(hands));
            camera.put("firstPersonArms", new EnumMap<>(arms));
            if (step == 0) {
                frontBodyYaw = bodyYaw;
                frontHeadYaw = headYaw;
            }
        } else if (!(camera.get("fov") instanceof Double) || !Boolean.TRUE.equals(camera.get("accepted"))) {
            return false;
        }
        String sample = sampleName();
        String feedName = front ? "PLAYER" : "MAID";
        Object feed = get(VideoCallView.class, null, feedName);
        if (!feedReady(feed, !front) || !(get(feed.getClass(), feed, "target") instanceof TextureTarget target)) {
            return false;
        }
        saveImage(output, "handheld-" + sample + ".png", target);
        report.put(sample, camera);
        if (front) saveImage(output, "handheld-" + sample + "-page.png", mc.getMainRenderTarget());
        if (step < REAR_OPEN - 1) {
            if (step == REAR_OPEN - 2) {
                inputPassed = checkInput();
                report.put("inputPassed", inputPassed);
            }
            UUID playerId = mc.player.getUUID();
            FrontScene next = FRONT_SCENES.get(step + 1);
            server.execute(() -> {
                var player = server.getPlayerList().getPlayer(playerId);
                if (player != null) equip(player, next);
            });
        } else if (step == REAR_OPEN - 1) {
            wheel(true, -0.5);
            scene(server, maid, mc.player.getUUID(), false);
        } else if (step == REAR_OPEN) {
            scene(server, maid, mc.player.getUUID(), true);
        } else {
            completed = true;
            recordProgress(mc, output, "captured");
            return true;
        }
        recordProgress(mc, output, "captured");
        step++;
        frames = 0;
        frontFrames = 0;
        return false;
    }

    private boolean matchesFirstPerson(Minecraft mc, FrontScene scene) {
        var player = mc.player;
        ItemStack mainStack = scene.mainStack();
        ItemStack offStack = scene.offStack();
        if (!mc.options.getCameraType().isFirstPerson() || player.getMainArm() != scene.mainArm()
                || ProPhoneHandRenderer.heldPhoneHand(player) != scene.phoneHand()
                || !ItemStack.isSameItem(player.getMainHandItem(), mainStack)
                || !ItemStack.isSameItem(player.getOffhandItem(), offStack)) return false;
        boolean mainPhone = scene.phoneHand() == InteractionHand.MAIN_HAND;
        Map<HumanoidArm, Integer> expectedArms = mainPhone || scene.mainItem()
                ? Map.of(scene.phoneArm(), 1) : Map.of(scene.phoneArm(), 1, scene.mainArm(), 1);
        return arms.equals(expectedArms)
                && matchesHand(InteractionHand.MAIN_HAND, mainStack, mainPhone)
                && matchesHand(InteractionHand.OFF_HAND, offStack, true);
    }

    private boolean matchesHand(InteractionHand hand, ItemStack expected, boolean canceled) {
        HandFrame frame = hands.get(hand);
        return frame != null && frame.item().equals(itemId(expected))
                && frame.canceled() == canceled && frame.equip() < 0.10F;
    }

    private String sampleName() {
        if (step < REAR_OPEN) return FRONT_SCENES.get(step).name();
        return step == REAR_OPEN ? "rearOpen" : "rearNearWall";
    }

    int step() {
        return step;
    }

    void recordProgress(Minecraft mc, Path output, String branch) throws Exception {
        Map<String, Object> entry = new LinkedHashMap<>();
        entry.put("step", sampleName());
        entry.put("branch", branch);
        entry.put("frames", frames);
        entry.put("server", serverState);
        Vec3 expected = playerPosition;
        entry.put("expectedPlayerPosition", expected == null ? null : vector(expected));
        entry.put("screen", mc.screen == null ? "none" : mc.screen.getClass().getSimpleName());
        entry.put("paused", mc.isPaused());
        entry.put("noRender", mc.noRender);
        entry.put("cameraIsPlayer", mc.player != null && mc.getCameraEntity() == mc.player);
        entry.put("phoneMode", PhoneOverlay.getRenderMode().name());
        entry.put("phoneVisible", PhoneOverlay.isVisible());
        entry.put("modelScreenAvailable", PhoneOverlay.hasModelScreen());
        entry.put("phoneOperable", PhoneOverlay.isOperatingPhone());
        entry.put("callId", VoiceCallClient.connectedCallId());
        entry.put("maidRear", VoiceCallClient.maidRearCamera());
        var page = PhoneOverlay.getCurrentPage();
        entry.put("page", page == null ? "none" : page.getClass().getSimpleName());
        if (page instanceof VideoCallPage video) {
            entry.put("video", video.hasActiveVideo());
            entry.put("playerPreview", video.showsPlayerVideo());
            entry.put("playerRear", video.playerRearCamera());
        }
        if (mc.player != null) {
            var player = mc.player;
            var held = ProPhoneHandRenderer.heldPhoneHand(player);
            entry.put("clientPlayer", Map.of("creative", player.isCreative(), "spectator", player.isSpectator(),
                    "flying", player.getAbilities().flying, "mainHand", itemId(player.getMainHandItem()),
                    "offHand", itemId(player.getOffhandItem()), "phoneHand", held == null ? "none" : held.name(),
                    "position", vector(player.position()), "yaw", player.getYRot(), "pitch", player.getXRot(),
                    "menuId", player.containerMenu.containerId));
        }
        entry.put("playerFeed", feedState("PLAYER"));
        entry.put("maidFeed", feedState("MAID"));
        entry.put("playerPassesThisFrame", playerPasses);
        entry.put("maidPassesThisFrame", maidPasses);
        entry.put("lastPlayerCamera", lastFrontCamera);
        entry.put("firstPersonHands", new EnumMap<>(hands));
        entry.put("firstPersonArms", new EnumMap<>(arms));
        entry.put("lastMaidCamera", lastMaidCamera);
        entry.put("consecutiveRenderedFrontFrames", frontFrames);
        progress.add(entry);
        writeReport(output);
    }

    private static Map<String, Object> feedState(String name) throws ReflectiveOperationException {
        Object feed = get(VideoCallView.class, null, name);
        TextureTarget target = (TextureTarget) get(feed.getClass(), feed, "target");
        boolean rear = Boolean.TRUE.equals(get(feed.getClass(), feed, "rear"));
        return Map.of("ready", feedReady(feed, rear), "rear", rear, "targetPresent", target != null,
                "width", target == null ? 0 : target.width, "height", target == null ? 0 : target.height);
    }

    private static boolean feedReady(Object feed, boolean rear) throws ReflectiveOperationException {
        return Boolean.TRUE.equals(get(feed.getClass(), feed, "ready"))
                && Boolean.valueOf(rear).equals(get(feed.getClass(), feed, "rear"));
    }

    private static String itemId(ItemStack stack) {
        return BuiltInRegistries.ITEM.getKey(stack.getItem()).toString();
    }

    private boolean checkInput() throws Exception {
        if (!(PhoneOverlay.getCurrentPage() instanceof VideoCallPage page)) return false;
        int button = GLFW.GLFW_MOUSE_BUTTON_4;
        int width = (int) get(PhoneOverlay.class, null, "phoneWidth");
        int height = (int) get(PhoneOverlay.class, null, "phoneTotalHeight");
        // Move the fixture's independent cursor to the normal top-right flip control.
        float nx = (float) get(PhoneOverlay.class, null, "cursorNX");
        float ny = (float) get(PhoneOverlay.class, null, "cursorNY");
        var px = VideoCallPage.class.getDeclaredMethod("px", int.class);
        px.setAccessible(true);
        int margin = (int) px.invoke(page, 8);
        int size = Math.max(1, Math.min((int) px.invoke(page, 26), width / 5));
        float flipX = width - margin - size / 2f;
        float flipY = margin + size / 2f;
        try {
            field(PhoneOverlay.class, "cursorNX").setFloat(null, flipX / width);
            field(PhoneOverlay.class, "cursorNY").setFloat(null, flipY / height);
            boolean confirmBinding = ClientModEvents.isPhoneClickButton(button);
            sideTap();
            boolean tapFlipped = page.playerRearCamera();
            boolean rearPassed = !wheel(true, 1);
            sideTap();
            boolean secondTapRestoredFront = !page.playerRearCamera();
            boolean releasedWheelPassed = !wheel(false, 1);
            PhoneOverlay.onPhoneSideButton(true, GLFW.GLFW_PRESS);
            boolean combinedConsumed = wheel(true, 0.5);
            PhoneOverlay.onPhoneSideButton(true, GLFW.GLFW_RELEASE);
            report.put("input", Map.of("source", "phone side-button dispatch and wheel handler with injected button state",
                    "phoneSize", List.of(width, height), "flipCenter", List.of(flipX, flipY),
                    "confirmBinding", confirmBinding, "tapFlipped", tapFlipped,
                    "secondTapRestoredFront", secondTapRestoredFront,
                    "rearWheelPassedThrough", rearPassed, "releasedWheelPassedThrough", releasedWheelPassed,
                    "combinedConsumed", combinedConsumed, "combinedReleaseKeptFront", !page.playerRearCamera()));
            return confirmBinding && tapFlipped && secondTapRestoredFront && rearPassed && releasedWheelPassed
                    && combinedConsumed && !page.playerRearCamera();
        } finally {
            field(PhoneOverlay.class, "cursorNX").setFloat(null, nx);
            field(PhoneOverlay.class, "cursorNY").setFloat(null, ny);
        }
    }

    private static void sideTap() {
        PhoneOverlay.onPhoneSideButton(true, GLFW.GLFW_PRESS);
        PhoneOverlay.onPhoneSideButton(true, GLFW.GLFW_RELEASE);
    }

    private static boolean wheel(boolean held, double vertical) throws ReflectiveOperationException {
        var method = PhoneOverlay.class.getDeclaredMethod("handleVideoFovScroll", boolean.class, double.class);
        method.setAccessible(true);
        return (boolean) method.invoke(null, held, vertical);
    }

    private void scene(MinecraftServer server, EntityMaid maid, UUID playerId, boolean placeWall)
            throws ReflectiveOperationException {
        UUID callId = UUID.fromString(VoiceCallClient.connectedCallId());
        int revision = (int) get(VoiceCallClient.class, null, "cameraRevision");
        server.execute(() -> {
            if (placeWall) {
                BlockPos wall = wallPosition;
                for (int dy = 0; dy < 2; dy++) {
                    maid.level().setBlockAndUpdate(wall.above(dy), Blocks.STONE_BRICKS.defaultBlockState());
                }
                serverState = Map.of("branch", "wall-placed", "wall", wall.toShortString());
            } else {
                originalMaid = maid.position();
                BlockPos wall = BlockPos.containing(maid.getX(), maid.getEyeY(), maid.getZ() - 1);
                for (int dy = 0; dy < 2; dy++) {
                    BlockPos block = wall.above(dy);
                    savedBlocks.put(block, maid.level().getBlockState(block));
                    maid.level().setBlockAndUpdate(block, Blocks.AIR.defaultBlockState());
                }
                wallPosition = wall;
                Vec3 position = new Vec3(wall.getX() + 0.08, maid.getY(), wall.getZ() + 1.30);
                maid.teleportTo(position.x, position.y, position.z);
                maid.setYRot(180);
                maid.setYHeadRot(180);
                maid.setXRot(0);
                rearPosition = position;
                var player = server.getPlayerList().getPlayer(playerId);
                if (player != null) PacketDistributor.sendToPlayer(player,
                        new S2CMaidVideoCameraFacingPacket(callId, revision, true));
                serverState = Map.of("branch", "rear-requested", "maidPosition", vector(position),
                        "revision", revision, "packetSent", player != null, "wall", wall.toShortString());
            }
        });
    }

    void restore(MinecraftServer server, EntityMaid maid, UUID playerId) throws ReflectiveOperationException {
        String connectedCall = VoiceCallClient.connectedCallId();
        UUID callId = connectedCall == null || connectedCall.isBlank() ? null : UUID.fromString(connectedCall);
        int revision = (int) get(VoiceCallClient.class, null, "cameraRevision");
        server.execute(() -> {
            savedBlocks.forEach((block, state) -> maid.level().setBlockAndUpdate(block, state));
            if (originalMaid != null) maid.teleportTo(originalMaid.x, originalMaid.y, originalMaid.z);
            var player = server.getPlayerList().getPlayer(playerId);
            if (player == null) return;
            player.setGameMode(GameType.SPECTATOR);
            if (originalMainItem != null) player.setItemSlot(EquipmentSlot.MAINHAND, originalMainItem);
            if (originalOffItem != null) player.setItemSlot(EquipmentSlot.OFFHAND, originalOffItem);
            if (originalMainArm != null) player.setMainArm(originalMainArm);
            player.containerMenu.broadcastChanges();
            player.teleportTo(player.serverLevel(), observerPosition.x, observerPosition.y, observerPosition.z,
                    observerYaw, observerPitch);
            if (callId != null) {
                PacketDistributor.sendToPlayer(player, new S2CMaidVideoCameraFacingPacket(callId, revision, false));
            }
        });
    }

    Map<String, Object> result(Path output) throws Exception {
        writeReport(output);
        List<String> files = new ArrayList<>(evidence);
        files.add(CHECK + ".json");
        return Map.of("status", completed && inputPassed ? "passed" : "failed", "evidence", files);
    }

    private void writeReport(Path output) throws Exception {
        report.put("completed", completed);
        report.put("maxMaidWorldPassesPerFrame", maxMaidPasses);
        Files.createDirectories(output);
        Path file = output.resolve(CHECK + ".json");
        Path pending = output.resolve(CHECK + ".json.tmp");
        Files.writeString(pending, JSON.toJson(report));
        Files.move(pending, file, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
    }

    private void saveImage(Path output, String file, com.mojang.blaze3d.pipeline.RenderTarget target) throws Exception {
        try (var image = Screenshot.takeScreenshot(target)) {
            image.writeToFile(output.resolve(file).toFile());
        }
        evidence.add(file);
    }

    private static Object get(Class<?> type, Object instance, String name) throws ReflectiveOperationException {
        return field(type, name).get(instance);
    }

    private static Field field(Class<?> type, String name) throws ReflectiveOperationException {
        Field field = type.getDeclaredField(name);
        field.setAccessible(true);
        return field;
    }

    private static List<Double> vector(Vec3 vec) {
        return List.of(vec.x, vec.y, vec.z);
    }
}
