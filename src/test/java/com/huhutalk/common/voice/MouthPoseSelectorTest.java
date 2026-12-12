package com.huhutalk.common.voice;

import org.junit.Test;

import com.huhutalk.common.voice.LipSyncController.MouthPose;
import com.huhutalk.common.voice.MouthPoseSelector.Frame;
import com.huhutalk.common.voice.MouthPoseSelector.Selection;

import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/** 纯 JUnit：嘴型骨骼别名、回退、可见状态完整恢复与嵌套隔离。 */
public class MouthPoseSelectorTest {

    @Test
    public void aliasesAreCaseInsensitiveAndDoNotMatchMouthContainer() {
        assertEquals(MouthPose.REST_CHILL, MouthPoseSelector.poseForBoneName("Mouth_Chill"));
        assertEquals(MouthPose.REST_CHILL, MouthPoseSelector.poseForBoneName("chill"));
        assertEquals(MouthPose.SOFT_SMILE2, MouthPoseSelector.poseForBoneName("MOUTH_SMILE2"));
        assertEquals(MouthPose.OPEN_SMILE1, MouthPoseSelector.poseForBoneName("Mouth_smile1"));
        assertEquals(MouthPose.OPEN_SMILE1, MouthPoseSelector.poseForBoneName("Mouth_smile"));
        assertEquals(MouthPose.WIDE_SURPRISE, MouthPoseSelector.poseForBoneName("mouth_surprise"));

        assertNull(MouthPoseSelector.poseForBoneName("Mouth"));
        assertNull(MouthPoseSelector.poseForBoneName("eyes"));
        assertNull(MouthPoseSelector.poseForBoneName("armLeft"));
        assertNull(MouthPoseSelector.poseForBoneName(null));
    }

    @Test
    public void missingTargetFallsBackToNearestAvailablePose() {
        Map<String, FakeBone> bones = new LinkedHashMap<>();
        bones.put("Mouth_smile1", new FakeBone());
        bones.put("Mouth_surprise", new FakeBone());

        Selection<FakeBone> selection = MouthPoseSelector.select(bones, MouthPose.REST_CHILL);

        assertEquals(MouthPose.OPEN_SMILE1, selection.pose());
        assertEquals(MouthPose.REST_CHILL, selection.requested());
        assertEquals("Mouth_smile1", selection.target().boneName());
        assertTrue(selection.fallback());
    }

    @Test
    public void noMouthBonesLeavesOriginalModelUntouched() {
        Map<String, FakeBone> bones = new LinkedHashMap<>();
        bones.put("Head", new FakeBone());
        bones.put("Mouth", new FakeBone());

        assertNull(MouthPoseSelector.select(bones, MouthPose.WIDE_SURPRISE));

        FakeBone mouth = bones.get("Mouth");
        boolean visible = mouth.visible;
        boolean cubes = mouth.cubesHidden;
        boolean child = mouth.childHidden;
        try (Frame frame = new Frame()) {
            frame.applyCubes(bones, MouthPose.WIDE_SURPRISE);
        }
        assertEquals(visible, mouth.visible);
        assertEquals(cubes, mouth.cubesHidden);
        assertEquals(child, mouth.childHidden);
    }

    @Test
    public void cubesModeHidesNonTargetAndFullyRestoresEveryVisibilityFlag() {
        Map<String, FakeBone> bones = new LinkedHashMap<>();
        FakeBone rest = new FakeBone();
        rest.visible = false;
        rest.childHidden = true;
        FakeBone soft = new FakeBone();
        soft.cubesHidden = true;
        FakeBone open = new FakeBone();
        FakeBone wide = new FakeBone();
        bones.put("chill", rest);
        bones.put("smile2", soft);
        bones.put("smile1", open);
        bones.put("surprise", wide);

        Frame frame = new Frame();
        frame.applyCubes(bones, MouthPose.REST_CHILL);

        assertFalse(rest.cubesHidden);
        assertTrue(soft.cubesHidden);
        assertTrue(open.cubesHidden);
        assertTrue(wide.cubesHidden);
        // Gecko 先判断 isHidden：选中目标必须同时解除自身 hidden 才能显示；
        // 其原有 child 状态保持不变。
        assertTrue(rest.visible);
        assertTrue(rest.childHidden);

        frame.close();

        assertFalse(rest.visible);
        assertTrue(rest.childHidden);
        assertFalse(rest.cubesHidden);
        assertTrue(soft.visible);
        assertFalse(soft.childHidden);
        assertTrue(soft.cubesHidden);
        assertFalse(open.cubesHidden);
        assertFalse(wide.cubesHidden);
    }

