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
import com.huhutalk.phone.IPhonePage;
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
import com.mojang.blaze3d.systems.RenderSystem;
import com.huhutalk.client.render.PhoneScreenTarget;
import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.joml.Vector4f;
import java.util.function.Consumer;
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
import java.util.Objects;
import java.util.function.BiConsumer;
import java.util.function.BooleanSupplier;

/** Opt-in checks using the real video feeds of the local animation fixture. */
final class HandheldVideoAcceptance {
    static final String CHECK = "handheld-video-cameras";
    static final String FULL_SURFACE_CHECK = "handheld-video-full-surface";
    private static final int MODEL_DRAW_LIMIT = 20;
    private static final List<FrontScene> FRONT_SCENES = List.of(
            new FrontScene("frontDefault", HumanoidArm.RIGHT, InteractionHand.MAIN_HAND, false, false),
            new FrontScene("frontOffhand", HumanoidArm.RIGHT, InteractionHand.OFF_HAND, false, false),
            new FrontScene("frontOffhandWithItem", HumanoidArm.RIGHT, InteractionHand.OFF_HAND, true, false),
            new FrontScene("frontLeftMain", HumanoidArm.LEFT, InteractionHand.MAIN_HAND, false, false),
            new FrontScene("frontLeftOffhand", HumanoidArm.LEFT, InteractionHand.OFF_HAND, false, false),
            new FrontScene("frontRightMainUp", HumanoidArm.RIGHT, InteractionHand.MAIN_HAND, false, true, -60.0F),
            new FrontScene("frontRightMainDown", HumanoidArm.RIGHT, InteractionHand.MAIN_HAND, false, true, 60.0F),
            new FrontScene("frontRightOffUp", HumanoidArm.RIGHT, InteractionHand.OFF_HAND, false, false, -60.0F),
            new FrontScene("frontRightOffDown", HumanoidArm.RIGHT, InteractionHand.OFF_HAND, false, false, 60.0F),
            new FrontScene("frontLeftMainUp", HumanoidArm.LEFT, InteractionHand.MAIN_HAND, false, true, -60.0F),
            new FrontScene("frontLeftMainDown", HumanoidArm.LEFT, InteractionHand.MAIN_HAND, false, true, 60.0F),
            new FrontScene("frontLeftOffUp", HumanoidArm.LEFT, InteractionHand.OFF_HAND, false, false, -60.0F),
            new FrontScene("frontLeftOffDown", HumanoidArm.LEFT, InteractionHand.OFF_HAND, false, false, 60.0F),
            new FrontScene("frontAdjusted", HumanoidArm.RIGHT, InteractionHand.MAIN_HAND, false, true));
    private static final int REAR_OPEN = FRONT_SCENES.size();
    private static final int REAR_NEAR_WALL = REAR_OPEN + 1;
    private static final com.google.gson.Gson JSON = new com.google.gson.GsonBuilder().setPrettyPrinting().create();
    private final Map<String, Object> report = new LinkedHashMap<>();
    private final List<Map<String, Object>> progress = new ArrayList<>();
    private final List<String> evidence = new ArrayList<>();
    private final Map<InteractionHand, HandFrame> hands = new EnumMap<>(InteractionHand.class);
    private final Map<HumanoidArm, Integer> arms = new EnumMap<>(HumanoidArm.class);
    private final Map<String, Object> modelScenes = new LinkedHashMap<>();
    private final List<String> modelEvidence = new ArrayList<>();
    private Object previousSurfaceObserver;
    private boolean surfaceObserverInstalled;
    private String originalCall;
    private VoiceCallClient.OutgoingDial originalDial;
    private IPhonePage originalPage;
    private static final int HOLDER_TRANSITION_TICKS = 60;
    private enum HolderStage { CLOSE, AWAY, REEQUIP, CAPTURE, RETURN }

    private HolderStage holderStage;
    private int holderStartTick;
    private int awayObservedTick;
    private int returnStartTick;
    private List<Map<String, Object>> holderObservations;
    private Map<String, Object> modelSample;
    private int modelFrames;
    private int captureStartTick;
    private int settledDraws;
    private int frameNumber;
    private int modelPassed;
    private SurfaceDraw surfaceDraw;
    private int modelDraws;

