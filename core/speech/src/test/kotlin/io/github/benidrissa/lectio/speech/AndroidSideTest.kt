package io.github.benidrissa.lectio.speech

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Bundle
import android.os.Looper
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import androidx.media3.common.Player
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.benidrissa.lectio.model.AppSettings
import io.github.benidrissa.lectio.model.DictationEvent
import io.github.benidrissa.lectio.model.VoiceGender
import io.github.benidrissa.lectio.speech.audio.Wav
import io.github.benidrissa.lectio.speech.catalog.VoiceCatalogue
import io.github.benidrissa.lectio.speech.dictation.AndroidDictation
import io.github.benidrissa.lectio.speech.embedded.NetworkMonitor
import io.github.benidrissa.lectio.speech.playback.LectioPlaybackService
import io.github.benidrissa.lectio.speech.playback.Media3Port
import io.github.benidrissa.lectio.speech.playback.PlayerHost
import io.github.benidrissa.lectio.speech.playback.PlayerPort
import io.github.benidrissa.lectio.speech.playback.QueuedClip
import io.github.benidrissa.lectio.speech.playback.SpeechRuntime
import io.github.benidrissa.lectio.speech.playback.Transport
import io.github.benidrissa.lectio.speech.system.SystemVoiceCandidate
import io.github.benidrissa.lectio.speech.system.SystemVoiceNaming
import io.github.benidrissa.lectio.speech.system.SystemVoicePolicy
import io.github.benidrissa.lectio.speech.voices.SystemChangeWatcher
import io.github.benidrissa.lectio.speech.voices.VoiceListBuilder
import io.github.benidrissa.lectio.speech.voices.VoiceListInputs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSpeechRecognizer
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class FrenchTextsTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val texts = ContextTexts(context)

    @Test
    fun `the voices of the phone are named in French`() {
        val google = SystemVoicePolicy.GOOGLE_ENGINE
        val voices =
            listOf(
                SystemVoiceCandidate(google, "Google", "fr-fr-x-vlf-local", "fr-FR", 400, false, false),
                SystemVoiceCandidate(google, "Google", "fr-fr-x-frd-local", "fr-FR", 400, false, false),
                SystemVoiceCandidate(google, "Google", "fr-ca-x-caa-local", "fr-CA", 400, false, false),
                SystemVoiceCandidate(google, "Google", "en-gb-x-rjs-local", "en-GB", 400, false, false),
                SystemVoiceCandidate("com.samsung.SMT", "Samsung", "fr-FR-xyz", "fr-FR", 400, false, false),
                SystemVoiceCandidate("com.autre.tts", "Autre moteur", "fr-1", "fr-FR", 400, false, false),
            )
        val names = VoiceListBuilder.build(VoiceListInputs(system = voices), AppSettings(), texts).filter { it.id.startsWith("sys:") }.associate { it.id.substringAfter("sys:") to it.name }
        assertEquals("Voix Google — français (féminine 3)", names["com.google.android.tts:fr-fr-x-vlf-local"])
        assertEquals("Voix Google — français (masculine 1)", names["com.google.android.tts:fr-fr-x-frd-local"])
        assertEquals("Voix Google — français (Canada) (féminine 1)", names["com.google.android.tts:fr-ca-x-caa-local"])
        assertEquals("Voix Google — anglais (Royaume-Uni) (masculine 1)", names["com.google.android.tts:en-gb-x-rjs-local"])
        assertEquals("Voix Samsung — français (voix 1)", names["com.samsung.SMT:fr-FR-xyz"])
        assertEquals("Autre moteur — français (voix 1)", names["com.autre.tts:fr-1"])
    }

    @Test
    fun `the catalogue speaks French, with credits and the honest note on the two candidates`() {
        val list = VoiceListBuilder.build(VoiceListInputs(), AppSettings(), texts).associateBy { it.id }
        assertEquals("Siwis — Kokoro (français, féminine)", list.getValue("kokoro-fr-ff_siwis").name)
        assertEquals("Pierre — Piper (français, masculine)", list.getValue("piper-fr_FR-upmc-pierre").name)
        for (id in listOf("kokoro-fr-ff_siwis", "piper-fr_FR-upmc-pierre")) {
            assertTrue(id, list.getValue(id).note.orEmpty().startsWith("Voix candidate : test d'écoute à l'aveugle non encore réalisé."))
        }
        for (v in list.values.filter { it.id in VoiceCatalogue.voices.map { c -> c.id } }) {
            assertTrue(v.id, v.name.isNotBlank() && v.note.orEmpty().isNotBlank())
            assertTrue(v.id, v.credits.orEmpty().contains("sherpa-onnx") && v.credits.orEmpty().contains("IA"))
            assertTrue(v.id, v.license.orEmpty().isNotBlank())
            // The licence is shown in the credits: no English words for the public domain.
            assertFalse(v.id, v.license.orEmpty().contains("Public domain"))
        }
        assertEquals("Domaine public", list.getValue("piper-en_US-john-medium").license)
        assertTrue(list.getValue("piper-fr_FR-tom-medium").note.orEmpty().contains("AGPL"))
    }

    @Test
    fun `every string follows the typography of the app`() {
        val strings = R.string::class.java.fields.map { it.name to context.getString(it.getInt(null)) }
        assertTrue(strings.size > 40)
        for ((name, text) in strings) {
            assertFalse("$name has an exclamation mark", text.contains('!'))
            // A non-breaking space before : ; ? and inside guillemets.
            assertFalse("$name: ordinary space before a colon or semicolon", Regex("[^ ] [:;?]").containsMatchIn(text))
            assertFalse("$name: ordinary space inside guillemets", Regex("« | »").containsMatchIn(text))
            assertFalse("$name: straight apostrophe in an escape", text.contains("\\'"))
        }
    }

    @Test
    fun `sizes are shown in megabytes with a non-breaking space`() {
        assertEquals("121 Mo", texts.get(R.string.speech_size_mb, 121))
        assertTrue(texts.get(R.string.speech_failure_no_space, "121 Mo").contains("121 Mo"))
    }

    @Test
    fun `gender and language helpers work with the real strings`() {
        assertEquals("féminine 2", SystemVoiceNaming.detail(texts, VoiceGender.FEMALE, 2))
        assertEquals("masculine 1", SystemVoiceNaming.detail(texts, VoiceGender.MALE, 1))
        assertEquals("voix 4", SystemVoiceNaming.detail(texts, VoiceGender.UNKNOWN, 4))
    }
}

