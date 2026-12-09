// MIT licensed upstream source: https://github.com/GeneralZyonix/morphe-download-helper/blob/main/app/src/main/java/be/alterra/morphehelper/ApkMirrorSource.java
// Adapted for JVM/Desktop (package, Android TextUtils import only).
package app.morphe.engine.downloadhelper;


import java.io.File;
import java.io.IOException;
import java.net.URLEncoder;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** APKMirror search, app page, variant, and key-page resolver. */
final class ApkMirrorSource {

    private static final String BASE = "https://www.apkmirror.com";

    /** The activity services this resolver needs. */
    interface Host {
        String appName();

        long[] versionCodes();

        int deviceSdk();

        boolean allowSplitArchive();

        ApkMirrorSearch.Variant chooseVariant(String versionHtml,
                                              String fileType, String[] abis,
                                              long[] requestedCodes,
                                              int deviceSdk,
                                              boolean allowSplitArchive)
                throws IOException;

        String httpGet(String url, String referer) throws IOException;

        void status(int resId);

        boolean isHandoff(IOException error);

        boolean isWebFallback(IOException error);

        void handoffToWeb(String url, String pkg, String version,
                          String fileType) throws IOException;

        void cacheIcon(String html, String pkg);

        String cachedAppUrl(String pkg);

        void saveAppUrl(String pkg, String url);

        void clearAppUrl(String pkg);

        String firstMatch(String html, String regex);

        String decodeHtml(String value);

        File downloadFile(String url, String referer, String pkg,
                          String version, String fileType) throws IOException;
    }

    private ApkMirrorSource() {
    }

    static File search(String pkg, String version, String fileType,
                       String[] abis, Host host) throws IOException {
        String cachedApp = host.cachedAppUrl(pkg);
        if (!TextUtils.isEmpty(cachedApp)) {
            HelperLog.info("APKMirror cached app URL: " + cachedApp);
            try {
                return appPage(cachedApp, pkg, version, fileType, abis,
                        null, host);
            } catch (IOException error) {
                if (host.isHandoff(error)) {
                    throw error;
                }
                HelperLog.info("APKMirror cached app URL failed: "
                        + error.getMessage());
                if (host.isWebFallback(error)) {
                    host.handoffToWeb(cachedApp, pkg, version, fileType);
                }
                host.clearAppUrl(pkg);
            }
        }

        String searchUrl = BASE + "/?s="
                + URLEncoder.encode(pkg, "UTF-8");
        HelperLog.info("APKMirror search URL: " + searchUrl);
        String searchHtml;
        try {
            searchHtml = host.httpGet(searchUrl, null);
        } catch (IOException error) {
            if (host.isWebFallback(error)) {
                host.handoffToWeb(searchUrl, pkg, version, fileType);
            }
            throw error;
        }
        String firstVersion = ApkMirrorSearch.findBestVersionUrl(
                searchHtml, host.appName(), pkg, version);
        HelperLog.info("APKMirror first version URL: " + firstVersion);
        if (firstVersion == null) {
            throw new IOException("No matching app on APKMirror");
        }
        if (!ApkMirrorSearch.hasPlausibleMatch(
                searchHtml, host.appName(), pkg, version)) {
            HelperLog.info(
                    "APKMirror search has no plausible match; skipping app page");
            throw new IOException("No matching app on APKMirror");
        }

        String appUrl = ApkMirrorSearch.appPath(firstVersion);
        if (appUrl.isEmpty()) {
            throw new IOException("APKMirror app path not found");
        }
        String absoluteApp = absolute(appUrl);
        HelperLog.info("APKMirror app URL: " + absoluteApp);
        return appPage(absoluteApp, pkg, version, fileType, abis, searchUrl,
                host);
    }