    @Test
    public void cubesModeShowsInitiallyHiddenTargetAndRestoresAllThreeFlags() {
        Map<String, FakeBone> bones = new LinkedHashMap<>();
        FakeBone target = new FakeBone();
        target.visible = false;
        target.childHidden = true;
        target.cubesHidden = true;
        FakeBone other = new FakeBone();
        bones.put("chill", target);
        bones.put("smile1", other);

        try (Frame frame = new Frame()) {
            frame.applyCubes(bones, MouthPose.REST_CHILL);

            // 目标原本 hidden=true：必须清 hidden 与 cubesHidden 才真正显示。
            assertTrue(target.visible);
            assertFalse(target.cubesHidden);
            // 子骨骼状态保持原样；非选中仍只隐藏自身方块。
            assertTrue(target.childHidden);
            assertTrue(other.cubesHidden);
            assertTrue(other.visible);
        }

        // finally/close 完整恢复原 hidden/cubes/child 三态。
        assertFalse(target.visible);
        assertTrue(target.cubesHidden);
        assertTrue(target.childHidden);
        assertFalse(other.cubesHidden);
    }

    @Test
    public void visibleModeShowsSelectedFallbackAndRestoresOriginalVisibility() {
        Map<String, FakeBone> bones = new LinkedHashMap<>();
        FakeBone soft = new FakeBone();
        FakeBone open = new FakeBone();
        open.visible = false;
        bones.put("Mouth_smile2", soft);
        bones.put("Mouth_smile1", open);

        try (Frame frame = new Frame()) {
            frame.applyVisible(bones, MouthPose.WIDE_SURPRISE);
            assertFalse(soft.visible);
            assertTrue(open.visible);
        }

        assertTrue(soft.visible);
        assertFalse(open.visible);
    }

    @Test
    public void nestedFramesRestoreOuterStateBeforeOriginal() {
        Map<String, FakeBone> bones = new LinkedHashMap<>();
        FakeBone rest = new FakeBone();
        FakeBone open = new FakeBone();
        bones.put("chill", rest);
        bones.put("smile1", open);

        Frame outer = new Frame();
        outer.applyCubes(bones, MouthPose.REST_CHILL);
        assertFalse(rest.cubesHidden);
        assertTrue(open.cubesHidden);

        Frame inner = new Frame();
        inner.applyCubes(bones, MouthPose.OPEN_SMILE1);
        assertTrue(rest.cubesHidden);
        assertFalse(open.cubesHidden);

        inner.close();
        assertFalse(rest.cubesHidden);
        assertTrue(open.cubesHidden);

        outer.close();
        assertFalse(rest.cubesHidden);
        assertFalse(open.cubesHidden);
    }

    @Test
    public void independentModelsDoNotRestoreEachOther() {
        Map<String, FakeBone> modelA = new LinkedHashMap<>();
        FakeBone a = new FakeBone();
        modelA.put("chill", a);
        Map<String, FakeBone> modelB = new LinkedHashMap<>();
        FakeBone b = new FakeBone();
        modelB.put("surprise", b);

        Frame frameA = new Frame();
        Frame frameB = new Frame();
        frameA.applyCubes(modelA, MouthPose.REST_CHILL);
        frameB.applyCubes(modelB, MouthPose.WIDE_SURPRISE);
        assertFalse(a.cubesHidden);
        assertFalse(b.cubesHidden);

        frameA.close();
        assertFalse(a.cubesHidden);
        assertFalse(b.cubesHidden);

        frameB.close();
        assertFalse(b.cubesHidden);
    }

