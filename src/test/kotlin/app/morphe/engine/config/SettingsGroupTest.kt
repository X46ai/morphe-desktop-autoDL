@file:Suppress("DEPRECATION", "DEPRECATION_ERROR")
@file:OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)

package app.morphe.engine.config

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.state.ToggleableState
import app.morphe.gui.ui.components.settings.SettingsGroup
import app.morphe.gui.ui.theme.MorpheTheme
import app.morphe.gui.ui.theme.ThemePreference
import kotlin.test.Test
import kotlin.test.assertEquals

class SettingsGroupTest {
    @Test fun switchesRecomposeWithoutChangingTabs() {
        val first = mutableStateOf(false)
        val second = mutableStateOf(false)
        val scene = ImageComposeScene(width = 620, height = 300) {
            MorpheTheme(themePreference = ThemePreference.LIGHT) {
                SettingsGroup {
                    toggleItem(key = "one", title = "One", checked = first.value,
                        onCheckedChange = { first.value = it })
                    toggleItem(key = "two", title = "Two", checked = second.value,
                        onCheckedChange = { second.value = it })
                }
            }
        }
        try {
            val clicks = mutableListOf<() -> Boolean>()
            fun states(): List<ToggleableState> {
                clicks.clear()
                repeat(3) { scene.render(System.nanoTime()).close() }
                val result = mutableListOf<ToggleableState>()
                fun visit(node: SemanticsNode) {
                    node.config.getOrNull(SemanticsProperties.ToggleableState)?.let {
                        result.add(it)
                        clicks.add(requireNotNull(node.config[SemanticsActions.OnClick].action))
                    }
                    node.children.forEach(::visit)
                }
                scene.semanticsOwners.forEach { visit(it.unmergedRootSemanticsNode) }
                return result
            }
            assertEquals(listOf(ToggleableState.Off, ToggleableState.Off), states())
            check(clicks[0]())
            assertEquals(listOf(ToggleableState.On, ToggleableState.Off), states())
            check(clicks[1]())
            assertEquals(listOf(ToggleableState.On, ToggleableState.On), states())
            check(clicks[0]())
            assertEquals(listOf(ToggleableState.Off, ToggleableState.On), states())
        } finally {
            scene.close()
        }
    }
}
