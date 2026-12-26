package io.github.romanvrable.localskydive.agent

/**
 * How well an on-screen label names [wanted]: 0 not at all, higher is better. Only the label as a
 * whole or its start counts, never a word somewhere inside a message.
 */
internal fun labelScore(label: String, wanted: String): Int {
    val target = normalized(wanted)
    if (target.isEmpty()) return 0
    val text = normalized(label)
    if (text == target) return 3
    // A phone number matches however it is formatted.
    val digits = wanted.filter(Char::isDigit)
    if (digits.length >= 5 && wanted.none(Char::isLetter)) {
        return if (label.none(Char::isLetter) && label.filter(Char::isDigit).endsWith(digits)) 2 else 0
    }
    return if (text.startsWith("$target ")) 1 else 0
}

private fun normalized(value: String) = value.lowercase()
    .replace("&", " and ")
    .replace(Regex("""(?<!\p{L})und(?!\p{L})"""), "and")
    .replace(Regex("""[^\p{L}\p{N}]+"""), " ")
    .trim()
