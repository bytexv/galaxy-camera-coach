package dev.stillpoint.camera;

import androidx.test.ext.junit.runners.AndroidJUnit4;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;

import java.io.IOException;

import static org.junit.Assert.*;

/** Uses the device JSON reader with in-memory GitHub release metadata only. */
@RunWith(AndroidJUnit4.class)
public final class UpdateReleaseDeviceTest {
    private static final String REPO = "https://github.com/bytexv/galaxy-camera-coach";
    private static final String VERSION = "2.14.3";
    private static final String TAG = "v" + VERSION;
    private static final String NAME = "Stillpoint-" + VERSION + ".apk";
    private static final String PAGE = REPO + "/releases/tag/" + TAG;
    private static final String DOWNLOAD = REPO + "/releases/download/" + TAG + "/" + NAME;

    private static JSONObject asset() throws JSONException {
        return new JSONObject().put("name", NAME).put("state", "uploaded").put("size", 123456789)
                .put("browser_download_url", DOWNLOAD);
    }

    private static JSONObject release() throws JSONException {
        return new JSONObject().put("tag_name", TAG).put("html_url", PAGE)
                .put("draft", false).put("prerelease", false)
                .put("assets", new JSONArray().put(asset()));
    }

    private static void rejected(String input) {
        try {
            UpdateRelease.parse(input);
            fail("Malformed release metadata was accepted");
        } catch (IOException expected) {
            // A single checked error lets the settings screen report an unavailable check.
        }
    }

    @Test public void acceptsExactUploadedApkAlongsideOtherReleaseArtifacts() throws Exception {
        JSONObject checksum = new JSONObject().put("name", NAME + ".sha256")
                .put("state", "uploaded").put("size", 93)
                .put("browser_download_url", DOWNLOAD + ".sha256");
        JSONObject record = release().put("assets", new JSONArray().put(checksum).put(asset()));
        UpdateRelease found = UpdateRelease.parse(record.toString());
        assertEquals(VERSION, found.version);
        assertEquals(PAGE, found.pageUrl);
    }

    @Test public void malformedIncompleteAndTrailingJsonFailClosed() throws Exception {
        String valid = release().toString();
        for (String text : new String[]{"", "null", "[]", "{}", valid.substring(0, valid.length() - 1),
                valid + "junk", valid + "{}"}) rejected(text);
        for (String field : new String[]{"tag_name", "html_url", "draft", "prerelease", "assets"}) {
            JSONObject bad = release();
            bad.remove(field);
            rejected(bad.toString());
        }
    }

    @Test public void draftOrPrereleaseMetadataCannotAnnounceAnUpdate() throws Exception {
        rejected(release().put("draft", true).toString());
        rejected(release().put("prerelease", true).toString());
        for (String tag : new String[]{VERSION, "V" + VERSION, TAG + "-rc.1", TAG + "junk",
                "v2.014.3", "v2.14.3.1", TAG + "+build", "v" + new String(new char[101]).replace('\0', '9') + ".0.0"}) {
            rejected(release().put("tag_name", tag).toString());
        }
    }

    @Test public void releasePageMustBeTheExactOwnerRepoAndTag() throws Exception {
        for (String page : new String[]{PAGE.replace("https:", "http:"), PAGE.replace("github.com", "github.com.example.invalid"),
                PAGE.replace("github.com", "github.com@example.invalid"), PAGE.replace("/bytexv/", "/other-owner/"),
                PAGE.replace("/galaxy-camera-coach/", "/galaxy-camera-coach-next/"), PAGE.replace(TAG, "v1.0.0"),
                PAGE + "?next=https://example.invalid", PAGE + "#different", PAGE + "/", PAGE + "/../other"}) {
            rejected(release().put("html_url", page).toString());
        }
    }

    @Test public void apkLinkMustPointToTheSameReleaseAndArtifact() throws Exception {
        for (String link : new String[]{DOWNLOAD.replace("https:", "http:"),
                DOWNLOAD.replace("github.com", "downloads.example.invalid"),
                DOWNLOAD.replace("/bytexv/", "/other-owner/"), DOWNLOAD.replace(TAG + "/", "v1.0.0/"),
                DOWNLOAD.replace(NAME, "other.apk"), DOWNLOAD + "?next=https://example.invalid",
                DOWNLOAD + "#fragment", DOWNLOAD.replace("/releases/download/", "/releases/tag/")}) {
            JSONObject bad = asset().put("browser_download_url", link);
            rejected(release().put("assets", new JSONArray().put(bad)).toString());
        }
    }

    @Test public void requiresACompletedNonemptyVersionedApk() throws Exception {
        rejected(release().put("assets", new JSONArray()).toString());
        rejected(release().put("assets", "assets").toString());
        for (JSONObject bad : new JSONObject[]{asset().put("state", "starter"),
                asset().put("size", 0), asset().put("size", -1), asset().put("name", NAME + ".sha256"),
                asset().put("name", "Stillpoint-2.14.2.apk"), asset().put("name", NAME.toUpperCase(java.util.Locale.ROOT))}) {
            rejected(release().put("assets", new JSONArray().put(bad)).toString());
        }
        for (String field : new String[]{"state", "size", "name", "browser_download_url"}) {
            JSONObject bad = asset();
            bad.remove(field);
            rejected(release().put("assets", new JSONArray().put(bad)).toString());
        }
    }
}
