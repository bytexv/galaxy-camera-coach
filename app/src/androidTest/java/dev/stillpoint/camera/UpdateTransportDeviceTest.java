package dev.stillpoint.camera;

import androidx.test.ext.junit.runners.AndroidJUnit4;

import org.junit.Test;
import org.junit.runner.RunWith;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

import static org.junit.Assert.*;

/** All requests terminate at the injected in-memory connection. No sockets are opened. */
@RunWith(AndroidJUnit4.class)
public final class UpdateTransportDeviceTest {
    private static final String EXPECTED_ENDPOINT =
            "https://api.github.com/repos/bytexv/galaxy-camera-coach/releases/latest";
    private static final String PROJECT = "https://github.com/bytexv/galaxy-camera-coach";
    private static final int BYTE_CAP = 256 * 1024;

    private static byte[] metadata() {
        String page = PROJECT + "/releases/tag/v1.2.3";
        String download = PROJECT + "/releases/download/v1.2.3/Stillpoint-1.2.3.apk";
        return ("{\"draft\":false,\"prerelease\":false,\"tag_name\":\"v1.2.3\","
                + "\"html_url\":\"" + page + "\",\"assets\":[{\"state\":\"uploaded\","
                + "\"size\":123,\"name\":\"Stillpoint-1.2.3.apk\",\"browser_download_url\":\""
                + download + "\"}]}").getBytes(StandardCharsets.UTF_8);
    }

    private static final class Body extends ByteArrayInputStream {
        boolean closed;
        int bytesRead;

        Body(byte[] bytes) { super(bytes); }

        @Override public synchronized int read(byte[] out, int offset, int length) {
            int n = super.read(out, offset, Math.min(1024, length));
            if (n > 0) bytesRead += n;
            return n;
        }

        @Override public void close() throws IOException {
            closed = true;
            super.close();
        }
    }

    private static final class FakeConnection extends HttpURLConnection {
        final int code;
        final long declaredLength;
        final Body body;
        final Map<String, String> headers = new HashMap<>();
        int statusReads, openedBodies, disconnects;

        FakeConnection(URL url, int code, long length, Body data) {
            super(url);
            this.code = code;
            declaredLength = length;
            body = data;
        }

        @Override public void connect() { }
        @Override public boolean usingProxy() { return false; }
        @Override public void disconnect() { disconnects++; }
        @Override public int getResponseCode() { statusReads++; return code; }
        @Override public long getContentLengthLong() { return declaredLength; }
        @Override public String getHeaderField(String key) {
            return code == 302 && "Location".equalsIgnoreCase(key)
                    ? "https://example.invalid/redirect" : null;
        }
        @Override public void setRequestProperty(String name, String value) {
            headers.put(name.toLowerCase(Locale.ROOT), value);
        }
        @Override public void addRequestProperty(String name, String value) {
            setRequestProperty(name, value);
        }
        @Override public InputStream getInputStream() {
            openedBodies++;
            return body;
        }
    }

    private static final class Endpoint implements UpdateTransport.ConnectionFactory {
        final int code;
        final long declaredLength;
        final Body body;
        FakeConnection connection;
        int opens;

        Endpoint(int code, long length, byte[] response) {
            this.code = code;
            declaredLength = length;
            body = new Body(response);
        }

        @Override public HttpURLConnection open(URL url) {
            opens++;
            assertEquals("Only the fixed GitHub metadata endpoint may be opened", EXPECTED_ENDPOINT, url.toExternalForm());
            connection = new FakeConnection(url, code, declaredLength, body);
            return connection;
        }
    }

    private static UpdateRelease fetch(Endpoint endpoint) throws IOException {
        return new UpdateTransport(endpoint).fetch(new UpdateTransport.Request(false));
    }

    private static void rejected(Endpoint endpoint) {
        try {
            fetch(endpoint);
            fail("Expected a checked transport failure");
        } catch (IOException expected) {
            assertEquals(1, endpoint.opens);
            assertEquals("Always disconnect after an opened request", 1, endpoint.connection.disconnects);
        }
    }

    @Test public void fetchUsesOnlyAnonymousBoundedGetAndParsesMetadata() throws Exception {
        byte[] bytes = metadata();
        Endpoint endpoint = new Endpoint(200, bytes.length, bytes);
        UpdateRelease release = fetch(endpoint);
        assertEquals("1.2.3", release.version);
        assertEquals(PROJECT + "/releases/tag/v1.2.3", release.pageUrl);
        FakeConnection c = endpoint.connection;
        assertEquals(1, endpoint.opens);
        assertEquals(1, c.statusReads);
        assertEquals("GET", c.getRequestMethod());
        assertFalse(c.getInstanceFollowRedirects());
        assertFalse(c.getUseCaches());
        assertFalse(c.getAllowUserInteraction());
        assertTrue(c.getConnectTimeout() > 0 && c.getConnectTimeout() <= 5000);
        assertTrue(c.getReadTimeout() > 0 && c.getReadTimeout() <= 5000);
        Map<String, String> expectedHeaders = new HashMap<>();
        expectedHeaders.put("user-agent", "StillpointUpdates");
        expectedHeaders.put("accept", "application/vnd.github+json");
        expectedHeaders.put("accept-encoding", "identity");
        assertEquals("No credentials, cookies, identifiers, or other app headers", expectedHeaders, c.headers);
        assertEquals(bytes.length, endpoint.body.bytesRead);
        assertTrue(endpoint.body.closed);
        assertEquals(1, c.disconnects);
    }

    @Test public void redirectDoesNotOpenALocationOrConsumeItsBody() {
        Endpoint endpoint = new Endpoint(302, -1, metadata());
        rejected(endpoint);
        assertFalse(endpoint.connection.getInstanceFollowRedirects());
        assertEquals(0, endpoint.connection.openedBodies);
    }

    @Test public void declaredOversizeRejectedBeforeAnyBodyIsOpened() {
        Endpoint endpoint = new Endpoint(200, BYTE_CAP + 1, metadata());
        rejected(endpoint);
        assertEquals(0, endpoint.connection.openedBodies);
    }

    @Test public void chunkedOversizeIsStoppedDuringReadAndClosed() {
        byte[] excessive = new byte[BYTE_CAP * 3];
        Arrays.fill(excessive, (byte) ' ');
        byte[] valid = metadata();
        System.arraycopy(valid, 0, excessive, 0, valid.length);
        Endpoint endpoint = new Endpoint(200, -1, excessive);
        rejected(endpoint);
        assertEquals(1, endpoint.connection.openedBodies);
        assertTrue(endpoint.body.bytesRead > BYTE_CAP);
        assertTrue("Do not buffer the rest of an oversized chunked response",
                endpoint.body.bytesRead <= BYTE_CAP + 4096);
        assertTrue(endpoint.body.closed);
    }

    @Test public void canceledRequestNeverOpensAConnection() throws IOException {
        Endpoint endpoint = new Endpoint(200, -1, metadata());
        UpdateTransport.Request request = new UpdateTransport.Request(true);
        request.canceled = true;
        try {
            new UpdateTransport(endpoint).fetch(request);
            fail("Expected interrupted update check");
        } catch (InterruptedIOException expected) {
            assertEquals(0, endpoint.opens);
        }
    }

    @Test public void malformedMetadataClosesBodyAndDisconnects() {
        Endpoint endpoint = new Endpoint(200, -1, "{bad".getBytes(StandardCharsets.UTF_8));
        rejected(endpoint);
        assertEquals(1, endpoint.connection.openedBodies);
        assertTrue(endpoint.body.closed);
    }
}
