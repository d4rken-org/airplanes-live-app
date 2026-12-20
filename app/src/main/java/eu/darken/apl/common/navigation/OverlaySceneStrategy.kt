package eu.darken.apl.common.navigation

import androidx.activity.compose.BackHandler
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.navigation3.runtime.NavEntry
import androidx.navigation3.runtime.NavKey
import androidx.navigation3.scene.OverlayScene
import androidx.navigation3.scene.Scene
import androidx.navigation3.scene.SceneStrategy
import androidx.navigation3.scene.SceneStrategyScope

/**
 * Shows sheets and dialogs over the screen below them. Their entries draw their own window.
 *
 * A sheet takes the place of the sheets below it, Back shows them again. A dialog keeps showing what is below it.
 */
class OverlaySceneStrategy : SceneStrategy<NavKey> {

    override fun SceneStrategyScope<NavKey>.calculateScene(
        entries: List<NavEntry<NavKey>>,
    ): Scene<NavKey>? {
        val top = entries.last()
        val overlay = top.overlay ?: return null
        val below = entries.dropLast(1)
        val overlaid = when (overlay) {
            Overlay.SHEET -> below.dropLastWhile { it.overlay != null }
            Overlay.DIALOG -> below
        }
        if (overlaid.isEmpty()) return null
        return OverlayEntryScene(entry = top, overlaidEntries = overlaid)
    }

    private class OverlayEntryScene(
        private val entry: NavEntry<NavKey>,
        override val overlaidEntries: List<NavEntry<NavKey>>,
    ) : OverlayScene<NavKey> {

        override val key: Any = entry.contentKey

        override val entries: List<NavEntry<NavKey>> = listOf(entry)

        override val previousEntries: List<NavEntry<NavKey>> = emptyList()

        override val content: @Composable () -> Unit = { entry.Content() }
    }

    private enum class Overlay { SHEET, DIALOG }

    companion object {
        private const val KEY = "overlay"

        private val NavEntry<*>.overlay: Overlay?
            get() = metadata[KEY] as? Overlay

        fun sheet(): Map<String, Any> = mapOf(KEY to Overlay.SHEET)

        fun dialog(): Map<String, Any> = mapOf(KEY to Overlay.DIALOG)

        /** Whether a sheet is shown over the screen at the bottom of [entries]. */
        fun isSheetShown(entries: List<NavEntry<*>>): Boolean =
            entries.takeLastWhile { it.overlay != null }.any { it.overlay == Overlay.SHEET }

        internal fun isOverlay(entry: NavEntry<*>): Boolean = entry.overlay != null
    }
}

/**
 * A screen right above a sheet or dialog goes back without the predictive back preview.
 *
 * The preview composes the scene below, and a sheet's or dialog's window then took the gesture: seen on Android 16
 * with Navigation3 1.0.0, the sheet flashed up and back stayed on the screen.
 *
 * Every scene that isn't an overlay is wrapped, also where back keeps its preview: a scene changing its class or the
 * structure of its content would be composed anew, e.g. the shared [eu.darken.apl.common.compose.BottomNavSceneStrategy]
 * scene between two tabs.
 */
internal class BackAboveOverlayStrategy(private val strategy: SceneStrategy<NavKey>) : SceneStrategy<NavKey> {

    override fun SceneStrategyScope<NavKey>.calculateScene(entries: List<NavEntry<NavKey>>): Scene<NavKey>? {
        val scene = with(strategy) { calculateScene(entries) } ?: return null
        if (scene is OverlayScene) return scene
        val aboveOverlay = scene.previousEntries.lastOrNull()?.let { OverlaySceneStrategy.isOverlay(it) } == true
        return BackAboveOverlayScene(scene, aboveOverlay, onBack)
    }

    /** Without previous entries the NavDisplay's own back handler (Navigation3 1.0.0) is off, [BackHandler] takes back. */
    private class BackAboveOverlayScene(
        private val scene: Scene<NavKey>,
        private val aboveOverlay: Boolean,
        private val onBack: () -> Unit,
    ) : Scene<NavKey> {

        override val key: Any get() = scene.key

        override val entries: List<NavEntry<NavKey>> get() = scene.entries

        override val previousEntries: List<NavEntry<NavKey>> = if (aboveOverlay) emptyList() else scene.previousEntries

        override val metadata: Map<String, Any> get() = scene.metadata

        // Before the screen's own back handlers, which then go first, see NavigationDisplayTest
        override val content: @Composable () -> Unit = {
            BackHandler(enabled = aboveOverlay, onBack = onBack)
            scene.content()
        }

        override fun equals(other: Any?): Boolean =
            other is BackAboveOverlayScene && scene == other.scene && aboveOverlay == other.aboveOverlay

        override fun hashCode(): Int = scene.hashCode() * 31 + aboveOverlay.hashCode()
    }
}

/** True while a sheet covers this tab's screen, e.g. the watch details opened from the map. */
val LocalCoveredBySheet = compositionLocalOf { false }

/** Per tab, so a tab fading out during a tab switch still sees its own stack. */
internal val LocalSheetCoveredTabs = compositionLocalOf { emptySet<NavTab>() }
