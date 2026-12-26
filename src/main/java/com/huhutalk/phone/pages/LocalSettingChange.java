package com.huhutalk.phone.pages;

import com.huhutalk.client.settings.HuhuTalkClientSettings;
import java.util.Objects;

/** A single, page-owned proposal. No network, credentials, model history or persistent undo log. */
final class LocalSettingChange {
    enum State { OFFER, APPLIED, CANCELLED, UNDONE, EXPIRED, CLOSED, UNKNOWN, SAME }

    private static final long WINDOW = 90_000_000_000L;
    final SettingsGuide item;
    private java.util.function.BooleanSupplier booleanRead;
    private java.util.function.Consumer<Boolean> booleanWrite;

    LocalSettingChange(java.util.function.BooleanSupplier read, java.util.function.Consumer<Boolean> write, boolean desired) {
        item = null;
        booleanRead = read;
        booleanWrite = write;
        before = read.getAsBoolean() ? 1 : 0;
        target = desired ? 1 : 0;
        original = before;
        state = before == target ? State.SAME : State.OFFER;
        deadline = Long.MAX_VALUE;
    }

    boolean confirm(long now) { return commit(false, now); }
    boolean undo(long now) { return commit(true, now); }
    final int before, target;
    private final Number original;
    private State state;
    private long deadline, undoFrom;

    static boolean eligible(SettingsGuide.Request request) {
        if (request == null || request.budget() != null || request.preset() != null
                || request.value() == null || !request.item().valid(request.value()))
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
        if (current == null) return null;
        var change = new LocalSettingChange(request.item(), current, request.value());
        return change.canRestore() ? change : null;
    }

    private boolean canRestore() {
        return switch (item) {
            case LIGHT -> Float.compare(original.floatValue(), 0f) >= 0 && original.floatValue() <= 1f;
            case SIZE -> original.floatValue() >= .5f && original.floatValue() <= 1f;
            case TYPING -> original.longValue() >= 50;
            case MAX -> original.longValue() >= 100;
            case FONT -> item.valid(before) && Float.compare(original.floatValue(), before / 100f) == 0;
            default -> item.valid(before);
        };
    }

    String originalLabel() {
        return switch (item) {
            case TYPING, MAX -> original.longValue() + " ms";
            default -> item.format(before);
        };
    }

    private LocalSettingChange(SettingsGuide item, int before, int target) {
        this.item = item;
        this.before = before;
        this.target = target;
        original = snapshot();
        state = Objects.equals(original, desired()) ? State.SAME : State.OFFER;
        deadline = System.nanoTime() + WINDOW;
    }

    // Sliders can have more precision than the displayed integer percentage.
    private Number snapshot() {
        if (booleanRead != null) return booleanRead.getAsBoolean() ? 1 : 0;
        return switch (item) {
            case LIGHT -> HuhuTalkClientSettings.getScreenBrightness();
            case SIZE -> HuhuTalkClientSettings.getPhoneSize();
            case FONT -> HuhuTalkClientSettings.getUiFontScale();
            case TYPING -> HuhuTalkClientSettings.getCharTypingMs();
            case MAX -> HuhuTalkClientSettings.getMaxTypingMs();
            default -> item.read();
        };
    }

    private Number desired() {
        if (item == SettingsGuide.LIGHT || item == SettingsGuide.SIZE || item == SettingsGuide.FONT)
            return target / 100f;
        if (item == SettingsGuide.TYPING || item == SettingsGuide.MAX) return Long.valueOf(target);
        return Integer.valueOf(target);
    }

    void invalidate() {
        if (state == State.OFFER) state = State.EXPIRED;
        else if (state == State.APPLIED) state = State.CLOSED;
    }

    State state() { return state(System.nanoTime()); }

    private State state(long now) {
        if (state == State.OFFER || state == State.APPLIED) {
            Number expected = state == State.OFFER ? original : desired();
            if ((deadline != Long.MAX_VALUE && now - deadline >= 0) || !Objects.equals(snapshot(),expected)) invalidate();
        }
        return state;
    }

    void cancel() {
        if (state() == State.OFFER) state = State.CANCELLED;
    }

    void commit(boolean undo) { commit(undo, System.nanoTime()); }

    private boolean commit(boolean undo, long now) {
        if (state(now) != (undo ? State.APPLIED : State.OFFER)) return false;
        if (undo && now - undoFrom < 0) return false;
        // Consume the action before invoking settings callbacks, including on failed readback.
        state = State.UNKNOWN;
        if (booleanWrite != null) booleanWrite.accept((undo ? before : target) == 1);
        else if (undo && item == SettingsGuide.LIGHT) HuhuTalkClientSettings.setScreenBrightness(original.floatValue());
        else if (undo && item == SettingsGuide.SIZE) HuhuTalkClientSettings.setPhoneSize(original.floatValue());
        else if (undo && item == SettingsGuide.TYPING) HuhuTalkClientSettings.setCharTypingMs(original.longValue());
        else if (undo && item == SettingsGuide.MAX) HuhuTalkClientSettings.setMaxTypingMs(original.longValue());
        else item.apply(undo ? before : target);
        if (!Objects.equals(snapshot(),undo ? original : desired())) return false;
        state = undo ? State.UNDONE : State.APPLIED;
        deadline = now + WINDOW;
        undoFrom = booleanWrite == null ? now + 500_000_000L : now;
        return true;
    }
}
