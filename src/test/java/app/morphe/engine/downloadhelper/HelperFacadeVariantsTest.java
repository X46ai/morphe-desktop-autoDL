package app.morphe.engine.downloadhelper;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class HelperFacadeVariantsTest {
    @Test
    void apkMirrorFindsSiblingVariantsFromTheOriginalVariantLink() throws Exception {
        String release = "https://www.apkmirror.com/apk/example/app/app-1-2-release/";
        var requests = new ArrayList<String>();
        var candidates = HelperFacade.apkMirror("com.example.app", "Example", "1.2", new long[]{101, 102},
                35, new HelperFacade.Fetcher() {
                    @Override public String get(String url, String referer) {
                        requests.add(url);
                        return row("v7", "APK", 101, "armeabi-v7a")
                                + row("v8", "BUNDLE", 102, "arm64-v8a")
                                + row("multi", "APK", 102, "armeabi-v7a, arm64-v8a")
                                + row("unwanted", "APK", 103, "arm64-v8a");
                    }

                    @Override public File download(String url, String referer, String pkg,
                                                   String version, String type) {
                        throw new AssertionError("Variant resolution must only fetch metadata");
                    }
                }, release + "app-v7-android-apk-download/");

        assertEquals(List.of(release), requests);
        assertEquals(3, candidates.size());
        assertEquals("armeabi-v7a", candidates.get(0).architecture);
        assertEquals("apkm", candidates.get(1).type);
        assertEquals("arm64-v8a", candidates.get(1).architecture);
        assertTrue(candidates.get(2).architecture.contains("armeabi-v7a, arm64-v8a"));
    }

    @Test
    void matchesVariantPageAndItsKeyPageWithoutRemovingPartOfTheVariantSlug() {
        String url = "https://www.apkmirror.com/apk/lgelectronics/lg-gallery/lg-gallery-9-60-32-release/"
                + "lg-gallery-9-60-32-android-apk-download/";
        var variant = new HelperFacade.Candidate(url, "apk", null, -1, "armeabi-v7a", null);
        assertTrue(HelperFacade.matchesApkMirrorVariant(url, variant));
        assertTrue(HelperFacade.matchesApkMirrorVariant(url + "download/?key=test", variant));
        assertTrue(HelperFacade.matchesApkMirrorVariant(url.substring(0, url.length() - 1), variant));
        assertFalse(HelperFacade.matchesApkMirrorVariant(
                url.replace("32-android-apk-download", "32-arm64-android-apk-download"), variant));
    }

    @Test
    void latestApkMirrorUsesTheStableReleaseOnTheSuppliedAppPage() throws Exception {
        String appUrl = "https://www.apkmirror.com/apk/example/app/";
        var requests = new ArrayList<String>();
        var candidates = HelperFacade.apkMirror("com.example.app", "Example", "", new long[0],
                99, new HelperFacade.Fetcher() {
                    @Override public String get(String url, String referer) {
                        requests.add(url);
                        if (!url.equals(appUrl)) return row("v8", "APK", 102, "arm64-v8a");
                        return """
                                <a class="fontBlack" href="/apk/example/app/app-2-beta-release/">2 beta</a>
                                <a class="fontBlack" href="/apk/example/app/app-1-2-release/">1.2</a>
                                """;
                    }
                    @Override public File download(String url, String referer, String pkg,
                                                   String version, String type) {
                        throw new AssertionError("Only metadata is expected");
                    }
                }, appUrl);

        assertEquals(List.of(appUrl, appUrl + "app-1-2-release/"), requests);
        assertEquals(1, candidates.size());
        assertEquals("arm64-v8a", candidates.get(0).architecture);
    }

    @Test
    void fdroidKeepsTheSuggestedPrereleaseAndItsVariantsForAnExplicitFallback() throws Exception {
        var candidates = HelperFacade.fdroid("com.example.app", "", new long[0], new HelperFacade.Fetcher() {
            @Override public String get(String url, String referer) {
                return """
                        {"suggestedVersionCode": 12, "packages": [
                          {"versionName":"3-beta","versionCode":30},
                          {"versionName":"2-beta","versionCode":11},
                          {"versionName":"2-beta","versionCode":12},
                          {"versionName":"1","versionCode":10}
                        ]}
                        """;
            }
            @Override public File download(String url, String referer, String pkg,
                                           String version, String type) {
                throw new AssertionError("Only metadata is expected");
            }
        });
        assertEquals(List.of(12L, 11L, 10L), candidates.stream().map(it -> it.buildCode).toList());
        assertEquals(List.of("2-beta", "2-beta", "1"), candidates.stream().map(it -> it.version).toList());
    }

    private static String row(String variant, String kind, int code, String abi) {
        return """
                <div class="table-row">
                  <a href="/apk/example/app/app-1-2-release/app-%s-android-apk-download/">Download</a>
                  <span class="colorLightBlack">%d</span><span class="apkm-badge">%s</span>
                  <div>%s</div>
                </div>
                """.formatted(variant, code, kind, abi);
    }
}
