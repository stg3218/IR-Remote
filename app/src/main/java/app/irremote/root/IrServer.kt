package app.irremote.root

import com.uei.driver.ConsumerIrDriver

/**
 * Runs as root, outside the app: `su -c "dalvikvm -cp <apk> app.irremote.root.IrServer <driver>"`.
 * Reads "carrierHz on off on off ..." lines and answers "R <result>". Ends when the app closes the pipe.
 */
object IrServer {
    const val READY = "READY"
    const val REPLY = "R "
    private const val PORT = "/dev/ttyHSL1"
    private const val BAUD = 230400

    @JvmStatic fun main(args: Array<String>) {
        System.load(args[0])
        val input = System.`in`.bufferedReader()
        say(READY)
        while (true) {
            val line = input.readLine() ?: break
            say(REPLY + try {
                val n = line.trim().split(' ').map { it.toInt() }
                ConsumerIrDriver.transmitIr(PORT, BAUD, n[0], n.drop(1).toIntArray())
            } catch (e: Exception) { e.toString() })
        }
    }

    private fun say(s: String) { println(s); System.out.flush() }
}
