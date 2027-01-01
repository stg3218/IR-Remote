package app.irremote

import app.irremote.ir.*
import app.irremote.root.RootSender
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class AppTest {
    @get:Rule val tmp = TemporaryFolder()
    private val assets = File("src/main/assets")
    private val lib = File(System.getenv("IR_LIB") ?: "src/main/assets/lib") // IR_LIB tests a library before it goes in the app
    private val library = Library { File(lib, it).inputStream() }

    @Test fun `every bundled code parses and encodes`() {
        var codes = 0
        var skipped = 0
        for (f in (lib.walk() + File(assets, "library").walk()).filter { it.extension == "ir" }) {
            val r = IrFile.parse(f.readText())
            codes += r.codes.size
            skipped += r.skipped
            for (c in r.codes) {
                val s = c.code.encode()
                assertTrue("${f.name} ${c.name}", s.carrierHz in 10_000..500_000 && s.pattern.isNotEmpty() && s.pattern.all { it > 0 })
            }
        }
        println("bundled codes: $codes, skipped: $skipped")
        assertTrue(codes > 30_000)
        assertTrue("skipped $skipped", skipped < codes / 200)
    }

    @Test fun `rca power is the published D5 02A`() {
        val p = IrCode(Protocol.RCA, 0xF, 0x54).encode().pattern
        val bits = (0 until 24).joinToString("") { if (p[3 + 2 * it] > 1500) "1" else "0" }
        assertEquals("111100101010" + "000011010101", bits)
    }

    @Test fun `every type offers brands and codes`() {
        assertEquals("TVs", library.types[0].label)
        assertEquals(Library.BOARDS_LABEL, library.types[1].label)
        for (t in library.types) assertTrue(t.label, library.brands(t).isNotEmpty())
        val tv = library.types[0]
        assertEquals(IrCode(Protocol.Samsung32, 7, 2), library.powerCodes(tv, "Samsung")[0].code)
        assertEquals(library.powerCodes(tv, null).size, library.powerCodes(tv, null).map { it.code }.toSet().size)
    }

    @Test fun `display boards include board makers and try board codes first`() {
        val boards = library.types[1]
        val brands = library.brands(boards).map { it.lowercase() }
        for (b in listOf("promethean", "newline", "clevertouch", "smart technologies", "samsung", "nec")) assertTrue(b, b in brands)
        val own = library.powerCodes(boards, null).map { c -> c.remoteIds.any { library.remote(it)!!.category in boards.categories } }
        assertEquals(own.sortedDescending(), own)
        assertTrue(own.first() && !own.last())
        println("display boards: ${brands.size} brands, ${own.size} power codes")
    }

    @Test fun `letter groups keep every brand once and in order`() {
        for (t in library.types) {
            val b = library.brands(t)
            val g = Library.letterGroups(b)
            assertTrue(g.size <= 8)
            assertEquals(b.toSet(), g.flatMap { it.second }.toSet())
            assertEquals(b.size, g.sumOf { it.second.size })
        }
    }

    @Test fun `common buttons come first`() {
        val r = library.remotes.first { it.brand == "Samsung" && it.category == "TVs" }
        assertTrue(library.buttons(r.id)[0].name.contains("power", true))
        assertTrue(Library.isVolumeUp("Vol up") && Library.isVolumeUp("Volume Up") && Library.isVolumeUp("Vol+"))
        assertTrue(Library.isVolumeDown("Vol dn") && Library.isVolumeDown("Vol-") && !Library.isVolumeDown("Vol up"))
    }

    @Test fun `saved remotes and favorites survive a restart`() {
        val dir = tmp.newFolder()
        val buttons = listOf(NamedCode("Power", IrCode(Protocol.NEC, 4, 8)), NamedCode("Vol | odd", IrCode(Protocol.RAW, carrierHz = 38000, raw = listOf(9000, 4500, 560))))
        Store(dir).apply {
            create("LG TV", buttons); create("Fan: big", buttons)
            toggleFavorite("LG TV", buttons[0]); toggleFavorite("LG TV", buttons[1]); toggleFavorite("Fan: big", buttons[0])
        }
        val again = Store(dir)
        assertEquals(listOf("LG TV", "Fan: big"), again.remotes().map { it.title })
        assertEquals(buttons, again.buttons(again.find("LG TV")!!))
        assertEquals(listOf("Power" to "LG TV", "Vol | odd" to "LG TV", "Power" to "Fan: big"), again.favorites().map { it.label to it.from })
        assertEquals(buttons.toSet(), again.starred("LG TV", buttons))
        again.toggleFavorite("LG TV", buttons[0])
        again.remove(again.find("LG TV")!!)
        assertEquals(2, Store(dir).favorites().size)
        assertEquals(listOf("Fan: big"), Store(dir).remotes().map { it.title })
    }

    @Test fun `edited remotes keep names, rooms, colors and order after a restart`() {
        val dir = tmp.newFolder()
        val power = NamedCode("Power", IrCode(Protocol.NEC, 4, 8))
        val other = NamedCode("Power", IrCode(Protocol.NEC, 5, 9))
        Store(dir).apply {
            val r = create("TV", emptyList())
            assertEquals("TV 2", create("TV", listOf(power)).title)
            toggleButton(r, power); toggleButton(r, other)
            assertEquals(listOf("Power", "Power 2"), buttons(r).map { it.name })
            toggleFavorite("TV", power)
            setButton(r, 0, power.copy(name = "TV on: off", color = "Red"))
            setButtons(r, buttons(r).reversed())
            rename(setRoom(r, "Living room"), "Big TV")
        }
        val again = Store(dir)
        val r = again.find("Big TV")!!
        assertEquals("Living room", r.room)
        assertEquals(listOf("Living room"), again.rooms())
        assertEquals(listOf(NamedCode("Power 2", other.code), NamedCode("TV on: off", power.code, "Red")), again.buttons(r))
        assertEquals(listOf(Triple("TV on: off", "Big TV", "Red")), again.favorites().map { Triple(it.label, it.from, it.button.color) })
        again.toggleButton(r, other)
        assertEquals(1, Store(dir).buttons(r).size)
        again.setRoom(r, "")
        assertTrue(Store(dir).rooms().isEmpty() && Store(dir).find("Big TV")!!.room.isEmpty())
    }

    @Test fun `macros keep their steps, order and waits after a restart`() {
        val dir = tmp.newFolder()
        val power = NamedCode("Power", IrCode(Protocol.NEC, 4, 8), "Red")
        val source = NamedCode("Source", IrCode(Protocol.NEC, 4, 9))
        Store(dir).apply {
            create("TV", listOf(power, source))
            val m = create("TV", emptyList(), macro = true)
            assertEquals("TV 2", m.title)
            addStep(m, "TV", power); addStep(m, "TV", source); addStep(m, "TV", source)
            setButtons(m, buttons(m).mapIndexed { i, s -> if (i == 0) s.copy(wait = 8) else s })
            rename(setRoom(m, "Den"), "Watch | TV")
        }
        val again = Store(dir)
        val m = again.remotes().single { it.macro }
        assertEquals("Watch | TV" to "Den", m.title to m.room)
        assertEquals(listOf("Power" to 8, "Source" to null, "Source" to null), again.buttons(m).map { again.label(it) to it.wait })
        assertEquals(listOf(power.code, source.code, source.code), again.buttons(m).map { it.code })
        assertTrue(again.buttons(m).all { again.from(it) == "TV" })
        assertEquals("TV", again.find("TV")!!.title)
        assertNull(again.find("Watch | TV"))
    }

    @Test fun `backed up remotes and macros import the same`() {
        val dir = tmp.newFolder()
        val out = tmp.newFolder()
        val power = NamedCode("Power", IrCode(Protocol.NEC, 4, 8), "Red")
        val files = Store(dir).run {
            create("TV: den/2", listOf(power), room = "Den"); create("tv_ den_2", listOf(power))
            addStep(create("Watch", emptyList(), macro = true), "TV", power)
            backUp(out)
        }
        assertEquals(3, files.map { it.name.lowercase() }.toSet().size)
        val fresh = Store(tmp.newFolder())
        for (f in files) fresh.add(CodeReader.read(f.readBytes(), f.nameWithoutExtension))
        assertEquals(listOf(Triple("TV: den/2", "Den", false), Triple("tv_ den_2", "", false), Triple("Watch", "", true)), fresh.remotes().map { Triple(it.title, it.room, it.macro) })
        assertEquals(listOf(power), fresh.buttons(fresh.find("TV: den/2")!!))
        fresh.addButton(fresh.find("TV: den/2")!!, power)
        assertEquals(1, fresh.buttons(fresh.find("TV: den/2")!!).size)
    }

    @Test fun `helper line pairs on and off times`() {
        assertEquals("38000 9000 4500 560 40000\n", RootSender.line(IrSignal(38000, intArrayOf(9000, 4500, 560))))
        assertNull(RootSender.explain("0"))
        assertNotNull(RootSender.explain("4"))
    }
}
