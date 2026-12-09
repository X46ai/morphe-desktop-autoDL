package app.morphe.engine.downloadhelper;

/** Compatibility shim for the helper's Android TextUtils.isEmpty. */
final class TextUtils {
    private TextUtils() {}
    static boolean isEmpty(CharSequence value) { return value == null || value.length() == 0; }
}
