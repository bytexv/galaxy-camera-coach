package dev.stillpoint.camera;

import android.content.ContentResolver;
import android.content.ContentUris;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.ImageDecoder;
import android.graphics.Color;
import android.graphics.Paint;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.provider.MediaStore;
import android.provider.MediaStore.MediaColumns;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Serializes exports across activity recreation. Finished JPEGs survive process death. */
final class PhotoExports {
    private static final String DIRECTORY = "Pictures/Stillpoint/Edits/";
    private static final Uri COLLECTION =
            MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY);
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final ExecutorService WORKER = Executors.newSingleThreadExecutor();
    private static final ArrayList<Listener> LISTENERS = new ArrayList<>();
    private static boolean recovered;
    private static State current = new State(false, false, "", null, null);

    static final class State {
        final boolean busy, retryable;
        final String message;
        final Uri output, source;
        State(boolean busy, boolean retryable, String message, Uri output, Uri source) {
            this.source = source;
            this.busy = busy;
            this.retryable = retryable;
            this.message = message;
            this.output = output;
        }
    }

    interface Listener { void changed(State state); }
    private static final class ReceiptPending extends IOException {
        final Uri output;
        ReceiptPending(Uri output, IOException cause) { super(cause); this.output = output; }
    }
    private interface Work { State run(Context context, File spool) throws IOException; }

    private PhotoExports() {}

    static void attach(Context context, Listener listener) {
        LISTENERS.add(listener);
        listener.changed(current);
        if (!recovered) {
            recovered = true;
            recover(context);
        }
    }

    static void detach(Listener listener) {
        LISTENERS.remove(listener);
    }

    static void recover(Context context) {
        run(context, current.retryable ? current.source : null, "", (app, spool) -> {
            boolean interrupted = false;
            Uri saved = null;
            File[] files = spool.listFiles();
            if (files == null) throw new IOException("Export storage is unavailable.");
            for (File file : files) {
                if (file.getName().endsWith(".part")) {
                    // This file is an interrupted encoder output. It was never published.
                    interrupted = true;
                    file.delete();
                } else if (file.getName().endsWith(".src") || (file.getName().endsWith(".receipt") &&
                        !new File(spool, file.getName().replace(".jpg.receipt", ".jpg")).isFile())) {
                    file.delete();
                } else if (file.getName().endsWith(".jpg")) {
                    saved = publish(app, file);
                }
            }
            if (saved != null) return saved(saved);
            String notice = interrupted ? "An export was interrupted. Your source photo is safe." : "";
            return new State(false, false, notice, null, null);
        });
    }

    static void export(Context context, Uri source, EditRecipe edit) {
        if (source == null || current.retryable) return;
        run(context, source, "Saving your copy…", (app, spool) -> {
            String name = "Stillpoint_" + edit.look.replace(' ', '_') + "_" + UUID.randomUUID().toString();
            File part = new File(spool, name + ".part");
            File complete = new File(spool, name + ".jpg");
            File snapshot = new File(spool, name + ".src");
            try {
                if (Provenance.enabled(app)) {
                    String sourceHash = EditReceipt.snapshot(app, source, snapshot);
                    encode(ImageDecoder.createSource(snapshot), edit, part);
                    EditReceipt.stage(complete, source, sourceHash, edit.describe());
                } else {
                    encode(ImageDecoder.createSource(app.getContentResolver(), source), edit, part);
                }
                if (!part.renameTo(complete)) throw new IOException("Could not finish the export.");
            } finally {
                snapshot.delete();
                if (!complete.exists()) {
                    part.delete();
                    EditReceipt.note(complete).delete();
                }
            }
            return saved(publish(app, complete));
        });
    }

    private static State saved(Uri uri) {
        return new State(false, false, "Saved to Pictures/Stillpoint/Edits", uri, null);
    }

    private static void run(Context context, Uri source, String progress, Work operation) {
        if (current.busy) return;
        Context app = context.getApplicationContext();
        notifyListeners(new State(true, false, progress, null, source));
        WORKER.execute(() -> {
            File spool = new File(app.getNoBackupFilesDir(), "studio-exports");
            State next;
            try {
                if (!spool.isDirectory() && !spool.mkdirs()) throw new IOException("Storage unavailable.");
                next = operation.run(app, spool);
            } catch (ReceiptPending failure) {
                next = new State(false, true, "Photo saved. Retry to finish its Dev Mode receipt.", failure.output, source);
            } catch (IOException | RuntimeException | OutOfMemoryError failure) {
                File[] ready = spool.listFiles((dir, name) -> name.endsWith(".jpg"));
                boolean retryable = ready != null && ready.length > 0;
                String message = retryable ? "Copy prepared. Check free space and retry saving."
                        : "Couldn’t export. Check free space and access to the source photo.";
                next = new State(false, retryable, message, null, source);
            }
            State finalState = new State(next.busy, next.retryable, next.message, next.output, source);
            MAIN.post(() -> notifyListeners(finalState));
        });
    }

    private static void notifyListeners(State next) {
        current = next;
        for (Listener listener : new ArrayList<>(LISTENERS)) listener.changed(next);
    }

    private static void encode(ImageDecoder.Source source, EditRecipe edit, File part) throws IOException {
        Bitmap decoded = PhotoPixels.read(source, false).bitmap;
        Bitmap output = null;
        boolean complete = false;
        try {
            output = Bitmap.createBitmap(decoded.getWidth(), decoded.getHeight(), Bitmap.Config.ARGB_8888);
            Canvas canvas = new Canvas(output);
            edit.draw(canvas, decoded, new android.graphics.Rect(0, 0, output.getWidth(), output.getHeight()),
                    new android.graphics.RectF());
            decoded.recycle();
            try (FileOutputStream stream = new FileOutputStream(part)) {
                if (!output.compress(Bitmap.CompressFormat.JPEG, 95, stream)) {
                    throw new IOException("JPEG encoding failed.");
                }
                stream.getFD().sync();
            }
            complete = true;
        } finally {
            if (!decoded.isRecycled()) decoded.recycle();
            if (output != null) output.recycle();
            if (!complete) part.delete();
        }
    }

    private static Uri publish(Context app, File jpeg) throws IOException {
        ContentResolver resolver = app.getContentResolver();
        // The private spool filename also identifies its gallery row. A retry can safely
        // resume after row insertion, a partial copy, or an already successful publish.
        Uri row = null;
        boolean pending = true;
        String[] fields = { MediaColumns._ID, MediaColumns.IS_PENDING };
        String match = MediaColumns.DISPLAY_NAME + "=? AND " + MediaColumns.RELATIVE_PATH + "=?";
        String[] args = { jpeg.getName(), DIRECTORY };
        try (Cursor found = resolver.query(MediaStore.setIncludePending(COLLECTION), fields, match, args, null)) {
            if (found == null) throw new IOException("Gallery is unavailable.");
            if (found.moveToFirst()) {
                row = ContentUris.withAppendedId(COLLECTION, found.getLong(0));
                pending = found.getInt(1) != 0;
            }
        }
        if (row == null) {
            ContentValues values = new ContentValues();
            values.put(MediaColumns.DISPLAY_NAME, jpeg.getName());
            values.put(MediaColumns.RELATIVE_PATH, DIRECTORY);
            values.put(MediaColumns.MIME_TYPE, "image/jpeg");
            values.put(MediaColumns.IS_PENDING, 1);
            row = resolver.insert(COLLECTION, values);
            if (row == null) throw new IOException("Could not create gallery copy.");
        }
        if (pending) {
            byte[] buffer = new byte[64 * 1024];
            try (FileInputStream from = new FileInputStream(jpeg);
                 OutputStream to = resolver.openOutputStream(row, "wt")) {
                if (to == null) throw new IOException("Gallery copy is unavailable.");
                int count;
                while ((count = from.read(buffer)) != -1) to.write(buffer, 0, count);
            }
            ContentValues publish = new ContentValues();
            publish.put(MediaColumns.IS_PENDING, 0);
            if (resolver.update(row, publish, null, null) != 1) throw new IOException("Publish failed.");
        }
        try {
            EditReceipt.record(app, row, jpeg);
        } catch (IOException failure) {
            throw new ReceiptPending(row, failure);
        }
        jpeg.delete();
        return row;
    }
}
