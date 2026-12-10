package dev.stillpoint.camera;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.json.JSONTokener;

import java.io.IOException;
import java.util.regex.Pattern;

/** Only a stable, numbered release of our repository with its uploaded APK qualifies. */
final class UpdateRelease {
    static final String PROJECT = "https://github.com/bytexv/galaxy-camera-coach";
    private static final Pattern VERSION = Pattern.compile("(?:0|[1-9][0-9]*)\\.(?:0|[1-9][0-9]*)\\.(?:0|[1-9][0-9]*)");
    private static final long DAY = 24L * 60 * 60 * 1000;

    final String version;
    final String pageUrl;

    private UpdateRelease(String version) {
        this.version = version;
        pageUrl = page(version);
    }

    static boolean due(long nowMs, long lastMs) {
        if (nowMs <= 0 || lastMs < 0 || nowMs < lastMs) return false;
        return lastMs == 0 || nowMs - lastMs >= DAY;
    }

    static int compare(String first, String second) {
        if (!valid(first) || !valid(second)) throw new IllegalArgumentException("Expected a stable numeric version");
        String[] a = first.split("\\."), b = second.split("\\.");
        for (int i = 0; i < 3; i++) {
            int order = Integer.compare(a[i].length(), b[i].length());
            if (order == 0) order = a[i].compareTo(b[i]);
            if (order != 0) return Integer.signum(order);
        }
        return 0;
    }

    static String page(String version) {
        if (!valid(version)) throw new IllegalArgumentException("Invalid release version");
        return PROJECT + "/releases/tag/v" + version;
    }

    private static boolean valid(String value) {
        return value != null && value.length() <= 100 && VERSION.matcher(value).matches();
    }

    static UpdateRelease parse(String json) throws IOException {
        if (json == null || json.length() > UpdateTransport.MAX_BYTES) throw invalid();
        try {
            JSONTokener tokener = new JSONTokener(json);
            Object item = tokener.nextValue();
            if (!(item instanceof JSONObject) || tokener.nextClean() != 0) throw invalid();
            JSONObject object = (JSONObject) item;
            if (!Boolean.FALSE.equals(object.opt("draft")) || !Boolean.FALSE.equals(object.opt("prerelease"))) throw invalid();
            Object rawTag = object.opt("tag_name");
            if (!(rawTag instanceof String)) throw invalid();
            String tag = (String) rawTag;
            if (!tag.startsWith("v")) throw invalid();
            String version = tag.substring(1);
            if (!valid(version) || !page(version).equals(object.opt("html_url"))) throw invalid();
            String apk = "Stillpoint-" + version + ".apk";
            String assetUrl = PROJECT + "/releases/download/" + tag + "/" + apk;
            JSONArray assets = object.getJSONArray("assets");
            boolean found = false;
            for (int i = 0; i < assets.length(); i++) {
                JSONObject asset = assets.optJSONObject(i);
                if (asset == null || !apk.equals(asset.opt("name"))) continue;
                Object size = asset.opt("size");
                if (found || !"uploaded".equals(asset.opt("state"))
                        || !(size instanceof Number) || ((Number) size).longValue() < 1
                        || !assetUrl.equals(asset.opt("browser_download_url"))) throw invalid();
                found = true;
            }
            if (!found) throw invalid();
            return new UpdateRelease(version);
        } catch (JSONException malformed) {
            throw new IOException("Invalid release response", malformed);
        }
    }

    private static IOException invalid() { return new IOException("Invalid release response"); }
}
