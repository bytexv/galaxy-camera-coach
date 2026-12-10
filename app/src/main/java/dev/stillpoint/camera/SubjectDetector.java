package dev.stillpoint.camera;

import android.content.Context;
import android.content.res.AssetFileDescriptor;
import android.os.SystemClock;

import org.tensorflow.lite.Interpreter;

import java.io.FileInputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.channels.FileChannel;
import java.util.HashMap;
import java.util.Map;

/** CPU-only object detection on occasional preview samples. No capture buffers enter this class. */
final class SubjectDetector implements AutoCloseable {
    private static final int SIZE = 320;
    private final Interpreter model;
    private final ByteBuffer input = ByteBuffer.allocateDirect(SIZE * SIZE * 3).order(ByteOrder.nativeOrder());
    private final SubjectTrack tracker = new SubjectTrack();
    private final float[][][] locations;
    private final float[][] classes, scores;
    private final float[] count = new float[1];
    private final Map<Integer, Object> outputs = new HashMap<>();
    private final Object[] inputs = { input };
    private long tapTime = -10000;
    private float tapX, tapY;

    SubjectDetector(Context context) throws IOException {
        try (AssetFileDescriptor fd = context.getAssets().openFd("efficientdet-lite0.tflite");
             FileInputStream in = new FileInputStream(fd.getFileDescriptor())) {
            ByteBuffer weights = in.getChannel().map(FileChannel.MapMode.READ_ONLY,
                    fd.getStartOffset(), fd.getDeclaredLength());
            model = new Interpreter(weights, new Interpreter.Options().setUseXNNPACK(false).setUseNNAPI(false).setNumThreads(2));
        }
        model.allocateTensors();
        int[] boxes = model.getOutputTensor(0).shape();
        if (boxes.length != 3 || boxes[0] != 1 || boxes[2] != 4 || boxes[1] < 1 || boxes[1] > 200) {
            model.close();
            throw new IOException("Unexpected object detector format");
        }
        locations = new float[1][boxes[1]][4];
        classes = new float[1][boxes[1]];
        scores = new float[1][boxes[1]];
        outputs.put(0, locations);
        outputs.put(1, classes);
        outputs.put(2, scores);
        outputs.put(3, count);
    }

    void prefer(float x, float y) {
        tapX = x;
        tapY = y;
        tapTime = SystemClock.elapsedRealtime();
        tracker.clear();
    }

    Coach.Subject detect(int w, int h, int[] rgb) {
        float scale = Math.min((float) SIZE / w, (float) SIZE / h);
        int drawW = Math.max(1, Math.round(w * scale));
        int drawH = Math.max(1, Math.round(h * scale));
        int dx = (SIZE - drawW) / 2, dy = (SIZE - drawH) / 2;
        input.rewind();
        for (int y = 0; y < SIZE; y++) {
            int sy = Math.min(h - 1, Math.max(0, (y - dy) * h / drawH)) * w;
            for (int x = 0; x < SIZE; x++) {
                int c = 0x7f7f7f;
                if (x >= dx && x < dx + drawW && y >= dy && y < dy + drawH) {
                    c = rgb[sy + (x - dx) * w / drawW];
                }
                input.put((byte) (c >> 16)).put((byte) (c >> 8)).put((byte) c);
            }
        }
        input.rewind();
        model.runForMultipleInputsOutputs(inputs, outputs);
        long now = SystemClock.elapsedRealtime();
        boolean pin = now - tapTime < 2400;
        Coach.Subject best = null;
        float first = 0, runnerUp = 0;
        for (int i = 0; i < Math.min(count[0], locations[0].length); i++) {
            float score = scores[0][i];
            String scene = category((int) classes[0][i]);
            if (scene == null || score < .48f) continue;
            float[] b = locations[0][i];
            float l = clamp((b[1] * SIZE - dx) / drawW);
            float t = clamp((b[0] * SIZE - dy) / drawH);
            float r = clamp((b[3] * SIZE - dx) / drawW);
            float bottom = clamp((b[2] * SIZE - dy) / drawH);
            float area = (r - l) * (bottom - t);
            if (r <= l || bottom <= t || area < .009f || area > .93f) continue;
            if (pin && (tapX < l || tapX > r || tapY < t || tapY > bottom)) continue;
            float rank = score * (.45f + Math.min(.55f, (float) Math.sqrt(area)));
            if (rank > first) {
                runnerUp = first;
                first = rank;
                best = new Coach.Subject(scene, l, t, r, bottom);
            } else {
                runnerUp = Math.max(runnerUp, rank);
            }
        }
        if (!pin && runnerUp > first * .82f) best = null;
        tracker.start(best, w, h, rgb, now);
        return best;
    }

    Coach.Subject track(int w, int h, int[] pixels) {
        return tracker.follow(w, h, pixels, SystemClock.elapsedRealtime());
    }

    // Zero-based categories from the model's embedded 90-slot COCO labelmap.txt.
    static String category(int id) {
        if (id == 0) return "Portrait";
        if (id == 2 || id == 7) return "Cars";
        if (id >= 15 && id <= 24) return "Animals";
        if (id >= 51 && id <= 60) return "Food";
        return null;
    }

    private static float clamp(float value) { return Math.max(0f, Math.min(1f, value)); }

    void reset() {
        tracker.clear();
        tapTime = -10000;
    }

    @Override public void close() { model.close(); }
}
