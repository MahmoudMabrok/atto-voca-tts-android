package com.mabrok.attovoca

/**
 * Shared constants for the Arabic frontend.
 * Arabic chars use \u escapes (ASCII-safe source); IPA uses explicit code points.
 * SYMBOLS / SYMBOL_TO_ID are the exact model vocabulary (verified against the
 * trained model via tiny_voca_ar.text.SYMBOLS - append-only, do not reorder).
 */
object Ar {
    // IPA
    const val GL = "ˤ" // emphatic diacritic  (U+02E4)
    const val LON = "ː" // IPA long marker (U+02D0)

    // harakat
    const val FATHA = "\u064E"
    const val DAMMA = "\u064F"
    const val KASRA = "\u0650"
    const val SUKUN = "\u0652"
    const val SHADDA = "\u0651"
    const val FATHATAN = "\u064B"
    const val DAMMATAN = "\u064C"
    const val KASRATAN = "\u064D"
    const val DAGGER = "\u0670"
    const val TATWEEL = "\u0640"
    const val WASLA = "\u0671"

    val MARKS = setOf(FATHA, DAMMA, KASRA, SUKUN, SHADDA, FATHATAN, DAMMATAN, KASRATAN, DAGGER)
    val SHORT = mapOf(FATHA to "a", DAMMA to "u", KASRA to "i")
    val TANWEEN = mapOf(FATHATAN to "a", DAMMATAN to "u", KASRATAN to "i")

    // consonant chart
    val CONS: Map<String, String> = mapOf(
        "ء" to "ʔ", "أ" to "ʔ", "إ" to "ʔ", "ؤ" to "ʔ", "ئ" to "ʔ",
        "ب" to "b",
        "ت" to "t", "ث" to "θ", "ج" to "dʒ",
        "ح" to "ħ", "خ" to "x",
        "د" to "d", "ذ" to "ð", "ر" to "r",
        "ز" to "z", "س" to "s", "ش" to "ʃ",
        "ص" to "sˤ", "ض" to "dˤ", "ط" to "tˤ", "ظ" to "ðˤ",
        "ع" to "ʕ", "غ" to "ɣ",
        "ف" to "f", "ق" to "q", "ك" to "k", "ل" to "l",
        "م" to "m", "ن" to "n", "ه" to "h",
        "و" to "w", "ي" to "j", "ة" to "t",
    )

    val SUN = "تثدذرزسشصضطظلن".map { it.toString() }.toSet()
    val EMPHATIC = setOf("sˤ", "dˤ", "tˤ", "ðˤ", "q", "lˤ")
    val BACKING_BEFORE = setOf("x", "ɣ", "r")
    val CONSONANTS = listOf("b", "d", "dʒ", "dˤ", "f", "h", "j", "k", "l", "lˤ", "m", "n", "q", "r",
        "s", "sˤ", "t", "tˤ", "w", "x", "z", "ð", "ðˤ", "ħ", "ɣ", "ʃ", "ʔ", "ʕ", "θ")
    val VOWELS = listOf("a", "i", "u", "aː", "iː", "uː", "ɑ", "ɑː")
    val LONG = setOf("aː", "iː", "uː", "ɑː")
    val VOICELESS = setOf("ʔ", "t", "θ", "ħ", "x", "s", "ʃ", "sˤ", "tˤ", "f", "q", "k", "h")
    val PAUSE_PUNCT = "،,.؟?!:;؛…"

    internal val PUNCTUATION = listOf(",", ".", "?", "!", ";", ":", "…")
    val PUNCT_MAP: Map<String, String> = mapOf(
        "،" to ",", "." to ".", "؟" to "?", "?" to "?", "!" to "!", "؛" to ";", ";" to ";", ":" to ":", "…" to "…",
    )

    // words whose spelling hides a long vowel / irregular
    val LEXICON: Map<String, String> = mapOf(
        "هذا" to "haːðaː",
        "هذه" to "haːðihi",
        "هذان" to "haːðaːni",
        "هذين" to "haːðajni",
        "هؤلاء" to "haːʔulaːʔi",
        "ذلك" to "ðaːlika",
        "ذلكم" to "ðaːlikum",
        "تلك" to "tilka",
        "لكن" to "laːkin",
        "لكنه" to "laːkinnahu",
        "لكنها" to "laːkinnahaː",
        "لكنني" to "laːkinnaniː",
        "لكني" to "laːkinniː",
        "أولئك" to "ʔulaːʔika",
        "هكذا" to "haːkaðaː",
        "الله" to "ʔallˤaːh",
        "والله" to "wallˤaːhi",
        "بالله" to "billaːhi",
        "لله" to "lillaːhi",
        "الرحمن" to "ʔarraħmaːn",
        "إله" to "ʔilaːh",
        "طه" to "tˤaːhaː",
        "داود" to "daːwuːd",
        "عمرو" to "ʕamr",
        "مئة" to "miʔa",
        "مائة" to "miʔa",
    )

    // exact model vocabulary (index = token id passed to the ONNX `tokens` input)
    internal val SYMBOLS = listOf(
        "<pad>", "<bos>", "<eos>", "<sp>", "<unk>",
        ",", ".", "?", "!", ";", ":", "…",
        "b", "d", "dʒ", "dˤ", "f", "h", "j", "k", "l", "lˤ", "m", "n", "q", "r",
        "s", "sˤ", "t", "tˤ", "w", "x", "z", "ð", "ðˤ", "ħ", "ɣ", "ʃ", "ʔ", "ʕ", "θ",
        "a", "i", "u", "aː", "iː", "uː", "ɑ", "ɑː",
    )
    internal val SYMBOL_TO_ID: Map<String, Int> = SYMBOLS.withIndex().associate { it.value to it.index }
    internal val PHONE_SET = setOf(CONSONANTS, VOWELS).flatten().toSet()

    const val PAD = "<pad>"
    const val BOS = "<bos>"
    const val EOS = "<eos>"
    const val SP = "<sp>"
    const val UNK = "<unk>"
}
