package io.github.benidrissa.lectio.feature.reader

/** What a stretch of a listing is, for its colour. Everything else (names, operators, output) keeps the colour of the text. */
internal enum class CodeTokenKind { KEYWORD, STRING, COMMENT, NUMBER }

/** `[start, end)` in the text of a code block. */
internal data class CodeToken(val start: Int, val end: Int, val kind: CodeTokenKind)

/**
 * The families of languages a listing is told apart by, which is all the colouring needs: how a comment starts and which words are
 * reserved. A book does not say which language a listing is in, so the family is guessed from the listing itself.
 */
internal enum class CodeFamily {
    /** Python, shell, Ruby, R, YAML: `#` starts a comment. */
    HASH,

    /** C, C++, Java, JavaScript, Kotlin, Go, Rust, Swift, PHP...: `//` and `/* */`. */
    SLASH,

    /** SQL: `--`, and reserved words in either case. */
    SQL,

    /** HTML and XML: `<!-- -->`; nothing but the comments and the quoted values is coloured. */
    MARKUP,

    /** Nothing recognised (output of a program, a file listing): only quoted strings and numbers are coloured. */
    PLAIN,
}

internal object CodeHighlight {
    private val hashWords =
        setOf(
            // Python
            "def", "class", "return", "if", "elif", "else", "for", "while", "in", "not", "and", "or", "is", "import", "from", "as", "try",
            "except", "finally", "raise", "with", "lambda", "yield", "pass", "break", "continue", "None", "True", "False", "global",
            "nonlocal", "assert", "del", "async", "await",
            // Shell
            "then", "fi", "do", "done", "case", "esac", "function", "export", "local",
            // Ruby
            "end", "begin", "rescue", "ensure", "unless", "until", "module", "require", "nil", "true", "false", "self",
            // R
            "TRUE", "FALSE", "NULL", "library", "repeat", "next",
        )

    private val slashWords =
        setOf(
            "abstract", "assert", "boolean", "break", "byte", "case", "catch", "char", "class", "const", "continue", "default", "do",
            "double", "else", "enum", "extends", "final", "finally", "float", "for", "goto", "if", "implements", "import", "instanceof",
            "int", "interface", "long", "native", "new", "package", "private", "protected", "public", "return", "short", "static",
            "super", "switch", "synchronized", "this", "throw", "throws", "transient", "try", "void", "volatile", "while",
            // JavaScript, TypeScript
            "var", "let", "function", "async", "await", "yield", "typeof", "delete", "in", "of", "export", "from", "null", "true", "false",
            "undefined", "type", "readonly", "declare",
            // Kotlin, Scala, Swift
            "fun", "val", "when", "is", "as", "object", "companion", "override", "data", "sealed", "suspend", "internal", "open", "lateinit",
            "func", "guard", "defer", "nil", "extension", "protocol", "struct", "def", "trait", "match",
            // C, C++, C#
            "union", "typedef", "sizeof", "unsigned", "signed", "extern", "auto", "register", "inline", "namespace", "using", "template",
            "virtual", "bool", "nullptr", "operator", "friend", "explicit", "typename", "constexpr", "foreach", "string",
            // Go, Rust
            "go", "chan", "map", "range", "select", "fallthrough", "fn", "impl", "pub", "mut", "use", "mod", "loop", "crate", "where",
            "unsafe", "dyn", "self", "Self",
            // PHP
            "echo", "elseif", "endif", "endforeach", "endwhile", "require", "include",
        )

    /** Lower case: SQL is written in either case. */
    private val sqlWords =
        setOf(
            "select", "from", "where", "insert", "into", "values", "update", "set", "delete", "create", "table", "drop", "alter", "add",
            "join", "inner", "left", "right", "outer", "full", "cross", "on", "group", "by", "order", "having", "limit", "offset", "as",
            "and", "or", "not", "null", "primary", "key", "foreign", "references", "index", "view", "distinct", "union", "all", "exists",
            "between", "like", "in", "is", "case", "when", "then", "else", "end", "asc", "desc", "default", "constraint", "unique",
            "begin", "commit", "rollback", "with", "database", "grant", "if",
        )

    private val pythonOpening = Regex("^\\s*(def|class|if|elif|else|for|while|try|except|finally|with)\\b.*:\\s*(#.*)?$")
    // A `#` opens a comment, except the directives of C and C#, a selector of a style sheet (`#main {`) and an attribute of Rust (`#[derive]`).
    private val hashStart =
        Regex("^\\s*(#(?!include|define|ifdef|ifndef|endif|pragma|if\\b|else\\b|region|endregion|\\[|[\\w-]+\\s*\\{)|>>>|\\$ |import \\w|from [\\w.]+ import )")