    private static File appPage(String appUrl, String pkg, String version,
                                String fileType, String[] abis,
                                String referer, Host host) throws IOException {
        String appPath = ApkMirrorSearch.appPath(appUrl);
        if (appPath.isEmpty()) {
            throw new IOException("APKMirror app path not found");
        }
        String appHtml;
        try {
            appHtml = host.httpGet(absolute(appUrl), referer);
        } catch (IOException error) {
            if (host.isHandoff(error)) {
                throw error;
            }
            if (host.isWebFallback(error)) {
                host.handoffToWeb(absolute(appUrl), pkg, version, fileType);
            }
            throw error;
        }
        if (!ApkMirrorSearch.pageMatchesPackage(appHtml, pkg)) {
            String found = ApkMirrorSearch.playPackage(appHtml);
            throw new IOException("APKMirror app page is " + found
                    + ", expected " + pkg);
        }
        host.saveAppUrl(pkg, absolute(appUrl));
        host.cacheIcon(appHtml, pkg);
        HelperLog.info("APKMirror app HTML length=" + appHtml.length()
                + " fontBlack=" + appHtml.contains("fontBlack")
                + " release=" + appHtml.contains("-release/"));

        String versionUrl = ApkMirrorSearch.findVersionUrl(
                appHtml, appPath, version);
        if (versionUrl == null && !TextUtils.isEmpty(version)) {
            versionUrl = findExactVersionUrl(
                    appPath, appHtml, version, absolute(appUrl), host);
        }
        HelperLog.info("APKMirror version URL: " + versionUrl);
        if (versionUrl == null) {
            host.clearAppUrl(pkg);
            throw new IOException(TextUtils.isEmpty(version)
                    ? "No matching version on APKMirror"
                    : "Requested version " + version
                    + " not found on APKMirror");
        }

        String versionHtml;
        try {
            versionHtml = host.httpGet(absolute(versionUrl),
                    absolute(appUrl));
        } catch (IOException error) {
            if (host.isHandoff(error)) {
                throw error;
            }
            if (host.isWebFallback(error)) {
                host.handoffToWeb(absolute(versionUrl), pkg, version,
                        fileType);
            }
            String message = error.getMessage();
            if (message != null && message.contains("HTTP 404")) {
                host.clearAppUrl(pkg);
            }
            throw error;
        }
        ApkMirrorSearch.Variant variant = host.chooseVariant(
                versionHtml, fileType, abis, host.versionCodes(),
                host.deviceSdk(), host.allowSplitArchive());
        HelperLog.info("APKMirror variant URL: "
                + (variant == null ? "null" : variant.url)
                + " code=" + (variant == null ? -1 : variant.versionCode)
                + " bundle=" + (variant != null && variant.bundle));
        if (variant == null) {
            throw new IOException("No download variant on APKMirror");
        }
        return variantPage(absolute(variant.url), pkg, version, fileType,
                variant.bundle, host);
    }

    static File variantPage(String variantUrl, String pkg,
                            String version, String fileType,
                            Host host) throws IOException {
        return variantPage(variantUrl, pkg, version, fileType, false, host);
    }

    static File variantPage(String variantUrl, String pkg,
                            String version, String fileType, boolean bundle,
                            Host host) throws IOException {
        HelperLog.info("APKMirror variant page: " + variantUrl
                + " bundle=" + bundle);
        host.status(R.string.download_checking_apkmirror_page);
        String html;
        try {
            html = host.httpGet(variantUrl, null);
        } catch (IOException error) {
            if (host.isHandoff(error)) {
                throw error;
            }
            if (host.isWebFallback(error)) {
                host.handoffToWeb(variantUrl, pkg, version, fileType);
            }
            throw error;
        }
        if (!ApkMirrorSearch.pageMatchesPackage(html, pkg)) {
            String found = ApkMirrorSearch.playPackage(html);
            throw new IOException("APKMirror variant page is " + found
                    + ", expected " + pkg);
        }

        int minSdk = ApkMirrorSearch.minSdkFromVariantPage(html);
        if (minSdk > host.deviceSdk()) {
            throw new ApkMirrorSearch.IncompatibleVariantException(
                    minSdk, host.deviceSdk());
        }

        String keyUrl = host.firstMatch(html,
                "class=\"[^\"]*downloadButton[^\"]*\"[^>]*href=\"([^\"]+)\"");
        if (keyUrl == null) {
            keyUrl = host.firstMatch(html,
                    "href=\"([^\"]*download/\\?key=[^\"]+)\"");
        }
        HelperLog.info("APKMirror key URL: " + keyUrl);
        if (keyUrl == null) {
            throw new IOException("APKMirror download button not found");
        }
        return keyPage(absolute(host.decodeHtml(keyUrl)), pkg, version,
                fileType, bundle && host.allowSplitArchive(), host);
    }

