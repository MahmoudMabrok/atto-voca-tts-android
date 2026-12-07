package com.mabrok.attovoca

import com.mabrok.attovoca.catt.CattInference
import java.text.Normalizer

/**
 * Kotlin port of tiny_voca_ar/arabic_frontend.py + text.phonemize.
 * Diacritization is delegated to [CattInference] (the ONNX CATT ed_model).
 * Produces (ids, stress) ready to feed the TTS ONNX tokens/stress inputs,
 * plus the diacritized phrases for display.
 */
class ArFrontend(private val catt: CattInference) {

    companion object {
        const val PAUSE = "\u060C,.?\u061F!:;\u061B\u2026"
        private val QUOTES = Regex("[\"'\u00AB\u00BB\u201C\u201D()\\[\\]{}<>*_~`]")
        private val HYPHEN = Regex("\\s*-\\s*")
        private val SPACES = Regex("\\s+")
        private val PAUSE_CLASS = PAUSE.map { c -> if ("[\\]{}()\\.^$*+?|".indexOf(c) >= 0) "\\$c" else c.toString() }
            .joinToString("")
        private val PAUSE_CLASS_RE = Regex("[$PAUSE_CLASS]+")
        private val LEX_RE = Regex("d\u0292|s\u02E4|d\u02E4|t\u02E4|\u00F0\u02E4|l\u02E4|[a-z\u0294\u0295\u0127\u03B8\u00F0\u0283\u0263\u03C7]\u02D0?")
        internal val SENTENCE_END = Regex("(?<=[.!??\u061F\u2026])\\s+(?=\\S)")
        internal val CLAUSE_END = Regex("(?<=[\u060C,;\u061B:])\\s+")

        /** sentence-level splitting + phonemization exactly like app.py synthesize() */
        fun synthesizePhonemes(text0: String, catt: CattInference): List<Phones> {
            var text = text0.trim()
            if (text.isEmpty()) return emptyList()
            if (!".!??\u061F\u2026".contains(text[text.length - 1])) text += "."
            val fe = ArFrontend(catt)
            val expanded = Numbers.expandNumbers(text)
            return splitSentences(expanded).mapNotNull { fe.phonemize(it) }
        }

        fun splitSentences(text: String): List<String> =
            SENTENCE_END.split(text).filter { it.trim().isNotEmpty() }
    }

    data class Phones(val ids: IntArray, val stress: IntArray, val diacritized: List<String>)

    private val phones = ArrayList<PhoneToken>()

    private class PhoneToken(val p: String, val word: Int, val stress: Int, val optional: Boolean)

    private class KLetter(val c: String, val m: MutableSet<String> = mutableSetOf())

    // ---------------------------------------------------------------- text prep

    fun normalize(text: String): String {
        var t = Normalizer.normalize(text, Normalizer.Form.NFC).replace("\u0640", "")
        t = QUOTES.replace(t, " ")
        t = HYPHEN.replace(t, " ")
        return SPACES.replace(t.trim(), " ")
    }

    /** [(phrase, punct)] split at pause punctuation; punct = closing mark or "" at end */
    fun splitPhrases(text: String): List<Pair<String, String>> {
        // java Pattern.split in this JVM drops captured separators; re.split in python keeps them.
        // Do the split explicitly, emitting [text, punct, text, punct, ...] exactly.
        val s = normalize(text)
        val parts = ArrayList<String>()
        var last = 0
        var start = 0
        while (true) {
            val m = PAUSE_CLASS_RE.find(s, start) ?: break
            parts.add(s.substring(last, m.range.first))
            parts.add(m.value)
            last = m.range.last + 1
            start = last
        }
        parts.add(s.substring(last))

        val out = ArrayList<Pair<String, String>>()
        var i = 0
        while (i < parts.size) {
            val ph = parts[i].trim()
            val pu = if (i + 1 < parts.size) parts[i + 1][0].toString() else ""
            if (ph.isNotEmpty()) out.add(ph to pu)
            else if (pu.isNotEmpty() && out.isNotEmpty())
                out[out.lastIndex] = out.last().first to out.last().second.ifEmpty { pu }
            i += 2
        }
        return out
    }

