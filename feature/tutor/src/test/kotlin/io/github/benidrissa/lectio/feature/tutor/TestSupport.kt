package io.github.benidrissa.lectio.feature.tutor

import android.graphics.Bitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.captureToImage
import io.github.benidrissa.lectio.model.AiManager
import io.github.benidrissa.lectio.model.AiStatus
import io.github.benidrissa.lectio.model.LlmReply
import io.github.benidrissa.lectio.model.LlmRequest
import io.github.benidrissa.lectio.testing.FakeAi
import io.github.benidrissa.lectio.testing.Samples
import java.io.File

internal val ArticleId: String = Samples.ARTICLE_ID

/** The person gave a key and agreed to the cloud: the tutor can answer. */
internal val CloudReady = AiStatus(localSupported = true, cloudKeySet = true, cloudConsent = true)

/** French typography puts a no-break space before : ; ? ! — tests write plain spaces and this turns them into the real ones. */
internal fun fr(text: String): String = text.replace(" :", " :").replace(" ;", " ;").replace(" ?", " ?").replace(" !", " !")

internal fun SemanticsNodeInteraction.saveScreenshot(name: String) {
    val directory = File(System.getProperty("user.dir"), "build/screenshots").apply { mkdirs() }
    File(directory, "$name.png").outputStream().use { captureToImage().asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 100, it) }
}

/** The fake model, with what it is asked recorded and its answer decided by the test (which may wait, or fail). */
internal class ScriptedAi(val inner: FakeAi = FakeAi(), var answer: suspend (LlmRequest) -> String = { "Que dit la première phrase, avec vos mots ?" }) : AiManager by inner {
    val requests = ArrayList<LlmRequest>()

    override suspend fun complete(request: LlmRequest): LlmReply {
        requests.add(request)
        val text = answer(request)
        return inner.complete(request).copy(text = text)
    }
}
