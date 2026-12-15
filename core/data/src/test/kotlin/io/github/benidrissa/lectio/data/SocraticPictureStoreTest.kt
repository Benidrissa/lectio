package io.github.benidrissa.lectio.data

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.media.ExifInterface
import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.benidrissa.lectio.data.backup.BackupLayout
import io.github.benidrissa.lectio.model.DocumentPictures
import io.github.benidrissa.lectio.model.DocumentWork
import io.github.benidrissa.lectio.model.DocumentSocratic
import io.github.benidrissa.lectio.model.SocraticChapter
import io.github.benidrissa.lectio.model.SocraticPicture
import io.github.benidrissa.lectio.model.SocraticSpeaker
import io.github.benidrissa.lectio.model.SocraticTurn
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** The pictures the reader joins to an answer: made light and anonymous, kept beside the document, carried between devices, never believed blindly. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34])
class SocraticPictureStoreTest : DataTestBase() {
    private fun LectioData.pictureWork(): DocumentWork = works.single { it.name == "socraticpictures" }

    /** A picture as a camera or a drawing leaves it in the app's cache: [width] by [height], its left half red, its right half blue. */
    private fun source(name: String, width: Int, height: Int, format: Bitmap.CompressFormat = Bitmap.CompressFormat.JPEG): File {
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        for (x in 0 until width) for (y in 0 until height step 7) bitmap.setPixel(x, y, if (x < width / 2) Color.RED else Color.BLUE)
        val file = File(File(context.cacheDir, "socratic-capture").apply { mkdirs() }, name)
        file.outputStream().use { bitmap.compress(format, 95, it) }
        bitmap.recycle()
        return file
    }

    private fun address(file: File): String = Uri.fromFile(file).toString()

    /** A conversation of [data] on the document [id] whose reader joined the pictures [references], one a message. */
    private suspend fun conversation(data: LectioData, id: String, vararg references: String) {
        val turns = ArrayList<SocraticTurn>()
        turns.add(SocraticTurn(SocraticSpeaker.APP, "début"))
        turns.add(SocraticTurn(SocraticSpeaker.TUTOR, "Que vaut une part ?\n[idée 1/3]"))
        for (reference in references) {
            turns.add(SocraticTurn(SocraticSpeaker.READER, "Voici", SocraticTurn.pictureLine(reference) + "\n[Application : idée en cours 1/3.]"))
            turns.add(SocraticTurn(SocraticSpeaker.TUTOR, "Je lis un quart.\n[idée 1/3]"))
        }
        data.socratic.update(id) { DocumentSocratic(chapters = mapOf("0-4" to SocraticChapter(turns = turns, text = 42, updatedAt = clock.now))) }
    }

