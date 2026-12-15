package io.github.benidrissa.lectio.feature.settings

import android.app.Application
import android.content.Context
import android.content.Intent
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.benidrissa.lectio.model.SyncAccount
import io.github.benidrissa.lectio.model.SyncFailure
import io.github.benidrissa.lectio.model.SyncLinking
import io.github.benidrissa.lectio.model.SyncProblem
import io.github.benidrissa.lectio.model.SyncProgress
import io.github.benidrissa.lectio.model.SyncReport
import io.github.benidrissa.lectio.model.SyncState
import io.github.benidrissa.lectio.model.SyncStep
import io.github.benidrissa.lectio.testing.FakeGraph
import io.github.benidrissa.lectio.testing.FakeSync
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.ZoneId
import java.time.ZonedDateTime

@RunWith(AndroidJUnit4::class)
@Config(sdk = [34], qualifiers = "w360dp-h740dp-xhdpi")
class SyncPageTest {
    @get:Rule val compose = createComposeRule()

    private val graph = FakeGraph()
    private val sync get() = graph.sync
    private val account = SyncAccount("lectrice@example.org", "Une lectrice")
    private val context: Context = ApplicationProvider.getApplicationContext()

    private fun open() {
        compose.show(graph) { SettingsHost(start = SettingsPage.SYNC) }
    }

    private fun set(transform: (SyncState) -> SyncState) {
        sync.current.value = transform(sync.current.value)
        compose.settle()
    }

    private fun type(tag: String, text: String) {
        compose.onNodeWithTag(tag).performTextInput(text)
        compose.settle()
    }

    private fun at(hour: Int, minute: Int): Long = ZonedDateTime.of(2026, 12, 11, hour, minute, 0, 0, ZoneId.systemDefault()).toInstant().toEpochMilli()

    // ---- What the page says -------------------------------------------------------------------------------------------------

    @Test
    fun `the page says what is synchronised, where, and what is not`() {
        open()
        compose.onNodeWithText("Vos livres sur tous vos appareils").assertExists()
        compose.onNodeWithText("sans rien réimporter", substring = true).assertExists()
        compose.onNodeWithText("dans un dossier «${NB}Lectio${NB}» qu'il crée dans votre Google Drive", substring = true).assertExists()
        compose.onNodeWithText("Lectio ne voit que ce dossier$NB: il n'a aucun accès au reste de votre Drive", substring = true).assertExists()
        compose.onNodeWithText("La position de lecture, les passages déjà vus", substring = true).assertExists()
        compose.onNodeWithText("Les réglages (affichage, lecture, rappels, traduction) et le dictionnaire de prononciation.").assertExists()
        compose.onNodeWithText("Ne sont pas synchronisés pour l'instant$NB: une séance en cours$NB; ce qui, dans Flux, tient à l'appareil (ses notifications, ses sons, l'écran d'ouverture)", substring = true).assertExists()
    }

    @Test
    fun `the page says that what the person did follows them, and what it is made of`() {
        open()
        compose.onNodeWithText(
            "Votre historique d'apprentissage$NB: vos réponses aux questions, vos fiches de révision et leur calendrier, vos révisions, vos séances terminées et vos rappels libres$NB; et, dans Flux, vos points, votre série et le niveau de chaque idée.",
            substring = true,
        ).assertExists()
        compose.onNodeWithText("Une fois vos appareils synchronisés, une fiche révisée sur l'un n'est plus redemandée sur l'autre.", substring = true).assertExists()
    }

    @Test
    fun `a deletion is said to reach the other devices, and the books to be kept by the account alone`() {
        open()
        compose.onNodeWithText("Un livre supprimé sur un appareil est supprimé sur les autres", substring = true).assertExists()
        compose.onNodeWithText("reste 30 jours dans la corbeille de Google Drive", substring = true).assertExists()
        compose.onNodeWithText("les livres et votre historique d'apprentissage ne sont pas chiffrés par un mot de passe", substring = true).assertExists()
    }