    @Test
    public void modelSpecificLeavesAreNotGlobalAliases() {
        assertNull(MouthPoseSelector.poseForBoneName("w"));
        assertNull(MouthPoseSelector.poseForBoneName("weixiao"));
        assertNull(MouthPoseSelector.poseForBoneName("jingya"));
        assertNull(MouthPoseSelector.poseForBoneName("LIUKOUSHUI"));

        Map<String, FakeBone> bones = new LinkedHashMap<>();
        bones.put("weixiao", new FakeBone());
        bones.put("xiao", new FakeBone());
        bones.put("jingya", new FakeBone());
        bones.put("kongju", new FakeBone());
        bones.put("yinchang", new FakeBone());

        assertNull(MouthPoseSelector.selectForModel(bones, MouthPose.OPEN_SMILE1,
                "geckolib:winefox_little"));
        assertNull(MouthPoseSelector.selectForModel(bones, MouthPose.OPEN_SMILE1, null));

        Selection<FakeBone> saint = MouthPoseSelector.selectForModel(
                bones, MouthPose.OPEN_SMILE1, "geckolib:winefox_saint");
        assertEquals("xiao", saint.target().boneName());
        assertEquals(5, saint.matches().size());
        assertFalse(saint.fallback());

        Selection<FakeBone> saintWide = MouthPoseSelector.selectForModel(
                bones, MouthPose.WIDE_SURPRISE, "geckolib:winefox_saint");
        assertEquals("jingya", saintWide.target().boneName());

        // 大正酒狐 geckolib:winefox 复用共享 fox 别名值，但短名仍只按该模型 ID 解析。
        Selection<FakeBone> taishoRest = MouthPoseSelector.selectForModel(
                bones, MouthPose.REST_CHILL, "geckolib:winefox");
        assertEquals("weixiao", taishoRest.target().boneName());
        assertEquals(4, taishoRest.matches().size());
        assertFalse(taishoRest.fallback());
        Selection<FakeBone> taishoOpen = MouthPoseSelector.selectForModel(
                bones, MouthPose.OPEN_SMILE1, "geckolib:winefox");
        assertEquals("xiao", taishoOpen.target().boneName());
        Selection<FakeBone> taishoWide = MouthPoseSelector.selectForModel(
                bones, MouthPose.WIDE_SURPRISE, "geckolib:winefox");
        assertEquals("jingya", taishoWide.target().boneName());
        assertTrue(MouthPoseSelector.isModelMouthBone("geckolib:winefox", "xiao"));
        assertTrue(MouthPoseSelector.isModelMouthBone("geckolib:winefox", "kongju"));
        assertFalse(MouthPoseSelector.isModelMouthBone("geckolib:winefox", "yinchang"));
    }

    @Test
    public void taishoYawnRestoresSelectedLeafScaleWithinFrame() {
        Map<String, FakeScalableBone> bones = new LinkedHashMap<>();
        FakeScalableBone smile = new FakeScalableBone(0.0F);
        FakeScalableBone yawn = new FakeScalableBone(0.0F);
        bones.put("weixiao", smile);
        bones.put("jingya", yawn);
        try (Frame frame = new Frame()) {
            frame.applyCubesForModel(bones, MouthPose.WIDE_SURPRISE, "geckolib:winefox");
            assertEquals(1.0F, yawn.scale, 0.0F);
            assertEquals(0.0F, smile.scale, 0.0F);
            assertFalse(((FakeBone) yawn).cubesHidden);
            assertTrue(((FakeBone) smile).cubesHidden);
        }
        assertEquals(0.0F, yawn.scale, 0.0F);
        assertFalse(((FakeBone) smile).cubesHidden);
    }

