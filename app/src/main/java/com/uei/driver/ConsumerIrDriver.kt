package com.uei.driver

/** LG's driver, libcir_driver.so. Its exported symbol fixes this package, class and method name. */
object ConsumerIrDriver {
    /** Returns 0 when sent. [pattern] is alternating on/off microseconds. */
    @JvmStatic external fun transmitIr(port: String, baud: Int, carrierHz: Int, pattern: IntArray): Int
}