    /** A comment after a statement, the way Python writes it: two spaces or more, then `# `. */
    private val codeThenHash = Regex("\\S\\s{2,}#\\s")
    private val slashStart = Regex("^\\s*(//|/\\*|\\*/|\\* |#include|#define|package |public |private |protected |function |const |let |var |func |fn |using |namespace )")
    private val slashEnd = Regex("[;{}]\\s*(//.*)?$|\\)\\s*\\{\\s*$|=>\\s*\\{?\\s*$")
    private val sqlStart =
        Regex("^\\s*(SELECT|INSERT INTO|UPDATE|DELETE FROM|CREATE|ALTER TABLE|DROP|FROM|WHERE|GROUP BY|ORDER BY|(INNER |LEFT |RIGHT )?JOIN)\\b|^\\s*(select .* from|insert into|delete from|create table|update \\w+ set)\\b")
    private val markupLine = Regex("^\\s*</?[A-Za-z!?][^<>]*>?\\s*$|^\\s*<[A-Za-z][^<>]*>.*</[A-Za-z][^<>]*>\\s*$")

    /** Which family [text] reads as: the one most of its lines speak for, [CodeFamily.PLAIN] when none of them says anything. */
    fun familyOf(text: String): CodeFamily {
        var hash = 0
        var slash = 0
        var sql = 0
        var markup = 0
        var seen = 0
        for (line in text.lineSequence()) {
            if (line.isBlank()) continue
            // A long listing says what it is in its first lines.
            if (++seen > 200) break
            if (hashStart.containsMatchIn(line) || pythonOpening.containsMatchIn(line)) hash++
            // Worth two: the braces of a dictionary end lines of Python too, and would otherwise outvote it.
            if (codeThenHash.containsMatchIn(line)) hash += 2
            if (slashStart.containsMatchIn(line) || slashEnd.containsMatchIn(line)) slash++
            if (sqlStart.containsMatchIn(line)) sql++
            if (markupLine.containsMatchIn(line)) markup++
        }
        val best = maxOf(hash, slash, sql, markup)
        // On a tie the more telling signs win: a tag is unmistakable, while braces and semicolons also end lines of shell and R.
        return when {
            best == 0 -> CodeFamily.PLAIN
            // What Python prints for an object (`<class 'int'>`) looks like a tag: on a tie with the signs of Python, it is not markup.
            best == markup && markup > hash -> CodeFamily.MARKUP
            best == hash -> CodeFamily.HASH
            best == sql -> CodeFamily.SQL
            else -> CodeFamily.SLASH
        }
    }

    /** The coloured stretches of [text], in order, never overlapping. One pass over the text. */
    fun tokens(text: String, family: CodeFamily = familyOf(text)): List<CodeToken> {
        val out = ArrayList<CodeToken>()
        val n = text.length
        var i = 0
        var lineStart = true
        while (i < n) {
            val c = text[i]
            if (c == '\n') {
                lineStart = true
                i++
                continue
            }
            if (c == ' ' || c == '\t') {
                i++
                continue
            }
            val atLineStart = lineStart
            lineStart = false

            // Comments.
            val commentEnd = commentEnd(text, i, family, atLineStart)
            if (commentEnd > i) {
                out.add(CodeToken(i, commentEnd, CodeTokenKind.COMMENT))
                i = commentEnd
                continue
            }
            // Strings.
            if (c == '"' || c == '\'' || (c == '`' && family == CodeFamily.SLASH)) {
                val end = stringEnd(text, i, family)
                if (end > i) {
                    out.add(CodeToken(i, end, CodeTokenKind.STRING))
                    i = end
                    continue
                }
                i++
                continue
            }
            // Numbers, when they do not belong to a name.
            if (c.isDigit() && (i == 0 || !isWordChar(text[i - 1]))) {
                var end = i + 1
                while (end < n && (text[end].isLetterOrDigit() || text[end] == '_' || (text[end] == '.' && end + 1 < n && text[end + 1].isDigit()))) end++
                out.add(CodeToken(i, end, CodeTokenKind.NUMBER))
                i = end
                continue
            }
            // Words.
            if (c.isLetter() || c == '_' || c == '@') {
                var end = i + 1
                while (end < n && isWordChar(text[end])) end++
                val word = text.substring(i, end)
                val reserved =
                    when (family) {
                        CodeFamily.HASH -> word in hashWords || (c == '@' && atLineStart && word.length > 1)
                        CodeFamily.SLASH -> word in slashWords || (c == '@' && word.length > 1)
                        CodeFamily.SQL -> word.lowercase() in sqlWords
                        CodeFamily.MARKUP, CodeFamily.PLAIN -> false
                    }
                // A name that follows a dot is a member, whatever it is called (`list.sort`, `obj.class`).
                if (reserved && !(i > 0 && text[i - 1] == '.')) out.add(CodeToken(i, end, CodeTokenKind.KEYWORD))
                i = end
                continue
            }
            // The prompts of an interactive session set the lines typed apart from what the program answered.
            if (atLineStart && family == CodeFamily.HASH && (text.startsWith(">>>", i) || text.startsWith("...", i))) {
                out.add(CodeToken(i, i + 3, CodeTokenKind.COMMENT))
                i += 3
                continue
            }
            i++
        }
        return out
    }

