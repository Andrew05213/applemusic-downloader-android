package dev.amdl.wrapper.lite

import android.app.Application
import androidx.lifecycle.ViewModelStore
import dev.amdl.mobile.AccountPhase
import dev.amdl.mobile.status
import dev.amdl.mobile.CloudLibrary
import dev.amdl.mobile.CloudPlaylist
import dev.amdl.mobile.CloudShelf
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.mockito.Mockito.*

@OptIn(ExperimentalCoroutinesApi::class)
class LiteAccountModelTest {
    @get:Rule val temporary = TemporaryFolder()
    private val store = ViewModelStore()
    private val runtime = WrapperLiteRuntime
    private lateinit var model: LiteAccountModel
    private lateinit var cloud: CloudLibrary

    @Before fun setUp() {
        Dispatchers.setMain(StandardTestDispatcher())
        val app = mock(Application::class.java)
        doReturn(temporary.root).`when`(app).noBackupFilesDir
        model = LiteAccountModel(app)
        store.put("account", model)
        cloud = mock(CloudLibrary::class.java)
    }

    @After fun tearDown() {
        store.clear()
        runtime.disconnect()
        runtime.app = null
        Dispatchers.resetMain()
    }

    private fun cache() = temporary.newFolder("wrapper-lite").resolve("token_cache.json").apply {
        writeText("invalid cache")
    }

    private suspend fun attach(region: String? = "jp") {
        doReturn(listOf(CloudPlaylist("p1", "One"))).`when`(cloud).playlists()
        runtime.markAuthenticated(true)
        model.attachLibrary(cloud, region)
    }

    private fun assertSignedOut() {
        assertFalse(runtime.ready)
        assertFalse(model.signedIn)
        assertNull(model.region)
        assertNull(model.playlist)
        assertTrue(model.playlists.isEmpty())
        assertTrue(model.songs.isEmpty())
        assertEquals(CloudShelf.Playlists, model.shelf)
        assertFalse(model.fetching)
        assertFalse(model.loadingRegion)
        assertNull(model.prompt)
    }

    @Test fun missingServiceOffersOnlyExistingCacheForRemoval() = runTest {
        assertEquals(AccountPhase.UNCHECKED, model.status().phase)
        model.open()
        assertEquals(AccountPhase.CHECKING, model.status().phase)
        advanceUntilIdle()
        assertEquals(AccountPhase.UNAVAILABLE, model.status().phase)
        assertSignedOut()
        assertFalse(model.canClear)
        cache()
        model.restore()
        advanceUntilIdle()
        assertTrue(model.canClear)
        assertFalse(model.canRestore)
        assertFalse(model.canLogin)
        assertFalse(model.busy)
    }

    @Test fun deniedLibraryAccessRevokesBothStatesAndPreservesClearAction() = runTest {
        cache()
        for (status in listOf(401, 403)) {
            attach()
            advanceUntilIdle()
            assertTrue(model.signedIn)
            assertEquals(1, model.playlists.size)
            doAnswer { throw CloudLibrary.Failure(status, "denied") }.`when`(cloud).songs()
            model.browse(CloudShelf.Songs)
            advanceUntilIdle()
            assertSignedOut()
            assertTrue(model.canClear)
            assertEquals("denied", model.error)
            assertEquals(AccountPhase.DENIED, model.status().phase)
        }
    }

    @Test fun deniedRegionRequestAlsoInvalidatesSession() = runTest {
        attach(null)
        advanceUntilIdle()
        doAnswer { throw CloudLibrary.Failure(403, "denied") }.`when`(cloud).storefront()
        model.showRegion()
        advanceUntilIdle()
        assertSignedOut()
        assertEquals("denied", model.error)
        assertFalse(model.regionFailed)
    }

    @Test fun transientFailureKeepsSession() = runTest {
        attach()
        advanceUntilIdle()
        doAnswer { throw CloudLibrary.Failure(503, "retry") }.`when`(cloud).songs()
        model.browse(CloudShelf.Songs)
        advanceUntilIdle()
        assertTrue(model.signedIn)
        assertTrue(runtime.ready)
        assertEquals("jp", model.region)
        assertEquals("retry", model.error)
        assertEquals(AccountPhase.SIGNED_IN, model.status().phase)
        assertTrue(model.status().libraryError)
        assertFalse(model.fetching)
    }

    @Test fun onlyCurrentServiceLossClearsAccountAndCancelsPendingRefresh() = runTest {
        cache()
        attach()
        advanceUntilIdle()
        val current = WrapperLiteRuntime.Binding(CompletableDeferred())
        runtime.binding = current
        runtime.lost(WrapperLiteRuntime.Binding(CompletableDeferred()))
        assertTrue(model.signedIn)
        model.browse(CloudShelf.Playlists)
        assertTrue(model.fetching)
        current.onServiceDisconnected(null)
        advanceUntilIdle()
        assertSignedOut()
        assertTrue(model.canClear)
        assertNotNull(model.error)
        assertEquals(AccountPhase.DISCONNECTED, model.status().phase)
        verify(cloud, times(1)).playlists()
    }

    @Test fun logoutRevokesImmediatelyAndRemovesCacheEvenWithoutService() = runTest {
        val file = cache()
        attach()
        advanceUntilIdle()
        model.logout()
        assertEquals(AccountPhase.CLEARING, model.status().phase)
        assertSignedOut()
        advanceUntilIdle()
        assertFalse(file.exists())
        assertFalse(model.busy)
        assertFalse(model.canClear)
    }

    @Test fun clearingAccountOwnerRevokesReadinessAndUnregistersLossObserver() = runTest {
        attach()
        advanceUntilIdle()
        assertTrue(runtime.ready)
        store.clear()
        assertSignedOut()
        val connection = WrapperLiteRuntime.Binding(CompletableDeferred())
        runtime.binding = connection
        connection.onBindingDied(null)
        assertNull(model.error)
    }

    @Test fun revalidationWithoutServiceCannotKeepOldSession() = runTest {
        cache()
        attach()
        advanceUntilIdle()
        model.restore()
        assertSignedOut()
        advanceUntilIdle()
        assertSignedOut()
        assertTrue(model.canClear)
        assertFalse(model.busy)
    }

    @Test fun unavailableServiceCannotReportSuccessfulStart() = runTest {
        assertNotEquals(0, runtime.startEngine(0, "", "", "", ""))
        assertFalse(runtime.ready)
        assertNull(runtime.baseUrl)
    }
}