    private fun letters(word: String): ArrayList<KLetter> {
        val out = ArrayList<KLetter>()
        for (ch in word) {
            val s = ch.toString()
            when {
                Ar.MARKS.contains(s) && out.isNotEmpty() -> out.last().m.add(s)
                ch in '\u0621'..'\u064A' || ch == '\u0671' -> out.add(KLetter(s))
            }
        }
        return out
    }

    private fun stripMarks(s: String): String =
        s.filter { !Ar.MARKS.contains(it.toString()) }.toString()

    // ---------------------------------------------------------------- word phones

    private fun wordPhones(word: String, firstInPhrase: Boolean, lastInPhrase: Boolean):
            Pair<List<Pair<String, Boolean>>, Boolean> {
        val bare = stripMarks(word)
        Ar.LEXICON[bare]?.let { lex ->
            val seq = LEX_RE.findAll(lex).map { it.value }.toList()
            val isAl = bare.startsWith("ال")
            val s2 = if (isAl && !firstInPhrase) seq.drop(2) else seq
            return if (!lastInPhrase && lex.isNotEmpty() && lex.last() in "aiu" && s2.size > 1)
                s2.mapIndexed { i, s -> s to (i == s2.size - 1) } to isAl
            else
                s2.map { it to false } to isAl
        }

        val L = letters(word)
        if (L.isEmpty()) return emptyList<Pair<String, Boolean>>() to false

        val out = ArrayList<Pair<String, Boolean>>()
        var wasl = false
        var i = 0
        // proclitics before a definite article: و ف ب ك + ال / لل (first one only)
        val pro = ArrayList<KLetter>()
        if (i == 0 && i < L.size - 2 && L[i].c in "وفبك" && L[i + 1].c == "ا" && L[i + 2].c == "ل") {
            pro.add(L[i]); i++
        }
        var artL = false
        if (i == 0 && L.size > 2 && L[0].c == "ل" && L[1].c == "ل" && Ar.SUKUN !in L[0].m) {
            out.add("l" to false); out.add("i" to false); i = 1; artL = true // لل = li + l(article)
        }
        for (c in pro) {
            val def = c.m.firstOrNull { it in Ar.SHORT } ?: (if (c.c != "ب") Ar.FATHA else Ar.KASRA)
            val vowel = Ar.SHORT[def] ?: "a"
            out.add((Ar.CONS[c.c] ?: c.c) to false)
            out.add(vowel to false)
        }
        // article
        if (!artL && i < L.size - 1 && (L[i].c == "ا" || L[i].c == "ٱ") && L[i + 1].c == "ل") {
            val nxt = if (i + 2 < L.size) L[i + 2].c else ""
            if (pro.isEmpty()) {
                wasl = true
                if (firstInPhrase) { out.add("\u0294" to false); out.add("a" to false) }
            }
            i++ // skip the alif
            if (Ar.SUN.contains(nxt)) {
                i++ // silent l; the sun letter carries shadda
                if (L[i].c != "ل" && Ar.SHADDA !in L[i].m) L[i].m.add(Ar.SHADDA)
            } else {
                out.add("l" to false); i++
            }
        } else if (artL) {
            i = 1
            val nxt = if (L.size > 2) L[2].c else ""
            if (Ar.SUN.contains(nxt) && nxt != "ل") {
                i = 2
                if (Ar.SHADDA !in L[2].m) L[2].m.add(Ar.SHADDA)
            } else {
                out.add("l" to false); i = 2
            }
        } else if (i == 0 && (L[0].c == "ا" || L[0].c == "ٱ")) {
            wasl = true // other hamzat al-wasl (verbs, ism, ibn ...)
            val def = L[0].m.firstOrNull { it in Ar.SHORT } ?: Ar.KASRA
            val v = Ar.SHORT[def] ?: "i"
            if (firstInPhrase) { out.add("\u0294" to false); out.add(v to false) }
            i = 1
        }

        val n = L.size
        while (i < n) {
            val c = L[i].c
            val m = L[i].m
            val last = i == n - 1
            val prevV = if (out.isNotEmpty()) out.last().first else ""
            when (c) {
                "ا" -> {
                    if (prevV == "a" || prevV == "\u0251") {
                        out[out.lastIndex] = "a\u02D0" to false
                    } else if (i == n - 1 && L.size > 1 && L[i - 1].c == "و") {
                        // silent alif after plural waw (كتبوا)
                    } else if (i > 0 && Ar.FATHATAN in L[i - 1].m) {
                        // skip
                    } else out.add("a\u02D0" to false)
                    i++; continue
                }
                "آ" -> { out.add("\u0294" to false); out.add("a\u02D0" to false); i++; continue }
                "ى" -> {
                    when {
                        prevV == "a" || prevV == "\u0251" || prevV.isEmpty() ->
                            if (out.isNotEmpty()) out[out.lastIndex] = "a\u02D0" to false
                            else out.add("a\u02D0" to false)
                        prevV == "i" -> out[out.lastIndex] = "i\u02D0" to false
                        else -> out.add("a\u02D0" to false)
                    }
                    i++; continue
                }
            }
            if (c in "وي" && m.none { it in (Ar.SHORT.keys + Ar.TANWEEN.keys + setOf(Ar.SHADDA)) }) {
                val longv = if (c == "و") ("u" to "u\u02D0") else ("i" to "i\u02D0")
                if (prevV == longv.first) { out[out.lastIndex] = longv.second to false; i++; continue }
                if ((prevV == "a" || prevV == "\u0251") && Ar.SUKUN in m) {
                    out.add((Ar.CONS[c] ?: c) to false); i++; continue // diphthong aw / aj
                }
                if (prevV.isEmpty() || Ar.VOWELS.contains(prevV)) {
                    if (Ar.SUKUN !in m && m.isEmpty() && !Ar.VOWELS.contains(prevV)) {
                        out.add(longv.second to false); i++; continue
                    }
                }
            }
            val cons: String? = if (c == "ة") {
                if (lastInPhrase) { i++; continue } // pausal: ...a(h)
                "t"
            } else Ar.CONS[c]
            if (cons == null) { i++; continue }
            out.add(cons to false)
            val nxt = if (i + 1 < n) L[i + 1].c else ""
            if (c in "أإ" && m.none { it in (Ar.SHORT.keys + Ar.TANWEEN.keys + setOf(Ar.SUKUN)) } &&
                nxt.isNotEmpty() && nxt !in "اوي"
            ) {
                m.add(if (c == "إ") Ar.KASRA else Ar.FATHA)
            }
            if (Ar.SHADDA in m) out.add(cons to false)
            if (Ar.DAGGER in m) out.add("a\u02D0" to false)
            val tv = m.firstOrNull { it in Ar.TANWEEN }
            val sv = m.firstOrNull { it in Ar.SHORT }
            when {
                tv != null -> {
                    val v = Ar.TANWEEN.getValue(tv)
                    if (lastInPhrase) { if (v == "a" && c != "ة") out.add("a\u02D0" to false) }
                    else { out.add(v to true); out.add("n" to true) }
                }
                sv != null -> {
                    val v = Ar.SHORT.getValue(sv)
                    if (last && lastInPhrase) { /* pausal: final short vowel dropped */ }
                    else out.add(v to last)
                }
            }
            i++
        }
        return out to wasl
    }

