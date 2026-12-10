package dev.stillpoint.camera;

import android.content.Context;
import android.content.SharedPreferences;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

import java.io.IOException;
import java.util.ArrayDeque;
import java.util.Deque;

import static org.junit.Assert.*;

/** Controlled task queues exercise races without networking, sleep, or the real app's preferences. */
@RunWith(AndroidJUnit4.class)
public final class UpdateCheckDeviceTest {
    private final Deque<Runnable> workers = new ArrayDeque<>(), results = new ArrayDeque<>();
    private long now = 10 * 86400000L;
    private int requests, changes;
    private boolean fail;
    private UpdateRelease release;
    private SharedPreferences prefs;
    private UpdateCheck.Session session;
    private UpdateCheck client;

    @Before public void setUp() throws Exception {
        Context app = InstrumentationRegistry.getInstrumentation().getTargetContext();
        prefs = app.getSharedPreferences("update_check_test", Context.MODE_PRIVATE);
        assertTrue(prefs.edit().clear().commit());
        release = release("1.10.0");
        attach("1.1.0");
    }

    @After public void tearDown() {
        client.close();
        assertTrue(prefs.edit().clear().commit());
    }

    private void attach(String installed) {
        session = new UpdateCheck.Session(prefs, installed, request -> {
            request.ensureActive();
            requests++;
            if (fail) throw new IOException("Offline fixture");
            return release;
        }, workers::addLast, results::addLast, () -> now);
        client = new UpdateCheck(session, () -> changes++);
    }

    private static UpdateRelease release(String version) throws Exception {
        String tag = "v" + version, name = "Stillpoint-" + version + ".apk";
        JSONObject asset = new JSONObject().put("name", name).put("size", 50).put("state", "uploaded")
                .put("browser_download_url", UpdateRelease.PROJECT + "/releases/download/" + tag + "/" + name);
        return UpdateRelease.parse(new JSONObject().put("draft", false).put("prerelease", false)
                .put("tag_name", tag).put("html_url", UpdateRelease.PROJECT + "/releases/tag/" + tag)
                .put("assets", new JSONArray().put(asset)).toString());
    }

    private void complete() {
        workers.removeFirst().run();
        results.removeFirst().run();
    }

    @Test public void defaultIsSilentAndManualNewerResultHasOfficialReleasePage() {
        client.checkIfDue();
        assertFalse(client.automatic());
        assertTrue(workers.isEmpty());
        assertEquals(UpdateCheck.Status.IDLE, client.snapshot().status);
        client.checkNow();
        client.checkNow();
        assertEquals(1, workers.size());
        assertEquals(UpdateCheck.Status.CHECKING, client.snapshot().status);
        complete();
        assertEquals(UpdateCheck.Status.AVAILABLE, client.snapshot().status);
        assertEquals("1.10.0", client.snapshot().version);
        assertEquals("https://github.com/bytexv/galaxy-camera-coach/releases/tag/v1.10.0", client.snapshot().releaseUrl);
        assertFalse(client.automatic());
        now += 10 * 86400000L;
        client.checkIfDue();
        assertEquals(1, requests);
        assertTrue(workers.isEmpty());
    }

    @Test public void reopeningAfterFailureCannotBypassDailyLimitAndManualCanRetry() {
        fail = true;
        client.setAutomatic(true);
        client.checkIfDue();
        complete();
        assertEquals(UpdateCheck.Status.UNAVAILABLE, client.snapshot().status);
        client.close();
        attach("1.1.0");
        now += 86400000L - 1;
        client.checkIfDue();
        assertTrue(workers.isEmpty());
        now++;
        client.checkIfDue();
        complete();
        assertEquals(2, requests);
        client.checkIfDue();
        assertTrue(workers.isEmpty());
        fail = false;
        client.checkNow();
        complete();
        assertEquals(UpdateCheck.Status.AVAILABLE, client.snapshot().status);
        assertTrue(client.automatic());
    }

    @Test public void optOutDiscardsCompletedAutomaticResultAndQueuesOnlyOneManualRequest() {
        client.setAutomatic(true);
        client.checkIfDue();
        workers.removeFirst().run();
        client.setAutomatic(false);
        client.checkNow();
        client.checkNow();
        results.removeFirst().run();
        assertEquals(1, workers.size());
        assertEquals(UpdateCheck.Status.CHECKING, client.snapshot().status);
        assertFalse(prefs.contains("available_version"));
        complete();
        assertEquals(2, requests);
        assertEquals(UpdateCheck.Status.AVAILABLE, client.snapshot().status);
        assertFalse(client.automatic());
        assertTrue(workers.isEmpty());
    }

    @Test public void optOutBeforeQueuedAutomaticRequestMakesNoConnection() {
        client.setAutomatic(true);
        client.checkIfDue();
        client.setAutomatic(false);
        complete();
        assertEquals(0, requests);
        assertEquals(UpdateCheck.Status.IDLE, client.snapshot().status);
        assertFalse(prefs.contains("available_version"));
        client.setAutomatic(true);
        client.checkIfDue();
        complete();
        assertEquals(1, requests);
    }

    @Test public void explicitManualTapCanShareAutomaticRequestWithoutEnablingFutureChecks() {
        client.setAutomatic(true);
        client.checkIfDue();
        client.checkNow();
        client.setAutomatic(false);
        complete();
        assertEquals(1, requests);
        assertEquals(UpdateCheck.Status.AVAILABLE, client.snapshot().status);
        assertFalse(client.automatic());
        now += 2 * 86400000L;
        client.checkIfDue();
        assertTrue(workers.isEmpty());
    }

    @Test public void oldOrEqualVersionsCannotProduceLinkOrRememberedUpdate() throws Exception {
        client.checkNow();
        complete();
        assertTrue(prefs.contains("available_version"));
        for (String version : new String[]{"1.1.0", "1.0.9"}) {
            release = release(version);
            client.checkNow();
            complete();
            assertEquals(UpdateCheck.Status.CURRENT, client.snapshot().status);
            assertEquals("", client.snapshot().releaseUrl);
            assertFalse(prefs.contains("available_version"));
        }
        prefs.edit().putString("available_version", "https://elsewhere.invalid").commit();
        client.close();
        attach("1.1.0");
        assertEquals("", client.snapshot().releaseUrl);
    }

    @Test public void rotationSharesWorkAndDetachesOldObserver() {
        client.checkNow();
        int earlier = changes;
        client.close();
        final int[] newChanges = {0};
        client = new UpdateCheck(session, () -> newChanges[0]++);
        client.checkNow();
        assertEquals(1, workers.size());
        complete();
        assertEquals(1, requests);
        assertEquals(earlier, changes);
        assertEquals(1, newChanges[0]);
        assertEquals(UpdateCheck.Status.AVAILABLE, client.snapshot().status);
    }
}
