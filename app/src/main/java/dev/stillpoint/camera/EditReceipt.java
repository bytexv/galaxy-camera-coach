package dev.stillpoint.camera;

import android.content.Context;
import android.net.Uri;
import java.io.*;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

/** The private source snapshot makes the receipt describe exactly the bytes the editor decoded. */
final class EditReceipt {
    private EditReceipt() {}

    static String snapshot(Context context, Uri source, File privateFile) throws IOException {
        MessageDigest digest;
        try { digest = MessageDigest.getInstance("SHA-256"); }
        catch (NoSuchAlgorithmException impossible) { throw new AssertionError(impossible); }
        try (InputStream input = context.getContentResolver().openInputStream(source);
             OutputStream output = new FileOutputStream(privateFile)) {
            if (input == null) throw new IOException("Photo unavailable.");
            byte[] buffer = new byte[64 * 1024];
            long total = 0;
            int n;
            while ((n = input.read(buffer)) != -1) {
                total += n;
                if (total > 512L * 1024 * 1024) throw new IOException("Source exceeds snapshot limit.");
                output.write(buffer, 0, n);
                digest.update(buffer, 0, n);
            }
        }
        char[] hex = "0123456789abcdef".toCharArray();
        StringBuilder result = new StringBuilder(64);
        for (byte b : digest.digest()) result.append(hex[(b & 255) >>> 4]).append(hex[b & 15]);
        return result.toString();
    }

    static void stage(File jpeg, Uri source, String hash, String lookLabel) throws IOException {
        try (FileOutputStream raw = new FileOutputStream(note(jpeg));
             DataOutputStream data = new DataOutputStream(raw)) {
            data.writeUTF(source.toString());
            data.writeUTF(hash);
            data.writeUTF(lookLabel);
            raw.getFD().sync();
        }
    }

    static void record(Context context, Uri output, File jpeg) throws IOException {
        File metadata = note(jpeg);
        if (!metadata.isFile()) return;
        try (DataInputStream data = new DataInputStream(new FileInputStream(metadata))) {
            Provenance.recordEdit(context, output, Uri.parse(data.readUTF()), data.readUTF(), data.readUTF(), jpeg);
        }
        metadata.delete();
    }

    static File note(File jpeg) { return new File(jpeg.getPath() + ".receipt"); }
}
