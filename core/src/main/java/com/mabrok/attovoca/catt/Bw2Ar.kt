package com.mabrok.attovoca.catt

/**
 * Buckwalter <-> Unicode Arabic transliteration
 * (Kotlin port of catt_tashkeel/bw2ar.py + utils.py).
 * All Arabic characters written as \uXXXX escapes (ASCII-safe source).
 */
object Bw2Ar {

    // diacritics
    const val TATWEEL = '\u0640'
    const val FATHATAN = '\u064B'
    const val DAMMATAN = '\u064C'
    const val KASRATAN = '\u064D'
    const val FATHA = '\u064E'
    const val DAMMA = '\u064F'
    const val KASRA = '\u0650'
    const val SHADDA = '\u0651'
    const val SUKUN = '\u0652'
    const val DAGGER_ALEF = '\u0670'
    const val WASLA = '\u0671'
    const val MINI_ALEF_FORM_A = '\uFB8E' // for later, unused
    const val ALEF_WASLA = '\u0671'

    // lam-alef ligatures (kept as code points for clean_text, per utils.py)
    const val LAM_ALEF = '\uFEFB'
    const val LAM_ALEF_HAMZA_ABOVE = '\uFEF7'
    const val LAM_ALEF_HAMZA_BELOW = '\uFEF9'
    const val LAM_ALEF_MADDA_ABOVE = '\uFEF5'

    // buckwalter char -> unicode code point
    private val buck2uni: Map<Char, Char> = mapOf(
        '\'' to '\u0621', // hamza
        '|' to '\u0622', // madda
        '>' to '\u0623', // hamza on alif
        '&' to '\u0624', // hamza on waw
        '<' to '\u0625', // hamza under alif
        '}' to '\u0626', // hamza on yaa
        'A' to '\u0627', // bare alif
        'b' to '\u0628',
        'p' to '\u0629',
        't' to '\u062A',
        'v' to '\u062B',
        'j' to '\u062C',
        'H' to '\u062D',
        'x' to '\u062E',
        'd' to '\u062F',
        '*' to '\u0630',
        'r' to '\u0631',
        'z' to '\u0632',
        's' to '\u0633',
        '$' to '\u0634',
        'S' to '\u0635',
        'D' to '\u0636',
        'T' to '\u0637',
        'Z' to '\u0638',
        'E' to '\u0639',
        'g' to '\u063A',
        '_' to '\u0640', // tatweel
        'f' to '\u0641',
        'q' to '\u0642',
        'k' to '\u0643',
        'l' to '\u0644',
        'm' to '\u0645',
        'n' to '\u0646',
        'h' to '\u0647',
        'w' to '\u0648',
        'Y' to '\u0649',
        'y' to '\u064A',
        'F' to '\u064B', // fathatan
        'N' to '\u064C', // dammatan
        'K' to '\u064D', // kasratan
        'a' to '\u064E', // fatha
        'u' to '\u064F', // damma
        'i' to '\u0650', // kasra
        '~' to '\u0651', // shadda
        'o' to '\u0652', // sukun
        '`' to '\u0670', // dagger alif
        '{' to '\u0671', // wasla
    )

    private val uni2buck: Map<Char, Char> = buck2uni.entries.associate { (k, v) -> v to k }

    fun transliterateWord(inputWord: String, direction: String): String {
        val sb = StringBuilder(inputWord.length)
        for (char in inputWord) {
            sb.append(
                if (direction == "bw2ar") buck2uni[char] ?: char
                else uni2buck[char] ?: char
            )
        }
        return sb.toString()
    }

    fun transliterateText(inputText: String, direction: String): String {
        val parts = inputText.split(" ").map { transliterateWord(it, direction) }
        return parts.joinToString(" ")
    }
}
