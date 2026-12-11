package io.github.benidrissa.lectio.importer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Reading an ISBN off the page of a book. The numbers are those of well-known books, as catalogues give them. */
class IsbnTest {
    @Test
    fun `an ISBN is read whatever way it is written`() {
        assertEquals(listOf("9780262033848"), Isbn.findAll("ISBN 978-0-262-03384-8 (hardcover : alk. paper)"))
        assertEquals(listOf("9780262033848"), Isbn.findAll("ISBN-13: 9780262033848"))
        assertEquals(listOf("9780262033848"), Isbn.findAll("isbn : 978 0 262 03384 8"))
        assertEquals(listOf("9782070612758"), Isbn.findAll("Dépôt légal : mars 2007\nISBN 978-2-07-061275-8\nImprimé en France"))
    }

    @Test
    fun `the older ten-character form is given as thirteen digits`() {
        // Same book, both forms: one ISBN.
        assertEquals(listOf("9780262033848"), Isbn.findAll("ISBN-10: 0-262-03384-4   ISBN-13: 978-0-262-03384-8"))
        // A check character X.
        assertEquals("9780804429573", Isbn.normalize("0-8044-2957-X"))
        assertEquals("9780804429573", Isbn.normalize("080442957x"))
    }

    @Test
    fun `several editions are listed in the order of the page`() {
        val page = "ISBN 978-0-13-468599-1 (paperback)\nISBN 978-0-374-53355-7 (e-book)\nMHID 0-13-468599-7"
        assertEquals(listOf("9780134685991", "9780374533557"), Isbn.findAll(page))
    }

    @Test
    fun `a number without the word is an ISBN only by its shape and its check digit`() {
        // As printed under a bar code.
        assertEquals(listOf("9781305585126"), Isbn.findAll("9 781305 585126".replace(" ", "") + "\n90000"))
        assertEquals(listOf("9781305585126"), Isbn.findAll("Code : 978-1-305-58512-6."))
        // Thirteen digits that are not a book's, or whose last digit is wrong.
        assertEquals(emptyList<String>(), Isbn.findAll("Référence 1234567890123, téléphone 0123456789"))
        assertEquals(emptyList<String>(), Isbn.findAll("978-1-305-58512-7"))
        // Part of a longer number: not an ISBN.
        assertEquals(emptyList<String>(), Isbn.findAll("97813055851261234"))
    }

    @Test
    fun `a wrong check digit or a wrong length is refused`() {
        assertEquals(emptyList<String>(), Isbn.findAll("ISBN 978-0-262-03384-9"))
        assertEquals(emptyList<String>(), Isbn.findAll("ISBN 0-262-03384-5"))
        assertEquals(emptyList<String>(), Isbn.findAll("ISBN 12345"))
        assertEquals(emptyList<String>(), Isbn.findAll("ISBN : à paraître"))
        assertNull(Isbn.normalize(""))
        assertNull(Isbn.normalize("9770262033848"))
        assertNull(Isbn.normalize("97802620338481"))
    }

    @Test
    fun `dashes and spaces of the printer are read like hyphens, and a number never runs over the end of a line`() {
        assertEquals(listOf("9780262033848"), Isbn.findAll("ISBN 978\u20130\u2013262\u201303384\u20138"))
        assertEquals(listOf("9780262033848"), Isbn.findAll("ISBN\u00A0: 978\u00A00\u00A0262\u00A003384\u00A08"))
        // The word at the end of a line, the number on the next.
        assertEquals(listOf("9780262033848"), Isbn.findAll("ISBN\n978-0-262-03384-8"))
        // Two numbers one under the other are two numbers.
        assertEquals(emptyList<String>(), Isbn.findAll("978026203\n3848"))
    }

    @Test
    fun `the same ISBN printed twice is one ISBN`() {
        assertEquals(listOf("9780262033848"), Isbn.findAll("ISBN 978-0-262-03384-8 ... 9780262033848"))
    }
}
