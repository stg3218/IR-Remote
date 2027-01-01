package app.irremote.ir

import kotlin.math.roundToInt

/** What the blaster sends: carrier in Hz and alternating on/off times in microseconds, starting with on. */
class IrSignal(val carrierHz: Int, val pattern: IntArray)

enum class Protocol(val label: String, val carrierHz: Int, val addressBits: Int, val commandBits: Int) {
    NEC("NEC", 38000, 8, 8),
    NECext("NECext", 38000, 16, 16),
    NEC42("NEC42", 38000, 13, 8),
    NEC42ext("NEC42ext", 38000, 26, 16),
    Samsung32("Samsung32", 38000, 8, 8),
    SIRC("SIRC", 40000, 5, 7),
    SIRC15("SIRC15", 40000, 8, 7),
    SIRC20("SIRC20", 40000, 13, 7),
    RC5("RC5", 36000, 5, 6),
    RC5X("RC5X", 36000, 5, 7),
    RC6("RC6", 36000, 8, 8),
    Kaseikyo("Kaseikyo", 37000, 26, 10),
    Pioneer("Pioneer", 40000, 8, 8),
    JVC("JVC", 38000, 8, 8),
    RCA("RCA", 38000, 4, 8),
    RAW("RAW", 38000, 0, 0);

    companion object {
        fun find(name: String) = entries.firstOrNull { it.label.equals(name, ignoreCase = true) }
    }
}

/** One button's code. [carrierHz] of 0 means the protocol's normal frequency. */
data class IrCode(
    val protocol: Protocol,
    val address: Long = 0,
    val command: Long = 0,
    val carrierHz: Int = 0,
    val raw: List<Int> = emptyList(),
) {
    val effectiveCarrier get() = if (carrierHz > 0) carrierHz else protocol.carrierHz

    fun summary(): String {
        val khz = "%.1f kHz".format(java.util.Locale.US, effectiveCarrier / 1000.0)
        return if (protocol == Protocol.RAW) "Raw, ${raw.size} pulses, $khz"
        else "${protocol.label} %X / %X, $khz".format(address, command)
    }

    /** [toggle] must flip on each new press for RC5 and RC6, or the TV treats it as one held button. */
    fun encode(toggle: Boolean = false) = IrSignal(effectiveCarrier, Encoder.encode(this, toggle))
}

private object Encoder {
    /** Android refuses patterns of 2 seconds or more. */
    const val MAX_TOTAL_US = 1_900_000

    fun encode(c: IrCode, toggle: Boolean): IntArray {
        val a = c.address
        val d = c.command
        return when (c.protocol) {
            Protocol.NEC -> nec(9000, 4500, a.byte() or (a.inv().byte() shl 8) or (d.byte() shl 16) or (d.inv().byte() shl 24), 32)
            Protocol.NECext -> nec(9000, 4500, (a and 0xFFFF) or ((d and 0xFFFF) shl 16), 32)
            Protocol.NEC42 -> nec(9000, 4500,
                (a and 0x1FFF) or ((a.inv() and 0x1FFF) shl 13) or (d.byte() shl 26) or (d.inv().byte() shl 34), 42)
            Protocol.NEC42ext -> nec(9000, 4500, (a and 0x3FFFFFF) or ((d and 0xFFFF) shl 26), 42)
            Protocol.Samsung32 -> nec(4500, 4500, a.byte() or (a.byte() shl 8) or (d.byte() shl 16) or (d.inv().byte() shl 24), 32)
            Protocol.Pioneer -> {
                val bits = a.byte() or (a.inv().byte() shl 8) or (d.byte() shl 16) or (d.inv().byte() shl 24)
                repeatFrame(distance(8500, 4225, 500, 500, 1500, bits, 32), 2, gap = 26000)
            }
            Protocol.Kaseikyo -> kaseikyo(a, d)
            Protocol.JVC -> {
                val bits = a.byte() or (d.byte() shl 8)
                val first = distance(8400, 4200, 525, 525, 1575, bits, 16)
                val again = first.drop(2)
                (first + 21000 + again + 21000 + again).toIntArray()
            }
            Protocol.RCA -> distance(4000, 4000, 500, 1000, 2000,
                (a and 0xF) or (d.byte() shl 4) or ((a.inv() and 0xF) shl 12) or (d.inv().byte() shl 16), 24).toIntArray()
            Protocol.SIRC -> sony(d, a, 5)
            Protocol.SIRC15 -> sony(d, a, 8)
            Protocol.SIRC20 -> sony(d, a, 13)
            Protocol.RC5, Protocol.RC5X -> rc5(a, d, toggle)
            Protocol.RC6 -> rc6(a, d, toggle)
            Protocol.RAW -> clip(c.raw)
        }
    }

    private fun Long.byte() = this and 0xFF

    private fun nec(on: Int, off: Int, bits: Long, n: Int): IntArray =
        distance(on, off, 560, 560, 1690, bits, n).toIntArray()

    /** Pulse-distance frame, least significant bit first, ending on the stop pulse. */
    private fun distance(on: Int, off: Int, mark: Int, zero: Int, one: Int, bits: Long, n: Int): List<Int> = buildList {
        add(on); add(off)
        for (i in 0 until n) { add(mark); add(if ((bits shr i) and 1L == 1L) one else zero) }
        add(mark)
    }

