package dev.stillpoint.camera;

import android.content.Context;
import android.content.ContentUris;
import android.provider.MediaStore;
import android.provider.DocumentsContract;
import android.content.SharedPreferences;
import android.graphics.BitmapFactory;
import android.media.MediaMetadataRetriever;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.os.Process;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;

import org.json.JSONObject;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.KeyStore;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.spec.ECGenParameterSpec;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

/** Saves receipts only from internal capture/export callbacks. Media bytes always stay untouched. */
public final class Provenance {
    private static final String KEY = "stillpoint.capture.receipts.v1";
    private static final int LIMIT = 150;
    private static final ExecutorService IO = Executors.newSingleThreadExecutor(r -> new Thread(() -> {
        Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND);
        r.run();
    }, "stillpoint-receipts"));

    private static SharedPreferences index(Context c) { return c.getSharedPreferences("receipts-index-v1", 0); }
    private static SharedPreferences options(Context c) { return c.getSharedPreferences("receipts-settings", 0); }
    public static boolean enabled(Context c) { return options(c).getBoolean("enabled", false); }
    public static void setEnabled(Context c, boolean on) { options(c).edit().putBoolean("enabled", on).apply(); }

    public static void recordOriginal(Context c, Uri uri, boolean video, String mode) {
        if (uri == null || !enabled(c)) return;
        Context app = c.getApplicationContext();
        long savedAt = System.currentTimeMillis();
        IO.execute(() -> {
            SharedPreferences db = index(app);
            if (db.contains(uri.toString())) return;
            try {
                if (!store(db, uri, savedAt, null, "Receipt interrupted before signing.")) return;
                sign(app, uri, uri, video, mode, null, null, savedAt);
            } catch (Exception e) {
                try { store(db, uri, savedAt, null, "Could not finish reading or signing this output."); }
                catch (Exception ignored) { /* Media is independently saved. */ }
            }
        });
    }

    /** Called on the Studio export worker. A successful return acknowledges the private receipt commit. */
    static void recordEdit(Context context, Uri output, Uri source, String sourceHash, String look, File jpeg)
            throws IOException {
        Context app = context.getApplicationContext();
        try {
            IO.submit(() -> {
                JSONObject previous = row(index(app), output.toString());
                if (previous == null || !previous.has("receipt")) {
                    sign(app, output, Uri.fromFile(jpeg), false, look, source, sourceHash, jpeg.lastModified());
                }
                return null;
            }).get();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("Receipt interrupted. Studio can retry the private copy.", e);
        } catch (java.util.concurrent.ExecutionException e) {
            throw new IOException("Image saved. Retry Studio to finish the receipt.", e.getCause());
        }
    }

    private static void sign(Context c, Uri output, Uri bytes, boolean video, String mode,
                             Uri source, String sourceHash, long savedAt) throws Exception {
        CaptureReceipt.Digest digest = hash(c, bytes);
        Instant hashedAt = Instant.now();
        if (digest.bytes == 0) throw new IOException("Empty output");
        int[] dimensions = dimensions(c, bytes, video);
        KeyPair keys = signingKey();
        Map<String, String> fields = new LinkedHashMap<>();
        fields.put("Origin", source == null ? CaptureReceipt.ORIGINAL : CaptureReceipt.EDIT);
        fields.put("Media", video ? "video" : "photo");
        fields.put("Mode", clean(mode));
        fields.put("Evidence", source == null ? "first-media-read-after-camera-save" : "private-encoded-editor-output");
        fields.put("Saved-UTC", Instant.ofEpochMilli(savedAt).toString());
        fields.put("Hashed-UTC", hashedAt.toString());
        fields.put("Encoded-width", dimensions[0] > 0 ? Integer.toString(dimensions[0]) : "unknown");
        fields.put("Encoded-height", dimensions[1] > 0 ? Integer.toString(dimensions[1]) : "unknown");
        fields.put("Bytes", Long.toString(digest.bytes));
        fields.put("SHA-256", digest.hex);
        if (source != null) {
            String kind = "imported-or-unverified";
            boolean knownHash = sourceHash != null && sourceHash.matches("[0-9a-f]{64}");
            if (knownHash) {
                JSONObject sourceRow = sourceRow(c, source);
                if (sourceRow != null && sourceRow.has("receipt")) {
                    kind = CaptureReceipt.sourceKind(CaptureReceipt.parse(sourceRow.getString("receipt")),
                            sourceHash, keys.getPublic());
                } else {
                    // An arbitrary picker URI might be a different, byte-identical copy.
                    for (Object value : index(c).getAll().values()) {
                        JSONObject candidate = new JSONObject((String)value);
                        if (!candidate.has("receipt")) continue;
                        CaptureReceipt r = CaptureReceipt.parse(candidate.getString("receipt"));
                        String match = CaptureReceipt.sourceKind(r, sourceHash, keys.getPublic());
                        if (match.startsWith("signed-")) {
                            kind = "unconfirmed-file-matches-" + match + "-bytes";
                            break;
                        }
                    }
                }
            }
            fields.put("Source", kind);
            fields.put("Source-SHA-256", knownHash ? sourceHash : "unavailable");
        }
        if (!store(index(c), output, savedAt, CaptureReceipt.sign(fields, keys), null))
            throw new IOException("Receipt index unavailable");
    }

    private static JSONObject sourceRow(Context c, Uri source) throws Exception {
        SharedPreferences db = index(c);
        JSONObject exact = row(db, source.toString());
        if (exact != null) return exact;
        Uri media = source;
        if (DocumentsContract.isDocumentUri(c, source)) {
            try {
                Uri alias = MediaStore.getMediaUri(c, source);
                if (alias != null) media = alias;
            } catch (RuntimeException unavailable) { /* Some older providers lack this mapping. */ }
            if (media.equals(source) && "com.android.providers.media.documents".equals(source.getAuthority())) {
                String[] id = DocumentsContract.getDocumentId(source).split(":", 2);
                if (id.length == 2 && id[1].matches("[0-9]+")) {
                    if ("image".equals(id[0])) media = ContentUris.withAppendedId(
                            MediaStore.Images.Media.EXTERNAL_CONTENT_URI, Long.parseLong(id[1]));
                    if ("video".equals(id[0])) media = ContentUris.withAppendedId(
                            MediaStore.Video.Media.EXTERNAL_CONTENT_URI, Long.parseLong(id[1]));
                }
            }
        }
        exact = row(db, media.toString());
        if (exact != null) return exact;
        // MediaStore may return the same row through /file/<id>, /images/media/<id> or
        // /video/media/<id>, and through an aggregate 'external' or specific volume.
        List<String> path = media.getPathSegments();
        if (!isMediaRow(media, path)) return null;
        for (String candidate : db.getAll().keySet()) {
            Uri uri = Uri.parse(candidate);
            List<String> other = uri.getPathSegments();
            if (isMediaRow(uri, other) && media.getLastPathSegment().equals(uri.getLastPathSegment())
                    && (path.get(0).equals(other.get(0)) || "external".equals(path.get(0))
                    || "external".equals(other.get(0)))) return row(db, candidate);
        }
        return null;
    }

    private static boolean isMediaRow(Uri uri, List<String> path) {
        if (!MediaStore.AUTHORITY.equals(uri.getAuthority()) || path.isEmpty()
                || !path.get(path.size() - 1).matches("[0-9]+")) return false;
        return path.size() == 3 && "file".equals(path.get(1)) || path.size() == 4
                && ("images".equals(path.get(1)) || "video".equals(path.get(1))) && "media".equals(path.get(2));
    }

    private static String clean(String value) {
        if (value == null || value.trim().isEmpty()) return "unspecified";
        String line = value.replaceAll("[\\p{Cntrl}]+", " ").trim();
        return line.substring(0, Math.min(line.length(), 180));
    }

    private static JSONObject row(SharedPreferences db, String uri) throws Exception {
        String raw = db.getString(uri, null);
        return raw == null ? null : new JSONObject(raw);
    }

    private static boolean store(SharedPreferences db, Uri uri, long time, String receipt, String problem)
            throws Exception {
        Map<String, ?> rows = db.getAll();
        SharedPreferences.Editor edit = db.edit();
        if (!rows.containsKey(uri.toString()) && rows.size() >= LIMIT) {
            String oldest = null;
            long first = Long.MAX_VALUE;
            for (Map.Entry<String, ?> entry : rows.entrySet()) {
                long at = new JSONObject((String)entry.getValue()).optLong("time");
                if (at < first) { first = at; oldest = entry.getKey(); }
            }
            if (oldest != null) edit.remove(oldest);
        }
        JSONObject entry = new JSONObject().put("time", time);
        if (receipt != null) entry.put("receipt", receipt);
        if (problem != null) entry.put("problem", problem);
        return edit.putString(uri.toString(), entry.toString()).commit();
    }

    private static KeyStore keys() throws Exception {
        KeyStore store = KeyStore.getInstance("AndroidKeyStore");
        store.load(null);
        return store;
    }

    private static KeyPair signingKey() throws Exception {
        KeyStore ks = keys();
        if (!ks.containsAlias(KEY)) {
            KeyPairGenerator gen = KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, "AndroidKeyStore");
            gen.initialize(new KeyGenParameterSpec.Builder(KEY, KeyProperties.PURPOSE_SIGN | KeyProperties.PURPOSE_VERIFY)
                    .setAlgorithmParameterSpec(new ECGenParameterSpec("secp256r1"))
                    .setDigests(KeyProperties.DIGEST_SHA256).build());
            return gen.generateKeyPair();
        }
        return new KeyPair(ks.getCertificate(KEY).getPublicKey(), (PrivateKey)ks.getKey(KEY, null));
    }

    private static CaptureReceipt.Digest hash(Context c, Uri uri) throws Exception {
        try (InputStream in = c.getContentResolver().openInputStream(uri)) {
            if (in == null) throw new IOException("Cannot open media");
            return CaptureReceipt.digest(in);
        }
    }

    private static int[] dimensions(Context c, Uri uri, boolean video) {
        int w = 0, h = 0;
        try {
            if (video) {
                MediaMetadataRetriever meta = new MediaMetadataRetriever();
                try {
                    meta.setDataSource(c, uri);
                    w = Integer.parseInt(meta.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH));
                    h = Integer.parseInt(meta.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT));
                } finally { meta.release(); }
            } else {
                BitmapFactory.Options opts = new BitmapFactory.Options();
                opts.inJustDecodeBounds = true;
                try (InputStream in = c.getContentResolver().openInputStream(uri)) {
                    BitmapFactory.decodeStream(in, null, opts);
                }
                w = opts.outWidth; h = opts.outHeight;
            }
        } catch (Exception ignored) { /* Unknown dimensions are recorded explicitly. */ }
        return new int[] {w, h};
    }

    static final class Inspection {
        Uri media;
        String title, detail, text, fingerprint;
    }

    static void inspect(Context c, Uri selected, String external, Consumer<Inspection> callback) {
        Context app = c.getApplicationContext();
        IO.execute(() -> {
            Inspection result = new Inspection();
            try {
                SharedPreferences db = index(app);
                result.media = selected == null ? latest(db) : selected;
                if (result.media == null) {
                    result.title = "No capture selected";
                    result.detail = "Choose a photo or video. New captures and Studio exports receive a receipt when Dev Mode is on.";
                } else {
                    JSONObject local = sourceRow(app, result.media);
                    String receipt = external != null ? external : local == null ? null : local.optString("receipt", null);
                    if (receipt == null) {
                        result.title = "No signed receipt";
                        result.detail = local == null
                                ? "This file has no receipt in this installation. Open its exported receipt if you have one."
                                : local.optString("problem", "Receipt unavailable.");
                    } else {
                        verify(app, receipt, result);
                    }
                }
            } catch (Exception e) {
                result.title = "Verification incomplete";
                result.detail = "The media or receipt could not be read. Choose the file again or check the exported receipt.";
            }
            new Handler(Looper.getMainLooper()).post(() -> callback.accept(result));
        });
    }

    private static void verify(Context c, String raw, Inspection out) throws Exception {
        CaptureReceipt receipt = CaptureReceipt.parse(raw);
        if (!receipt.validSignature()) {
            out.title = "Invalid signature";
            out.detail = "The receipt fields do not match the signature.";
            return;
        }
        CaptureReceipt.Digest media = hash(c, out.media);
        boolean match = receipt.matches(media);
        KeyStore ks = keys();
        PublicKey local = ks.containsAlias(KEY) ? ks.getCertificate(KEY).getPublicKey() : null;
        boolean own = local != null && java.security.MessageDigest.isEqual(local.getEncoded(), receipt.signer.getEncoded());
        out.text = raw;
        out.fingerprint = CaptureReceipt.fingerprint(receipt.signer);
        out.title = match ? (own ? "Verified on this installation" : "File and signature match") : "File has changed";
        Map<String,String> f = receipt.fields;
        out.detail = (match ? "Media bytes match the signed receipt." : "Current media bytes differ from the signed receipt.")
                + "\n" + (own ? "Signed by this installation’s key." : "External signer. Confirm the key fingerprint with its owner.")
                + "\n\n" + (CaptureReceipt.ORIGINAL.equals(f.get("Origin")) ? "Camera original" : "Studio derivative")
                + "  ·  " + f.get("Media") + "  ·  " + f.get("Mode")
                + "\nEncoded dimensions  " + f.get("Encoded-width") + " × " + f.get("Encoded-height")
                + "\nSigned bytes  " + f.get("Bytes") + "\nSaved  " + f.get("Saved-UTC")
                + "\nHash completed  " + f.getOrDefault("Hashed-UTC", "not recorded")
                + "\nEvidence  " + f.getOrDefault("Evidence", "not recorded")
                + (f.containsKey("Source") ? "\nSource  " + f.get("Source") + "\nSource SHA-256\n" + f.get("Source-SHA-256") : "")
                + "\n\nCurrent SHA-256\n" + media.hex + "\n\nSigned SHA-256\n" + f.get("SHA-256")
                + "\n\nSigning key SHA-256\n" + out.fingerprint;
    }

    static final class Entry {
        final Uri uri;
        final long time;
        final String label;
        Entry(Uri uri, long time, String label) { this.uri = uri; this.time = time; this.label = label; }
    }

    static void recent(Context c, Consumer<List<Entry>> ready) {
        Context app = c.getApplicationContext();
        IO.execute(() -> {
            List<Entry> entries = new ArrayList<>();
            for (Map.Entry<String, ?> e : index(app).getAll().entrySet()) {
                try {
                    JSONObject row = new JSONObject((String)e.getValue());
                    String type = "Receipt unavailable";
                    if (row.has("receipt")) {
                        CaptureReceipt receipt = CaptureReceipt.parse(row.getString("receipt"));
                        type = CaptureReceipt.EDIT.equals(receipt.fields.get("Origin")) ? "Studio edit"
                                : "video".equals(receipt.fields.get("Media")) ? "Camera video" : "Camera photo";
                    }
                    long time = row.getLong("time");
                    String date = java.text.DateFormat.getDateTimeInstance(
                            java.text.DateFormat.SHORT, java.text.DateFormat.MEDIUM).format(new java.util.Date(time));
                    entries.add(new Entry(Uri.parse(e.getKey()), time, type + "   ·   " + date));
                } catch (Exception ignored) { /* Individual missing rows do not hide other receipts. */ }
            }
            entries.sort(Comparator.comparingLong((Entry entry) -> entry.time).reversed());
            new Handler(Looper.getMainLooper()).post(() -> ready.accept(entries));
        });
    }

    private static Uri latest(SharedPreferences db) throws Exception {
        String newest = null;
        long time = -1;
        for (Map.Entry<String, ?> e : db.getAll().entrySet()) {
            long at = new JSONObject((String)e.getValue()).optLong("time");
            if (at > time) { time = at; newest = e.getKey(); }
        }
        return newest == null ? null : Uri.parse(newest);
    }
    private Provenance() {}
}
