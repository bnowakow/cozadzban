// SPDX-License-Identifier: GPL-3.0-or-later

package pl.bnowakowski.cozadzban.article

import java.net.URLEncoder
import java.nio.charset.StandardCharsets

private val nameWhitespace = Regex("(?U)\\s+")
private val nameParts = Regex("""[^\s\p{Pd}'’]+""")
private val internalCapital = Regex("""\p{Lu}\p{Ll}+\p{Lu}\p{Ll}+.*""")
private val nameParticles = setOf("da", "de", "del", "della", "der", "di", "dos", "du", "la", "le", "ten", "ter", "van", "von")

internal fun String?.normalizeDzbanName(): String? {
    val name = this?.replace(nameWhitespace, " ")?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    val mixedCase = name.any(Char::isUpperCase) && name.any(Char::isLowerCase)
    return nameParts.replace(name) { match ->
        val part = match.value
        when {
            mixedCase && part in nameParticles -> part
            internalCapital.matches(part) -> part
            else -> part.lowercase().replaceFirstChar(Char::titlecaseChar)
        }
    }
}

internal fun dzbanFeedUrl(name: String): String =
    "/?dzban=${URLEncoder.encode(name, StandardCharsets.UTF_8).replace("+", "%20")}"
