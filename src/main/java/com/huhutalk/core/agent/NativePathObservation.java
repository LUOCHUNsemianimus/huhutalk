package com.huhutalk.core.agent;

/** Per-navigation state for observing completed native recomputations. */
public final class NativePathObservation<T> {
    public enum Source { RECOMPUTE, DISTANCE_STUCK, NODE_TIMEOUT }
    public record Evidence<T>(T oldPath, T newPath, long tick, long sequence, Source source, long writesBefore) {}
    public record Recompute<T>(T oldPath, long sequence, boolean nested, long writesBefore, long stopsBefore,
                               long nativeWritesBefore, Evidence<T> previous) {}

    private long sequence;
    private long writes;
    private long stops;
    private long nativeWrites;
    private boolean recomputing;
    private Evidence<T> evidence;

    public void invalidate() {
        sequence++;
        evidence = null;
    }

    public void moveToHead() {
        writes++;
        invalidate();
    }

    public void stopHead() {
        writes++;
        stops++;
        invalidate();
    }

    public long writes() { return writes; }

    public void recomputePathWrite() { nativeWrites++; }

    public Recompute<T> begin(T oldPath) {
        Evidence<T> previous = evidence;
        invalidate();
        Recompute<T> scope = new Recompute<>(oldPath, sequence, recomputing, writes, stops, nativeWrites, previous);
        recomputing = true;
        return scope;
    }

    public void complete(Recompute<T> scope, T newPath, long tick) {
        if (!scope.nested() && sequence == scope.sequence() && writes == scope.writesBefore()) {
            long count = nativeWrites - scope.nativeWritesBefore();
            if (count == 2 && scope.oldPath() != null && scope.oldPath() != newPath) {
                evidence = new Evidence<>(scope.oldPath(), newPath, tick, sequence, Source.RECOMPUTE, scope.writesBefore());
            } else if (count == 0 && scope.oldPath() == newPath && scope.previous() != null
                    && scope.previous().newPath() == newPath) {
                evidence = scope.previous();
            }
        }
    }

    public void completeStop(Recompute<T> scope, T newPath, long tick, Source source) {
        if (!scope.nested() && sequence == scope.sequence() + 1
                && writes == scope.writesBefore() + 1 && stops == scope.stopsBefore() + 1
                && nativeWrites == scope.nativeWritesBefore()
                && scope.oldPath() != null && newPath == null) {
            evidence = new Evidence<>(scope.oldPath(), null, tick, sequence, source, scope.writesBefore());
        }
    }

    public void end(Recompute<T> scope) {
        recomputing = scope.nested();
    }

    public Evidence<T> current(T currentPath, long tick) {
        if (evidence == null || evidence.newPath() != currentPath
                || (tick != evidence.tick() && tick - 1 != evidence.tick())) {
            return null;
        }
        return evidence;
    }
}
