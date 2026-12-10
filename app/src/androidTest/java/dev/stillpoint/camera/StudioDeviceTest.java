package dev.stillpoint.camera;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.ContentResolver;
import android.content.ContentUris;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Rect;
import android.media.ExifInterface;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.os.SystemClock;
import android.provider.MediaStore;
import android.provider.MediaStore.MediaColumns;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.ImageView;
import android.widget.SeekBar;
import android.widget.TextView;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry;
import androidx.test.runner.lifecycle.Stage;
import java.io.*;
import java.security.MessageDigest;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import static org.junit.Assert.*;

@RunWith(AndroidJUnit4.class)
public class StudioDeviceTest {
    private Instrumentation inst;
    private Context context;
    private ContentResolver media;
    private Uri source, output;
    private EditorActivity activity;
    private boolean devWasEnabled;
    private final String id = UUID.randomUUID().toString();
    private static final Uri COLLECTION =
            MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY);

    @Before public void setup() throws Exception {
        inst = InstrumentationRegistry.getInstrumentation();
        context = inst.getTargetContext();
        media = context.getContentResolver();
        devWasEnabled = Provenance.enabled(context);
        source = insert("StudioTest_" + id + ".jpg", "Pictures/StillpointTest/", false);
        Bitmap bitmap = Bitmap.createBitmap(80, 44, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(bitmap);
        c.drawColor(Color.rgb(35, 170, 159));
        Paint p = new Paint();
        p.setColor(Color.rgb(196, 50, 31));
        c.drawRect(0, 0, 40, 44, p);
        try (OutputStream to = media.openOutputStream(source, "wt")) {
            assertNotNull(to);
            assertTrue(bitmap.compress(Bitmap.CompressFormat.JPEG, 100, to));
        }
        bitmap.recycle();
        try (ParcelFileDescriptor fd = media.openFileDescriptor(source, "rw")) {
            assertNotNull(fd);
            ExifInterface exif = new ExifInterface(fd.getFileDescriptor());
            exif.setAttribute(ExifInterface.TAG_ORIENTATION, "6");
            exif.saveAttributes();
        }
    }

    @After public void cleanup() {
        if (activity != null) inst.runOnMainSync(() -> activity.finish());
        Provenance.setEnabled(context, devWasEnabled);
        if (output != null) {
            media.delete(output, null, null);
            context.getSharedPreferences("receipts-index-v1", 0).edit().remove(output.toString()).commit();
        }
        if (source != null) media.delete(source, null, null);
    }

    @Test public void editorRecreatesComparesAndExportsTheShownLookWithOriginalIntact() throws Exception {
        byte[] sourceDigest = digest(source);
        PhotoPixels.Decoded original = PhotoPixels.read(context, source, true);
        assertEquals(44, original.bitmap.getWidth());
        assertEquals(80, original.bitmap.getHeight());
        int originalPatch = original.bitmap.getPixel(22, 20);
        assertTrue(Color.red(originalPatch) - Color.blue(originalPatch) > 100);
        original.bitmap.recycle();

        Intent intent = new Intent(context, EditorActivity.class).setData(source)
                .putExtra(EditorActivity.EXTRA_LOOK, "Warm film").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        activity = (EditorActivity) inst.startActivitySync(intent);
        waitFor(() -> find("Compare original") != null && find("Compare original").isEnabled());
        inst.runOnMainSync(() -> assertTrue(find("Compare original").performClick()));
        assertNear(originalPatch, displayedPatch("Original photo preview"), 2);
        EditorActivity old = activity;
        inst.runOnMainSync(old::recreate);
        waitFor(() -> {
            for (Activity active : ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED)) {
                if (active instanceof EditorActivity && active != old) activity = (EditorActivity) active;
            }
            return activity != old && find("Show edit") != null && find("Show edit").isEnabled();
        });
        assertNear(originalPatch, displayedPatch("Original photo preview"), 2);

        inst.runOnMainSync(() -> {
            assertTrue(find("Show edit").performClick());
            assertTrue(find("Mono look").performClick());
            SeekBar slider = slider("Look intensity");
            assertEquals(75, slider.getProgress());
            while (slider.getProgress() < 100) {
                int previous = slider.getProgress();
                slider.onKeyDown(KeyEvent.KEYCODE_DPAD_RIGHT, new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_RIGHT));
                assertTrue("Slider changed from a user key event", slider.getProgress() > previous);
            }
        });
        waitFor(() -> find("Mono preview at 100 percent") != null);
        int edited = displayedPatch("Mono preview at 100 percent");
        assertTrue(Math.abs(Color.red(edited) - Color.blue(edited)) <= 1);
        output = awaitSave(() -> assertTrue(find("Save a copy").performClick()));
        assertNotEquals(source, output);
        assertArrayEquals(sourceDigest, digest(source));
        PhotoPixels.Decoded copy = PhotoPixels.read(context, output, false);
        assertEquals(44, copy.bitmap.getWidth());
        assertEquals(80, copy.bitmap.getHeight());
        assertNear(edited, copy.bitmap.getPixel(22, 20), 3);
        copy.bitmap.recycle();
        try (InputStream input = media.openInputStream(output)) {
            assertNotNull(input);
            int orientation = new ExifInterface(input).getAttributeInt(ExifInterface.TAG_ORIENTATION,
                    ExifInterface.ORIENTATION_UNDEFINED);
            assertTrue("Pixels have baked orientation", orientation == ExifInterface.ORIENTATION_UNDEFINED
                    || orientation == ExifInterface.ORIENTATION_NORMAL);
        }
        // Opening a different source must not expose the former edit's save confirmation or URI.
        inst.runOnMainSync(() -> activity.finish());
        Intent next = new Intent(context, EditorActivity.class).setData(output).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        activity = (EditorActivity) inst.startActivitySync(next);
        waitFor(() -> find("Open photo") != null && find("Open photo").getVisibility() == View.VISIBLE);
        inst.runOnMainSync(() -> {
            assertEquals(View.GONE, find("View copy").getVisibility());
            assertNull(find("Saved to Pictures/Stillpoint/Edits"));
        });
    }

    @Test public void adjustedEffectAndFrameSurviveRecreationAndMatchSavedPixels() throws Exception {
        Provenance.setEnabled(context, true);
        Intent intent = new Intent(context, EditorActivity.class).setData(source)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        activity = (EditorActivity) inst.startActivitySync(intent);
        waitFor(() -> activity.findViewById(android.R.id.content).getWidth() > 0
                && find("Open photo") != null && find("Open photo").getVisibility() == View.VISIBLE);
        int before = displayedPatch("Original photo preview");
        inst.runOnMainSync(() -> {
            assertTrue(find("Adjust").performClick());
            SeekBar slider = slider("Exposure");
            pressRight(slider, 3);
            assertTrue(find("Effects").performClick());
            pressRight(slider("Fade"), 4);
            pressRight(slider("Split tone"), 3);
            assertTrue(find("Frames").performClick());
            assertTrue(find("Paper").performClick());
        });
        final String description = "Adjusted photo preview";
        int adjusted = displayedPatch(description);
        assertTrue("Exposure/fade changed the sampled pixel", Color.green(adjusted) > Color.green(before) + 3);
        EditorActivity old = activity;
        inst.runOnMainSync(old::recreate);
        waitFor(() -> {
            for (Activity active : ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED)) {
                if (active instanceof EditorActivity && active != old) activity = (EditorActivity) active;
            }
            return activity != old && find("Paper") != null && find("Paper").isSelected()
                    && find(description) != null && find("Save a copy").isEnabled();
        });
        assertNear(adjusted, displayedPatch(description), 1);
        inst.runOnMainSync(() -> assertTrue(find("Compare original").performClick()));
        assertNear(before, displayedPatch("Original photo preview"), 2);
        inst.runOnMainSync(() -> assertTrue(find("Show edit").performClick()));
        output = awaitSave(() -> assertTrue(find("Save a copy").performClick()));
        PhotoPixels.Decoded rendered = PhotoPixels.read(context, output, false);
        assertNear(adjusted, rendered.bitmap.getPixel(22, 20), 6);
        assertNear(Color.rgb(238, 234, 224), rendered.bitmap.getPixel(22, 0), 20);
        rendered.bitmap.recycle();
        CountDownLatch checked = new CountDownLatch(1);
        AtomicReference<Provenance.Inspection> receipt = new AtomicReference<>();
        Provenance.inspect(context, output, null, result -> { receipt.set(result); checked.countDown(); });
        assertTrue(checked.await(10, TimeUnit.SECONDS));
        assertEquals("Verified on this installation", receipt.get().title);
        CaptureReceipt parsed = CaptureReceipt.parse(receipt.get().text);
        assertEquals("editor-derivative", parsed.fields.get("Origin"));
        assertTrue(parsed.fields.get("Mode").contains("frame Paper"));
        try (InputStream in = media.openInputStream(source)) {
            assertEquals(CaptureReceipt.digest(in).hex, parsed.fields.get("Source-SHA-256"));
        }
    }

    private static void pressRight(SeekBar slider, int times) {
        for (int n = 0; n < times; n++) {
            int previous = slider.getProgress();
            slider.onKeyDown(KeyEvent.KEYCODE_DPAD_RIGHT, new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_RIGHT));
            assertTrue(slider.getProgress() > previous);
        }
    }

    @Test public void photoAndToolsStayAccessibleWithMotionAndContrastOverrides() throws Exception {
        android.content.SharedPreferences prefs = context.getSharedPreferences("viewfinder", Context.MODE_PRIVATE);
        String oldMotion = prefs.getString("reduceMotion", null);
        String oldContrast = prefs.getString("highContrast", null);
        try {
            prefs.edit().putString("reduceMotion", "On").putString("highContrast", "On").commit();
            Intent intent = new Intent(context, EditorActivity.class).setData(source)
                    .putExtra(EditorActivity.EXTRA_LOOK, "Moody").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            activity = (EditorActivity) inst.startActivitySync(intent);
            waitFor(() -> find("Moody preview at 75 percent") != null && find("Compare original").isEnabled());
            inst.runOnMainSync(() -> {
                View chrome = activity.findViewById(android.R.id.content);
                View preview = find("Moody preview at 75 percent");
                float density = activity.getResources().getDisplayMetrics().density;
                int minimumHit = (int) (48 * density + .5f);
                int width = find("Looks").getWidth();
                for (String name : new String[]{"Looks","Adjust","Effects","Frames","Save a copy","Compare original","Open photo"}) {
                    View control = find(name);
                    assertTrue(name + " width", control.getWidth() >= minimumHit);
                    assertTrue(name + " height", control.getHeight() >= minimumHit);
                }
                for (String name : new String[]{"Adjust","Effects","Frames"}) {
                    assertTrue("Equal tab widths", Math.abs(find(name).getWidth() - width) <= 1);
                }
                View page = ((ViewGroup) chrome).getChildAt(0);
                int usable = page.getHeight() - page.getPaddingTop() - page.getPaddingBottom();
                if (usable > chrome.getWidth() && usable / density >= 640) {
                    assertTrue("Photo should fill 60% of the usable portrait window: " + preview.getHeight() + "/" + usable,
                            preview.getHeight() >= usable * .60);
                }
                assertFalse("Reduced-motion buttons omit animated ripples",
                        find("Open photo").getBackground() instanceof android.graphics.drawable.RippleDrawable);
                assertEquals("High contrast open action", 0xfff4f1e9, ((TextView)find("Open photo")).getCurrentTextColor());
            });
        } finally {
            prefs.edit().putString("reduceMotion", oldMotion).putString("highContrast", oldContrast).commit();
        }
    }

    @Test public void glassAndSolidChromePreservePreviewAndGalleryPixels() throws Exception {
        android.content.SharedPreferences prefs = context.getSharedPreferences("viewfinder", Context.MODE_PRIVATE);
        String oldTransparency = prefs.getString("reduceTransparency", null);
        String oldContrast = prefs.getString("highContrast", null);
        try {
            prefs.edit().putString("reduceTransparency", "Off").putString("highContrast", "Off").commit();
            Intent intent = new Intent(context, EditorActivity.class).setData(source)
                    .putExtra(EditorActivity.EXTRA_LOOK, "Warm film").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            activity = (EditorActivity) inst.startActivitySync(intent);
            String description = "Warm film preview at 75 percent";
            waitFor(() -> find(description) != null && find("Compare original").isShown());
            int glassPreview = displayedPatch(description);
            int floatingAlpha = chromeAlpha("Compare original");
            if (GlassMaterial.reduceTransparency(context)) {
                assertEquals("Capability fallback provides a solid surface", 255, floatingAlpha);
            } else {
                assertTrue("Floating control transmits some scene light", floatingAlpha < 255 && floatingAlpha >= 120);
            }

            prefs.edit().putString("reduceTransparency", "On").commit();
            EditorActivity previous = activity;
            inst.runOnMainSync(previous::recreate);
            waitFor(() -> {
                for (Activity active : ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED)) {
                    if (active instanceof EditorActivity && active != previous) activity = (EditorActivity) active;
                }
                return activity != previous && find(description) != null && find("Compare original").isShown();
            });
            assertEquals("Reduce transparency makes the floating control opaque", 255, chromeAlpha("Compare original"));
            assertEquals("Chrome preferences leave the photo untouched", glassPreview, displayedPatch(description));
            output = awaitSave(() -> assertTrue(find("Save a copy").performClick()));
            PhotoPixels.Decoded saved = PhotoPixels.read(context, output, false);
            assertNear(glassPreview, saved.bitmap.getPixel(22, 20), 4);
            saved.bitmap.recycle();
        } finally {
            prefs.edit().putString("reduceTransparency", oldTransparency).putString("highContrast", oldContrast).commit();
        }
    }

    private int chromeAlpha(String description) {
        int[] alpha = new int[1];
        inst.runOnMainSync(() -> {
            View button = find(description);
            Bitmap sample = Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888);
            Canvas canvas = new Canvas(sample);
            canvas.translate(-button.getWidth()/2f, -button.getHeight()/2f);
            button.getBackground().draw(canvas);
            alpha[0] = Color.alpha(sample.getPixel(0, 0));
            sample.recycle();
        });
        return alpha[0];
    }

    @Test public void recoveryCompletesPartialGalleryRowAndIsIdempotentAfterPublish() throws Exception {
        String name = "StudioRecovery_" + id + ".jpg";
        String path = "Pictures/Stillpoint/Edits/";
        File spool = new File(context.getNoBackupFilesDir(), "studio-exports");
        assertTrue(spool.isDirectory() || spool.mkdirs());
        File prepared = new File(spool, name);
        output = insert(name, path, true);
        try {
            try (OutputStream partial = media.openOutputStream(output, "wt")) {
                assertNotNull(partial);
                partial.write(1);
            }
            for (int attempt = 0; attempt < 2; attempt++) {
                try (InputStream src = media.openInputStream(source);
                     FileOutputStream dest = new FileOutputStream(prepared)) {
                    assertNotNull(src);
                    byte[] buf = new byte[4096];
                    int n;
                    while ((n = src.read(buf)) != -1) dest.write(buf, 0, n);
                }
                Uri saved = awaitSave(() -> PhotoExports.recover(context));
                assertEquals(output, saved);
                assertArrayEquals(digest(source), digest(saved));
                assertFalse(prepared.exists());
            }
            try (Cursor result = media.query(COLLECTION, new String[]{MediaColumns._ID},
                    MediaColumns.DISPLAY_NAME + "=? AND " + MediaColumns.RELATIVE_PATH + "=?",
                    new String[]{name, path}, null)) {
                assertNotNull(result);
                assertEquals("Exactly one published copy", 1, result.getCount());
            }
        } finally {
            prepared.delete();
        }
    }

    private Uri awaitSave(Runnable trigger) throws Exception {
        CountDownLatch done = new CountDownLatch(1);
        AtomicReference<PhotoExports.State> complete = new AtomicReference<>();
        boolean[] started = {false};
        PhotoExports.Listener listener = state -> {
            if (state.busy) started[0] = true;
            else if (started[0] && !state.message.isEmpty()) {
                complete.set(state);
                done.countDown();
            }
        };
        inst.runOnMainSync(() -> {
            PhotoExports.attach(context, listener);
            trigger.run();
        });
        try {
            assertTrue("Export finished", done.await(12, TimeUnit.SECONDS));
            assertNotNull(complete.get().message, complete.get().output);
            return complete.get().output;
        } finally {
            inst.runOnMainSync(() -> PhotoExports.detach(listener));
        }
    }

    private int displayedPatch(String description) {
        int[] patch = new int[1];
        inst.runOnMainSync(() -> {
            ImageView preview = (ImageView) find(description);
            assertNotNull(description, preview);
            Bitmap sample = Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888);
            Canvas c = new Canvas(sample);
            android.graphics.drawable.Drawable original = preview.getDrawable();
            float scale = Math.min(preview.getWidth() / (float) original.getIntrinsicWidth(),
                                   preview.getHeight() / (float) original.getIntrinsicHeight());
            float x = preview.getWidth() * .5f;
            float y = preview.getHeight() * .5f - original.getIntrinsicHeight() * scale * .25f;
            c.translate(-x, -y);
            preview.draw(c);
            patch[0] = sample.getPixel(0, 0);
            sample.recycle();
        });
        return patch[0];
    }

    private static void assertNear(int expected, int actual, int tolerance) {
        assertTrue("red", Math.abs(Color.red(expected) - Color.red(actual)) <= tolerance);
        assertTrue("green", Math.abs(Color.green(expected) - Color.green(actual)) <= tolerance);
        assertTrue("blue", Math.abs(Color.blue(expected) - Color.blue(actual)) <= tolerance);
    }

    private interface Condition { boolean ready(); }

    private void waitFor(Condition predicate) {
        long deadline = SystemClock.uptimeMillis() + 10_000;
        while (SystemClock.uptimeMillis() < deadline) {
            boolean[] ready = {false};
            inst.runOnMainSync(() -> ready[0] = predicate.ready());
            if (ready[0]) return;
            SystemClock.sleep(40);
        }
        fail("Editor did not reach its expected state");
    }

    private SeekBar slider(String name) {
        java.util.ArrayList<View> matches = new java.util.ArrayList<>();
        activity.getWindow().getDecorView().findViewsWithText(matches, name, View.FIND_VIEWS_WITH_CONTENT_DESCRIPTION);
        for (View match : matches) if (match instanceof SeekBar) return (SeekBar) match;
        throw new AssertionError("Missing slider: " + name);
    }

    private View find(String name) { return find(activity.getWindow().getDecorView(), name); }
    private static View find(View view, String name) {
        if (name.contentEquals(view.getContentDescription() == null ? "" : view.getContentDescription())) return view;
        if (view instanceof TextView && name.contentEquals(((TextView) view).getText())) return view;
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                View match = find(group.getChildAt(i), name);
                if (match != null) return match;
            }
        }
        return null;
    }

    private Uri insert(String name, String path, boolean pending) {
        ContentValues values = new ContentValues();
        values.put(MediaColumns.DISPLAY_NAME, name);
        values.put(MediaColumns.RELATIVE_PATH, path);
        values.put(MediaColumns.MIME_TYPE, "image/jpeg");
        values.put(MediaColumns.IS_PENDING, pending ? 1 : 0);
        Uri result = media.insert(COLLECTION, values);
        assertNotNull(result);
        return result;
    }

    private byte[] digest(Uri uri) throws Exception {
        MessageDigest sha = MessageDigest.getInstance("SHA-256");
        byte[] buf = new byte[4096];
        try (InputStream stream = media.openInputStream(uri)) {
            assertNotNull(stream);
            int n;
            while ((n = stream.read(buf)) != -1) sha.update(buf, 0, n);
        }
        return sha.digest();
    }
}
