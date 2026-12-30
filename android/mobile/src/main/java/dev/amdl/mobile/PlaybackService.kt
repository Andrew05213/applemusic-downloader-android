package dev.amdl.mobile

import android.app.PendingIntent
import android.content.Intent
import android.os.Binder
import android.os.IBinder
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService

/** One queue for the app, system media controls and headset transport keys. */
class PlaybackService : MediaSessionService(), ViewModelStoreOwner {
    companion object {
        internal const val LOCAL = "dev.amdl.mobile.BIND_PLAYER"
    }

    internal inner class LocalBinder : Binder() {
        val service get() = this@PlaybackService
    }

    override val viewModelStore = ViewModelStore()
    private val binder = LocalBinder()
    private lateinit var session: MediaSession
    lateinit var playback: Playback
        private set
    lateinit var library: Library
        private set

    override fun onCreate() {
        super.onCreate()
        val models = ViewModelProvider(this, ViewModelProvider.AndroidViewModelFactory.getInstance(application))
        library = models[Library::class.java]
        playback = models[Playback::class.java]
        playback.onPlayed = library::played

        val openApp = PendingIntent.getActivity(
            this, 0, Intent(this, MusicActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        session = MediaSession.Builder(this, playback.engine)
            .setSessionActivity(openApp)
            .build()
        // Our UI uses a same-process binder. Register explicitly so Media3 manages
        // the notification and foreground lifetime even without a UI controller.
        addSession(session)
    }

    override fun onBind(intent: Intent?): IBinder? =
        if (intent?.action == LOCAL) binder else super.onBind(intent)

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession = session

    override fun onDestroy() {
        removeSession(session)
        session.release()
        viewModelStore.clear()
        super.onDestroy()
    }
}
