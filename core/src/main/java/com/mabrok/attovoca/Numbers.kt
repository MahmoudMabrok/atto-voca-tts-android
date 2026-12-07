package com.mabrok.attovoca

/**
 * Kotlin port of tiny_voca_ar/numbers.py: read digits as MSA words before diacritization.
 * Cardinals use the masculine nominative form. Handles Western + Arabic-Indic digits,
 * thousands separators, decimals (فاصلة), percent (في المائة), leading minus (سالب).
 */
object Numbers {

    val ONES = listOf("صفر", "واحد", "اثنان", "ثلاثة", "أربعة", "خمسة", "ستة", "سبعة", "ثمانية", "تسعة")
    val TEENS = listOf("عشرة", "أحد عشر", "اثنا عشر", "ثلاثة عشر", "أربعة عشر", "خمسة عشر",
        "ستة عشر", "سبعة عشر", "ثمانية عشر", "تسعة عشر")
    val TENS = listOf("", "", "عشرون", "ثلاثون", "أربعون", "خمسون", "ستون", "سبعون", "ثمانون", "تسعون")
    val HUNDREDS = listOf("", "مائة", "مئتان", "ثلاثمائة", "أربعمائة", "خمسمائة", "ستمائة",
        "سبعمائة", "ثمانمائة", "تسعمائة")

    // (value, singular, dual, plural-for-3..10)
    private data class Scale(val value: Long, val one: String, val two: String, val few: String)
    private val SCALES = listOf(
        Scale(1_000_000_000L, "مليار", "ملياران", "مليارات"),
        Scale(1_000_000L, "مليون", "مليونان", "ملايين"),
        Scale(1000L, "ألف", "ألفان", "آلاف"),
    )

    private val numberRe =
        Regex("(-?)(\\d{1,3}(?:[,\\u066C]\\d{3})+|\\d+)(?:[.\\u066B](\\d+))?([ \\t]*[%\u066A])?")

    private fun below1000(n: Int): String {
        val parts = ArrayList<String>()
        val h = n / 100
        val rest = n % 100
        if (h != 0) parts.add(HUNDREDS[h])
        if (rest != 0) {
            when {
                rest < 10 -> parts.add(ONES[rest])
                rest < 20 -> parts.add(TEENS[rest - 10])
                else -> {
                    val t = rest / 10
                    val o = rest % 10
                    parts.add(if (o != 0) "${ONES[o]} و${TENS[t]}" else TENS[t])
                }
            }
        }
        return parts.joinToString(" و")
    }

    private fun numberWords(n: Long): String {
        if (n == 0L) return ONES[0]
        if (n >= 1_000_000_000_000L) return n.toString().map { ONES[it.digitToInt()] }.joinToString(" ")
        val parts = ArrayList<String>()
        var rem = n
        for (sc in SCALES) {
            val k = rem / sc.value
            rem = rem % sc.value
            if (k == 0L) continue
            parts.add(when {
                k == 1L -> sc.one
                k == 2L -> sc.two
                k <= 10L -> "${below1000(k.toInt())} ${sc.few}"
                else -> "${below1000(k.toInt())} ${sc.one}"
            })
        }
        if (rem != 0L) parts.add(below1000(rem.toInt()))
        return parts.joinToString(" و")
    }

    private val indic = mapOf<Char, Char>(
        '٠' to '0', '١' to '1', '٢' to '2', '٣' to '3', '٤' to '4', '٥' to '5', '٦' to '6',
        '٧' to '7', '٨' to '8', '٩' to '9',
        '۰' to '0', '۱' to '1', '۲' to '2', '۳' to '3', '۴' to '4', '۵' to '5', '۶' to '6',
        '۷' to '7', '۸' to '8', '۹' to '9',
    )

    fun expandNumbers(text: String): String {
        val translated = text.map { indic[it] ?: it }.joinToString("")
            .replace(Regex("[ \\t]+"), " ")
        return numberRe.replace(translated) { m ->
            val sign = m.groupValues[1]
            val whole = m.groupValues[2]
            val frac = m.groupValues[3]
            val pct = m.groupValues[4]
            var out = numberWords(whole.replace(Regex("[,\u066C]"), "").toLong())
            if (frac.isNotEmpty()) {
                out += if (frac.startsWith("0"))
                    " فاصلة ${frac.map { ONES[it.digitToInt()] }.joinToString(" ")}"
                else
                    " فاصلة ${numberWords(frac.toLong())}"
            }
            if (sign.isNotEmpty()) out = "سالب $out"
            if (pct.isNotEmpty()) out += " في المائة"
            " $out "
        }.trim()
    }
}
