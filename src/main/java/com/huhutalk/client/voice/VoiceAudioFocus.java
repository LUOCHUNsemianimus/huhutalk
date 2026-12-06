package com.huhutalk.client.voice;

/**
 * 实时语音通话的全局音频焦点。
 *
 * <p>只表示“客户端当前有一通已接通的 call 占用麦克风/播放通道”，不依赖页面是否打开。
 * 普通手机语音、语音预览、语音输入在焦点被占用时必须拒绝；call 态由
 * {@link VoiceCallClient} 在服务端 STATE 真正接通后获取，在结束/断线时释放。</p>
 */
public final class VoiceAudioFocus {

    private static volatile boolean callActive;
    private static volatile boolean playerCallActive;
    private static volatile boolean groupVideoActive;

    private VoiceAudioFocus() {
    }

    public static boolean isCallActive() {
        return callActive || playerCallActive || groupVideoActive;
    }

    static void setGroupVideoActive(boolean active) { groupVideoActive = active; }

    static void acquire() {
        callActive = true;
    }

    static void acquirePlayer() { playerCallActive = true; }

    static void releasePlayer() { playerCallActive = false; }

    static void release() {
        callActive = false;
    }
}
