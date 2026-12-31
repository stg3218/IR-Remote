package app.irremote.ir

import android.content.Context
import android.hardware.ConsumerIrManager
import android.os.Handler
import android.os.Looper
import app.irremote.root.RootSender
import java.io.File
import java.util.concurrent.Executors

/**
 * Sends through Android's IR API where the phone has it. The LG G2 on stock Android 4.4 doesn't,
 * so there it goes through LG's driver as root.
 */
class Blaster(context: Context) {
    private val ir = (context.getSystemService(Context.CONSUMER_IR_SERVICE) as? ConsumerIrManager)
        ?.takeIf { runCatching { it.hasIrEmitter() }.getOrDefault(false) }
    private val ranges: List<IntRange> = ir?.let { m ->
        runCatching { m.carrierFrequencies?.map { it.minFrequency..it.maxFrequency } }.getOrNull()
    }.orEmpty()
    private val root = if (ir != null) null else
        File(context.applicationInfo.nativeLibraryDir, "libcir_driver.so").takeIf { it.exists() }
            ?.let { RootSender(context.packageCodePath, it.path) }

    private val worker = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    private var toggle = false

    /** Gets the sender ready. [done] receives an error to show, or null. */
    fun prepare(done: (String?) -> Unit) = run(done) {
        if (ir != null) null else root?.start() ?: if (root == null) NO_BLASTER else null
    }

    /** Sends one press. [done] runs on the main thread with an error to show, or null when it was sent. */
    fun send(code: IrCode, done: (String?) -> Unit) = run(done) {
        toggle = !toggle
        val signal = code.encode(toggle)
        when {
            root != null -> root.send(signal)
            ir == null -> NO_BLASTER
            ranges.isNotEmpty() && ranges.none { signal.carrierHz in it } ->
                "This phone can't send at ${signal.carrierHz / 1000} kHz."
            else -> { ir.transmit(signal.carrierHz, signal.pattern); null }
        }
    }

    fun close() {
        worker.execute { root?.close() }
        worker.shutdown()
    }

    private fun run(done: (String?) -> Unit, work: () -> String?) {
        worker.execute {
            val error = try { work() } catch (e: Exception) { "Couldn't send that code: ${e.message ?: e.javaClass.simpleName}" }
            main.post { done(error) }
        }
    }

    private companion object { const val NO_BLASTER = "This phone has no IR blaster the app can use." }
}