    @Test
    public void taishoMouthSubtreesAreExclusiveAcrossSequentialSelections() {
        Map<String, FakeBone> bones = new LinkedHashMap<>();
        FakeBone xiao = new FakeBone();
        FakeBone weixiao = new FakeBone();
        FakeBone jingya = new FakeBone();
        bones.put("xiao", xiao);
        bones.put("weixiao", weixiao);
        bones.put("jingya", jingya);
        try (Frame frame = new Frame()) {
            frame.applyCubesForModel(bones, MouthPose.WIDE_SURPRISE, "geckolib:winefox");
            assertTrue(xiao.childHidden);
            assertFalse(jingya.childHidden);
            frame.applyCubesForModel(bones, MouthPose.SOFT_SMILE2, "geckolib:winefox");
            assertTrue(xiao.childHidden);
            assertFalse(weixiao.childHidden);
            frame.applyCubesForModel(bones, MouthPose.OPEN_SMILE1, "geckolib:winefox");
            assertFalse(xiao.childHidden);
            assertTrue(xiao.visible);
            assertFalse(xiao.cubesHidden);
            assertTrue(weixiao.childHidden);
            assertTrue(jingya.childHidden);
        }
        for (FakeBone bone : bones.values()) {
            assertTrue(bone.visible);
            assertFalse(bone.childHidden);
            assertFalse(bone.cubesHidden);
        }
    }

    @Test
    public void miniModelMapsLevelsAndRestoresOnlySelectedScale() {
        Map<String, FakeScalableBone> bones = new LinkedHashMap<>();
        FakeScalableBone w = new FakeScalableBone(0.0F);
        FakeScalableBone v = new FakeScalableBone(1.0F);
        FakeScalableBone daov = new FakeScalableBone(1.0F);
        FakeScalableBone ww = new FakeScalableBone(1.0F);
        FakeScalableBone drool = new FakeScalableBone(1.0F);
        bones.put("w", w);
        bones.put("v", v);
        bones.put("daov", daov);
        bones.put("ww", ww);
        bones.put("LIUKOUSHUI", drool);

        Selection<FakeScalableBone> soft = MouthPoseSelector.selectForModel(
                bones, MouthPose.SOFT_SMILE2, "geckolib:winefox_mini");
        assertEquals("v", soft.target().boneName());
        assertEquals(5, soft.matches().size());

        Selection<FakeScalableBone> open = MouthPoseSelector.selectForModel(
                bones, MouthPose.OPEN_SMILE1, "geckolib:winefox_mini");
        assertEquals("daov", open.target().boneName());

        try (Frame frame = new Frame()) {
            frame.applyCubesForModel(bones, MouthPose.REST_CHILL, "geckolib:winefox_mini");
            assertEquals(1.0F, w.scale, 0.0F);
            assertFalse(((FakeBone) w).cubesHidden);
            assertTrue(((FakeBone) v).cubesHidden);
            assertTrue(((FakeBone) daov).cubesHidden);
            assertTrue(((FakeBone) ww).cubesHidden);
            assertTrue(((FakeBone) drool).cubesHidden);
        }

        // 离开渲染 scope 后，被主动恢复的 w scale 必须回到动画给的 0。
        assertEquals(0.0F, w.scale, 0.0F);
        assertFalse(((FakeBone) w).cubesHidden);
        assertFalse(((FakeBone) v).cubesHidden);
        assertFalse(((FakeBone) daov).cubesHidden);
        assertFalse(((FakeBone) ww).cubesHidden);
        assertFalse(((FakeBone) drool).cubesHidden);
    }

    @Test
    public void unknownModelKeepsLegacyAliasBehaviorInModelEntryPoint() {
        Map<String, FakeBone> bones = new LinkedHashMap<>();
        FakeBone rest = new FakeBone();
        FakeBone open = new FakeBone();
        bones.put("Mouth_chill", rest);
        bones.put("Mouth_smile1", open);

        try (Frame frame = new Frame()) {
            frame.applyCubesForModel(bones, MouthPose.REST_CHILL, null);
            assertFalse(rest.cubesHidden);
            assertTrue(open.cubesHidden);
        }

        assertFalse(rest.cubesHidden);
        assertFalse(open.cubesHidden);
    }

