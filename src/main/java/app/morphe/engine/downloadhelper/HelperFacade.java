package app.morphe.engine.downloadhelper;

import java.io.File;
import java.io.IOException;
import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import org.json.JSONObject;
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
        public final long buildCode;
        public final String architecture;
        public final String sha256;
        public final String version;

        public Candidate(String url, String type, String referer, long buildCode,
                         String architecture, String sha256) {
            this(url, type, referer, buildCode, architecture, sha256, null);
        }

        public Candidate(String url, String type, String referer, long buildCode,
                         String architecture, String sha256, String version) {
            this.version = version;
            this.buildCode = buildCode;
            this.architecture = architecture;
            this.sha256 = sha256;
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

    static String abiHint(JSONObject... objects) {
        List<String> values = new ArrayList<>();
        for (JSONObject object : objects) {
            if (object == null) continue;
            for (String key : List.of("abi", "abis", "architecture", "architectures",
                    "nativecode", "nativeCode", "native_code", "cpuAbi", "cpu_abi", "cpu", "arch")) {
                Object value = object.opt(key);
                if (value != null && !JSONObject.NULL.equals(value)) values.add(value.toString());
            }
        }
        return String.join(" ", values);
    }

    public static List<Candidate> apkPure(String pkg, String version, long[] codes)
            throws IOException {
        return ApkPureAssets.candidates(ApkPureSource.versions(pkg, new ApkPureSource.Host() {
            @Override public OkHttpClient metadataClient() { return METADATA_HTTP; }
            @Override public boolean isSplitType(String type) { return SplitSearchPlan.isSplitType(type); }
            @Override public boolean allowSplitArchive() { return true; }
            @Override public boolean preferGitHubRelease() { return false; }
        }), version, codes);
    }

    public static List<Candidate> fdroid(String pkg, String version, long[] codes, Fetcher fetcher)
            throws IOException {
        return FdroidSource.candidates(pkg, version, codes, new FdroidSource.Host() {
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

    private static final class VariantsFound extends IOException {
        final List<Candidate> candidates;
        VariantsFound(List<Candidate> candidates) { this.candidates = candidates; }
    }

    public static List<Candidate> apkMirror(String pkg, String name, String version, long[] codes,
                                            int sdk, Fetcher fetcher, String originalUrl)
            throws IOException {
        String release = null;
        if (originalUrl != null) {
            // A Morphe link may already point at a particular variant or its key page.
            Matcher path = Pattern.compile("^(/apk/[^/]+/[^/]+/[^/]+-release/)").matcher(
                    URI.create(originalUrl).getPath());
            if (path.find()) release = URI.create(originalUrl).resolve(path.group(1)).toString();
            else release = originalUrl;
        }
        ApkMirrorSource.Host host = mirrorHost(name, version, pkg, codes, sdk, fetcher);
        try {
            if (release == null) {
                ApkMirrorSource.search(pkg, version, "apk", new String[]{"arm64-v8a"}, host);
            } else {
                String html = host.httpGet(release, null);
                String appPath = ApkMirrorSearch.appPath(release);
                if (!appPath.isEmpty() && (URI.create(release).getPath().replaceFirst("/+$", "") + "/").equals(appPath)) {
                    String link = ApkMirrorSearch.findVersionUrl(html, appPath, version);
                    if (link == null) throw new IOException("No matching APKMirror release on the app page");
                    html = host.httpGet(URI.create(release).resolve(link).toString(), release);
                }
                host.chooseVariant(html, "apk", new String[]{"arm64-v8a"}, codes, sdk, true);
            }
        } catch (VariantsFound found) {
            return found.candidates;
        }
        throw new IOException("No compatible APKMirror variants");
    }

    public static boolean matchesApkMirrorVariant(String originalUrl, Candidate variant) {
        String originalPath = URI.create(originalUrl).getPath().replaceFirst("/+$", "");
        // The key page adds a separate /download segment after the variant slug.
        if (originalPath.endsWith("/download")) {
            originalPath = originalPath.substring(0, originalPath.length() - "/download".length());
        }
        String variantPath = URI.create(variant.url).getPath().replaceFirst("/+$", "");
        return originalPath.equals(variantPath);
    }

    public static File apkMirrorDownload(Candidate candidate, String pkg, String name,
                                         String version, int sdk, Fetcher fetcher)
            throws IOException {
        ApkMirrorSource.Host host = mirrorHost(name, version, pkg, new long[0], sdk, fetcher);
        if (candidate.url.contains("/download/?key=")) {
            return ApkMirrorSource.keyPage(candidate.url, pkg, version, candidate.type, true, host);
        }
        return ApkMirrorSource.variantPage(candidate.url, pkg, version, candidate.type,
                !"apk".equals(candidate.type), host);
    }

    private static ApkMirrorSource.Host mirrorHost(String appName, String version, String pkg,
                                                   long[] codes, int deviceSdk, Fetcher fetcher) {
        return new ApkMirrorSource.Host() {
                private String knownAppUrl;
                @Override public String appName() { return appName; }
                @Override public long[] versionCodes() { return codes; }
                @Override public int deviceSdk() { return deviceSdk; }
                @Override public boolean allowSplitArchive() { return true; }
                @Override public ApkMirrorSearch.Variant chooseVariant(
                    String html, String type, String[] architecture, long[] required,
                    int sdk, boolean allowSplit) throws IOException {
                    List<ApkMirrorSearch.Variant> rows = ApkMirrorSearch.sameBuild(
                            ApkMirrorSearch.compatibleVariants(html, sdk, allowSplit), required, -1);
                    List<Candidate> candidates = new ArrayList<>();
                    for (ApkMirrorSearch.Variant row : rows) {
                        candidates.add(new Candidate(
                                URI.create("https://www.apkmirror.com/").resolve(row.url).toString(),
                                row.bundle ? "apkm" : "apk", null, row.versionCode, row.abi, null));
                    }
                    throw new VariantsFound(candidates);
                }
                @Override public String httpGet(String url, String referer) throws IOException {
                    String html = fetcher.get(url, referer);
                    // Preserve upstream resolver, but normalize release discovery only on app index pages.
                    if (ApkMirrorSearch.findVersionUrl(html, ApkMirrorSearch.appPath(url), version) == null
                            && url.matches("https://www\\.apkmirror\\.com/apk/[^/]+/[^/]+/?")) {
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
    }

    @FunctionalInterface
    public interface UptodownFile {
        Candidate resolve() throws IOException;
    }

    public static List<UptodownFile> uptodown(String pkg, String version, long[] codes,
                                            Runnable checkActive) throws IOException {
        return UptodownApi.candidates(pkg, normalize(version), codes, checkActive);
    }

    public static boolean verifySha256(File file, String hash) {
        return UptodownApi.verifySha256(file, hash);
    }

    public static java.util.List<Candidate> github(String pkg, String name, String version,
                                                   String repo, Runnable checkActive)
            throws IOException {
        String[] abis = {"arm64-v8a", "armeabi-v7a", "universal", "x86_64", "x86"};
        java.util.List<GitHubReleaseResolver.Candidate> found = repo == null
            ? GitHubReleaseResolver.search(name, pkg, version, "apk", abis, true, checkActive)
            : GitHubReleaseResolver.findInRepo(repo, version, "apk", abis);
        java.util.List<Candidate> result = new java.util.ArrayList<>();
        for (GitHubReleaseResolver.Candidate asset : found)
            result.add(new Candidate(asset.assetUrl, asset.fileType, null, -1, asset.assetName, null, version.isEmpty() ? asset.repo + ":" + asset.tag : asset.tag));
        return result;
    }

    public static String detectArchive(File file) {
        return ArchiveTypeDetector.detect(file);
    }

    private static String normalize(String value) {
        return value.trim().replace(" ", "").replaceFirst("^[vV]+", "");
    }
}
