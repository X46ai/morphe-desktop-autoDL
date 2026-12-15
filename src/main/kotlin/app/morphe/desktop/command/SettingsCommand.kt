package app.morphe.desktop.command

import app.morphe.engine.MorpheData
import app.morphe.engine.config.EngineConfig
import app.morphe.engine.config.mergeAndSaveJsonObject
import app.morphe.gui.data.model.AppConfig
import app.morphe.gui.data.repository.ConfigMigration
import java.io.File
import java.util.concurrent.Callable
import kotlinx.serialization.json.*
import picocli.CommandLine.*

internal fun settingsReference() = buildString {
    appendLine("# AutoMorphe settings")
    appendLine()
    appendLine("Close the desktop app before editing its saved settings. Replace AutoMorphe.jar with your JAR filename.")
    appendLine("Use `java -jar AutoMorphe.jar settings list` for this list and `java -jar AutoMorphe.jar settings get NAME` to read a setting.")
    appendLine("CSV replaces the enabled list in priority order. Omitted entries are disabled. Keep at least one entry.")
    appendLine("Use stdin for a hidden prompt or pipe one line. The clear option removes the stored value. Reading secrets only reports their status.")
    appendLine("Quote paths with spaces. Use default to restore the default path. For target-sdk, 0 selects automatic detection.")
    appendLine()
    appendLine("| Example | Accepted values |")
    appendLine("| --- | --- |")
    for (setting in settingCatalog) appendLine("| `${setting.command("AutoMorphe.jar")}` | ${setting.values} |")
}

private fun Preferences.fields(): Map<String, JsonElement> =
    settingsJson.encodeToJsonElement(gui).jsonObject + settingsJson.encodeToJsonElement(engine).jsonObject

/** Only write changed keys, preserving unknown fields and unrelated UI/engine state. */
internal fun changeSetting(file: File, setting: Setting, input: String?, stdin: () -> String?): String {
    val raw = if (file.exists()) settingsJson.parseToJsonElement(file.readText()).jsonObject else JsonObject(emptyMap())
    val before = Preferences(settingsJson.decodeFromJsonElement<AppConfig>(raw), settingsJson.decodeFromJsonElement<EngineConfig>(raw))
    if (input == null) return setting.read(before)
    val after = try {
        when {
            !setting.secret -> setting.apply(before, input)
            input == "clear" -> setting.write(before, "")
            input == "stdin" -> setting.apply(before, requireNotNull(stdin()))
            else -> error("Use stdin")
        }
    } catch (_: Exception) {
        throw IllegalArgumentException("Expected ${setting.values}")
    }
    val original = before.fields()
    val changes = after.fields().filter { (key, value) -> original[key] != value }.toMutableMap()
    if ("autoMorphe" in changes) {
        val old = original.getValue("autoMorphe").jsonObject
        val diff = changes.getValue("autoMorphe").jsonObject.filter { (key, value) -> old[key] != value }
        changes["autoMorphe"] = JsonObject(raw["autoMorphe"]?.jsonObject.orEmpty() + diff)
    }
    if (changes.isNotEmpty()) mergeAndSaveJsonObject(file, settingsJson, JsonObject(changes))
    return setting.read(after)
}

@Command(name = "settings", mixinStandardHelpOptions = true,
    description = ["List, read or change saved settings. Close the desktop app before writing.",
        "settings list | settings get NAME | settings set NAME VALUE"])
internal class SettingsCommand : Callable<Int> {
    @Parameters(arity = "0..3", paramLabel = "ACTION [NAME [VALUE]]")
    private var args: List<String> = emptyList()

    override fun call(): Int {
        if (args.isEmpty() || args == listOf("list")) {
            print(settingsReference())
            return 0
        }
        val setting = settingCatalog.find { it.name == args.getOrNull(1) }
        if (setting == null || !(args[0] == "get" && args.size == 2 || args[0] == "set" && args.size == 3)) {
            System.err.println("Use settings list, settings get NAME or settings set NAME VALUE")
            return 2
        }
        return try {
            ConfigMigration.runIfNeeded()
            val result = changeSetting(MorpheData.configFile, setting, args.getOrNull(2)) {
                val console = System.console()
                if (console == null) System.`in`.bufferedReader().readLine()
                else console.readPassword("%s > ", setting.name)?.let { chars ->
                    try { String(chars) } finally { chars.fill(0.toChar()) }
                }
            }
            println(result)
            0
        } catch (_: IllegalArgumentException) {
            System.err.println("Check config.json and the value for ${setting.name}. Expected ${setting.values}")
            2
        } catch (_: Exception) {
            System.err.println("Could not read or write settings. Check config.json and its permissions.")
            1
        }
    }
}
