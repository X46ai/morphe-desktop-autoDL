package app.morphe.engine.downloadhelper;

import java.io.File;
import java.io.IOException;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.concurrent.TimeUnit;
import okhttp3.OkHttpClient;

/**
 * JVM adapter around MIT-licensed Morphe Download Helper resolution algorithms.
 *
 * Vendored resolver implementations remain structurally identical to upstream,
 * so the scheduled sync can update them without rebuilding the desktop adapters.
 */
public final class HelperFacade {
    private static final OkHttpClient METADATA_HTTP = new OkHttpClient.Builder()
        .connectTimeout(12, TimeUnit.SECONDS).readTimeout(20, TimeUnit.SECONDS).build();

    public static final class Candidate {
        public final String url;
        public final String type;
        public final String referer;
        public Candidate(String url, String type, String referer) {
            this.url = url;
            this.type = type;
            this.referer = referer;
        }
    }

    /** IO is implemented by Morphe so cancellation, file validation, and cache are shared. */
    public interface Fetcher {
        String get(String url, String referer) throws IOException;
        File download(String url, String referer, String pkg,
                      String version, String fileType) throws IOException;
    }

    private HelperFacade() {}

    public static Candidate apkPure(String pkg, String version, long[] codes)
            throws IOException {
        ApkPureAssets.Asset asset = ApkPureSource.resolveAsset(
            pkg, version, codes, "apk", new ApkPureSource.Host() {
                @Override public OkHttpClient metadataClient() { return METADATA_HTTP; }
                @Override public boolean isSplitType(String type) {
                    return "xapk".equalsIgnoreCase(type) || "apks".equalsIgnoreCase(type)
                        || "apkm".equalsIgnoreCase(type);
                }
                @Override public boolean allowSplitArchive() { return true; }
                @Override public boolean preferGitHubRelease() { return false; }
            });
        return new Candidate(asset.url, asset.type.toLowerCase(java.util.Locale.ROOT),
                             "https://apkpure.com/");
    }

    public static File fdroid(String pkg, String version, long[] codes, Fetcher fetcher)
            throws IOException {
        return FdroidSource.resolve(pkg, version, codes, "apk", new FdroidSource.Host() {
            @Override public String httpGet(String url, String referer) throws IOException {
                return fetcher.get(url, referer);
            }
            @Override public boolean matchesRequestedVersion(
                String actualName, long actualCode, String wantedName, long[] wantedCodes) {
                if (wantedCodes != null && wantedCodes.length > 0) {
                    boolean found = false;
                    for (long code : wantedCodes) { if (code == actualCode) found = true; }
                    if (!found) return false;
                }
                return wantedName == null || wantedName.isEmpty()
                    || actualName == null || actualName.isEmpty()
                    || normalize(actualName).equalsIgnoreCase(normalize(wantedName));
            }
            @Override public File download(String url, String referer, String name,
                                           String ver, String type) throws IOException {
                return fetcher.download(url, referer, name, ver, type);
            }
        });
    }

    public static File apkMirror(String pkg, String appName, String version, long[] codes,
                                 String[] abis, int deviceSdk, Fetcher fetcher)
            throws IOException {
        return apkMirrorFromUrl(pkg, appName, version, codes, abis, deviceSdk, fetcher, null);
    }

