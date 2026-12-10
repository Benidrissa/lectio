package io.github.benidrissa.lectio.speech.playback

import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.net.Uri
import android.os.Looper
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.CommandButton
import androidx.media3.session.MediaController
import androidx.media3.session.MediaSession
import androidx.media3.session.SessionToken
import com.google.common.util.concurrent.ListenableFuture
import io.github.benidrissa.lectio.speech.R

/** The process-wide holder of the player and of the media session that shows it in the notification and on the lock screen. */
internal object SpeechRuntime {
    @Volatile
    var host: PlayerHost? = null
}

/**
 * The ExoPlayer of the app, created on first use on the main thread, and the media session around it.
 *
 * The player lives here (in the app process, next to the engine) and the service only lends its session to the system. The
 * session's player is a [ForwardingPlayer] that sends play, pause, stop, "back 10 s" and "forward" to the engine, which knows
 * about sentences, instead of letting ExoPlayer seek inside one sentence's file.
 */
internal class PlayerHost(private val context: Context) {
    /** Where the notification's buttons go. Set by the engine. */
    @Volatile
    var transport: Transport? = null

    private val lazyPlayer = lazy { buildPlayer() }

    val player: ExoPlayer get() = lazyPlayer.value

    /** False until something plays: stopping or resetting an idle app does not create the player. */
    val hasPlayer: Boolean get() = lazyPlayer.isInitialized()

