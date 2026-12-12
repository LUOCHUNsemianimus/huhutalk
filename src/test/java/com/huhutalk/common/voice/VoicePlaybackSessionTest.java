package com.huhutalk.common.voice;

import org.junit.Test;

import com.huhutalk.common.voice.VoicePlaybackSession.AudioHandle;

import java.util.ArrayDeque;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * 纯 JUnit 播放状态机测试：使用 fake handle，不触碰声卡/Minecraft。
 */
public class VoicePlaybackSessionTest {

    private static final Executor DIRECT = Runnable::run;

    @Test
    public void sameKeyTogglesPlayPauseResume() {
        VoicePlaybackSession session = new VoicePlaybackSession(DIRECT);
        FakeHandle handle = new FakeHandle(1000L);
        CompletableFuture<AudioHandle> future = completed(handle);

        assertEquals(VoicePlaybackSession.State.PLAYING, session.toggle("msg-a", key -> future));
        assertEquals("msg-a", session.currentKey());
        assertTrue(handle.started);
        assertEquals(1, handle.startCalls);

        assertEquals(VoicePlaybackSession.State.PAUSED, session.toggle("msg-a", key -> future));
        assertTrue(handle.paused);
        assertEquals(1, handle.pauseCalls);

        assertEquals(VoicePlaybackSession.State.PLAYING, session.toggle("msg-a", key -> future));
        assertEquals(2, handle.startCalls);
        assertFalse(handle.closed);

        assertEquals(VoicePlaybackSession.State.PLAYING, session.stateFor("msg-a"));
        assertEquals(VoicePlaybackSession.State.IDLE, session.stateFor("msg-b"));
        assertEquals(VoicePlaybackSession.State.IDLE, session.stateFor(null));
        assertEquals(0L, session.positionMillis());
    }

    @Test
    public void trackedPlaybackSamplesPositionUntilDeviceCompletion() {
        var session = new VoicePlaybackSession(DIRECT);
        var handle = new FakeHandle(1000L);
        session.toggle("tracked", key -> completed(handle));
        var receipt = new CompletableFuture<Void>();
        receipt.thenRun(session::reset);

        handle.position = 320L;
        assertEquals(VoicePlaybackSession.State.PLAYING, session.tick(false));
        assertEquals(320L, session.positionMillis());

        handle.position = 1000L;
        assertEquals(VoicePlaybackSession.State.PLAYING, session.tick(false));
        assertEquals(1000L, session.positionMillis());
        assertFalse(handle.closed);

        receipt.complete(null);
        assertTrue(handle.closed);
        assertEquals(VoicePlaybackSession.State.IDLE, session.state());
        assertEquals(0L, session.positionMillis());
    }

    @Test
    public void loadingSameKeyCancelsPendingLoad() {
        VoicePlaybackSession session = new VoicePlaybackSession(DIRECT);
        CompletableFuture<AudioHandle> pending = new CompletableFuture<>();

        assertEquals(VoicePlaybackSession.State.LOADING, session.toggle("msg-a", key -> pending));
        assertEquals(VoicePlaybackSession.State.IDLE, session.toggle("msg-a", key -> pending));

        assertTrue(pending.isCancelled());
        assertNull(session.currentKey());
        // 可取消 future 已取消，不会再交付 handle；晚到 handle 由不可取消用例覆盖。
        assertFalse(pending.complete(new FakeHandle(1000L)));
    }

    @Test
    public void switchingKeyClosesOldHandleAndCancelsPendingLoad() {
        VoicePlaybackSession session = new VoicePlaybackSession(DIRECT);
        FakeHandle first = new FakeHandle(1000L);
        session.toggle("msg-a", key -> completed(first));
        assertTrue(first.started);

        FakeHandle second = new FakeHandle(2000L);
        CompletableFuture<AudioHandle> secondFuture = new CompletableFuture<>();
        assertEquals(VoicePlaybackSession.State.LOADING,
                session.toggle("msg-b", key -> secondFuture));
        assertTrue(first.closed);
        assertEquals("msg-b", session.currentKey());

        // 新条加载完成后才进入 PLAYING；加载中再次点击是“取消”而不是“开始”。
        assertTrue(secondFuture.complete(second));
        assertEquals(VoicePlaybackSession.State.PLAYING, session.state());
        assertTrue(second.started);
        assertFalse(second.closed);
    }

