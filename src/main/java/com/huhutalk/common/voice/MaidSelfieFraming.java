package com.huhutalk.common.voice;

import java.util.Locale;

/**
 * 女仆真实前摄自拍的取景预设。
 *
 * <p>普通 {@link #PORTRAIT} 沿用原有自拍构图；背景模式使用已校准的真实手机前摄参数
 * {@code pitch=30, yaw=-5, roll=16, fov=130}：该组参数的人物位于画面右侧。
 * {@link #SCENIC_LEFT} 按 yaw/roll 镜像得到左侧，{@link #SCENIC_CENTER} 与
 * {@link #SCENIC} 居中。自动 {@link #SCENIC} 只自动选择她身后的背景方向，
 * 显式左/中/右保持用户选定的画面位置。</p>
 *
 * <p>roll 是每张照片可选的相对增量，限制为 {@link #ROLL_LIMIT} 度；最终滚转仍走
 * {@link VideoCameraAngles} 的 {@code +/-30} 度上限。此类型只在普通聊天自拍链路中传递，
 * 不写入正在进行的通话相机状态。</p>
 */
public enum MaidSelfieFraming {
    PORTRAIT("portrait", false, 0, 0, 0),
    SCENIC("scenic", true, 30, 0, 0),
    SCENIC_CENTER("scenic_center", true, 30, 0, 0),
    SCENIC_LEFT("scenic_left", true, 30, 5, -16),
    SCENIC_RIGHT("scenic_right", true, 30, -5, 16),
    GROUP("group", false, 0, 0, 0),
    MAIDS("maids", false, 0, 0, 0);

    /** 合影主体之间允许的最大距离，单位为格。 */
    public static final double GROUP_MAX_DISTANCE = 8.0D;

    /** 每张自拍允许的相对滚转增量。 */
    public static final int ROLL_LIMIT = 10;
    /** 背景模式真实前摄的竖向 FOV（校准值）。 */
    public static final float SCENIC_FOV = 130.0F;

    private final String id;
    private final boolean scenic;
    private final int pitch;
    private final int yaw;
    private final int roll;

    MaidSelfieFraming(String id, boolean scenic, int pitch, int yaw, int roll) {
        this.id = id;
        this.scenic = scenic;
        this.pitch = pitch;
        this.yaw = yaw;
        this.roll = roll;
    }

    /** 工具参数与网络包使用的稳定小写标识。 */
    public String id() {
        return id;
    }

    public boolean isGroupPhoto() {
        return this == GROUP || this == MAIDS;
    }

    public static boolean nearFarmland(net.minecraft.world.entity.Entity entity) {
        var center = entity.blockPosition();
        var min = center.offset(-3, -2, -3);
        var max = center.offset(3, 0, 3);
        if (!entity.level().hasChunksAt(min, max)) return false;
        for (var block : net.minecraft.core.BlockPos.betweenClosed(min, max)) {
            if (entity.level().getBlockState(block).is(net.minecraft.world.level.block.Blocks.FARMLAND)) return true;
        }
        return false;
    }

    public boolean isScenic() {
        return scenic;
    }

    public boolean isPortrait() {
        return this == PORTRAIT;
    }

    /** 仅背景模式返回校准 FOV；普通自拍返回 0，表示沿用原默认。 */
    public float fov() {
        return scenic ? SCENIC_FOV : 0.0F;
    }

    /**
     * 本预设叠加每张照片的 roll 增量后的真实手机前摄角度。
     * 增量先限制为 {@code +/-10}，最终滚转再按 {@link VideoCameraAngles#LIMIT} 收口。
     */
    public VideoCameraAngles angles(int rollDelta) {
        int safeRoll = roll + clampRoll(rollDelta);
        return new VideoCameraAngles(pitch, yaw, clampAngle(safeRoll));
    }

    /** 把工具/网络输入的 roll 增量限制到 {@code +/-ROLL_LIMIT}。 */
    public static int clampRoll(int rollDelta) {
        return Math.max(-ROLL_LIMIT, Math.min(ROLL_LIMIT, rollDelta));
    }

    /** 把叠加后的滚转限制到 {@link VideoCameraAngles#LIMIT}。 */
    public static int clampAngle(int value) {
        return Math.max(-VideoCameraAngles.LIMIT, Math.min(VideoCameraAngles.LIMIT, value));
    }

    /** 未知标识返回 {@code null}，由调用方明确拒绝，不静默替换成别的预设。 */
    public static MaidSelfieFraming fromId(String id) {
        if (id == null) {
            return null;
        }
        String normalized = id.trim().toLowerCase(Locale.ROOT);
        for (MaidSelfieFraming framing : values()) {
            if (framing.id.equals(normalized)) {
                return framing;
            }
        }
        return null;
    }
}
