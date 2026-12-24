// MIT licensed upstream source: https://github.com/GeneralZyonix/morphe-download-helper/blob/main/app/src/main/java/be/alterra/morphehelper/ApkMirrorSearch.java
// Adapted for JVM/Desktop (package, Android utility adapters).
package app.morphe.engine.downloadhelper;

import java.io.IOException;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Parsing helpers for APKMirror search results and app pages.
 *
 * <p>APKMirror search returns direct release links rather than app links, and
 * the page also contains "latest uploads" widgets. A plain "first release
 * link" therefore picks the wrong app surprisingly often. These helpers score
 * every candidate by the app slug, the requested name, and the package tokens
 * before choosing one.</p>
 */
final class ApkMirrorSearch {

    private static final Pattern RELEASE_LINK = Pattern.compile(
            "<a class=\"fontBlack\" href=\"([^\"]+)\"[^>]*>([^<]+)</a>",
            Pattern.CASE_INSENSITIVE | Pattern.DOTALL);
    private static final Pattern PLAY_LINK = Pattern.compile(
            "play\\.google\\.com/store/apps/details\\?id=([A-Za-z0-9._]+)",
            Pattern.CASE_INSENSITIVE);
    private static final Set<String> GENERIC = new HashSet<>(Arrays.asList(
            "com", "org", "net", "android", "google", "app", "apps", "mobile",
            "client", "release", "beta", "free", "pro", "plus", "lite", "inc",
            "llc", "co", "io", "the", "and", "for", "with"));
    private static final Pattern VARIANT_ANDROID = Pattern.compile(
            "Android\\s+(\\d+(?:\\.\\d+)?L?)\\s*\\+",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern VARIANT_MIN_API = Pattern.compile(
            "Min:[\\s\\S]{0,120}?Android\\s+[^<(]{0,30}\\([^)]*API\\s+(\\d+)\\)",
            Pattern.CASE_INSENSITIVE | Pattern.DOTALL);
    private static final Pattern PAGE_TITLE = Pattern.compile(
            "<title[^>]*>([\\s\\S]*?)</title>",
            Pattern.CASE_INSENSITIVE);

    private ApkMirrorSearch() {
    }

    /**
     * Returns the best release URL in an APKMirror search result page.
     *
     * <p>The first release is kept as a fallback for apps whose public name
     * differs from their APKMirror slug. The caller verifies the app page
     * against the Play Store package before downloading, so a bad fallback is
     * rejected instead of producing a wrong APK.</p>
     */
    static String findBestVersionUrl(String html, String appName, String pkg,
                                     String version) {
        if (html == null || html.isEmpty()) {
            return null;
        }
        Matcher matcher = RELEASE_LINK.matcher(html);
        String best = null;
        int bestScore = -1;
        String first = null;
        while (matcher.find()) {
            String href = decode(matcher.group(1));
            String text = decode(matcher.group(2));
            if (href.isEmpty() || !href.contains("-release/")) {
                continue;
            }
            if (first == null) {
                first = href;
            }
            int score = score(href, text, appName, pkg, version);
            if (score > bestScore) {
                bestScore = score;
                best = href;
            }
        }
        return bestScore > 0 ? best : first;
    }

    /**
     * True when at least one search result has a plausible app-name or package
     * match. Used to avoid fetching an unrelated app page (for example, a
     * "latest uploads" card) when the search had no real match.
     */
    static boolean hasPlausibleMatch(String html, String appName, String pkg,
                                     String version) {
        if (html == null || html.isEmpty()) {
            return false;
        }
        Matcher matcher = RELEASE_LINK.matcher(html);
        while (matcher.find()) {
            String href = decode(matcher.group(1));
            String text = decode(matcher.group(2));
            if (href.isEmpty() || !href.contains("-release/")) {
                continue;
            }
            if (score(href, text, appName, pkg, version) > 0) {
                return true;
            }
        }
        return false;
    }

    private static int score(String href, String text, String appName, String pkg,
                             String version) {
        String appSlug = appSlug(href);
        if (appSlug.isEmpty()) {
            return 0;
        }
        int score = 0;
        String nameSlug = slug(appName);
        if (!nameSlug.isEmpty()) {
            if (appSlug.equals(nameSlug)) {
                score += 200;
            } else if (nameSlug.length() >= 5 && appSlug.contains(nameSlug)) {
                score += 80;
            } else if (appSlug.length() >= 5 && nameSlug.contains(appSlug)) {
                score += 60;
            }
        }
        for (String token : tokens(pkg)) {
            if (appSlug.equals(token)) {
                score += 150;
            } else if (appSlug.contains(token)) {
                score += 50;
            }
        }
        if (!nameSlug.isEmpty() && compact(text).contains(compact(nameSlug))) {
            score += 40;
        }
        // Version text alone must not make an unrelated app look plausible.
        if (score > 0 && version != null && !version.isEmpty()) {
            String versionSlug = version.replace('.', '-').toLowerCase(Locale.US);
            if (href.toLowerCase(Locale.US).contains(versionSlug)
                    || compact(text).contains(compact(version))) {
                score += 20;
            }
        }
        return score;
    }

    /**
     * Picks the release link for {@code version} from an APKMirror app page.
     * Stable releases win over betas; a specific missing version returns null
     * instead of silently falling back to the latest.
     */
    static String findVersionUrl(String appHtml, String appPath,
                                 String version) {
        Matcher m = Pattern.compile(
                "<a class=\"fontBlack\" href=\"([^\"]+)\"[^>]*>([^<]+)</a>",
                Pattern.CASE_INSENSITIVE | Pattern.DOTALL).matcher(appHtml);
        String firstStable = null;
        String versionMatch = null;

        while (m.find()) {
            String href = decode(m.group(1));
            String text = decode(m.group(2));

            // Only actual release pages of this app, not related apps.
            if (!href.contains("-release/")) {
                continue;
            }
            if (appPath != null && !appPath.isEmpty()
                    && !href.startsWith(appPath)) {
                continue;
            }

            boolean beta = text.toUpperCase(Locale.US).contains("BETA")
                    || href.toLowerCase(Locale.US).contains("beta");
            if (!beta && ReleaseVersion.isStable(text) && ReleaseVersion.isStable(href) && firstStable == null) {
                firstStable = href;
            }

            if (version != null && !version.isEmpty()) {
                String normalized = version.replace('.', '-')
                        .toLowerCase(Locale.US);
                if (text.toLowerCase(Locale.US)
                        .contains(version.toLowerCase(Locale.US))
                        || href.toLowerCase(Locale.US)
                        .contains(normalized)) {
                    if (!beta) {
                        return href;
                    }
                    if (versionMatch == null) {
                        versionMatch = href;
                    }
                }
            }
        }

        if (version != null && !version.isEmpty()) {
            return versionMatch;
        }
        return firstStable;
    }

    /** Returns {@code /apk/<developer>/<app>/} for a release or app URL. */
    static String appPath(String url) {
        String path = pathOf(url);
        String[] segments = path.split("/");
        if (segments.length < 4 || !"apk".equalsIgnoreCase(segments[1])) {
            return "";
        }
        return "/" + segments[1] + "/" + segments[2] + "/" + segments[3] + "/";
    }

    private static String appSlug(String href) {
        String path = appPath(href);
        if (path.isEmpty()) {
            return "";
        }
        String[] segments = path.split("/");
        return segments.length > 3 ? segments[3].toLowerCase(Locale.US) : "";
    }

    /**
     * True when an APKMirror app/release page references the requested package,
     * or when the page has no Play Store links at all. A page that links only
     * to other packages is rejected before any APK is downloaded.
     */
    static boolean pageMatchesPackage(String html, String pkg) {
        if (html == null || pkg == null || pkg.isEmpty()) {
            return true;
        }
        Matcher matcher = PLAY_LINK.matcher(html);
        boolean sawPlayLink = false;
        while (matcher.find()) {
            sawPlayLink = true;
            if (pkg.equalsIgnoreCase(matcher.group(1))) {
                return true;
            }
        }
        return !sawPlayLink;
    }

    /** First Play Store package on a page, used in diagnostic messages. */
    static String playPackage(String html) {
        if (html == null) {
            return "";
        }
        Matcher matcher = PLAY_LINK.matcher(html);
        return matcher.find() ? matcher.group(1) : "";
    }

    /**
     * Reads the minimum Android version from one APKMirror variant row, such as
     * {@code Android 8.0+} or {@code Android 12L+}. Returns -1 when the row has
     * no recognizable version.
     */
    static int minSdkFromVariantRow(String rowHtml) {
        if (rowHtml == null || rowHtml.isEmpty()) {
            return -1;
        }
        Matcher matcher = VARIANT_ANDROID.matcher(rowHtml);
        return matcher.find() ? apiForAndroidVersion(matcher.group(1)) : -1;
    }

    /**
     * Reads the minimum SDK from an APKMirror variant page. The page normally
     * shows {@code Min: Android 10 (Q, API 29)}; the variant title is used as a
     * fallback for layouts that omit that row.
     */
    static int minSdkFromVariantPage(String html) {
        if (html == null || html.isEmpty()) {
            return -1;
        }
        Matcher matcher = VARIANT_MIN_API.matcher(html);
        if (matcher.find()) {
            try {
                return Integer.parseInt(matcher.group(1));
            } catch (NumberFormatException ignored) {
                // Fall through to the version label.
            }
        }
        Matcher title = PAGE_TITLE.matcher(html);
        if (title.find()) {
            int sdk = minSdkFromVariantRow(title.group(1));
            if (sdk >= 0) {
                return sdk;
            }
        }
        return minSdkFromVariantRow(html);
    }

    /** True when a variant has no known minimum SDK or supports this device. */
    static boolean variantSupportsSdk(String rowHtml, int deviceSdk) {
        int minSdk = minSdkFromVariantRow(rowHtml);
        return minSdk < 0 || minSdk <= deviceSdk;
    }

    /** Maps an APKMirror Android label such as {@code 8.0} or {@code 12L} to an API level. */
    static int apiForAndroidVersion(String version) {
        if (version == null) {
            return -1;
        }
        String value = version.trim().toUpperCase(Locale.US);
        if (value.endsWith("L")) {
            return "12L".equals(value) ? 32 : -1;
        }
        String[] parts = value.split("\\.");
        int major;
        int minor = -1;
        try {
            major = Integer.parseInt(parts[0]);
            if (parts.length > 1) {
                minor = Integer.parseInt(parts[1]);
            }
        } catch (NumberFormatException ignored) {
            return -1;
        }
        switch (major) {
            case 4:
                if (minor >= 4) return 19;
                if (minor == 3) return 18;
                if (minor == 2) return 17;
                if (minor == 1) return 16;
                return 14;
            case 5:
                return minor >= 1 ? 22 : 21;
            case 6:
                return 23;
            case 7:
                return minor >= 1 ? 25 : 24;
            case 8:
                return minor >= 1 ? 27 : 26;
            case 9:
                return 28;
            case 10:
                return 29;
            case 11:
                return 30;
            case 12:
                return 31;
            case 13:
                return 33;
            case 14:
                return 34;
            case 15:
                return 35;
            case 16:
                return 36;
            default:
                return -1;
        }
    }

    /** Human-readable Android version for an API level. */
    static String androidVersionName(int api) {
        switch (api) {
            case 14: return "4.0";
            case 15: return "4.0.3";
            case 16: return "4.1";
            case 17: return "4.2";
            case 18: return "4.3";
            case 19: return "4.4";
            case 21: return "5.0";
            case 22: return "5.1";
            case 23: return "6";
            case 24: return "7.0";
            case 25: return "7.1";
            case 26: return "8.0";
            case 27: return "8.1";
            case 28: return "9";
            case 29: return "10";
            case 30: return "11";
            case 31: return "12";
            case 32: return "12L";
            case 33: return "13";
            case 34: return "14";
            case 35: return "15";
            case 36: return "16";
            default: return "API " + api;
        }
    }

    private static Set<String> tokens(String pkg) {
        Set<String> result = new HashSet<>();
        if (pkg == null) {
            return result;
        }
        for (String raw : pkg.toLowerCase(Locale.US).split("[^a-z0-9]+")) {
            if (raw.length() >= 4 && !GENERIC.contains(raw)) {
                result.add(raw);
            }
        }
        return result;
    }

    private static String slug(String value) {
        if (value == null) {
            return "";
        }
        return value.toLowerCase(Locale.US)
                .replaceAll("[^a-z0-9]+", "-")
                .replaceAll("^-+|-+$", "");
    }

    private static String compact(String value) {
        return value == null ? "" : value.toLowerCase(Locale.US)
                .replaceAll("[^a-z0-9]", "");
    }

    private static String pathOf(String url) {
        if (url == null) {
            return "";
        }
        String value = url;
        int scheme = value.indexOf("://");
        if (scheme >= 0) {
            int slash = value.indexOf('/', scheme + 3);
            value = slash >= 0 ? value.substring(slash) : "/";
        }
        int query = value.indexOf('?');
        if (query >= 0) {
            value = value.substring(0, query);
        }
        int hash = value.indexOf('#');
        if (hash >= 0) {
            value = value.substring(0, hash);
        }
        return value;
    }

    private static String decode(String value) {
        if (value == null) {
            return "";
        }
        return value.replace("&amp;", "&")
                .replace("&#038;", "&")
                .replace("&#39;", "'")
                .replace("&quot;", "\"")
                .replace("&lt;", "<")
                .replace("&gt;", ">")
                .replace("&nbsp;", " ");
    }

    /**
     * Returns the release page that contains an APKMirror variant page. For
     * example, the parent of {@code .../app-1-2-3-release/app-1-2-3-android-apk-download/}
     * is {@code .../app-1-2-3-release/}.
     */
    static String parentReleaseUrl(String variantUrl) {
        if (variantUrl == null) {
            return null;
        }
        String value = variantUrl;
        int query = value.indexOf('?');
        if (query >= 0) {
            value = value.substring(0, query);
        }
        int hash = value.indexOf('#');
        if (hash >= 0) {
            value = value.substring(0, hash);
        }
        if (value.endsWith("/")) {
            value = value.substring(0, value.length() - 1);
        }
        int slash = value.lastIndexOf('/');
        return slash > 0 ? value.substring(0, slash + 1) : null;
    }

    /** A build exists, but its minimum Android version is newer than the device. */
    static final class IncompatibleVariantException extends IOException {
        final int minSdk;

        IncompatibleVariantException(int minSdk, int deviceSdk) {
            super("This version requires Android " + androidVersionName(minSdk)
                    + " (API " + minSdk + "), but this device runs Android "
                    + androidVersionName(deviceSdk) + " (API " + deviceSdk + ").");
            this.minSdk = minSdk;
        }
    }

    /** One APKMirror variant row that matches the requested archive type. */
    static final class Variant {
        final String url;
        final boolean bundle;
        final long versionCode;
        final String abi;
        final int minSdk;
        final String dpi;
        long sizeBytes = -1;
        String signer = "";

        Variant(String url, boolean bundle, long versionCode, String abi,
                int minSdk, String dpi) {
            this.url = url;
            this.bundle = bundle;
            this.versionCode = versionCode;
            this.abi = abi;
            this.minSdk = minSdk;
            this.dpi = dpi;
        }
    }

    private static final class VariantSet {
        final java.util.List<Variant> variants;
        final boolean sawVersionCode;
        final boolean sawCompatible;
        final int rejectedMinSdk;

        VariantSet(java.util.List<Variant> variants, boolean sawVersionCode,
                   boolean sawCompatible, int rejectedMinSdk) {
            this.variants = variants;
            this.sawVersionCode = sawVersionCode;
            this.sawCompatible = sawCompatible;
            this.rejectedMinSdk = rejectedMinSdk;
        }
    }

    /**
     * Picks the best compatible APKMirror variant row for the requested archive
     * type and ABI. Rows whose minimum Android version is newer than
     * {@code deviceSdk} are ignored, so a universal Android 8 build can be
     * selected instead of an arm64 build that requires Android 10.
     */
    static String chooseVariant(String versionHtml, String fileType, String[] abis,
                                long[] requestedCodes, int deviceSdk)
            throws IOException {
        Variant variant = chooseVariantInfo(
                versionHtml, fileType, abis, requestedCodes, deviceSdk, true);
        return variant == null ? null : variant.url;
    }

    /**
     * The richer form of {@link #chooseVariant}. When the request has no
     * version codes, the first compatible row supplies the canonical build
     * code, so an exact-code ABI bundle can still beat a universal APK.
     * Bundles are only preferred for a plain-APK request when the caller
     * allows split archives.
     */
    static Variant chooseVariantInfo(String versionHtml, String fileType,
                                     String[] abis, long[] requestedCodes,
                                     int deviceSdk, boolean allowSplitArchive)
            throws IOException {
        return chooseVariantInfo(versionHtml, fileType, abis, requestedCodes,
                deviceSdk, allowSplitArchive, true);
    }

    /**
     * Same selection as the six-argument method. A split request with
     * {@code allowPlainFallback} false returns null when the page has no bundle.
     */
    static Variant chooseVariantInfo(String versionHtml, String fileType,
                                     String[] abis, long[] requestedCodes,
                                     int deviceSdk, boolean allowSplitArchive,
                                     boolean allowPlainFallback)
            throws IOException {
        if (versionHtml == null || versionHtml.isEmpty()) {
            return null;
        }
        VariantSet parsed = parseVariants(versionHtml, deviceSdk, allowSplitArchive);
        java.util.List<Variant> abiKept = retainSupportedAbis(parsed.variants, abis);
        boolean takePlainNow = containsBundle(parsed.variants)
                && !abiKept.isEmpty()
                && !containsBundle(abiKept);
        java.util.List<Variant> variants = abiKept.isEmpty()
                ? parsed.variants : abiKept;
        boolean sawVersionCode = parsed.sawVersionCode;
        boolean sawCompatible = parsed.sawCompatible;
        int rejectedMinSdk = parsed.rejectedMinSdk;
        String preferredAbi = (abis != null && abis.length > 0) ? abis[0] : null;
        boolean wantsExactBuild = requestedCodes != null && requestedCodes.length > 0;

        // The version page can list multiple build codes under one version
        // name. The first compatible row is the canonical build; use it when
        // Morphe did not send any codes so exact-code bundle selection can run.
        long inferredCode = -1;
        if (!wantsExactBuild) {
            for (Variant variant : variants) {
                if (variant.versionCode > 0) {
                    inferredCode = variant.versionCode;
                    break;
                }
            }
        }

        Variant fallback = variants.isEmpty() ? null : variants.get(0);
        Variant plainApk = null;
        Variant plainApkAbi = null;
        Variant plainApkExact = null;
        Variant plainApkExactAbi = null;
        Variant plainApkUniversal = null;
        Variant bundle = null;
        Variant bundleAbi = null;
        Variant bundleExact = null;
        Variant bundleExactAbi = null;
        boolean exactPlain = false;
        boolean exactBundle = false;

        for (Variant candidate : variants) {
            boolean exactCode = candidate.versionCode > 0
                    && (contains(requestedCodes, candidate.versionCode)
                    || (!wantsExactBuild && candidate.versionCode == inferredCode));
            boolean hasAbi = preferredAbi != null
                    && Arrays.stream(candidate.abi.split(", ")).anyMatch(preferredAbi::equalsIgnoreCase);
            boolean universal = "universal".equalsIgnoreCase(candidate.abi);

            if (!candidate.bundle) {
                if (exactCode && hasAbi && plainApkExactAbi == null) {
                    plainApkExactAbi = candidate;
                }
                if (exactCode && plainApkExact == null) {
                    plainApkExact = candidate;
                }
                if (universal && plainApkUniversal == null) {
                    plainApkUniversal = candidate;
                }
                if (hasAbi && plainApkAbi == null) {
                    plainApkAbi = candidate;
                }
                if (plainApk == null) {
                    plainApk = candidate;
                }
                exactPlain |= exactCode;
            } else {
                if (exactCode && hasAbi && bundleExactAbi == null) {
                    bundleExactAbi = candidate;
                }
                if (exactCode && bundleExact == null) {
                    bundleExact = candidate;
                }
                if (hasAbi && bundleAbi == null) {
                    bundleAbi = candidate;
                }
                if (bundle == null) {
                    bundle = candidate;
                }
                exactBundle |= exactCode;
            }
        }

        if ("apk".equalsIgnoreCase(fileType)
                || fileType == null || fileType.isEmpty()) {
            if (plainApkExactAbi != null) return plainApkExactAbi;
            // An exact-code ABI bundle is smaller than a non-ABI plain APK;
            // prefer it when split archives are allowed.
            if (allowSplitArchive && bundleExactAbi != null) {
                return bundleExactAbi;
            }
            if (plainApkExact != null) return plainApkExact;
            // Split-bundle rows still expose an APK variant, and its key page
            // can serve the base APK. Prefer the exact build over a plain APK
            // with the wrong build number.
            if (allowSplitArchive && bundleExact != null) return bundleExact;
            if (wantsExactBuild && sawVersionCode && !exactPlain
                    && (!allowSplitArchive || !exactBundle)) {
                noMatchingVariant(rejectedMinSdk, sawCompatible, deviceSdk);
                return null;
            }
            if (plainApkUniversal != null) return plainApkUniversal;
            // APKMirror publishes one row per CPU variant. Picking the first plain
            // APK can download a different ABI with a different versionCode, which
            // then fails validation after the whole file has been transferred.
            if (plainApkAbi != null) return plainApkAbi;
            if (plainApk != null) return plainApk;
        } else {
            if (bundleExactAbi != null) return bundleExactAbi;
            if (bundleExact != null) return bundleExact;
            if (takePlainNow && plainApkExactAbi != null) return plainApkExactAbi;
            if (takePlainNow && plainApkExact != null) return plainApkExact;
            if (allowPlainFallback && plainApkExactAbi != null) return plainApkExactAbi;
            if (allowPlainFallback && plainApkExact != null) return plainApkExact;
            if (wantsExactBuild && sawVersionCode && !exactBundle) {
                noMatchingVariant(rejectedMinSdk, sawCompatible, deviceSdk);
                return null;
            }
            if (bundleAbi != null) return bundleAbi;
            if (bundle != null) return bundle;
            if (takePlainNow && plainApkUniversal != null) return plainApkUniversal;
            if (takePlainNow && plainApkAbi != null) return plainApkAbi;
            if (takePlainNow && plainApk != null) return plainApk;
            if (allowPlainFallback && plainApkAbi != null) return plainApkAbi;
            if (allowPlainFallback && plainApk != null) return plainApk;
        }
        if (!allowPlainFallback && SplitSearchPlan.isSplitType(fileType)) {
            if (fallback != null && fallback.bundle) {
                return fallback;
            }
            if (fallback == null && rejectedMinSdk != Integer.MAX_VALUE) {
                throw new IncompatibleVariantException(rejectedMinSdk, deviceSdk);
            }
            return null;
        }
        if (fallback == null && rejectedMinSdk != Integer.MAX_VALUE) {
            throw new IncompatibleVariantException(rejectedMinSdk, deviceSdk);
        }
        return fallback;
    }

    /** Every SDK-compatible variant row, in page order, for the picker. */
    static java.util.List<Variant> compatibleVariants(String versionHtml,
                                                       int deviceSdk,
                                                       boolean allowSplitArchive) {
        return parseVariants(versionHtml, deviceSdk, allowSplitArchive).variants;
    }

    /**
     * Picker rows this device can install. A named ABI must be in
     * {@code abis}. Universal rows stay. An empty list keeps only universal.
     */
    static java.util.List<Variant> compatibleVariants(String versionHtml,
                                                       int deviceSdk,
                                                       boolean allowSplitArchive,
                                                       String[] abis) {
        return retainSupportedAbis(
                compatibleVariants(versionHtml, deviceSdk, allowSplitArchive),
                abis);
    }

    /**
     * Removes rows whose CPU the device cannot run. Universal stays. A blank
     * ABI stays only when the device reported at least one ABI, because the
     * page then failed to label the row. An empty device list keeps universal.
     */
    private static java.util.List<Variant> retainSupportedAbis(
            java.util.List<Variant> variants, String[] deviceAbis) {
        java.util.List<Variant> kept = new java.util.ArrayList<>();
        if (variants == null) {
            return kept;
        }
        for (Variant variant : variants) {
            if (supportsDeviceAbi(variant.abi, deviceAbis)) {
                kept.add(variant);
            }
        }
        return kept;
    }

    private static boolean containsBundle(java.util.List<Variant> variants) {
        if (variants == null) {
            return false;
        }
        for (Variant variant : variants) {
            if (variant.bundle) {
                return true;
            }
        }
        return false;
    }

    static boolean supportsDeviceAbi(String rowAbi, String[] deviceAbis) {
        if ("universal".equalsIgnoreCase(rowAbi)) {
            return true;
        }
        boolean deviceKnown = false;
        if (deviceAbis != null) {
            for (String deviceAbi : deviceAbis) {
                if (deviceAbi != null && !deviceAbi.isEmpty()) {
                    deviceKnown = true;
                    break;
                }
            }
        }
        if (rowAbi == null || rowAbi.isEmpty()) {
            return deviceKnown;
        }
        if (!deviceKnown) {
            return false;
        }
        for (String deviceAbi : deviceAbis) {
            if (deviceAbi != null && deviceAbi.equalsIgnoreCase(rowAbi)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Keeps only rows for the build Morphe asked for. When Morphe sent no
     * codes, the inferred canonical code from the best row is used. Rows with
     * an unknown code stay visible.
     */
    static java.util.List<Variant> sameBuild(java.util.List<Variant> variants,
                                              long[] requestedCodes,
                                              long preferredCode) {
        java.util.List<Variant> result = new java.util.ArrayList<>();
        for (Variant variant : variants) {
            boolean matches;
            if (requestedCodes != null && requestedCodes.length > 0) {
                matches = variant.versionCode <= 0
                        || contains(requestedCodes, variant.versionCode);
            } else {
                matches = preferredCode <= 0 || variant.versionCode <= 0
                        || variant.versionCode == preferredCode;
            }
            if (matches) {
                result.add(variant);
            }
        }
        return result;
    }

    private static VariantSet parseVariants(String versionHtml, int deviceSdk,
                                            boolean allowSplitArchive) {
        java.util.List<Variant> variants = new java.util.ArrayList<>();
        if (versionHtml == null || versionHtml.isEmpty()) {
            return new VariantSet(variants, false, false, Integer.MAX_VALUE);
        }
        String[] rows = versionHtml.split(
                "(?i)<div\\b[^>]*?\\sclass\\s*=\\s*[\"'][^\"']*?\\btable-row(?=[\\s\"'])");
        boolean sawVersionCode = false;
        boolean sawCompatible = false;
        int rejectedMinSdk = Integer.MAX_VALUE;
        for (String row : rows) {
            Matcher m = Pattern.compile(
                    "\\bhref\\s*=\\s*[\"']([^\"']+-android-apk-download/)[\"']",
                    Pattern.CASE_INSENSITIVE | Pattern.DOTALL).matcher(row);
            if (!m.find()) continue;

            String href = decode(m.group(1));
            long rowCode = variantCode(row);
            if (rowCode > 0) {
                sawVersionCode = true;
            }

            int rowMinSdk = minSdkFromVariantRow(row);
            if (rowMinSdk > deviceSdk) {
                rejectedMinSdk = Math.min(rejectedMinSdk, rowMinSdk);
                continue;
            }
            String kind = variantKind(row);
            boolean isBundle = "BUNDLE".equals(kind);
            boolean isPlainApk = "APK".equals(kind);
            if (!isBundle && !isPlainApk) {
                String text = row.replaceAll("<[^>]*>", " ");
                isBundle = text.contains("BUNDLE");
                isPlainApk = !isBundle && text.contains("APK");
            }
            if (!isBundle && !isPlainApk) continue;
            if (isBundle && !allowSplitArchive) continue;
            sawCompatible = true;
            variants.add(new Variant(href, isBundle, rowCode, rowAbi(row),
                    rowMinSdk, rowDpi(row)));
        }
        return new VariantSet(variants, sawVersionCode, sawCompatible,
                rejectedMinSdk);
    }

    static long sizeBytesFromVariantPage(String html) {
        if (html == null || html.isEmpty()) {
            return -1;
        }
        Matcher matcher = Pattern.compile(
                "(?i)([\\d.,]+)\\s*(MB|GB)\\s*\\(([\\d,]+)\\s*bytes\\)")
                .matcher(html);
        if (matcher.find()) {
            try {
                return Long.parseLong(matcher.group(3).replace(",", ""));
            } catch (NumberFormatException ignored) {
                // Fall through to the byte-only pattern.
            }
        }
        Matcher bytes = Pattern.compile(
                "(?i)([\\d,]+)\\s*bytes").matcher(html);
        if (bytes.find()) {
            try {
                return Long.parseLong(bytes.group(1).replace(",", ""));
            } catch (NumberFormatException ignored) {
                return -1;
            }
        }
        return -1;
    }

    static String signerFromVariantPage(String html) {
        if (html == null || html.isEmpty()) {
            return "";
        }
        Matcher matcher = Pattern.compile(
                "(?i)signature:\\s*([0-9a-f]{4,})").matcher(html);
        if (!matcher.find()) {
            return "";
        }
        String signer = matcher.group(1).toLowerCase(Locale.US);
        return signer.length() > 8 ? signer.substring(0, 8) : signer;
    }

    private static String variantKind(String row) {
        Matcher matcher = Pattern.compile(
                "class=\"[^\"]*apkm-badge[^\"]*\"[^>]*>\\s*(BUNDLE|APK)\\s*<",
                Pattern.CASE_INSENSITIVE).matcher(row);
        return matcher.find() ? matcher.group(1).toUpperCase(Locale.US) : "";
    }

    private static String rowAbi(String row) {
        Matcher matcher = Pattern.compile(
                "(arm64-v8a|armeabi-v7a|x86_64|x86|universal)",
                Pattern.CASE_INSENSITIVE).matcher(row.replaceAll("<[^>]+>", " "));
        java.util.Set<String> abis = new java.util.LinkedHashSet<>();
        while (matcher.find()) abis.add(matcher.group(1).toLowerCase(Locale.US));
        return String.join(", ", abis);
    }

    private static String rowDpi(String row) {
        Matcher matcher = Pattern.compile(
                "(\\d+(?:-\\d+)?dpi|nodpi)", Pattern.CASE_INSENSITIVE)
                .matcher(row);
        return matcher.find() ? matcher.group(1) : "";
    }

    /** Returns null for a missing build, or throws when only incompatible builds exist. */
    private static String noMatchingVariant(int rejectedMinSdk, boolean sawCompatible,
                                            int deviceSdk) throws IOException {
        if (!sawCompatible && rejectedMinSdk != Integer.MAX_VALUE) {
            throw new IncompatibleVariantException(rejectedMinSdk, deviceSdk);
        }
        return null;
    }

    /** Reads the numeric build number shown in an APKMirror variant row. */
    private static long variantCode(String row) {
        Matcher matcher = Pattern.compile(
                "\\bclass\\s*=\\s*[\"'][^\"']*\\bcolorLightBlack\\b[^\"']*[\"'][^>]*>\\s*(\\d+)\\s*</span>",
                Pattern.CASE_INSENSITIVE | Pattern.DOTALL).matcher(row);
        if (!matcher.find()) {
            return -1;
        }
        try {
            return Long.parseLong(matcher.group(1));
        } catch (NumberFormatException ignored) {
            return -1;
        }
    }

    private static boolean contains(long[] values, long target) {
        if (values == null) {
            return false;
        }
        for (long value : values) {
            if (value == target) {
                return true;
            }
        }
        return false;
    }
}
