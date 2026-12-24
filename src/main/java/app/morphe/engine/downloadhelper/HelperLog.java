package app.morphe.engine.downloadhelper;

import java.util.regex.Pattern;

/** JVM logging adapter for the vendored helper source. */
public final class HelperLog {
    private static final Pattern URL = Pattern.compile("(?i)https?://([^/\\s?#)]+)[^\\s)]*");
    private static final Pattern QUERY = Pattern.compile("\\?[^\\s)]*");
    private HelperLog() {}

    public static String redact(String message) {
        return QUERY.matcher(URL.matcher(message).replaceAll("$1")).replaceAll("");
    }

    static void info(String message) {
        java.util.logging.Logger.getLogger("app.morphe.downloadhelper").info(redact(message));
    }
    static void error(String message, Throwable failure) {
        java.util.logging.Logger.getLogger("app.morphe.downloadhelper").warning(
                redact(message + ": " + failure.getMessage()));
    }
}
