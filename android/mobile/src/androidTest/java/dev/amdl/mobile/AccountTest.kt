package dev.amdl.mobile

import android.os.SystemClock
import android.app.Application
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.IOException
import java.net.SocketTimeoutException
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AccountTest {
    private val owner = 71L
    private val regionRequests = AtomicInteger()
    @Volatile private var timeoutRegion = false

    // Always terminate at the application interceptor, before DNS or a socket.
    private val offline = OkHttpClient.Builder().addInterceptor { chain ->
        val request = chain.request()
        if (!request.isHttps || request.url.host != "api.music.apple.com" || request.method != "GET" ||
            request.header("Authorization") != "Bearer fixture-dev" ||
            request.header("Music-User-Token") != "fixture-user") throw IOException("unexpected request")
        val body = when (request.url.encodedPath) {
            "/v1/me/storefront" -> {
                regionRequests.incrementAndGet()
                if (timeoutRegion) throw SocketTimeoutException()
                """{"data":[{"type":"storefronts","id":"cn"}]}"""
            }
            "/v1/me/library/playlists" ->
                """{"data":[{"type":"library-playlists","id":"p.F","attributes":{"name":"离线测试"}}]}"""
            "/v1/me/library/songs", "/v1/me/library/playlists/p.F/tracks" ->
                """{"data":[{"type":"library-songs","id":"i.S","attributes":{"name":"本地导入"}}]}"""
            else -> throw IOException("unexpected endpoint")
        }
        Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200)
            .message("OK").body(body.toResponseBody()).build()
    }.build()

    @Before fun checkProvider() {
        // Never submit fixture input to a regular build with a real provider.
        assertTrue(WrapperNative.ready)
        assertFalse(WrapperNative.providerBound)
        assertFalse(WrapperNative.canLogin)
        if (BuildConfig.M3_FIXTURE) assertNoSession(SIGNED_OUT, execute(LOGOUT))
    }

    private fun execute(action: Int, interact: () -> Unit = {}): SessionResult {
        val task = FutureTask {
            val dir = InstrumentationRegistry.getInstrumentation().targetContext.noBackupFilesDir
            WrapperNative.run(owner, action, dir.absolutePath) { dev, user -> CloudLibrary(dev, user, offline) }
        }
        val thread = Thread(task, "offline-account-test")
        thread.start()
        try {
            interact()
            return task.get(10, TimeUnit.SECONDS)
        } finally {
            if (!task.isDone) WrapperNative.cancel(owner)
            thread.join(2000)
        }
    }

    private fun prompt(kind: Int): Prompt {
        val deadline = SystemClock.elapsedRealtime() + 10_000
        do {
            assertNull(WrapperNative.pending(owner + 1))
            WrapperNative.pending(owner)?.let {
                assertEquals(kind, it.kind)
                assertTrue(it.deadline > SystemClock.elapsedRealtime())
                assertTrue(it.buttons.single().enabled)
                assertEquals(2, it.buttons.single().role)
                assertTrue(it.fields.all { field -> field.required })
                assertEquals(if (kind == 4) listOf(7, 2) else listOf(5), it.fields.map { field -> field.type })
                return it
            }
            SystemClock.sleep(20)
        } while (SystemClock.elapsedRealtime() < deadline)
        throw AssertionError("Missing fixture challenge: $kind")
    }

    private fun submit(q: Prompt, vararg values: String): Int =
        WrapperNative.submit(owner, q, q.buttons.single().id, q.fields.map { it.id }.zip(values.toList()).toMap())

    private fun assertNoSession(expected: Int, result: SessionResult) {
        assertEquals(expected, result.status)
        assertEquals(Membership.Unknown, result.membership)
        assertNull(result.client)
        assertNull(WrapperNative.pending(owner))
    }

    private fun <T> main(block: () -> T): T {
        val task = FutureTask<T> { block() }
        InstrumentationRegistry.getInstrumentation().runOnMainSync(task)
        return task.get(10, TimeUnit.SECONDS)
    }

    private fun until(condition: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + 15000
        while (!main(condition)) {
            if (SystemClock.elapsedRealtime() >= deadline) fail("Account state transition timed out")
            SystemClock.sleep(50)
        }
    }

    @Test fun accountPageStateTracksOnlyVerifiedSessions() {
        val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as Application
        // Neither the preview nor the fixture launcher may collect user input.
        assertFalse(main { AccountModel(app).supported })
        if (!BuildConfig.M3_FIXTURE) return
        val model = main { AccountModel(app, offline).also { it.open() } }
        fun answer(vararg values: String) = main {
            val q = requireNotNull(model.prompt)
            model.respond(q.buttons.single().id, q.fields.map { it.id }.zip(values.toList()).toMap())
        }
        try {
            until { !model.busy && !model.canClear && model.region == null }
            main { model.login() }
            until { model.prompt?.kind == 4 }
            main { model.timeout() }
            until { !model.busy && model.prompt == null && model.error?.contains("超时") == true }
            main { model.login() }
            until { model.prompt?.kind == 4 }
            answer(ACCOUNT, PASSWORD)
            until { model.prompt?.kind == 5 }
            answer("123456")
            until { !model.busy && model.signedIn && model.playlists.size == 1 }
            assertEquals(0, regionRequests.get())
            timeoutRegion = true
            main { model.showRegion() }
            until { !model.loadingRegion && model.regionFailed }
            main {
                assertTrue(model.signedIn)
                assertNull(model.error)
                assertNull(model.region)
                assertEquals(1, model.playlists.size)
            }
            timeoutRegion = false
            main { model.showRegion(); model.showRegion() }
            until { !model.loadingRegion && model.region == "cn" }
            main { model.showRegion() }
            assertEquals(2, regionRequests.get())
            main {
                assertEquals(Membership.Unknown, model.membership)
                model.browse(CloudShelf.Tracks, model.playlists.single())
            }
            until { !model.fetching && model.songs.singleOrNull()?.id == "i.S" }
            main { model.browse(CloudShelf.Songs) }
            until { !model.fetching && model.songs.singleOrNull()?.id == "i.S" }
            main { model.restore() }
            until { !model.busy && model.canClear && model.signedIn && model.playlists.size == 1 }
            assertEquals(2, regionRequests.get())
            main {
                assertNull(model.region)
                assertFalse(model.regionFailed)
                model.showRegion()
            }
            until { model.region == "cn" }
            assertEquals(3, regionRequests.get())
            main { model.logout() }
            until { !model.busy && !model.canClear && !model.signedIn && model.region == null &&
                model.songs.isEmpty() && model.playlists.isEmpty() }
        } finally {
            main { model.leave() }
        }
    }

    @Test fun restoreAndLogoutNeverCreateASession() {
        val expected = if (BuildConfig.M3_FIXTURE) SIGNED_OUT else UNAVAILABLE
        assertNoSession(expected, execute(RESTORE))
        assertNoSession(expected, execute(LOGOUT))
        assertNoSession(expected, execute(RESTORE))
    }

    @Test fun deniedAndCancelledLoginsCannotRestore() {
        if (!BuildConfig.M3_FIXTURE) {
            assertNoSession(UNAVAILABLE, execute(LOGIN))
            WrapperNative.cancel(owner)
            assertNoSession(UNAVAILABLE, execute(RESTORE))
            return
        }
        assertNoSession(DENIED, execute(LOGIN) {
            assertEquals(0, submit(prompt(4), ACCOUNT, "wrong"))
        })
        assertNoSession(DENIED, execute(LOGIN) {
            assertEquals(0, submit(prompt(4), ACCOUNT, PASSWORD))
            assertEquals(0, submit(prompt(5), "000000"))
        })
        assertNoSession(SIGNED_OUT, execute(RESTORE))
        assertNoSession(CANCELLED, execute(LOGIN) {
            assertEquals(0, submit(prompt(4), ACCOUNT, PASSWORD))
            prompt(5)
            WrapperNative.cancel(owner)
        })
        assertNoSession(SIGNED_OUT, execute(RESTORE))
    }

    @Test fun onlyCurrentValidAnswersOpenTheLibrary() {
        if (!BuildConfig.M3_FIXTURE) {
            val stale = Prompt(1L, 2L, 4, "", "", 0L, emptyList(), emptyList())
            assertEquals(1, WrapperNative.submit(owner, stale, 3L, emptyMap()))
            assertNoSession(UNAVAILABLE, execute(LOGIN))
            return
        }
        lateinit var verification: Prompt
        val session = execute(LOGIN) {
            val first = prompt(4)
            assertEquals(3, submit(first, ACCOUNT)) // Missing required password.
            WrapperNative.cancel(owner + 1)
            assertEquals(0, submit(first, ACCOUNT, PASSWORD))
            verification = prompt(5)
            assertEquals(first.attempt, verification.attempt)
            assertNotEquals(first.request, verification.request)
            assertEquals(2, submit(first, ACCOUNT, PASSWORD)) // Replay against next challenge.
            val code = verification.fields.single()
            assertTrue(code.digits && code.min == 6 && code.max == 6)
            assertEquals(3, submit(verification, "12345"))
            assertEquals(3, submit(verification, "12345x"))
            assertEquals(0, submit(verification, "123456"))
        }
        try {
            assertEquals(1, submit(verification, "123456")) // No longer pending.
            assertEquals(AUTHORIZED, session.status)
            assertEquals(Membership.Unknown, session.membership)
            val restored = execute(RESTORE)
            assertEquals(AUTHORIZED, restored.status)
            assertEquals(Membership.Unknown, restored.membership)
            runBlocking {
                assertEquals("cn", requireNotNull(session.client).storefront())
                val client = requireNotNull(restored.client)
                val playlist = client.playlists().single()
                assertEquals("离线测试", playlist.name)
                val song = client.songs().single()
                assertEquals("本地导入", song.title)
                assertNull(song.catalogId)
                assertEquals(listOf(song), client.tracks(playlist.id))
            }
        } finally {
            assertNoSession(SIGNED_OUT, execute(LOGOUT))
        }
        assertNoSession(SIGNED_OUT, execute(RESTORE))
    }

    private companion object {
        const val LOGIN = 1
        const val RESTORE = 2
        const val LOGOUT = 3
        const val UNAVAILABLE = 0
        const val AUTHORIZED = 1
        const val SIGNED_OUT = 2
        const val DENIED = 3
        const val CANCELLED = 5
        const val ACCOUNT = "fixture@example.invalid"
        const val PASSWORD = "offline-test"
    }
}
