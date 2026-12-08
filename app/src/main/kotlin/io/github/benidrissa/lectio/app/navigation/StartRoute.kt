package io.github.benidrissa.lectio.app.navigation

import io.github.benidrissa.lectio.model.EngagementPrefs

/** Decides which tab the app opens on. Nothing else does: every fallback to the library goes through here. */
internal object StartRoute {
    /** Flux when its preferences are known and say it is on; the library when they are unknown (the layer failed) or it is off. */
    fun choose(prefs: EngagementPrefs?): String = if (prefs?.enabled == true) Routes.FEED else Routes.LIBRARY
}
