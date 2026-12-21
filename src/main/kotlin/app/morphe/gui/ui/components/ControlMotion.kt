package app.morphe.gui.ui.components

import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.snap
import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf

/** Allows an entire settings subtree to opt out without changing other screens. */
internal val LocalInstantControls = staticCompositionLocalOf { false }

@Composable
internal fun <T> controlMotion(normal: FiniteAnimationSpec<T>): FiniteAnimationSpec<T> =
    if (LocalInstantControls.current) snap() else normal
