package app.morphe.gui.ui.components.settings

import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.dp
import app.morphe.engine.config.ApkChannel
import app.morphe.engine.config.ApkProvider
import app.morphe.engine.config.providers
import app.morphe.engine.config.AutoMorpheOptions
import app.morphe.gui.ui.components.MorpheDropdownItem
import app.morphe.gui.ui.components.SettingsStateHolder
import app.morphe.morphe_desktop.generated.resources.*
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource

internal data class AutoGroup(val id: SettingsSectionId, val title: String, val rows: List<AutoRow>)

internal class AutoRow(
    val key: String,
    val title: StringResource,
    val description: StringResource,
    val values: List<Int> = emptyList(),
    val channel: Boolean = false,
    val enabled: (AutoMorpheOptions) -> Boolean = { true },
    val read: (AutoMorpheOptions) -> Int = { 0 },
    val write: (AutoMorpheOptions, Int) -> AutoMorpheOptions = { o, _ -> o },
)

private val groups = listOf(
    Res.string.am_library to listOf(
        AutoRow("am_showunpatched", Res.string.am_showunpatched, Res.string.am_showunpatched_desc,
            read = { if (it.showUnpatched) 1 else 0 }, write = { o, v -> o.copy(showUnpatched = v != 0) }),
        AutoRow("am_pruneoriginals", Res.string.am_pruneoriginals, Res.string.am_pruneoriginals_desc,
            read = { if (it.pruneOriginals) 1 else 0 }, write = { o, v -> o.copy(pruneOriginals = v != 0) }),
    ),
    Res.string.am_downloads to listOf(
        AutoRow("am_browserfirst", Res.string.am_browserfirst, Res.string.am_browserfirst_desc,
            read = { if (!it.browserFirst) 1 else 0 }, write = { o, v -> o.copy(browserFirst = v == 0) }),
        AutoRow("am_reusedownloads", Res.string.am_reusedownloads, Res.string.am_reusedownloads_desc,
            read = { if (it.reuseDownloads) 1 else 0 }, write = { o, v -> o.copy(reuseDownloads = v != 0) }),
        AutoRow("am_patch_channel", Res.string.am_patch_channel, Res.string.am_patch_channel_desc, ApkChannel.entries.indices.toList(),
            channel = true, read = { it.patchChannel.ordinal }, write = { o, v -> o.copy(patchChannel = ApkChannel.entries[v]) }),
        AutoRow("am_sources", Res.string.am_sources, Res.string.am_sources_desc),
        AutoRow("am_arch", Res.string.am_arch, Res.string.am_arch_desc),
        AutoRow("am_prereleasefallback", Res.string.am_prereleasefallback, Res.string.am_manual_fallback,
            enabled = { ApkProvider.FDROID in it.providers() },
            read = { if (it.prereleaseFallback) 1 else 0 }, write = { o, v -> o.copy(prereleaseFallback = v != 0) }),
        AutoRow("am_targetsdk", Res.string.am_targetsdk, Res.string.am_targetsdk_desc,
            values = listOf(0, 26, 27, 28, 29, 30, 31, 32, 33, 34, 35, 36, 37),
            read = { it.targetSdk }, write = { o, v -> o.copy(targetSdk = v) }),
        AutoRow("am_readtimeoutseconds", Res.string.am_readtimeoutseconds, Res.string.am_readtimeoutseconds_desc,
            values = listOf(15, 30, 45, 60, 90, 120, 180),
            read = { it.readTimeoutSeconds }, write = { o, v -> o.copy(readTimeoutSeconds = v) }),
    ),
    Res.string.am_batch to listOf(
        AutoRow("am_batch_channel", Res.string.am_batch_channel, Res.string.am_batch_channel_desc, ApkChannel.entries.indices.toList(),
            channel = true, read = { it.batchChannel.ordinal }, write = { o, v -> o.copy(batchChannel = ApkChannel.entries[v]) }),
        AutoRow("am_downloadall", Res.string.am_downloadall, Res.string.am_downloadall_desc,
            read = { if (it.downloadAll) 1 else 0 }, write = { o, v -> o.copy(downloadAll = v != 0) }),
        AutoRow("am_batchdelayseconds", Res.string.am_batchdelayseconds, Res.string.am_batchdelayseconds_desc,
            values = listOf(0, 1, 2, 5, 10, 15, 30, 60),
            read = { it.batchDelaySeconds }, write = { o, v -> o.copy(batchDelaySeconds = v) }),
        AutoRow("am_continueafterfailure", Res.string.am_continueafterfailure, Res.string.am_continueafterfailure_desc,
            read = { if (it.continueAfterFailure) 1 else 0 }, write = { o, v -> o.copy(continueAfterFailure = v != 0) }),
    ),
)

