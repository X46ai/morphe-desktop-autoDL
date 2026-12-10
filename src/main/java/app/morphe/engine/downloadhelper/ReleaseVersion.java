package app.morphe.engine.downloadhelper;

import java.util.regex.Pattern;

/** Recognizes version labels that describe a prerelease on provider pages or in APK manifests. */
public final class ReleaseVersion {
    private static final Pattern PRERELEASE = Pattern.compile(
            "(?i)(?<![a-z])(?:alpha|beta|preview|nightly|snapshot|canary|dev|rc)(?![a-z])");

    private ReleaseVersion() {}

    public static boolean isStable(String version) {
        return version != null && !version.isBlank() && !PRERELEASE.matcher(version).find();
    }
}
