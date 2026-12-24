package app.morphe.engine.downloadhelper;

import java.io.IOException;
import java.util.Locale;

public final class GitHubRateLimitException extends IOException {
    GitHubRateLimitException(int status, String reset) {
        super("GitHub API rate limit reached (HTTP " + status + ")"
                + (reset == null ? "" : ", reset epoch: " + reset));
    }

    static boolean detected(int status, String remaining, String retryAfter, String message) {
        return status == 429 || (status == 403 && ("0".equals(remaining) || retryAfter != null
                || message.toLowerCase(Locale.ROOT).contains("rate limit")));
    }
}
