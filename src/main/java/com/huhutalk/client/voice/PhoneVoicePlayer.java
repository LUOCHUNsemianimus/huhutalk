package com.huhutalk.client.voice;

import com.huhutalk.common.voice.VoiceMessageRef;
import com.huhutalk.common.voice.VoicePlaybackSession;
import com.huhutalk.phone.IPhonePage;
import com.huhutalk.phone.PhoneOverlay;
import net.minecraft.client.Minecraft;

import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import net.minecraft.network.chat.Component;
import java.util.function.Function;

/**
 * 一个手机聊天页的语音播放器。复用 02a 的纯 Java 状态机，真实解码/Clip 由
 * {@link ClipVoiceBackend} 在后台完成。
 *
 * <p>全局只允许一个 active 玩家语音 scope：新页 toggle 时先 reset 旧页。overlay 隐藏、
 * 当前页不是 owner、相机模式或存在其他 Screen 时 {@link #tickActive()} 立即 reset，
 * 离页后晚到的 future 由状态机关闭且不会发声。</p>
 */
public final class PhoneVoicePlayer {

    private static PhoneVoicePlayer active;

    private final IPhonePage owner;
    private final String maidId;
    private final boolean demoIsolated;
    private final Function<VoiceMessageRef, CompletableFuture<byte[]>> audioSource;
    private final VoicePlaybackSession session;
    private VoiceMessageRef currentRef;

    public PhoneVoicePlayer(IPhonePage owner, String maidId, boolean demoIsolated) {
        this.owner = Objects.requireNonNull(owner, "owner");
        this.maidId = Objects.requireNonNull(maidId, "maidId");
        this.demoIsolated = demoIsolated;
        this.audioSource = ref -> VoiceMessageClient.read(this.maidId, ref);
        this.session = new VoicePlaybackSession(PhoneVoicePlayer::completeOnClient);
    }

    /** 玩家会话使用独立音频来源，不绑定女仆口型。 */
    public PhoneVoicePlayer(IPhonePage owner,
                            Function<VoiceMessageRef, CompletableFuture<byte[]>> audioSource) {
        this.owner = Objects.requireNonNull(owner, "owner");
        this.maidId = null;
        this.demoIsolated = false;
        this.audioSource = Objects.requireNonNull(audioSource, "audioSource");
        this.session = new VoicePlaybackSession(PhoneVoicePlayer::completeOnClient);
    }

    private static void completeOnClient(Runnable command) {
        Minecraft.getInstance().execute(() -> {
            command.run();
            PhoneOverlay.requestRedraw();
        });
    }

    /** 同条点击在播放/暂停/继续间切换；另一条会关闭旧条并加载新条。 */
    public void toggle(VoiceMessageRef ref) {
        toggleInternal(ref, null);
    }

    /**
     * 播放设置页已重组好的预览 MP3，不读写聊天档案/历史，也不另开音频循环。
     * 与聊天语音共用同一个 active scope、取消、解码与 close 流程。
     */
    public void togglePreview(VoiceMessageRef ref, byte[] previewBytes) {
        if (previewBytes == null || previewBytes.length == 0) {
            return;
        }
        toggleInternal(ref, previewBytes.clone());
    }

    private void toggleInternal(VoiceMessageRef ref, byte[] previewBytes) {
        if (ref == null || demoIsolated) return;
        if (VoiceAudioFocus.isCallActive()) {
            var player = Minecraft.getInstance().player;
            if (player != null) {
                player.displayClientMessage(Component.translatable("gui.huhutalk.chat.voice_play_in_call"), true);
            }
            return;
        }
        PhoneVoicePlayer previous = active;
        if (previous != null && previous != this) {
            previous.reset();
        }
        active = this;
        currentRef = ref;
        // 切歌/暂停/取消前先撤销旧口型源；只有下一次 tick 观测到真实 PLAYING 才重新发布。
        MaidLipSyncManager.clear(this);
        String key = key(ref);
        if (previewBytes == null) {
            session.toggle(key, ignored -> open(ref));
        } else {
            session.toggle(key, ignored -> openBytes(previewBytes));
        }
    }

    public void reset() {
        MaidLipSyncManager.clear(this);
        session.reset();
        currentRef = null;
        if (active == this) {
            active = null;
        }
    }

    public VoicePlaybackSession.State stateFor(VoiceMessageRef ref) {
        if (ref == null || currentRef == null || !ref.equals(currentRef)) {
            return VoicePlaybackSession.State.IDLE;
        }
        return session.stateFor(key(ref));
    }

    public long positionMillis() {
        return session.positionMillis();
    }

    /** 每客户端 tick：离开有效页面立即 reset，否则推进状态机。 */
    public static void tickActive() {
        PhoneVoicePlayer player = active;
        if (player == null) {
            return;
        }
        Minecraft minecraft = Minecraft.getInstance();
        if (!PhoneOverlay.isVisible()
                || PhoneOverlay.isCameraMode()
                || PhoneOverlay.getCurrentPage() != player.owner
                || (minecraft != null && minecraft.screen != null)) {
            player.reset();
            return;
        }
        VoicePlaybackSession.State previous = player.session.state();
        VoicePlaybackSession.State state = player.session.tick();
        if (state != previous) PhoneOverlay.requestRedraw();
        if (state == VoicePlaybackSession.State.PLAYING && player.maidId != null) {
            // 只发布当前真实播放源；暂停/失败/自然结束的下一 tick 会立即 clear。
            MaidLipSyncManager.publish(player, player.maidId,
                    player.session.levelDbfs(), player.positionMillis());
        } else {
            MaidLipSyncManager.clear(player);
        }
        if (state == VoicePlaybackSession.State.IDLE) {
            player.currentRef = null;
            if (active == player) {
                active = null;
            }
        }
    }

    /** 登出/换世界：先摘掉静态引用，再释放当前播放器，避免回调重入。 */
    public static void resetAll() {
        PhoneVoicePlayer player = active;
        active = null;
        if (player != null) {
            player.reset();
        }
    }

    /**
     * 自己创建输出 future：session 取消它时同步取消读取 future；解码任务在打开 Clip 后
     * 若发现 future 已取消，会立即 close。worker 开始前 future 已完成则直接不工作。
     */
    private CompletableFuture<VoicePlaybackSession.AudioHandle> open(VoiceMessageRef ref) {
        return openSource(audioSource.apply(ref));
    }

    /** 已持有的本地预览 bytes 与聊天 READ 共用同一条取消/解码/close 流程。 */
    private CompletableFuture<VoicePlaybackSession.AudioHandle> openBytes(byte[] previewBytes) {
        return openSource(CompletableFuture.completedFuture(previewBytes));
    }

    private CompletableFuture<VoicePlaybackSession.AudioHandle> openSource(
            CompletableFuture<byte[]> bytes) {
        CompletableFuture<VoicePlaybackSession.AudioHandle> output = new CompletableFuture<>();
        output.whenComplete((handle, failure) -> {
            if (output.isCancelled()) {
                bytes.cancel(true);
            }
        });
        float gain = ClipVoiceBackend.currentGain();
        bytes.whenComplete((audio, failure) -> {
            if (output.isDone()) {
                return;
            }
            if (failure != null) {
                output.completeExceptionally(failure);
                return;
            }
            if (audio == null || audio.length == 0) {
                output.completeExceptionally(new IllegalStateException("voice audio is empty"));
                return;
            }
            ClipVoiceBackend.openAsync(audio, gain, output);
        });
        return output;
    }

    private static String key(VoiceMessageRef ref) {
        return ref.serverWorldId() + "|" + ref.messageId() + "|" + ref.contentHash();
    }
}