    // ---------------------------------------------------------------- rules

    private fun emphasis(seq: List<String>): List<String> {
        val out = seq.toMutableList()
        for (k in out.indices) {
            val p = out[k]
            if (p != "a" && p != "a\u02D0") continue
            val prev = if (k > 0) out[k - 1] else ""
            val nxt = if (k + 1 < out.size) out[k + 1] else ""
            if (prev in Ar.EMPHATIC || prev in Ar.BACKING_BEFORE || nxt in Ar.EMPHATIC) {
                out[k] = if (p == "a") "\u0251" else "\u0251\u02D0"
            }
        }
        return out
    }

    private fun syllableStress(ph: List<String>): Int? {
        val vidx = ph.mapIndexedNotNull { k, p -> if (p in Ar.VOWELS) k else null }
        if (vidx.isEmpty()) return null
        val syl = ArrayList<Pair<Int, Int>>() // (vowel index, weight)
        for (j in vidx.indices) {
            val k = vidx[j]
            val coda = (if (j + 1 < vidx.size) (vidx[j + 1] - k - 2) else (ph.size - k - 1)).coerceAtLeast(0)
            val isLong = ph[k] in Ar.LONG
            val isLongI = if (isLong) 1 else 0
            val w = if (!isLong && coda == 0) 1 else if (isLongI + coda == 1) 2 else 3
            syl.add(k to w)
        }
        return when {
            syl.size == 1 -> syl[0].first
            syl.last().second == 3 -> syl.last().first
            syl[syl.size - 2].second >= 2 || syl.size == 2 -> syl[syl.size - 2].first
            else -> syl[syl.size - 3].first
        }
    }

