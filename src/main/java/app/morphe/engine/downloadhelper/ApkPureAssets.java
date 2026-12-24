// MIT licensed upstream source: https://github.com/GeneralZyonix/morphe-download-helper/blob/main/app/src/main/java/be/alterra/morphehelper/ApkPureAssets.java
// Adapted for JVM/Desktop (package, Android utility adapters).
package app.morphe.engine.downloadhelper;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

/**
 * Pure selection helpers for APKPure's mobile version API.
 *
 * <p>APKPure lists both standalone APK and split XAPK assets, and the same
 * version code can appear multiple times with different native ABIs. For apps
 * such as Instagram the standalone asset is only {@code base.apk}, which cannot
 * be installed on its own, so split requests must never accept it.</p>
 */
final class ApkPureAssets {

    static final class Asset {
        final String url;
        final String type;
        final String versionName;
        final long versionCode;
        final long size;
        final String nativeCode;

        Asset(String url, String type, String versionName, long versionCode, long size) {
            this(url, type, versionName, versionCode, size, "");
        }

        Asset(String url, String type, String versionName, long versionCode, long size,
              String nativeCode) {
            this.url = url;
            this.type = type;
            this.versionName = versionName;
            this.versionCode = versionCode;
            this.size = size;
            this.nativeCode = nativeCode == null ? "" : nativeCode;
        }

        boolean split() {
            return "XAPK".equalsIgnoreCase(type) || "APKS".equalsIgnoreCase(type);
        }
    }

    /** Selection result with enough diagnostics to explain an empty pick. */
    static final class Selection {
        final Asset asset;
        final boolean sawMatchingVersion;
        final boolean sawSplitAsset;

        Selection(Asset asset, boolean sawMatchingVersion, boolean sawSplitAsset) {
            this.asset = asset;
            this.sawMatchingVersion = sawMatchingVersion;
            this.sawSplitAsset = sawSplitAsset;
        }
    }

    private ApkPureAssets() {
    }

    static Asset pick(JSONArray list, String requestedName, long[] requestedCodes,
                      boolean splitRequested) {
        return select(list, requestedName, requestedCodes, splitRequested, null).asset;
    }

    static Asset pick(JSONArray list, String requestedName, long[] requestedCodes,
                      boolean splitRequested, String[] deviceAbis) {
        return select(list, requestedName, requestedCodes, splitRequested,
                deviceAbis).asset;
    }

    /**
     * Returns the best matching asset. Split requests only match split assets;
     * plain APK requests prefer a standalone APK and fall back to a split
     * asset when that is all APKPure has. Assets whose {@code native_code}
     * cannot run on the device are skipped, and the device's preferred ABI
     * order wins when the same build is listed for several architectures.
     */
    static Selection select(JSONArray list, String requestedName, long[] requestedCodes,
                            boolean splitRequested, String[] deviceAbis) {
        if (list == null) {
            return new Selection(null, false, false);
        }
        Asset best = null;
        int bestScore = Integer.MIN_VALUE;
        boolean sawMatchingVersion = false;
        boolean sawSplitAsset = false;
        for (int i = 0; i < list.length(); i++) {
            JSONObject item = list.optJSONObject(i);
            if (item == null) {
                continue;
            }
            String version = item.optString("version_name", "").trim();
            long code = parseCode(item.optString("version_code", ""));
            if (!matches(version, code, requestedName, requestedCodes)) {
                continue;
            }
            JSONObject asset = item.optJSONObject("asset");
            if (asset == null || asset.optString("url", "").isEmpty()) {
                continue;
            }
            sawMatchingVersion = true;
            Asset candidate = new Asset(
                    asset.optString("url"),
                    asset.optString("type", "APK"),
                    version,
                    code,
                    asset.optLong("size", 0),
                    parseNativeCode(item));
            if (candidate.split()) {
                sawSplitAsset = true;
            }
            if (splitRequested && !candidate.split()) {
                continue;
            }
            int abiScore = abiScore(candidate.nativeCode, deviceAbis);
            if (abiScore < 0) {
                continue;
            }
            int typeScore = candidate.split() ? (splitRequested ? 2 : 0) : 1;
            int score = typeScore * 1000 + abiScore;
            if (score > bestScore) {
                bestScore = score;
                best = candidate;
            }
        }
        return new Selection(best, sawMatchingVersion, sawSplitAsset);
    }

