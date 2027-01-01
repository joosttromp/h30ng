package org.h30ng.root

/**
 * Stick mode from the channel map. Controller inputs: 1 left ↔, 2 left ↕, 3 right ↔, 4 right ↕.
 * Functions A (roll), E (pitch), T (throttle), R (yaw) sit on CH1–4 in a channel order (see ORDERS).
 *   Mode 1: left = pitch + yaw,      right = throttle + roll
 *   Mode 2: left = throttle + yaw,   right = pitch + roll
 *   Mode 3: left = pitch + roll,     right = throttle + yaw
 *   Mode 4: left = throttle + roll,  right = pitch + yaw
 */
object StickMode {
    /** input for A, E, T, R per mode 1..4 */
    private val MODES = mapOf(
        1 to mapOf('A' to 3, 'E' to 2, 'T' to 4, 'R' to 1),
        2 to mapOf('A' to 3, 'E' to 4, 'T' to 2, 'R' to 1),
        3 to mapOf('A' to 1, 'E' to 2, 'T' to 4, 'R' to 3),
        4 to mapOf('A' to 1, 'E' to 4, 'T' to 2, 'R' to 3))
    /** Usual channel orders: AETR (ArduPilot, Futaba, FrSky), TAER (Spektrum, JR), EATR (Sanwa), RETA (OpenTX's own default). */
    val ORDERS = listOf("AETR", "TAER", "EATR", "RETA")
    val FUNCTION = mapOf('A' to "Roll", 'E' to "Pitch", 'T' to "Throttle", 'R' to "Yaw")

    data class Result(val mode: Int, val order: String) {
        val label get() = "Mode $mode" + if (order != "AETR") " ($order)" else ""
    }

    /** What the user chose last. Some combinations are the same wiring (Mode 2 TAER = Mode 1 EATR, Mode 2 AETR = Mode 4 RETA…);
     *  the controller only knows the wiring, so this decides between them, as long as it fits. */
    @Volatile var chosen: Result? = null

    /** [inputs] = inputs of CH1..CH4 (or more). null = custom map. Without a fitting choice: mode 2 and AETR first. */
    fun detect(inputs: List<Int>): Result? {
        if (inputs.size < 4) return null
        val fit = ORDERS.flatMap { o -> MODES.keys.map { Result(it, o) } }.filter { r -> inputs(r.mode, r.order) == inputs.take(4) }
        return chosen?.takeIf { it in fit } ?: fit.firstOrNull { it.order == "AETR" } ?: fit.firstOrNull { it.mode == 2 } ?: fit.firstOrNull()
    }

    fun label(inputs: List<Int>) = detect(inputs)?.label ?: "custom"

    /** Inputs for CH1..CH4 for [mode] in channel [order]. */
    fun inputs(mode: Int, order: String): List<Int> = (0 until 4).map { MODES.getValue(mode).getValue(order[it]) }

    /** Function letter carried by stick input [input] under a detected [r], or null. */
    fun functionOf(r: Result, input: Int): Char? = MODES.getValue(r.mode).entries.firstOrNull { it.value == input }?.key
}
