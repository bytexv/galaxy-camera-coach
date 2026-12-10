package dev.stillpoint.camera;

import org.junit.Test;
import static org.junit.Assert.*;

public class LooksTest {
    private static final float[] IDENTITY = {
            1, 0, 0, 0, 0, 0, 1, 0, 0, 0,
            0, 0, 1, 0, 0, 0, 0, 0, 1, 0
    };

    @Test public void zeroOrUnknownLookIsUnchanged() {
        for (String name : Looks.NAMES) {
            assertArrayEquals(IDENTITY, Looks.matrix(name, 0), 0f);
            assertArrayEquals(IDENTITY, Looks.matrix(name, -3), 0f);
        }
        assertArrayEquals(IDENTITY, Looks.matrix(null, 75), 0f);
        assertArrayEquals(IDENTITY, Looks.matrix("Original", 100), 0f);
    }

    @Test public void intensityInterpolatesEachCoefficientAndPreservesAlpha() {
        for (String name : Looks.NAMES) {
            float[] full = Looks.matrix(name, 100);
            float[] half = Looks.matrix(name, 50);
            assertArrayEquals(full, Looks.matrix(name, 101), 0f);
            for (int i = 0; i < full.length; i++) {
                assertEquals((IDENTITY[i] + full[i]) / 2, half[i], .00001f);
                if (i >= 15) assertEquals(IDENTITY[i], full[i], 0f);
            }
        }
    }

    @Test public void fullMonoOutputsEqualRgbForColoredInput() {
        float[] m = Looks.matrix("Mono", 100);
        int[] patch = {60, 211, 93};
        float[] output = new float[3];
        for (int c = 0; c < 3; c++) {
            int row = c * 5;
            output[c] = patch[0] * m[row] + patch[1] * m[row+1] + patch[2] * m[row+2] + m[row+4];
        }
        assertEquals(output[0], output[1], .001f);
        assertEquals(output[0], output[2], .001f);
    }

    @Test public void everyNonOriginalLookActuallyChangesPixels() {
        for (int i = 1; i < Looks.NAMES.length; i++) {
            float[] full = Looks.matrix(Looks.NAMES[i], 100);
            float red = 64 * full[0] + 104 * full[1] + 198 * full[2] + full[4];
            float blue = 64 * full[10] + 104 * full[11] + 198 * full[12] + full[14];
            assertTrue(Looks.NAMES[i], Math.abs(red - 64) + Math.abs(blue - 198) > 1);
        }
    }
}
