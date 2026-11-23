package com.huhutalk.core.agent;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.entity.ai.memory.WalkTarget;
import net.minecraft.world.level.Level;
import org.junit.Test;
import org.objectweb.asm.AnnotationVisitor;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * 首铁让路的纯服务端边界：只有单个铁锭契约允许普通跟随让路，其他契约保持原语义；
 * 原生 WALK_TARGET 的位置匹配只接受同一目标，合法重算不会伪装成第三方替换；固定
 * 版本 TLM 的 Mixin 注入点与配置确实存在。
 */
public class AgentNavigationTest {

    private static AgentGoal goal(AgentGoalProgress.Contract contract) {
        return AgentGoal.begin("goal-1", null, "stable-1", null, null, "一个铁锭", 0L,
                contract, AgentGoalProgress.Baseline.of(Map.of()));
    }

    @Test
    public void onlySingleIronIngotContractMayYieldFollow() {
        assertTrue(AgentGoalService.isSingleIronIngotGoal(goal(
                AgentGoalProgress.Contract.verified(List.of(
                        new AgentGoalProgress.Requirement("minecraft:iron_ingot", 1))))));
        assertFalse("两个铁锭不是单铁锭委托", AgentGoalService.isSingleIronIngotGoal(goal(
                AgentGoalProgress.Contract.verified(List.of(
                        new AgentGoalProgress.Requirement("minecraft:iron_ingot", 2))))));
        assertFalse("其他物品不能借用首铁让路", AgentGoalService.isSingleIronIngotGoal(goal(
                AgentGoalProgress.Contract.verified(List.of(
                        new AgentGoalProgress.Requirement("minecraft:wheat", 1))))));
        assertFalse("多项要求不按单铁锭处理", AgentGoalService.isSingleIronIngotGoal(goal(
                AgentGoalProgress.Contract.verified(List.of(
                        new AgentGoalProgress.Requirement("minecraft:iron_ingot", 1),
                        new AgentGoalProgress.Requirement("minecraft:wheat", 1))))));
        assertFalse("未核验契约不能让路", AgentGoalService.isSingleIronIngotGoal(goal(
                AgentGoalProgress.Contract.unverified("ambiguous"))));
        assertFalse(AgentGoalService.isSingleIronIngotGoal(null));
    }

    @Test
    public void sameWalkTargetPositionIsAcceptedAfterNativeRepath() {
        BlockPos target = new BlockPos(12, 64, -3);
        WalkTarget walk = new WalkTarget(target, 0.65F, 1);
        assertTrue(AgentNavigation.sameTarget(walk, target));
        assertTrue("同一目标的另一个 WalkTarget 实例仍算同一目标",
                AgentNavigation.sameTarget(new WalkTarget(target, 0.5F, 2), target));
        assertFalse(AgentNavigation.sameTarget(walk, target.offset(1, 0, 0)));
        assertFalse(AgentNavigation.sameTarget(null, target));
        assertFalse(AgentNavigation.sameTarget(walk, null));
    }

    @Test
    public void fixedStairRequiresGroundedExactFeetWhileOrdinaryNavigationKeepsRadius() {
        BlockPos entrance = new BlockPos(10, 68, 54);
        BlockPos step = entrance.relative(Direction.NORTH).below();
        AgentProspectStair.State stair = AgentProspectStair.State.fresh("goal-1")
                .start(entrance, Direction.NORTH, step, 2);
        assertTrue(AgentNavigation.requiresExactStand(true, "goal-1", stair, entrance));
        assertTrue(AgentNavigation.requiresExactStand(true, "goal-1", stair, step));
        assertFalse(AgentNavigation.requiresExactStand(true, "goal-1", stair, entrance.east()));
        assertFalse(AgentNavigation.requiresExactStand(false, "goal-1", stair, entrance));
        assertFalse(AgentNavigation.requiresExactStand(true, "other", stair, entrance));
        assertFalse(AgentNavigation.arrived(true, entrance.east(), true, entrance, 1, 0));
        assertFalse(AgentNavigation.arrived(true, entrance, false, entrance, 0, 0));
        assertTrue(AgentNavigation.arrived(true, entrance, true, entrance, 0, 0));
        assertTrue(AgentNavigation.arrived(false, entrance.east(), true, entrance, 1, 0));
        assertFalse(AgentNavigation.arrived(false, entrance.east(2), true, entrance, 4, 0));
    }