    private fun sizeOf(file: File): Pair<Int, Int> {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, bounds)
        return bounds.outWidth to bounds.outHeight
    }

    @Test
    fun aPictureIsReducedSetUprightAndStrippedOfWhatItSaysAboutItsTaking() = runBlocking {
        // A photo of a sheet as a phone takes it: large, lying on its side, with the place it was taken.
        val photo = source("photo.jpg", 2600, 1950)
        ExifInterface(photo.path).apply {
            setAttribute(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_ROTATE_90.toString())
            setAttribute(ExifInterface.TAG_GPS_LATITUDE, "12/1,22/1,17/1")
            setAttribute(ExifInterface.TAG_GPS_LATITUDE_REF, "N")
            setAttribute(ExifInterface.TAG_GPS_LONGITUDE, "1/1,31/1,9/1")
            setAttribute(ExifInterface.TAG_GPS_LONGITUDE_REF, "W")
            setAttribute(ExifInterface.TAG_MODEL, "Téléphone de quelqu'un")
            setAttribute(ExifInterface.TAG_DATETIME, "2026:12:15 10:00:00")
            saveAttributes()
        }
        assertNotNull(ExifInterface(photo.path).getAttribute(ExifInterface.TAG_GPS_LATITUDE))

        val prepared = data.socraticPictures.prepare(address(photo))
        assertNotNull(prepared)
        prepared!!
        assertTrue(SocraticPictureStoreImpl.isPicture(prepared))
        // Turned the way it was held, and no larger than what a sheet needs to be read.
        assertEquals(960 to 1280, sizeOf(prepared))
        assertTrue("it weighs ${prepared.length()} bytes", prepared.length() < 400_000)
        val said = ExifInterface(prepared.path)
        for (tag in listOf(ExifInterface.TAG_GPS_LATITUDE, ExifInterface.TAG_GPS_LONGITUDE, ExifInterface.TAG_MODEL, ExifInterface.TAG_DATETIME)) assertNull(tag, said.getAttribute(tag))
        assertEquals(ExifInterface.ORIENTATION_UNDEFINED, said.getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_UNDEFINED))
        // The source is the caller's to delete: it is still there.
        assertTrue(photo.isFile)
    }

    @Test
    fun aSmallPictureKeepsItsSizeAndADrawingWithAClearBackgroundComesOutOnWhite() = runBlocking {
        val small = data.socraticPictures.prepare(address(source("small.jpg", 300, 200)))!!
        assertEquals(300 to 200, sizeOf(small))

        val clear = Bitmap.createBitmap(80, 60, Bitmap.Config.ARGB_8888)
        clear.setPixel(10, 10, Color.BLACK)
        val drawing = File(File(context.cacheDir, "socratic-capture").apply { mkdirs() }, "drawing.png")
        drawing.outputStream().use { clear.compress(Bitmap.CompressFormat.PNG, 100, it) }
        val prepared = data.socraticPictures.prepare(address(drawing))!!
        val read = BitmapFactory.decodeFile(prepared.path)
        // What was clear is paper, not a black sheet.
        val corner = read.getPixel(70, 50)
        assertTrue("the corner is ${Integer.toHexString(corner)}", Color.red(corner) > 240 && Color.green(corner) > 240 && Color.blue(corner) > 240)
    }

    @Test
    fun whatIsNotAPictureOrNotTheAppsToReadIsRefused() = runBlocking {
        val cache = File(context.cacheDir, "socratic-capture").apply { mkdirs() }
        assertNull(data.socraticPictures.prepare(address(File(cache, "text.jpg").apply { writeText("Ceci n'est pas une image.") })))
        assertNull(data.socraticPictures.prepare(address(File(cache, "absent.jpg"))))
        assertNull(data.socraticPictures.prepare("https://example.org/image.jpg"))
        assertNull(data.socraticPictures.prepare("pas une adresse"))
        // A file outside the app's cache is none of this store's business, even a real picture: only what the person
        // chose through the phone's picker (a `content:` address) comes from elsewhere.
        val outside = File(folder.newFolder("elsewhere"), "photo.jpg")
        source("inside.jpg", 100, 100).copyTo(outside)
        assertNull(data.socraticPictures.prepare(address(outside)))
        assertNull(data.socraticPictures.prepare(address(File(cache, "../../" + outside.name))))
        // Nothing is left waiting after a refusal.
        assertTrue(File(context.cacheDir, "socratic-pictures").listFiles().orEmpty().isEmpty())
    }

    @Test
    fun aPictureThePersonChoseOnThePhoneIsReadThroughItsAddress() = runBlocking {
        val chosen = source("chosen.jpg", 640, 480)
        val uri = Uri.parse("content://media/picker/0/com.android.providers.media.photopicker/media/1000000033")
        shadowOf(context.contentResolver).registerInputStreamSupplier(uri) { chosen.inputStream() }
        val prepared = data.socraticPictures.prepare(uri.toString())
        assertNotNull(prepared)
        assertEquals(640 to 480, sizeOf(prepared!!))
    }

    @Test
    fun aKeptPictureLivesWithItsDocumentUnderItsReference() = runBlocking {
        val info = data.documents.add(newDocument("Texte"))
        assertEquals(DocumentPictures(), data.socraticPictures.read(info.id))
        val prepared = data.socraticPictures.prepare(address(source("sheet.jpg", 800, 600)))!!
        val reference = data.socraticPictures.keep(info.id, prepared)
        assertNotNull(reference)
        reference!!
        assertTrue(reference.matches(Regex("[a-z0-9]{16}")))
        assertFalse("the waiting file is gone", prepared.exists())
        val file = data.socraticPictures.file(info.id, reference)
        assertEquals(File(documentDirectory(info.id), "socratic-pictures/$reference.jpg"), file)
        assertTrue(SocraticPictureStoreImpl.isPicture(file))
        assertEquals(DocumentPictures(mapOf(reference to SocraticPicture(width = 800, height = 600, keptAt = clock.now))), data.socraticPictures.read(info.id))

        // The name of its deposit is noted, changed and forgotten.
        clock.advance(5_000)
        data.socraticPictures.deposited(info.id, reference, "file_abc")
        assertEquals("file_abc", data.socraticPictures.read(info.id).pictures.getValue(reference).fileId)
        assertEquals(clock.now, data.socraticPictures.read(info.id).pictures.getValue(reference).depositedAt)
        data.socraticPictures.deposited(info.id, reference, "")
        assertEquals("", data.socraticPictures.read(info.id).pictures.getValue(reference).fileId)
        // A deposit for a picture that is not known notes nothing.
        data.socraticPictures.deposited(info.id, "0000000000000000", "file_x")
        assertEquals(setOf(reference), data.socraticPictures.read(info.id).pictures.keys)

        // A reference that could not be one never names a file outside the pictures.
        assertTrue(data.socraticPictures.file(info.id, "../../content").path.endsWith("socratic-pictures/.invalid"))

        // Deleting the document deletes its pictures, and a picture kept afterwards does not bring it back.
        data.documents.delete(info.id)
        assertFalse(documentDirectory(info.id).exists())
        val late = data.socraticPictures.prepare(address(source("late.jpg", 100, 100)))!!
        assertNull(data.socraticPictures.keep(info.id, late))
        assertFalse(documentDirectory(info.id).exists())
        assertFalse(late.exists())
    }

    @Test
    fun onlyWhatWasPreparedIsKept() = runBlocking {
        val info = data.documents.add(newDocument("Texte"))
        val notOne = File(context.cacheDir, "note.jpg").apply { writeText("Pas une image.") }
        assertNull(data.socraticPictures.keep(info.id, notOne))
        assertFalse(notOne.exists())
        assertEquals(DocumentPictures(), data.socraticPictures.read(info.id))
        assertNull(data.socraticPictures.keep("../../x", data.socraticPictures.prepare(address(source("a.jpg", 50, 50)))!!))
    }

    @Test
    fun anErasedPictureIsGoneAtOnceAndNotedAsErased() = runBlocking {
        val info = data.documents.add(newDocument("Texte"))
        val one = data.socraticPictures.keep(info.id, data.socraticPictures.prepare(address(source("one.jpg", 200, 100)))!!)!!
        val two = data.socraticPictures.keep(info.id, data.socraticPictures.prepare(address(source("two.jpg", 200, 100)))!!)!!
        data.socraticPictures.remove(info.id, listOf(one, "pas une référence"))
        val now = data.socraticPictures.read(info.id)
        assertEquals(setOf(two), now.pictures.keys)
        assertEquals(mapOf(one to clock.now), now.removed)
        assertFalse(data.socraticPictures.file(info.id, one).exists())
        assertTrue(data.socraticPictures.file(info.id, two).isFile)
        // The note has done its work after a month.
        clock.advance(31 * DAY)
        conversation(data, info.id, two)
        data.socraticPictures.prune(info.id)
        assertTrue(data.socraticPictures.read(info.id).removed.isEmpty())
        assertEquals(setOf(two), data.socraticPictures.read(info.id).pictures.keys)
    }

    @Test
    fun aPictureNoMessageRefersToIsLetGoOfOnceItIsADayOld() = runBlocking {
        val info = data.documents.add(newDocument("Texte"))
        val used = data.socraticPictures.keep(info.id, data.socraticPictures.prepare(address(source("used.jpg", 200, 100)))!!)!!
        val orphan = data.socraticPictures.keep(info.id, data.socraticPictures.prepare(address(source("orphan.jpg", 200, 100)))!!)!!
        val waiting = data.socraticPictures.keep(info.id, data.socraticPictures.prepare(address(source("waiting.jpg", 200, 100)))!!)!!
        conversation(data, info.id, used)
        // Kept a moment ago: its message may still be leaving.
        data.socraticPictures.prune(info.id)
        assertEquals(setOf(used, orphan, waiting), data.socraticPictures.read(info.id).pictures.keys)
        clock.advance(DAY - 1_000)
        data.socraticPictures.prune(info.id)
        assertTrue(data.socraticPictures.file(info.id, orphan).isFile)
        // One of them waits beside the field for another try: it is in use again.
        data.socraticPictures.touch(info.id, waiting)

        clock.advance(2_000)
        val fresh = data.socraticPictures.keep(info.id, data.socraticPictures.prepare(address(source("fresh.jpg", 200, 100)))!!)!!
        data.socraticPictures.prune(info.id)
        val now = data.socraticPictures.read(info.id)
        assertEquals(setOf(used, waiting, fresh), now.pictures.keys)
        assertFalse(data.socraticPictures.file(info.id, orphan).exists())
        assertTrue(data.socraticPictures.file(info.id, used).isFile)
        assertTrue(data.socraticPictures.file(info.id, waiting).isFile)
        // What was let go of is noted, so that the other devices let go of it too.
        assertEquals(setOf(orphan), now.removed.keys)
        // A picture a message refers to stays however old it is.
        clock.advance(400 * DAY)
        data.socraticPictures.prune(info.id)
        assertEquals(setOf(used), data.socraticPictures.read(info.id).pictures.keys)
    }

    @Test
    fun nothingIsLetGoOfWhenTheConversationsCannotBeRead() = runBlocking {
        val info = data.documents.add(newDocument("Texte"))
        val one = data.socraticPictures.keep(info.id, data.socraticPictures.prepare(address(source("one.jpg", 200, 100)))!!)!!
        conversation(data, info.id, one)
        // The file of the conversations is damaged: that is not a document without conversations.
        File(documentDirectory(info.id), "socratic.json").writeText("{ pas du JSON")
        clock.advance(10 * DAY)
        data.socraticPictures.prune(info.id)
        assertEquals(setOf(one), data.socraticPictures.read(info.id).pictures.keys)
        assertTrue(data.socraticPictures.file(info.id, one).isFile)
        // Nor by the synchronisation.
        val carried = File(root, "carried-damaged").apply { mkdirs() }
        data.pictureWork().export(info.id, carried)
        assertFalse(data.pictureWork().merge(info.id, carried).took)
        assertTrue(data.socraticPictures.file(info.id, one).isFile)
        // Not even when another device says the picture was erased: the conversation that cannot be read may be the one
        // that went on with it.
        File(carried, "socratic-pictures.json").writeText("""{"pictures":{},"removed":{"$one":${clock.now}}}""")
        File(carried, "$one.jpg").delete()
        data.pictureWork().merge(info.id, carried)
        assertTrue(data.socraticPictures.file(info.id, one).isFile)
        assertEquals(setOf(one), data.socraticPictures.read(info.id).pictures.keys)
        // Once the conversations read again and still refer to it, the note is dropped and the picture stays.
        conversation(data, info.id, one)
        data.pictureWork().merge(info.id, carried)
        assertTrue(data.socraticPictures.file(info.id, one).isFile)
        assertTrue(data.socraticPictures.read(info.id).removed.isEmpty())
    }

    @Test
    fun aPictureErasedOnOneDeviceDoesNotComeBackAndIsErasedOnTheOtherAtOnce() = runBlocking {
        val here = data.documents.add(newDocument("Texte"))
        val (other, _) = anotherPhone()
        val there = other.documents.add(newDocument("Texte"))
        val work = data.pictureWork()
        val otherWork = other.pictureWork()
        // Both devices hold a picture kept a moment ago, and the conversation that refers to it.
        val picture = data.socraticPictures.keep(here.id, data.socraticPictures.prepare(address(source("p.jpg", 300, 200)))!!)!!
        conversation(data, here.id, picture)
        conversation(other, there.id, picture)
        val first = File(root, "first").apply { mkdirs() }
        work.export(here.id, first)
        assertTrue(otherWork.merge(there.id, first).took)
        assertTrue(other.socraticPictures.file(there.id, picture).isFile)

        // The chapter is started again here: the conversation is emptied, its picture erased. The other device still has both.
        data.socratic.update(here.id) { DocumentSocratic(chapters = mapOf("0-4" to SocraticChapter(updatedAt = clock.now + 1))) }
        data.socraticPictures.remove(here.id, listOf(picture))
        val theirs = File(root, "theirs").apply { mkdirs() }
        otherWork.export(there.id, theirs)
        val back = work.merge(here.id, theirs)
        // Young as it is, the picture does not come back, and this device has something to tell the folder.
        assertFalse(back.took)
        assertTrue(back.ahead)
        assertFalse(data.socraticPictures.file(here.id, picture).exists())
        assertTrue(data.socraticPictures.read(here.id).pictures.isEmpty())

        // The other device takes the emptied conversation, then learns that the picture was erased: it goes there at once.
        other.socratic.update(there.id) { DocumentSocratic(chapters = mapOf("0-4" to SocraticChapter(updatedAt = clock.now + 1))) }
        val mine = File(root, "mine").apply { mkdirs() }
        work.export(here.id, mine)
        assertTrue(otherWork.merge(there.id, mine).took)
        assertFalse(other.socraticPictures.file(there.id, picture).exists())
        assertTrue(other.socraticPictures.read(there.id).pictures.isEmpty())
        assertEquals(setOf(picture), other.socraticPictures.read(there.id).removed.keys)
    }

    @Test
    fun theConversationThatWentOnKeepsItsPictureThoughAnotherDeviceErasedIt() = runBlocking {
        val here = data.documents.add(newDocument("Texte"))
        val (other, _) = anotherPhone()
        val there = other.documents.add(newDocument("Texte"))
        val picture = data.socraticPictures.keep(here.id, data.socraticPictures.prepare(address(source("p.jpg", 300, 200)))!!)!!
        conversation(data, here.id, picture)
        val first = File(root, "first").apply { mkdirs() }
        data.pictureWork().export(here.id, first)
        conversation(other, there.id, picture)
        other.pictureWork().merge(there.id, first)
        // The other device starts the chapter again and erases the picture; here the conversation went on, and is the one kept.
        other.socraticPictures.remove(there.id, listOf(picture))
        val theirs = File(root, "theirs").apply { mkdirs() }
        other.pictureWork().export(there.id, theirs)
        clock.advance(5 * DAY)
        val merged = data.pictureWork().merge(here.id, theirs)
        assertTrue(data.socraticPictures.file(here.id, picture).isFile)
        assertEquals(setOf(picture), data.socraticPictures.read(here.id).pictures.keys)
        // The picture is not an erased one any more, and this device sends it back.
        assertTrue(data.socraticPictures.read(here.id).removed.isEmpty())
        assertTrue(merged.ahead)
        // Back there, with the conversation that went on, it is taken again.
        val mine = File(root, "mine").apply { mkdirs() }
        data.pictureWork().export(here.id, mine)
        assertTrue(other.pictureWork().merge(there.id, mine).took)
        assertTrue(other.socraticPictures.file(there.id, picture).isFile)
        assertTrue(other.socraticPictures.read(there.id).removed.isEmpty())
    }

    @Test
    fun theFilesAreAmongThoseABackupCarries() {
        assertTrue(BackupLayout.isDocumentFile("socratic-pictures.json"))
        assertTrue(BackupLayout.isDocumentFile("socratic-pictures/a1b2c3d4e5f60718.jpg"))
        for (refused in listOf("socratic-pictures/../content.json", "socratic-pictures/A1B2C3D4E5F60718.jpg", "socratic-pictures/a1b2c3d4e5f60718.png", "socratic-pictures/x.jpg", "socratic-pictures/a1b2c3d4e5f60718.jpg/x", "socratic-pictures")) {
            assertFalse(refused, BackupLayout.isDocumentFile(refused))
        }
    }

    @Test
    fun theSynchronisationCarriesThePicturesAndTheirErasureFromOneDeviceToTheOther() = runBlocking {
        val here = data.documents.add(newDocument("Texte"))
        val (other, otherRoot) = anotherPhone()
        val there = other.documents.add(newDocument("Texte"))
        val work = data.pictureWork()
        assertEquals("", work.stamp(here.id))
        val empty = File(root, "carried-empty").apply { mkdirs() }
        work.export(here.id, empty)
        assertEquals("nothing is written when nothing is kept", 0, empty.listFiles().orEmpty().size)

        val one = data.socraticPictures.keep(here.id, data.socraticPictures.prepare(address(source("one.jpg", 400, 300)))!!)!!
        val two = data.socraticPictures.keep(here.id, data.socraticPictures.prepare(address(source("two.jpg", 400, 300)))!!)!!
        data.socraticPictures.deposited(here.id, one, "file_one")
        assertTrue(work.stamp(here.id).isNotEmpty())
        val carried = File(root, "carried").apply { mkdirs() }
        work.export(here.id, carried)
        assertEquals(setOf("socratic-pictures.json", "$one.jpg", "$two.jpg"), carried.listFiles().orEmpty().map { it.name }.toSet())

        // The other device takes both pictures, their files, and the name of the deposit: it will send nothing again.
        val otherWork = other.pictureWork()
        val merge = otherWork.merge(there.id, carried)
        assertTrue(merge.took)
        assertFalse(merge.ahead)
        assertEquals(data.socraticPictures.read(here.id), other.socraticPictures.read(there.id))
        assertTrue(File(otherRoot, "documents/${there.id}/socratic-pictures/$one.jpg").isFile)
        assertTrue(SocraticPictureStoreImpl.isPicture(other.socraticPictures.file(there.id, two)))
        // The same folder again takes nothing.
        assertFalse(otherWork.merge(there.id, carried).took)

        // Days later no conversation refers to them any more (the chapter was started again): they are let go of at the next
        // pass, and are not taken back from a device that still has them.
        clock.advance(3 * DAY)
        val gone = work.merge(here.id, carried)
        assertTrue(gone.took)
        assertTrue(data.socraticPictures.read(here.id).pictures.isEmpty())
        assertFalse(data.socraticPictures.file(here.id, one).exists())
        assertFalse(data.socraticPictures.file(here.id, two).exists())
        assertFalse(work.merge(here.id, carried).took)
        assertTrue(File(documentDirectory(here.id), "socratic-pictures").listFiles().orEmpty().isEmpty())
    }

    @Test
    fun whatAnotherDeviceSendsIsNotBelievedBlindly() = runBlocking {
        val here = data.documents.add(newDocument("Texte"))
        val work = data.pictureWork()
        conversation(data, here.id, "a1b2c3d4e5f60718", "0011223344556677", "ffeeddccbbaa9988")
        val foreign = File(root, "foreign").apply { mkdirs() }
        // A file that calls itself a picture and is not one; a reference that could lead out of the document; a name the service could not have given.
        File(foreign, "socratic-pictures.json").writeText(
            """{"pictures":{"a1b2c3d4e5f60718":{"fileId":"file_ok","width":10,"height":10,"keptAt":5,"depositedAt":7},"0011223344556677":{"fileId":"../../x y","width":10,"height":10,"depositedAt":9},"../../content":{"fileId":"file_x"},"ffeeddccbbaa9988":{"width":-4,"height":10}}}""",
        )
        File(foreign, "a1b2c3d4e5f60718.jpg").writeText("Ceci n'est pas une image.")
        source("real.jpg", 60, 40).copyTo(File(foreign, "0011223344556677.jpg"))
        assertTrue(work.merge(here.id, foreign).took)
        val now = data.socraticPictures.read(here.id)
        assertEquals(setOf("a1b2c3d4e5f60718", "0011223344556677"), now.pictures.keys)
        assertEquals("file_ok", now.pictures.getValue("a1b2c3d4e5f60718").fileId)
        assertEquals("the name that could not be the service's is forgotten", "", now.pictures.getValue("0011223344556677").fileId)
        assertEquals(0L, now.pictures.getValue("0011223344556677").depositedAt)
        // Only the real picture was taken as a file, and nothing was written outside the pictures.
        assertFalse(data.socraticPictures.file(here.id, "a1b2c3d4e5f60718").exists())
        assertTrue(data.socraticPictures.file(here.id, "0011223344556677").isFile)
        assertEquals(listOf("0011223344556677.jpg"), File(documentDirectory(here.id), "socratic-pictures").listFiles().orEmpty().map { it.name })
        assertFalse(File(documentDirectory(here.id).parentFile, "content").exists())

        // Nonsense takes nothing away.
        File(foreign, "socratic-pictures.json").writeText("pas du JSON")
        assertFalse(work.merge(here.id, foreign).took)
        assertEquals(now, data.socraticPictures.read(here.id))
    }

    @Test
    fun twoDevicesThatNameTheDepositOfOnePictureDifferentlyEndWithTheNameGivenLast() {
        val mine =
            DocumentPictures(
                mapOf(
                    "a1b2c3d4e5f60718" to SocraticPicture("file_zzz_old", 10, 10, keptAt = 100, depositedAt = 200),
                    "0011223344556677" to SocraticPicture("", 10, 10, keptAt = 300),
                    "8899aabbccddeeff" to SocraticPicture("file_a", 10, 10, keptAt = 50, depositedAt = 60),
                ),
            )
        val theirs =
            DocumentPictures(
                mapOf(
                    // Deposited again after the service erased the first deposit: the later name, though it sorts lower.
                    "a1b2c3d4e5f60718" to SocraticPicture("file_aaa_new", 10, 10, keptAt = 100, depositedAt = 900),
                    "0011223344556677" to SocraticPicture("file_c", 10, 10, keptAt = 250, depositedAt = 400),
                    "8899aabbccddeeff" to SocraticPicture("file_b", 10, 10, keptAt = 50, depositedAt = 60),
                ),
            )
        val merged = mergedPictures(mine, theirs)
        assertEquals(merged, mergedPictures(theirs, mine))
        assertEquals("file_aaa_new", merged.pictures.getValue("a1b2c3d4e5f60718").fileId)
        assertEquals(900L, merged.pictures.getValue("a1b2c3d4e5f60718").depositedAt)
        // A name is better than none: the picture is not sent a second time. It was in use as late as either device says.
        assertEquals("file_c", merged.pictures.getValue("0011223344556677").fileId)
        assertEquals(300L, merged.pictures.getValue("0011223344556677").keptAt)
        // Given at the same moment: the same one on both, whichever merges.
        assertEquals("file_b", merged.pictures.getValue("8899aabbccddeeff").fileId)
        // A picture only one device knows is taken as it is.
        assertEquals(mine, mergedPictures(mine, DocumentPictures()))
        // Notes of erasures add up, each with its later date.
        val erased = mergedPictures(DocumentPictures(removed = mapOf("a1b2c3d4e5f60718" to 5L, "0011223344556677" to 9L)), DocumentPictures(removed = mapOf("a1b2c3d4e5f60718" to 8L)))
        assertEquals(mapOf("0011223344556677" to 9L, "a1b2c3d4e5f60718" to 8L), erased.removed)
    }
}
