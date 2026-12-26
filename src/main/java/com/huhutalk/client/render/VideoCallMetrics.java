package com.huhutalk.client.render;

import com.huhutalk.client.voice.VoiceCallClient;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.logging.LogUtils;
import net.minecraft.client.Minecraft;
import net.minecraftforge.client.event.RenderLevelStageEvent;
import net.minecraftforge.client.event.RenderLevelStageEvent.Stage;

import java.util.Arrays;
import java.util.Locale;
import java.util.Objects;

public final class VideoCallMetrics {
    private static final boolean ENABLED = Boolean.getBoolean("huhutalk.video.metrics");
    private static final long LOG_INTERVAL = 10_000_000_000L;
    private static final State STATE = ENABLED ? new State(System.nanoTime()) : null;

    private VideoCallMetrics() {}

    public static boolean isEnabled() {
        return ENABLED;
    }

    public static void idleFrame(Minecraft mc, boolean occluded) {
        mainFrame(mc, null, null, null, 0, false, false, occluded);
    }

    static void mainFrame(Minecraft mc, Object page, String call, Object quality, int fps,
                          boolean playerRear, boolean maidRear, boolean occluded) {
        if (!ENABLED) return;
        long now = System.nanoTime();
        boolean eligible = mc.level != null && mc.player != null && mc.getCameraEntity() == mc.player
                && !mc.isPaused() && !mc.noRender && !occluded;
        Window previous = STATE.window;
        Object status = VoiceCallClient.status();
        if (previous == null || !previous.matches(mc.level, page, call, quality, fps, playerRear, maidRear, status)
                || !eligible) {
            if (previous != null) STATE.flush(now, true);
            STATE.window = eligible ? new Window(mc.level, page, call, quality, fps, playerRear, maidRear, status) : null;
            STATE.lastMain = 0;
            STATE.windowId++;
            STATE.trace.reset();
        }
        if (STATE.window == null) return;
        if (STATE.lastMain != 0) {
            STATE.window.main.add(now - STATE.lastMain);
            STATE.window.dirty = true;
        }
        STATE.lastMain = now;
        STATE.flush(now, false);
    }

    static void noMaid() {
        if (ENABLED && STATE.window != null) {
            STATE.window.noMaid++;
            STATE.window.dirty = true;
        }
    }

    static void targetChanged(boolean created) {
        if (!ENABLED) return;
        STATE.activeTargets += created ? 1 : -1;
        if (created) STATE.createdTargets++;
        else STATE.releasedTargets++;
    }

    static void beginFrame(boolean maid) {
        STATE.feed = maid ? "maid" : "player";
    }

    static void beginWorld(PoseStack pose, long start) {
        if (STATE.window == null || STATE.window.page == null) return;
        STATE.pose = pose;
        STATE.trace.begin(STATE.feed, STATE.windowId, start);
    }

    public static void onWorldStage(RenderLevelStageEvent event) {
        if (!ENABLED || !STATE.trace.collecting) return;
        Stage stage = event.getStage();
        // Forge dispatches AFTER_LEVEL from GameRenderer with its separate hand pose.
        if (stage != Stage.AFTER_LEVEL && event.getPoseStack() != STATE.pose) {
            STATE.trace.invalid = true;
            return;
        }
        int index;
        if (stage == Stage.AFTER_SKY) index = 1;
        else if (stage == Stage.AFTER_SOLID_BLOCKS) index = 2;
        else if (stage == Stage.AFTER_CUTOUT_BLOCKS) index = 3;
        else if (stage == Stage.AFTER_ENTITIES) index = 4;
        else if (stage == Stage.AFTER_BLOCK_ENTITIES) index = 5;
        else if (stage == Stage.AFTER_PARTICLES) index = 6;
        else if (stage == Stage.AFTER_WEATHER) index = 7;
        else if (stage == Stage.AFTER_LEVEL) index = 8;
        else return;
        STATE.trace.mark(index, System.nanoTime());
    }

    static void finishWorld(long rendered, long output, String path, int sceneWidth, int sceneHeight,
                            int width, int height, int cropX, int cropY, int cropWidth, int cropHeight) {
        STATE.trace.finish(rendered, output);
        STATE.path = path + ",scene=" + sceneWidth + "x" + sceneHeight + ",output=" + width + "x" + height
                + (cropWidth == 0 ? "" : ",crop=" + cropX + "/" + cropY + "/" + cropWidth + "/" + cropHeight);
    }

