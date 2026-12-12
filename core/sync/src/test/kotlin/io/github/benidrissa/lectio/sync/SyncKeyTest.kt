package io.github.benidrissa.lectio.sync

import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.util.Base64
import javax.crypto.spec.SecretKeySpec

/**
 * The key of the cloud AI is typed once and is then on every device the person links. It is never in the folder in clear, and a
 * device that merely lost it never removes it from the others.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
internal class SyncKeyTest : SyncTestBase() {
    private val key = "sk-ant-api03-EXEMPLE-de-cle-qui-n-existe-pas-0123456789"

    /** What the secrets file seals, opened as the app opens it: with the private mark of the file. */
    private fun opened(file: RemoteFile): JsonObject {
        val sealed = (SyncJson.parseToJsonElement(remote.text(file)).jsonObject["sealed"] as JsonPrimitive).content
        val seal = Base64.getUrlDecoder().decode(file.seal!!)
        val plain = AesGcmBox { SecretKeySpec(seal, "AES") }.open(Base64.getDecoder().decode(sealed))
        return SyncJson.parseToJsonElement(plain.toString(Charsets.UTF_8)).jsonObject
    }

    /** Writes [body] into the secrets file as another device would, sealed with the file's own mark. */
    private fun seal(file: RemoteFile, body: String, format: Int = 1) {
        val seal = Base64.getUrlDecoder().decode(file.seal!!)
        val sealed = AesGcmBox { SecretKeySpec(seal, "AES") }.seal(body.toByteArray(Charsets.UTF_8))
        remote.overwrite(file, """{"format":$format,"sealed":"${Base64.getEncoder().encodeToString(sealed)}"}""".toByteArray())
    }

    @Test
    fun theKeyTypedOnOneDeviceIsOnTheOther() = runBlocking {
        val phone = smartDevice("phone", key, keyAt = 1_000)
        phone.sync()
        val tablet = smartDevice("tablet")

        tablet.sync()

        assertEquals(key, tablet.secrets!!.value)
        assertEquals(1_000L, tablet.secrets!!.at)
        assertEquals(1, tablet.secrets!!.adopted)
    }

    @Test
    fun theKeyIsNeverInTheFolderInClear() = runBlocking {
        val phone = smartDevice("phone", key, keyAt = 1_000)
        phone.sync()

        val file = remote.secretsFile()!!
        // Neither in the content of the file, nor in its name; and what opens the content is not in the content.
        assertFalse(remote.text(file).contains(key))
        assertFalse(remote.text(file).contains("sk-ant"))
        assertFalse(file.name.contains("sk-ant"))
        assertNotNull(file.seal)
        assertFalse(remote.text(file).contains(file.seal!!))
        assertEquals(32, Base64.getUrlDecoder().decode(file.seal!!).size)
        // Opened with its mark, it is the key.
        assertEquals(key, (opened(file)["cloudKey"] as JsonPrimitive).content)
        // The ledger on the phone is not sealed: the key is not there either.
        assertFalse(phone.ledgers.load().toString().contains(key))
        assertFalse(java.io.File(phone.directory, "sync/ledger.json").readText().contains("sk-ant"))
        // And a file is never printed with what opens it.
        assertFalse(file.toString().contains(file.seal!!))
    }

    @Test
    fun aPassWithNothingNewDoesNotEvenReadTheFile() = runBlocking {
        val phone = smartDevice("phone", key, keyAt = 1_000)
        val tablet = smartDevice("tablet")
        phone.sync()
        tablet.sync()
        remote.writes.clear()
        remote.reads = 0

        phone.sync()
        tablet.sync()

        assertEquals(emptyList<String>(), remote.writes)
        assertEquals(0, remote.reads)
        assertEquals(1, tablet.secrets!!.adopted)
    }

    @Test
    fun theKeyChangedLastIsTheOneEveryDeviceKeeps() = runBlocking {
        val phone = smartDevice("phone", key, keyAt = 1_000)
        val tablet = smartDevice("tablet")
        phone.sync()
        tablet.sync()

        // A new key, typed on the tablet later.
        tablet.secrets!!.value = "sk-ant-api03-NOUVELLE"
        tablet.secrets!!.at = 2_000
        tablet.sync()
        phone.sync()

        assertEquals("sk-ant-api03-NOUVELLE", phone.secrets!!.value)
        assertEquals(2_000L, phone.secrets!!.at)

        // A device that comes back with an older key does not bring it back.
        val old = smartDevice("old", "sk-ant-api03-ANCIENNE", keyAt = 500)
        old.sync()
        assertEquals("sk-ant-api03-NOUVELLE", old.secrets!!.value)
        phone.sync()
        assertEquals("sk-ant-api03-NOUVELLE", phone.secrets!!.value)
    }

    @Test
    fun aKeyGivenBeforeItsDateWasKeptYieldsToTheFolders() = runBlocking {
        val phone = smartDevice("phone", key, keyAt = 1_000)
        phone.sync()
        // Typed with an older version of the app: nobody knows when.
        val tablet = smartDevice("tablet", "sk-ant-api03-SANS-DATE", keyAt = 0)

        tablet.sync()

        assertEquals(key, tablet.secrets!!.value)
        assertEquals(key, (opened(remote.secretsFile()!!)["cloudKey"] as JsonPrimitive).content)
    }

    @Test
    fun aKeyWithoutADateStillReachesADeviceThatHasNone() = runBlocking {
        // Typed with a version from before this one, on the only device that has it: nobody knows when.
        val phone = smartDevice("phone", key, keyAt = 0)
        phone.sync()
        val tablet = smartDevice("tablet")

        tablet.sync()

        // Having no key is not something the tablet has to say: it takes the folder's, and writes nothing over it.
        assertEquals(key, tablet.secrets!!.value)
        assertEquals(key, (opened(remote.secretsFile()!!)["cloudKey"] as JsonPrimitive).content)
        phone.sync()
        assertEquals(key, phone.secrets!!.value)
    }

    @Test
    fun removingTheKeyOnOneDeviceRemovesItOnTheOthers() = runBlocking {
        val phone = smartDevice("phone", key, keyAt = 1_000)
        val tablet = smartDevice("tablet")
        phone.sync()
        tablet.sync()

        // The person removes it on the phone, on purpose: no key, and the date of the removal.
        phone.secrets!!.value = null
        phone.secrets!!.at = 3_000
        phone.sync()
        tablet.sync()

        assertNull(tablet.secrets!!.value)
        assertEquals(3_000L, tablet.secrets!!.at)
        assertNull(opened(remote.secretsFile()!!)["cloudKey"])

        // Typed again later, anywhere, it is everywhere again.
        tablet.secrets!!.value = key
        tablet.secrets!!.at = 4_000
        tablet.sync()
        phone.sync()
        assertEquals(key, phone.secrets!!.value)
    }

    @Test
    fun aDeviceThatLostItsKeyTakesItBackAndRemovesNothing() = runBlocking {
        val phone = smartDevice("phone", key, keyAt = 1_000)
        val tablet = smartDevice("tablet")
        phone.sync()
        tablet.sync()
        remote.writes.clear()

        // The phone was restored, or its key storage reset: no key, and no wish of the person behind it.
        phone.secrets!!.value = null
        phone.secrets!!.at = 0
        phone.sync()

        assertEquals(key, phone.secrets!!.value)
        assertEquals(emptyList<String>(), remote.writes)
        tablet.sync()
        assertEquals(key, tablet.secrets!!.value)
    }

    @Test
    fun withoutAKeyAnywhereNothingIsWritten() = runBlocking {
        val phone = smartDevice("phone")
        phone.sync()
        assertNull(remote.secretsFile())

        // Not even the removal of a key that the folder never held.
        val tablet = smartDevice("tablet", key = null, keyAt = 9_000)
        tablet.sync()
        assertNull(remote.secretsFile())
    }

    @Test
    fun aDeviceThatCannotKeepTheKeyIsOfferedItAgain() = runBlocking {
        val phone = smartDevice("phone", key, keyAt = 1_000)
        phone.sync()
        val tablet = smartDevice("tablet")
        tablet.secrets!!.refusing = true

        val report = tablet.sync()

        // Nothing else stopped for that: the pass went to its end.
        assertEquals(0, report.failed)
        assertNull(tablet.secrets!!.value)
        tablet.secrets!!.refusing = false
        tablet.sync()
        assertEquals(key, tablet.secrets!!.value)
    }

    @Test
    fun aKeyThatCannotBeReadJustNowStopsNothingAndChangesNothing() = runBlocking {
        val phone = smartDevice("phone", key, keyAt = 1_000)
        phone.add("Un livre")
        phone.sync()
        val before = remote.text(remote.secretsFile()!!)
        phone.secrets!!.unreadable = true
        phone.data.documents.setPosition(phone.library().single().id, 3)

        phone.sync()

        assertEquals(before, remote.text(remote.secretsFile()!!))
        assertTrue(remote.writes.last().startsWith("update state"))
    }

    @Test
    fun aSecretsFileThatCannotBeOpenedIsWrittenAnewByADeviceThatHasTheKey() = runBlocking {
        val phone = smartDevice("phone", key, keyAt = 1_000)
        phone.sync()
        val first = remote.secretsFile()!!
        remote.overwrite(first, """{"format":1,"sealed":"cGFzIHNjZWxsw6k="}""".toByteArray())

        // A device without the key leaves it as it is: it has nothing to put there.
        val tablet = smartDevice("tablet")
        tablet.sync()
        assertNull(tablet.secrets!!.value)
        assertEquals(first.id, remote.secretsFile()!!.id)

        phone.sync()

        val second = remote.secretsFile()!!
        assertTrue(remote.trashed.any { it.id == first.id })
        assertEquals(key, (opened(second)["cloudKey"] as JsonPrimitive).content)
        tablet.sync()
        assertEquals(key, tablet.secrets!!.value)
    }

    @Test
    fun aKeyThatCannotBeOneIsNotTakenForTheWishToHaveNone() = runBlocking {
        val phone = smartDevice("phone", key, keyAt = 1_000)
        val tablet = smartDevice("tablet")
        phone.sync()
        tablet.sync()
        // Later than everything the devices know: far too long, empty, or with a character no key has.
        for (claimed in listOf("x".repeat(600), "", "une clé avec des espaces")) {
            seal(remote.secretsFile()!!, """{"cloudKey":"$claimed","cloudKeyAt":5000}""")

            tablet.sync()

            // The tablet did not lose its key over it, and the folder holds the real one again.
            assertEquals(key, tablet.secrets!!.value)
            assertEquals(key, (opened(remote.secretsFile()!!)["cloudKey"] as JsonPrimitive).content)
        }
        phone.sync()
        assertEquals(key, phone.secrets!!.value)
    }

    @Test
    fun aSecondSecretsFileDoesNotKeepAKeyThePersonRemoved() = runBlocking {
        val phone = smartDevice("phone", key, keyAt = 1_000)
        phone.sync()
        val first = remote.secretsFile()!!
        // Another device gave the key at the same moment: it made a file of its own, which nobody reads afterwards.
        val second = remote.put("cles.json", RemoteKind.SECRETS, null, remote.bytes(first), seal = first.seal, createdTime = "2026-12-11T23:00:00.000Z")

        phone.secrets!!.value = null
        phone.secrets!!.at = 3_000
        phone.sync()

        assertEquals(listOf(first.id), remote.all().filter { it.kind == RemoteKind.SECRETS }.map { it.id })
        assertTrue(remote.trashed.any { it.id == second.id })
        assertNull(opened(remote.secretsFile()!!)["cloudKey"])
    }

    @Test
    fun aSecretsFileWithoutItsMarkIsNotBelieved() = runBlocking {
        // A copy of the file made by another tool has the content and not the mark.
        remote.put("cles.json", RemoteKind.SECRETS, null, """{"format":1,"sealed":"AAAA"}""".toByteArray(), seal = null)
        val tablet = smartDevice("tablet")

        tablet.sync()

        assertNull(tablet.secrets!!.value)
        assertEquals(0, tablet.secrets!!.adopted)
    }

    @Test
    fun aSecretsFileOfANewerVersionIsLeftAlone() = runBlocking {
        val phone = smartDevice("phone", key, keyAt = 1_000)
        phone.sync()
        val file = remote.secretsFile()!!
        seal(file, """{"cles":{"anthropic":"autrement rangée"}}""", format = 2)
        val content = remote.text(remote.secretsFile()!!)
        phone.secrets!!.value = "sk-ant-api03-NOUVELLE"
        phone.secrets!!.at = 2_000

        val report = phone.sync()

        assertTrue(report.newerVersionSeen)
        assertEquals(content, remote.text(remote.secretsFile()!!))
    }

    @Test
    fun whatANewerVersionSealsBesideTheKeyIsKept() = runBlocking {
        val phone = smartDevice("phone", key, keyAt = 1_000)
        phone.sync()
        val file = remote.secretsFile()!!
        seal(file, """{"cloudKey":"$key","cloudKeyAt":1000,"device":"tablette","voiceKey":"une autre clé","voiceKeyAt":1500}""")

        phone.secrets!!.value = "sk-ant-api03-NOUVELLE"
        phone.secrets!!.at = 2_000
        phone.sync()

        val body = opened(remote.secretsFile()!!)
        assertEquals("sk-ant-api03-NOUVELLE", (body["cloudKey"] as JsonPrimitive).content)
        assertEquals("une autre clé", (body["voiceKey"] as JsonPrimitive).content)
        assertEquals("1500", (body["voiceKeyAt"] as JsonPrimitive).content)
    }

    @Test
    fun aDateInTheFutureIsNotBelieved() = runBlocking {
        val phone = smartDevice("phone", key, keyAt = 1_000)
        phone.sync()
        // A device whose clock was wrong by a year wrote this: believed, it would win over every key typed from now on.
        seal(remote.secretsFile()!!, """{"cloudKey":"sk-ant-api03-DU-FUTUR","cloudKeyAt":${now + 400L * 24 * 60 * 60 * 1000}}""")

        phone.sync()

        assertEquals(key, phone.secrets!!.value)
        assertEquals(key, (opened(remote.secretsFile()!!)["cloudKey"] as JsonPrimitive).content)
    }

    @Test
    fun aDeviceThatKeepsNoSecretLeavesTheFileAlone() = runBlocking {
        val phone = smartDevice("phone", key, keyAt = 1_000)
        phone.sync()
        val before = remote.text(remote.secretsFile()!!)

        // The version before this one does not know this kind of file.
        val old = device("old")
        old.sync()
        old.sync()

        assertEquals(before, remote.text(remote.secretsFile()!!))
    }
}
