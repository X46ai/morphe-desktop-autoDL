// MIT licensed upstream source: https://github.com/GeneralZyonix/morphe-download-helper/blob/main/app/src/main/java/be/alterra/morphehelper/SplitSearchPlan.java
// Adapted for JVM/Desktop (package, Android utility adapters).
package app.morphe.engine.downloadhelper;

import java.io.IOException;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/** Split requests search for a split archive, then a plain APK. */
final class SplitSearchPlan {

    enum Pass {
        SPLIT,
        PLAIN
    }

    /** Try the next source. Do not record this as a failed lookup. */
    static final class PlainDeferredException extends IOException {
        PlainDeferredException(String message) {
            super(message);
        }
    }

    private SplitSearchPlan() {
    }

    static boolean isSplitType(String fileType) {
        return "xapk".equalsIgnoreCase(fileType)
                || "apks".equalsIgnoreCase(fileType)
                || "apkm".equalsIgnoreCase(fileType);
    }

    /** Split requests get a split pass, then a plain pass. Other requests do not. */
    static List<Pass> passes(String fileType) {
        if (!isSplitType(fileType)) {
            return Collections.singletonList(Pass.PLAIN);
        }
        return Arrays.asList(Pass.SPLIT, Pass.PLAIN);
    }

    static void releaseIfDeferred(Set<String> attempted, String source,
                                  boolean deferred) {
        if (deferred && attempted != null && source != null) {
            attempted.remove(source);
        }
    }

    /** True when a plain APK may be downloaded for this request on this pass. */
    static boolean acceptPlain(String fileType, Pass pass) {
        return pass != Pass.SPLIT || !isSplitType(fileType);
    }

    /**
     * The asset kind a source should ask for on this pass. Split requests ask
     * for a plain APK only on the plain pass, so sources that filter by kind
     * (such as Uptodown) can still supply their standalone fallback.
     */
    static String lookupFileType(String fileType, Pass pass) {
        if (isSplitType(fileType) && pass == Pass.PLAIN) {
            return "apk";
        }
        return fileType;
    }

    /** True when the URL path is a split archive rather than a plain APK. */
    static boolean isSplitUrl(String url) {
        String path = pathWithoutQuery(url);
        return path.endsWith(".xapk")
                || path.endsWith(".apks")
                || path.endsWith(".apkm");
    }

    /**
     * True when the URL path is a plain {@code .apk}. Split extensions are
     * excluded even though {@code .xapk} ends with {@code apk}.
     */
    static boolean isPlainApkUrl(String url) {
        String path = pathWithoutQuery(url);
        return path.endsWith(".apk") && !isSplitUrl(path);
    }

    private static String pathWithoutQuery(String url) {
        if (url == null || url.isEmpty()) {
            return "";
        }
        String lower = url.toLowerCase(Locale.US);
        int query = lower.indexOf('?');
        if (query >= 0) {
            lower = lower.substring(0, query);
        }
        return lower;
    }
}
