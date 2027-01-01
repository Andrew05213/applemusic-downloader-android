package dev.amdl.mobile

import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SearchIntegrationTest {
    @Test fun localHistoryAndDraftsAreIsolated() {
        assumeTrue(BuildConfig.M3_FIXTURE &&
            InstrumentationRegistry.getArguments().getString("seedSearch") == "true")
        ActivityScenario.launch(MusicActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                val dir = activity.directory
                val region = dir.country
                dir.choose(SearchKind.LOCAL)
                dir.editQuery("Moonlight")
                dir.search()
                dir.editQuery("下载的")
                dir.search()
                assertEquals(listOf("下载的", "Moonlight"), dir.recent.take(2).map { it.term })
                dir.choose(SearchKind.ALL)
                assertEquals("下载的", dir.query)
                assertEquals(Results(), dir.matches)
                dir.editQuery("draft")
                dir.choose(SearchKind.ARTIST)
                assertEquals(Results(), dir.matches)
                dir.region(if (region == "us") "cn" else "us")
                assertTrue(dir.recent.none { it.term == "Moonlight" })
                dir.region(region)
                assertEquals(SearchKind.LOCAL, dir.recent.first().kind)
                assertEquals("下载的", dir.recent.first().term)
                assertEquals(Results(), dir.matches)
            }
        }
    }
}
