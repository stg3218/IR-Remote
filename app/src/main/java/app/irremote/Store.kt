package app.irremote

import app.irremote.ir.IrCode
import app.irremote.ir.Imported
import app.irremote.ir.IrFile
import app.irremote.ir.NamedCode
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * The owner's remotes and favorites, as .ir files in the app's own folder. They hold the codes themselves,
 * so they keep working when the bundled library changes, and other IR apps can read them.
 * A remote's name and room are comment lines at the top of its file. A macro is kept the same way: its buttons are its steps.
 */
class Store(private val dir: File) {
    class SavedRemote(val title: String, val room: String, val file: File, val macro: Boolean = false)
    data class Favorite(val label: String, val from: String, val button: NamedCode)

    private val remotesDir = File(dir, "remotes")
    private val favoritesFile = File(dir, "favorites.ir")
    private val parsed = ConcurrentHashMap<File, List<NamedCode>>()

    fun remotes(): List<SavedRemote> = remotesDir.listFiles().orEmpty().filter { it.name.endsWith(".ir") }.sortedBy { it.name }.map(::read)

    fun get(file: File): SavedRemote? = if (file.exists()) read(file) else null

    private fun read(f: File): SavedRemote {
        val top = f.useLines { l -> l.takeWhile { it.startsWith("# ") }.toList() }
        fun value(key: String) = top.firstOrNull { it.startsWith(key) }?.removePrefix(key)?.trim().orEmpty()
        return SavedRemote(value(TITLE), value(ROOM), f, top.any { it.startsWith(MACRO) })
    }

    fun buttons(r: SavedRemote): List<NamedCode> = parsed.getOrPut(r.file) { IrFile.parse(r.file.readText()).codes }

    fun find(title: String) = remotes().firstOrNull { it.title == title && !it.macro }

    /** Rooms in use, A to Z. */
    fun rooms(): List<String> = remotes().map { it.room }.filter { it.isNotEmpty() }.distinct().sortedBy { it.lowercase() }

    /** Saves a new remote or macro. Its name gets a number if another remote has that name. */
    fun create(title: String, buttons: List<NamedCode>, macro: Boolean = false, room: String = ""): SavedRemote {
        val next = (remotes().lastOrNull()?.file?.name?.removeSuffix(".ir")?.toIntOrNull() ?: 0) + 1
        return put(SavedRemote(freeName(title, remotes().map { it.title }), oneLine(room), File(remotesDir, "%05d.ir".format(next)), macro), buttons)
    }

    fun add(i: Imported) = create(i.title, i.codes, i.macro, i.room)

    /** Adds a button unless the remote already sends that code. */
    fun addButton(r: SavedRemote, b: NamedCode) { if (buttons(r).none { it.code == b.code }) toggleButton(r, b) }

    /** Copies every remote and macro to [folder] under its own name, and returns the copies. */
    fun backUp(folder: File): List<File> {
        val used = mutableSetOf<String>()
        return remotes().map { r ->
            val name = r.title.replace(Regex("[^\\p{L}\\p{N} ._()+&-]"), "_").trim().trimEnd('.').ifEmpty { "Remote" }
            val free = generateSequence(1) { it + 1 }.map { if (it == 1) name else "$name ($it)" }.first { used.add(it.lowercase()) }
            File(folder, "$free.ir").also { write(it, r.file.readText()) }
        }
    }

    fun remove(r: SavedRemote) { r.file.delete(); parsed.remove(r.file) }

    fun setButtons(r: SavedRemote, buttons: List<NamedCode>) = put(r, buttons)
    fun setRoom(r: SavedRemote, room: String) = put(SavedRemote(r.title, oneLine(room), r.file, r.macro), buttons(r))

    /** Favorites show which remote they came from, so they follow a new name. */
    fun rename(r: SavedRemote, title: String): SavedRemote {
        val new = freeName(title, remotes().filter { it.file != r.file }.map { it.title })
        val mine = buttons(r).map { named(r.title, it).key() }.toSet()
        val now = favorites()
        if (now.any { it.button.key() in mine }) writeFavorites(now.map { if (it.button.key() in mine) named(new, NamedCode(it.label, it.button.code, it.button.color)) else it.button })
        return put(SavedRemote(new, r.room, r.file, r.macro), buttons(r))
    }

