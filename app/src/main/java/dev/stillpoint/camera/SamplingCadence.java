package dev.stillpoint.camera;

/** Android thermal levels: moderate=2, severe=3. All times are monotonic milliseconds. */
final class SamplingCadence {
    static long intervalMs(int heat, boolean video, long lastWorkMs) {
        if (heat >= 3) return Long.MAX_VALUE;
        long normal = video ? 480 : 220;
        if (heat >= 2) normal = Math.max(normal, 720);
        // When analysis is slow, spend most of the time between samples off CPU.
        return Math.max(normal, Math.min(1600, lastWorkMs * 3));
    }

    static boolean allowSemantic(int heat, boolean video, long now, long last, long lastInferenceMs) {
        long interval = Math.max(1600, Math.min(7000, lastInferenceMs * 10));
        return !video && heat < 2 && (last < 0 || now - last >= interval);
    }
}
