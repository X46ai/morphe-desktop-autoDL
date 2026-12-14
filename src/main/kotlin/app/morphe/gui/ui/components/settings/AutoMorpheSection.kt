package app.morphe.gui.ui.components.settings

import androidx.compose.runtime.Composable
import app.morphe.engine.config.AutoMorpheOptions
import app.morphe.gui.ui.components.MorpheDropdownItem
import app.morphe.gui.ui.components.SettingsStateHolder
import app.morphe.morphe_desktop.generated.resources.*
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource

internal data class AutoGroup(val title: String, val rows: List<AutoRow>)

internal class AutoRow(
    val title: StringResource,
    val description: StringResource,
    val values: List<Int> = emptyList(),
    val enabled: (AutoMorpheOptions) -> Boolean = { true },
    val read: (AutoMorpheOptions) -> Int,
    val write: (AutoMorpheOptions, Int) -> AutoMorpheOptions,
)

private val groups = listOf(
    Res.string.am_library to listOf(
        AutoRow(Res.string.am_showunpatched, Res.string.am_showunpatched_desc,
            read = { if (it.showUnpatched) 1 else 0 }, write = { o, v -> o.copy(showUnpatched = v != 0) }),
        AutoRow(Res.string.am_pruneoriginals, Res.string.am_pruneoriginals_desc,
            read = { if (it.pruneOriginals) 1 else 0 }, write = { o, v -> o.copy(pruneOriginals = v != 0) }),
    ),
    Res.string.am_downloads to listOf(
        AutoRow(Res.string.am_browserfirst, Res.string.am_browserfirst_desc,
            read = { if (it.browserFirst) 1 else 0 }, write = { o, v -> o.copy(browserFirst = v != 0) }),
        AutoRow(Res.string.am_reusedownloads, Res.string.am_reusedownloads_desc,
            read = { if (it.reuseDownloads) 1 else 0 }, write = { o, v -> o.copy(reuseDownloads = v != 0) }),
        AutoRow(Res.string.am_searchothersources, Res.string.am_searchothersources_desc,
            read = { if (it.searchOtherSources) 1 else 0 }, write = { o, v -> o.copy(searchOtherSources = v != 0) }),
        AutoRow(Res.string.am_prereleasefallback, Res.string.am_prereleasefallback_desc,
            enabled = { it.searchOtherSources },
            read = { if (it.prereleaseFallback) 1 else 0 }, write = { o, v -> o.copy(prereleaseFallback = v != 0) }),
        AutoRow(Res.string.am_targetsdk, Res.string.am_targetsdk_desc,
            values = listOf(0, 26, 27, 28, 29, 30, 31, 32, 33, 34, 35, 36, 37),
            read = { it.targetSdk }, write = { o, v -> o.copy(targetSdk = v) }),
        AutoRow(Res.string.am_readtimeoutseconds, Res.string.am_readtimeoutseconds_desc,
            values = listOf(15, 30, 45, 60, 90, 120, 180),
            read = { it.readTimeoutSeconds }, write = { o, v -> o.copy(readTimeoutSeconds = v) }),
    ),
    Res.string.am_batch to listOf(
        AutoRow(Res.string.am_downloadall, Res.string.am_downloadall_desc,
            read = { if (it.downloadAll) 1 else 0 }, write = { o, v -> o.copy(downloadAll = v != 0) }),
        AutoRow(Res.string.am_batchdelayseconds, Res.string.am_batchdelayseconds_desc,
            values = listOf(0, 1, 2, 5, 10, 15, 30, 60),
            read = { it.batchDelaySeconds }, write = { o, v -> o.copy(batchDelaySeconds = v) }),
        AutoRow(Res.string.am_continueafterfailure, Res.string.am_continueafterfailure_desc,
            read = { if (it.continueAfterFailure) 1 else 0 }, write = { o, v -> o.copy(continueAfterFailure = v != 0) }),
    ),
)

@Composable
internal fun autoMorpheGroups(query: String): List<AutoGroup> = groups.mapNotNull { (heading, rows) ->
    val title = stringResource(heading)
    val matches = rows.filter { row ->
        query.isBlank() || matchesSettingQuery(query, "AutoMorphe", title,
            stringResource(row.title), stringResource(row.description))
    }
    if (matches.isEmpty()) null else AutoGroup(title, matches)
}

@Composable
internal fun AutoMorpheSection(
    settings: SettingsStateHolder,
    isPatching: Boolean,
    sections: List<AutoGroup> = autoMorpheGroups(""),
) {
    val options = settings.engineConfig.autoMorphe
    val auto = stringResource(Res.string.am_auto)
    for (section in sections) {
        SettingsSection(title = section.title) {
            SettingsGroup {
                for (row in section.rows) {
                    val current = row.read(options)
                    val title = stringResource(row.title)
                    val description = stringResource(row.description)
                    val enabled = !isPatching && row.enabled(options)
                    val set = { value: Int -> settings.changeAutoMorphe { row.write(it, value) } }
                    if (row.values.isEmpty()) {
                        toggleItem(key = row.title, title = title, description = description,
                            disabledDescription = if (isPatching) null else description,
                            enabled = enabled, checked = current == 1, onCheckedChange = { set(if (it) 1 else 0) })
                    } else {
                        fun label(value: Int) = when {
                            row.title != Res.string.am_targetsdk -> "$value s"
                            value == 0 -> auto
                            else -> "API $value"
                        }
                        dropdownItem(key = row.title, title = title, description = description,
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
