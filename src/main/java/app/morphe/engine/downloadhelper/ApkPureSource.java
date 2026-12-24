// MIT licensed upstream source: https://github.com/GeneralZyonix/morphe-download-helper/blob/main/app/src/main/java/be/alterra/morphehelper/ApkPureSource.java
// Adapted for JVM/Desktop (package, Android utility adapters).
package app.morphe.engine.downloadhelper;


import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.IOException;
import java.net.URLEncoder;

import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;

/**
 * APKPure's app API resolver. Kept out of the download activity so version
 * selection can be read and tested without the WebView or UI.
 */
final class ApkPureSource {

    /** APKPure app API used to resolve versions without the WebView. */
    private static final String API =
            "https://tapi.pureapk.com/v3/get_app_his_version";

    interface Host {
        OkHttpClient metadataClient();

        boolean isSplitType(String fileType);

        boolean allowSplitArchive();

        boolean preferGitHubRelease();
    }

    private ApkPureSource() {
    }

    static ApkPureAssets.Asset resolveAsset(String pkg, String version,
                                            long[] versionCodes,
                                            String fileType, String[] deviceAbis,
                                            Host host)
            throws IOException {
        JSONArray list = versions(pkg, host);
        boolean splitRequested = host.isSplitType(fileType);
        ApkPureAssets.Selection selection = ApkPureAssets.select(
                list, version, versionCodes, splitRequested, deviceAbis);
        ApkPureAssets.Asset best = selection.asset;
        if (best == null) {
            if (!selection.sawMatchingVersion) {
                throw new IOException(splitRequested
                        ? "No split archive found for this version on APKPure"
                        : "Requested version not found on APKPure");
            }
            if (splitRequested && !selection.sawSplitAsset) {
                throw new IOException(
                        "No split archive found for this version on APKPure");
            }
            throw new IOException(
                    "No compatible ABI build found on APKPure for this version");
        }
        if (best.split() && !host.allowSplitArchive() && !splitRequested) {
            throw new IOException(
                    "APKPure only has a split archive for this version");
        }
        if (best.split() && host.preferGitHubRelease() && !splitRequested) {
            throw new IOException("APKPure only has a split archive; "
                    + "keeping the GitHub release for this patch source");
        }

        HelperLog.info("APKPure API asset: " + best.versionName
                + " code=" + best.versionCode
                + " type=" + best.type + " size=" + best.size
                + (best.nativeCode.isEmpty() ? "" : " native=" + best.nativeCode));
        return best;
    }

    static JSONArray versions(String pkg, Host host) throws IOException {
        String url = API + "?package_name="
                + URLEncoder.encode(pkg, "UTF-8") + "&hl=en";
        Request request = new Request.Builder()
                .url(url)
                .header("User-Agent", "APKPure/3.20.0 (Android 14)")
                .header("Ual-Access-Businessid", "projecta")
                .header("Ual-Access-ProjectA",
                        "{\"device_info\":{\"os_ver\":\"34\"}}")
                .header("Accept", "application/json")
                .build();

        HelperLog.info("APKPure API " + url);
        String body;
        try (Response response = host.metadataClient()
                .newCall(request).execute()) {
            HelperLog.info("APKPure API -> HTTP " + response.code());
            if (!response.isSuccessful()) {
                throw new IOException(
                        "HTTP " + response.code() + " from APKPure API");
            }
            ResponseBody responseBody = response.body();
            body = responseBody == null ? "" : responseBody.string();
        }

        JSONObject root;
        try {
            root = new JSONObject(body);
        } catch (JSONException e) {
            throw new IOException("APKPure API returned invalid JSON", e);
        }
        JSONArray list = root.optJSONArray("version_list");
        if (list == null || list.length() == 0) {
            throw new IOException("APKPure API returned no versions");
        }

        return list;
    }
}