    @Test
    public void switchingKeyCancelsPreviousPendingFuture() {
        VoicePlaybackSession session = new VoicePlaybackSession(DIRECT);
        CompletableFuture<AudioHandle> first = new CompletableFuture<>();
        session.toggle("msg-a", key -> first);

        CompletableFuture<AudioHandle> second = new CompletableFuture<>();
        assertEquals(VoicePlaybackSession.State.LOADING, session.toggle("msg-b", key -> second));

        assertTrue(first.isCancelled());
        assertFalse(second.isCancelled());
        assertEquals("msg-b", session.currentKey());
    }

    @Test
    public void resetClosesPlayingHandleAndZerosPosition() {
        VoicePlaybackSession session = new VoicePlaybackSession(DIRECT);
        FakeHandle handle = new FakeHandle(5000L);
        handle.position = 1234L;
        session.toggle("msg-a", key -> completed(handle));
        session.tick();
        assertEquals(1234L, session.positionMillis());

        session.reset();

        assertTrue(handle.closed);
        assertEquals(VoicePlaybackSession.State.IDLE, session.state());
        assertNull(session.currentKey());
        assertEquals(0L, session.positionMillis());
    }

    @Test
    public void resetCancelsPendingLoad() {
        VoicePlaybackSession session = new VoicePlaybackSession(DIRECT);
        CompletableFuture<AudioHandle> pending = new CompletableFuture<>();
        session.toggle("msg-a", key -> pending);

        session.reset();

        assertTrue(pending.isCancelled());
        assertEquals(VoicePlaybackSession.State.IDLE, session.state());
        assertNull(session.currentKey());
    }

    @Test
    public void naturalEndResetsAndClosesHandle() {
        VoicePlaybackSession session = new VoicePlaybackSession(DIRECT);
        FakeHandle handle = new FakeHandle(1000L);
        handle.position = 995L;
        session.toggle("msg-a", key -> completed(handle));

        assertEquals(VoicePlaybackSession.State.IDLE, session.tick());
        assertTrue(handle.closed);
        assertNull(session.currentKey());
        assertEquals(0L, session.positionMillis());
    }

    @Test
    public void notYetFinishedTickKeepsPlaying() {
        VoicePlaybackSession session = new VoicePlaybackSession(DIRECT);
        FakeHandle handle = new FakeHandle(1000L);
        handle.position = 400L;
        session.toggle("msg-a", key -> completed(handle));

        assertEquals(VoicePlaybackSession.State.PLAYING, session.tick());
        assertEquals(400L, session.positionMillis());
        assertFalse(handle.closed);
    }

    @Test
    public void nonCancellableFutureLateHandleIsClosedNotStarted() {
        VoicePlaybackSession session = new VoicePlaybackSession(DIRECT);
        NonCancellableFuture pending = new NonCancellableFuture();
        session.toggle("msg-a", key -> pending);
        assertEquals(VoicePlaybackSession.State.LOADING, session.state());

        session.reset();
        assertFalse(pending.isCancelled());

        FakeHandle late = new FakeHandle(1000L);
        assertTrue(pending.complete(late));
        assertTrue(late.closed);
        assertFalse(late.started);
        assertEquals(VoicePlaybackSession.State.IDLE, session.state());
    }

