package io.github.benidrissa.lectio.text

/**
 * The French Snowball stemmer ("french" of the Snowball project, the version that treats `ë` and `ï` with the `H` marker), translated
 * from the published algorithm. Input is lower case; the result keeps the accents of the stem ("étudié" gives "étudi").
 */
object FrenchStemmer {
    /** The Snowball stem of a lower-case French word. Words with digits or symbols are returned unchanged. */
    fun stem(word: String): String {
        val lower = word.lowercase()
        if (lower.isEmpty() || lower.any { !it.isLetter() }) return lower
        return Program().run(lower)
    }

    private class Program : SnowballProgram() {
        private var pV = 0
        private var p1 = 0
        private var p2 = 0

        fun run(word: String): String {
            setCurrent(word)
            val v1 = cursor
            prelude()
            cursor = v1
            markRegions()
            limitBackward = cursor
            cursor = limit
            val v3 = limit - cursor
            var removed = standardSuffix()
            if (!removed) {
                cursor = limit
                removed = iVerbSuffix()
            }
            if (!removed) {
                cursor = limit
                removed = verbSuffix()
            }
            if (removed) {
                cursor = limit
                val v7 = limit - cursor
                ket = cursor
                if (eqSB("Y")) {
                    bra = cursor
                    sliceFrom("i")
                } else if (eqSB("ç")) {
                    bra = cursor
                    sliceFrom("c")
                } else {
                    cursor = limit - v7
                }
            } else {
                cursor = limit - v3
                residualSuffix()
            }
            cursor = limit - v3
            val v9 = limit - cursor
            unDouble()
            cursor = limit - v9
            val v10 = limit - cursor
            unAccent()
            cursor = limit - v10
            cursor = limitBackward
            val v11 = cursor
            postlude()
            cursor = v11
            return current.toString()
        }

        private fun preludeBody(): Boolean {
            val v3 = cursor
            if (inGrouping(VOWELS)) {
                bra = cursor
                val v4 = cursor
                if (eqS("u")) {
                    ket = cursor
                    if (inGrouping(VOWELS)) {
                        sliceFrom("U")
                        return true
                    }
                }
                cursor = v4
                if (eqS("i")) {
                    ket = cursor
                    if (inGrouping(VOWELS)) {
                        sliceFrom("I")
                        return true
                    }
                }
                cursor = v4
                if (eqS("y")) {
                    ket = cursor
                    sliceFrom("Y")
                    return true
                }
            }
            cursor = v3
            bra = cursor
            if (eqS("ë")) {
                ket = cursor
                sliceFrom("He")
                return true
            }
            cursor = v3
            bra = cursor
            if (eqS("ï")) {
                ket = cursor
                sliceFrom("Hi")
                return true
            }
            cursor = v3
            bra = cursor
            if (eqS("y")) {
                ket = cursor
                if (inGrouping(VOWELS)) {
                    sliceFrom("Y")
                    return true
                }
            }
            cursor = v3
            if (eqS("q")) {
                bra = cursor
                if (eqS("u")) {
                    ket = cursor
                    sliceFrom("U")
                    return true
                }
            }
            return false
        }