    public static File apkMirrorFromUrl(String pkg, String appName, String version, long[] codes,
                                 String[] abis, int deviceSdk, Fetcher fetcher, String originalUrl)
            throws IOException {
        ApkMirrorSource.Host host = new ApkMirrorSource.Host() {
                private String knownAppUrl;
                @Override public String appName() { return appName; }
                @Override public long[] versionCodes() { return codes; }
                @Override public int deviceSdk() { return deviceSdk; }
                @Override public boolean allowSplitArchive() { return true; }
                @Override public ApkMirrorSearch.Variant chooseVariant(
                    String html, String type, String[] architecture, long[] required,
                    int sdk, boolean allowSplit) throws IOException {
                    return ApkMirrorSearch.chooseVariantInfo(
                        html, type, architecture, required, sdk, allowSplit);
                }
                @Override public String httpGet(String url, String referer) throws IOException {
                    String html = fetcher.get(url, referer);
                    // Preserve upstream resolver, but normalize release discovery only on app index pages.
                    if (url.matches("https://www\\.apkmirror\\.com/apk/[^/]+/[^/]+/?")) {
                        java.util.regex.Matcher m = Pattern.compile(
                            "(/apk/[^/]+/[^/]+/)([^/\\s\"<>]+?)-(\\d+(?:-\\d+)+)(?:-[a-zA-Z0-9-]+)?-release/",
                            Pattern.CASE_INSENSITIVE).matcher(html);
                        if (m.find() && version.matches("[0-9]+(?:\\.[0-9]+)+")) {
                            String candidate = m.group(1) + m.group(2) + "-" + version.replace('.', '-') + "-release/";
                            try {
                                String exact = fetcher.get("https://www.apkmirror.com" + candidate, url);
                                if (ApkMirrorSearch.pageMatchesPackage(exact, pkg)) {
                                    html = "<a class=\"fontBlack\" href=\"" + candidate + "\">" + version + "</a>" + html;
                                }
                            } catch (IOException ignored) { }
                        }
                    }
                    return html;
                }
                @Override public void status(int ignored) {}
                @Override public boolean isHandoff(IOException error) { return false; }
                @Override public boolean isWebFallback(IOException error) { return false; }
                @Override public void handoffToWeb(String url, String name, String ver,
                                                  String kind) throws IOException {
                    throw new IOException("Browser verification required: " + url);
                }
                @Override public void cacheIcon(String html, String name) {}
                @Override public String cachedAppUrl(String name) { return knownAppUrl; }
                @Override public void saveAppUrl(String name, String url) { knownAppUrl = url; }
                @Override public void clearAppUrl(String name) { knownAppUrl = null; }
                @Override public String firstMatch(String html, String regex) {
                    Matcher matcher = Pattern.compile(regex,
                        Pattern.CASE_INSENSITIVE | Pattern.DOTALL).matcher(html);
                    return matcher.find() ? matcher.group(1) : null;
                }
                @Override public String decodeHtml(String value) {
                    return value.replace("&amp;", "&").replace("&#38;", "&")
                        .replace("&quot;", "\"").replace("&lt;", "<").replace("&gt;", ">");
                }
                @Override public File downloadFile(String url, String referer, String name,
                                                   String ver, String type) throws IOException {
                    return fetcher.download(url, referer, name, ver, type);
                }
            };
        if (originalUrl != null) {
            if (originalUrl.contains("/download/?key=")) {
                return ApkMirrorSource.keyPage(originalUrl, pkg, version, "apk", true, host);
            }
            if (originalUrl.contains("-android-apk-download/")) {
                return ApkMirrorSource.variantPage(originalUrl, pkg, version, "apk", true, host);
            }
            String html = host.httpGet(originalUrl, null);
            ApkMirrorSearch.Variant variant = host.chooseVariant(html, "apk", abis, codes, deviceSdk, true);
            if (variant == null) throw new IOException("No matching APKMirror variant on original page");
            return ApkMirrorSource.variantPage(java.net.URI.create(originalUrl).resolve(variant.url).toString(),
                pkg, version, "apk", variant.bundle, host);
        }
        return ApkMirrorSource.search(pkg, version, "apk", abis, host);
    }

    public static Candidate uptodown(String pkg, String version, String type) throws IOException {
        UptodownApi.Prepared p = UptodownApi.prepare(pkg, normalize(version), type);
        return new Candidate(p.download.url, p.release.kindFile, p.download.sha256);
    }

    public static boolean verifySha256(File file, String hash) {
        return UptodownApi.verifySha256(file, hash);
    }

    public static java.util.List<Candidate> github(String pkg, String name, String version, String repo)
            throws IOException {
        String[] abis = {"arm64-v8a", "armeabi-v7a", "universal"};
        java.util.List<GitHubReleaseResolver.Candidate> found = repo == null
            ? GitHubReleaseResolver.search(name, pkg, version, "apk", abis)
            : GitHubReleaseResolver.findInRepo(repo, version, "apk", abis);
        java.util.List<Candidate> result = new java.util.ArrayList<>();
        for (GitHubReleaseResolver.Candidate asset : found)
            result.add(new Candidate(asset.assetUrl, asset.fileType, null));
        return result;
    }

    public static String detectArchive(File file) {
        return ArchiveTypeDetector.detect(file);
    }

    private static String normalize(String value) {
        return value.trim().replace(" ", "").replaceFirst("^[vV]+", "");
    }
}
