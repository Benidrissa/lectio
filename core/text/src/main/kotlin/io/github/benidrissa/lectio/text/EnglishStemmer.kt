package io.github.benidrissa.lectio.text

/**
 * The English Snowball stemmer, also known as Porter2 ("english" of the Snowball project), translated from the published algorithm.
 * Input is lower case; possessives and plurals are stripped, "generalization" and "generalizations" meet.
 */
object EnglishStemmer {
    /** The Snowball stem of a lower-case English word. Words with digits or symbols (other than apostrophes) are returned unchanged. */
    fun stem(word: String): String {
        val lower = word.lowercase().replace('’', '\'')
        if (lower.any { !it.isLetter() && it != '\'' }) return lower
        return Program().run(lower)
    }

    private class Program : SnowballProgram() {
        private var p1 = 0
        private var p2 = 0
        private var yFound = false

        fun run(word: String): String {
            setCurrent(word)
            val v1 = cursor
            if (exception1()) return current.toString()
            cursor = v1
            if (cursor + 3 > limit) return current.toString()
            prelude()
            markRegions()
            limitBackward = cursor
            cursor = limit
            val v5 = limit - cursor
            step1a()
            cursor = limit - v5
            val v6 = limit - cursor
            if (!exception2()) {
                cursor = limit - v6
                step1b()
                cursor = limit
                step1c()
                cursor = limit
                step2()
                cursor = limit
                step3()
                cursor = limit
                step4()
                cursor = limit
                step5()
                cursor = limit
            }
            cursor = limitBackward
            postlude()
            return current.toString()
        }

        private fun prelude() {
            yFound = false
            val v1 = cursor
            bra = cursor
            if (eqS("'")) {
                ket = cursor
                sliceDel()
            }
            cursor = v1
            val v2 = cursor
            bra = cursor
            if (eqS("y")) {
                ket = cursor
                sliceFrom("Y")
                yFound = true
            }
            cursor = v2
            val v3 = cursor
            while (true) {
                val v4 = cursor
                var found = false
                while (true) {
                    val v5 = cursor
                    if (inGrouping(VOWELS)) {
                        bra = cursor
                        if (eqS("y")) {
                            ket = cursor
                            cursor = v5
                            found = true
                            break
                        }
                    }
                    cursor = v5
                    if (cursor >= limit) break
                    cursor++
                }
                if (!found) {
                    cursor = v4
                    break
                }
                sliceFrom("Y")
                yFound = true
            }
            cursor = v3
        }

        private fun markRegions() {
            p1 = limit
            p2 = limit
            val v1 = cursor
            run regions@{
                val v2 = cursor
                if (findAmong(ea0) == 0) {
                    cursor = v2
                    if (!goOutGrouping(VOWELS)) return@regions
                    cursor++
                    if (!goInGrouping(VOWELS)) return@regions
                    cursor++
                }
                p1 = cursor
                if (!goOutGrouping(VOWELS)) return@regions
                cursor++
                if (!goInGrouping(VOWELS)) return@regions
                cursor++
                p2 = cursor
            }
            cursor = v1
        }

        private fun shortSyllable(): Boolean {
            val v1 = limit - cursor
            if (outGroupingB(VOWELS_WXY) && inGroupingB(VOWELS) && outGroupingB(VOWELS)) return true
            cursor = limit - v1
            if (!outGroupingB(VOWELS)) return false
            if (!inGroupingB(VOWELS)) return false
            return cursor <= limitBackward
        }

        private fun inR1() = p1 <= cursor

        private fun inR2() = p2 <= cursor

        private fun step1a() {
            val v1 = limit - cursor
            ket = cursor
            if (findAmongB(ea1) == 0) {
                cursor = limit - v1
            } else {
                bra = cursor
                sliceDel()
            }
            ket = cursor
            when (findAmongB(ea2)) {
                0 -> return
                1 -> {
                    bra = cursor
                    sliceFrom("ss")
                }
                2 -> {
                    bra = cursor
                    if (cursor - 2 >= limitBackward) sliceFrom("i") else sliceFrom("ie")
                }
                3 -> {
                    bra = cursor
                    if (cursor <= limitBackward) return
                    cursor--
                    if (!goOutGroupingB(VOWELS)) return
                    cursor--
                    sliceDel()
                }
                else -> Unit
            }
        }

