package app.irremote.ir

/** What a file or pasted text holds. [loose] means bare codes, not a remote from an .ir file. */
class Imported(val title: String, val room: String, val macro: Boolean, val codes: List<NamedCode>, val skipped: Int, val loose: Boolean)

/**
 * Reads .ir files and plain text. Text can be one Pronto or raw code, which may run over several lines;
 * lines of "name: code"; or one Pronto code per line.
 */
object CodeReader {
    const val MAX_BYTES = 2_000_000
    private val NAMED = Regex("^(.*?[^\\s:=])\\s*[:=]\\s*([-+0-9A-Fa-f][-+0-9A-Fa-f\\s,;]*)$")

    fun read(bytes: ByteArray, name: String): Imported {
        require(bytes.size <= MAX_BYTES) { "That file is too big to be a remote." }
        fun starts(a: Int, b: Int) = bytes.size > 1 && bytes[0] == a.toByte() && bytes[1] == b.toByte()
        val charset = if (starts(0xFF, 0xFE) || starts(0xFE, 0xFF)) Charsets.UTF_16 else Charsets.UTF_8 // Notepad can save either
        return read(String(bytes, charset), name)
    }

    /** Throws IllegalArgumentException with a message to show when there is no code in [text]. */
    fun read(text: String, name: String): Imported {
        val lines = text.removePrefix("\uFEFF").lines().map { it.trim() }.filter { it.isNotEmpty() }
        require(lines.isNotEmpty()) { "There's nothing in it." }
        if (lines.any { it.startsWith("Filetype:", true) } || lines.any { it.startsWith("name:", true) } && lines.any { it.startsWith("type:", true) }) {
            val r = IrFile.parse(text.removePrefix("\uFEFF"))
            require(r.codes.isNotEmpty()) { if (r.skipped > 0) "It only has codes of kinds this app doesn't know." else "There are no codes in it." }
            fun top(key: String) = lines.takeWhile { !it.startsWith("name:", true) }.firstOrNull { it.startsWith(key) }?.removePrefix(key)?.trim().orEmpty()
            return Imported(top("# title:").let { if (it.isEmpty()) fromFile(name) else clean(it) }, clean(top("# room:")), top("# macro:") == "yes", r.codes, r.skipped, false)
        }
        val codes = lines.filter { !it.startsWith("#") }
        require(codes.isNotEmpty()) { "There are no codes in it." }
        val named = codes.map { NAMED.matchEntire(it) }
        val found = when {
            named.any { it != null } -> named.map { m -> m?.let { one(it.groupValues[1], it.groupValues[2]) } }
            codes.size > 1 && codes.all { it.startsWith("0000") && one("", it) != null } -> codes.mapIndexed { i, c -> one("Code ${i + 1}", c) }
            else -> {
                val whole = codes.joinToString(" ")
                require(whole.first() in "+-0123456789") { "There's no remote code in it that this app can read." }
                listOf(NamedCode("Button", CodeText.parse(whole, Protocol.RAW.carrierHz)))
            }
        }
        val good = found.filterNotNull()
        require(good.isNotEmpty()) { "None of the codes in it could be read." }
        return Imported(fromFile(name), "", false, good, found.size - good.size, true)
    }

    private fun one(name: String, code: String) = runCatching { NamedCode(clean(name), CodeText.parse(code, Protocol.RAW.carrierHz)) }.getOrNull()

    private fun fromFile(name: String) = clean(name.replace('_', ' '))

    /** " | " splits a favorite's label from its remote, so names can't have it. */
    private fun clean(s: String) = s.replace('|', '-').replace(Regex("\\s+"), " ").trim().take(60)
}