    @Test
    public void emptyNativeTargetHasBoundedLandingWindowOnlyForValidExactStand() {
        BlockPos target = new BlockPos(34, 69, 67);
        AgentNavigation action = new AgentNavigation("action", "goal", UUID.randomUUID(),
                Level.OVERWORLD, target, 100, true);
        action.useWalkTarget();
        assertFalse(action.landingContextValid(110, true, target, true, true));
        assertFalse(action.waitForLanding(110, true, target, false, -0.1, true, false));
        assertFalse(action.waitForLanding(110, false, target, false, -0.1, true, true));
        assertFalse(action.waitForLanding(110, true, target.east(), false, -0.1, true, true));
        assertFalse(action.waitForLanding(110, true, target, true, -0.1, true, true));
        assertFalse(action.waitForLanding(110, true, target, false, -0.1, false, true));
        assertTrue(action.waitForLanding(110, true, target, false, -0.1, true, true));
        assertTrue(action.landingContextValid(117, true, target, true, true));
        assertTrue(AgentNavigation.arrived(true, target, true, target, 0, 0));
        assertFalse(action.landingContextValid(109, true, target, true, true));
        assertFalse(action.landingContextValid(118, true, target, true, true));
        assertFalse(action.landingContextValid(111, false, target, true, true));
        assertFalse(action.landingContextValid(111, true, target.east(), true, true));
        assertFalse(action.landingContextValid(111, true, target, false, true));
        assertFalse(action.landingContextValid(111, true, target, true, false));
        assertFalse(action.waitForLanding(111, true, target, false, 0.1, true, true));
        assertFalse(action.waitForLanding(301, true, target, false, -0.1, true, true));

        AgentNavigation ordinary = new AgentNavigation("other", "goal", UUID.randomUUID(),
                Level.OVERWORLD, target, 100, false);
        assertFalse(ordinary.waitForLanding(110, true, target, false, -0.1, true, true));
        assertFalse(ordinary.waitForLanding(110, false, target, false, -0.1, true, true));
    }

    private static final String TASK =
            "com/github/tartaricacid/touhoulittlemaid/entity/ai/brain/task/MaidFollowOwnerTask";
    private static final String ENTITY_MAID =
            "com/github/tartaricacid/touhoulittlemaid/entity/passive/EntityMaid";
    private static final String MIXIN = "com/huhutalk/mixin/MaidFollowOwnerTaskMixin";
    private static final String START_DESC =
            "(Lnet/minecraft/server/level/ServerLevel;"
                    + "Lcom/github/tartaricacid/touhoulittlemaid/entity/passive/EntityMaid;J)V";