    @Test
    public void nonCancellableLateHandleAfterSwitchIsClosedNotStarted() {
        VoicePlaybackSession session = new VoicePlaybackSession(DIRECT);
        NonCancellableFuture stale = new NonCancellableFuture();
        session.toggle("msg-a", key -> stale);

        FakeHandle current = new FakeHandle(1000L);
        session.toggle("msg-b", key -> completed(current));
        assertEquals(VoicePlaybackSession.State.PLAYING, session.state());

        FakeHandle late = new FakeHandle(1000L);
        assertTrue(stale.complete(late));

        assertTrue(late.closed);
        assertFalse(late.started);
        assertEquals(VoicePlaybackSession.State.PLAYING, session.state());
        assertEquals("msg-b", session.currentKey());
        assertFalse(current.closed);
    }

    @Test
    public void staleCancellationCallbackCannotResetNewLoad() {
        ArrayDeque<Runnable> tasks = new ArrayDeque<>();
        VoicePlaybackSession session = new VoicePlaybackSession(tasks::add);

        CompletableFuture<AudioHandle> first = new CompletableFuture<>();
        session.toggle("msg-a", key -> first);
        // 同条加载中再次点击 = 取消；取消回调被排队到 executor。
        assertEquals(VoicePlaybackSession.State.IDLE,
                session.toggle("msg-a", key -> first));
        assertTrue(first.isCancelled());

        CompletableFuture<AudioHandle> second = new CompletableFuture<>();
        assertEquals(VoicePlaybackSession.State.LOADING,
                session.toggle("msg-a", key -> second));

        // 先 token++ 再 cancel：旧取消回调即使现在执行也不能改变新状态。
        drain(tasks);
        assertEquals(VoicePlaybackSession.State.LOADING, session.state());
        assertEquals("msg-a", session.currentKey());

        FakeHandle handle = new FakeHandle(1000L);
        assertTrue(second.complete(handle));
        drain(tasks);
        assertEquals(VoicePlaybackSession.State.PLAYING, session.state());
        assertTrue(handle.started);
    }

    @Test
    public void failedOpenReportsFailed() {
        VoicePlaybackSession session = new VoicePlaybackSession(DIRECT);
        CompletableFuture<AudioHandle> failed = new CompletableFuture<>();
        failed.completeExceptionally(new IllegalStateException("decode failed"));

        assertEquals(VoicePlaybackSession.State.FAILED, session.toggle("msg-a", key -> failed));
        assertEquals(0L, session.positionMillis());

        // FAILED 后同条再次点击应重新加载。
        FakeHandle handle = new FakeHandle(1000L);
        assertEquals(VoicePlaybackSession.State.PLAYING,
                session.toggle("msg-a", key -> completed(handle)));
        assertTrue(handle.started);
    }

    @Test
    public void openerThrowingOrReturningNullReportsFailed() {
        VoicePlaybackSession session = new VoicePlaybackSession(DIRECT);
        assertEquals(VoicePlaybackSession.State.FAILED, session.toggle("msg-a", key -> {
            throw new IllegalStateException("open failed");
        }));
        assertEquals(VoicePlaybackSession.State.FAILED, session.toggle("msg-b", key -> null));
    }

    @Test
    public void rejectingExecutorClosesLateHandle() {
        VoicePlaybackSession session = new VoicePlaybackSession(command -> {
            throw new java.util.concurrent.RejectedExecutionException("closed");
        });
        FakeHandle handle = new FakeHandle(1000L);
        CompletableFuture<AudioHandle> future = new CompletableFuture<>();
        session.toggle("msg-a", key -> future);
        assertTrue(future.complete(handle));

        assertTrue(handle.closed);
        assertFalse(handle.started);
    }

    @Test
    public void blankOrNullKeyIsIgnored() {
        VoicePlaybackSession session = new VoicePlaybackSession(DIRECT);
        assertEquals(VoicePlaybackSession.State.IDLE, session.toggle(null, key -> {
            throw new AssertionError("must not open");
        }));
        assertEquals(VoicePlaybackSession.State.IDLE, session.toggle("  ", key -> {
            throw new AssertionError("must not open");
        }));
    }