    static void probe(long elapsed) {
        STATE.probe(elapsed);
    }

    static void finishFrame(boolean maid, boolean portrait, long start, boolean success, int width, int height) {
        STATE.finishFrame(maid, portrait, start, System.nanoTime(), success, width, height);
    }

    static final class State {
        final StageTrace trace = new StageTrace();
        PoseStack pose;
        String path, feed;
        long windowId;
        long probeNanos;
        Window window;
        long lastMain;
        long lastLog;
        long createdTargets;
        long releasedTargets;
        int activeTargets;

        State(long now) {
            lastLog = now;
        }

        void probe(long elapsed) {
            probeNanos = elapsed;
        }

        void finishFrame(boolean maid, boolean portrait, long start, long now,
                         boolean success, int width, int height) {
            try {
                if (window == null || window.page == null) return;
                Feed feed = maid ? window.maid : window.player;
                window.dirty = true;
                if (!success) {
                    feed.failures++;
                    return;
                }
                feed.render.add(now - start - probeNanos);
                if (feed.lastFrame != 0) feed.interval.add(now - feed.lastFrame);
                feed.lastFrame = now;
                if (probeNanos > 0) feed.probe.add(probeNanos);
                if (portrait) {
                    feed.path = "portrait/entity-offscreen,output=" + width + "x" + height;
                } else if (trace.matches(maid ? "maid" : "player", windowId)) {
                    feed.path = path;
                    feed.world.add(trace.times[StageTrace.NAMES.length] - trace.times[0]);
                    feed.output.add(trace.outputNanos);
                    if (trace.invalid) feed.invalid++;
                    for (int i = 0; i < feed.stages.length; i++) {
                        long elapsed = trace.interval(i);
                        if (elapsed >= 0) feed.stages[i].add(elapsed);
                    }
                }
            } finally {
                trace.reset();
                pose = null;
                feed = null;
                path = null;
                probeNanos = 0;
            }
        }

        boolean flush(long now, boolean ending) {
            if (window == null || !window.dirty || (!ending && now - lastLog < LOG_INTERVAL)) return false;
            lastLog = now;
            window.dirty = false;
            LogUtils.getLogger().info("[HuhuTalk/VideoMetrics] reason={} scene={} call={} quality={} fps={} playerRear={} maidRear={} "
                            + "mainIntervalMs({}) noMaid={} targetsCreated={} targetsReleased={} activeTargets={}",
                    ending ? "end" : "timer", window.page == null ? "idle" : "video", window.status, window.quality, window.fps,
                    window.playerRear, window.maidRear, window.main.summary(), window.noMaid,
                    createdTargets, releasedTargets, activeTargets);
            window.maid.log("maid");
            window.player.log("player");
            return true;
        }
    }

    static final class Window {
        final Object level, page, quality, status;
        final String call;
        final int fps;
        final boolean playerRear, maidRear;
        final Samples main = new Samples();
        final Feed maid = new Feed();
        final Feed player = new Feed();
        long noMaid;
        boolean dirty;

        Window(Object level, Object page, String call, Object quality, int fps,
               boolean playerRear, boolean maidRear, Object status) {
            this.level = level;
            this.page = page;
            this.call = call;
            this.quality = quality;
            this.fps = fps;
            this.playerRear = playerRear;
            this.maidRear = maidRear;
            this.status = status;
        }

        boolean matches(Object level, Object page, String call, Object quality, int fps,
                        boolean playerRear, boolean maidRear, Object status) {
            return this.level == level && this.page == page && Objects.equals(this.call, call)
                    && this.quality == quality && this.fps == fps && this.playerRear == playerRear
                    && this.maidRear == maidRear && this.status == status;
        }
    }

    static final class Feed {
        final Samples render = new Samples();
        final Samples interval = new Samples();
        final Samples probe = new Samples();
        final Samples world = new Samples();
        final Samples output = new Samples();
        final Samples[] stages = new Samples[StageTrace.NAMES.length];
        long lastFrame, failures, invalid;
        String path = "none";

        Feed() {
            Arrays.setAll(stages, index -> new Samples());
        }

