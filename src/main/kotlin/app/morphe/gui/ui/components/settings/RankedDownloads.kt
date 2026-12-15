package app.morphe.gui.ui.components.settings

import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.morphe.engine.apk.DownloadAbi
import app.morphe.engine.config.*
import app.morphe.gui.ui.components.*
import app.morphe.gui.ui.icons.MorpheIcons
import app.morphe.morphe_desktop.generated.resources.*
import org.jetbrains.compose.resources.stringResource

@Composable
internal fun RankedDownloads(
    settings: SettingsStateHolder,
    sources: Boolean,
    title: String,
    description: String,
    enabled: Boolean,
) {
    val options = settings.engineConfig.autoMorphe
    val choices = if (sources) ApkProvider.entries.orderedBy(options.providerOrder).map {
        it.name to when (it) {
            ApkProvider.ORIGINAL -> stringResource(Res.string.am_original)
            ApkProvider.OFFICIAL -> stringResource(Res.string.am_official)
            else -> it.title
        }
    } else defaultAbis.orderedBy(options.abiOrder).map {
        it.name to when (it) {
            DownloadAbi.UNIVERSAL -> stringResource(Res.string.am_universal)
            DownloadAbi.INDEPENDENT -> stringResource(Res.string.am_independent)
            else -> it.label
        }
    }
    val active = if (sources) options.providers().map { it.name } else options.architectures().map { it.name }
    val ids = choices.map { it.first }
    fun move(index: Int, by: Int) {
        val order = ids.toMutableList().apply { add(index + by, removeAt(index)) }
        settings.changeAutoMorphe { if (sources) it.copy(providerOrder = order) else it.copy(abiOrder = order) }
    }

    Text(title, style = MaterialTheme.typography.titleMedium)
    Text(description + " " + stringResource(Res.string.am_rank_hint), style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant)
    Spacer(Modifier.height(6.dp))
    choices.forEachIndexed { index, (id, label) ->
        key(id) {
            val rank = active.indexOf(id)
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(if (rank < 0) "–" else (rank + 1).toString(), Modifier.width(22.dp))
                Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                MorpheIconButton(MorpheIcons.ArrowUpward, "${stringResource(Res.string.am_up)} $label",
                    enabled = enabled && index > 0, onClick = { move(index, -1) })
                MorpheIconButton(MorpheIcons.ArrowDownward, "${stringResource(Res.string.am_down)} $label",
                    enabled = enabled && index < ids.lastIndex, onClick = { move(index, 1) })
                MorpheSwitch(checked = rank >= 0, enabled = enabled && (rank < 0 || active.size > 1),
                    onCheckedChange = { checked ->
                        settings.changeAutoMorphe { current ->
                            val disabled = if (sources) ApkProvider.entries.minus(current.providers().toSet())
                                .map { it.name }.toSet() else current.disabledAbis
                            val next = if (checked) disabled - id else disabled + id
                            if (ids.all { it in next }) current
                            else if (sources) current.copy(searchOtherSources = true, disabledProviders = next)
                            else current.copy(disabledAbis = next)
                        }
                    })
            }
        }
    }
}
