package com.ssingaram.radiotuner.core

import java.net.URI

object Logos {
    /** Icons a web page offers, best first, followed by the two places sites keep them by convention. */
    fun fromPage(html: String, base: String): List<String> {
        fun attr(tag: String, name: String) = Regex("(?i)\\b$name\\s*=\\s*(?:\"([^\"]*)\"|'([^']*)'|([^\\s>]+))").find(tag)
            ?.let { m -> m.groupValues.drop(1).firstOrNull { it.isNotEmpty() } }
        val found = Regex("(?is)<link\\b[^>]*>").findAll(html).mapNotNull { m ->
            val rel = attr(m.value, "rel")?.lowercase().orEmpty()
            val href = attr(m.value, "href")?.replace("&amp;", "&") ?: return@mapNotNull null
            if ("icon" !in rel || "mask" in rel) return@mapNotNull null
            val size = Regex("(\\d+)x\\d+").findAll(attr(m.value, "sizes").orEmpty()).maxOfOrNull { it.groupValues[1].toInt() }
                ?: if ("apple" in rel) 180 else if (href.substringBefore('?').endsWith(".svg", true)) 128 else 32
            size to href
        }.sortedByDescending { it.first }.map { it.second }.take(4).toList()
        return (found + "/apple-touch-icon.png" + "/favicon.ico").mapNotNull { resolve(base, it) }.distinct()
    }

    private fun resolve(base: String, href: String): String? =
        runCatching { URI(base).resolve(href.trim().replace(" ", "%20")).toString() }.getOrNull()?.takeIf { it.startsWith("http") }

    /** Short text for a drawn logo: the frequency when the name has one, otherwise up to three letters. */
    fun letters(name: String): String {
        Regex("(?<!\\d)(\\d{2,3}[.,]\\d)(?!\\d)").find(name)?.let { return it.value.replace(',', '.') }
        // "Gold 905" and "Kiss92" are frequencies too, written without the point.
        Regex("(?<!\\d)(\\d{2,4})(?!\\d)").findAll(name).map { it.value.toInt() }.forEach {
            if (it in 875..1080) return "${it / 10}.${it % 10}"
            if (it in 87..108) return "$it"
        }
        val words = name.split(Regex("[^\\p{L}\\p{N}]+")).filter { it.isNotEmpty() }
        val main = words.filter { it.lowercase() !in setOf("radio", "fm", "the", "am", "live", "music", "station", "of", "and") }.ifEmpty { words }
        return when {
            main.isEmpty() -> "FM"
            main[0].length <= 3 -> main[0].uppercase()
            main.size == 1 -> main[0].take(2).uppercase()
            else -> main.take(3).joinToString("") { it.take(1) }.uppercase()
        }
    }
}
