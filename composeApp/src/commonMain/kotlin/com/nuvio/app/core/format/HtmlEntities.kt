package com.nuvio.app.core.format

/** Decodes HTML character references in display text. Single pass; unknown or malformed references are kept as-is. */
fun String.decodeHtmlEntities(): String {
    var ampersand = indexOf('&')
    if (ampersand < 0) return this

    var builder: StringBuilder? = null
    var copiedUntil = 0
    while (ampersand >= 0) {
        val semicolon = referenceEnd(ampersand)
        val decoded = if (semicolon > ampersand + 1) {
            decodeReference(substring(ampersand + 1, semicolon))
        } else {
            null
        }
        if (decoded == null) {
            ampersand = indexOf('&', ampersand + 1)
            continue
        }
        if (builder == null) builder = StringBuilder(length)
        builder.appendRange(this, copiedUntil, ampersand)
        builder.append(decoded)
        copiedUntil = semicolon + 1
        ampersand = indexOf('&', copiedUntil)
    }

    val out = builder ?: return this
    out.appendRange(this, copiedUntil, length)
    return out.toString()
}

private const val MAX_REFERENCE_NAME_LENGTH = 32
private const val MAX_DECIMAL_DIGITS = 7
private const val MAX_HEX_DIGITS = 6
private const val MAX_CODE_POINT = 0x10FFFF

/** Index of the `;` closing the reference that starts at [ampersand], or -1 if there is none nearby. */
private fun String.referenceEnd(ampersand: Int): Int {
    val limit = minOf(length, ampersand + 2 + MAX_REFERENCE_NAME_LENGTH)
    for (index in ampersand + 1 until limit) {
        val char = this[index]
        when {
            char == ';' -> return index
            char == '#' && index == ampersand + 1 -> Unit
            char in 'a'..'z' || char in 'A'..'Z' || char in '0'..'9' -> Unit
            else -> return -1
        }
    }
    return -1
}

/** Decodes the text between `&` and `;`, or returns null if it is not a known reference. */
private fun decodeReference(body: String): String? {
    if (body[0] != '#') return NAMED_ENTITIES[body]

    val hex = body.length > 1 && (body[1] == 'x' || body[1] == 'X')
    val digitsStart = if (hex) 2 else 1
    val digitCount = body.length - digitsStart
    val radix = if (hex) 16 else 10
    val maxDigits = if (hex) MAX_HEX_DIGITS else MAX_DECIMAL_DIGITS
    if (digitCount <= 0 || digitCount > maxDigits) return null

    var codePoint = 0
    for (index in digitsStart until body.length) {
        val digit = body[index].digitToIntOrNull(radix) ?: return null
        codePoint = codePoint * radix + digit
    }
    if (codePoint < 1 || codePoint > MAX_CODE_POINT || codePoint in 0xD800..0xDFFF) return null

    return if (codePoint < 0x10000) {
        Char(codePoint).toString()
    } else {
        val offset = codePoint - 0x10000
        charArrayOf(
            Char(0xD800 + (offset shr 10)),
            Char(0xDC00 + (offset and 0x3FF)),
        ).concatToString()
    }
}

private val NAMED_ENTITIES: Map<String, String> = mapOf(
    "amp" to "&",
    "lt" to "<",
    "gt" to ">",
    "quot" to "\"",
    "apos" to "'",
    // A regular space, so initials and de-duplication treat it like any other space.
    "nbsp" to " ",
    "ndash" to "–",
    "mdash" to "—",
    "hellip" to "…",
    "lsquo" to "‘",
    "rsquo" to "’",
    "ldquo" to "“",
    "rdquo" to "”",
    "laquo" to "«",
    "raquo" to "»",
    "middot" to "·",
    "bull" to "•",
    "copy" to "©",
    "reg" to "®",
    "trade" to "™",
    "deg" to "°",
    "eacute" to "é",
    "Eacute" to "É",
    "egrave" to "è",
    "Egrave" to "È",
    "aacute" to "á",
    "Aacute" to "Á",
    "agrave" to "à",
    "Agrave" to "À",
    "iacute" to "í",
    "Iacute" to "Í",
    "oacute" to "ó",
    "Oacute" to "Ó",
    "uacute" to "ú",
    "Uacute" to "Ú",
    "ntilde" to "ñ",
    "Ntilde" to "Ñ",
    "ccedil" to "ç",
    "Ccedil" to "Ç",
    "ouml" to "ö",
    "Ouml" to "Ö",
    "uuml" to "ü",
    "Uuml" to "Ü",
    "auml" to "ä",
    "Auml" to "Ä",
)