        /** Moves back over characters that are not in [group]; true when it stopped just after one that is. */
        private fun goOutGroupingB(group: String): Boolean {
            while (cursor > limitBackward) {
                if (current[cursor - 1] in group) return true
                cursor--
            }
            return false
        }

        private fun step1b() {
            ket = cursor
            val which = findAmongB(ea4)
            if (which == 0) return
            bra = cursor
            if (which == 1) {
                if (!inR1()) return
                sliceFrom("ee")
                return
            }
            val v1 = limit - cursor
            if (!goOutGroupingB(VOWELS)) return
            cursor--
            cursor = limit - v1
            sliceDel()
            val v2 = limit - cursor
            val after = findAmongB(ea3)
            if (after == 0) return
            cursor = limit - v2
            when (after) {
                1 -> {
                    val c = cursor
                    insertAtCursor("e")
                    cursor = c
                }
                2 -> {
                    ket = cursor
                    if (cursor <= limitBackward) return
                    cursor--
                    bra = cursor
                    sliceDel()
                }
                else -> {
                    if (cursor != p1) return
                    val v3 = limit - cursor
                    if (!shortSyllable()) return
                    cursor = limit - v3
                    val c = cursor
                    insertAtCursor("e")
                    cursor = c
                }
            }
        }

        private fun step1c() {
            ket = cursor
            if (!eqSB("y") && !eqSB("Y")) return
            bra = cursor
            if (!outGroupingB(VOWELS)) return
            if (cursor <= limitBackward) return
            sliceFrom("i")
        }

        private fun step2() {
            ket = cursor
            val which = findAmongB(ea5)
            if (which == 0) return
            bra = cursor
            if (!inR1()) return
            when (which) {
                1 -> sliceFrom("tion")
                2 -> sliceFrom("ence")
                3 -> sliceFrom("ance")
                4 -> sliceFrom("able")
                5 -> sliceFrom("ent")
                6 -> sliceFrom("ize")
                7 -> sliceFrom("ate")
                8 -> sliceFrom("al")
                9 -> sliceFrom("ful")
                10 -> sliceFrom("ous")
                11 -> sliceFrom("ive")
                12 -> sliceFrom("ble")
                13 -> {
                    if (!eqSB("l")) return
                    sliceFrom("og")
                }
                14 -> sliceFrom("less")
                else -> {
                    if (!inGroupingB(VALID_LI)) return
                    sliceDel()
                }
            }
        }

        private fun step3() {
            ket = cursor
            val which = findAmongB(ea6)
            if (which == 0) return
            bra = cursor
            if (!inR1()) return
            when (which) {
                1 -> sliceFrom("tion")
                2 -> sliceFrom("ate")
                3 -> sliceFrom("al")
                4 -> sliceFrom("ic")
                5 -> sliceDel()
                else -> {
                    if (!inR2()) return
                    sliceDel()
                }
            }
        }

        private fun step4() {
            ket = cursor
            val which = findAmongB(ea7)
            if (which == 0) return
            bra = cursor
            if (!inR2()) return
            if (which == 1) {
                sliceDel()
            } else {
                val v1 = limit - cursor
                if (!eqSB("s")) {
                    cursor = limit - v1
                    if (!eqSB("t")) return
                }
                sliceDel()
            }
        }

        private fun step5() {
            ket = cursor
            val which = findAmongB(ea8)
            if (which == 0) return
            bra = cursor
            if (which == 1) {
                if (!inR2()) {
                    if (!inR1()) return
                    val v2 = limit - cursor
                    if (shortSyllable()) return
                    cursor = limit - v2
                }
                sliceDel()
            } else {
                if (!inR2()) return
                if (!eqSB("l")) return
                sliceDel()
            }
        }

        private fun exception2(): Boolean {
            ket = cursor
            if (findAmongB(ea9) == 0) return false
            bra = cursor
            return cursor <= limitBackward
        }

