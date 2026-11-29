// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 https://bnowakowski.pl

package pl.bnowakowski.cozadzban.facebookimport

private val dzbanAssignment = Regex("""(?<![\p{L}\p{N}_/?=&])dzban=""", RegexOption.IGNORE_CASE)

internal fun parseFacebookDzbanName(text: String): String? {
    for (line in text.lineSequence()) {
        val assignments = dzbanAssignment.findAll(line).toList()
        for ((index, assignment) in assignments.withIndex()) {
            val start = assignment.range.last + 1
            val end = assignments.getOrNull(index + 1)?.range?.first ?: line.length
            val remainder = line.substring(start, end).trim()
            val value = when (remainder.firstOrNull()) {
                '"' -> quotedName(remainder, '"')
                '“', '„' -> quotedName(remainder, '”')
                '”' -> null
                else -> remainder
            }
            value?.trim()?.takeIf { it.isNotEmpty() }?.let { return it }
        }
    }
    return null
}

private fun quotedName(text: String, closingQuote: Char): String? {
    val end = text.indexOf(closingQuote, startIndex = 1)
    return if (end > 1) text.substring(1, end) else null
}
