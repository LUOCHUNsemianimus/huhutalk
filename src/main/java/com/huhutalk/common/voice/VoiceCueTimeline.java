package com.huhutalk.common.voice;

import java.util.ArrayList;
import java.util.List;

/** Maps text offsets to a decoded audio clock, snapping nearby boundaries to quiet valleys. */
public final class VoiceCueTimeline {
    public record Timed(VoiceExpression.Visual action, long startMillis, long endMillis, int index) {}
    private final List<Timed> cues;
    public VoiceCueTimeline(List<VoiceCallCues.Cue> input, int length, PcmEnvelope envelope) {
        List<Timed> result = new ArrayList<>();
        int n = envelope.windowCount();
        float peak = PcmEnvelope.SILENCE_DBFS;
        for (int i = 0; i < n; i++) peak = Math.max(peak, envelope.dbfsAtWindow(i));
        float voice = Math.max(-75f, peak - 25f);
        int first = 0, last = n - 1;
        while (first < n - 1 && envelope.dbfsAtWindow(first) < voice) first++;
        while (last > first && envelope.dbfsAtWindow(last) < voice) last--;
        long begin = first * 20L, end = Math.min(envelope.durationMillis(), (last + 1L) * 20L);
        for (int i = 0; i < input.size(); i++) {
            var cue = input.get(i);
            long a = boundary(cue.start(), length, envelope, begin, end, peak);
            long b = boundary(cue.end(), length, envelope, begin, end, peak);
            if (cue.action() == VoiceExpression.Visual.WAVE && cue.start() >= Math.max(0, length - 1)) {
                long previous = begin;
                for (var other : input) {
                    if (other.start() < cue.start())
                        previous = Math.max(previous, boundary(other.start(), length, envelope, begin, end, peak));
                }
                a = Math.max(previous, Math.min(a, envelope.durationMillis() - 850L));
            }
            result.add(new Timed(cue.action(), a, Math.max(a, b), i));
        }
        cues = List.copyOf(result);
    }
    private static long boundary(int offset, int length, PcmEnvelope e, long begin, long end, float peak) {
        if (offset <= 0) return begin;
        if (offset >= length) return end;
        long estimate = begin + Math.round((end - begin) * (offset / (double) Math.max(1, length)));
        long radius = Math.min(900L, Math.max(200L, (end - begin) / 7));
        int lo = (int) (Math.max(begin + 100, estimate - radius) / 20);
        int hi = (int) (Math.min(end - 100, estimate + radius) / 20);
        int best = -1; long distance = Long.MAX_VALUE;
        float threshold = Math.max(-75f, peak - 18f);
        for (int i = Math.max(1, lo); i <= hi && i < e.windowCount() - 1;) {
            if (e.dbfsAtWindow(i) > threshold) { i++; continue; }
            int start = i;
            while (i < e.windowCount() - 1 && e.dbfsAtWindow(i) <= threshold) i++;
            // A brief dip inside a sound is not enough evidence of a phrase boundary.
            if (i - start < 4) continue;
            int candidate = Math.max(start, Math.min(i - 1, (int) (estimate / 20)));
            long d = Math.abs(candidate * 20L - estimate);
            if (d < distance) { best = candidate; distance = d; }
        }
        return best < 0 ? estimate : best * 20L;
    }
    public List<Timed> cues() { return cues; }

    /** The latest gesture supersedes earlier gestures even after it expires. */
    public Timed gestureAt(long positionMillis) {
        Timed latest = null;
        for (Timed cue : cues) {
            if (cue.action().isGesture() && cue.startMillis() <= positionMillis
                    && (latest == null || cue.startMillis() > latest.startMillis())) latest = cue;
        }
        return latest != null && positionMillis - latest.startMillis() < 2600 ? latest : null;
    }
}