    @Test
    fun `nothing about the account is drawn before what the device saved has been read`() {
        sync.current.value = SyncState(loaded = false)
        open()
        compose.onNodeWithTag(SyncConnectTag).assertDoesNotExist()
        compose.onNodeWithTag(SyncAccountTag).assertDoesNotExist()
        set { it.copy(loaded = true, account = account) }
        compose.onNodeWithTag(SyncAccountTag).assertExists()
        compose.onNodeWithTag(SyncConnectTag).assertDoesNotExist()
    }

    // ---- Linking ------------------------------------------------------------------------------------------------------------

    @Test
    fun `without identifiers of its own the app asks for both before it connects`() {
        open()
        compose.onNodeWithTag(SyncConnectTag).assertIsNotEnabled()
        type(SyncClientIdTag, " 123-abc.apps.googleusercontent.com ")
        compose.onNodeWithTag(SyncConnectTag).assertIsNotEnabled()
        type(SyncClientSecretTag, "le-code-secret")
        compose.onNodeWithTag(SyncConnectTag).assertIsEnabled()

        compose.tap(SyncConnectTag)
        assertEquals(listOf("connect 123-abc.apps.googleusercontent.com le-code-secret"), sync.calls)
    }

    @Test
    fun `the steps to get the identifiers are one touch away`() {
        open()
        compose.onNodeWithTag(SyncStepsTag).assertDoesNotExist()
        compose.tap(SyncHowTag)
        compose.onNodeWithTag(SyncStepsTag).assertExists()
        compose.onNodeWithText("activez «${NB}Google Drive API${NB}»", substring = true).assertExists()
        compose.onNodeWithText("de type «${NB}Application de bureau${NB}»", substring = true).assertExists()
        compose.onNodeWithText("en mode «${NB}Test${NB}», Google redemande la connexion tous les 7 jours", substring = true).assertExists()
        compose.onNodeWithText("ils ne donnent accès à rien sans votre accord sur la page de Google", substring = true).assertExists()
        compose.tap(SyncHowTag)
        compose.onNodeWithTag(SyncStepsTag).assertDoesNotExist()
    }

    @Test
    fun `a build that carries its own identifiers asks for none`() {
        sync.current.value = SyncState(loaded = true, builtInClient = true, hasClient = true)
        open()
        compose.onNodeWithTag(SyncClientIdTag).assertDoesNotExist()
        compose.onNodeWithTag(SyncClientSecretTag).assertDoesNotExist()
        compose.onNodeWithTag(SyncHowTag).assertDoesNotExist()
        // The address is a help, not a condition: without it Google asks which account.
        compose.onNodeWithTag(SyncEmailTag).assertExists()
        compose.onNodeWithText("Facultatif$NB: sans adresse, Google vous demande de choisir un compte.").assertExists()
        compose.onNodeWithTag(SyncConnectTag).assertIsEnabled()
        compose.tap(SyncConnectTag)
        assertEquals(listOf("connect"), sync.calls)
    }

    @Test
    fun `the person gives their Google address and Google's page opens in the phone's browser`() {
        sync.current.value = SyncState(loaded = true, builtInClient = true, hasClient = true)
        open()
        compose.onNodeWithText("Lectio ne voit jamais votre mot de passe", substring = true).assertExists()
        type(SyncEmailTag, " lectrice@example.org ")
        compose.tap(SyncConnectTag)
        assertEquals(listOf("connect lectrice@example.org"), sync.calls)

        // The page opened by itself, as a tab of the browser laid over the app.
        val started = shadowOf(context as Application).nextStartedActivity
        assertEquals(Intent.ACTION_VIEW, started.action)
        assertEquals(FakeSync.SIGN_IN_PAGE, started.dataString)
        assertTrue(started.hasExtra("android.support.customtabs.extra.SESSION"))

        compose.onNodeWithText("Autorisez Lectio sur la page de Google").assertExists()
        compose.onNodeWithText("choisissez votre compte et acceptez que Lectio accède aux fichiers qu'il crée dans votre Drive", substring = true).assertExists()
        compose.onNodeWithText("En attente de votre accord…").assertExists()
        compose.onNodeWithTag(SyncConnectTag).assertDoesNotExist()
        // A build with its own identifiers has no reason to speak of them.
        compose.onNodeWithText("Application de bureau", substring = true).assertDoesNotExist()

        // It opened once. The person closed it without answering: the button opens it again.
        assertNull(shadowOf(context).nextStartedActivity)
        compose.tap(SyncOpenGoogleTag)
        assertEquals(FakeSync.SIGN_IN_PAGE, shadowOf(context).nextStartedActivity.dataString)
    }

