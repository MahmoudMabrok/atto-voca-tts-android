package com.mabrok.attovoca.catt

import kotlin.text.Regex

/**
 * Kotlin port of catt_tashkeel/tokenizer.py.
 */
class TashkeelTokenizer {

    val letters: List<String> = buildList {
        add("<PAD>"); add("<BOS>"); add("<EOS>")
        addAll(
            listOf(" ", "$", "&", "'", "*", "<", ">", "A", "D", "E", "H", "S", "T", "Y", "Z",
                "b", "d", "f", "g", "h", "j", "k", "l", "m", "n", "p", "q", "r", "s", "t",
                "v", "w", "x", "y", "z", "|", "}")
        )
        add("<MASK>")
    }

    val noTashkeelTag = "<NT>"
    val tashkeelList: List<String> = buildList {
        add("<PAD>"); add("<BOS>"); add("<EOS>")
        addAll(listOf("<NT>", "<SD>", "<SDD>", "<SF>", "<SFF>", "<SK>", "<SKK>",
            "F", "K", "N", "a", "i", "o", "u", "~"))
    }

    val tashkeelMap: Map<String, Int> = tashkeelList.withIndex().associate { it.value to it.index }
    val lettersMap: Map<String, Int> = letters.withIndex().associate { it.value to it.index }

    val inverseTags = mapOf(
        "~a" to "<SF>", // shaddah and fatHa
        "~u" to "<SD>", // shaddah and Damma
        "~i" to "<SK>", // shaddah and kasra
        "~F" to "<SFF>", // shaddah and fatHatayn
        "~N" to "<SDD>", // shaddah and Dammatayn
        "~K" to "<SKK>", // shaddah and kasratayn
    )
    val tags: Map<String, String> = inverseTags.entries.associate { it.value to it.key }.toMap()
    private val shaddahLast = listOf("a~", "u~", "i~", "F~", "N~", "K~")
    private val shaddahFirst = listOf("~a", "~u", "~i", "~F", "~N", "~K")
    private val tashkeelChars = listOf("F", "N", "K", "a", "u", "i", "~", "o")

    private val cleanRe = Regex("[^\u0621-\u063A\u0640-\u0652\u0670\u0671\ufefb\ufef7\ufef5\ufef9 ]")

    fun cleanText(text: String): String {
        var t = text.replace("\u0640", "") // strip tatweel
        t = t.replace('\u0671', '\u0627') // wasl alef -> alef (python: replace('ٱ', 'ا'))
        return cleanRe.replace(t, " ").trim().split(Regex("\\s+")).joinToString(" ")
    }

    private fun unifyShaddahPosition(textWithTashkeel: String): String {
        var t = textWithTashkeel
        for (i in shaddahFirst.indices) t = t.replace(shaddahLast[i], shaddahFirst[i])
        return t
    }

    fun combineTashkeelWithText(pairs: List<Pair<String, String>>): String {
        val sb = StringBuilder(pairs.size * 2)
        for ((letter, tashkeel) in pairs) {
            sb.append(letter)
            val short = tags[tashkeel]
            if (short != null) sb.append(short)
            else if (tashkeel != noTashkeelTag) sb.append(tashkeel)
        }
        return sb.toString()
    }

    private fun checkMatch(textWithTashkeel: String, pairs: List<Pair<String, String>>): Boolean {
        val stripped = textWithTashkeel.trim()
        val syn = combineTashkeelWithText(pairs)
        return syn == stripped || syn == unifyShaddahPosition(stripped)
    }

    private fun splitTashkeelFromText(input: String, testMatch: Boolean): List<Pair<String, String>> {
        var text = cleanText(input)
        text = Bw2Ar.transliterateText(text, "ar2bw")
        text = text.replace("`", "") // remove dagger alif (faithful to python)
        text = unifyShaddahPosition(text)
        for (c in tashkeelChars) text = text.replace(c + c, c)

        val tashkeelSet = tashkeelList.toSet()
        val pairs = ArrayList<Pair<String, String>>()
        val n = text.length
        var i = 0
        while (i < n) {
            val c = text[i]
            val cStr = c.toString()
            if (i < n - 1 && cStr !in tashkeelSet && text[i + 1].toString() in tashkeelSet) {
                val t = text[i + 1]
                if (t == '~') {
                    if (i + 2 < n && inverseTags.containsKey("~" + text[i + 2])) {
                        pairs.add(cStr to inverseTags["~" + text[i + 2]]!!)
                    } else {
                        pairs.add(cStr to "~")
                    }
                } else {
                    pairs.add(cStr to t.toString())
                }
                i += 2
            } else if (cStr !in tashkeelSet) {
                pairs.add(cStr to noTashkeelTag)
                i += 1
            } else {
                i += 1 // stray tashkeel char (only possible in unusual inputs)
            }
        }
        if (testMatch) {
            check(checkMatch(text, pairs)) { "CATT split/combine mismatch on: $text" }
        }
        return listOf("<BOS>" to "<BOS>") + pairs + listOf("<EOS>" to "<EOS>")
    }

    /** encode -> Pair(inputIds, targetIds) */
    fun encode(textWithTashkeel: String, testMatch: Boolean = true): Pair<IntArray, IntArray> {
        val pairs = splitTashkeelFromText(textWithTashkeel, testMatch)
        val inputIds = pairs.map { lettersMap.getValue(it.first) }.toIntArray()
        val targetIds = pairs.map { tashkeelMap.getValue(it.second) }.toIntArray()
        return inputIds to targetIds
    }

    private fun filterTashkeel(tashkeel: Array<String>): Array<String> {
        val tmp = ArrayList<String>(tashkeel.size)
        for (i in tashkeel.indices) {
            var t = tashkeel[i]
            if (i != 0 && t == "<BOS>") t = noTashkeelTag
            else if (i != tashkeel.size - 1 && t == "<EOS>") t = noTashkeelTag
            tmp.add(t)
        }
        return tmp.toTypedArray()
    }

    /** decode: inputIds rows (already padded, contains <BOS>/<EOS>) + predicted target rows */
    fun decode(inputRows: Array<IntArray>, targetRows: Array<IntArray>): List<String> {
        val out = ArrayList<String>(inputRows.size)
        for (j in inputRows.indices) {
            val inputIds = inputRows[j]
            val targetIds = targetRows[j]
            val letters = inputIds.map { letters[it] }
                .filter { it != "<BOS>" && it != "<EOS>" && it != "<PAD>" }
            var tashkeel = targetIds.map { tashkeelList[it] }
                .toTypedArray()
            tashkeel = filterTashkeel(tashkeel)
            tashkeel = tashkeel.filter { it != "<BOS>" && it != "<EOS>" && it != "<PAD>" }
                .toTypedArray()

            val len = minOf(letters.size, tashkeel.size)
            val pairs = (0 until len).map { letters[it] to tashkeel[it] }
            val bwText = combineTashkeelWithText(pairs)
            out.add(Bw2Ar.transliterateText(bwText, "bw2ar"))
        }
        return out
    }
}
