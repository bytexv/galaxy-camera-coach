package dev.stillpoint.camera;

import org.junit.Test;
import static org.junit.Assert.*;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.spec.ECGenParameterSpec;
import java.util.LinkedHashMap;
import java.util.Map;

public class CaptureReceiptTest {
    static KeyPair key() throws Exception {
        KeyPairGenerator gen = KeyPairGenerator.getInstance("EC");
        gen.initialize(new ECGenParameterSpec("secp256r1"));
        return gen.generateKeyPair();
    }
    static CaptureReceipt.Digest digest(String data) throws Exception {
        return CaptureReceipt.digest(new ByteArrayInputStream(data.getBytes(StandardCharsets.UTF_8)));
    }
    static String receipt(KeyPair pair, String kind, String data) throws Exception {
        Map<String,String> fields = new LinkedHashMap<>();
        CaptureReceipt.Digest digest = digest(data);
        fields.put("Origin", kind);
        fields.put("Bytes", Long.toString(digest.bytes));
        fields.put("SHA-256", digest.hex);
        return CaptureReceipt.sign(fields, pair);
    }
    @Test public void checksSignatureAndEveryMediaByte() throws Exception {
        String text = receipt(key(), CaptureReceipt.ORIGINAL, "abc");
        CaptureReceipt r = CaptureReceipt.parse(text);
        assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad", r.fields.get("SHA-256"));
        assertTrue(r.validSignature());
        assertTrue(r.matches(digest("abc")));
        assertFalse(r.matches(digest("acb")));
        assertFalse(r.matches(digest("abcd")));
    }
    @Test public void alteredOriginFailsSignature() throws Exception {
        String text = receipt(key(), CaptureReceipt.EDIT, "file");
        CaptureReceipt r = CaptureReceipt.parse(text.replace(CaptureReceipt.EDIT, CaptureReceipt.ORIGINAL));
        assertFalse(r.validSignature());
    }
    @Test public void editSourceRequiresKnownValidLocalReceiptAndExactInput() throws Exception {
        KeyPair local = key(), other = key();
        CaptureReceipt orig = CaptureReceipt.parse(receipt(local, CaptureReceipt.ORIGINAL, "file"));
        CaptureReceipt edit = CaptureReceipt.parse(receipt(local, CaptureReceipt.EDIT, "file"));
        String hash = digest("file").hex;
        assertEquals("signed-camera-original", CaptureReceipt.sourceKind(orig, hash, local.getPublic()));
        assertEquals("signed-derivative", CaptureReceipt.sourceKind(edit, hash, local.getPublic()));
        assertEquals("imported-or-unverified", CaptureReceipt.sourceKind(null, hash, local.getPublic()));
        assertEquals("imported-or-unverified", CaptureReceipt.sourceKind(orig, hash, other.getPublic()));
        assertEquals("imported-or-unverified", CaptureReceipt.sourceKind(orig, digest("changed").hex, local.getPublic()));
        assertEquals("imported-or-unverified", CaptureReceipt.sourceKind(orig, null, local.getPublic()));
    }
    @Test(expected=IllegalArgumentException.class) public void repeatedFieldRejected() throws Exception {
        String text = receipt(key(), CaptureReceipt.EDIT, "file");
        CaptureReceipt.parse(text.replace("Bytes: ", "Origin: duplicate\nBytes: "));
    }
}