@Composable
internal fun autoMorpheGroups(query: String): List<AutoGroup> = groups.mapNotNull { (heading, rows) ->
    val title = stringResource(heading)
    val matches = rows.filter { row ->
        query.isBlank() || matchesSettingQuery(query, listOf("AutoMorphe", title,
            stringResource(row.title), stringResource(row.description), when (row.title) {
                Res.string.am_sources -> ApkProvider.entries.joinToString { it.title }
                Res.string.am_arch -> "ABI ARM64 arm64-v8a armeabi-v7a x86 x86_64 universal"
                else -> if (row.channel) "stable stabiel prerelease" else ""
            }))
    }
    if (matches.isEmpty()) null else AutoGroup(SettingsCategory.AUTOMORPHE.sections.first { it.titleRes == heading }, title, matches)
}

@Composable
internal fun AutoMorpheSection(
    settings: SettingsStateHolder,
    isPatching: Boolean,
    sections: List<AutoGroup> = autoMorpheGroups(""),
) {
    val options = settings.engineConfig.autoMorphe
    val auto = stringResource(Res.string.am_auto)
    val channels = listOf(Res.string.am_stable, Res.string.am_preview, Res.string.am_then_preview).map { stringResource(it) }
    val explanations = listOf(Res.string.am_stable_desc, Res.string.am_preview_desc, Res.string.am_then_desc).map { stringResource(it) }
    for (section in sections) {
        SettingsSection(id = section.id) {
            SettingsGroup {
                for (row in section.rows) {
                    val current = row.read(options)
                    val title = stringResource(row.title)
                    val description = stringResource(row.description)
                    val enabled = !isPatching && row.enabled(options)
                    val set = { value: Int -> settings.changeAutoMorphe { row.write(it, value) } }
                    if (row.title == Res.string.am_sources || row.title == Res.string.am_arch) {
                        blockItem(key = row.key, title = title, keywords = listOf(description,
                            if (row.title == Res.string.am_sources) ApkProvider.entries.joinToString { it.title }
                            else "ABI ARM64 arm64-v8a armeabi-v7a x86 x86_64 universal")) {
                            RankedDownloads(settings, row.title == Res.string.am_sources, title, description, enabled)
                        }
                    } else if (row.values.isEmpty()) {
                        toggleItem(key = row.key, title = title, description = description,
                            disabledDescription = if (isPatching) null else description,
                            enabled = enabled, checked = current == 1, onCheckedChange = { set(if (it) 1 else 0) })
                    } else {
                        fun label(value: Int) = when {
                            row.channel -> channels[value]
                            row.title != Res.string.am_targetsdk -> "$value s"
                            value == 0 -> auto
                            else -> "API $value"
                        }
                        dropdownItem(key = row.key, title = title,
                            description = if (row.channel) "$description ${explanations[current]}" else description,
                            dropdownWidth = if (row.channel) 222.dp else 150.dp,
                            enabled = enabled, selectedLabel = label(current),
                            items = row.values.map { value ->
                                MorpheDropdownItem(label = label(value), selected = current == value,
                                    onClick = { set(value) })
                            })
                    }
                }
            }
        }
    }
}
