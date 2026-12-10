package dev.stillpoint.camera;

import android.content.ContentValues;
import android.content.Context;
import android.graphics.Bitmap;
import android.net.Uri;
import android.provider.MediaStore;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import org.junit.Test;
import org.junit.runner.RunWith;
import static org.junit.Assert.*;
import java.io.File;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

@RunWith(AndroidJUnit4.class)
public class ProvenanceInstrumentedTest {
    private final Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
    private final List<Uri> fixtures = new ArrayList<>();

    private Uri fixture(int color) throws Exception {
        ContentValues cv = new ContentValues();
        cv.put(MediaStore.Images.Media.DISPLAY_NAME, "stillpoint-instrumentation-" + System.nanoTime() + ".png");
        cv.put(MediaStore.Images.Media.MIME_TYPE, "image/png");
        cv.put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/StillpointTest");
        Uri uri = context.getContentResolver().insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, cv);
        assertNotNull(uri);
        fixtures.add(uri);
        writeColor(uri, color);
        return uri;
    }

    private void recordEdit(Uri output, Uri source, String sourceHash, String look) throws Exception {
        File spool = File.createTempFile("receipt-test-", ".png", context.getCacheDir());
        try {
            try (InputStream in = context.getContentResolver().openInputStream(output)) {
                java.nio.file.Files.copy(in, spool.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            }
            Provenance.recordEdit(context, output, source, sourceHash, look, spool);
        } finally { spool.delete(); }
    }

    private void writeColor(Uri uri, int color) throws Exception {
        Bitmap bitmap = Bitmap.createBitmap(16, 24, Bitmap.Config.ARGB_8888);
        bitmap.eraseColor(color);
        try (OutputStream out = context.getContentResolver().openOutputStream(uri, "rwt")) {
            assertNotNull(out);
            assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, out));
        } finally { bitmap.recycle(); }
    }

    private Provenance.Inspection inspect(Uri uri, String receipt) throws Exception {
        AtomicReference<Provenance.Inspection> answer = new AtomicReference<>();
        CountDownLatch done = new CountDownLatch(1);
        Provenance.inspect(context, uri, receipt, result -> { answer.set(result); done.countDown(); });
        assertTrue(done.await(15, TimeUnit.SECONDS));
        return answer.get();
    }

    @Test public void keystoreSignsOriginalAndDerivativeAndDetectsAlteration() throws Exception {
        boolean wasEnabled = Provenance.enabled(context);
        try {
            Provenance.setEnabled(context, false);
            Uri original = fixture(0xff442200), edit = fixture(0xff665522), imported = fixture(0xffc2c200);
            Provenance.recordOriginal(context, original, false, "Auto");
            assertEquals("No signed receipt", inspect(original, null).title);
            Provenance.setEnabled(context, true);
            Provenance.recordOriginal(context, original, false, "Auto");
            Provenance.Inspection receipt = inspect(original, null);
            assertEquals("Verified on this installation", receipt.title);
            assertTrue(receipt.text.contains("Encoded-width: 16\nEncoded-height: 24\n"));
            assertTrue(receipt.text.contains("Origin: camera-original"));
            CaptureReceipt proof = CaptureReceipt.parse(receipt.text);
            assertTrue(proof.validSignature());
            Uri documentAlias = android.provider.DocumentsContract.buildDocumentUri(
                    "com.android.providers.media.documents", "image:" + original.getLastPathSegment());
            recordEdit(edit, documentAlias, proof.fields.get("SHA-256"), "Warm film 60%");
            assertTrue(receipt.text.contains("Evidence: first-media-read-after-camera-save"));
            assertTrue(inspect(edit, null).text.contains("Evidence: private-encoded-editor-output"));
            assertTrue(inspect(edit, null).text.contains("Source: signed-camera-original"));
            assertEquals("No signed receipt", inspect(imported, null).title);
            String inputHash;
            try (InputStream in = context.getContentResolver().openInputStream(imported)) {
                inputHash = CaptureReceipt.digest(in).hex;
            }
            Uri importedEdit = fixture(0xff222200);
            recordEdit(importedEdit, imported, inputHash, "Moody 80%");
            String edited = inspect(importedEdit, null).text;
            assertTrue(edited.contains("Origin: editor-derivative"));
            assertTrue(edited.contains("Source: imported-or-unverified"));
            Uri identicalCopy = fixture(0xff442200), copiedEdit = fixture(0xff102000);
            recordEdit(copiedEdit, identicalCopy, proof.fields.get("SHA-256"), "Mono");
            assertTrue(inspect(copiedEdit, null).text.contains("Source: unconfirmed-file-matches-signed-camera-original-bytes"));
            writeColor(original, 0xff000000);
            assertEquals("File has changed", inspect(original, null).title);
            assertEquals("Invalid signature", inspect(original, receipt.text.replace("Mode: Auto", "Mode: Pro")).title);
        } finally {
            Provenance.setEnabled(context, wasEnabled);
            android.content.SharedPreferences.Editor prefs = context.getSharedPreferences("receipts-index-v1", 0).edit();
            for (Uri uri : fixtures) {
                context.getContentResolver().delete(uri, null, null);
                prefs.remove(uri.toString());
            }
            prefs.commit();
        }
    }
}
