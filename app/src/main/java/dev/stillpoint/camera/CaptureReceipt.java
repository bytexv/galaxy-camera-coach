package dev.stillpoint.camera;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.MessageDigest;
import java.security.PublicKey;
import java.security.Signature;
import java.security.spec.X509EncodedKeySpec;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;

/** Portable receipt. The UTF-8 fields through the public key (including its LF) are signed. */
final class CaptureReceipt {
    static final String ORIGINAL = "camera-original";
    static final String EDIT = "editor-derivative";
    static final String HEADER = "Stillpoint capture receipt v1\n";
    private static final String SIG = "Signature-ECDSA-SHA256: ";
    private static final String ALG = "SHA256withECDSA";
    private static final int MAX_TEXT = 8192;

    final Map<String, String> fields;
    final String text;
    final PublicKey signer;
    private final byte[] signature, payload;

    private CaptureReceipt(String text, Map<String,String> fields, PublicKey signer,
                           byte[] payload, byte[] signature) {
        this.text = text;
        this.fields = fields;
        this.signer = signer;
        this.payload = payload;
        this.signature = signature;
    }

    static final class Digest {
        final long bytes;
        final String hex;
        Digest(long bytes, String hex) { this.bytes = bytes; this.hex = hex; }
    }

    static Digest digest(InputStream stream) throws GeneralSecurityException, IOException {
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        long bytes = 0;
        byte[] buffer = new byte[64 * 1024];
        int n;
        while ((n = stream.read(buffer)) != -1) {
            if (Thread.currentThread().isInterrupted()) throw new IOException("Read interrupted");
            md.update(buffer, 0, n);
            bytes += n;
        }
        return new Digest(bytes, hex(md.digest()));
    }

    static String hex(byte[] bytes) {
        char[] digits = "0123456789abcdef".toCharArray(), chars = new char[bytes.length * 2];
        for (int i = 0; i < bytes.length; i++) {
            int b = bytes[i] & 255;
            chars[2 * i] = digits[b >>> 4];
            chars[2 * i + 1] = digits[b & 15];
        }
        return new String(chars);
    }

    static String fingerprint(PublicKey key) throws GeneralSecurityException {
        return hex(MessageDigest.getInstance("SHA-256").digest(key.getEncoded()));
    }

    static String sign(Map<String, String> data, KeyPair keys) throws GeneralSecurityException {
        StringBuilder body = new StringBuilder(HEADER);
        for (Map.Entry<String, String> e : data.entrySet()) {
            if (!e.getKey().matches("[A-Za-z0-9-]{1,40}") || e.getValue() == null
                    || e.getValue().contains("\n") || e.getValue().contains("\r")
                    || e.getValue().length() > 256 || e.getKey().equals("Signer-SPKI-DER")
                    || e.getKey().equals("Signature-ECDSA-SHA256"))
                throw new IllegalArgumentException("Invalid receipt field");
            body.append(e.getKey()).append(": ").append(e.getValue()).append('\n');
        }
        body.append("Signer-SPKI-DER: ").append(Base64.getEncoder().encodeToString(
                keys.getPublic().getEncoded())).append('\n');
        Signature s = Signature.getInstance(ALG);
        s.initSign(keys.getPrivate());
        s.update(body.toString().getBytes(StandardCharsets.UTF_8));
        return body.append(SIG).append(Base64.getEncoder().encodeToString(s.sign())).append('\n').toString();
    }

    static CaptureReceipt parse(String text) throws GeneralSecurityException {
        if (text == null || text.length() > MAX_TEXT || !text.startsWith(HEADER) || !text.endsWith("\n"))
            throw new IllegalArgumentException("Unrecognized receipt");
        int sigAt = text.lastIndexOf("\n" + SIG) + 1;
        if (sigAt <= 0) throw new IllegalArgumentException("Missing signature");
        String body = text.substring(0, sigAt);
        Map<String,String> fields = new LinkedHashMap<>();
        for (String line : body.substring(HEADER.length()).split("\n")) {
            int divider = line.indexOf(": ");
            if (divider <= 0 || fields.put(line.substring(0, divider), line.substring(divider + 2)) != null)
                throw new IllegalArgumentException("Invalid receipt fields");
        }
        String key = fields.get("Signer-SPKI-DER"), hash = fields.get("SHA-256");
        if (key == null || hash == null || !hash.matches("[a-f0-9]{64}"))
            throw new IllegalArgumentException("Missing key or hash");
        PublicKey signer = KeyFactory.getInstance("EC").generatePublic(
                new X509EncodedKeySpec(Base64.getDecoder().decode(key)));
        byte[] sig = Base64.getDecoder().decode(text.substring(sigAt + SIG.length(), text.length() - 1));
        return new CaptureReceipt(text, fields, signer, body.getBytes(StandardCharsets.UTF_8), sig);
    }

    boolean validSignature() throws GeneralSecurityException {
        Signature s = Signature.getInstance(ALG);
        s.initVerify(signer);
        s.update(payload);
        return s.verify(signature);
    }

    boolean matches(Digest current) {
        return current.hex.equals(fields.get("SHA-256")) && Long.toString(current.bytes).equals(fields.get("Bytes"));
    }

    static String sourceKind(CaptureReceipt previous, String sourceHash, PublicKey local)
            throws GeneralSecurityException {
        if (previous == null || local == null || sourceHash == null || !MessageDigest.isEqual(local.getEncoded(), previous.signer.getEncoded())
                || !sourceHash.equals(previous.fields.get("SHA-256")) || !previous.validSignature())
            return "imported-or-unverified";
        return ORIGINAL.equals(previous.fields.get("Origin")) ? "signed-camera-original" : "signed-derivative";
    }
}
