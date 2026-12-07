package io.github.benidrissa.lectio.feature.reader

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CodeHighlightTest {
    private fun parts(text: String, kind: CodeTokenKind, family: CodeFamily = CodeHighlight.familyOf(text)): List<String> =
        CodeHighlight.tokens(text, family).filter { it.kind == kind }.map { text.substring(it.start, it.end) }

    private val python =
        """
        from collections import Counter

        def word_counts(lines):
            # one line per title
            for line in lines:
                print(f"{line['title']}: {len(line['words'])}")
            return Counter(w["id"] for w in lines)  # by id
        """.trimIndent()

    private val java =
        """
        public class Hello {
            // says hello
            public static void main(String[] args) {
                int n = 42; /* the answer */
                System.out.println("Hello, " + args[0]);
            }
        }
        """.trimIndent()

    @Test
    fun theFamilyIsGuessedFromTheListingItself() {
        assertEquals(CodeFamily.HASH, CodeHighlight.familyOf(python))
        assertEquals(CodeFamily.SLASH, CodeHighlight.familyOf(java))
        assertEquals(CodeFamily.HASH, CodeHighlight.familyOf("$ pip install numpy\n$ python run.py"))
        assertEquals(CodeFamily.HASH, CodeHighlight.familyOf(">>> 1 + 1\n2"))
        assertEquals(CodeFamily.SQL, CodeHighlight.familyOf("SELECT name, age\nFROM users\nWHERE age > 30;"))
        assertEquals(CodeFamily.MARKUP, CodeHighlight.familyOf("<ul>\n  <li class=\"a\">Un</li>\n</ul>"))
        assertEquals(CodeFamily.SLASH, CodeHighlight.familyOf("const total = items.reduce((a, b) => a + b, 0);"))
        // The output of a program, a list of files: nothing to go by.
        assertEquals(CodeFamily.PLAIN, CodeHighlight.familyOf("total 12\ndrwxr-xr-x data\n-rw-r--r-- notes.txt"))
        assertEquals(CodeFamily.PLAIN, CodeHighlight.familyOf(""))
    }

    @Test
    fun shortListingsThatLookLikeAnotherFamilyAreStillReadRight() {
        // What Python prints for an object looks like a tag.
        assertEquals(CodeFamily.HASH, CodeHighlight.familyOf(">>> type(5)\n<class 'int'>"))
        // The braces of a dictionary end lines of Python too; the comment after the value says which language it is.
        val dictionary = "def f():\n    return {\n        'a': 1,  # first\n    }"
        assertEquals(CodeFamily.HASH, CodeHighlight.familyOf(dictionary))
        assertEquals(listOf("# first"), parts(dictionary, CodeTokenKind.COMMENT))
        // A selector of a style sheet and an attribute of Rust open with a hash that is no comment.
        assertEquals(CodeFamily.SLASH, CodeHighlight.familyOf("#main { color: red; }"))
        assertTrue(parts("#main { color: red; }", CodeTokenKind.COMMENT).isEmpty())
        assertEquals(CodeFamily.SLASH, CodeHighlight.familyOf("#[derive(Debug)]\nstruct Point;"))
        // A real page of markup stays markup.
        assertEquals(CodeFamily.MARKUP, CodeHighlight.familyOf("<?php\necho \"hi\";"))
    }

    @Test
    fun aLifetimeOfRustIsNotAString() {
        val rust = "fn longest<'a>(x: &'a str, y: &'a str) -> &'a str {\n    let c = 'x';\n    x\n}"
        assertEquals(listOf("'x'"), parts(rust, CodeTokenKind.STRING))
    }

    @Test
    fun pythonKeywordsCommentsStringsAndNumbers() {
        assertEquals(listOf("from", "import", "def", "for", "in", "return", "for", "in"), parts(python, CodeTokenKind.KEYWORD))
        assertEquals(listOf("# one line per title", "# by id"), parts(python, CodeTokenKind.COMMENT))
        assertEquals(listOf("f\"{line['title']}: {len(line['words'])}\"".drop(1), "\"id\""), parts(python, CodeTokenKind.STRING))
    }

    @Test
    fun javaKeywordsCommentsStringsAndNumbers() {
        assertEquals(listOf("public", "class", "public", "static", "void", "int"), parts(java, CodeTokenKind.KEYWORD))
        assertEquals(listOf("// says hello", "/* the answer */"), parts(java, CodeTokenKind.COMMENT))
        assertEquals(listOf("\"Hello, \""), parts(java, CodeTokenKind.STRING))
        assertEquals(listOf("42", "0"), parts(java, CodeTokenKind.NUMBER))
    }

    @Test
    fun aHashIsACommentOnlyWhereTheLanguageMakesItOne() {
        // In C the hash opens a directive, and in a shell it may sit inside a word.
        assertTrue(parts("#include <stdio.h>\nint main() { return 0; }", CodeTokenKind.COMMENT).isEmpty())
        assertEquals(listOf("# count"), parts("n=\${#items[@]} # count\nfor i in a b; do\n  echo \$i\ndone", CodeTokenKind.COMMENT, CodeFamily.HASH))
        // Floor division in Python and an address in JavaScript are not comments.
        assertTrue(parts("def half(n):\n    return n // 2", CodeTokenKind.COMMENT).isEmpty())
        assertTrue(parts("const url = base + http://exemple.org;", CodeTokenKind.COMMENT, CodeFamily.SLASH).isEmpty())
    }

    @Test
    fun anApostropheIsNotAStringAndAnOpenQuoteDoesNotSwallowTheListing() {
        val session = ">>> print(\"it's\")\nit's\n>>> don't\n>>> x = 'ok'"
        assertEquals(listOf("\"it's\"", "'ok'"), parts(session, CodeTokenKind.STRING))
        // The prompts stand apart from what was typed.
        assertEquals(listOf(">>>", ">>>", ">>>"), parts(session, CodeTokenKind.COMMENT))
    }

    @Test
    fun stringsThatRunOverLines() {
        val doc = "def f():\n    \"\"\"Says what\n    it does.\"\"\"\n    return 1"
        assertEquals(listOf("\"\"\"Says what\n    it does.\"\"\""), parts(doc, CodeTokenKind.STRING))
        val js = "const s = `a\nb`;\nlet n = 2;"
        assertEquals(listOf("`a\nb`"), parts(js, CodeTokenKind.STRING))
    }

    @Test
    fun aMemberNamedLikeAReservedWordIsNotColouredNorANumberInsideAName() {
        assertEquals(listOf("import", "for", "in"), parts("import os\nfor x in os.path.class.for:\n    v2 = x", CodeTokenKind.KEYWORD))
        assertTrue(parts("import os\nv2 = x_3", CodeTokenKind.NUMBER).isEmpty())
    }

    @Test
    fun sqlReservedWordsInEitherCase() {
        assertEquals(listOf("SELECT", "from", "WHERE"), parts("SELECT name\nfrom users\nWHERE age > 30 -- adults", CodeTokenKind.KEYWORD))
        assertEquals(listOf("-- adults"), parts("SELECT name\nfrom users\nWHERE age > 30 -- adults", CodeTokenKind.COMMENT))
    }

    @Test
    fun tokensNeverOverlapAndStayInsideTheText() {
        for (text in listOf(python, java, "'", "\"", "/*", "#", "a'b\"c`d", "'''", ">>>", "x = \"unclosed\n", "\\", "'\\")) {
            for (family in CodeFamily.entries) {
                var last = 0
                for (token in CodeHighlight.tokens(text, family)) {
                    assertTrue(token.start >= last && token.end > token.start && token.end <= text.length)
                    last = token.end
                }
            }
        }
    }
}
