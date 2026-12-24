package app.morphe.gui.ui.screens.home.components

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.runtime.*
import app.morphe.engine.DownloadSourceState
import app.morphe.engine.model.SupportedApp
import app.morphe.gui.ui.components.MorpheBadge
import app.morphe.gui.ui.components.MorpheBadgeTone
import app.morphe.gui.ui.theme.MorpheTheme
import app.morphe.gui.util.currentLocale
import org.jetbrains.compose.resources.stringResource
import app.morphe.morphe_desktop.generated.resources.*
import java.text.NumberFormat

internal class ApkDownloadStatus(val app: SupportedApp, version: String?) {
    var version by mutableStateOf(version)
    var prerelease by mutableStateOf(false)

    fun beginVersion(value: String?, preview: Boolean) {
        version = value
        prerelease = preview
        sources = emptyMap()
        received = null
        total = null
    }
    var sources by mutableStateOf<Map<String, DownloadSourceState>>(emptyMap())
    var received by mutableStateOf<Long?>(null)
    var total by mutableStateOf<Long?>(null)
    var buildCheck by mutableStateOf<Pair<Int, Int>?>(null)

    fun checking(index: Int, count: Int) {
        buildCheck = if (index > 0) index to count else null
        if (index > 0) received = null
    }

    var mirrorPage by mutableStateOf<String?>(null)
    var failed by mutableStateOf(false)

    fun sourceChanged(source: String, state: DownloadSourceState) {
        sources = sources + (source to state)
        if (state == DownloadSourceState.SEARCHING) {
            received = null
            total = null
        }
    }
}

@Composable
internal fun downloadSize(status: ApkDownloadStatus): String {
    val received = status.received ?: return status.buildCheck?.let { (index, count) ->
        stringResource(Res.string.am_check_build, index, count)
    } ?: "—"
    val formatter = NumberFormat.getNumberInstance(currentLocale()).apply { maximumFractionDigits = 1 }
    fun mb(bytes: Long) = formatter.format(bytes / 1048576.0)
    return status.total?.let { "${mb(received)} / ${mb(it)} MB" } ?: "${mb(received)} MB"
}

@Composable
internal fun DownloadSourceBadge(name: String, state: DownloadSourceState) {
    val colors = MorpheTheme.colors
    val color = when (state) {
        DownloadSourceState.SEARCHING -> androidx.compose.ui.graphics.Color(0xFFFFC107)
        DownloadSourceState.UNAVAILABLE -> colors.error
        DownloadSourceState.FALLBACK -> colors.warning
        DownloadSourceState.DOWNLOADING, DownloadSourceState.SELECTED -> colors.success
    }
    val opacity = if (state == DownloadSourceState.SEARCHING) {
        val transition = rememberInfiniteTransition(label = "download search")
        val pulse by transition.animateFloat(
            initialValue = 0.18f,
            targetValue = 0.38f,
            animationSpec = infiniteRepeatable(tween(1000), RepeatMode.Reverse),
            label = "search badge background",
        )
        pulse
    } else 0.17f
    MorpheBadge(
        text = name,
        tone = MorpheBadgeTone.Primary,
        containerColor = color.copy(alpha = opacity),
        contentColor = if (state == DownloadSourceState.SEARCHING)
            androidx.compose.material3.MaterialTheme.colorScheme.onSurface else color,
    )
}