@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class Media3PlaybackTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()

    @get:Rule
    val temp = TemporaryFolder()

    private lateinit var host: PlayerHost

    @Before
    fun setUp() {
        host = PlayerHost(context)
        SpeechRuntime.host = host
    }

    @After
    fun tearDown() {
        host.transport = null
        host.player.release()
        SpeechRuntime.host = null
    }

    private fun clip(i: Int): QueuedClip =
        QueuedClip(i, File(temp.root, "$i.wav").also { Wav.writePcm16(it, ShortArray(22_050), 22_050) }, "Un document")

    @Test
    fun `the queue is built, followed and emptied by the index of each sentence`() {
        val port = Media3Port(host)
        port.replaceQueue(clip(5))
        port.append(clip(6))
        port.append(clip(7))
        assertEquals(3, host.player.mediaItemCount)
        assertEquals(5, port.currentIndex)
        // The notification shows the title of the document and nothing else.
        assertEquals("Un document", host.player.getMediaItemAt(0).mediaMetadata.title.toString())
        assertNull(host.player.getMediaItemAt(0).mediaMetadata.artist)
        port.seekToItem(7, 0)
        assertEquals(7, port.currentIndex)
        port.seekToItem(99, 0) // not in the queue: nothing happens
        assertEquals(7, port.currentIndex)
        port.clear()
        assertEquals(0, host.player.mediaItemCount)
        assertNull(port.currentIndex)
    }

    @Test
    fun `resetting an idle app does not create the player`() {
        val port = Media3Port(host)
        port.clear()
        port.setPauseAtEndOfItem(false)
        assertFalse(host.hasPlayer)
        port.playWhenReady = true
        assertTrue(host.hasPlayer)
    }

    @Test
    fun `speed keeps the pitch, playback can be wanted before anything is queued, and the pause at the end of a sentence is passed on`() {
        val port = Media3Port(host)
        port.playWhenReady = true
        assertTrue(host.player.playWhenReady)
        port.setSpeed(1.5f)
        assertEquals(1.5f, host.player.playbackParameters.speed)
        assertEquals(1f, host.player.playbackParameters.pitch)
        port.setPauseAtEndOfItem(true)
        assertTrue(host.player.pauseAtEndOfMediaItems)
        port.setPauseAtEndOfItem(false)
        assertFalse(host.player.pauseAtEndOfMediaItems)
    }

    @Test
    fun `the player tells which sentence began`() {
        val port = Media3Port(host)
        val started = mutableListOf<Int>()
        port.listener =
            object : PlayerPort.Listener {
                override fun onItemStarted(index: Int) {
                    started += index
                }

                override fun onPlayingChanged() = Unit

                override fun onPlayWhenReadyChanged(playWhenReady: Boolean, atEndOfItem: Boolean) = Unit

                override fun onEnded() = Unit

                override fun onItemError(index: Int?) = Unit
            }
        port.replaceQueue(clip(3))
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(started.toString(), 3 in started)
    }

    private class RecordingTransport : Transport {
        val calls = mutableListOf<String>()

        override fun play() {
            calls += "play"
        }

        override fun pause() {
            calls += "pause"
        }

        override fun stop() {
            calls += "stop"
        }

        override fun rewind(seconds: Int) {
            calls += "rewind $seconds"
        }

        override fun forward(seconds: Int) {
            calls += "forward $seconds"
        }
    }

    @Test
    fun `the buttons of the notification and the lock screen go through the engine`() {
        val transport = RecordingTransport()
        host.transport = transport
        val session = host.createSession(context)
        try {
            val player = session.player
            player.play()
            player.pause()
            player.playWhenReady = true
            player.playWhenReady = false
            player.seekBack()
            player.seekForward()
            player.stop()
            assertEquals(listOf("play", "pause", "play", "pause", "rewind 10", "forward 30", "stop"), transport.calls)
            assertEquals(10_000L, player.seekBackIncrement)
            assertEquals(30_000L, player.seekForwardIncrement)
        } finally {
            session.release()
        }
    }

    @Test
    fun `the lock screen can play, pause and go back or forward, but not scrub or skip inside a sentence`() {
        val session = host.createSession(context)
        try {
            val player = session.player
            assertTrue(player.isCommandAvailable(Player.COMMAND_PLAY_PAUSE))
            assertTrue(player.isCommandAvailable(Player.COMMAND_SEEK_BACK))
            assertTrue(player.isCommandAvailable(Player.COMMAND_SEEK_FORWARD))
            assertTrue(player.isCommandAvailable(Player.COMMAND_STOP))
            for (c in listOf(Player.COMMAND_SEEK_TO_NEXT, Player.COMMAND_SEEK_TO_PREVIOUS, Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM, Player.COMMAND_SET_MEDIA_ITEM, Player.COMMAND_CHANGE_MEDIA_ITEMS)) {
                assertFalse("command $c", player.isCommandAvailable(c))
            }
        } finally {
            session.release()
        }
    }

    @Test
    fun `the service lends its session to the system, and gives it back`() {
        val controller = Robolectric.buildService(LectioPlaybackService::class.java).create()
        val service = controller.get()
        assertEquals(1, service.sessions.size)
        assertEquals("lectio.speech", service.sessions.single().id)
        controller.destroy()
        // A new service can create its session again.
        val again = Robolectric.buildService(LectioPlaybackService::class.java).create()
        assertEquals(1, again.get().sessions.size)
        again.destroy()
    }

    @Test
    fun `the system can find the service from the manifest, as the controller of the engine does`() {
        // The same lookup as MediaControllerLink: it needs the service and its MediaSessionService intent filter in the manifest.
        val token = androidx.media3.session.SessionToken(context, ComponentName(context, LectioPlaybackService::class.java))
        assertEquals(context.packageName, token.packageName)
        assertEquals(LectioPlaybackService::class.java.name, token.serviceName)
        assertEquals(androidx.media3.session.SessionToken.TYPE_SESSION_SERVICE, token.type)
    }

    @Test
    fun `a service started before the app built its graph does nothing`() {
        SpeechRuntime.host = null
        val service = Robolectric.buildService(LectioPlaybackService::class.java).create().get()
        assertTrue(service.sessions.isEmpty())
    }
}

