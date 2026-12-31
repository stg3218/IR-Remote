package app.irremote.root

import app.irremote.ir.IrSignal
import java.io.IOException
import java.io.Writer
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/** Keeps one [IrServer] running so a press doesn't wait for a new process. Use from one thread. */
class RootSender(private val apk: String, private val driver: String) {
    private class Link(val process: Process) {
        val lines = LinkedBlockingQueue<String>()
        val writer: Writer = process.outputStream.bufferedWriter()
        @Volatile var ended = false
    }

    private var link: Link? = null

    /** Starts the helper if needed. Returns an error to show, or null when it is ready. */
    fun start(): String? {
        link?.let { if (!it.ended) return null }
        close()
        val l = try {
            Link(ProcessBuilder("su", "-c", "dalvikvm -cp $apk ${IrServer::class.java.name} $driver")
                .redirectErrorStream(true).start())
        } catch (e: IOException) { return "This phone isn't rooted, so the app can't reach the IR blaster." }
        Thread {
            try { l.process.inputStream.bufferedReader().forEachLine { l.lines.add(it) } } catch (_: IOException) {}
            l.ended = true
            l.lines.add(END)
        }.apply { isDaemon = true }.start()
        link = l
        val said = await(l, 25) { it == IrServer.READY }
        if (said.found != null) return null
        close()
        return "The IR helper didn't start. Root may have been refused." + said.detail()
    }

    fun send(signal: IrSignal): String? {
        start()?.let { return it }
        val l = link!!
        l.lines.clear()
        try {
            l.writer.write(line(signal))
            l.writer.flush()
        } catch (e: IOException) { close(); return "The IR helper stopped. Try again." }
        val said = await(l, 10) { it.startsWith(IrServer.REPLY) }
        if (said.found == null) { close(); return "The IR helper stopped answering. Try again." + said.detail() }
        return explain(said.found.removePrefix(IrServer.REPLY))
    }

    fun close() {
        link?.let { l -> runCatching { l.writer.close() }; if (!l.ended) l.process.destroy() }
        link = null
    }

    private class Said(val found: String?, val other: List<String>) {
        fun detail() = if (other.isEmpty()) "" else "\n" + other.takeLast(3).joinToString("\n")
    }

    private fun await(l: Link, seconds: Long, match: (String) -> Boolean): Said {
        val end = System.nanoTime() + TimeUnit.SECONDS.toNanos(seconds)
        val other = mutableListOf<String>()
        while (true) {
            val s = l.lines.poll(end - System.nanoTime(), TimeUnit.NANOSECONDS) ?: return Said(null, other)
            if (s == END) return Said(null, other)
            if (match(s)) return Said(s, other)
            if (s.isNotBlank()) other.add(s)
        }
    }

    companion object {
        private const val END = "\u0000end"
        private const val CLOSING_GAP_US = 40_000

        /** The driver is given on/off pairs, so a pattern ending on a pulse gets a closing gap. */
        fun line(s: IrSignal) = buildString {
            append(s.carrierHz)
            for (t in s.pattern) append(' ').append(t)
            if (s.pattern.size % 2 == 1) append(' ').append(CLOSING_GAP_US)
            append('\n')
        }

        /** Result numbers as named in LG's consumerir.msm8974.so. */
        fun explain(result: String): String? = when (result) {
            "0" -> null
            "4" -> "The IR port is busy. Close LG's QuickRemote and try again."
            "5", "6" -> "The IR chip didn't answer. Try again, or restart the phone."
            "7", "8" -> "The IR chip can't send this code."
            "9" -> "This code is too long for the IR chip, so only part of it was sent."
            else -> "The IR blaster failed (error $result)."
        }
    }
}