    /** Changes one button, and the favorite made from it. */
    fun setButton(r: SavedRemote, at: Int, button: NamedCode) {
        val old = buttons(r)[at]
        val now = favorites().map { it.button }
        val star = named(r.title, old).key()
        if (now.any { it.key() == star }) writeFavorites(now.map { if (it.key() == star) named(r.title, button) else it })
        put(r, buttons(r).mapIndexed { i, b -> if (i == at) button else b })
    }

    /** Adds the button, or takes it out if the remote already sends that code. */
    fun toggleButton(r: SavedRemote, b: NamedCode) {
        val now = buttons(r)
        put(r, if (now.any { it.code == b.code }) now.filter { it.code != b.code } else now + b.copy(name = freeName(b.name, now.map { it.name })))
    }

    /** Adds a step to the end of a macro. The same code can be sent more than once. */
    fun addStep(macro: SavedRemote, from: String, b: NamedCode) = put(macro, buttons(macro) + named(from, b).copy(color = null))

    /** What a step or favorite sends, and the remote it came from. */
    fun label(b: NamedCode) = b.name.substringBeforeLast(SPLIT)
    fun from(b: NamedCode) = b.name.substringAfterLast(SPLIT, "")

    fun favorites(): List<Favorite> = if (!favoritesFile.exists()) emptyList() else IrFile.parse(favoritesFile.readText()).codes.map {
        Favorite(label(it), from(it), it)
    }

    /** Those of a remote's [buttons] that are favorites. */
    fun starred(from: String, buttons: List<NamedCode>): Set<NamedCode> {
        val now = favorites().map { it.button.key() }.toSet()
        return buttons.filter { named(from, it).key() in now }.toSet()
    }

    /** Adds the button, or takes it out if it is already a favorite. */
    fun toggleFavorite(from: String, b: NamedCode) {
        val now = favorites().map { it.button }
        val one = named(from, b)
        writeFavorites(if (now.any { it.key() == one.key() }) now.filter { it.key() != one.key() } else now + one)
    }

    fun removeFavorite(f: Favorite) = writeFavorites(favorites().map { it.button } - f.button)

    private fun NamedCode.key(): Pair<String, IrCode> = name to code
    private fun named(from: String, b: NamedCode) = NamedCode(oneLine(b.name + SPLIT + from), b.code, b.color)
    private fun writeFavorites(l: List<NamedCode>) = write(favoritesFile, IrFile.write(l))
    private fun oneLine(s: String) = s.replace('\n', ' ').trim()

    private fun freeName(wanted: String, taken: List<String>): String {
        val name = oneLine(wanted).ifEmpty { "Remote" }
        return if (name !in taken) name else generateSequence(2) { it + 1 }.map { "$name $it" }.first { it !in taken }
    }

    private fun put(r: SavedRemote, buttons: List<NamedCode>): SavedRemote {
        write(r.file, TITLE + r.title + "\n" + (if (r.room.isEmpty()) "" else ROOM + r.room + "\n") + (if (r.macro) MACRO + "yes\n" else "") + IrFile.write(buttons))
        parsed[r.file] = buttons
        return r
    }

    /** Written beside the old file first, so a crash or dead battery can't lose what was saved. */
    private fun write(f: File, text: String) {
        f.parentFile!!.mkdirs()
        val tmp = File(f.path + ".tmp")
        tmp.outputStream().use { it.write(text.toByteArray()); it.fd.sync() }
        if (!tmp.renameTo(f)) { f.delete(); check(tmp.renameTo(f)) { "Couldn't save ${f.name}" } }
    }

    private companion object { const val TITLE = "# title: "; const val ROOM = "# room: "; const val MACRO = "# macro: "; const val SPLIT = " | " }
}
