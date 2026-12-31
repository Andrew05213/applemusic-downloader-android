package dev.amdl.mobile

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class MotionArtworkTest {
    @Test fun importAndPreserveClipOnFailure() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val app = instrumentation.targetContext
        check(BuildConfig.M3_FIXTURE && app.packageName == "dev.amdl.mobile.fixture")
        val target = MotionArtwork.file(app, "download:48c655e1-7e7e-49e9-8b29-19fb4b38dc3f")
        val clip = instrumentation.context.assets.open("motion.mp4").use { it.readBytes() }
        runBlocking {
            clip.inputStream().use { MotionArtwork.install(target, it) }
            assertArrayEquals(clip, target.readBytes())
            assertTrue(runCatching { MotionArtwork.install(target, "invalid".byteInputStream()) }.isFailure)
            assertArrayEquals(clip, target.readBytes())
        }
    }
}
