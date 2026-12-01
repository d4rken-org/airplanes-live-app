package eu.darken.apl.common.compose

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.mutableStateSetOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.navigation3.runtime.NavEntry
import androidx.navigation3.runtime.NavKey
import androidx.navigation3.scene.Scene
import androidx.navigation3.scene.SceneStrategy
import androidx.navigation3.scene.SceneStrategyScope
import eu.darken.apl.common.navigation.LocalCoveredBySheet
import eu.darken.apl.common.navigation.LocalSheetCoveredTabs
import eu.darken.apl.common.navigation.NavTab
import eu.darken.apl.common.navigation.tabRoot

/**
 * Renders the tabs' own screens above one shared [bar].
 * All tabs share one scene key, so NavDisplay never transitions between tabs; the scene fades the content itself.
 */
class BottomNavSceneStrategy(
    private val bar: @Composable (selectedTab: NavTab) -> Unit,
) : SceneStrategy<NavKey> {

    override fun SceneStrategyScope<NavKey>.calculateScene(
        entries: List<NavEntry<NavKey>>,
    ): Scene<NavKey>? {
        val entry = entries.last()
        val tab = entry.tabRoot ?: return null
        return BottomNavScene(
            entry = entry,
            tab = tab,
            bar = bar,
            previousEntries = entries.dropLast(1),
        )
    }

    private class BottomNavScene(
        private val entry: NavEntry<NavKey>,
        private val tab: NavTab,
        private val bar: @Composable (NavTab) -> Unit,
        override val previousEntries: List<NavEntry<NavKey>>,
    ) : Scene<NavKey> {

        override val key: Any = KEY

        override val entries: List<NavEntry<NavKey>> = listOf(entry)

        override val content: @Composable () -> Unit = { BottomNavSceneContent(entry, tab, bar) }

        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (other !is BottomNavScene) return false
            return entry == other.entry && tab == other.tab && previousEntries == other.previousEntries
        }

        override fun hashCode(): Int = (entry.hashCode() * 31 + tab.hashCode()) * 31 + previousEntries.hashCode()
    }

    companion object {
        private const val KEY = "bottomNavTab"
    }
}

/**
 * The entries, by content key, that hide the shared bar.
 * Lives outside the bar's scene, so the bar is already hidden in the first frame an entry comes back in.
 */
internal class BottomNavBarHiders(hidden: Collection<String> = emptyList()) {

    private val hidden = mutableStateSetOf<String>().apply { addAll(hidden) }

    fun isHidden(key: String): Boolean = key in hidden

    fun setHidden(key: String, isHidden: Boolean) {
        if (isHidden && key !in hidden) hidden.add(key)
        if (!isHidden && key in hidden) hidden.remove(key)
    }

    fun retainOnly(liveKeys: Set<String>) {
        if (hidden.any { it !in liveKeys }) hidden.retainAll(liveKeys)
    }

    companion object {
        val Saver: Saver<BottomNavBarHiders, ArrayList<String>> = Saver(
            save = { ArrayList(it.hidden) },
            restore = { BottomNavBarHiders(it) },
        )
    }
}

internal val LocalBottomNavBarHiders = staticCompositionLocalOf<BottomNavBarHiders> {
    error("BottomNavBarHiders are provided by NavigationDisplay")
}

/** Keyed per entry so an outgoing tab can't hide the bar for the incoming one. No-op outside a tab's own screen. */
private val LocalBottomNavBarHider = staticCompositionLocalOf<(Boolean) -> Unit> { {} }

/**
 * Lets a tab hide the shared bar, e.g. the map in fullscreen.
 * The flag outlives this composable until the entry leaves its stack, so pass a saved value:
 * it is applied again whenever the tab comes back.
 */
@Composable
fun HideBottomNavBar(hidden: Boolean) {
    val setHidden = LocalBottomNavBarHider.current
    DisposableEffect(hidden, setHidden) {
        setHidden(hidden)
        onDispose {}
    }
}

@Composable
private fun BottomNavSceneContent(entry: NavEntry<NavKey>, tab: NavTab, bar: @Composable (NavTab) -> Unit) {
    val hiders = LocalBottomNavBarHiders.current

    Column(modifier = Modifier.fillMaxSize()) {
        AnimatedContent(
            targetState = entry,
            contentKey = { it.contentKey },
            transitionSpec = { fadeIn(tween(TAB_FADE_MS)) togetherWith fadeOut(tween(TAB_FADE_MS)) },
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f),
            label = "BottomNavTab",
        ) { tabEntry ->
            val key = tabEntry.contentKey.toString()
            val hider: (Boolean) -> Unit = remember(hiders, key) {
                { hidden -> hiders.setHidden(key, hidden) }
            }
            Box(modifier = Modifier.fillMaxSize()) {
                CompositionLocalProvider(
                    LocalBottomNavBarHider provides hider,
                    LocalCoveredBySheet provides (tabEntry.tabRoot in LocalSheetCoveredTabs.current),
                ) {
                    tabEntry.Content()
                }
            }
        }
        if (!hiders.isHidden(entry.contentKey.toString())) {
            bar(tab)
        }
    }
}

private const val TAB_FADE_MS = 200
