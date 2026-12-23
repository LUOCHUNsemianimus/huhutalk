package com.huhutalk.phone.pages;

import com.huhutalk.client.settings.HuhuTalkClientSettings;
import java.util.Objects;

/** A single, page-owned proposal. No network, credentials, model history or persistent undo log. */
final class LocalSettingChange {
    enum State { OFFER, APPLIED, CANCELLED, UNDONE, EXPIRED, CLOSED, UNKNOWN, SAME }

    private static final long WINDOW = 90_000_000_000L;
    final SettingsGuide item;
    final int before, target;
    private final Number original;
    private State state;
    private long deadline, undoFrom;

    static boolean eligible(SettingsGuide.Request request) {
        if (request.budget() != null || request.value() == null || !request.item().valid(request.value()))
            return false;
        // Positive list only. Some toggles also push to the server or change capture permissions.
        return switch (request.item()) {
            case DND, WHISPER, IMMERSIVE, MESSAGE, UI, INK, FAST, FPS, GROUPFPS,
                    PP, PM, GP, GM, FONT, LIGHT, SIZE, MAX, TYPING -> true;
            default -> false;
        };
    }

    static LocalSettingChange offer(SettingsGuide.Request request) {
        if (!eligible(request)) return null;
        Integer current = request.item().read();
        if (current == null || !request.item().valid(current)) return null;
        return new LocalSettingChange(request.item(),current,request.value());
    }

    private LocalSettingChange(SettingsGuide item, int before, int target) {
        this.item = item;
        this.before = before;
        this.target = target;
        original = snapshot();
        state = before == target ? State.SAME : State.OFFER;
        deadline = System.nanoTime() + WINDOW;
    }

    // Sliders can have more precision than the displayed integer percentage.
    private Number snapshot() {
        return switch (item) {
            case LIGHT -> HuhuTalkClientSettings.getScreenBrightness();
            case SIZE -> HuhuTalkClientSettings.getPhoneSize();
            default -> item.read();
        };
    }

    private Number desired() {
        if (item == SettingsGuide.LIGHT || item == SettingsGuide.SIZE) return target / 100f;
        return target;
    }

    void invalidate() {
        if (state == State.OFFER) state = State.EXPIRED;
        else if (state == State.APPLIED) state = State.CLOSED;
    }

    State state() {
        if (state == State.OFFER || state == State.APPLIED) {
            Number expected = state == State.OFFER ? original : desired();
            if (System.nanoTime() - deadline >= 0 || !Objects.equals(snapshot(),expected)) invalidate();
        }
        return state;
    }

    void cancel() {
        if (state() == State.OFFER) state = State.CANCELLED;
    }

    void commit(boolean undo) {
        if (state() != (undo ? State.APPLIED : State.OFFER)) return;
        if (undo && System.nanoTime() - undoFrom < 0) return;
        // Consume the action before invoking settings callbacks, including on failed readback.
        state = State.UNKNOWN;
        if (undo && item == SettingsGuide.LIGHT) HuhuTalkClientSettings.setScreenBrightness(original.floatValue());
        else if (undo && item == SettingsGuide.SIZE) HuhuTalkClientSettings.setPhoneSize(original.floatValue());
        else item.apply(undo ? before : target);
        if (!Objects.equals(snapshot(),undo ? original : desired())) return;
        state = undo ? State.UNDONE : State.APPLIED;
        long now = System.nanoTime();
        deadline = now + WINDOW;
        undoFrom = now + 500_000_000L;
    }
}