        private fun prelude() {
            while (true) {
                val v1 = cursor
                var found = false
                while (true) {
                    val v2 = cursor
                    if (preludeBody()) {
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
            }
        }

        private fun markRegions() {
            pV = limit
            p1 = limit
            p2 = limit
            val v1 = cursor
            run pv@{
                val v2 = cursor
                if (inGrouping(VOWELS) && inGrouping(VOWELS) && cursor < limit) {
                    cursor++
                    pV = cursor
                    return@pv
                }
                cursor = v2
                if (findAmong(fa0) != 0) {
                    pV = cursor
                    return@pv
                }
                cursor = v2
                if (cursor >= limit) return@pv
                cursor++
                if (!goOutGrouping(VOWELS)) return@pv
                cursor++
                pV = cursor
            }
            cursor = v1
            val v3 = cursor
            run regions@{
                if (!goOutGrouping(VOWELS)) return@regions
                cursor++
                if (!goInGrouping(VOWELS)) return@regions
                cursor++
                p1 = cursor
                if (!goOutGrouping(VOWELS)) return@regions
                cursor++
                if (!goInGrouping(VOWELS)) return@regions
                cursor++
                p2 = cursor
            }
            cursor = v3
        }

        private fun postlude() {
            while (true) {
                val v1 = cursor
                bra = cursor
                val which = findAmong(fa1)
                if (which == 0) {
                    cursor = v1
                    return
                }
                ket = cursor
                when (which) {
                    1 -> sliceFrom("i")
                    2 -> sliceFrom("u")
                    3 -> sliceFrom("y")
                    4 -> sliceFrom("ë")
                    5 -> sliceFrom("ï")
                    6 -> sliceDel()
                    else -> {
                        if (cursor >= limit) {
                            cursor = v1
                            return
                        }
                        cursor++
                    }
                }
            }
        }

        private fun inRV() = pV <= cursor

        private fun inR1() = p1 <= cursor

        private fun inR2() = p2 <= cursor

        /** Optional "ic" before a removed suffix: deleted in R2, else replaced by "iqU". */
        private fun optionalIc(saved: Int) {
            ket = cursor
            if (!eqSB("ic")) {
                cursor = limit - saved
                return
            }
            bra = cursor
            if (inR2()) sliceDel() else sliceFrom("iqU")
        }

        private fun standardSuffix(): Boolean {
            ket = cursor
            val which = findAmongB(fa4)
            if (which == 0) return false
            bra = cursor
            when (which) {
                1 -> {
                    if (!inR2()) return false
                    sliceDel()
                }
                2 -> {
                    if (!inR2()) return false
                    sliceDel()
                    optionalIc(limit - cursor)
                }
                3 -> {
                    if (!inR2()) return false
                    sliceFrom("log")
                }
                4 -> {
                    if (!inR2()) return false
                    sliceFrom("u")
                }
                5 -> {
                    if (!inR2()) return false
                    sliceFrom("ent")
                }
                6 -> {
                    if (!inRV()) return false
                    sliceDel()
                    val v3 = limit - cursor
                    ket = cursor
                    val inner = findAmongB(fa2)
                    if (inner == 0) {
                        cursor = limit - v3
                    } else {
                        bra = cursor
                        when (inner) {
                            1 -> {
                                if (!inR2()) {
                                    cursor = limit - v3
                                } else {
                                    sliceDel()
                                    ket = cursor
                                    if (!eqSB("at")) {
                                        cursor = limit - v3
                                    } else {
                                        bra = cursor
                                        if (!inR2()) cursor = limit - v3 else sliceDel()
                                    }
                                }
                            }
                            2 -> {
                                if (inR2()) {
                                    sliceDel()
                                } else {
                                    val saved = limit - cursor
                                    if (!inR1()) {
                                        cursor = limit - v3
                                    } else {
                                        cursor = limit - saved
                                        sliceFrom("eux")
                                    }
                                }
                            }
                            3 -> {
                                if (!inR2()) cursor = limit - v3 else sliceDel()
                            }
                            else -> {
                                if (!inRV()) cursor = limit - v3 else sliceFrom("i")
                            }
                        }
                    }
                }
                7 -> {
                    if (!inR2()) return false
                    sliceDel()
                    val v5 = limit - cursor
                    ket = cursor
                    val inner = findAmongB(fa3)
                    if (inner == 0) {
                        cursor = limit - v5
                    } else {
                        bra = cursor
                        when (inner) {
                            1 -> if (inR2()) sliceDel() else sliceFrom("abl")
                            2 -> if (inR2()) sliceDel() else sliceFrom("iqU")
                            else -> if (!inR2()) cursor = limit - v5 else sliceDel()
                        }
                    }
                }
                8 -> {
                    if (!inR2()) return false
                    sliceDel()
                    val v8 = limit - cursor
                    ket = cursor
                    if (!eqSB("at")) {
                        cursor = limit - v8
                    } else {
                        bra = cursor
                        if (!inR2()) {
                            cursor = limit - v8
                        } else {
                            sliceDel()
                            ket = cursor
                            if (!eqSB("ic")) {
                                cursor = limit - v8
                            } else {
                                bra = cursor
                                if (inR2()) sliceDel() else sliceFrom("iqU")
                            }
                        }
                    }
                }
                9 -> sliceFrom("eau")
                10 -> {
                    if (!inR1()) return false
                    sliceFrom("al")
                }
                11 -> {
                    if (inR2()) {
                        sliceDel()
                    } else {
                        if (!inR1()) return false
                        sliceFrom("eux")
                    }
                }
                12 -> {
                    if (!inR1()) return false
                    if (!outGroupingB(VOWELS)) return false
                    sliceDel()
                }
                13 -> {
                    if (!inRV()) return false
                    sliceFrom("ant")
                    return false
                }
                14 -> {
                    if (!inRV()) return false
                    sliceFrom("ent")
                    return false
                }
                else -> {
                    val v11 = limit - cursor
                    if (!inGroupingB(VOWELS)) return false
                    if (!inRV()) return false
                    cursor = limit - v11
                    sliceDel()
                    return false
                }
            }
            return true
        }

        private fun iVerbSuffix(): Boolean {
            if (cursor < pV) return false
            val v2 = limitBackward
            limitBackward = pV
            ket = cursor
            if (findAmongB(fa5) == 0) {
                limitBackward = v2
                return false
            }
            bra = cursor
            val v3 = limit - cursor
            if (eqSB("H")) {
                limitBackward = v2
                return false
            }
            cursor = limit - v3
            if (!outGroupingB(VOWELS)) {
                limitBackward = v2
                return false
            }
            sliceDel()
            limitBackward = v2
            return true
        }

        private fun verbSuffix(): Boolean {
            if (cursor < pV) return false
            val v2 = limitBackward
            limitBackward = pV
            ket = cursor
            val which = findAmongB(fa6)
            if (which == 0) {
                limitBackward = v2
                return false
            }
            bra = cursor
            when (which) {
                1 -> {
                    if (!inR2()) {
                        limitBackward = v2
                        return false
                    }
                    sliceDel()
                }
                2 -> sliceDel()
                else -> {
                    sliceDel()
                    val v3 = limit - cursor
                    ket = cursor
                    if (!eqSB("e")) {
                        cursor = limit - v3
                    } else {
                        bra = cursor
                        sliceDel()
                    }
                }
            }
            limitBackward = v2
            return true
        }

        private fun residualSuffix() {
            val v1 = limit - cursor
            ket = cursor
            if (!eqSB("s")) {
                cursor = limit - v1
            } else {
                bra = cursor
                val v2 = limit - cursor
                val keep = if (eqSB("Hi")) true else {
                    cursor = limit - v2
                    outGroupingB(KEEP_WITH_S)
                }
                if (!keep) {
                    cursor = limit - v1
                } else {
                    cursor = limit - v2
                    sliceDel()
                }
            }
            if (cursor < pV) return
            val v5 = limitBackward
            limitBackward = pV
            ket = cursor
            val which = findAmongB(fa7)
            if (which == 0) {
                limitBackward = v5
                return
            }
            bra = cursor
            when (which) {
                1 -> {
                    if (!inR2()) {
                        limitBackward = v5
                        return
                    }
                    val v6 = limit - cursor
                    if (!eqSB("s")) {
                        cursor = limit - v6
                        if (!eqSB("t")) {
                            limitBackward = v5
                            return
                        }
                    }
                    sliceDel()
                }
                2 -> sliceFrom("i")
                else -> sliceDel()
            }
            limitBackward = v5
        }

        private fun unDouble() {
            val v1 = limit - cursor
            if (findAmongB(fa8) == 0) return
            cursor = limit - v1
            ket = cursor
            if (cursor <= limitBackward) return
            cursor--
            bra = cursor
            sliceDel()
        }

        private fun unAccent() {
            var count = 1
            while (outGroupingB(VOWELS)) count--
            if (count > 0) return
            ket = cursor
            val v3 = limit - cursor
            if (!eqSB("é")) {
                cursor = limit - v3
                if (!eqSB("è")) return
            }
            bra = cursor
            sliceFrom("e")
        }

        private companion object {
            // Built once: a word is stemmed in microseconds, and these tables would otherwise be rebuilt for each of them.
            val fa0 = arrayOf(Among("col", -1), Among("par", -1), Among("tap", -1))
            val fa1 = arrayOf(Among("", 7), Among("H", 6), Among("He", 4), Among("Hi", 5), Among("I", 1), Among("U", 2), Among("Y", 3))
            val fa2 = arrayOf(Among("iqU", 3), Among("abl", 3), Among("I\u00E8r", 4), Among("i\u00E8r", 4), Among("eus", 2), Among("iv", 1))
            val fa3 = arrayOf(Among("ic", 2), Among("abil", 1), Among("iv", 3))
            val fa4 = arrayOf(Among("iqUe", 1), Among("atrice", 2), Among("ance", 1), Among("ence", 5), Among("logie", 3), Among("able", 1), Among("isme", 1), Among("euse", 11), Among("iste", 1), Among("ive", 8), Among("if", 8), Among("usion", 4), Among("ation", 2), Among("ution", 4), Among("ateur", 2), Among("iqUes", 1), Among("atrices", 2), Among("ances", 1), Among("ences", 5), Among("logies", 3), Among("ables", 1), Among("ismes", 1), Among("euses", 11), Among("istes", 1), Among("ives", 8), Among("ifs", 8), Among("usions", 4), Among("ations", 2), Among("utions", 4), Among("ateurs", 2), Among("ments", 15), Among("ements", 6), Among("issements", 12), Among("it\u00E9s", 7), Among("ment", 15), Among("ement", 6), Among("issement", 12), Among("amment", 13), Among("emment", 14), Among("aux", 10), Among("eaux", 9), Among("eux", 1), Among("it\u00E9", 7))
            val fa5 = arrayOf(Among("ira", 1), Among("ie", 1), Among("isse", 1), Among("issante", 1), Among("i", 1), Among("irai", 1), Among("ir", 1), Among("iras", 1), Among("ies", 1), Among("\u00EEmes", 1), Among("isses", 1), Among("issantes", 1), Among("\u00EEtes", 1), Among("is", 1), Among("irais", 1), Among("issais", 1), Among("irions", 1), Among("issions", 1), Among("irons", 1), Among("issons", 1), Among("issants", 1), Among("it", 1), Among("irait", 1), Among("issait", 1), Among("issant", 1), Among("iraIent", 1), Among("issaIent", 1), Among("irent", 1), Among("issent", 1), Among("iront", 1), Among("\u00EEt", 1), Among("iriez", 1), Among("issiez", 1), Among("irez", 1), Among("issez", 1))
            val fa6 = arrayOf(Among("a", 3), Among("era", 2), Among("asse", 3), Among("ante", 3), Among("\u00E9e", 2), Among("ai", 3), Among("erai", 2), Among("er", 2), Among("as", 3), Among("eras", 2), Among("\u00E2mes", 3), Among("asses", 3), Among("antes", 3), Among("\u00E2tes", 3), Among("\u00E9es", 2), Among("ais", 3), Among("erais", 2), Among("ions", 1), Among("erions", 2), Among("assions", 3), Among("erons", 2), Among("ants", 3), Among("\u00E9s", 2), Among("ait", 3), Among("erait", 2), Among("ant", 3), Among("aIent", 3), Among("eraIent", 2), Among("\u00E8rent", 2), Among("assent", 3), Among("eront", 2), Among("\u00E2t", 3), Among("ez", 2), Among("iez", 2), Among("eriez", 2), Among("assiez", 3), Among("erez", 2), Among("\u00E9", 2))
            val fa7 = arrayOf(Among("e", 3), Among("I\u00E8re", 2), Among("i\u00E8re", 2), Among("ion", 1), Among("Ier", 2), Among("ier", 2))
            val fa8 = arrayOf(Among("ell", -1), Among("eill", -1), Among("enn", -1), Among("onn", -1), Among("ett", -1))
            const val VOWELS = "aeiouyâàëéêèïîôûù"
            const val KEEP_WITH_S = "aiosuè"
        }
    }
}
