package io.github.benidrissa.lectio.speech.voices

import android.content.ActivityNotFoundException
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.provider.Settings
import android.speech.tts.TextToSpeech
import androidx.core.content.ContextCompat
import io.github.benidrissa.lectio.speech.embedded.NetworkMonitor
import kotlinx.coroutines.suspendCancellableCoroutine
import java.io.File
import kotlin.coroutines.resume

internal class AndroidNetworkMonitor(context: Context) : NetworkMonitor {
    private val manager = context.applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager

    private fun capabilities(): NetworkCapabilities? =
        try {
            manager?.activeNetwork?.let { manager.getNetworkCapabilities(it) }
        } catch (_: SecurityException) {
            null
        }

    override fun isOnline(): Boolean = capabilities()?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true

    override fun isUnmetered(): Boolean {
        val c = capabilities() ?: return false
        return c.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) && c.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
    }
}

/** Plays a short sample file so that the person can judge a voice by ear. */
internal interface SamplePlayer {
    /** Plays [file] and returns when it has finished, was stopped, or failed. Cancelling stops the sound. */
    suspend fun play(file: File)

    fun stop()
}

internal class MediaPlayerSamplePlayer : SamplePlayer {
    @Volatile private var current: MediaPlayer? = null

    override suspend fun play(file: File) {
        suspendCancellableCoroutine { cont ->
            val player = MediaPlayer()
            current = player
            fun finish() {
                if (current === player) current = null
                runCatching { player.release() }
                if (cont.isActive) cont.resume(Unit)
            }
            try {
                player.setAudioAttributes(
                    AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build(),
                )
                player.setDataSource(file.path)
                player.setOnCompletionListener { finish() }
                player.setOnErrorListener { _, _, _ ->
                    finish()
                    true
                }
                player.setOnPreparedListener { it.start() }
                player.prepareAsync()
            } catch (_: Exception) {
                finish()
            }
            cont.invokeOnCancellation {
                if (current === player) current = null
                runCatching { player.release() }
            }
        }
    }

    override fun stop() {
        val player = current ?: return
        current = null
        runCatching { player.stop() }
        runCatching { player.release() }
        // Releasing a player does not call its listeners: the suspended play() is ended by the cancellation of the preview job.
    }
}

/** Opens the screen where the voices of the phone are installed. */
internal interface SystemSettingsOpener {
    fun openVoiceSettings(enginePackage: String?)
}

internal class AndroidSystemSettingsOpener(private val context: Context) : SystemSettingsOpener {
    override fun openVoiceSettings(enginePackage: String?) {
        val attempts = ArrayList<Intent>()
        // The engine's own installer of voice data, then the system's, then the speech settings, then the general settings.
        if (enginePackage != null) {
            attempts.add(Intent(TextToSpeech.Engine.ACTION_INSTALL_TTS_DATA).setPackage(enginePackage))
        }
        attempts.add(Intent(TextToSpeech.Engine.ACTION_INSTALL_TTS_DATA))
        attempts.add(Intent("com.android.settings.TTS_SETTINGS"))
        attempts.add(Intent(Settings.ACTION_SETTINGS))
        for (intent in attempts) {
            try {
                context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                return
            } catch (_: ActivityNotFoundException) {
                // Try the next one.
            } catch (_: SecurityException) {
                // Idem.
            }
        }
    }
}

/**
 * Tells when the voices of the phone may have changed: an engine says it installed voice data, or a package is added, replaced or
 * removed. The list of voices is then read again (see `VoiceRepositoryImpl.onSystemVoicesMayHaveChanged`).
 */
internal class SystemChangeWatcher(private val context: Context) {
    /** [onChange] gets the package concerned, or null for an engine's own announcement. */
    fun start(onChange: (String?) -> Unit) {
        val receiver =
            object : BroadcastReceiver() {
                override fun onReceive(context: Context?, intent: Intent?) {
                    onChange(intent?.data?.schemeSpecificPart)
                }
            }
        val data = IntentFilter(TextToSpeech.Engine.ACTION_TTS_DATA_INSTALLED)
        val packages =
            IntentFilter().apply {
                addAction(Intent.ACTION_PACKAGE_ADDED)
                addAction(Intent.ACTION_PACKAGE_REMOVED)
                addAction(Intent.ACTION_PACKAGE_REPLACED)
                addDataScheme("package")
            }
        try {
            ContextCompat.registerReceiver(context, receiver, data, ContextCompat.RECEIVER_EXPORTED)
            ContextCompat.registerReceiver(context, receiver, packages, ContextCompat.RECEIVER_EXPORTED)
        } catch (_: RuntimeException) {
            // Without the watcher the list is still read again by refresh(): nothing else depends on it.
        }
    }
}