    @Test
    fun `a linking that already waits does not open Google's page again by itself`() {
        sync.current.value = SyncState(loaded = true, builtInClient = true, hasClient = true, linking = SyncLinking(FakeSync.SIGN_IN_PAGE))
        open()
        compose.onNodeWithTag(SyncWaitingTag).assertExists()
        assertNull(shadowOf(context as Application).nextStartedActivity)
    }

    @Test
    fun `identifiers already given are used again when the fields are left empty`() {
        sync.current.value = SyncState(loaded = true, hasClient = true)
        open()
        compose.onNodeWithText("Les identifiants Google sont déjà enregistrés sur cet appareil.", substring = true).assertExists()
        compose.onNodeWithTag(SyncConnectTag).assertIsEnabled()
        // Half a pair is neither the saved one nor a new one.
        type(SyncClientIdTag, "autre.apps.googleusercontent.com")
        compose.onNodeWithTag(SyncConnectTag).assertIsNotEnabled()
    }

    @Test
    fun `with identifiers typed by hand the wait says what an error on Google's page means`() {
        sync.current.value = SyncState(loaded = true, hasClient = true, linking = SyncLinking(FakeSync.SIGN_IN_PAGE))
        open()
        compose.onNodeWithText("Si Google affiche une erreur au lieu de vous demander votre accord", substring = true).assertExists()
        compose.onNodeWithText("le client doit être du type «${NB}Application de bureau${NB}»", substring = true).assertExists()
    }

    @Test
    fun `once the browser is back the page says that the rest needs nothing from the person`() {
        sync.current.value = SyncState(loaded = true, builtInClient = true, hasClient = true, linking = SyncLinking(FakeSync.SIGN_IN_PAGE, answered = true))
        open()
        compose.onNodeWithText("Google a répondu. Connexion en cours…").assertExists()
        compose.onNodeWithTag(SyncOpenGoogleTag).assertDoesNotExist()
        compose.onNodeWithText("En attente de votre accord…").assertDoesNotExist()
    }

    @Test
    fun `a phone without a browser is told so`() {
        sync.current.value = SyncState(loaded = true, builtInClient = true, hasClient = true)
        // Nothing on this phone opens a web page.
        shadowOf(context as Application).checkActivities(true)
        open()
        compose.tap(SyncConnectTag)
        compose.onNodeWithText("Aucun navigateur n'est disponible sur cet appareil$NB: la page de Google ne peut pas s'ouvrir.").assertExists()
        // Waiting for an answer would be waiting for nothing: the linking is given up, and the page is back on the connection.
        assertEquals(listOf("connect", "cancel"), sync.calls)
        compose.onNodeWithTag(SyncWaitingTag).assertDoesNotExist()
        compose.onNodeWithTag(SyncConnectTag).assertIsEnabled()
    }

    @Test
    fun `giving up while Google's page waits goes back to the connection`() {
        sync.current.value = SyncState(loaded = true, builtInClient = true, hasClient = true, linking = SyncLinking(FakeSync.SIGN_IN_PAGE))
        open()
        compose.tap(SyncCancelTag)
        assertEquals(listOf("cancel"), sync.calls)
        compose.onNodeWithTag(SyncWaitingTag).assertDoesNotExist()
        compose.onNodeWithTag(SyncConnectTag).assertIsEnabled()
    }

    @Test
    fun `while Google's page is being prepared the button waits`() {
        sync.current.value = SyncState(loaded = true, builtInClient = true, hasClient = true, starting = true)
        open()
        compose.onNodeWithTag(SyncConnectTag).assertIsNotEnabled()
        compose.onNodeWithText("Ouverture de la page de Google…").assertExists()
    }