        private fun exception1(): Boolean {
            bra = cursor
            val which = findAmong(ea10)
            if (which == 0) return false
            ket = cursor
            if (cursor < limit) return false
            when (which) {
                1 -> sliceFrom("ski")
                2 -> sliceFrom("sky")
                3 -> sliceFrom("die")
                4 -> sliceFrom("lie")
                5 -> sliceFrom("tie")
                6 -> sliceFrom("idl")
                7 -> sliceFrom("gentl")
                8 -> sliceFrom("ugli")
                9 -> sliceFrom("earli")
                10 -> sliceFrom("onli")
                11 -> sliceFrom("singl")
            }
            return true
        }

        private fun postlude() {
            if (!yFound) return
            while (true) {
                val v1 = cursor
                var found = false
                while (true) {
                    val v2 = cursor
                    bra = cursor
                    if (eqS("Y")) {
                        ket = cursor
                        cursor = v2
                        found = true
                        break
                    }
                    cursor = v2
                    if (cursor >= limit) break
                    cursor++
                }
                if (!found) {
                    cursor = v1
                    return
                }
                sliceFrom("y")
            }
        }

        private companion object {
            // Built once: a word is stemmed in microseconds, and these tables would otherwise be rebuilt for each of them.
            val ea0 = arrayOf(Among("arsen", -1), Among("commun", -1), Among("gener", -1))
            val ea1 = arrayOf(Among("'", 1), Among("'s'", 1), Among("'s", 1))
            val ea10 = arrayOf(Among("andes", -1), Among("atlas", -1), Among("bias", -1), Among("cosmos", -1), Among("dying", 3), Among("early", 9), Among("gently", 7), Among("howe", -1), Among("idly", 6), Among("lying", 4), Among("news", -1), Among("only", 10), Among("singly", 11), Among("skies", 2), Among("skis", 1), Among("sky", -1), Among("tying", 5), Among("ugly", 8))
            val ea2 = arrayOf(Among("ied", 2), Among("s", 3), Among("ies", 2), Among("sses", 1), Among("ss", -1), Among("us", -1))
            val ea3 = arrayOf(Among("", 3), Among("bb", 2), Among("dd", 2), Among("ff", 2), Among("gg", 2), Among("bl", 1), Among("mm", 2), Among("nn", 2), Among("pp", 2), Among("rr", 2), Among("at", 1), Among("tt", 2), Among("iz", 1))
            val ea4 = arrayOf(Among("ed", 2), Among("eed", 1), Among("ing", 2), Among("edly", 2), Among("eedly", 1), Among("ingly", 2))
            val ea5 = arrayOf(Among("anci", 3), Among("enci", 2), Among("ogi", 13), Among("li", 15), Among("bli", 12), Among("abli", 4), Among("alli", 8), Among("fulli", 9), Among("lessli", 14), Among("ousli", 10), Among("entli", 5), Among("aliti", 8), Among("biliti", 12), Among("iviti", 11), Among("tional", 1), Among("ational", 7), Among("alism", 8), Among("ation", 7), Among("ization", 6), Among("izer", 6), Among("ator", 7), Among("iveness", 11), Among("fulness", 9), Among("ousness", 10))
            val ea6 = arrayOf(Among("icate", 4), Among("ative", 6), Among("alize", 3), Among("iciti", 4), Among("ical", 4), Among("tional", 1), Among("ational", 2), Among("ful", 5), Among("ness", 5))
            val ea7 = arrayOf(Among("ic", 1), Among("ance", 1), Among("ence", 1), Among("able", 1), Among("ible", 1), Among("ate", 1), Among("ive", 1), Among("ize", 1), Among("iti", 1), Among("al", 1), Among("ism", 1), Among("ion", 2), Among("er", 1), Among("ous", 1), Among("ant", 1), Among("ent", 1), Among("ment", 1), Among("ement", 1))
            val ea8 = arrayOf(Among("e", 1), Among("l", 2))
            val ea9 = arrayOf(Among("succeed", -1), Among("proceed", -1), Among("exceed", -1), Among("canning", -1), Among("inning", -1), Among("earring", -1), Among("herring", -1), Among("outing", -1))
            const val VOWELS = "aeiouy"
            const val VOWELS_WXY = "Yaeiouwxy"
            const val VALID_LI = "cdeghkmnrt"
        }
    }
}
