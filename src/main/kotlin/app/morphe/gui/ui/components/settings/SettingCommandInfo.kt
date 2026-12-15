package app.morphe.gui.ui.components.settings

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import app.morphe.desktop.command.settingCatalog
import app.morphe.gui.ui.components.MorpheIconButton
import app.morphe.gui.ui.icons.MorpheIcons
import app.morphe.morphe_desktop.generated.resources.*
import org.jetbrains.compose.resources.stringResource
import java.io.File

private val byRow = settingCatalog.groupBy { it.row }
private val jarName by lazy {
    runCatching { File(SettingCommandLocation::class.java.protectionDomain.codeSource.location.toURI()).name }
        .getOrNull()?.takeIf { it.matches(Regex("[A-Za-z0-9._-]+[.]jar")) } ?: "AutoMorphe.jar"
}
private object SettingCommandLocation

@Composable
internal fun SettingCommandInfo(row: Any?, content: @Composable () -> Unit) {
    val commands = byRow[row as? String]
    if (commands == null) {
        content()
        return
    }
    var expanded by remember(row) { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.weight(1f)) { content() }
        MorpheIconButton(MorpheIcons.Info, stringResource(Res.string.cli_info) + " " + commands.first().name,
            onClick = { expanded = !expanded })
    }
    if (expanded) {
        Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(stringResource(Res.string.cli_usage), style = MaterialTheme.typography.bodySmall)
            for (setting in commands) {
                SelectionContainer {
                    Text(setting.command(jarName), fontFamily = FontFamily.Monospace,
                        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary)
                }
                val explanation = when {
                    setting.secret -> stringResource(Res.string.cli_secret)
                    setting.values.startsWith("CSV ") -> stringResource(Res.string.cli_csv) + " " + setting.values.drop(4)
                    else -> setting.values
                }
                Text(explanation, style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}