    /**
     * 只读字节码检查，不加载/链接 TLM 类。普通 JUnit 没有 access transformer 时
     * {@code EntityMaid} 会以“覆盖 final Entity.getEyeHeight(Pose)”在定义阶段失败，
     * 因此这里用 ASM 读取固定版本类文件，并真正断言 target 的 {@code start} 仍调用
     * {@code getRestrictRadius()F}，以及本模组 Mixin 的 {@code @Inject} 仍指向该调用点。
     */
    @Test
    public void fixedTlmFollowOwnerTaskStillHasMixinTargetAndConfigEntry() throws Exception {
        boolean[] hasStart = {false};
        boolean[] callsRestrictRadius = {false};
        readClass(TASK, 0, new ClassVisitor(Opcodes.ASM9) {
            @Override
            public MethodVisitor visitMethod(int access, String name, String descriptor,
                                             String signature, String[] exceptions) {
                MethodVisitor delegate = super.visitMethod(access, name, descriptor, signature,
                        exceptions);
                if (!"start".equals(name) || !START_DESC.equals(descriptor)) {
                    return delegate;
                }
                hasStart[0] = true;
                return new MethodVisitor(Opcodes.ASM9, delegate) {
                    @Override
                    public void visitMethodInsn(int opcode, String owner, String methodName,
                                                String methodDescriptor, boolean isInterface) {
                        if (ENTITY_MAID.equals(owner) && "getRestrictRadius".equals(methodName)
                                && "()F".equals(methodDescriptor)) {
                            callsRestrictRadius[0] = true;
                        }
                        super.visitMethodInsn(opcode, owner, methodName, methodDescriptor,
                                isInterface);
                    }
                };
            }
        });
        assertTrue("固定 TLM 版本仍有被注入的 start(Lnet/minecraft/server/level/ServerLevel;"
                + "Lcom/github/tartaricacid/touhoulittlemaid/entity/passive/EntityMaid;J)V",
                hasStart[0]);
        assertTrue("注入点必须仍是 start 中真实的 EntityMaid.getRestrictRadius()F 调用",
                callsRestrictRadius[0]);

        boolean[] hasRadius = {false};
        readClass(ENTITY_MAID, ClassReader.SKIP_CODE | ClassReader.SKIP_DEBUG
                | ClassReader.SKIP_FRAMES, new ClassVisitor(Opcodes.ASM9) {
            @Override
            public MethodVisitor visitMethod(int access, String name, String descriptor,
                                             String signature, String[] exceptions) {
                if ("getRestrictRadius".equals(name) && "()F".equals(descriptor)) {
                    hasRadius[0] = true;
                }
                return super.visitMethod(access, name, descriptor, signature, exceptions);
            }
        });
        assertTrue("固定 TLM 版本仍有 getRestrictRadius()F", hasRadius[0]);

        boolean[] hasInjection = {false};
        String[] injectMethod = {null};
        String[] atValue = {null};
        String[] atTarget = {null};
        readClass(MIXIN, ClassReader.SKIP_CODE | ClassReader.SKIP_DEBUG
                | ClassReader.SKIP_FRAMES, new ClassVisitor(Opcodes.ASM9) {
            @Override
            public MethodVisitor visitMethod(int access, String name, String descriptor,
                                             String signature, String[] exceptions) {
                MethodVisitor delegate = super.visitMethod(access, name, descriptor, signature,
                        exceptions);
                if (!"huhutalk$yieldFollowForFirstIron".equals(name)) {
                    return delegate;
                }
                hasInjection[0] = true;
                return new MethodVisitor(Opcodes.ASM9, delegate) {
                    @Override
                    public AnnotationVisitor visitAnnotation(String annotation,
                                                             boolean visible) {
                        if (!"Lorg/spongepowered/asm/mixin/injection/Inject;".equals(annotation)) {
                            return super.visitAnnotation(annotation, visible);
                        }
                        return new AnnotationVisitor(Opcodes.ASM9) {
                            @Override
                            public void visit(String key, Object value) {
                                if ("method".equals(key) && value instanceof String text) {
                                    injectMethod[0] = text;
                                }
                            }

                            @Override
                            public AnnotationVisitor visitArray(String key) {
                                if ("at".equals(key)) {
                                    return atArray();
                                }
                                if ("method".equals(key)) {
                                    return new AnnotationVisitor(Opcodes.ASM9) {
                                        @Override
                                        public void visit(String ignored, Object value) {
                                            if (injectMethod[0] == null
                                                    && value instanceof String text) {
                                                injectMethod[0] = text;
                                            }
                                        }
                                    };
                                }
                                return super.visitArray(key);
                            }

                            @Override
                            public AnnotationVisitor visitAnnotation(String key,
                                                                     String descriptor) {
                                return "at".equals(key) ? atAnnotation()
                                        : super.visitAnnotation(key, descriptor);
                            }

                            private AnnotationVisitor atArray() {
                                return new AnnotationVisitor(Opcodes.ASM9) {
                                    @Override
                                    public AnnotationVisitor visitAnnotation(String ignored,
                                                                             String descriptor) {
                                        return atAnnotation();
                                    }
                                };
                            }

                            private AnnotationVisitor atAnnotation() {
                                return new AnnotationVisitor(Opcodes.ASM9) {
                                    @Override
                                    public void visit(String key, Object value) {
                                        if (!(value instanceof String text)) {
                                            return;
                                        }
                                        if ("value".equals(key)) {
                                            atValue[0] = text;
                                        } else if ("target".equals(key)) {
                                            atTarget[0] = text;
                                        }
                                    }
                                };
                            }
                        };
                    }
                };
            }
        });
        assertTrue("Mixin 必须保留实际注入方法", hasInjection[0]);
        assertEquals("Mixin 注入的方法选择器必须与固定 TLM start 完整一致",
                "start" + START_DESC, injectMethod[0]);
        assertEquals("Mixin 必须仍按 INVOKE 注入", "INVOKE", atValue[0]);
        assertNotNull("Mixin 必须保留 getRestrictRadius 调用点", atTarget[0]);
        assertTrue("Mixin 目标必须指向 EntityMaid.getRestrictRadius()F",
                atTarget[0].contains("EntityMaid;getRestrictRadius()F"));

        String config;
        try (var in = AgentNavigationTest.class.getResourceAsStream("/huhutalk.mixins.json")) {
            assertNotNull("Mixin 配置必须随模组打包", in);
            config = new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
        assertTrue("Mixin 配置必须登记跟随让路 Mixin",
                config.contains("\"MaidFollowOwnerTaskMixin\""));
    }

    private static void readClass(String internalName, int flags, ClassVisitor visitor)
            throws IOException {
        ClassLoader loader = AgentNavigationTest.class.getClassLoader();
        try (InputStream in = loader.getResourceAsStream(internalName + ".class")) {
            assertNotNull("类文件必须存在于固定依赖/构建产物: " + internalName, in);
            new ClassReader(in).accept(visitor, flags);
        }
    }
}
