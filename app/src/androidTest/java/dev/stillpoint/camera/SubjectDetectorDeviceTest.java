package dev.stillpoint.camera;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import org.junit.Assume;
import org.junit.Test;
import org.junit.runner.RunWith;
import java.io.File;
import static org.junit.Assert.*;

@RunWith(AndroidJUnit4.class)
public class SubjectDetectorDeviceTest {
    @Test public void bundledModelRunsOnCpuAndRejectsBlank() throws Exception {
        Context ctx = InstrumentationRegistry.getInstrumentation().getTargetContext();
        try (SubjectDetector detector = new SubjectDetector(ctx)) {
            assertNull(detector.detect(96,128,new int[96*128]));
        }
    }

    // Optional local positive-control photograph, never bundled with the app or test suite.
    @Test public void detectsRealCatWhenFixtureProvided() throws Exception {
        Context ctx = InstrumentationRegistry.getInstrumentation().getTargetContext();
        File fixture = new File(ctx.getExternalFilesDir(null), "animal-fixture.jpg");
        Assume.assumeTrue(fixture.isFile());
        Bitmap bitmap = BitmapFactory.decodeFile(fixture.getAbsolutePath());
        assertNotNull(bitmap);
        int w=bitmap.getWidth(), h=bitmap.getHeight();
        int[] pixels = new int[w*h];
        bitmap.getPixels(pixels,0,w,0,0,w,h);
        bitmap.recycle();
        try (SubjectDetector detector = new SubjectDetector(ctx)) {
            Coach.Subject box = detector.detect(w,h,pixels);
            assertNotNull("Expected a cat bounding box",box);
            assertEquals("Animals",box.scene);
            assertTrue(box.left>=0 && box.top>=0 && box.right<=1 && box.bottom<=1);
        }
    }
}
