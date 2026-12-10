package dev.stillpoint.camera;

import java.nio.ByteBuffer;

/** Samples the common CameraX ViewPort crop in displayed orientation, including selfie mirroring. */
final class PreviewSampler {
    static final class Frame {
        final int width, height;
        final int[] argb;

        Frame(int width, int height) {
            this.width = width;
            this.height = height;
            this.argb = new int[width * height];
        }

        Frame smaller(int longSide) {
            if (Math.max(width, height) <= longSide) return this;
            Frame dst = sized(width, height, longSide);
            for (int y = 0; y < dst.height; y++) {
                int row = center(y, dst.height, height) * width;
                for (int x = 0; x < dst.width; x++) {
                    dst.argb[y * dst.width + x] = argb[row + center(x, dst.width, width)];
                }
            }
            return dst;
        }
    }

    static final class Plane {
        final ByteBuffer data;
        final int start, last, rowStride, pixelStride;
        Plane(ByteBuffer data, int rowStride, int pixelStride) {
            this.data = data;
            this.start = data.position();
            this.last = data.limit() - 1;
            this.rowStride = rowStride;
            this.pixelStride = pixelStride;
        }
        int at(int x, int y) {
            return data.get(Math.min(last, start + y * rowStride + x * pixelStride)) & 255;
        }
    }

    // Map displayed sample centers directly into the raw camera plane. The CameraX sensor
    // matrices include stream-specific crops, quarter turns and front-facing preview mirroring.
    static Frame sample(int rawW, int rawH, int viewW, int viewH, float[] m, int longSide,
                        Plane luma, Plane cb, Plane cr) {
        Frame out = sized(viewW, viewH, longSide);
        float stepX = (float)viewW / out.width, stepY = (float)viewH / out.height;
        for (int y = 0; y < out.height; y++) {
            float vy = (y + .5f) * stepY;
            for (int x = 0; x < out.width; x++) {
                float vx = (x + .5f) * stepX;
                float bx = m[0] * vx + m[1] * vy + m[2], by = m[3] * vx + m[4] * vy + m[5];
                // Rounding at shared stream boundaries can be subpixel. A truly uncovered area
                // means guidance would refer to a different frame; decline it.
                if (!Float.isFinite(bx) || !Float.isFinite(by) || bx < -1 || by < -1
                        || bx >= rawW + 1 || by >= rawH + 1) return null;
                int sx = Math.min(rawW-1, Math.max(0, (int)bx));
                int sy = Math.min(rawH-1, Math.max(0, (int)by));
                out.argb[y * out.width + x] = rgb(luma.at(sx, sy), cb.at(sx / 2, sy / 2), cr.at(sx / 2, sy / 2));
            }
        }
        return out;
    }

    private static Frame sized(int w, int h, int longSide) {
        float scale = Math.min(1f, longSide / (float) Math.max(w, h));
        return new Frame(Math.max(1, Math.round(w * scale)), Math.max(1, Math.round(h * scale)));
    }

    private static int center(int index, int count, int span) {
        return Math.min(span - 1, (2 * index + 1) * span / (2 * count));
    }

    // Approximate BT.601 limited-range color for inference only. Capture retains the camera's color.
    static int rgb(int y, int u, int v) {
        int l = Math.max(0, y - 16) * 298;
        int b = u - 128, r = v - 128;
        return 0xff000000 | (byteRange((l + 409 * r + 128) >> 8) << 16)
                | (byteRange((l - 100 * b - 208 * r + 128) >> 8) << 8)
                | byteRange((l + 516 * b + 128) >> 8);
    }

    private static int byteRange(int x) { return Math.max(0, Math.min(255, x)); }
}