        void log(String name) {
            if (render.total() == 0 && failures == 0) return;
            LogUtils.getLogger().info("[HuhuTalk/VideoMetrics] feed={} path={} failures={} invalidStages={} "
                            + "intervalMs({}) renderMs({}) probeMs({}) worldMs({}) outputMs({})",
                    name, path, failures, invalid, interval.summary(), render.summary(),
                    probe.summary(), world.summary(), output.summary());
            if (world.total() == 0) return;
            for (int i = 0; i < stages.length; i++) {
                LogUtils.getLogger().info("[HuhuTalk/VideoMetrics] feed={} stage={} unavailable={} ms({})",
                        name, StageTrace.NAMES[i], world.total() - stages[i].total(), stages[i].summary());
            }
        }
    }

    private static String fmt(double value) {
        return String.format(Locale.ROOT, "%.3f", value);
    }

    private static String ms(long nanos) {
        return fmt(nanos / 1_000_000.0D);
    }

    static final class StageTrace {
        static final String[] NAMES = {"throughSky", "throughSolid", "cutouts", "entities",
                "blockEntities", "throughParticles", "throughWeather", "throughLevel", "return"};
        private final long[] times = new long[NAMES.length + 1];
        private String feed;
        private long window, outputNanos;
        private int seen, last;
        private boolean collecting, invalid, earlyLayers;

        void begin(String name, long id, long start) {
            if (feed != null) {
                // Nested entry cannot safely be attributed to either camera.
                reset();
                return;
            }
            feed = name;
            window = id;
            collecting = true;
            invalid = false;
            earlyLayers = false;
            seen = 1;
            last = 0;
            times[0] = start;
        }

        void mark(int index, long now) {
            if (!collecting) return;
            // Shader shadow passes may emit terrain events before AFTER_SKY.
            // Without that boundary the main terrain layers cannot be identified.
            if (last == 0 && (index == 2 || index == 3)) {
                earlyLayers = true;
                return;
            }
            if (index <= last || now - times[last] < 0) invalid = true;
            times[index] = now;
            seen |= 1 << index;
            last = index;
        }

        void finish(long rendered, long output) {
            if (!collecting) return;
            mark(NAMES.length, rendered);
            outputNanos = output - rendered;
            collecting = false;
        }

        boolean matches(String name, long id) {
            return !collecting && name.equals(feed) && window == id;
        }

        long interval(int index) {
            // Require both adjacent boundaries. Do not fold missing work into the next bucket.
            if (invalid || feed == null || collecting || ((seen >> index) & 3) != 3) return -1L;
            return times[index + 1] - times[index];
        }

        void reset() {
            collecting = false;
            feed = null;
        }
    }

    // Keep a bounded percentile sample and lifetime totals for the current window.
    static final class Samples {
        static final int CAPACITY = 4096;
        private final long[] values = new long[CAPACITY];
        private int size;
        private int next;
        private long total;
        private long sum;
        private long min = Long.MAX_VALUE;
        private long max = Long.MIN_VALUE;

        void add(long valueNanos) {
            values[next] = valueNanos;
            next = (next + 1) % CAPACITY;
            if (size < CAPACITY) {
                size++;
            }
            total++;
            sum += valueNanos;
            if (valueNanos < min) {
                min = valueNanos;
            }
            if (valueNanos > max) {
                max = valueNanos;
            }
        }

        long sum() {
            return sum;
        }

        long total() {
            return total;
        }

        void clear() {
            size = 0;
            next = 0;
            total = 0;
            sum = 0;
            min = Long.MAX_VALUE;
            max = Long.MIN_VALUE;
        }

        String summary() {
            if (total == 0) {
                return "n=0";
            }
            long[] sorted = Arrays.copyOf(values, size);
            Arrays.sort(sorted);
            return "n=" + total + ",retained=" + size
                    + ",min=" + ms(min)
                    + ",p50=" + ms(percentile(sorted, 0.50D))
                    + ",p95=" + ms(percentile(sorted, 0.95D))
                    + ",p99=" + ms(percentile(sorted, 0.99D))
                    + ",max=" + ms(max)
                    + ",mean=" + fmt((double) sum / total / 1_000_000.0D);
        }

        private static long percentile(long[] sorted, double fraction) {
            int index = (int) Math.ceil(fraction * sorted.length) - 1;
            index = Math.max(0, Math.min(sorted.length - 1, index));
            return sorted[index];
        }
    }
}