    // ---------------------------------------------------------------- phonemize

    /** port of af.phonemize + text.phonemize for one sentence piece */
    fun phonemize(piece: String): Phones? {
        val parts = splitPhrases(piece)
        if (parts.isEmpty()) return null
        val dia = parts.map { if (it.first.trim().isNotEmpty()) catt.doTashkeel(it.first) else "" }
        phones.clear()
        phones.add(PhoneToken("^", -1, 0, false))
        var wi = 0
        for ((idx, part) in parts.withIndex()) {
            val punct = part.second
            val words = dia[idx].split(" ").filter { it.isNotEmpty() }
            val pw = ArrayList<MutableList<Pair<String, Boolean>>>()
            val wasls = ArrayList<Boolean>()
            for (j in words.indices) {
                val (seq, wasl) = wordPhones(words[j], j == 0, j == words.size - 1)
                pw.add(seq.toMutableList()); wasls.add(wasl)
            }
            // elision across words: wasl after a long vowel shortens it; after a consonant, helping vowel
            for (j in 1 until pw.size) {
                if (wasls[j] && pw[j - 1].isNotEmpty()) {
                    val prev = pw[j - 1]
                    val lastPhone = prev.last().first
                    when {
                        lastPhone in Ar.LONG -> {
                            val short = mapOf(
                                "a\u02D0" to "a", "i\u02D0" to "i", "u\u02D0" to "u", "\u0251\u02D0" to "\u0251",
                            )[lastPhone]!!
                            prev[prev.size - 1] = short to false
                        }
                        lastPhone !in Ar.VOWELS -> {
                            val w = stripMarks(words[j - 1])
                            val helper = if (w in setOf("هم", "أنتم", "لكم", "عليهم", "بكم", "منهم")) "u"
                            else if (w == "من") "a" else "i"
                            prev.add(helper to false)
                        }
                        prev.last().second -> prev[prev.size - 1] = lastPhone to false
                    }
                }
            }
            // dark l in الله when the preceding word ends in i
            for (j in 1 until pw.size) {
                if (stripMarks(words[j]) == "الله" && pw[j - 1].isNotEmpty() && pw[j - 1].last().first == "i") {
                    pw[j] = pw[j].map { (p, o) -> (if (p == "l\u02E4") "l" else p) to o }.toMutableList()
                }
            }
            for (j in pw.indices) {
                val seq = pw[j]
                if (seq.isEmpty()) continue
                val ps = emphasis(seq.map { it.first })
                val st = syllableStress(ps)
                if (j > 0) phones.add(PhoneToken(" ", -1, 0, false))
                for (k in seq.indices) {
                    phones.add(PhoneToken(ps[k], wi, if (k == st) 1 else 0, seq[k].second))
                }
                wi++
            }
            phones.add(PhoneToken(if (punct.isNotEmpty()) punct else " ", -1, 0, false))
        }
        if (phones.last().p == " ") phones.removeAt(phones.size - 1)
        phones.add(PhoneToken("$", -1, 0, false))
        return buildTokens(dia)
    }

    private fun buildTokens(dia: List<String>): Phones? {
        val symbols = ArrayList<String>()
        val stress = ArrayList<Int>()
        for (x in phones) {
            val s: String = when (x.p) {
                "^" -> Ar.BOS
                "$" -> Ar.EOS
                " " -> Ar.SP
                else -> if (x.word < 0) Ar.PUNCT_MAP[x.p] ?: "," else x.p
            }
            if (s in Ar.PUNCTUATION && symbols.isNotEmpty() && symbols.last() in Ar.PUNCTUATION) continue
            if (s in Ar.PUNCTUATION && symbols.isNotEmpty() && symbols.last() == Ar.SP) {
                symbols.removeAt(symbols.size - 1)
                stress.removeAt(stress.size - 1)
            }
            symbols.add(s)
            stress.add(x.stress)
        }
        if (symbols.none { it in Ar.PHONE_SET }) return null
        val unk = Ar.SYMBOL_TO_ID.getValue(Ar.UNK)
        val ids = symbols.map { Ar.SYMBOL_TO_ID[it] ?: unk }.toIntArray()
        return Phones(ids, stress.toIntArray(), dia)
    }
}
