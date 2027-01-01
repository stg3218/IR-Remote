package app.irremote

import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import app.irremote.ir.Blaster
import app.irremote.ir.NamedCode
import java.io.File
import java.util.concurrent.Executors

/** Every screen is a [Screen] on a stack. No scrolling and no small targets: the target phone's touchscreen is poor. */
class MainActivity : Activity() {
    private class Screen(
        var title: String,
        /** Volume keys: +1 for up, -1 for down. Returns false to let the phone have them. */
        val volume: (Int) -> Boolean = { false },
        val leave: () -> Unit = {},
        /** Set on a saved remote's own screen, to come back to it after editing. */
        val remote: File? = null,
        val body: (LinearLayout) -> Unit,
    )

    private lateinit var blaster: Blaster
    private val library by lazy { Library { assets.open("lib/$it") } }
    private val store by lazy { Store(filesDir) }
    private val settings by lazy { Settings(getSharedPreferences("settings", MODE_PRIVATE)) }
    private val loader = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    private val stack = ArrayList<Screen>()
    private var macroRunning = false
    private var irStatus: String? = "Getting the IR blaster ready…"

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        applySettings()
        blaster = Blaster(this)
        push(home())
        prepareIr(6)
    }

    /** As the home screen the app can start before root is ready, so a failure is tried again. */
    private fun prepareIr(tries: Int): Unit = blaster.prepare { error ->
        val changed = error != irStatus
        irStatus = error
        if (changed && stack.size == 1) render()
        if (error != null && tries > 0) main.postDelayed({ prepareIr(tries - 1) }, 5000)
    }

    /** The Home key, when this app is the home screen. */
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (intent.hasCategory(Intent.CATEGORY_HOME) && stack.size > 1) goHome()
    }

    private fun isHomeScreen() = packageManager.resolveActivity(
        Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME), PackageManager.MATCH_DEFAULT_ONLY,
    )?.activityInfo?.packageName == packageName

    override fun onDestroy() {
        stack.lastOrNull()?.leave?.invoke()
        main.removeCallbacksAndMessages(null)
        loader.shutdown()
        blaster.close()
        super.onDestroy()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (stack.size > 1) pop() else if (!isHomeScreen()) @Suppress("DEPRECATION") super.onBackPressed()
    }

    override fun onKeyDown(code: Int, e: KeyEvent): Boolean {
        val way = when (code) { KeyEvent.KEYCODE_VOLUME_UP -> 1; KeyEvent.KEYCODE_VOLUME_DOWN -> -1; else -> 0 }
        if (way != 0 && settings.volumeKeys && (e.repeatCount > 0 || stack.last().volume(way))) return true
        return super.onKeyDown(code, e)
    }

    override fun onKeyUp(code: Int, e: KeyEvent) =
        if (settings.volumeKeys && (code == KeyEvent.KEYCODE_VOLUME_UP || code == KeyEvent.KEYCODE_VOLUME_DOWN)) true else super.onKeyUp(code, e)

    private fun applySettings() {
        vibrateOnTap = settings.vibrate
        keepScreenOn()
    }

    /** Not on the first screen: as the home screen, that would stop the phone from ever sleeping. */
    private fun keepScreenOn() {
        val on = WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
        if (macroRunning || settings.keepScreenOn && stack.size > 1) window.addFlags(on) else window.clearFlags(on)
    }

    // ---- navigation

    private fun push(s: Screen) { stack.lastOrNull()?.leave?.invoke(); stack.add(s); render() }
    private fun pop() { stack.removeAt(stack.size - 1).leave(); render() }
    private fun goHome() { stack.last().leave(); while (stack.size > 1) stack.removeAt(stack.size - 1); render() }

    private fun back(to: Int) { while (stack.size > to) stack.removeAt(stack.size - 1).leave(); render() }
    /** Back to the saved remote being edited. */
    private fun backTo(remote: File) = back(maxOf(1, stack.indexOfLast { it.remote == remote } + 1))
    private val rows get() = if (settings.hugeButtons) 2 else 4

    private fun render() {
        val s = stack.last()
        keepScreenOn()
        val body = column().also(s.body) // first, as it may set the title
        setContentView(column().apply {
            fitsSystemWindows = true
            setBackgroundColor(INK)
            fixed(row().apply {
                if (stack.size > 1) addView(big("Back", size = 20f) { pop() }, LinearLayout.LayoutParams(dp(104), dp(72)))
                fill(text(s.title, 22f).apply { maxLines = 2 })
            }, dp(72))
            fill(body)
        })
    }

    /** Runs [work] off the main thread, then [then] if the same screen is still showing. */
    private fun <T> load(work: () -> T, then: (T) -> Unit) {
        val from = stack.last()
        loader.execute { val r = work(); main.post { if (stack.lastOrNull() === from) then(r) } }
    }

    private class Item(val label: String, val small: String? = null, val color: Int = SURFACE, val tap: () -> Unit)

    /** A grid of big buttons with page buttons instead of scrolling. */
    private fun grid(into: LinearLayout, items: List<Item>, columns: Int, rows: Int, wanted: Int, turn: (Int) -> Unit) {
        val per = columns * rows
        val pages = maxOf(1, (items.size + per - 1) / per)
        val page = wanted.coerceIn(0, pages - 1) // the last page can empty while editing
        val shown = items.drop(page * per).take(per)
        for (r in 0 until rows) into.fill(row().apply {
            for (c in 0 until columns) fill(shown.getOrNull(r * columns + c)?.let { big(it.label, it.color, if (columns > 1) 22f else 24f, it.small, tap = it.tap) } ?: View(this@MainActivity))
        })
        if (pages > 1) into.fixed(row().apply {
            fill(big("Previous", size = 20f, enabled = page > 0) { turn(page - 1) }, 2f)
            fill(text("${page + 1} of $pages", 20f), 1.2f)
            fill(big("Next", size = 20f, enabled = page < pages - 1) { turn(page + 1) }, 2f)
        }, dp(88))
    }

    private fun list(title: String, items: List<Item>, columns: Int = 1, rows: Int = 5): Screen {
        var page = 0
        val pages = maxOf(1, (items.size + columns * rows - 1) / (columns * rows))
        fun turn(to: Int) { if (to in 0 until pages) { page = to; render() } }
        return Screen(title, volume = { turn(page - it); true }) { grid(it, items, columns, rows, page, ::turn) }
    }

    // ---- screens

    private fun home(): Screen {
        var page = 0
        return Screen("IR Remote") { b ->
            irStatus?.let { b.fixed(text(it, 18f, MUTED), dp(96)) }
            val all = store.remotes()
            val items = store.rooms().map { room -> Item(room, contents(all.filter { it.room == room }), ROOM) { push(room(room)) } } +
                all.filter { it.room.isEmpty() }.map(::item)
            if (items.isEmpty()) b.fill(text("Find a device and save it,\nor make your own remote.", 22f, MUTED), 3f)
            else b.fill(column().apply { grid(this, items, 1, 3, page) { page = it; render() } }, 3f)
            b.fill(row().apply {
                fill(big("★ Favorites", GREEN) { push(favorites()) })
                fill(big("Settings") { push(settingsScreen()) })
            })
            b.fill(row().apply {
                fill(big("Find a device", ACCENT) { chooseType(::openRemote) })
                fill(big("Make new", small = "Remote or macro") { push(makeNew()) })
            })
        }
    }

    private fun item(r: Store.SavedRemote) = if (r.macro) Item(r.title, "Macro", MACRO) { openSaved(r) } else Item(r.title) { openSaved(r) }

    private fun contents(l: List<Store.SavedRemote>): String {
        fun count(n: Int, what: String) = if (n == 0) null else if (n == 1) "1 $what" else "$n ${what}s"
        return listOfNotNull(count(l.count { !it.macro }, "remote"), count(l.count { it.macro }, "macro")).joinToString(", ")
    }

    private fun room(name: String): Screen {
        var page = 0
        return Screen(name) { b ->
            val here = store.remotes().filter { it.room == name }
            if (here.isEmpty()) b.fill(text("Nothing in this room now.", 22f, MUTED))
            else grid(b, here.map(::item), 1, 4, page) { page = it; render() }
        }
    }
    private fun openSaved(r: Store.SavedRemote): Unit = load({ store.buttons(r) }) {
        if (r.macro) macro(r.file, run = it.isNotEmpty()) else push(remote(r.title, it, r.file))
    }

    /** Runs a macro: sends its steps in order, each followed by its wait. Leaving the screen stops it. */
    private fun macro(file: File, run: Boolean) {
        var at = -1
        var turn = 0 // so a late answer from a stopped run can't carry it on
        var status = ""
        lateinit var screen: Screen
        lateinit var next: Runnable
        fun steps() = store.get(file)?.let { store.buttons(it) }.orEmpty()
        fun end(s: String) { turn++; macroRunning = false; main.removeCallbacks(next); status = s }
        fun send(i: Int) {
            val all = steps()
            val step = all.getOrNull(i) ?: return
            val mine = turn
            at = i
            status = "Step ${i + 1} of ${all.size}"
            render()
            blaster.send(step.code) { error ->
                if (mine != turn) return@send
                if (error != null) end("Stopped at step ${i + 1}.\n$error")
                else if (i == all.lastIndex) end("Done. Everything was sent.")
                else { main.postDelayed(next, waitMillis(step)); return@send }
                render()
            }
        }
        next = Runnable { send(at + 1) }
        fun start() { end(""); macroRunning = true; send(0) }
        fun stop() { end("Stopped after step ${at + 1}."); render() }
        screen = Screen("", remote = file, volume = { if (macroRunning) stop(); true }, leave = { if (macroRunning) end("Stopped after step ${at + 1}.") }) { b ->
            val m = store.get(file) ?: return@Screen
            val all = store.buttons(m)
            screen.title = m.title
            if (all.isEmpty()) {
                b.fill(text("This macro has no steps yet.\n\nAdd the buttons it should press, in order.", 22f, MUTED), 2f)
                b.fill(big("Add steps", GREEN, 28f) { addButtons(file) })
                b.fill(big("Edit") { push(edit(file)) })
            } else if (macroRunning) {
                b.fill(text("$status\n${store.label(all[at])}", 26f))
                b.fill(big("STOP", ACCENT, 44f, "or a volume key") { stop() }, 3f)
            } else {
                val shown = all.take(7).mapIndexed { i, s -> "${i + 1}. ${store.label(s)}" } + listOfNotNull(if (all.size > 7) "and ${all.size - 7} more" else null)
                b.fixed(text(status, 20f), dp(76))
                b.fill(text(shown.joinToString("\n"), 20f, MUTED), 1.5f)
                b.fill(big(if (at < 0) "Run" else "Run again", GREEN, 36f) { start() }, 1.5f)
                b.fixed(big("Edit") { push(edit(file)) }, dp(88))
            }
        }
        push(screen)
        if (run) start()
    }

    private fun waitMillis(step: NamedCode) = maxOf(300L, (step.wait ?: DEFAULT_WAIT) * 1000L)
    private fun waitText(step: NamedCode) = when (val s = step.wait ?: DEFAULT_WAIT) { 0 -> "No wait"; 1 -> "1 second"; else -> "$s seconds" }

    private fun settingsScreen() = Screen("Settings") { b ->
        fun option(label: String, value: String, change: () -> Unit) =
            b.fill(big(label, size = 22f, small = value) { change(); applySettings(); render() })
        fun onOff(on: Boolean) = if (on) "On" else "Off"
        option("Button size", if (settings.hugeButtons) "Huge" else "Big") { settings.hugeButtons = !settings.hugeButtons }
        option("Vibrate on tap", onOff(settings.vibrate)) { settings.vibrate = !settings.vibrate }
        option("Volume keys control the device", onOff(settings.volumeKeys)) { settings.volumeKeys = !settings.volumeKeys }
        option("Automatic search speed", "One code every ${settings.autoSeconds} seconds") {
            settings.autoSeconds = when (settings.autoSeconds) { 2 -> 3; 3 -> 5; else -> 2 }
        }
        option("Keep screen on", if (settings.keepScreenOn) "On, except on the first screen" else "Off") { settings.keepScreenOn = !settings.keepScreenOn }
        b.fixed(text("Changes are saved right away.", 16f, MUTED), dp(32))
        b.fixed(row().apply {
            fill(big("Phone settings", size = 20f) { startActivity(Intent("android.settings.SETTINGS").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) })
            fill(big("About the codes", size = 20f) { push(credits()) })
        }, dp(80))
    }

    /** The credits in licenses.txt; the full license texts follow its --- line. */
    private fun credits(): Screen {
        val credits = assets.open("licenses.txt").bufferedReader().use { it.readText() }.replace("\r\n", "\n").substringBefore("\n---\n")
        return Screen("About the codes") { it.fill(text(credits, 18f)) }
    }

    private fun favorites(): Screen {
        var page = 0
        var removing = false
        var status = ""
        lateinit var screen: Screen
        fun send(f: Store.Favorite) = blaster.send(f.button.code) { error ->
            status = error ?: "Sent ${f.label}"
            if (stack.lastOrNull() === screen) render()
        }
        screen = Screen("★ Favorites", volume = { way ->
            store.favorites().firstOrNull { if (way > 0) Library.isVolumeUp(it.label) else Library.isVolumeDown(it.label) }?.let { send(it); true } ?: false
        }) { b ->
            val all = store.favorites()
            if (all.isEmpty()) {
                b.fill(text("No favorites yet.\n\nOpen a remote, tap \"Choose ★\", then tap the buttons you want here.", 22f, MUTED))
                return@Screen
            }
            b.fixed(text(if (removing) "Tap a button to remove it." else status, 18f, MUTED), dp(44))
            grid(b, all.map { f -> Item(f.label, f.from, if (removing) ACCENT else buttonColor(f.button.color)) { if (removing) { store.removeFavorite(f); render() } else send(f) } }, 2, rows, page) { page = it; render() }
            b.fixed(big(if (removing) "Done" else "Remove some", size = 20f) { removing = !removing; render() }, dp(80))
        }
        return screen
    }

    /** Finds a library remote and gives it to [pick]. */
    private fun chooseType(pick: (Remote) -> Unit) {
        push(Screen("What is it?") { it.fill(text("Loading…")) })
        load({ library.types }) { types ->
            stack.removeAt(stack.size - 1)
            push(list("What is it?", types.map { t -> Item(t.label) { chooseBrand(t, pick) } }))
        }
    }

    private fun chooseBrand(type: DeviceType, pick: (Remote) -> Unit): Unit = load({ library.brands(type) }) { brands ->
        val any = Item("Any brand", "Try every code", ACCENT) { scan(type, null, pick) }
        fun item(b: String) = Item(b) { scan(type, b, pick) }
        if (brands.size <= 14) push(list(type.label, listOf(any) + brands.map(::item)))
        else push(list(type.label, listOf(any, Item("${brands.size} brands", "Pick a letter") {}) +
            Library.letterGroups(brands).map { (label, names) -> Item(label, "${names.size} brands") { push(list("$label brands", names.map(::item))) } }, 2, 5))
    }

    private fun scan(type: DeviceType, brand: String?, pick: (Remote) -> Unit): Unit = load({ library.powerCodes(type, brand) }) { codes ->
        if (codes.isEmpty()) push(Screen(brand ?: type.label) { b ->
            b.fill(text("The library has no power codes for this one.", 22f), 2f)
            b.fill(big("Try any brand", ACCENT) { pop(); scan(type, null, pick) })
        }) else push(scanner(type, brand, codes, pick))
    }

    private fun scanner(type: DeviceType, brand: String?, codes: List<PowerCode>, pick: (Remote) -> Unit): Screen {
        var at = -1
        var auto = false
        var sending = false
        var status = "Point the top edge of the phone at the device.\nEach code tries to turn it on or off."
        lateinit var screen: Screen
        fun here() = stack.lastOrNull() === screen
        lateinit var step: Runnable
        fun sendAt(i: Int) {
            if (sending || i !in codes.indices) return
            at = i
            sending = true
            status = "Sending…"
            render()
            blaster.send(codes[i].code) { error ->
                sending = false
                if (error != null) auto = false
                status = error ?: "Sent. Did anything happen?"
                if (auto && at == codes.lastIndex) { auto = false; status = "That was the last code." }
                if (here()) { render(); if (auto) main.postDelayed(step, settings.autoSeconds * 1000L) }
            }
        }
        step = Runnable { if (auto && here()) sendAt(at + 1) }
        fun stop() {
            auto = false
            main.removeCallbacks(step)
            status = "Stopped. It was probably this code or the one before. Tap Send again to check."
            render()
        }
        screen = Screen(brand ?: "Any ${type.label}", volume = {
            if (auto) stop() else if (it > 0) sendAt(at + 1) else sendAt(maxOf(at - 1, 0))
            true
        }, leave = { auto = false; main.removeCallbacks(step) }) { b ->
            b.fixed(text(if (at < 0) "${codes.size} codes to try" else "Code ${at + 1} of ${codes.size}", 26f), dp(48))
            b.fixed(text(status, 18f, MUTED), dp(92))
            if (auto) { b.fill(big("STOP\nit responded", GREEN, 40f) { stop() }); return@Screen }
            val last = at == codes.lastIndex
            if (last && brand != null) b.fill(big("Try any brand", ACCENT, 28f) { pop(); scan(type, null, pick) }, 1.5f)
            else b.fill(big(if (at < 0) "Send first code" else if (last) "No more codes" else "Next code", ACCENT, 32f, "or volume up", !last) { sendAt(at + 1) }, 1.5f)
            b.fill(row().apply {
                fill(big("Back one", enabled = at > 0) { sendAt(at - 1) })
                fill(big("Send again", enabled = at >= 0) { sendAt(at) })
            })
            b.fill(big("Send automatically", small = "One every ${settings.autoSeconds} seconds", enabled = !last) { auto = true; sendAt(at + 1) })
            b.fill(big("It responded", GREEN, 28f, enabled = at >= 0) { matches(codes[at], pick) }, 1.2f)
        }
        return screen
    }

    /** Remotes that use the code which worked, the most complete first. */
    private fun matches(code: PowerCode, pick: (Remote) -> Unit): Unit = load({
        code.remoteIds.mapNotNull { library.remote(it) }.map { it to runCatching { library.buttons(it.id).size }.getOrDefault(0) }.sortedByDescending { it.second }
    }) { found ->
        if (found.size == 1) pick(found[0].first)
        else push(list("Pick a remote to try", found.map { (r, n) -> Item(r.title, "$n buttons") { pick(r) } }, rows = 4))
    }

    private fun openRemote(r: Remote): Unit = load({ library.buttons(r.id) }) { push(remote(r.title, it)) }

    /** A library remote, or one of the owner's when [file] is set. */
    private fun remote(title: String, library: List<NamedCode>, file: File? = null): Screen {
        var page = 0
        var choosing = false
        var status = if (settings.volumeKeys) "Volume keys work here too." else ""
        var buttons = library
        lateinit var screen: Screen
        fun send(b: NamedCode) {
            blaster.send(b.code) { error -> status = error ?: "Sent ${b.name}"; if (stack.lastOrNull() === screen) render() }
        }
        screen = Screen(title, remote = file, volume = { way ->
            buttons.firstOrNull { if (way > 0) Library.isVolumeUp(it.name) else Library.isVolumeDown(it.name) }?.let { send(it); true } ?: false
        }) { b ->
            val mine = file?.let { store.get(it) }
            if (mine != null) { screen.title = mine.title; buttons = store.buttons(mine) }
            val name = screen.title
            if (mine != null && buttons.isEmpty()) {
                b.fill(text("This remote has no buttons yet.", 22f, MUTED), 2f)
                b.fill(big("Add buttons", GREEN, 28f) { addButtons(mine.file) })
                b.fill(big("Edit") { push(edit(mine.file)) })
                return@Screen
            }
            b.fixed(text(if (choosing) "Tap buttons to add or remove them as favorites." else status, 18f, MUTED), dp(52))
            val stars = if (choosing) store.starred(name, buttons) else emptySet()
            grid(b, buttons.map { one ->
                val star = one in stars
                Item(if (star) "★ ${one.name}" else one.name, color = if (star) GREEN else if (choosing) SURFACE else buttonColor(one.color)) {
                    if (choosing) { store.toggleFavorite(name, one); render() } else send(one)
                }
            }, 2, rows, page) { page = it; render() }
            if (choosing) { b.fixed(big("Done", GREEN) { choosing = false; render() }, dp(80)); return@Screen }
            val saved = if (mine == null) store.find(name) else null
            b.fixed(row().apply {
                fill(big("Choose ★", size = 20f) { choosing = true; render() })
                if (mine != null) fill(big("Edit", size = 20f) { push(edit(mine.file)) })
                else if (saved != null) fill(big("Open saved one", size = 20f) { goHome(); openSaved(saved) })
                else fill(big("Save remote", GREEN, 20f) { store.create(name, buttons); goHome() })
            }, dp(80))
        }
        return screen
    }

    private fun confirmRemove(r: Store.SavedRemote) = push(Screen("Remove?") { b ->
        b.fill(text(if (r.macro) "Remove the macro ${r.title}?\nThe remotes it uses stay." else "Remove ${r.title} and its buttons?\nIts favorites stay.", 24f))
        b.fill(big("Keep it", GREEN) { pop() })
        b.fill(big("Remove", ACCENT) { store.remove(r); goHome() })
    })

    // ---- making and editing the owner's remotes; every change is saved as it is made

    private fun makeNew() = Screen("Make new") { b ->
        b.fill(big("Remote", ACCENT, 32f, "Your own choice of buttons") {
            chooseText("Name the remote", "", REMOTE_NAMES) { name ->
                val r = store.create(name, emptyList())
                back(1)
                push(remote(r.title, emptyList(), r.file))
            }
        })
        b.fill(big("Macro", MACRO, 32f, "One tap sends several codes") {
            chooseText("Name the macro", "", MACRO_NAMES) { name ->
                val r = store.create(name, emptyList(), macro = true)
                back(1)
                macro(r.file, run = false)
            }
        })
    }

    private fun edit(file: File) = Screen("Edit") { b ->
        val r = store.get(file) ?: return@Screen
        val n = store.buttons(r).size
        val (what, part) = if (r.macro) "macro" to "step" else "remote" to "button"
        b.fill(big("Add ${part}s", GREEN) { addButtons(file) })
        b.fill(big("Change ${part}s", small = if (n == 1) "1 $part" else "$n ${part}s", enabled = n > 0) { push(changeButtons(file)) })
        b.fill(big("Name", small = r.title) { chooseText("Name the $what", r.title, if (r.macro) MACRO_NAMES else REMOTE_NAMES) { store.rename(r, it); render() } })
        b.fill(big("Room", small = r.room.ifEmpty { "None" }) {
            chooseText("Which room?", r.room, (store.rooms() + ROOM_NAMES).distinct(), none = "No room") { store.setRoom(r, it); render() }
        })
        b.fill(row().apply {
            fill(big("Remove $what", size = 20f) { confirmRemove(r) })
            fill(big("Done", size = 20f) { backTo(file) })
        })
    }

    private fun addButtons(file: File) {
        val find = Item("Find a device", "Buttons from the library", ACCENT) {
            chooseType { r -> load({ library.buttons(r.id) }) { push(picker(file, r.title, it)) } }
        }
        push(list(if (store.get(file)?.macro == true) "Add steps from" else "Add buttons from", listOf(find) + store.remotes().filter { it.file != file && !it.macro }.map { r ->
            Item(r.title, r.room.ifEmpty { null }) { load({ store.buttons(r) }) { push(picker(file, r.title, it)) } }
        }))
    }

    /** Copies buttons from another remote. They can be tried first. In a macro every tap adds a step, so one can repeat. */
    private fun picker(file: File, from: String, source: List<NamedCode>): Screen {
        var page = 0
        var trying = false
        var status = ""
        var added = 0 // steps added here, which Undo can take back
        lateinit var screen: Screen
        screen = Screen(from) { b ->
            val r = store.get(file) ?: return@Screen
            val mine = store.buttons(r)
            val has = mine.groupingBy { it.code }.eachCount()
            b.fixed(text(if (trying) status.ifEmpty { "Tap a button to send it." } else if (r.macro) "Tap them in the order to send. Steps so far: ${mine.size}"
                else "Tap buttons to add them to ${r.title}.", 18f, MUTED), dp(52))
            grid(b, source.map { one ->
                val times = has[one.code] ?: 0
                Item(if (times == 0) one.name else if (times == 1) "✓ ${one.name}" else "✓ ${one.name} ×$times", color = if (times > 0) GREEN else SURFACE) {
                    if (trying) blaster.send(one.code) { error -> status = error ?: "Sent ${one.name}"; if (stack.lastOrNull() === screen) render() }
                    else { if (r.macro) { store.addStep(r, from, one); added++ } else store.toggleButton(r, one); render() }
                }
            }, 2, rows, page) { page = it; render() }
            b.fixed(row().apply {
                fill(big(if (trying) "Back to adding" else "Try them first", size = 20f) { trying = !trying; status = ""; render() })
                if (r.macro) fill(big("Undo", size = 20f, enabled = added > 0 && mine.isNotEmpty()) { added--; store.setButtons(r, mine.dropLast(1)); render() })
                fill(big("Done", GREEN, 20f) { backTo(file) })
            }, dp(80))
        }
        return screen
    }

    private fun changeButtons(file: File): Screen {
        var page = 0
        return Screen("Tap one to change") { b ->
            val r = store.get(file)
            val all = r?.let { store.buttons(it) }.orEmpty()
            if (all.isEmpty()) b.fill(text("Nothing left.", 22f, MUTED))
            else if (r?.macro == true) grid(b, all.mapIndexed { i, s ->
                Item("${i + 1}. ${store.label(s)}", if (i == all.lastIndex) store.from(s) else "${store.from(s)}, then ${waitText(s).lowercase()}") { push(changeButton(file, i)) }
            }, 1, rows, page) { page = it; render() }
            else grid(b, all.mapIndexed { i, one -> Item(one.name, color = buttonColor(one.color)) { push(changeButton(file, i)) } }, 2, rows, page) { page = it; render() }
        }
    }

    private fun changeButton(file: File, start: Int): Screen {
        var at = start
        var status = "Tap to try it"
        lateinit var screen: Screen
        screen = Screen("") { b ->
            val r = store.get(file) ?: return@Screen
            val all = store.buttons(r)
            val one = all.getOrNull(at) ?: return@Screen
            screen.title = "${if (r.macro) "Step" else "Button"} ${at + 1} of ${all.size}"
            fun move(to: Int) { store.setButtons(r, all.toMutableList().apply { add(to, removeAt(at)) }); at = to; render() }
            b.fill(big(if (r.macro) store.label(one) else one.name, buttonColor(one.color), 28f, status) {
                blaster.send(one.code) { error -> status = error ?: "Sent"; if (stack.lastOrNull() === screen) render() }
            }, 1.3f)
            if (r.macro) b.fill(big("Then wait", small = waitText(one)) {
                push(list("Wait after this step", WAITS.map { w -> one.copy(wait = w) }.map { s ->
                    Item(waitText(s)) { store.setButtons(r, all.mapIndexed { i, x -> if (i == at) s else x }); pop() }
                }, 2, 5))
            }) else b.fill(row().apply {
                fill(big("Label") { chooseText("Label the button", one.name, BUTTON_NAMES) { store.setButton(r, at, one.copy(name = it)); render() } })
                fill(big("Color", small = one.color ?: "Plain") {
                    push(list("Pick a color", (listOf<String?>(null) + BUTTON_COLORS.keys).map { c ->
                        Item(c ?: "Plain", color = buttonColor(c)) { store.setButton(r, at, one.copy(color = c)); pop() }
                    }, 2, 4))
                })
            })
            b.fill(row().apply {
                fill(big("Move earlier", enabled = at > 0) { move(at - 1) })
                fill(big("Move later", enabled = at < all.lastIndex) { move(at + 1) })
            })
            b.fill(row().apply {
                fill(big(if (r.macro) "Remove step" else "Remove button", size = 20f) { store.setButtons(r, all.filterIndexed { i, _ -> i != at }); pop() })
                fill(big("Done", GREEN, 20f) { pop() })
            })
        }
        return screen
    }

    /** Ready-made names as big buttons, or typing. [none] adds a choice that gives an empty text. */
    private fun chooseText(title: String, now: String, ready: List<String>, none: String? = null, done: (String) -> Unit) {
        val depth = stack.size
        fun finish(s: String) { back(depth); done(s) }
        push(list(title, listOf(Item("Type it", color = ACCENT) { push(keyboard(title, now, ::finish)) }) +
            listOfNotNull(none?.let { Item(it) { finish("") } }) + ready.map { Item(it) { finish(it) } }, 2, 5))
    }

    /** A keyboard with keys about twice the size of the phone's own. */
    private fun keyboard(title: String, start: String, done: (String) -> Unit): Screen {
        var s = start
        var capitals = start.isEmpty()
        var auto = true // a capital starts each word until the owner picks one
        var digits = false
        fun type(c: String) {
            if (s.length < 30) s += c
            if (auto && !digits) capitals = c == " "
            render()
        }
        return Screen(title) { b ->
            b.fixed(text(if (s.isEmpty()) "Tap the letters" else "${s}_", 26f, if (s.isEmpty()) MUTED else TEXT).apply { maxLines = 1 }, dp(52))
            val chars = if (digits) "1234567890-+/&.,'()#:!?*=" else ('A'..'Z').joinToString("").let { if (capitals) it else it.lowercase() }
            val keys = chars.map { c -> key(c.toString(), 26f) { type(c.toString()) } } + List(26 - chars.length) { View(this) } + listOf(
                key(if (capitals) "abc" else "ABC", 16f) { capitals = !capitals; auto = false; digits = false; render() },
                key(if (digits) "ABC…" else "123", 16f) { digits = !digits; render() },
                key("Space", 16f) { type(" ") },
                key("Delete", 15f) { s = s.dropLast(1); if (auto) capitals = s.isEmpty() || s.endsWith(" "); render() },
            )
            for (line in keys.chunked(5)) b.fill(row().apply { line.forEach { fill(it) } })
            b.fixed(big("Save", GREEN, enabled = s.isNotBlank()) { done(s.trim()) }, dp(76))
        }
    }

    private fun key(label: String, size: Float, tap: () -> Unit) = big(label, size = size, pad = 0, tap = tap)

    private companion object {
        val ROOM = BUTTON_COLORS.getValue("Blue")
        val MACRO = BUTTON_COLORS.getValue("Purple")
        /** Seconds. Devices often need a moment after being turned on. */
        const val DEFAULT_WAIT = 1
        val WAITS = listOf(0, 1, 2, 3, 5, 8, 10, 15, 20, 30)
        val MACRO_NAMES = listOf("All on", "All off", "Watch TV", "Movie night", "Music", "Game time", "Start meeting", "End meeting", "Open up", "Close up", "Good night", "Show slides")
        val REMOTE_NAMES = listOf("TV", "Display board", "Projector", "Soundbar", "Receiver", "Cable box", "Streaming box", "DVD player", "Air conditioner", "Fan", "Lights", "Fireplace", "Everything")
        val ROOM_NAMES = listOf("Living room", "Bedroom", "Kitchen", "Office", "Garage", "Basement", "Dining room", "Meeting room", "Classroom", "Shop", "Lobby", "Outside")
        val BUTTON_NAMES = listOf("Power", "On", "Off", "Vol up", "Vol dn", "Mute", "Source", "HDMI 1", "HDMI 2", "Menu", "Home", "Back", "OK", "Up", "Down", "Left", "Right", "Ch next", "Ch prev",
            "TV power", "Sound power", "Board power", "Freeze", "Blank", "Play", "Pause", "Stop", "Input", "Guide", "Exit")
    }
}