    /**
     * 在没有外部 shell/javap 的执行环境里，用测试运行期反射核对实际 TLM 1.5.3 类的
     * 目标方法与参数类型，避免只靠编译期字符串自证。
     */
    @Test
    public void tlmTargetSignaturesMatchMixinDescriptors() throws Exception {
        assertMethod("com.github.tartaricacid.touhoulittlemaid.geckolib3.geo."
                        + "GeoReplacedEntityRenderer",
                "render",
                "net.minecraft.world.entity.LivingEntity",
                "com.github.tartaricacid.touhoulittlemaid.geckolib3.core.AnimatableEntity",
                "float", "float", "com.mojang.blaze3d.vertex.PoseStack",
                "net.minecraft.client.renderer.MultiBufferSource", "int");
        assertMethod("com.github.tartaricacid.touhoulittlemaid.geckolib3.core."
                        + "AnimatableEntity",
                "setCustomAnimations",
                "com.github.tartaricacid.touhoulittlemaid.geckolib3.core.molang.context."
                        + "AnimationContext",
                "com.github.tartaricacid.touhoulittlemaid.geckolib3.core.event.predicate."
                        + "AnimationEvent");
        assertMethod("com.github.tartaricacid.touhoulittlemaid.client.renderer.entity."
                        + "EntityMaidRenderer",
                "render",
                "net.minecraft.world.entity.Mob", "float", "float",
                "com.mojang.blaze3d.vertex.PoseStack",
                "net.minecraft.client.renderer.MultiBufferSource", "int");
        assertMethod("com.github.tartaricacid.touhoulittlemaid.client.model.bedrock."
                        + "BedrockModel",
                "setupAnim",
                "net.minecraft.world.entity.LivingEntity",
                "float", "float", "float", "float", "float");
        assertMethod("com.github.tartaricacid.touhoulittlemaid.geckolib3.geo.animated."
                        + "AnimatedGeoBone",
                "setCubesHidden", "boolean");
        assertMethod("com.github.tartaricacid.touhoulittlemaid.geckolib3.geo.animated."
                        + "AnimatedGeoBone",
                "setHidden", "boolean", "boolean");
        assertMethod("com.github.tartaricacid.simplebedrockmodel.client.bedrock.model."
                        + "BedrockPart",
                "render",
                "com.mojang.blaze3d.vertex.PoseStack",
                "com.mojang.blaze3d.vertex.VertexConsumer",
                "int", "int");
    }

    private static void assertMethod(String owner, String method, String... parameters)
            throws Exception {
        Class<?> type = Class.forName(owner, false,
                MouthPoseSelectorTest.class.getClassLoader());
        Class<?>[] parameterTypes = new Class<?>[parameters.length];
        for (int i = 0; i < parameters.length; i++) {
            parameterTypes[i] = primitiveOrClass(parameters[i]);
        }
        assertTrue(owner + "#" + method + " target signature is missing",
                type.getDeclaredMethod(method, parameterTypes) != null);
    }

    private static Class<?> primitiveOrClass(String name) throws ClassNotFoundException {
        return switch (name) {
            case "boolean" -> boolean.class;
            case "int" -> int.class;
            case "float" -> float.class;
            default -> Class.forName(name, false,
                    MouthPoseSelectorTest.class.getClassLoader());
        };
    }

    private static class FakeBone implements MouthPoseSelector.BoneVisibility {
        private boolean visible = true;
        private boolean cubesHidden;
        private boolean childHidden;

        @Override
        public boolean isVisible() {
            return visible;
        }

        @Override
        public boolean isCubesHidden() {
            return cubesHidden;
        }

        @Override
        public boolean childBonesHidden() {
            return childHidden;
        }

        @Override
        public void setHidden(boolean hidden, boolean childBonesHidden) {
            visible = !hidden;
            childHidden = childBonesHidden;
        }

        @Override
        public void setCubesHidden(boolean hidden) {
            cubesHidden = hidden;
        }
    }

    private static final class FakeScalableBone extends FakeBone
            implements MouthPoseSelector.ScalableBone {
        private float scale;

        private FakeScalableBone(float scale) {
            this.scale = scale;
        }

        @Override
        public AutoCloseable resetScaleToInitial() {
            float previous = scale;
            scale = 1.0F;
            return () -> scale = previous;
        }
    }
}
