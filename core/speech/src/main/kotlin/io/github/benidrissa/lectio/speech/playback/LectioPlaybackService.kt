package io.github.benidrissa.lectio.speech.playback

import androidx.media3.session.DefaultMediaNotificationProvider
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import io.github.benidrissa.lectio.speech.R

/**
 * The foreground service of the voice (type `mediaPlayback`): it gives the system the media session, so that the voice keeps going
 * with the screen off, with a notification (the title of the document, play and pause, back 10 s, forward) and lock screen controls.
 * The player itself and the sentences are handled in the app process by [PlaybackEngine].
 *
 * The service is started by Media3 when playback begins (the engine keeps a controller bound to it while a request is active).
 */
class LectioPlaybackService : MediaSessionService() {
    private var session: MediaSession? = null

    override fun onCreate() {
        super.onCreate()
        val host = SpeechRuntime.host
        if (host == null) {
            // The app was started by the system only for this service, before it built its graph: nothing to show.
            stopSelf()
            return
        }
        setMediaNotificationProvider(
            DefaultMediaNotificationProvider.Builder(this)
                .setChannelId(CHANNEL_ID)
                .setChannelName(R.string.speech_notification_channel)
                .build()
                .also { it.setSmallIcon(R.drawable.speech_ic_notification) },
        )
        val created = host.createSession(this)
        session = created
        addSession(created)
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = session

    override fun onDestroy() {
        session?.let {
            SpeechRuntime.host?.sessionReleased(it)
            it.release()
        }
        session = null
        super.onDestroy()
    }

    private companion object {
        const val CHANNEL_ID = "lectio_audio"
    }
}