    @Test
    public void levelDbfsOnlyExposesPlayingFiniteHandleLevel() {
        VoicePlaybackSession session = new VoicePlaybackSession(DIRECT);
        FakeHandle handle = new FakeHandle(1000L);
        handle.level = -23.5F;

        assertEquals(VoicePlaybackSession.SILENCE_DBFS, session.levelDbfs(), 0.0F);
        session.toggle("msg-a", key -> completed(handle));
        assertEquals(-23.5F, session.levelDbfs(), 0.0F);

        handle.level = Float.NaN;
        assertEquals(VoicePlaybackSession.SILENCE_DBFS, session.levelDbfs(), 0.0F);
        handle.level = Float.POSITIVE_INFINITY;
        assertEquals(VoicePlaybackSession.SILENCE_DBFS, session.levelDbfs(), 0.0F);
        handle.level = -200.0F;
        assertEquals(VoicePlaybackSession.SILENCE_DBFS, session.levelDbfs(), 0.0F);

        handle.level = -12.0F;
        session.toggle("msg-a", key -> completed(handle));
        assertEquals(VoicePlaybackSession.State.PAUSED, session.state());
        assertEquals(VoicePlaybackSession.SILENCE_DBFS, session.levelDbfs(), 0.0F);

        session.toggle("msg-a", key -> completed(handle));
        assertEquals(-12.0F, session.levelDbfs(), 0.0F);
        session.reset();
        assertEquals(VoicePlaybackSession.SILENCE_DBFS, session.levelDbfs(), 0.0F);
    }

    @Test
    public void legacyHandleDefaultLevelIsSilence() {
        VoicePlaybackSession session = new VoicePlaybackSession(DIRECT);
        LegacyHandle handle = new LegacyHandle();
        session.toggle("msg-a", key -> CompletableFuture.completedFuture(handle));

        assertEquals(VoicePlaybackSession.State.PLAYING, session.state());
        assertEquals(VoicePlaybackSession.SILENCE_DBFS, session.levelDbfs(), 0.0F);
    }

    private static CompletableFuture<AudioHandle> completed(FakeHandle handle) {
        return CompletableFuture.completedFuture(handle);
    }

    private static void drain(ArrayDeque<Runnable> tasks) {
        while (!tasks.isEmpty()) {
            tasks.poll().run();
        }
    }

    /** 模拟无法响应取消的加载器：cancel 返回 false，稍后仍会交付 handle。 */
    private static final class NonCancellableFuture extends CompletableFuture<AudioHandle> {
        @Override
        public boolean cancel(boolean mayInterruptIfRunning) {
            return false;
        }
    }

    private static final class FakeHandle implements VoicePlaybackSession.AudioHandle {
        private final long duration;
        private long position;
        private boolean started;
        private boolean paused;
        private boolean closed;
        private int startCalls;
        private int pauseCalls;
        private float volume = 1.0F;
        private float level = VoicePlaybackSession.SILENCE_DBFS;

        private FakeHandle(long duration) {
            this.duration = duration;
        }

        @Override
        public void start() {
            started = true;
            startCalls++;
        }

        @Override
        public void pause() {
            paused = true;
            pauseCalls++;
        }

        @Override
        public long positionMillis() {
            return position;
        }

        @Override
        public long durationMillis() {
            return duration;
        }

        @Override
        public void close() {
            closed = true;
        }

        @Override
        public void setVolume(float volume) {
            this.volume = volume;
        }

        @Override
        public float levelDbfs() {
            return level;
        }
    }

    /** 旧 AudioHandle 实现：不覆盖新增 default 方法，验证兼容静音。 */
    private static final class LegacyHandle implements AudioHandle {
        @Override
        public void start() {
        }

        @Override
        public void pause() {
        }

        @Override
        public long positionMillis() {
            return 0L;
        }

        @Override
        public long durationMillis() {
            return 1000L;
        }

        @Override
        public void close() {
        }
    }
}
