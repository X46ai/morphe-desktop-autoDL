package app.morphe.engine

import java.io.IOException
import kotlin.test.*

class DownloadGuardsTest {
    @Test fun mirrorOnlyOpensTheTrustedReleasePath() {
        val release = "https://www.apkmirror.com/apk/instagram/instagram-instagram/instagram-458-0-0-58-163-release/"
        assertEquals(release, mirrorBrowserPage(release + "variant/download/?key=private"))
        assertNull(mirrorBrowserPage(release.replace(".com", ".com.invalid")))
        assertNull(mirrorBrowserPage("https://www.apkmirror.com/?s=test"))
    }

    @Test fun pureSelectsExactVersionAndBuildOnly() {
        val pkg = "com.instagram.android"
        val base = "https://apkpure.com/instagram-app/$pkg"
        val version = "458.0.0.58.163"
        val page = "$base/download/$version"
        val links = """<a href="$page.1"></a><a href="$page"></a>"""
        assertEquals(page, PurePages.versionPage("$base/versions", links, pkg, version))
        assertNull(PurePages.versionPage("$base/versions", links, pkg, "458"))
        val url = "https://d.apkpure.com/b/XAPK/$pkg?versionCode=386421780"
        val html = """<a href="$url"></a><a href="${url}1"></a><a href="$url"></a>"""
        assertEquals(listOf(url to 386421780L), PurePages.downloads(html, pkg, setOf(386421780)))
        assertTrue(PurePages.downloads(html, pkg, setOf(386513158)).isEmpty())
        assertTrue(PurePages.downloads(html, "other.pkg", emptySet()).isEmpty())
    }

    @Test fun uptodownDeduplicatesHashesAndOnlyLimitsNonRangeRequests() {
        val guard = UptodownGuard(setOf(42))
        guard.start("abc")
        assertFailsWith<IOException> { guard.start("ABC") }
        guard.defer("abc")
        guard.start("abc")
        repeat(48) { guard.start(null) }
        guard.noRange()
        guard.start(null)
        guard.noRange()
        assertFailsWith<IOException> { guard.start(null) }
    }
}
