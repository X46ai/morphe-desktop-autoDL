package app.morphe.engine.downloadhelper;

/** JVM logging adapter for the vendored helper source. */
final class HelperLog {
    private HelperLog() {}
    static void info(String message) {
        java.util.logging.Logger.getLogger("app.morphe.downloadhelper").info(message);
    }
    static void error(String message, Throwable failure) {
        java.util.logging.Logger.getLogger("app.morphe.downloadhelper").log(
            java.util.logging.Level.WARNING, message, failure);
    }
}