class ManifestTest {
    private val manifest by lazy {
        val file = File(System.getProperty("user.dir"), "src/main/AndroidManifest.xml")
        assertTrue(file.path, file.isFile)
        DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }.newDocumentBuilder().parse(file).documentElement
    }

    private val android = "http://schemas.android.com/apk/res/android"

    private fun names(tag: String): List<String> =
        (0 until manifest.getElementsByTagName(tag).length).map { (manifest.getElementsByTagName(tag).item(it) as org.w3c.dom.Element).getAttributeNS(android, "name") }

    @Test
    fun `the permissions of the brief are declared`() {
        val declared = names("uses-permission").toSet()
        for (p in listOf("INTERNET", "ACCESS_NETWORK_STATE", "FOREGROUND_SERVICE", "FOREGROUND_SERVICE_MEDIA_PLAYBACK", "WAKE_LOCK", "RECORD_AUDIO", "POST_NOTIFICATIONS")) {
            assertTrue(p, "android.permission.$p" in declared)
        }
    }

    @Test
    fun `the playback service is a foreground service of type media playback`() {
        val service = manifest.getElementsByTagName("service").item(0) as org.w3c.dom.Element
        assertEquals(".playback.LectioPlaybackService", service.getAttributeNS(android, "name"))
        assertEquals("mediaPlayback", service.getAttributeNS(android, "foregroundServiceType"))
        assertEquals("true", service.getAttributeNS(android, "exported"))
        assertTrue("androidx.media3.session.MediaSessionService" in names("action"))
        // The class that the manifest names exists.
        assertNotNull(Class.forName("io.github.benidrissa.lectio.speech.playback.LectioPlaybackService"))
    }

    @Test
    fun `the engines and recognisers of the phone can be seen`() {
        val queries = manifest.getElementsByTagName("queries").item(0) as org.w3c.dom.Element
        val actions = (0 until queries.getElementsByTagName("action").length).map { (queries.getElementsByTagName("action").item(it) as org.w3c.dom.Element).getAttributeNS(android, "name") }
        assertTrue("android.intent.action.TTS_SERVICE" in actions)
        assertTrue("android.speech.RecognitionService" in actions)
    }

    @Test
    fun `sherpa-onnx keeps its names for the native code`() {
        val rules = File(System.getProperty("user.dir"), "consumer-rules.pro").readText()
        assertTrue(rules.contains("-keep class com.k2fsa.sherpa.onnx.**"))
    }
}

