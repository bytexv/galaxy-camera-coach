package dev.stillpoint.camera;

import org.junit.Test;
import static org.junit.Assert.*;
import java.nio.ByteBuffer;
import java.util.Arrays;

public class PreviewSamplerTest {
    private static PreviewSampler.Plane plane(byte[] bytes, int row, int pixel, int offset) {
        ByteBuffer buf = ByteBuffer.wrap(bytes);
        buf.position(offset);
        return new PreviewSampler.Plane(buf, row, pixel);
    }

    // Cropped 3x2 tile begins at (1,1) in a 5x4 camera frame. Planes have separate nonzero
    // offsets, row padding and interleaved chroma. Corners all have distinct values.
    private static PreviewSampler.Frame tile(int rotation, boolean selfie) {
        byte[] bytes = new byte[40];
        int base = 2, stride = 8;
        for (int y = 0; y < 2; y++) for (int x = 0; x < 3; x++)
            bytes[base + (y + 1) * stride + x + 1] = (byte)(35 + 20 * (3 * y + x));
        byte[] chroma = new byte[22];
        Arrays.fill(chroma, (byte)128);
        int w = rotation % 180 == 0 ? 3 : 2, h = rotation % 180 == 0 ? 2 : 3;
        float[] m;
        switch (rotation) {
            case 0:   m = new float[]{1,0,1,0,1,1}; break;
            case 90:  m = new float[]{0,1,1,-1,0,3}; break;
            case 180: m = new float[]{-1,0,4,0,-1,3}; break;
            default:  m = new float[]{0,-1,4,1,0,1};
        }
        if (selfie) {
            m[2] += w*m[0]; m[5] += w*m[3];
            m[0] *= -1; m[3] *= -1;
        }
        return PreviewSampler.sample(5,4,w,h,m,3,
                plane(bytes, stride, 1, base), plane(chroma, 8, 2, 1), plane(chroma, 8, 2, 2));
    }

    private static void assertTile(int rotation, boolean mirror, int... expected) {
        PreviewSampler.Frame f = tile(rotation, mirror);
        assertEquals(rotation % 180 == 0 ? 3 : 2, f.width);
        assertEquals(rotation % 180 == 0 ? 2 : 3, f.height);
        for (int i = 0; i < expected.length; i++)
            assertEquals("pixel " + i, PreviewSampler.rgb(35 + 20 * expected[i],128,128), f.argb[i]);
    }

    @Test public void cropAndQuarterTurnsKeepCornersInPreviewSpace() {
        assertTile(0, false, 0,1,2,3,4,5);
        assertTile(90, false, 3,0,4,1,5,2);
        assertTile(180, false, 5,4,3,2,1,0);
        assertTile(270, false, 2,5,1,4,0,3);
    }

    @Test public void selfieMirrorsAfterRotation() {
        assertTile(0,true,2,1,0,5,4,3);
        assertTile(90,true,0,3,1,4,2,5);
        assertTile(180,true,3,4,5,0,1,2);
        assertTile(270,true,5,2,4,1,3,0);
    }

    @Test public void subsamplingPreservesAspectAndTheLocationOfAColorPatch() {
        PreviewSampler.Frame src = new PreviewSampler.Frame(180,320);
        for (int y = 60; y < 120; y++)
            for (int x = 100; x < 140; x++) src.argb[y * src.width + x] = 0xffff0000;
        PreviewSampler.Frame thumb = src.smaller(96);
        assertEquals(54, thumb.width);
        assertEquals(96, thumb.height);
        assertEquals(0xffff0000, thumb.argb[26 * 54 + 35]);
        assertEquals(0, thumb.argb[26 * 54 + 10]);
    }

    @Test public void chromaPlanesHonorIndependentOffsetsAndPixelStrides() {
        byte[] y = {100,100,100,100};
        byte[] chroma = {(byte)80,(byte)220,0,0,(byte)200,(byte)90};
        PreviewSampler.Frame f = PreviewSampler.sample(4,1,4,1,new float[]{1,0,0,0,1,0},16,
                plane(y,4,1,0), plane(chroma,8,4,0), plane(chroma,8,4,1));
        assertEquals(PreviewSampler.rgb(100,80,220),f.argb[0]);
        assertEquals(PreviewSampler.rgb(100,200,90),f.argb[3]);
    }

    @Test public void thermalAndProcessingBudgetsRestrictInference() {
        assertEquals(220, SamplingCadence.intervalMs(0,false,25));
        assertTrue(SamplingCadence.intervalMs(0,true,25) > SamplingCadence.intervalMs(0,false,25));
        assertTrue(SamplingCadence.intervalMs(2,false,25) > SamplingCadence.intervalMs(0,false,25));
        assertEquals(Long.MAX_VALUE, SamplingCadence.intervalMs(3,false,25));
        assertTrue(SamplingCadence.intervalMs(0,false,350) >= 1000);
        assertFalse(SamplingCadence.allowSemantic(2,false,2000,-1,0));
        assertFalse(SamplingCadence.allowSemantic(0,true,2000,-1,0));
        assertFalse(SamplingCadence.allowSemantic(0,false,2000,1200,20));
        assertTrue(SamplingCadence.allowSemantic(0,false,3000,1200,20));
        assertFalse(SamplingCadence.allowSemantic(0,false,3000,1200,450));
    }
}
