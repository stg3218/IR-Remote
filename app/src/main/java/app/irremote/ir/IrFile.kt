package app.irremote.ir

/** [color] is the name of a button color, or null for the plain one. [wait] is for a macro's step: seconds before the next one. */
data class NamedCode(val name: String, val code: IrCode, val color: String? = null, val wait: Int? = null)

/** Reads and writes Flipper Zero .ir files, the format the big open code libraries use. */
object IrFile {
    class Result(val codes: List<NamedCode>, val skipped: Int)

    fun parse(text: String): Result {
        val out = mutableListOf<NamedCode>()
        var skipped = 0
        var fields = mutableMapOf<String, String>()
        val notes = mutableMapOf<String, String>() // comments that belong to the next button
        fun flush() {
            val name = fields["name"]
            if (name != null) {
                val code = runCatching { toCode(fields) }.getOrNull()
                if (code != null) out.add(NamedCode(name, code, fields[COLOR], fields[WAIT]?.toIntOrNull())) else skipped++
            }
            fields = mutableMapOf()
        }
        for (line in text.lineSequence()) {
            val t = line.trim()
            for (key in listOf(COLOR, WAIT)) if (t.startsWith(key)) notes[key] = t.removePrefix(key).trim()
            if (t.isEmpty() || t.startsWith("#")) continue
            val i = t.indexOf(':')
            if (i < 0) continue
            val key = t.substring(0, i).trim().lowercase()
            if (key == "name") { flush(); fields.putAll(notes); notes.clear() }
            fields[key] = t.substring(i + 1).trim()
        }
        flush()
        return Result(out, skipped)
    }

    private const val COLOR = "# color:"
    private const val WAIT = "# wait:"

    private fun toCode(f: Map<String, String>): IrCode? = when (f["type"]) {
        "parsed" -> Protocol.find(f.getValue("protocol"))?.takeIf { it != Protocol.RAW }?.let {
            IrCode(it, littleEndian(f.getValue("address")), littleEndian(f.getValue("command")), f["frequency"]?.toInt() ?: 0)
        }
        "raw" -> IrCode(
            Protocol.RAW,
            carrierHz = f.getValue("frequency").toInt(),
            raw = f.getValue("data").split(Regex("\\s+")).map { it.toInt() }.also { d -> require(d.size >= 3 && d.all { it > 0 } && d.take(3).all { it < 1_000_000 }) }, // some recordings are junk
        )
        else -> null
    }

    private fun littleEndian(hex: String) =
        hex.split(Regex("\\s+")).foldIndexed(0L) { i, acc, b -> acc or (b.toLong(16) shl (8 * i)) }

    private fun bytes(v: Long) = (0..3).joinToString(" ") { "%02X".format((v shr (8 * it)) and 0xFF) }

    fun write(codes: List<NamedCode>): String = buildString {
        append("Filetype: IR signals file\nVersion: 1\n")
        for ((name, c, color, wait) in codes) {
            append("#\n")
            if (color != null) append("$COLOR $color\n")
            if (wait != null) append("$WAIT $wait\n")
            append("name: ").append(name.replace('\n', ' ')).append('\n')
            if (c.protocol == Protocol.RAW) {
                append("type: raw\nfrequency: ${c.effectiveCarrier}\nduty_cycle: 0.330000\ndata: ${c.raw.joinToString(" ")}\n")
            } else {
                append("type: parsed\nprotocol: ${c.protocol.label}\n")
                if (c.carrierHz > 0) append("frequency: ${c.carrierHz}\n")
                append("address: ${bytes(c.address)}\ncommand: ${bytes(c.command)}\n")
            }
        }
    }
}