    static File keyPage(String keyUrl, String pkg, String version,
                        String fileType, Host host)
            throws IOException {
        return keyPage(keyUrl, pkg, version, fileType, false, host);
    }

    static File keyPage(String keyUrl, String pkg, String version,
                        String fileType, boolean stripForceBaseApk,
                        Host host) throws IOException {
        if (stripForceBaseApk) {
            keyUrl = withoutForceBaseApk(keyUrl);
        }
        HelperLog.info("APKMirror key page: " + keyUrl);
        host.status(R.string.download_fetching_key);
        String html;
        try {
            html = host.httpGet(keyUrl, null);
        } catch (IOException error) {
            if (host.isHandoff(error)) {
                throw error;
            }
            if (host.isWebFallback(error)) {
                host.handoffToWeb(keyUrl, pkg, version, fileType);
            }
            throw error;
        }

        String fileUrl = host.firstMatch(html,
                "id=\"download-link\"[^>]*href=\"([^\"]+)\"");
        if (fileUrl == null) {
            fileUrl = host.firstMatch(html,
                    "href=\"(/wp-content/themes/APKMirror/download\\.php\\?id=[^\"]+)\"");
        }
        HelperLog.info("APKMirror final URL: " + fileUrl);
        if (fileUrl == null) {
            throw new IOException("APKMirror final download link not found");
        }
        host.status(R.string.download_starting_apkmirror);
        return host.downloadFile(
                forceBaseApkUrl(absolute(host.decodeHtml(fileUrl)),
                        fileType, host),
                keyUrl, pkg, version, fileType);
    }

    static String findExactVersionUrl(String appPath, String appHtml,
                                      String version, String referer,
                                      Host host) {
        String latest = ApkMirrorSearch.findVersionUrl(
                appHtml, appPath, null);
        HelperLog.info("APKMirror exact base latest=" + latest);
        if (latest == null || TextUtils.isEmpty(version)) {
            return null;
        }

        String trimmed = latest.endsWith("/")
                ? latest.substring(0, latest.length() - 1)
                : latest;
        String lastSegment = trimmed.substring(
                trimmed.lastIndexOf('/') + 1);
        Matcher matcher = Pattern.compile(
                "^(.*?-)(\\d+(?:-\\d+)*)-release/?$",
                Pattern.CASE_INSENSITIVE).matcher(lastSegment);
        if (!matcher.matches()) {
            HelperLog.info("APKMirror exact slug did not match: "
                    + lastSegment);
            return null;
        }

        String prefix = matcher.group(1);
        String normalized = version.split("-")[0].replace('.', '-');
        String candidate = appPath + prefix + normalized + "-release/";
        HelperLog.info("APKMirror exact candidate=" + candidate);

        try {
            host.httpGet(absolute(candidate), referer);
            HelperLog.info("APKMirror exact version URL: " + candidate);
            return candidate;
        } catch (Exception e) {
            HelperLog.info("APKMirror exact version URL not found: "
                    + candidate);
            return null;
        }
    }

    static String withoutForceBaseApk(String url) {
        if (url == null || url.isEmpty()) {
            return url;
        }
        String result = url.replaceAll(
                "(?i)([?&])forcebaseapk=[^&]*&?", "$1");
        result = result.replace("?&", "?")
                .replace("&&", "&")
                .replaceAll("[?&]$", "");
        return result;
    }

    private static String forceBaseApkUrl(String url, String fileType,
                                          Host host) {
        if (!"apk".equalsIgnoreCase(fileType)
                || host.allowSplitArchive()
                || url == null
                || url.toLowerCase(Locale.US).contains("forcebaseapk=")) {
            return url;
        }
        HelperLog.info("APKMirror forcing base APK download");
        return url + (url.contains("?") ? "&" : "?")
                + "forcebaseapk=true";
    }

    private static String absolute(String url) {
        if (url.startsWith("http://") || url.startsWith("https://")) {
            return url;
        }
        if (url.startsWith("//")) {
            return "https:" + url;
        }
        if (url.startsWith("/")) {
            return BASE + url;
        }
        return BASE + "/" + url;
    }
}
