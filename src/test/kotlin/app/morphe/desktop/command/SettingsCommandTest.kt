package app.morphe.desktop.command

import app.morphe.engine.config.*
import app.morphe.gui.data.repository.ConfigRepository
import java.io.File
import kotlin.io.path.createTempDirectory
import kotlin.test.*
import kotlinx.coroutines.runBlocking

class SettingsCommandTest {
    private val dir = createTempDirectory().toFile()
    private val file = File(dir, "config.json")
    @AfterTest fun cleanup() { dir.deleteRecursively() }

    private fun run(name: String, value: String? = null, secret: String? = null) =
        changeSetting(file, settingCatalog.single { it.name == name }, value) { secret }

    @Test fun legacyAppIconsPreferenceSurvivesUpgrade() {
        file.writeText("""{"showAppIcons":false,"autoMorphe":{"browserFirst":true}}""")
        assertEquals("off", run("show-app-icons"))
        run("show-app-icons", "on")
        assertFalse(file.readText().contains("showAppIcons"))
        assertTrue(runBlocking { ConfigRepository(file).loadConfig().downloadMissingAppIcons })
        assertEquals("off", run("download-on-left-click"))
    }

    @Test fun directDownloadPreservesExistingMousePreferences() {
        val key = "download-on-left-click"
        assertEquals("on", run(key))
        file.writeText("""{"autoMorphe":{"browserFirst":true}}""")
        assertEquals("off", run(key))
        run(key, "on")
        assertFalse(runBlocking { EngineConfigRepository(file).loadConfig().autoMorphe.browserFirst })
        run(key, "off")
        assertTrue(runBlocking { EngineConfigRepository(file).loadConfig().autoMorphe.browserFirst })
    }

    @Test fun commandReferenceMatchesCatalog() {
        assertEquals(settingsReference().trimEnd(), File("docs/CLI_SETTINGS.md").readLines().joinToString("\n"),
            "Refresh docs/CLI_SETTINGS.md with settings list")
    }

    @Test fun examplesAreValidAndSecretsStayHidden() {
        assertEquals(settingCatalog.size, settingCatalog.distinctBy { it.name }.size)
        for (setting in settingCatalog) {
            val result = run(setting.name, setting.example, "sample-secret")
            assertEquals(result, run(setting.name), setting.name)
            if (setting.secret) {
                assertEquals("configured", result)
                assertEquals("unset", run(setting.name, "clear"))
                assertFailsWith<IllegalArgumentException> { run(setting.name, "sample-secret") }
            }
        }
        assertFalse(settingsReference().contains("sample-secret"))
    }

    @Test fun listsAndChannelsReachGuiWithoutOverwritingOtherData() = runBlocking {
        file.writeText("""{"extra":"retained","autoMorphe":{"future":true,"searchOtherSources":false}}""")
        run("download-sources", "github,fdroid")
        run("download-variants", "x86_64,arm64-v8a")
        run("patch-channel", "prerelease")
        run("batch-channel", "stable")
        run("expert-mode", "on")
        run("keep-originals", "copy")
        run("keep-x86", "off")
        val engine = EngineConfigRepository(file).loadConfig()
        assertEquals(listOf(ApkProvider.GITHUB, ApkProvider.FDROID), engine.autoMorphe.providers())
        assertEquals(listOf("X86_64","ARM64"), engine.autoMorphe.architectures().map { it.name })
        assertEquals(ApkChannel.PRERELEASE, engine.autoMorphe.patchChannel)
        assertEquals(ApkChannel.STABLE, engine.autoMorphe.batchChannel)
        assertEquals("COPY", engine.saveOriginalApkMode()?.name)
        assertFalse("x86" in engine.keepArchitectures)
        assertFalse(ConfigRepository(file).loadConfig().useSimpleMode)
        assertTrue("future" in file.readText() && "retained" in file.readText())
    }

    @Test fun invalidSettingsAndBrokenConfigAreNeverWritten() {
        file.writeText("{}")
        for ((key, value) in listOf("batch-channel" to "unsafe", "download-sources" to "fdroid,FDROID",
            "download-variants" to "", "download-variants" to "invalid", "target-sdk" to "900",
            "enable-parallax" to "typo", "read-timeout-seconds" to "0")) {
            assertFailsWith<IllegalArgumentException> { run(key, value) }
            assertEquals("{}", file.readText())
        }
        file.writeText("{")
        assertFails { run("theme", "dark") }
        assertEquals("{", file.readText())
    }
}