@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class AndroidDictationTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()

    private object Online : NetworkMonitor {
        override fun isUnmetered() = true

        override fun isOnline() = true
    }

    private fun registerRecognitionService() {
        val pm = shadowOf(context.packageManager)
        val service = ServiceInfo().apply {
            packageName = "com.fake.recognizer"
            name = "com.fake.recognizer.Service"
            applicationInfo = context.applicationInfo
        }
        pm.addOrUpdateService(service)
        pm.addIntentFilterForService(ComponentName("com.fake.recognizer", "com.fake.recognizer.Service"), IntentFilter("android.speech.RecognitionService"))
    }

    private fun results(vararg texts: String) = Bundle().apply { putStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION, ArrayList(texts.toList())) }

    @Before
    fun setUp() {
        ShadowSpeechRecognizer.reset()
        registerRecognitionService()
    }

    @Test
    fun `the phone has a recogniser or not`() {
        assertTrue(AndroidDictation(context, Online).available)
    }

    @Test
    fun `partial results come first, then the final text, and the recogniser is destroyed`() {
        val events = mutableListOf<DictationEvent>()
        val job = CoroutineScope(Dispatchers.Main.immediate).launch { AndroidDictation(context, Online).listen("fr").collect { events += it } }
        shadowOf(Looper.getMainLooper()).idle()
        val recognizer = ShadowSpeechRecognizer.getLatestSpeechRecognizer()
        assertNotNull(recognizer)
        val shadow = shadowOf(recognizer)
        val intent = shadow.lastRecognizerIntent
        assertEquals("fr-FR", intent.getStringExtra(RecognizerIntent.EXTRA_LANGUAGE))
        assertTrue(intent.getBooleanExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, false))
        assertTrue("prefer offline", intent.getBooleanExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, false))
        shadow.triggerOnPartialResults(results("le survol"))
        shadow.triggerOnPartialResults(results("le survol aide"))
        shadow.triggerOnResults(results("le survol aide à retenir"))
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(
            listOf(DictationEvent.Partial("le survol"), DictationEvent.Partial("le survol aide"), DictationEvent.Final("le survol aide à retenir")),
            events,
        )
        assertTrue(job.isCompleted)
        assertTrue(shadow.isDestroyed)
    }

    @Test
    fun `a missing offline pack is reported`() {
        val events = mutableListOf<DictationEvent>()
        CoroutineScope(Dispatchers.Main.immediate).launch { AndroidDictation(context, Online).listen("fr").collect { events += it } }
        shadowOf(Looper.getMainLooper()).idle()
        shadowOf(ShadowSpeechRecognizer.getLatestSpeechRecognizer()).triggerOnError(13)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(listOf<DictationEvent>(DictationEvent.Failed(offlineMissing = true)), events)
    }

    @Test
    fun `cancelling the collection stops listening and destroys the recogniser`() {
        val job = CoroutineScope(Dispatchers.Main.immediate).launch { AndroidDictation(context, Online).listen("en").collect { } }
        shadowOf(Looper.getMainLooper()).idle()
        val shadow = shadowOf(ShadowSpeechRecognizer.getLatestSpeechRecognizer())
        assertFalse(shadow.isDestroyed)
        job.cancel()
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(shadow.isDestroyed)
    }
}