    private fun buildPlayer(): ExoPlayer =
        ExoPlayer.Builder(context)
            .setLooper(Looper.getMainLooper())
            // Speech, not music: other apps duck or pause, and it pauses for a call or when the headphones come out.
            .setAudioAttributes(
                AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_SPEECH).build(),
                true,
            )
            .setHandleAudioBecomingNoisy(true)
            // Keeps the CPU awake while the voice speaks with the screen off.
            .setWakeMode(C.WAKE_MODE_LOCAL)
            .build()

    private var session: MediaSession? = null

    /** The session of the service. One at a time: the previous one is released with its service. */
    fun createSession(serviceContext: Context): MediaSession {
        session?.release()
        val back =
            CommandButton.Builder(CommandButton.ICON_SKIP_BACK_10)
                .setPlayerCommand(Player.COMMAND_SEEK_BACK)
                .setDisplayName(serviceContext.getString(R.string.speech_action_back_10))
                .setSlots(CommandButton.SLOT_BACK)
                .build()
        val forward =
            CommandButton.Builder(CommandButton.ICON_SKIP_FORWARD_30)
                .setPlayerCommand(Player.COMMAND_SEEK_FORWARD)
                .setDisplayName(serviceContext.getString(R.string.speech_action_forward_30))
                .setSlots(CommandButton.SLOT_FORWARD)
                .build()
        val builder =
            MediaSession.Builder(serviceContext, TransportPlayer(player, this))
                .setId(SESSION_ID)
                .setMediaButtonPreferences(listOf(back, forward))
        serviceContext.packageManager.getLaunchIntentForPackage(serviceContext.packageName)?.let { launch ->
            builder.setSessionActivity(PendingIntent.getActivity(serviceContext, 0, launch, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
        }
        return builder.build().also { session = it }
    }

    fun sessionReleased(released: MediaSession) {
        if (session === released) session = null
    }

    private companion object {
        const val SESSION_ID = "lectio.speech"
    }
}

/** The player that the system sees: a transport made of sentences. See [PlayerHost]. */
private class TransportPlayer(player: Player, private val host: PlayerHost) : ForwardingPlayer(player) {
    override fun play() {
        val t = host.transport
        if (t != null) t.play() else super.play()
    }

    override fun pause() {
        val t = host.transport
        if (t != null) t.pause() else super.pause()
    }

    override fun setPlayWhenReady(playWhenReady: Boolean) {
        if (playWhenReady) play() else pause()
    }

    override fun stop() {
        val t = host.transport
        if (t != null) t.stop() else super.stop()
    }

    override fun seekBack() {
        val t = host.transport
        if (t != null) t.rewind(10) else super.seekBack()
    }

    override fun seekForward() {
        val t = host.transport
        if (t != null) t.forward(30) else super.seekForward()
    }

    override fun getSeekBackIncrement(): Long = 10_000L

    override fun getSeekForwardIncrement(): Long = 30_000L

    // No scrubbing, no next or previous: those would move inside one sentence's file. Only the engine decides what is played.
    override fun getAvailableCommands(): Player.Commands =
        super.getAvailableCommands().buildUpon()
            .add(Player.COMMAND_SEEK_BACK)
            .add(Player.COMMAND_SEEK_FORWARD)
            .removeAll(
                Player.COMMAND_SEEK_TO_NEXT,
                Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM,
                Player.COMMAND_SEEK_TO_PREVIOUS,
                Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM,
                Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM,
                Player.COMMAND_SEEK_TO_MEDIA_ITEM,
                Player.COMMAND_SEEK_TO_DEFAULT_POSITION,
                Player.COMMAND_SET_MEDIA_ITEM,
                Player.COMMAND_CHANGE_MEDIA_ITEMS,
            )
            .build()

    override fun isCommandAvailable(command: Int): Boolean = availableCommands.contains(command)
}

/** [PlayerPort] over the ExoPlayer of the [PlayerHost]. */
internal class Media3Port(private val host: PlayerHost) : PlayerPort {
    override var listener: PlayerPort.Listener? = null

    private var attached = false

    private val player: ExoPlayer
        get() = host.player.also { attachOnce(it) }

    private fun attachOnce(p: ExoPlayer) {
        if (attached) return
        attached = true
        p.addListener(
            object : Player.Listener {
                override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                    mediaItem?.mediaId?.toIntOrNull()?.let { listener?.onItemStarted(it) }
                }

                override fun onIsPlayingChanged(isPlaying: Boolean) {
                    listener?.onPlayingChanged()
                }

                override fun onPlaybackStateChanged(playbackState: Int) {
                    listener?.onPlayingChanged()
                    if (playbackState == Player.STATE_ENDED) listener?.onEnded()
                }

                override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                    listener?.onPlayWhenReadyChanged(playWhenReady, reason == Player.PLAY_WHEN_READY_CHANGE_REASON_END_OF_MEDIA_ITEM)
                }

                override fun onPlayerError(error: PlaybackException) {
                    listener?.onItemError(currentIndex)
                }
            },
        )
    }

    private fun itemOf(clip: QueuedClip): MediaItem =
        MediaItem.Builder()
            .setMediaId(clip.index.toString())
            .setUri(Uri.fromFile(clip.file))
            // The notification shows the title of the document and nothing else.
            .setMediaMetadata(MediaMetadata.Builder().setTitle(clip.title).build())
            .build()

    override var playWhenReady: Boolean
        get() = player.playWhenReady
        set(value) {
            player.playWhenReady = value
        }

    override val isPlaying: Boolean get() = player.isPlaying

    override val currentIndex: Int? get() = player.currentMediaItem?.mediaId?.toIntOrNull()

    override val positionMs: Long get() = player.currentPosition.coerceAtLeast(0L)

    override fun setSpeed(speed: Float) {
        // The speed only: ExoPlayer keeps the pitch at 1.
        player.setPlaybackSpeed(speed)
    }

    override fun replaceQueue(first: QueuedClip) {
        val p = player
        p.setMediaItem(itemOf(first))
        p.prepare()
    }

    override fun append(item: QueuedClip) {
        val p = player
        val wasEnded = p.playbackState == Player.STATE_ENDED
        p.addMediaItem(itemOf(item))
        // After the last item, ExoPlayer is ended: it is moved to the new one by hand rather than trusting how it reacts to the append.
        if (wasEnded) p.seekTo(p.mediaItemCount - 1, C.TIME_UNSET)
    }

    override fun seekToItem(index: Int, positionMs: Long) {
        val p = player
        val position = (0 until p.mediaItemCount).firstOrNull { p.getMediaItemAt(it).mediaId == index.toString() } ?: return
        p.seekTo(position, positionMs)
    }

    override fun truncateAfter(index: Int) {
        if (!host.hasPlayer) return
        val p = player
        val position = (0 until p.mediaItemCount).firstOrNull { p.getMediaItemAt(it).mediaId == index.toString() } ?: return
        if (position + 1 < p.mediaItemCount) p.removeMediaItems(position + 1, p.mediaItemCount)
    }

    override fun clear() {
        if (!host.hasPlayer) return
        val p = player
        p.stop()
        p.clearMediaItems()
    }

    override fun setPauseAtEndOfItem(enabled: Boolean) {
        if (!enabled && !host.hasPlayer) return
        player.pauseAtEndOfMediaItems = enabled
    }
}

/** Keeps the playback service bound while a request is active, so that the notification and the lock screen controls exist. */
internal class MediaControllerLink(private val context: Context) : ServiceLink {
    private var future: ListenableFuture<MediaController>? = null

    override fun connect() {
        if (future != null) return
        // Without the service there is no notification, but the voice still plays: so nothing here may fail the playback.
        future =
            try {
                val token = SessionToken(context, ComponentName(context, LectioPlaybackService::class.java))
                MediaController.Builder(context, token).buildAsync()
            } catch (_: RuntimeException) {
                null
            }
    }

    override fun disconnect() {
        val f = future ?: return
        future = null
        try {
            MediaController.releaseFuture(f)
        } catch (_: RuntimeException) {
            // Already released.
        }
    }
}