    private record SurfaceDraw(IPhonePage page, IPhonePage top, String callId,
                               VoiceCallClient.OutgoingDial dial, int[] bounds) {}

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
                              boolean mainItem, boolean dualPhone, float pitch) {
        FrontScene(String name, HumanoidArm mainArm, InteractionHand phoneHand, boolean mainItem, boolean dualPhone) {
            this(name, mainArm, phoneHand, mainItem, dualPhone, 0.0F);
        }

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

    private record HandFrame(String item, boolean canceled, float equip, float pitch) {}

    private record ArmGeometry(HumanoidArm arm, boolean visible, double liftFromHead,
                               double wristOutward, double oldWristOutward) {}

    private int screenDraws;
    private ScreenGeometry screenGeometry;
    private float mainScreenWidth;

    private record ScreenGeometry(float normalDot, float viewWidth, float pixelWidth,
                                  float pixelHeight, List<List<Float>> ndcCorners) {}

    void prepare(Minecraft mc, MinecraftServer server, EntityMaid maid) throws ReflectiveOperationException {
        float x0 = field(PhoneScreenTarget.class, "SCREEN_X0").getFloat(null);
        float x1 = field(PhoneScreenTarget.class, "SCREEN_X1").getFloat(null);
        float y0 = field(PhoneScreenTarget.class, "SCREEN_Y0").getFloat(null);
        float y1 = field(PhoneScreenTarget.class, "SCREEN_Y1").getFloat(null);
        float z = field(PhoneScreenTarget.class, "SCREEN_Z").getFloat(null);
        Consumer<Matrix4f> probe = pose -> sampleScreen(mc, pose, x0, x1, y0, y1, z);
        field(ProPhoneHandRenderer.class, "screenPoseProbe").set(null, probe);
        originalCall = VoiceCallClient.connectedCallId();
        originalDial = VoiceCallClient.outgoingDial(VoiceCallClient.maidId());
        originalPage = PhoneOverlay.getCurrentPage();
        var observer = field(PhoneOverlay.class, "callSurfaceObserver");
        previousSurfaceObserver = observer.get(null);
        BiConsumer<IPhonePage, int[]> surface = (page, bounds) -> {
            if (PhoneOverlay.hasModelScreen()) {
                modelDraws++;
                surfaceDraw = new SurfaceDraw(page, PhoneOverlay.getCurrentPage(),
                        VoiceCallClient.connectedCallId(),
                        VoiceCallClient.outgoingDial(VoiceCallClient.maidId()), bounds.clone());
            }
        };
        observer.set(null, surface);
        surfaceObserverInstalled = true;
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
        equip(player, scene, scene.mainStack(), scene.offStack());
    }

    private static void equip(ServerPlayer player, FrontScene scene, ItemStack main, ItemStack off) {
        player.setMainArm(scene.mainArm());
        player.setItemSlot(EquipmentSlot.MAINHAND, main);
        player.setItemSlot(EquipmentSlot.OFFHAND, off);
        player.containerMenu.broadcastChanges();
    }

    void handRendered(RenderHandEvent event) {
        if (!SelfieCameraTarget.isRendering()) {
            hands.put(event.getHand(), new HandFrame(itemId(event.getItemStack()),
                    event.isCanceled(), event.getEquipProgress(), event.getInterpolatedPitch()));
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

    private void sampleScreen(Minecraft mc, Matrix4f pose, float x0, float x1, float y0, float y1, float z) {
        screenDraws++;
        Matrix4f view = new Matrix4f(RenderSystem.getModelViewMatrix()).mul(pose);
        Vector3f right = view.transformDirection(new Vector3f(x1 - x0, 0, 0));
        Vector3f up = view.transformDirection(new Vector3f(0, y1 - y0, 0));
        float width = right.length();
        float normalDot = right.cross(up).normalize().z;
        Matrix4f clip = new Matrix4f(RenderSystem.getProjectionMatrix()).mul(view);
        List<List<Float>> corners = new ArrayList<>();
        float minX = Float.POSITIVE_INFINITY;
        float minY = Float.POSITIVE_INFINITY;
        float maxX = Float.NEGATIVE_INFINITY;
        float maxY = Float.NEGATIVE_INFINITY;
        for (float y : new float[]{y0, y1}) {
            for (float x : new float[]{x0, x1}) {
                Vector4f p = clip.transform(new Vector4f(x, y, z, 1));
                float ndcX = p.x / p.w;
                float ndcY = p.y / p.w;
                corners.add(List.of(ndcX, ndcY, p.w));
                minX = Math.min(minX, ndcX);
                minY = Math.min(minY, ndcY);
                maxX = Math.max(maxX, ndcX);
                maxY = Math.max(maxY, ndcY);
            }
        }
        screenGeometry = new ScreenGeometry(normalDot, width,
                (maxX - minX) * mc.getMainRenderTarget().width / 2,
                (maxY - minY) * mc.getMainRenderTarget().height / 2, corners);
    }

    boolean afterFrame(Minecraft mc, MinecraftServer server, EntityMaid maid, Path output) throws Exception {
        frames++;
        frameNumber++;
        maxMaidPasses = Math.max(maxMaidPasses, maidPasses);
        if (frames == 1 || frames % 30 == 0 || maidPasses > 1) recordProgress(mc, output, "waiting");
        if (maidPasses > 1) throw new IllegalStateException("Extra maid world pass: " + maidPasses);
        try {
            if (holderStage != null) {
                advanceHolderWitness(mc, server, output);
                return false;
            }
            return captureFrame(mc, server, maid, output);
        } finally {
            frontCamera = null;
            maidCamera = null;
            fov = null;
            frontArm = null;
            screenDraws = 0;
            screenGeometry = null;
            surfaceDraw = null;
            modelDraws = 0;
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
        if (camera == null) {
            return false;
        }
        String feedName = front ? "PLAYER" : "MAID";
        Object feed = get(VideoCallView.class, null, feedName);
        if (!feedReady(feed, !front) || !(get(feed.getClass(), feed, "target") instanceof TextureTarget target)) {
            frontFrames = 0;
            return false;
        }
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
                    && Math.abs(mc.gameRenderer.getMainCamera().getXRot() - scene.pitch()) < 0.1
                    && hands.containsKey(scene.phoneHand())
                    && Math.abs(hands.get(scene.phoneHand()).pitch() - scene.pitch()) < 0.1
                    && (step == 0 || (Math.abs(Mth.wrapDegrees(bodyYaw - frontBodyYaw)) < 1.0F
                        && Math.abs(Mth.wrapDegrees(headYaw - frontHeadYaw)) < 1.0F))
                    && matchesFirstPerson(mc, scene) && matchesScreen(scene);
            frontFrames = visibleFront ? frontFrames + 1 : 0;
            if (frontFrames < 2) return false;
            if (scene.mainArm() == HumanoidArm.RIGHT && scene.pitch() == 60.0F
                    && !modelScenes.containsKey(scene.name())) {
                holderStage = HolderStage.CLOSE;
                holderStartTick = mc.player.tickCount;
                holderObservations = new ArrayList<>();
                modelSample = new LinkedHashMap<>();
                modelSample.put("holderEntry", holderObservations);
                modelSample.put("status", "failed");
                modelSample.put("reason", "fixture ended during holder witness");
                modelScenes.put(scene.name(), modelSample);
                observeHolder(mc, "floating");
                frontFrames = 0;
                modelFrames = 0;
                PhoneOverlay.toggle();
                return false;
            }
            camera.put("consecutiveRenderedFrontFrames", frontFrames);
            camera.put("firstPersonScreen", screenGeometry);
            camera.put("firstPersonScreenDraws", screenDraws);
            camera.put("firstPersonModelPageDrawn", PhoneOverlay.hasModelScreen());
            camera.put("firstPersonHands", new EnumMap<>(hands));
            camera.put("firstPersonArms", new EnumMap<>(arms));
            camera.put("firstPersonPhoneHand", scene.phoneHand());
            camera.put("firstPersonDominantArm", mc.player.getMainArm());
            camera.put("firstPersonCameraPitch", mc.gameRenderer.getMainCamera().getXRot());
            camera.put("firstPersonDisplay", Map.of(
                    "width", mc.getMainRenderTarget().width, "height", mc.getMainRenderTarget().height,
                    "guiScale", mc.getWindow().getGuiScale(), "fovSetting", mc.options.fov().get()));
            camera.put("callId", VoiceCallClient.connectedCallId());
            if (step == 0) {
                mainScreenWidth = screenGeometry.viewWidth();
                frontBodyYaw = bodyYaw;
                frontHeadYaw = headYaw;
            }
        } else if (!(camera.get("fov") instanceof Double) || !Boolean.TRUE.equals(camera.get("accepted"))) {
            return false;
        }
        String sample = sampleName();
        saveImage(output, "handheld-" + sample + ".png", target);
        report.put(sample, camera);
        if (front) saveImage(output, "handheld-" + sample + "-page.png", mc.getMainRenderTarget());
        if (step < REAR_OPEN - 1) {
            if (step == REAR_OPEN - 2) {
                inputPassed = checkInput();
                report.put("inputPassed", inputPassed);
            }
            UUID playerId = mc.player.getUUID();
            float scenePitch = FRONT_SCENES.get(step).pitch();
            FrontScene next = FRONT_SCENES.get(step + 1);
            server.execute(() -> {
                var player = server.getPlayerList().getPlayer(playerId);
                if (player != null) {
                    equip(player, next);
                    if (next.pitch() != scenePitch) {
                        player.teleportTo(player.serverLevel(), player.getX(), player.getY(), player.getZ(),
                                player.getYRot(), next.pitch());
                    }
                }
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

    private void advanceHolderWitness(Minecraft mc, MinecraftServer server, Path output) throws Exception {
        FrontScene scene = FRONT_SCENES.get(step);
        int tick = mc.player.tickCount;
        boolean sameCall = hasOriginalVideo();
        boolean matchingEquipment = mc.player.getMainArm() == scene.mainArm()
                && ProPhoneHandRenderer.heldPhoneHand(mc.player) == scene.phoneHand()
                && ItemStack.isSameItem(mc.player.getMainHandItem(), scene.mainStack())
                && ItemStack.isSameItem(mc.player.getOffhandItem(), scene.offStack());
        if (holderStage == HolderStage.RETURN) {
            if (sameCall && matchingEquipment && PhoneOverlay.isFloatingScreen() && PhoneOverlay.isOperatingPhone()) {
                observeHolder(mc, "floating-restored");
                if ("passed".equals(modelSample.get("status"))) modelPassed++;
                holderStage = null;
            } else if (tick - returnStartTick >= HOLDER_TRANSITION_TICKS) {
                failHolder(mc, "FLOATING restoration timed out");
                throw new IllegalStateException("Handheld MODEL witness could not restore FLOATING");
            } else if (PhoneOverlay.getRenderMode() == PhoneOverlay.RenderMode.NONE) {
                restoreFloating();
            }
            return;
        }

        if (!sameCall || (holderStage != HolderStage.CAPTURE && tick - holderStartTick >= HOLDER_TRANSITION_TICKS)) {
            failHolder(mc, sameCall ? "holder entry timed out" : "original call or page changed");
            if (holderStage == HolderStage.AWAY) sendHolderEquipment(mc, server, scene, true);
            returnToFloating(mc);
            return;
        }

        switch (holderStage) {
            case CLOSE -> {
                if (!PhoneOverlay.isVisible() && PhoneOverlay.getRenderMode() == PhoneOverlay.RenderMode.NONE) {
                    observeHolder(mc, "closed");
                    holderStage = HolderStage.AWAY;
                    awayObservedTick = -1;
                    sendHolderEquipment(mc, server, scene, false);
                }
            }
            case AWAY -> {
                if (!PhoneOverlay.isHoldingPhone() && !ProPhoneHandRenderer.isActive()
                        && ProPhoneHandRenderer.heldPhoneHand(mc.player) == null) {
                    if (awayObservedTick < 0) {
                        awayObservedTick = tick;
                        observeHolder(mc, "no-holder");
                    } else if (tick - awayObservedTick >= 2) {
                        observeHolder(mc, "no-holder-settled");
                        holderStage = HolderStage.REEQUIP;
                        sendHolderEquipment(mc, server, scene, true);
                    }
                } else {
                    awayObservedTick = -1;
                }
            }
            case REEQUIP -> {
                if (matchingEquipment && PhoneOverlay.isHoldingPhone() && ProPhoneHandRenderer.isActive()) {
                    if (!modelSample.containsKey("reequippedTick")) {
                        modelSample.put("reequippedTick", tick - holderStartTick);
                        observeHolder(mc, "re-equipped");
                    }
                    if (PhoneOverlay.getRenderMode() == PhoneOverlay.RenderMode.MODEL && PhoneOverlay.isVisible()) {
                        observeHolder(mc, "natural-model");
                        holderStage = HolderStage.CAPTURE;
                        captureStartTick = tick;
                        settledDraws = 0;
                        captureModelFrame(mc, output);
                    }
                }
            }
            case CAPTURE -> captureModelFrame(mc, output);
            case RETURN -> throw new IllegalStateException("Unexpected holder return stage");
        }
    }

    private void sendHolderEquipment(Minecraft mc, MinecraftServer server, FrontScene scene, boolean held) {
        UUID playerId = mc.player.getUUID();
        server.execute(() -> {
            var player = server.getPlayerList().getPlayer(playerId);
            if (player != null) {
                if (held) equip(player, scene);
                else equip(player, scene, scene.mainItem() ? scene.mainStack() : ItemStack.EMPTY, ItemStack.EMPTY);
                serverState = Map.of("branch", held ? "holder-re-equipped" : "holder-away",
                        "mainHand", itemId(player.getMainHandItem()), "offHand", itemId(player.getOffhandItem()));
            }
        });
    }

    private boolean hasOriginalVideo() {
        return isOriginalCall(PhoneOverlay.getCurrentPage(), VoiceCallClient.connectedCallId(),
                VoiceCallClient.outgoingDial(VoiceCallClient.maidId()));
    }

    private void observeHolder(Minecraft mc, String observation) {
        holderObservations.add(Map.of("observation", observation, "tick", mc.player.tickCount - holderStartTick,
                "frame", frameNumber, "mode", PhoneOverlay.getRenderMode(), "visible", PhoneOverlay.isVisible(),
                "mainHand", itemId(mc.player.getMainHandItem()), "offHand", itemId(mc.player.getOffhandItem()),
                "holderActive", ProPhoneHandRenderer.isActive(), "sameCall", hasOriginalVideo(), "server", serverState));
    }

    private void failHolder(Minecraft mc, String reason) {
        observeHolder(mc, "failed-" + holderStage);
        modelSample.put("status", "failed");
        modelSample.put("reason", reason);
        modelSample.put("failedStage", holderStage);
    }

    private void returnToFloating(Minecraft mc) {
        restoreFloating();
        holderStage = HolderStage.RETURN;
        returnStartTick = mc.player.tickCount;
    }

    private static void restoreFloating() {
        if (!PhoneOverlay.isFloatingScreen()) PhoneOverlay.toggle();
    }

    private void captureModelFrame(Minecraft mc, Path output) throws Exception {
        modelFrames++;
        FrontScene scene = FRONT_SCENES.get(step);
        // A held screen can reuse its texture for several frames. Wait for the equip
        // transition and a fresh page draw, without forcing a repaint or reusing evidence.
        int ticks = mc.player.tickCount - captureStartTick;
        boolean settled = matchesFirstPerson(mc, scene);
        if (settled && modelDraws > 0) settledDraws++;
        modelSample.put("captureTicks", ticks);
        modelSample.put("settledDraws", settledDraws);
        String rejection = settled ? modelFrameRejection(mc, scene) : "waiting for first-person equipment";
        if (rejection != null) {
            modelSample.put("lastRejectedFrame", Map.of(
                    "frame", modelFrames, "tick", ticks,
                    "reason", rejection, "modelDraws", modelDraws, "screenDraws", screenDraws,
                    "hands", hands.toString(), "modelScreen", PhoneOverlay.hasModelScreen(),
                    "operating", PhoneOverlay.isOperatingPhone()));
            if (ticks >= HOLDER_TRANSITION_TICKS || settledDraws >= MODEL_DRAW_LIMIT) {
                failHolder(mc, rejection);
                modelSample.put("framesWaited", modelFrames);
                returnToFloating(mc);
            }
            return;
        }

        var draw = surfaceDraw;
        var page = (VideoCallPage) draw.page();
        int width = draw.bounds()[3];
        int height = draw.bounds()[4];
        Map<String, List<Integer>> controls = visibleControls(page, width, height);
        Map<String, Object> sample = modelSample;
        sample.put("frame", frameNumber);
        sample.put("framesWaited", modelFrames);
        sample.put("callId", draw.callId());
        sample.put("outgoingDial", draw.dial());
        sample.put("pageIdentity", System.identityHashCode(draw.page()));
        sample.put("topIdentity", System.identityHashCode(draw.top()));
        sample.put("pageType", page.getClass().getName());
        sample.put("mode", PhoneOverlay.getRenderMode());
        sample.put("surfaceDraw", draw.bounds());
        sample.put("modelCanvas", List.of(0, 0, width, height));
        sample.put("screenDrawCount", screenDraws);
        sample.put("physicalScreen", screenGeometry);
        sample.put("hand", ProPhoneHandRenderer.heldPhoneHand(mc.player));
        sample.put("dominantArm", mc.player.getMainArm());
        sample.put("pitch", mc.gameRenderer.getMainCamera().getXRot());
        sample.put("fovSetting", mc.options.fov().get());
        sample.put("window", List.of(mc.getWindow().getScreenWidth(), mc.getWindow().getScreenHeight()));
        sample.put("guiWindow", List.of(mc.getWindow().getGuiScaledWidth(), mc.getWindow().getGuiScaledHeight()));
        sample.put("framebuffer", List.of(mc.getMainRenderTarget().width, mc.getMainRenderTarget().height));
        sample.put("configuredGuiScale", mc.options.guiScale().get());
        sample.put("guiScale", mc.getWindow().getGuiScale());
        var texture = (TextureTarget) get(PhoneScreenTarget.class, null, "fbo");
        sample.put("texturePixels", List.of(texture.width, texture.height));
        sample.put("controls", controls);
        sample.put("status", "failed");
        sample.put("reason", "evidence capture or input did not complete");

        String prefix = FULL_SURFACE_CHECK + "-" + scene.name();
        saveModelImage(output, prefix + ".png", mc.getMainRenderTarget());
        saveModelImage(output, prefix + "-texture.png", texture);
        sample.put("screenshots", List.of(prefix + ".png", prefix + "-texture.png"));

        boolean binding = ClientModEvents.isPhoneClickButton(GLFW.GLFW_MOUSE_BUTTON_4);
        sample.put("confirmBinding", binding);
        if (binding && controls.keySet().containsAll(List.of("MINIMIZE", "FLIP", "MIC", "SPEAKER", "HANGUP"))) {
            var flip = hitModelControl(controls.get("FLIP"), width, height, page::playerRearCamera);
            // Keep the fixture microphone muted during the active call.
            var speaker = hitModelControl(controls.get("SPEAKER"), width, height, VoiceCallClient::isPlaybackMuted);
            sample.put("flip", flip);
            sample.put("speaker", speaker);
            boolean sameCall = isOriginalCall(page, VoiceCallClient.connectedCallId(),
                    VoiceCallClient.outgoingDial(VoiceCallClient.maidId()));
            sample.put("sameCallAfterInput", sameCall);
            if (flip.changedAndRestored() && speaker.changedAndRestored() && sameCall) {
                sample.put("status", "passed");
                sample.remove("reason");
            } else {
                sample.put("reason", "side-button state change, restoration, or call continuity failed");
            }
        } else {
            sample.put("reason", "confirmation binding or in-bounds visible controls missing");
        }
        returnToFloating(mc);
    }

    private String modelFrameRejection(Minecraft mc, FrontScene scene) throws ReflectiveOperationException {
        if (modelDraws != 1 || surfaceDraw == null) return "no unique MODEL surface draw in this frame";
        var draw = surfaceDraw;
        if (draw.page() != draw.top() || !isOriginalCall(draw.page(), draw.callId(), draw.dial())) {
            return "MODEL draw did not use the original accepted outgoing call and top video page";
        }
        int[] b = draw.bounds();
        if (b[0] != 0 || b[1] != 0 || b[2] != 0 || b[5] != 0 || b[6] != 0
                || b[3] <= 0 || b[4] <= 0 || b[3] != b[7] || b[4] != b[8]
                || b[3] != field(PhoneScreenTarget.class, "usedCanvasW").getInt(null)
                || b[4] != field(PhoneScreenTarget.class, "usedCanvasH").getInt(null)) {
            return "steady draw does not cover the model canvas at its origin";
        }
        if (!PhoneOverlay.hasModelScreen() || !PhoneOverlay.isOperatingPhone()
                || !matchesFirstPerson(mc, scene) || !matchesScreen(scene)
                || screenGeometry.ndcCorners().stream().anyMatch(corner ->
                        !(Math.abs(corner.get(0)) <= 1 && Math.abs(corner.get(1)) <= 1))
                || Math.abs(mc.gameRenderer.getMainCamera().getXRot() - scene.pitch()) >= 0.1) {
            return "physical screen, hand, pitch, or MODEL input did not settle";
        }
        return null;
    }

    private boolean isOriginalCall(IPhonePage page, String callId, VoiceCallClient.OutgoingDial dial) {
        return originalCall != null && !originalCall.isBlank() && originalCall.equals(callId)
                && originalDial != null && originalDial.acceptedAtNanos() > 0 && originalDial.equals(dial)
                && page == originalPage && page == PhoneOverlay.getCurrentPage()
                && page instanceof VideoCallPage video && video.hasActiveVideo() && !video.isDemoCall()
                && !video.isGroupCall() && !video.isPlayerCall()
                && Objects.equals(video.callMaidId(), VoiceCallClient.maidId());
    }

    private static Map<String, List<Integer>> visibleControls(VideoCallPage page, int width, int height)
            throws ReflectiveOperationException {
        var iconType = Class.forName("com.huhutalk.phone.pages.VideoCallControls$Icon");
        var hasControl = VideoCallPage.class.getDeclaredMethod("hasControl", iconType);
        var controlButton = VideoCallPage.class.getDeclaredMethod("controlButton", iconType, int.class, int.class);
        hasControl.setAccessible(true);
        controlButton.setAccessible(true);
        Map<String, List<Integer>> controls = new LinkedHashMap<>();
        for (Object icon : iconType.getEnumConstants()) {
            if (!Boolean.TRUE.equals(hasControl.invoke(page, icon))) continue;
            Object button = controlButton.invoke(page, icon, width, height);
            var type = button.getClass();
            int x = field(type, "x").getInt(button);
            int y = field(type, "y").getInt(button);
            int size = field(type, "size").getInt(button);
            if (size > 0 && x >= 0 && y >= 0 && x + size <= width && y + size <= height) {
                controls.put(icon.toString(), List.of(x, y, size));
            }
        }
        return controls;
    }

    private record ControlHit(List<Float> cursor, boolean before, boolean afterTap, boolean afterRestore) {
        boolean changedAndRestored() {
            return before != afterTap && before == afterRestore;
        }
    }

    private static ControlHit hitModelControl(List<Integer> bounds, int width, int height, BooleanSupplier state)
            throws ReflectiveOperationException {
        var cursorX = field(PhoneOverlay.class, "cursorNX");
        var cursorY = field(PhoneOverlay.class, "cursorNY");
        float previousX = cursorX.getFloat(null);
        float previousY = cursorY.getFloat(null);
        float nx = (bounds.get(0) + bounds.get(2) / 2f) / width;
        float ny = (bounds.get(1) + bounds.get(2) / 2f) / height;
        boolean before = state.getAsBoolean();
        try {
            cursorX.setFloat(null, nx);
            cursorY.setFloat(null, ny);
            sideTap();
            boolean after = state.getAsBoolean();
            if (after != before) sideTap();
            return new ControlHit(List.of(nx, ny), before, after, state.getAsBoolean());
        } finally {
            try {
                if (state.getAsBoolean() != before) sideTap();
            } finally {
                cursorX.setFloat(null, previousX);
                cursorY.setFloat(null, previousY);
            }
        }
    }

    private void saveModelImage(Path output, String file, com.mojang.blaze3d.pipeline.RenderTarget target)
            throws Exception {
        writeImage(output, file, target);
        modelEvidence.add(file);
    }

    Map<String, Object> fullSurfaceResult(Path output) throws Exception {
        for (String name : List.of("frontRightMainDown", "frontRightOffDown")) {
            modelScenes.putIfAbsent(name, Map.of("status", "failed",
                    "reason", "fixture ended before this MODEL witness completed"));
        }
        boolean passed = modelPassed == 2;
        Map<String, Object> result = Map.of("status", passed ? "passed" : "failed", "scenes", modelScenes,
                "minimizeResume", Map.of("status", "not_observed",
                        "reason", "Minimize pops the verified page; this holder window preserves the original page and the fixed camera sequence."));
        Files.writeString(output.resolve(FULL_SURFACE_CHECK + ".json"), JSON.toJson(result));
        List<String> files = new ArrayList<>(modelEvidence);
        files.add(FULL_SURFACE_CHECK + ".json");
        return Map.of("status", result.get("status"), "evidence", files);
    }

    private boolean matchesScreen(FrontScene scene) {
        if (screenDraws != 1 || screenGeometry == null
                || !Float.isFinite(screenGeometry.pixelWidth()) || screenGeometry.pixelWidth() <= 0
                || !Float.isFinite(screenGeometry.pixelHeight()) || screenGeometry.pixelHeight() <= 0
                || screenGeometry.ndcCorners().stream().anyMatch(corner -> !(corner.get(2) > 0))) {
            return false;
        }
        if (scene.phoneHand() == InteractionHand.MAIN_HAND) {
            return screenGeometry.normalDot() > 0.9999F
                    && screenGeometry.ndcCorners().stream().allMatch(corner ->
                        Math.abs(corner.get(0)) <= 1.0F && Math.abs(corner.get(1)) <= 1.0F)
                    && (step == 0 || Math.abs(screenGeometry.viewWidth() - mainScreenWidth) < 0.001F);
        }
        return screenGeometry.normalDot() > 0 && screenGeometry.viewWidth() < mainScreenWidth;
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
        entry.put("firstPersonScreenDraws", screenDraws);
        if (screenGeometry != null) entry.put("firstPersonScreen", screenGeometry);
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
        try {
            PhoneOverlay.onPhoneSideButton(true, GLFW.GLFW_PRESS);
        } finally {
            PhoneOverlay.onPhoneSideButton(true, GLFW.GLFW_RELEASE);
        }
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
        if (surfaceObserverInstalled) {
            field(PhoneOverlay.class, "callSurfaceObserver").set(null, previousSurfaceObserver);
            surfaceObserverInstalled = false;
        }
        if (holderStage != null) {
            modelSample.put("status", "failed");
            modelSample.putIfAbsent("reason", "fixture ended during holder witness");
            modelSample.put("failedStage", holderStage);
            restoreFloating();
            holderStage = null;
        }
        field(ProPhoneHandRenderer.class, "screenPoseProbe").set(null, null);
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
        writeImage(output, file, target);
        evidence.add(file);
    }

    private static void writeImage(Path output, String file, com.mojang.blaze3d.pipeline.RenderTarget target)
            throws Exception {
        try (var image = Screenshot.takeScreenshot(target)) {
            image.writeToFile(output.resolve(file).toFile());
        }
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
