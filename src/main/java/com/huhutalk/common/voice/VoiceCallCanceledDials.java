package com.huhutalk.common.voice;

import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/**
 * 已取消/超时拨号的<b>有界短时缓存</b>。
 *
 * <p>拨号阶段（DIALING）客户端还没有服务端 callId；挂断/超时只能本地 reset。
 * 如果服务端随后才接受这个 dial，会回一条带 callId 的 STATE。本缓存让客户端在
 * 那条迟到 STATE 到来时只向服务端补发一次 HANGUP，清理孤立通话，而不会重新恢复
 * 本地通话、开 mic 或播放。缓存同时绑定连接 epoch、nonce 与 maid，跨连接、错误
 * 女仆或过期记录都不能清理其他会话。</p>
 *
 * <p>纯 Java、无 Minecraft 依赖；容量与寿命都有上限，最多 {@value #MAX_ENTRIES}
 * 条、{@value #TTL_SECONDS} 秒。主线程调用，方法内部同步。</p>
 */
public final class VoiceCallCanceledDials {

    /** 最多保留的已取消拨号数。 */
    public static final int MAX_ENTRIES = 8;
    /** 取消记录的寿命。 */
    public static final long TTL_SECONDS = 30L;
    public static final long TTL_NANOS = TimeUnit.SECONDS.toNanos(TTL_SECONDS);

    private final int capacity;
    private final long ttlNanos;
    private final LinkedHashMap<Key, Long> deadlines = new LinkedHashMap<>();

    public VoiceCallCanceledDials() {
        this(MAX_ENTRIES, TTL_NANOS);
    }

    public VoiceCallCanceledDials(int capacity, long ttlNanos) {
        if (capacity <= 0) {
            throw new IllegalArgumentException("capacity must be positive");
        }
        if (ttlNanos <= 0L) {
            throw new IllegalArgumentException("ttl must be positive");
        }
        this.capacity = capacity;
        this.ttlNanos = ttlNanos;
    }

    /**
     * 记录一次已取消/超时的拨号；相同 epoch+nonce+maid 视为同一条并刷新寿命。
     *
     * @return 参数合法且已记录时 true
     */
    public synchronized boolean remember(long epoch, String nonce, String maidId,
                                         long nowNanos) {
        if (nonce == null || nonce.isBlank() || maidId == null || maidId.isBlank()) {
            return false;
        }
        purgeExpired(nowNanos);
        Key key = new Key(epoch, nonce, maidId);
        // 重新插入，使最新记录保持在 LinkedHashMap 末尾，容量淘汰最旧记录。
        deadlines.remove(key);
        deadlines.put(key, deadline(nowNanos));
        while (deadlines.size() > capacity) {
            Iterator<Key> iterator = deadlines.keySet().iterator();
            iterator.next();
            iterator.remove();
        }
        return true;
    }

    /**
     * 仅当该取消记录仍在寿命内且 epoch/nonce/maid 全部匹配时移除并返回 true。
     * 调用方在发送迟到 call 的 HANGUP 前使用；重复 STATE 第二次返回 false。
     */
    public synchronized boolean consume(long epoch, String nonce, String maidId,
                                        long nowNanos) {
        if (nonce == null || maidId == null) {
            return false;
        }
        purgeExpired(nowNanos);
        return deadlines.remove(new Key(epoch, nonce, maidId)) != null;
    }

    /** 连接重置时整体作废；旧连接的迟到 STATE 不能再清理新会话。 */
    public synchronized void clear() {
        deadlines.clear();
    }

    /** 当前缓存条数（测试/诊断用；过期项在下一次操作时清理）。 */
    public synchronized int size() {
        return deadlines.size();
    }

    private void purgeExpired(long nowNanos) {
        Iterator<Map.Entry<Key, Long>> iterator = deadlines.entrySet().iterator();
        while (iterator.hasNext()) {
            if (nowNanos >= iterator.next().getValue()) {
                iterator.remove();
            }
        }
    }

    private long deadline(long nowNanos) {
        long value = nowNanos + ttlNanos;
        // 极端 now 下饱和，避免加法溢出成负数导致立即过期。
        return value < nowNanos ? Long.MAX_VALUE : value;
    }

    private record Key(long epoch, String nonce, String maidId) {
    }
}
