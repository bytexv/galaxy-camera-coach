package dev.stillpoint.camera;

import android.graphics.ColorMatrixColorFilter;

/** The same RGB transform is applied to both the preview and the exported pixels. */
public final class Looks {
    public static final String[] NAMES = {
            "Original", "Moody", "Warm film", "Editorial", "Night color", "Soft portrait", "Mono"
    };
    private static final float[] IDENTITY = {
            1, 0, 0, 0, 0,
            0, 1, 0, 0, 0,
            0, 0, 1, 0, 0,
            0, 0, 0, 1, 0
    };
    // Each preset starts with Rec.709 luma saturation, followed by channel gains and offsets.
    // Moody cools shadows, film warms mids with lifted blacks, night separates reds and blues.
    private static final float[][] GRADES = {
            {1, 1, 1, 1, 0, 0, 0},
            {.70f, 1.02f, 1.06f, 1.12f, -16, -14, -8},
            {.79f, 1.04f, .96f, .87f, 10, 9, 12},
            {.89f, 1.11f, 1.10f, 1.08f, -10, -9, -7},
            {1.15f, 1.08f, .96f, 1.11f, -8, -6, -1},
            {.88f, .99f, .94f, .92f, 9, 11, 11},
            {0, 1.14f, 1.14f, 1.14f, -12, -12, -12}
    };
    private static final float[] LUMA = {.2126f, .7152f, .0722f};

    private Looks() {}

    public static int indexOf(String name) {
        for (int i = 0; i < NAMES.length; i++) {
            if (NAMES[i].equalsIgnoreCase(name)) return i;
        }
        return 0;
    }

    public static ColorMatrixColorFilter filter(String name, int intensityPercent) {
        if (indexOf(name) == 0 || intensityPercent <= 0) return null;
        return new ColorMatrixColorFilter(matrix(name, intensityPercent));
    }

    static float[] matrix(String name, int intensityPercent) {
        float blend = Math.min(100, Math.max(0, intensityPercent)) / 100f;
        float[] grade = GRADES[indexOf(name)];
        float[] matrix = IDENTITY.clone();
        for (int channel = 0; channel < 3; channel++) {
            int row = channel * 5;
            for (int input = 0; input < 3; input++) {
                float saturated = (1 - grade[0]) * LUMA[input];
                if (channel == input) saturated += grade[0];
                float endpoint = saturated * grade[channel + 1];
                matrix[row + input] += blend * (endpoint - matrix[row + input]);
            }
            matrix[row + 4] = grade[channel + 4] * blend;
        }
        return matrix;
    }
}