    private fun repeatFrame(frame: List<Int>, times: Int, gap: Int): IntArray = buildList {
        repeat(times) { if (it > 0) add(gap); addAll(frame) }
    }.toIntArray()

    private fun kaseikyo(a: Long, d: Long): IntArray {
        val b = LongArray(6)
        b[0] = (a shr 8) and 0xFF
        b[1] = (a shr 16) and 0xFF
        val p = b[0] xor b[1]
        b[2] = ((p xor (p shr 4)) and 0xF) or (((a shr 4) and 0xF) shl 4)
        b[3] = (a and 0xF) or ((d and 0xF) shl 4)
        b[4] = (((a shr 24) and 3) shl 6) or ((d shr 4) and 0x3F)
        b[5] = b[2] xor b[3] xor b[4]
        var bits = 0L
        for (i in 0..5) bits = bits or (b[i] shl (8 * i))
        return distance(3456, 1728, 432, 432, 1296, bits, 48).toIntArray()
    }

    /** Sony remotes send each press three times, one frame every 45 ms. */
    private fun sony(cmd: Long, addr: Long, addrBits: Int): IntArray {
        val bits = (cmd and 0x7F) or (addr shl 7)
        val frame = buildList {
            add(2400)
            for (i in 0 until 7 + addrBits) { add(600); add(if ((bits shr i) and 1L == 1L) 1200 else 600) }
        }
        return repeatFrame(frame, 3, gap = 45000 - frame.sum())
    }

    private fun rc5(a: Long, d: Long, toggle: Boolean): IntArray {
        val field = if (d and 0x40 == 0L) 1L else 0L // RC5X keeps command bit 6 here, inverted
        val bits = (1L shl 13) or (field shl 12) or ((if (toggle) 1L else 0L) shl 11) or ((a and 0x1F) shl 6) or (d and 0x3F)
        val levels = buildList {
            for (i in 13 downTo 0) {
                val one = (bits shr i) and 1L == 1L
                add(!one to 889); add(one to 889)
            }
        }
        return levels(levels)
    }

    private fun rc6(a: Long, d: Long, toggle: Boolean): IntArray {
        val t = 444
        val out = mutableListOf(true to 2666, false to 889)
        fun bit(one: Boolean, half: Int = t) { out.add(one to half); out.add(!one to half) }
        bit(true)
        repeat(3) { bit(false) }
        bit(toggle, 2 * t)
        val bits = ((a and 0xFF) shl 8) or (d and 0xFF)
        for (i in 15 downTo 0) bit((bits shr i) and 1L == 1L)
        return levels(out)
    }

    /** Joins neighbouring equal levels and drops the leading and trailing silence. */
    private fun levels(l: List<Pair<Boolean, Int>>): IntArray {
        val out = mutableListOf<Int>()
        var last = false
        for ((on, us) in l) {
            if (out.isEmpty() && !on) continue
            if (out.isNotEmpty() && on == last) out[out.size - 1] += us else out.add(us)
            last = on
        }
        if (!last) out.removeAt(out.size - 1)
        return out.toIntArray()
    }

    private fun clip(raw: List<Int>): IntArray {
        var total = 0L
        val fit = raw.takeWhile { total += it; total < MAX_TOTAL_US }
        return fit.toIntArray()
    }
}

/** Reads codes pasted by hand: Pronto hex ("0000 006D ...") or raw microseconds ("9000 4500 560 ..."). */
object CodeText {
    fun parse(text: String, carrierHz: Int): IrCode {
        val words = text.trim().split(Regex("[\\s,;]+")).filter { it.isNotEmpty() }
        require(words.isNotEmpty()) { "Paste a code first." }
        return if (words.size > 4 && words[0] == "0000" && words.all { it.length == 4 }) pronto(words) else raw(words, carrierHz)
    }

    private fun raw(words: List<String>, carrierHz: Int): IrCode {
        val nums = words.map { it.trimStart('+', '-').toIntOrNull() ?: throw IllegalArgumentException("\"$it\" isn't a number.") }
            .dropWhile { it == 0 }
        require(nums.size >= 3) { "A raw code needs at least 3 numbers." }
        require(nums.all { it in 1..1_000_000 }) { "Raw times must be between 1 and 1,000,000 microseconds." }
        return IrCode(Protocol.RAW, carrierHz = carrierHz, raw = nums)
    }

    private fun pronto(words: List<String>): IrCode {
        val n = words.map { it.toIntOrNull(16) ?: throw IllegalArgumentException("\"$it\" isn't valid Pronto hex.") }
        require(n[1] > 0) { "The Pronto frequency is zero." }
        val unit = n[1] * 0.241246
        val once = n[2] * 2
        val rep = n[3] * 2
        require(once + rep > 0 && n.size >= 4 + once + rep) { "The Pronto code is cut short." }
        // A code with only a repeat part is sent three times, as a remote would; Sony devices ignore a single frame.
        val body = if (once > 0) n.subList(4, 4 + once) else n.subList(4, 4 + rep).let { it + it + it }
        return IrCode(Protocol.RAW, carrierHz = (1_000_000 / unit).roundToInt(), raw = body.map { (it * unit).roundToInt().coerceAtLeast(1) })
    }
}