    @Test
    fun `what went wrong is told in the words of the service`() {
        open()
        set { it.copy(failure = SyncFailure(SyncProblem.DENIED, "Vous avez refusé l'accès sur la page de Google. Rien n'a été synchronisé.")) }
        compose.onNodeWithTag(SyncProblemTag).assertExists()
        compose.onNodeWithText("Vous avez refusé l'accès sur la page de Google. Rien n'a été synchronisé.").assertExists()
        // The person can try again.
        compose.onNodeWithTag(SyncConnectTag).assertExists()
    }

    // ---- Linked -------------------------------------------------------------------------------------------------------------

    @Test
    fun `a linked account shows whose Drive it is and what the last synchronisation did`() {
        sync.current.value =
            SyncState(loaded = true, hasClient = true, account = account, lastReport = SyncReport(at = at(14, 32), documents = 12, sent = 2, received = 1, removed = 1))
        open()
        compose.onNodeWithTag(SyncAccountTag).assertTextContains("Connecté à lectrice@example.org")
        compose.onNodeWithTag(SyncStatusTag).assertTextContains(
            "Dernière synchronisation$NB: 11 décembre à 14:32. 12 livres dans la bibliothèque · 2 envoyés · 1 reçu · 1 supprimé.",
        )
    }

    @Test
    fun `a synchronisation that moved nothing says that all is up to date`() {
        sync.current.value = SyncState(loaded = true, account = account, lastReport = SyncReport(at = at(9, 5), documents = 1))
        open()
        compose.onNodeWithTag(SyncStatusTag).assertTextContains("Dernière synchronisation$NB: 11 décembre à 09:05. 1 livre dans la bibliothèque. Tout est à jour.")
    }

    @Test
    fun `what the AI wrote and was sent or received is said, and is not nothing`() {
        sync.current.value =
            SyncState(loaded = true, account = account, lastReport = SyncReport(at = at(9, 5), documents = 7, aiSent = 1, aiReceived = 3))
        open()
        compose.onNodeWithTag(SyncStatusTag).assertTextContains(
            "7 livres dans la bibliothèque · travail de l'IA envoyé pour 1 document · travail de l'IA reçu pour 3 documents.",
            substring = true,
        )
        // Something moved: "all is up to date" would hide it.
        compose.onNodeWithText("Tout est à jour.", substring = true).assertDoesNotExist()
    }

    @Test
    fun `the history that was sent or received is said, and is not nothing`() {
        sync.current.value =
            SyncState(loaded = true, account = account, lastReport = SyncReport(at = at(9, 5), documents = 7, historySent = 2, historyReceived = 1))
        open()
        compose.onNodeWithTag(SyncStatusTag).assertTextContains(
            "7 livres dans la bibliothèque · historique d'apprentissage envoyé pour 2 documents · historique d'apprentissage reçu pour 1 document.",
            substring = true,
        )
        compose.onNodeWithText("Tout est à jour.", substring = true).assertDoesNotExist()
    }

    @Test
    fun `Flux brought up to date is said in two words, and is not nothing`() {
        sync.current.value = SyncState(loaded = true, account = account, lastReport = SyncReport(at = at(9, 5), documents = 7, gameReceived = 2))
        open()
        compose.onNodeWithTag(SyncStatusTag).assertTextContains("7 livres dans la bibliothèque · Flux mis à jour.", substring = true)
        compose.onNodeWithText("Tout est à jour.", substring = true).assertDoesNotExist()
    }

    @Test
    fun `the page says that the AI's work and its key follow, and that the agreement does not`() {
        sync.current.value = SyncState(loaded = true, builtInClient = true, hasClient = true)
        open()
        compose.onNodeWithText("Un passage déjà traduit sur un appareil n'est pas payé une seconde fois sur un autre, ni les questions d'une section déjà écrites.", substring = true).assertExists()
        // What the person answered is their history: it travels too, and is said apart from what was paid for.
        compose.onNodeWithText("vos réponses aux questions", substring = true).assertExists()
        compose.onNodeWithText("Votre clé d'API, chiffrée", substring = true).assertExists()
        compose.onNodeWithText("L'accord pour envoyer du texte à l'IA, lui, se donne sur chaque appareil.", substring = true).assertExists()
    }

