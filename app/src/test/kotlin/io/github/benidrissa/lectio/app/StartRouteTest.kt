package io.github.benidrissa.lectio.app

import io.github.benidrissa.lectio.app.navigation.Routes
import io.github.benidrissa.lectio.app.navigation.StartRoute
import io.github.benidrissa.lectio.model.EngagementPrefs
import org.junit.Assert.assertEquals
import org.junit.Test

/** Where the app opens: Flux only when its preferences are known and say it is on. */
class StartRouteTest {
    @Test
    fun `unknown preferences open on the library`() {
        assertEquals(Routes.LIBRARY, StartRoute.choose(null))
    }

    @Test
    fun `a switched-off Flux opens on the library`() {
        assertEquals(Routes.LIBRARY, StartRoute.choose(EngagementPrefs(enabled = false)))
    }

    @Test
    fun `a switched-on Flux opens on Flux`() {
        assertEquals(Routes.FEED, StartRoute.choose(EngagementPrefs(enabled = true)))
        assertEquals(Routes.FEED, StartRoute.choose(EngagementPrefs()))
    }
}
