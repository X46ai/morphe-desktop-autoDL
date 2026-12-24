// Adapted from the MIT-licensed upstream Morphe Download Helper test suite.
package app.morphe.engine.downloadhelper;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ApkMirrorArchitectureTest {
    private static String typedVariantRow(String href, String abi,
                                          String minAndroid, String code,
                                          boolean bundle, String dpi) {
        String badge = bundle
                ? "<span class=\"apkm-badge success\">BUNDLE</span>"
                : "<span class=\"apkm-badge\">APK</span>";
        return "<div class=\"table-row\">"
                + "<div class=\"table-cell\"><a href=\"" + href + "\">App</a>"
                + badge
                + "<span class=\"colorLightBlack\">" + code + "</span></div>"
                + "<div class=\"table-cell\">" + abi + "</div>"
                + "<div class=\"table-cell\">" + minAndroid + "</div>"
                + "<div class=\"table-cell\">" + dpi + "</div>"
                + "</div>";
    }

    @Test
    public void v7aSkipsTheArm64BundleAndKeepsTheUniversalApk() throws Exception {
        String arm64 = "/apk/dev/app/app-1-android-apk-download/";
        String universal = "/apk/dev/app/app-1-2-android-apk-download/";
        String page = typedVariantRow(arm64, "arm64-v8a", "Android 10+",
                "10", true, "240-640dpi")
                + typedVariantRow(universal, "universal", "Android 10+",
                "10", false, "nodpi");
        String[] v7a = {"armeabi-v7a", "armeabi"};

        ApkMirrorSearch.Variant onSplitPass = ApkMirrorSearch.chooseVariantInfo(
                page, "apkm", v7a, new long[]{}, 31, true, false);
        ApkMirrorSearch.Variant picked = ApkMirrorSearch.chooseVariantInfo(
                page, "apkm", v7a, new long[]{}, 31, true, true);

        assertNotNull(onSplitPass);
        assertEquals(universal, onSplitPass.url);
        assertFalse(onSplitPass.bundle);
        assertNotNull(picked);
        assertEquals(universal, picked.url);
        assertFalse(picked.bundle);
    }

    @Test
    public void arm64DeviceStillPrefersItsOwnBundleOverUniversal() throws Exception {
        String arm64 = "/apk/dev/app/app-1-android-apk-download/";
        String universal = "/apk/dev/app/app-1-2-android-apk-download/";
        String page = typedVariantRow(arm64, "arm64-v8a", "Android 10+",
                "10", true, "240-640dpi")
                + typedVariantRow(universal, "universal", "Android 10+",
                "10", false, "nodpi");

        ApkMirrorSearch.Variant picked = ApkMirrorSearch.chooseVariantInfo(
                page, "apkm", new String[]{"arm64-v8a"}, new long[]{}, 31, true, false);

        assertNotNull(picked);
        assertEquals(arm64, picked.url);
        assertTrue(picked.bundle);
    }

    @Test
    public void secondListedAbiIsEligibleWhenThePrimaryRowIsMissing() throws Exception {
        String v7a = "/apk/dev/app/app-1-android-apk-download/";
        String page = typedVariantRow(v7a, "armeabi-v7a", "Android 10+",
                "10", true, "nodpi");

        ApkMirrorSearch.Variant picked = ApkMirrorSearch.chooseVariantInfo(
                page, "apkm", new String[]{"arm64-v8a", "armeabi-v7a"},
                new long[]{10}, 31, true, false);

        assertNotNull(picked);
        assertEquals(v7a, picked.url);
    }

    @Test
    public void arm64OnlyPhoneDoesNotTakeV7aBundle() throws Exception {
        String v7a = "/apk/dev/app/app-1-android-apk-download/";
        String universal = "/apk/dev/app/app-1-2-android-apk-download/";
        String page = typedVariantRow(v7a, "armeabi-v7a", "Android 10+",
                "10", true, "nodpi")
                + typedVariantRow(universal, "universal", "Android 10+",
                "10", false, "nodpi");

        ApkMirrorSearch.Variant onSplitPass = ApkMirrorSearch.chooseVariantInfo(
                page, "apkm", new String[]{"arm64-v8a"}, new long[]{10},
                31, true, false);
        ApkMirrorSearch.Variant picked = ApkMirrorSearch.chooseVariantInfo(
                page, "apkm", new String[]{"arm64-v8a"}, new long[]{10},
                31, true, true);

        assertNotNull(onSplitPass);
        assertEquals(universal, onSplitPass.url);
        assertFalse(onSplitPass.bundle);
        assertNotNull(picked);
        assertEquals(universal, picked.url);
    }

    @Test
    public void emptyAbiListKeepsOnlyUniversal() throws Exception {
        String arm64 = "/apk/dev/app/app-1-android-apk-download/";
        String universal = "/apk/dev/app/app-1-2-android-apk-download/";
        String page = typedVariantRow(arm64, "arm64-v8a", "Android 10+",
                "10", true, "240-640dpi")
                + typedVariantRow(universal, "universal", "Android 10+",
                "10", false, "nodpi");

        ApkMirrorSearch.Variant picked = ApkMirrorSearch.chooseVariantInfo(
                page, "apk", new String[]{}, new long[]{10}, 31, true, true);
        ApkMirrorSearch.Variant missingList = ApkMirrorSearch.chooseVariantInfo(
                page, "apk", null, new long[]{10}, 31, true, true);

        assertNotNull(picked);
        assertEquals(universal, picked.url);
        assertNotNull(missingList);
        assertEquals(universal, missingList.url);
    }

    @Test
    public void sdkCompatibleBundleStaysWhenNoRowMatchesTheDeviceAbi() throws Exception {
        String arm64 = "/apk/dev/app/app-1-2-android-apk-download/";
        String universal = "/apk/dev/app/app-1-android-apk-download/";
        String page = typedVariantRow(universal, "universal", "Android 12L+",
                "10", true, "120-480dpi")
                + typedVariantRow(arm64, "arm64-v8a", "Android 10+",
                "10", true, "480-640dpi");

        ApkMirrorSearch.Variant picked = ApkMirrorSearch.chooseVariantInfo(
                page, "apkm", new String[]{"armeabi-v7a", "armeabi"},
                new long[]{}, 31, true, false);

        assertNotNull(picked);
        assertEquals(arm64, picked.url);
        assertTrue(picked.bundle);
    }

    @Test
    public void pickerHidesAbisTheDeviceCannotRun() {
        String arm64 = "/apk/dev/app/app-1-android-apk-download/";
        String universal = "/apk/dev/app/app-1-2-android-apk-download/";
        String page = typedVariantRow(arm64, "arm64-v8a", "Android 10+",
                "10", true, "240-640dpi")
                + typedVariantRow(universal, "universal", "Android 10+",
                "10", false, "nodpi");

        java.util.List<ApkMirrorSearch.Variant> variants =
                ApkMirrorSearch.compatibleVariants(
                        page, 31, true, new String[]{"armeabi-v7a", "armeabi"});

        assertEquals(1, variants.size());
        assertEquals(universal, variants.get(0).url);
    }

    @Test
    public void v7aDoesNotTakeAPlainRowWithAnotherBuildCode() throws Exception {
        String arm64 = "/apk/dev/app/app-1-android-apk-download/";
        String universal = "/apk/dev/app/app-1-2-android-apk-download/";
        String page = typedVariantRow(arm64, "arm64-v8a", "Android 10+",
                "10", true, "nodpi")
                + typedVariantRow(universal, "universal", "Android 10+",
                "9", false, "nodpi");

        ApkMirrorSearch.Variant picked = ApkMirrorSearch.chooseVariantInfo(
                page, "apkm", new String[]{"armeabi-v7a", "armeabi"},
                new long[]{10}, 31, true, false);

        assertNull(picked);
    }

    @Test
    public void abiMatchingIsExactForX86AndX86_64() {
        assertTrue(ApkMirrorSearch.supportsDeviceAbi("x86", new String[]{"x86"}));
        assertFalse(ApkMirrorSearch.supportsDeviceAbi("x86_64", new String[]{"x86"}));
        assertFalse(ApkMirrorSearch.supportsDeviceAbi("x86", new String[]{"x86_64"}));
        assertTrue(ApkMirrorSearch.supportsDeviceAbi("universal", new String[]{}));
    }
}
