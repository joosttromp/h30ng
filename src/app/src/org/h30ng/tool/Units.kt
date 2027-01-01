package org.h30ng.tool

/** Units of the Telemetry page (no Android). The values themselves stay in m/s and metres everywhere, also in the API. */
object Units {
    /** [per] shown units in 1 m/s; [step] between two marks of the scale, a number at every [label]th mark. */
    enum class Speed(val label: String, val per: Double, val digits: Int, val step: Int, val every: Int) { KMH("km/h", 3.6, 0, 5, 2), MS("m/s", 1.0, 1, 1, 5), KT("kt", 3600 / 1852.0, 0, 2, 5) }
    /** [climb] units in 1 m/s; [marks] of the vertical speed scale, multiplied by [times]. */
    enum class Height(val label: String, val per: Double, val step: Int, val every: Int, val climbLabel: String, val climb: Double, val climbDigits: Int, val climbStep: Int, val times: Int, val marks: IntArray) {
        M("m", 1.0, 5, 4, "m/s", 1.0, 1, 1, 1, intArrayOf(1, 2, 4, 6)), FT("ft", 1 / 0.3048, 20, 5, "ft/min", 60 / 0.3048, 0, 10, 100, intArrayOf(2, 4, 8, 12)) }

    @Volatile var speed = Speed.KMH
    @Volatile var height = Height.M
}
