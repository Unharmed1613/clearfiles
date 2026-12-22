package eu.clearfiles.app.core

/** Longest file name Android's storage accepts, in UTF-8 bytes. */
private const val MAX_NAME_BYTES = 255
private const val FORBIDDEN = "\"*/:<>?\\|\u007f"

/** Up to three digits, so that a year in brackets is not counted up. */
private val COUNTER = Regex("""^(.+) \((\d{1,3})\)$""", RegexOption.DOT_MATCHES_ALL)

enum class NameProblem { EMPTY, RESERVED, INVALID_CHARACTER, TOO_LONG }

fun checkName(name: String): NameProblem? = when {
    name.isEmpty() -> NameProblem.EMPTY
    name == "." || name == ".." -> NameProblem.RESERVED
    name.any { it < ' ' || it in FORBIDDEN } -> NameProblem.INVALID_CHARACTER
    name.byteCount() > MAX_NAME_BYTES -> NameProblem.TOO_LONG
    else -> null
}

/** [name] itself if it is free, else with the first free number: "photo (1).jpg". */
fun freeName(name: String, isDirectory: Boolean, taken: (String) -> Boolean): String {
    if (!taken(name)) return name
    val dot = if (isDirectory) -1 else extensionStart(name)
    val extension = if (dot > 0) name.substring(dot) else ""
    val stem = name.removeSuffix(extension)
    val counted = COUNTER.matchEntire(stem)
    val base = counted?.groupValues?.get(1) ?: stem
    var number = counted?.groupValues?.get(2)?.toInt() ?: 0
    while (true) {
        number++
        val suffix = " ($number)$extension"
        val candidate = base.takeBytes(MAX_NAME_BYTES - suffix.byteCount()) + suffix
        if (!taken(candidate)) return candidate
    }
}

/** Position of the dot before the extension, or -1. A leading dot marks a hidden file, not an extension. */
fun extensionStart(name: String): Int {
    val dot = name.lastIndexOf('.')
    // An "extension" that leaves no room for a name is part of the name.
    return if (dot > 0 && name.length - dot <= 100) dot else -1
}

private fun String.byteCount() = toByteArray().size

private fun String.takeBytes(limit: Int): String {
    var end = length
    while (substring(0, end).byteCount() > limit) end = offsetByCodePoints(end, -1)
    return substring(0, end)
}
