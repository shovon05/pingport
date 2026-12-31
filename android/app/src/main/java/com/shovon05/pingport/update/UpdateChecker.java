package com.shovon05.pingport.update;

import android.content.Context;
import android.content.SharedPreferences;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Event-driven GitHub Releases update checker (zero background polling/timers).
 * Auto-checks at most once per 6 hours when Home opens; manual checks run immediately.
 * Opens the verified GitHub Release APK link in the browser so Android's system package
 * installer validates the release signature without requiring REQUEST_INSTALL_PACKAGES.
 */
public final class UpdateChecker {
    public static final String REPOSITORY_URL = "https://github.com/shovon05/pingport";
    private static final String LATEST_RELEASE_API = "https://api.github.com/repos/shovon05/pingport/releases/latest";
    private static final String APK_ASSET_NAME = "pingport-android-arm64-v8a.apk";
    private static final String PREFS_NAME = "pingport_updates";
    private static final String KEY_LAST_CHECK_MS = "last_check_ms";
    private static final long MIN_AUTO_CHECK_INTERVAL_MS = 6L * 60L * 60L * 1000L;

    public static final class UpdateInfo {
        public final String version;
        public final String downloadUrl;

        public UpdateInfo(String version, String downloadUrl) {
            this.version = version;
            this.downloadUrl = downloadUrl;
        }
    }

    public interface Callback {
        void onResult(UpdateInfo updateOrNull, String errorOrNull);
    }

    private UpdateChecker() {}

    public static void checkAsync(Context context, String currentVersion, boolean force, Callback callback) {
        SharedPreferences prefs = context.getApplicationContext()
                .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        long now = System.currentTimeMillis();
        long last = prefs.getLong(KEY_LAST_CHECK_MS, 0L);
        if (!force && (now - last) < MIN_AUTO_CHECK_INTERVAL_MS) {
            return;
        }
        prefs.edit().putLong(KEY_LAST_CHECK_MS, now).apply();

        new Thread(() -> {
            HttpURLConnection connection = null;
            try {
                URL url = new URL(LATEST_RELEASE_API);
                connection = (HttpURLConnection) url.openConnection();
                connection.setConnectTimeout(6000);
                connection.setReadTimeout(6000);
                connection.setRequestProperty("Accept", "application/vnd.github+json");
                connection.setRequestProperty("User-Agent", "PingPort-Android/" + currentVersion);
                if (connection.getResponseCode() != 200) {
                    callback.onResult(null, force ? "Could not check GitHub (" + connection.getResponseCode() + ")" : null);
                    return;
                }
                BufferedReader reader = new BufferedReader(
                        new InputStreamReader(connection.getInputStream(), StandardCharsets.UTF_8));
                StringBuilder body = new StringBuilder();
                String line;
                while ((line = reader.readLine()) != null) {
                    body.append(line);
                }
                reader.close();

                JSONObject json = new JSONObject(body.toString());
                String rawTag = json.optString("tag_name", "");
                String releasePage = json.optString("html_url", REPOSITORY_URL + "/releases/latest");
                String latestVersion = rawTag.startsWith("v") ? rawTag.substring(1) : rawTag;
                if (!isVersionNewer(latestVersion, currentVersion)) {
                    callback.onResult(null, null);
                    return;
                }

                String downloadUrl = releasePage;
                JSONArray assets = json.optJSONArray("assets");
                if (assets != null) {
                    for (int i = 0; i < assets.length(); i++) {
                        JSONObject asset = assets.optJSONObject(i);
                        if (asset == null) continue;
                        if (APK_ASSET_NAME.equals(asset.optString("name", ""))) {
                            String candidate = asset.optString("browser_download_url", "");
                            if (candidate.startsWith("https://github.com/")) {
                                downloadUrl = candidate;
                            }
                            break;
                        }
                    }
                }
                callback.onResult(new UpdateInfo(latestVersion, downloadUrl), null);
            } catch (Exception exception) {
                callback.onResult(null, force ? "Update check failed" : null);
            } finally {
                if (connection != null) {
                    connection.disconnect();
                }
            }
        }, "pingport-update-check").start();
    }

    public static boolean isVersionNewer(String candidate, String current) {
        if (candidate == null || current == null || candidate.isEmpty()) {
            return false;
        }
        String[] a = candidate.split("\\.");
        String[] b = current.split("\\.");
        int max = Math.max(a.length, b.length);
        for (int i = 0; i < max; i++) {
            int av = i < a.length ? parseIntSafe(a[i]) : 0;
            int bv = i < b.length ? parseIntSafe(b[i]) : 0;
            if (av != bv) {
                return av > bv;
            }
        }
        return false;
    }

    private static int parseIntSafe(String text) {
        try {
            return Integer.parseInt(text.replaceAll("[^0-9]", ""));
        } catch (NumberFormatException ignored) {
            return 0;
        }
    }
}
