package com.huhutalk.common.voice;

import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 通话录音设备的<b>全局有界槽位</b>。
 *
 * <p>一次记录采集在真正 {@code getLine/open} 之前取得一个槽位，直到 {@code stop/close}
 * 完成才归还。这样即使设备关闭阻塞、用户频繁取消，也不会出现无界的
 * {@code TargetDataLine} 或“正在打开”的线程同时存在。默认上限为
 * {@link #MAX_DEVICES} = 2：一路当前采集 + 一路正在关闭/迟到打开的设备。</p>
 *
 * <p>纯 Java、无 Minecraft 依赖；生产端使用 {@link #tryAcquire()} 的进程级共享实例。
 * 槽位 {@link Lease#close()} 幂等，重复关闭不会把容量越还越大。</p>
 */
public final class VoiceDeviceSlots {

    /** 客户端全局最多同时未关闭的设备/打开中槽位。 */
    public static final int MAX_DEVICES = 2;

    private static final VoiceDeviceSlots SHARED = new VoiceDeviceSlots(MAX_DEVICES);

    private final int capacity;
    private final AtomicInteger used = new AtomicInteger();

    public VoiceDeviceSlots(int capacity) {
        if (capacity <= 0) {
            throw new IllegalArgumentException("capacity must be positive");
        }
        this.capacity = capacity;
    }

    /** 进程级共享槽位：最多 {@link #MAX_DEVICES} 个尚未关闭的设备。 */
    public static Lease tryAcquire() {
        return SHARED.tryAcquireLease();
    }

    /** 非阻塞尝试取得一个槽位；满时立即返回 {@code null}，不等待。 */
    public Lease tryAcquireLease() {
        while (true) {
            int current = used.get();
            if (current >= capacity) {
                return null;
            }
            if (used.compareAndSet(current, current + 1)) {
                return new Lease(this);
            }
        }
    }

    /** 当前已占用槽位数（只用于诊断/测试，不参与准入判断）。 */
    public int inUse() {
        return used.get();
    }

    public int capacity() {
        return capacity;
    }

    private void release() {
        // 每个 Lease 最多归还一次，因此这里不会减到负数。
        used.decrementAndGet();
    }

    /** 一个设备/打开中槽位的所有权；与具体 {@code TargetDataLine} 由调用方绑定。 */
    public static final class Lease implements AutoCloseable {
        private final VoiceDeviceSlots owner;
        private final AtomicBoolean closed = new AtomicBoolean();

        private Lease(VoiceDeviceSlots owner) {
            this.owner = owner;
        }

        /** 幂等：只有第一次关闭会归还容量。 */
        @Override
        public void close() {
            if (closed.compareAndSet(false, true)) {
                owner.release();
            }
        }

        public boolean isClosed() {
            return closed.get();
        }
    }
}
