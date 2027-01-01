package app.irremote

import app.irremote.ir.*
import org.junit.Assert.*
import org.junit.Test

class IrTest {
    /** Reads a pulse-distance frame back as the MSB-first hex people publish. */
    private fun hex(p: IntArray, bits: Int): String {
        var v = 0L
        for (i in 0 until bits) v = (v shl 1) or (if (p[3 + 2 * i] > 1000) 1L else 0L)
        return "%X".format(v)
    }

    @Test fun `published TV power codes`() {
        assertEquals("E0E040BF", hex(IrCode(Protocol.Samsung32, 0x07, 0x02).encode().pattern, 32))
        assertEquals("20DF10EF", hex(IrCode(Protocol.NEC, 0x04, 0x08).encode().pattern, 32))
        assertEquals("2FD48B7", hex(IrCode(Protocol.NEC, 0x40, 0x12).encode().pattern, 32))
        assertEquals("40040100BCBD", hex(IrCode(Protocol.Kaseikyo, 0x200280, 0x3D0).encode().pattern, 48))
        assertEquals("C0E8", hex(IrCode(Protocol.JVC, 0x03, 0x17).encode().pattern, 16))
    }

    @Test fun `sony power is A90 sent three times`() {
        val p = IrCode(Protocol.SIRC, 1, 0x15).encode().pattern
        var v = 0
        for (i in 0 until 12) v = (v shl 1) or (if (p[2 + 2 * i] == 1200) 1 else 0)
        assertEquals(0xA90, v)
        assertEquals(3, p.count { it == 2400 })
        assertEquals(45000, p.take(26).sum())
    }

    @Test fun `rc5 and rc6 timing`() {
        val a = IrCode(Protocol.RC5, 0, 0x0C).encode(false)
        assertEquals(36000, a.carrierHz)
        assertTrue(a.pattern.all { it == 889 || it == 1778 })
        assertEquals(listOf(889, 889), a.pattern.take(2)) // two start bits
        assertFalse(a.pattern.contentEquals(IrCode(Protocol.RC5, 0, 0x0C).encode(true).pattern))
        val b = IrCode(Protocol.RC6, 0, 0x0C).encode(false).pattern
        assertEquals(listOf(2666, 889, 444, 888, 444), b.take(5))
        assertTrue(b.all { it == 2666 || it % 444 == 0 || it == 889 })
    }

    @Test fun `every pattern starts and ends on a pulse and fits Android's limit`() {
        for (p in Protocol.entries - Protocol.RAW) for (t in listOf(true, false)) {
            val s = IrCode(p, 0x5, 0x21).encode(t).pattern
            assertEquals(p.label, 1, s.size % 2)
            assertTrue(p.label, s.sum() < 2_000_000 && s.all { it > 0 })
        }
    }

    @Test fun `ir file round trip and unknown protocols are counted`() {
        val codes = listOf(
            NamedCode("Power", IrCode(Protocol.Kaseikyo, 0x200280, 0x3D0)),
            NamedCode("Odd", IrCode(Protocol.NEC, 4, 8, carrierHz = 36000)),
            NamedCode("Raw", IrCode(Protocol.RAW, carrierHz = 38000, raw = listOf(9000, 4500, 560))),
        )
        val text = IrFile.write(codes)
        assertTrue(text.contains("address: 80 02 20 00"))
        assertEquals(codes, IrFile.parse(text).codes)
        val r = IrFile.parse("name: X\ntype: parsed\nprotocol: Mystery\naddress: 00\ncommand: 00\n")
        assertEquals(0, r.codes.size); assertEquals(1, r.skipped)
    }

    @Test fun `text files of codes`() {
        val pronto = "0000 006D 0002 0000 0157 00AC 0016 0016"
        fun names(s: String) = CodeReader.read(s, "My_TV").codes.map { it.name }
        assertEquals(listOf("Power", "HDMI 1"), names("# my codes\nPower: $pronto\r\nHDMI 1 = 9000 4500 560\n"))
        assertEquals(listOf("Code 1", "Code 2"), names("$pronto\n$pronto\n"))
        val wrapped = CodeReader.read("+9000 -4500\n+560 -560\n+560", "My_TV")
        assertEquals(listOf(9000, 4500, 560, 560, 560), wrapped.codes.single().code.raw)
        assertTrue(wrapped.loose)
        assertEquals("My TV", wrapped.title)
        assertEquals(4, CodeReader.read("0000 006D 0002 0000\n0157 00AC 0016 0016", "x").codes.single().code.raw.size)
        assertEquals(1, CodeReader.read("Good: $pronto\nBad: 0000 006D 0022 0000 0157", "x").skipped)
        assertEquals(listOf("Power"), CodeReader.read("\uFEFFPower: $pronto".toByteArray(Charsets.UTF_16LE), "x").codes.map { it.name })
        val ir = CodeReader.read("Filetype: IR signals file\nVersion: 1\n#\nname: On\ntype: parsed\nprotocol: NEC\naddress: 04 00 00 00\ncommand: 08 00 00 00\n", "Lamp")
        assertEquals("Lamp" to IrCode(Protocol.NEC, 4, 8), ir.title to ir.codes.single().code)
        assertFalse(ir.loose)
        for (bad in listOf("", "hello there", "Filetype: IR signals file\nVersion: 1\n", "<html>\n<p>name: x</p>")) assertThrows(bad, IllegalArgumentException::class.java) { CodeReader.read(bad, "x") }
        assertEquals(6, CodeText.parse("0000 0067 0000 0001 0060 0018", 0).raw.size) // repeat part only
    }

    @Test fun `pasted pronto and raw`() {
        val p = CodeText.parse("0000 006D 0002 0000 0157 00AC 0016 0016", 0)
        assertEquals(38029, p.carrierHz)
        assertEquals(4, p.raw.size)
        assertEquals(9019, p.raw[0])
        assertEquals(listOf(9000, 4500, 560), CodeText.parse("0, +9000 -4500 +560", 40000).raw)
        assertThrows(IllegalArgumentException::class.java) { CodeText.parse("0000 006D 0022 0000 0157", 0) }
        assertThrows(IllegalArgumentException::class.java) { CodeText.parse("hello", 0) }
    }
}
