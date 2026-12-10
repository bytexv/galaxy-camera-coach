package dev.stillpoint.camera;

import android.content.Context;
import android.graphics.Matrix;
import android.os.SystemClock;

import androidx.camera.core.ImageAnalysis;
import androidx.camera.core.ImageProxy;

import java.util.concurrent.Executor;

/** One instance lives for one bound, fixed-geometry session. The executor serializes frame work. */
final class PreviewAnalyzer implements ImageAnalysis.Analyzer {
    static final class Projection {
        final Matrix viewToSensor;
        final int width, height;
        Projection(Matrix viewToSensor, int width, int height) {
            this.viewToSensor = viewToSensor;
            this.width = width;
            this.height = height;
        }
    }
    interface Sink {
        Projection projection();
        boolean active();
        int heat();
        void result(Coach.Result result);
    }

    private final Context context;
    private final boolean mirror, video;
    private final Sink sink;
    private final Coach coach = new Coach();
    private SubjectDetector detector;
    private long lastFrame = -1, lastSemantic = -1, lastInferenceCost, lastWork;
    private int lastRotation = -1, lastHeat = -1;
    private boolean inferenceFailed;
    private float pinX = -1, pinY = -1;
    private volatile boolean closed;

    PreviewAnalyzer(Context context, boolean mirror, boolean video, Sink sink) {
        this.context = context.getApplicationContext();
        this.mirror = mirror;
        coach.setMirrored(mirror);
        this.video = video;
        this.sink = sink;
    }

    @Override public void analyze(ImageProxy image) {
        long now = SystemClock.elapsedRealtime();
        int heat = sink.heat();
        boolean detect = false;
        PreviewSampler.Frame sampled;
        try {
            if (closed || !sink.active() || heat >= 3) return;
            if (lastFrame >= 0 && now - lastFrame < SamplingCadence.intervalMs(heat, video, lastWork)) return;
            int rotation = image.getImageInfo().getRotationDegrees();
            boolean geometryChanged = rotation != lastRotation || (heat >= 2) != (lastHeat >= 2);
            if (geometryChanged || now - lastFrame > 2500) {
                coach.reset();
                if (detector != null) detector.reset();
                if (geometryChanged) lastSemantic = -1;
            }
            lastHeat = heat;
            lastRotation = rotation;
            lastFrame = now;
            Projection projection = sink.projection();
            if (projection == null || projection.width <= 0 || projection.height <= 0) return;
            Matrix viewToBuffer = new Matrix();
            viewToBuffer.setConcat(image.getImageInfo().getSensorToBufferTransformMatrix(), projection.viewToSensor);
            float[] transform = new float[9];
            viewToBuffer.getValues(transform);
            ImageProxy.PlaneProxy[] planes = image.getPlanes();
            if (planes.length < 3) return;
            detect = !inferenceFailed && SamplingCadence.allowSemantic(heat, video, now, lastSemantic, lastInferenceCost);
            sampled = PreviewSampler.sample(image.getWidth(), image.getHeight(), projection.width, projection.height, transform,
                    detect ? 320 : 96, plane(planes[0]), plane(planes[1]), plane(planes[2]));
        } finally {
            image.close();
        }

        if (closed || !sink.active()) return;
        if (sampled == null) { sink.result(null); return; }
        Coach.Subject subject = null;
        if (detect) {
            lastSemantic = now;
            long before = SystemClock.elapsedRealtime();
            try {
                if (detector == null) {
                    detector = new SubjectDetector(context);
                    if (pinX >= 0) detector.prefer(pinX, pinY);
                }
                if (closed || !sink.active()) return;
                subject = detector.detect(sampled.width, sampled.height, sampled.argb);
            } catch (Exception | LinkageError unavailable) {
                // The geometry coach still works on devices without the bundled inference runtime.
                inferenceFailed = true;
                if (detector != null) detector.close();
                detector = null;
            }
            lastSemantic = SystemClock.elapsedRealtime();
            lastInferenceCost = lastSemantic - before;
        }
        PreviewSampler.Frame frame = sampled.smaller(96);
        if (!detect && detector != null && heat < 2 && !video) {
            subject = detector.track(frame.width, frame.height, frame.argb);
        }
        if (closed || !sink.active()) return;
        Coach.Result result = coach.update(frame.width, frame.height, frame.argb, now, subject);
        long done = SystemClock.elapsedRealtime();
        lastWork = done - now;
        // A slow inference may already describe an old scene. Let the next fresh frame revalidate it.
        if (lastWork <= 650 && sink.active() && !closed) sink.result(result);
    }

    private static PreviewSampler.Plane plane(ImageProxy.PlaneProxy p) {
        return new PreviewSampler.Plane(p.getBuffer(), p.getRowStride(), p.getPixelStride());
    }

    void resetTracking(Executor worker) {
        worker.execute(() -> {
            if (closed) return;
            coach.reset();
            if (detector != null) detector.reset();
            pinX = pinY = -1;
            lastSemantic = -1;
        });
    }

    void pin(float x, float y, Executor worker) {
        worker.execute(() -> {
            if (closed) return;
            pinX = x;
            pinY = y;
            coach.pin(x, y);
            if (detector != null) detector.prefer(x, y);
            lastSemantic = -1;
        });
    }

    void setSensitivity(float value, Executor worker) {
        worker.execute(() -> { if (!closed) coach.setSensitivity(value); });
    }

    void close(Executor worker) {
        closed = true;
        worker.execute(() -> {
            if (detector != null) detector.close();
            detector = null;
        });
    }
}