    private static int abiScore(String nativeCode, String[] deviceAbis) {
        List<String> nativeAbis = splitNativeCode(nativeCode);
        List<String> device = new ArrayList<>();
        if (deviceAbis != null) {
            for (String value : deviceAbis) {
                String normalized = normalizeAbi(value);
                if (!normalized.isEmpty() && !device.contains(normalized)) {
                    device.add(normalized);
                }
            }
        }
        if (nativeAbis.isEmpty() || device.isEmpty()) {
            return 0;
        }
        for (int i = 0; i < device.size(); i++) {
            if (nativeAbis.contains(device.get(i))) {
                return device.size() - i;
            }
        }
        return -1;
    }

    private static List<String> splitNativeCode(String value) {
        List<String> result = new ArrayList<>();
        if (value == null || value.isEmpty()) {
            return result;
        }
        for (String token : value.split(",")) {
            String normalized = normalizeAbi(token);
            if (!normalized.isEmpty() && !result.contains(normalized)) {
                result.add(normalized);
            }
        }
        return result;
    }

    private static String parseNativeCode(JSONObject item) {
        Object raw = item.opt("native_code");
        if (raw == null || raw == JSONObject.NULL) {
            return "";
        }
        List<String> values = new ArrayList<>();
        if (raw instanceof JSONArray) {
            JSONArray array = (JSONArray) raw;
            for (int i = 0; i < array.length(); i++) {
                for (String token : array.optString(i, "").split("[, ]+")) {
                    addNativeCode(values, token);
                }
            }
        } else if (raw instanceof String) {
            for (String token : String.valueOf(raw).split("[, ]+")) {
                addNativeCode(values, token);
            }
        } else {
            addNativeCode(values, String.valueOf(raw));
        }
        return String.join(",", values);
    }

    private static void addNativeCode(List<String> values, String value) {
        String normalized = normalizeAbi(value);
        if (!normalized.isEmpty() && !values.contains(normalized)) {
            values.add(normalized);
        }
    }

    private static String normalizeAbi(String value) {
        return value == null ? "" : value.trim().toLowerCase(Locale.US);
    }

    static java.util.List<HelperFacade.Candidate> candidates(
            JSONArray list, String version, long[] codes) {
        java.util.List<HelperFacade.Candidate> results = new java.util.ArrayList<>();
        for (int i = 0; i < list.length(); i++) {
            JSONObject item = list.optJSONObject(i);
            if (item == null) continue;
            long code = parseCode(item.optString("version_code"));
            String name = item.optString("version_name").trim();
            if (version.isEmpty() && (!ReleaseVersion.isStable(name) || item.optBoolean("is_beta"))) continue;
            if (!matches(name, code, version, codes)) continue;
            JSONObject asset = item.optJSONObject("asset");
            if (asset == null || asset.optString("url").isBlank()) continue;
            // Keep every matching build for the user's desktop architecture order.
            String nativeCode = parseNativeCode(item);
            String hint = nativeCode.isEmpty() ? HelperFacade.abiHint(item, asset) : nativeCode;
            results.add(new HelperFacade.Candidate(asset.optString("url"),
                    asset.optString("type", "apk").toLowerCase(java.util.Locale.ROOT),
                    "https://apkpure.com/", code, hint, null, name));
        }
        return results;
    }

    private static boolean matches(String actualName, long actualCode,
                                   String requestedName, long[] requestedCodes) {
        if (requestedCodes != null && requestedCodes.length > 0
                && !contains(requestedCodes, actualCode)) {
            return false;
        }
        return requestedName == null || requestedName.isEmpty()
                || actualName.isEmpty()
                || normalize(actualName).equalsIgnoreCase(normalize(requestedName));
    }

    private static boolean contains(long[] values, long target) {
        for (long value : values) {
            if (value == target) {
                return true;
            }
        }
        return false;
    }

    private static long parseCode(String value) {
        try {
            return Long.parseLong(value.trim());
        } catch (Exception ignored) {
            return -1;
        }
    }

    private static String normalize(String value) {
        String result = value.trim().replace(" ", "");
        while (result.startsWith("v") || result.startsWith("V")) {
            result = result.substring(1);
        }
        return result;
    }
}
