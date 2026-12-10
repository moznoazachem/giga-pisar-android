package ru.gigapisar.text

/**
 * Long dashes leave a take. GigaAM v3 never writes them, v4 does; the rule is the same on every
 * platform. A dash between words becomes a comma, a dash next to other punctuation or at an edge
 * of the text just goes, "5—10" becomes "5-10".
 */
object Dashes {
    private val rules =
        listOf(
            Regex("""(?<=\d)[—–](?=\d)""") to "-",
            Regex("""^\s*[—–]\s*""") to "",
            Regex("""\s*[—–]\s*$""") to "",
            Regex("""(?<=[,.!?…:;])\s*[—–]\s*""") to " ",
            Regex("""\s*[—–]\s*""") to ", ",
        )

    fun removed(text: String): String {
        if ('—' !in text && '–' !in text) return text
        return rules.fold(text) { out, (rule, with) -> rule.replace(out, with) }
    }
}
