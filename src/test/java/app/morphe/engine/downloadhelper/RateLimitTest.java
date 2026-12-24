package app.morphe.engine.downloadhelper;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class RateLimitTest {
    @Test void distinguishesRateLimitsFromAccessErrors() {
        assertTrue(GitHubRateLimitException.detected(403, "0", null, ""));
        assertTrue(GitHubRateLimitException.detected(403, null, null, "API rate limit exceeded"));
        assertTrue(GitHubRateLimitException.detected(403, null, "10", ""));
        assertTrue(GitHubRateLimitException.detected(429, null, null, ""));
        assertFalse(GitHubRateLimitException.detected(403, "5", null, "forbidden"));
        assertFalse(GitHubRateLimitException.detected(404, "0", null, "not found"));
    }

    @Test void uiMessagesExcludeSignedPathsAndTokens() {
        assertEquals("GET dw.uptodown.com", HelperLog.redact("GET https://dw.uptodown.com/dwn/token?key=abc"));
        assertEquals("Key: /download/", HelperLog.redact("Key: /download/?key=abc"));
    }
}
