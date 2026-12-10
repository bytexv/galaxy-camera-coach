package dev.stillpoint.camera;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.TimeUnit;

/** The lone network request in the application. Never requests a release page or APK. */
final class UpdateTransport {
    static final String ENDPOINT = "https://api.github.com/repos/bytexv/galaxy-camera-coach/releases/latest";
    static final int MAX_BYTES = 256 * 1024;
    private static final int TIMEOUT_MS = 3500;
    private static final long BUDGET_NS = TimeUnit.SECONDS.toNanos(8);

    interface ConnectionFactory { HttpURLConnection open(URL url) throws IOException; }

    private final ConnectionFactory factory;

    UpdateTransport() { this(url -> (HttpURLConnection) url.openConnection()); }

    UpdateTransport(ConnectionFactory factory) { this.factory = factory; }

    static final class Request {
        final boolean automatic;
        volatile boolean canceled;

        Request(boolean automatic) { this.automatic = automatic; }

        void ensureActive() throws InterruptedIOException {
            if (canceled) throw new InterruptedIOException("Canceled update check");
        }
    }

    UpdateRelease fetch(Request request) throws IOException {
        request.ensureActive();
        long start = System.nanoTime();
        HttpURLConnection connection = factory.open(new URL(ENDPOINT));
        try {
            connection.setInstanceFollowRedirects(false);
            connection.setUseCaches(false);
            connection.setAllowUserInteraction(false);
            connection.setRequestMethod("GET");
            connection.setRequestProperty("User-Agent", "StillpointUpdates");
            connection.setRequestProperty("Accept", "application/vnd.github+json");
            connection.setRequestProperty("Accept-Encoding", "identity");
            connection.setConnectTimeout(TIMEOUT_MS);
            connection.setReadTimeout(TIMEOUT_MS);
            request.ensureActive();
            if (connection.getResponseCode() != HttpURLConnection.HTTP_OK
                    || connection.getContentLengthLong() > MAX_BYTES) throw new IOException("Release metadata unavailable");
            try (InputStream body = connection.getInputStream()) {
                ByteArrayOutputStream result = new ByteArrayOutputStream(8192);
                byte[] buffer = new byte[4096];
                while (true) {
                    request.ensureActive();
                    if (System.nanoTime() - start > BUDGET_NS) throw new IOException("Release check timed out");
                    int read = body.read(buffer);
                    if (read < 0) break;
                    if (result.size() + read > MAX_BYTES) throw new IOException("Release metadata too large");
                    result.write(buffer, 0, read);
                }
                request.ensureActive();
                return UpdateRelease.parse(new String(result.toByteArray(), StandardCharsets.UTF_8));
            }
        } finally {
            connection.disconnect();
        }
    }
}
