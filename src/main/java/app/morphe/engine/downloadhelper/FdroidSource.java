// MIT licensed upstream source: https://github.com/GeneralZyonix/morphe-download-helper/blob/main/app/src/main/java/be/alterra/morphehelper/FdroidSource.java
// Adapted for JVM/Desktop (package, Android TextUtils import only).
package app.morphe.engine.downloadhelper;


import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.IOException;
import java.net.URLEncoder;

/**
 * F-Droid package API resolver. Kept out of the download activity so the
 * package-selection rules can be read and changed on their own.
 */
final class FdroidSource {

    /** The few activity services this resolver needs. */
    interface Host {
        String httpGet(String url, String referer) throws IOException;

        boolean matchesRequestedVersion(String name, long code,
                                        String version, long[] codes);

        File download(String url, String referer, String pkg,
                      String version, String fileType) throws IOException;
    }

    private FdroidSource() {
    }

    static java.util.List<HelperFacade.Candidate> candidates(String pkg, String version,
            long[] codes, Host host) throws IOException {
        String body = host.httpGet("https://f-droid.org/api/v1/packages/"
                + URLEncoder.encode(pkg, "UTF-8"), null);
        try {
            JSONObject root = new JSONObject(body);
            JSONArray packages = root.getJSONArray("packages");
            long suggested = root.optLong("suggestedVersionCode", -1);
            java.util.List<HelperFacade.Candidate> results = new java.util.ArrayList<>();
            String suggestedVersion = "";
            if (version.isEmpty()) {
                for (int i = 0; i < packages.length(); i++) {
                    JSONObject entry = packages.getJSONObject(i);
                    if (entry.optLong("versionCode", -1) == suggested) {
                        suggestedVersion = entry.optString("versionName");
                        break;
                    }
                }
            }
            for (int i = 0; i < packages.length(); i++) {
                JSONObject entry = packages.getJSONObject(i);
                long code = entry.optLong("versionCode", -1);
                String release = entry.optString("versionName");
                if (version.isEmpty() && !ReleaseVersion.isStable(release)
                        && (release.isBlank() || !release.equals(suggestedVersion))) continue;
                if (code <= 0 || !host.matchesRequestedVersion(release, code, version, codes)) continue;
                String name = entry.optString("apkName", pkg + "_" + code + ".apk");
                if (!name.matches("[A-Za-z0-9._+-]+\\.apk")) continue;
                results.add(new HelperFacade.Candidate("https://f-droid.org/repo/" + name, "apk",
                        "https://f-droid.org", code, HelperFacade.abiHint(entry), null, release));
            }
            if (version.isEmpty()) {
                results.sort(java.util.Comparator
                        .comparing((HelperFacade.Candidate entry) -> entry.buildCode != suggested)
                        .thenComparing(java.util.Comparator.comparingLong(
                                (HelperFacade.Candidate entry) -> entry.buildCode).reversed()));
            }
            return results;
        } catch (JSONException e) {
            throw new IOException("F-Droid response parse failed", e);
        }
    }

    static File resolve(String pkg, String version, long[] versionCodes,
                        String fileType, Host host) throws IOException {
        String apiUrl = "https://f-droid.org/api/v1/packages/"
                + URLEncoder.encode(pkg, "UTF-8");
        String json = host.httpGet(apiUrl, null);
        try {
            JSONObject root = new JSONObject(json);
            JSONArray packages = root.optJSONArray("packages");
            if (packages == null || packages.length() == 0) {
                throw new IOException("F-Droid has no packages");
            }

            boolean noVersionRequested = TextUtils.isEmpty(version)
                    && (versionCodes == null || versionCodes.length == 0);
            JSONObject selected = null;
            for (int i = 0; i < packages.length(); i++) {
                JSONObject entry = packages.getJSONObject(i);
                String entryVersion = entry.optString("versionName", "");
                long entryCode = entry.optLong("versionCode", -1);
                if (!noVersionRequested && host.matchesRequestedVersion(
                        entryVersion, entryCode, version, versionCodes)) {
                    selected = entry;
                    break;
                }
            }

            if (selected == null && noVersionRequested) {
                int suggested = root.optInt("suggestedVersionCode", -1);
                for (int i = 0; i < packages.length(); i++) {
                    JSONObject entry = packages.getJSONObject(i);
                    if (entry.optLong("versionCode", -1) == suggested) {
                        selected = entry;
                        break;
                    }
                }
                if (selected == null) {
                    selected = packages.getJSONObject(0);
                }
            }

            if (selected == null) {
                throw new IOException("Requested version not found on F-Droid");
            }
            long selectedCode = selected.optLong("versionCode", -1);
            String apkName = selected.optString("apkName", "");
            if (TextUtils.isEmpty(apkName)) {
                if (selectedCode <= 0) {
                    throw new IOException("F-Droid package has no APK");
                }
                apkName = pkg + "_" + selectedCode + ".apk";
            }
            return host.download("https://f-droid.org/repo/" + apkName,
                    "https://f-droid.org", pkg, version, fileType);
        } catch (JSONException e) {
            throw new IOException("F-Droid response parse failed", e);
        }
    }
}