    @Test
    fun `books that wait for Wi-Fi, books that failed and a newer version elsewhere are each said`() {
        sync.current.value =
            SyncState(
                loaded = true,
                account = account,
                lastReport = SyncReport(at = at(9, 5), documents = 7, waitingForWifi = 3, failed = 1, newerVersionSeen = true),
            )
        open()
        compose.onNodeWithTag(SyncStatusTag).assertTextContains("3 envois attendent le Wi-Fi.", substring = true)
        compose.onNodeWithTag(SyncStatusTag).assertTextContains("1 livre n'a pas pu être synchronisé$NB; il sera retenté la prochaine fois.", substring = true)
        compose.onNodeWithTag(SyncStatusTag).assertTextContains("Un autre de vos appareils utilise une version plus récente de Lectio.", substring = true)
        // Something is waiting: "all is up to date" would be untrue.
        compose.onNodeWithText("Tout est à jour.", substring = true).assertDoesNotExist()
    }

    @Test
    fun `all is not said to be up to date when something of a newer version was left alone`() {
        sync.current.value = SyncState(loaded = true, account = account, lastReport = SyncReport(at = at(9, 5), documents = 7, newerVersionSeen = true))
        open()
        compose.onNodeWithTag(SyncStatusTag).assertTextContains("Un autre de vos appareils utilise une version plus récente de Lectio.", substring = true)
        compose.onNodeWithText("Tout est à jour.", substring = true).assertDoesNotExist()
    }

    @Test
    fun `identifiers that Google refused stay in the fields to be corrected`() {
        open()
        type(SyncEmailTag, "lectrice@example.org")
        type(SyncClientIdTag, "123-abc.apps.googleusercontent.com")
        type(SyncClientSecretTag, "mauvais-code")
        compose.tap(SyncConnectTag)
        // Google refuses them: the page is back on the connection, with what was typed, the address too.
        set { it.copy(linking = null, hasClient = false, failure = SyncFailure(SyncProblem.BAD_CLIENT, "Google ne reconnaît pas ces identifiants.")) }
        compose.onNodeWithTag(SyncClientIdTag).assertTextContains("123-abc.apps.googleusercontent.com")
        compose.onNodeWithTag(SyncEmailTag).assertTextContains("lectrice@example.org")
        compose.onNodeWithTag(SyncConnectTag).assertIsEnabled()
        compose.tap(SyncConnectTag)
        assertEquals(List(2) { "connect lectrice@example.org 123-abc.apps.googleusercontent.com mauvais-code" }, sync.calls)
    }

    @Test
    fun `before the first synchronisation has ended the page says so`() {
        sync.current.value = SyncState(loaded = true, account = account)
        open()
        compose.onNodeWithTag(SyncStatusTag).assertTextContains("Aucune synchronisation n'a encore abouti sur cet appareil.")
    }

    @Test
    fun `a running synchronisation names the book in hand and cannot be started twice`() {
        sync.current.value = SyncState(loaded = true, account = account, progress = SyncProgress(SyncStep.SENDING, done = 2, total = 12, title = "Les Misérables"))
        open()
        compose.onNodeWithTag(SyncWorkingTag).assertExists()
        compose.onNodeWithText("Envoi de «${NB}Les Misérables${NB}» (3 sur 12)…").assertExists()
        compose.onNodeWithTag(SyncNowTag).assertIsNotEnabled()

        set { it.copy(progress = SyncProgress(SyncStep.RECEIVING, done = 0, total = 4, title = "Germinal")) }
        compose.onNodeWithText("Réception de «${NB}Germinal${NB}» (1 sur 4)…").assertExists()
        set { it.copy(progress = SyncProgress(SyncStep.PREPARING)) }
        compose.onNodeWithText("Connexion à Google Drive…").assertExists()
        set { it.copy(progress = SyncProgress(SyncStep.AI_WORK)) }
        compose.onNodeWithText("Traductions, repères, questions et conversations de l'IA…").assertExists()
        set { it.copy(progress = SyncProgress(SyncStep.HISTORY)) }
        compose.onNodeWithText("Réponses, fiches de révision, séances et Flux…").assertExists()

        set { it.copy(progress = null) }
        compose.onNodeWithTag(SyncWorkingTag).assertDoesNotExist()
        compose.tap(SyncNowTag)
        assertEquals(listOf("sync"), sync.calls)
    }