    private fun isWordChar(c: Char): Boolean = c.isLetterOrDigit() || c == '_'

    /** Where the comment that starts at [i] ends, or [i] when no comment starts there. */
    private fun commentEnd(text: String, i: Int, family: CodeFamily, atLineStart: Boolean): Int {
        val c = text[i]
        when (family) {
            CodeFamily.HASH ->
                // `#` inside a word or glued to what precedes it is not a comment: `$#`, `a#b`, a colour, `${#array}`.
                if (c == '#' && (atLineStart || text[i - 1].isWhitespace())) return lineEnd(text, i)
            CodeFamily.SLASH -> {
                if (c == '/' && i + 1 < text.length) {
                    if (text[i + 1] == '/') {
                        // `http://…` is an address, not a comment.
                        if (i > 0 && text[i - 1] == ':') return i
                        return lineEnd(text, i)
                    }
                    if (text[i + 1] == '*') {
                        val close = text.indexOf("*/", i + 2)
                        return if (close < 0) text.length else close + 2
                    }
                }
                // PHP and shell-like configuration embedded in such listings: a `#` that opens a line and is followed by a space.
                if (c == '#' && atLineStart && i + 1 < text.length && text[i + 1] == ' ') return lineEnd(text, i)
            }
            CodeFamily.SQL -> {
                if (c == '-' && text.startsWith("--", i)) return lineEnd(text, i)
                if (c == '/' && text.startsWith("/*", i)) {
                    val close = text.indexOf("*/", i + 2)
                    return if (close < 0) text.length else close + 2
                }
            }
            CodeFamily.MARKUP ->
                if (c == '<' && text.startsWith("<!--", i)) {
                    val close = text.indexOf("-->", i + 4)
                    return if (close < 0) text.length else close + 3
                }
            CodeFamily.PLAIN -> if (c == '#' && atLineStart && i + 1 < text.length && text[i + 1] == ' ') return lineEnd(text, i)
        }
        return i
    }

    private fun lineEnd(text: String, from: Int): Int {
        val end = text.indexOf('\n', from)
        return if (end < 0) text.length else end
    }

    /**
     * Where the string that opens at [i] closes, or [i] when it does not close: an apostrophe in the output of a program ("it's") is
     * not the start of a string. Python's triple quotes and the backticks of JavaScript run over several lines; the others stay on
     * their line.
     */
    private fun stringEnd(text: String, i: Int, family: CodeFamily): Int {
        val quote = text[i]
        val n = text.length
        if (quote != '`' && family == CodeFamily.HASH && i + 2 < n && text[i + 1] == quote && text[i + 2] == quote) {
            val close = text.indexOf("$quote$quote$quote", i + 3)
            return if (close < 0) i else close + 3
        }
        // A quote glued to a letter before it is an apostrophe (`don't`), except the prefixes of Python strings (`f"…"`, `rb'…'`).
        if (quote == '\'' && i > 0 && text[i - 1].isLetter()) {
            var start = i - 1
            while (start > 0 && text[start - 1].isLetter()) start--
            val prefix = text.substring(start, i).lowercase()
            if (prefix !in STRING_PREFIXES) return i
        }
        // A lifetime of Rust (`<'a>`, `&'a str`) is a name, not the start of a string.
        if (quote == '\'' && family == CodeFamily.SLASH && i > 0 && text[i - 1] in "<&" && i + 1 < n && text[i + 1].isLetter()) return i
        var j = i + 1
        while (j < n) {
            val c = text[j]
            when {
                c == '\\' -> j++
                c == quote -> return j + 1
                c == '\n' && quote != '`' -> return i
            }
            j++
        }
        return i
    }

    private val STRING_PREFIXES = setOf("f", "r", "b", "u", "rb", "br", "fr", "rf")
}
