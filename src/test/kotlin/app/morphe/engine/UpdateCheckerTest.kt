/*
 * Copyright 2026 Morphe.
 * https://github.com/MorpheApp/morphe-desktop
 */

package app.morphe.engine

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

class UpdateCheckerTest {

    private val name = "morphe-desktop-2.8.0-autoDL-v0.4.0-alpha.jar"
    private val digest = "a".repeat(64)
    private val body = """[{"tag_name":"v0.4.0-alpha","assets":[{"name":"$name","digest":"sha256:$digest"}]}]"""

    private fun check(json: String, channel: ReleaseChannel = ReleaseChannel.STABLE) =
        UpdateChecker.resolveRelease(json, "0.3.0-alpha", channel)

    @Test
    fun `autoDL tags and asset names are independent of the Desktop version`() {
        val info = assertIs<AppUpdateCheck.Available>(check(body)).info
        assertEquals("0.4.0-alpha", info.latestVersion)
        assertEquals(digest, info.assetSha256)
        assertEquals("https://github.com/X46ai/morphe-desktop-autoDL/releases/download/v0.4.0-alpha/$name", info.assetDownloadUrl)
        assertEquals("https://github.com/X46ai/morphe-desktop-autoDL/releases/tag/v0.4.0-alpha", info.downloadLink)
        assertEquals(AppUpdateCheck.UpToDate, check(body.replace("0.4.0", "0.3.0")))
        assertEquals(AppUpdateCheck.UpToDate, check(body.replace("0.4.0", "0.2.0")))
    }

    @Test
    fun `only published eligible releases are offered`() {
        val preview = body.replace("{\"tag_name", "{\"prerelease\":true,\"tag_name")
        assertEquals(AppUpdateCheck.UpToDate, check(preview))
        assertIs<AppUpdateCheck.Available>(check(preview, ReleaseChannel.DEV))
        assertEquals(AppUpdateCheck.UpToDate, check(preview.replace("prerelease", "draft"), ReleaseChannel.DEV))
    }

    @Test
    fun `reject unrelated or unverified assets`() {
        for (invalid in listOf("morphe-desktop-2.8.0-all.jar", "../$name", name.replace("0.4", "0.5"))) {
            assertEquals(AppUpdateCheck.Failed, check(body.replace(name, invalid)))
        }
        assertEquals(AppUpdateCheck.Failed, check(body.replace(digest, "bad")))
    }
}