    @Test
    fun `the two choices are switches that the service keeps`() {
        sync.current.value = SyncState(loaded = true, account = account)
        open()
        compose.onNodeWithTag(SyncAutoTag).assertIsOn()
        compose.onNodeWithTag(SyncWifiTag).assertIsOn()
        // The history is small, like the reading positions: it does not wait for Wi-Fi either.
        compose.onNodeWithText(
            "Les positions de lecture, les réglages, votre historique d'apprentissage et ce que l'IA a écrit (traductions, repères, questions, conversations avec le tuteur socratique), légers, passent aussi par les données mobiles.",
        ).assertExists()

        compose.tap(SyncAutoTag)
        compose.tap(SyncWifiTag)
        assertEquals(listOf("auto false", "wifi false"), sync.calls)
        compose.onNodeWithTag(SyncAutoTag).assertIsOff()
        compose.onNodeWithTag(SyncWifiTag).assertIsOff()
    }

    @Test
    fun `disconnecting says that the books stay, and goes back to the connection`() {
        sync.current.value = SyncState(loaded = true, builtInClient = true, hasClient = true, account = account)
        open()
        compose.onNodeWithText("Vos livres restent sur cet appareil et dans votre Drive, et vos autres appareils restent connectés.", substring = true).assertExists()
        compose.tap(SyncDisconnectTag)
        assertEquals(listOf("disconnect"), sync.calls)
        compose.onNodeWithTag(SyncAccountTag).assertDoesNotExist()
        compose.onNodeWithTag(SyncConnectTag).assertIsEnabled()
    }

    @Test
    fun `a failure of a linked account is shown under the account`() {
        sync.current.value =
            SyncState(
                loaded = true,
                account = account,
                failure = SyncFailure(SyncProblem.OFFLINE, "Google Drive est injoignable pour le moment. La synchronisation reprendra à la prochaine occasion."),
            )
        open()
        compose.onNodeWithTag(SyncAccountTag).assertExists()
        compose.onNodeWithTag(SyncProblemTag).assertExists()
        compose.onNodeWithTag(SyncNowTag).assertIsEnabled()
    }

    // ---- The list of the settings -------------------------------------------------------------------------------------------

    @Test
    fun `the list of the settings says whether an account is linked, and which`() {
        compose.show(graph) { SettingsHost() }
        compose.onNodeWithText("Google Drive$NB: non connecté").assertExists()
        compose.onNodeWithText("Vos documents restent sur ce téléphone · téléchargements en Wi-Fi uniquement").assertExists()
        set { it.copy(account = account) }
        compose.onNodeWithText("Google Drive$NB: lectrice@example.org").assertExists()
        // The line of the privacy page no longer says that the documents stay on the phone.
        compose.onNodeWithText("Vos documents restent sur ce téléphone", substring = true).assertDoesNotExist()
        compose.onNodeWithText("Vos documents sont aussi dans votre Drive · téléchargements en Wi-Fi uniquement").assertExists()
        // An account for which Google gave neither an address nor a name is still said to be linked.
        set { it.copy(account = SyncAccount("", null)) }
        compose.onNodeWithText("Google Drive$NB: connecté").assertExists()
    }

    @Test
    fun `the time of the last synchronisation is written in French`() {
        val zone = ZoneId.of("Africa/Abidjan")
        val moment = ZonedDateTime.of(2026, 8, 1, 7, 4, 0, 0, zone).toInstant().toEpochMilli()
        assertEquals("1 août à 07:04", syncTimeText(moment, zone))
        assertTrue(syncTimeText(moment, ZoneId.of("Europe/Paris")).endsWith("à 09:04"))
    }
}