/** Android 12: the on-device recogniser exists, but asking whether it is available does not (Android 13): this must not crash. */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [32])
class AndroidDictationOnAndroid12Test {
    private val context = ApplicationProvider.getApplicationContext<Context>()

    private object Online : NetworkMonitor {
        override fun isUnmetered() = true

        override fun isOnline() = true
    }

    @Test
    fun `listening works on Android 12 with the default recogniser`() {
        ShadowSpeechRecognizer.reset()
        val pm = shadowOf(context.packageManager)
        val service = ServiceInfo().apply {
            packageName = "com.fake.recognizer"
            name = "com.fake.recognizer.Service"
            applicationInfo = context.applicationInfo
        }
        pm.addOrUpdateService(service)
        pm.addIntentFilterForService(ComponentName("com.fake.recognizer", "com.fake.recognizer.Service"), IntentFilter("android.speech.RecognitionService"))
        val events = mutableListOf<DictationEvent>()
        CoroutineScope(Dispatchers.Main.immediate).launch { AndroidDictation(context, Online).listen("fr").collect { events += it } }
        shadowOf(Looper.getMainLooper()).idle()
        val recognizer = ShadowSpeechRecognizer.getLatestSpeechRecognizer()
        assertNotNull(recognizer)
        shadowOf(recognizer).triggerOnResults(
            Bundle().apply { putStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION, arrayListOf("bonjour")) },
        )
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(listOf<DictationEvent>(DictationEvent.Final("bonjour")), events)
    }
}

@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class SystemChangeWatcherTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()

    @Test
    fun `an engine announcing voice data and a package that comes or goes are noticed`() {
        val seen = mutableListOf<String?>()
        SystemChangeWatcher(context).start { seen += it }
        context.sendBroadcast(Intent(TextToSpeech.Engine.ACTION_TTS_DATA_INSTALLED))
        context.sendBroadcast(Intent(Intent.ACTION_PACKAGE_ADDED, Uri.parse("package:com.google.android.tts")))
        context.sendBroadcast(Intent(Intent.ACTION_PACKAGE_REMOVED, Uri.parse("package:com.samsung.SMT")))
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(listOf<String?>(null, "com.google.android.tts", "com.samsung.SMT"), seen)
    }
}
