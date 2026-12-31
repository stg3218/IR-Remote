package app.irremote

import app.irremote.ir.IrCode
import app.irremote.ir.IrFile
import app.irremote.ir.NamedCode
import java.io.InputStream

class Remote(val id: Int, val category: String, val brand: String, val model: String) {
    /** Model names often repeat the brand. */
    val title get() = if (model.startsWith(brand, ignoreCase = true)) model else "$brand $model"
}

/** A power code to try, and the library remotes that use it. */
class PowerCode(val code: IrCode, val remoteIds: List<Int>)

/**
 * One choice on the first screen; it can cover several of the library's categories.
 * [cousins] are remotes for other kinds of device whose codes are worth trying after the real ones.
 */
class DeviceType(val label: String, val categories: List<String>, val cousins: (Remote) -> Boolean = { false }) {
    fun covers(r: Remote) = r.category in categories || cousins(r)
}

/** The bundled code library. [open] opens a path under assets/lib. Slow calls: keep off the main thread. */
class Library(private val open: (String) -> InputStream) {
    val remotes: List<Remote> by lazy {
        text("index.tsv").lineSequence().map { it.split('\t') }.filter { it.size >= 4 }
            .map { Remote(it[0].toInt(), it[1], it[2].ifBlank { "Other" }, it[3]) }.toList()
    }
    private val byId by lazy { remotes.associateBy { it.id } }

    fun remote(id: Int) = byId[id]

    val types: List<DeviceType> by lazy {
        val present = remotes.map { it.category }.distinct()
        val boards = present.filter { it in BOARDS }
        val single = present.filter { it !in BOARDS }.map { DeviceType(it, listOf(it)) }
        val all = if (boards.isEmpty()) single else single + DeviceType(BOARDS_LABEL, boards) { it.category in BOARD_COUSINS && it.brand.lowercase() in BOARD_MAKERS }
        all.sortedWith(compareBy({ t -> FIRST.indexOf(t.label).let { if (it < 0) FIRST.size else it } }, { it.label.lowercase() }))
    }

    fun brands(type: DeviceType): List<String> = remotes.filter { type.covers(it) }
        .groupBy { it.brand.lowercase() }.values.map { it.first().brand }.sortedBy { it.lowercase() }

    /** Distinct power codes: codes for this type before its cousins', then the most widely used first. */
    fun powerCodes(type: DeviceType, brand: String?): List<PowerCode> = (type.categories + remotes.filter(type.cousins).map { it.category }).distinct()
        .flatMap { c -> runCatching { IrFile.parse(text("power/$c.ir")).codes }.getOrDefault(emptyList()) }
        .groupBy { it.code }
        .map { (code, same) ->
            PowerCode(code, same.flatMap { n -> n.name.split(',').mapNotNull { it.trim().toIntOrNull() } }
                .distinct().filter { id -> remote(id)?.let { type.covers(it) && (brand == null || it.brand.equals(brand, ignoreCase = true)) } ?: false }
                .sortedBy { remote(it)?.category !in type.categories })
        }
        .filter { it.remoteIds.isNotEmpty() }
        .sortedWith(compareBy({ remote(it.remoteIds[0])?.category !in type.categories }, { -it.remoteIds.size }))

    /** A remote's buttons, the most used ones first. */
    fun buttons(id: Int): List<NamedCode> = IrFile.parse(text("$id.ir")).codes
        .map { NamedCode(label(it.name), it.code) }
        .withIndex().sortedWith(compareBy({ rank(it.value.name) }, { it.index })).map { it.value }

    private fun text(path: String) = open(path).bufferedReader().use { it.readText() }

    companion object {
        const val BOARDS_LABEL = "Display boards"
        private val BOARDS = setOf("Digital Signs", "Touchscreen Displays", "Whiteboards", "Monitors")
        private val BOARD_COUSINS = setOf("TVs", "Projectors")
        /** Makers of commercial displays or interactive boards that also have TVs or projectors in the library. */
        private val BOARD_MAKERS = setOf("samsung", "lg", "sony", "panasonic", "sharp", "nec", "hitachi", "hisense", "tcl", "philips", "benq",
            "viewsonic", "epson", "infocus", "promethean", "smart", "planar", "optoma", "toshiba", "vizio", "dell", "acer", "sunbrite", "pdi",
            "westinghouse", "haier", "maxell", "vivitek", "sakawa")
        private val FIRST = listOf("TVs", BOARDS_LABEL, "Projectors", "Soundbars", "Audio and Video Receivers", "Cable Boxes", "Streaming Devices")
        private val UP = Regex("vol(ume)?\\s*(up|\\+|p)", RegexOption.IGNORE_CASE)
        private val DOWN = Regex("vol(ume)?\\s*(dn|down|dwn|-|n)", RegexOption.IGNORE_CASE)
        private val COMMON = listOf(
            Regex("power|on ?/ ?off|pwr", RegexOption.IGNORE_CASE), UP, DOWN, Regex("mute", RegexOption.IGNORE_CASE),
            Regex("(source|input).*", RegexOption.IGNORE_CASE), Regex("ch(annel)?\\s*(up|\\+|next)", RegexOption.IGNORE_CASE),
            Regex("ch(annel)?\\s*(dn|down|-|prev)", RegexOption.IGNORE_CASE), Regex("menu|home", RegexOption.IGNORE_CASE),
            Regex("up", RegexOption.IGNORE_CASE), Regex("down", RegexOption.IGNORE_CASE), Regex("left", RegexOption.IGNORE_CASE),
            Regex("right", RegexOption.IGNORE_CASE), Regex("ok|enter|select", RegexOption.IGNORE_CASE), Regex("back|return|exit", RegexOption.IGNORE_CASE),
        )

        fun label(name: String) = name.replace('_', ' ').trim().ifEmpty { "Button" }
        private fun rank(label: String) = COMMON.indexOfFirst { it.matches(label) }.let { if (it < 0) COMMON.size else it }
        fun isVolumeUp(label: String) = UP.matches(label)
        fun isVolumeDown(label: String) = DOWN.matches(label)

        /** Splits a sorted list into at most [groups] runs by first letter, so a long list needs few taps. */
        fun letterGroups(names: List<String>, groups: Int = 8): List<Pair<String, List<String>>> {
            val byLetter = names.groupBy { n -> n.first().uppercaseChar().let { if (it in 'A'..'Z') it else '#' } }.toSortedMap().toList()
            val out = mutableListOf<Pair<String, List<String>>>()
            var from = 0
            var left = names.size
            while (from < byLetter.size) {
                val target = left.toDouble() / (groups - out.size)
                var to = from
                val run = byLetter[to++].second.toMutableList()
                while (to < byLetter.size && (out.size == groups - 1 || run.size + byLetter[to].second.size / 2.0 <= target)) run += byLetter[to++].second
                val a = byLetter[from].first; val b = byLetter[to - 1].first
                out.add((if (a == b) "$a" else "$a – $b") to run)
                left -= run.size
                from = to
            }
            return out
        }
    }
}
