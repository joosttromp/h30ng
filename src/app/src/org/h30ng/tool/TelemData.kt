package org.h30ng.tool

/**
 * Telemetry values from CRSF frames (no Android classes, so it can be tested on its own). Keeps the latest frame per type
 * and decides whether it is live. mLRS repeats its last standard frames every 2.5 s after the flight controller went silent,
 * so an arriving frame is not enough: a frame counts as fresh when its content changed or it came within 2.2 s of the one
 * before. Passthrough frames (0x80; 0x7F when ArduPilot does not know the version of the radio system, as with an air unit) are only sent for new data and always count.
 */
class TelemData {
    enum class State { NO_MODULE, NO_RECEIVER, NO_FLIGHT_DATA, LIVE }
    private class Cell(val p: ByteArray, val at: Long, val count: Int)

    private val cells = HashMap<Int, Cell>()
    private val ap = HashMap<Int, Pair<Long, Long>>()      // passthrough packet id -> value, arrival
    private var lastFresh = -1L; private var starSeen = false; private var snrSeen = false
    /** Straight from the flight controller through an air unit: no module or receiver that could report the link. */
    @Volatile var direct = false

    @Synchronized fun clear() { cells.clear(); ap.clear(); lastFresh = -1; snrSeen = false }

    /** [frame] = whole CRSF frame, [count] = the controller's per-type counter, [at] = arrival in ms. */
    @Synchronized fun feed(frame: ByteArray, count: Int, at: Long) {
        if (frame.size < 4) return
        val type = u8(frame, 2)
        val p = frame.copyOfRange(3, frame.size - 1)
        if (type == 0x80 || type == 0x7F) { passthrough(p, at); lastFresh = maxOf(lastFresh, at); return }
        val old = cells[type]
        cells[type] = Cell(p, at, count); if (type == 0x21 && '*'.code.toByte() in p) starSeen = true
        if (type == 0x14 && p.size > 3 && p[3].toInt() != -1) snrSeen = true
        if (type in LINK) return
        if (old != null) {
            val n = maxOf(1, (count - old.count) and 255)
            if (!p.contentEquals(old.p) || (at - old.at) / n < REPEAT_MS) lastFresh = maxOf(lastFresh, at)
        }
    }

    private fun passthrough(p: ByteArray, at: Long) {
        fun put(o: Int) { if (o + 6 <= p.size) { val id = u8(p, o) or (u8(p, o + 1) shl 8); val v = (0..3).sumOf { u8(p, o + 2 + it).toLong() shl (8 * it) }
            ap[id] = v to at; if (id == 0x5005 && v shr 28 and 1L == 1L) ap[AIRSPEED] = v to at } }
        when (u8(p, 0)) { 0xF0 -> put(1); 0xF2 -> for (i in 0 until u8(p, 1)) put(2 + 6 * i) }
    }

    @Synchronized fun state(now: Long): State {
        val l = cells[0x14]
        if (direct) return if (lastFresh < 0 || now - lastFresh > SILENT_MS) State.NO_FLIGHT_DATA else State.LIVE
        return when {
            l == null || now - l.at > 1500 -> State.NO_MODULE
            u8(l.p, 2) == 0 -> State.NO_RECEIVER
            lastFresh < 0 || now - lastFresh > SILENT_MS -> State.NO_FLIGHT_DATA
            else -> State.LIVE
        }
    }

    /**
     * To refuse changes: true or false = the flight controller says so, null = live, but it can't be told. Only some mark "disarmed" with a * in
     * the mode; without one ever seen, "STAB" can mean armed or nothing at all. No live data = false.
     */
    @Synchronized fun armedForSure(now: Long): Boolean? { val v = values(now); return if (!v.live) false else v.armed }

    /** Everything a page shows; null = never received. [live] false: the last known values. */
    class Values(val state: State, val live: Boolean, val airspeed: Double?, val groundspeed: Double?, val climb: Double?,
        val altitude: Double?, val altitudeGps: Int?, val heading: Double?, val pitch: Double?, val roll: Double?, val yaw: Double?,
        val volt: Double?, val amp: Double?, val mah: Int?, val percent: Int?, val lat: Double?, val lon: Double?, val sats: Int?, val fix: Int?,
        val homeDistance: Int?, val homeBearing: Double?, val mode: String?, val armed: Boolean?,
        /** Uplink = what the receiver hears, downlink = what the module hears; dBm, %, dB. */
        val upRssi: Int?, val upLq: Int?, val upSnr: Int?, val downRssi: Int?, val downLq: Int?, val downSnr: Int?, val txPower: Int?)

    @Synchronized fun values(now: Long): Values {
        val st = state(now)
        fun <T> c(type: Int, size: Int, f: (ByteArray) -> T): T? = cells[type]?.p?.takeIf { it.size >= size }?.let(f)
        fun a(id: Int): Long? = ap[id]?.first
        fun b(v: Long, sh: Int, n: Int) = (v shr sh and ((1L shl n) - 1)).toInt()
        val modeRaw = c(0x21, 1) { p -> String(p.takeWhile { it != 0.toByte() }.toByteArray(), Charsets.US_ASCII).trim() }
        // CRSF: dBm sent as a positive number (specification) or signed (mLRS, ELRS)
        fun dbm(p: ByteArray, o: Int) = p[o].toInt().let { if (it > 0) -it else it }
        val gs = c(0x02, 15) { u16(it, 8) / 36.0 }
        return Values(st, st == State.LIVE,
            // ArduPilot has no airspeed frame; its passthrough speed is the airspeed for sure only when marked (FRSKY_OPTIONS bit 0). 0 at speed = no measurement
            airspeed = (c(0x0A, 2) { u16(it, 0) / 36.0 } ?: a(AIRSPEED)?.let { b(it, 10, 7) * (if (b(it, 9, 1) == 1) 10 else 1) / 10.0 })?.takeIf { it > 0 || (gs ?: 0.0) < 5 },
            groundspeed = gs,
            climb = c(0x07, 2) { s16(it, 0) / 100.0 },
            altitude = c(0x09, 2) { val v = u16(it, 0); if (v and 0x8000 != 0) (v and 0x7FFF).toDouble() else (v - 10000) / 10.0 },
            altitudeGps = c(0x02, 15) { u16(it, 12) - 1000 },
            heading = c(0x02, 15) { u16(it, 10) / 100.0 },
            pitch = c(0x1E, 6) { Math.toDegrees(s16(it, 0) / 1e4) }, roll = c(0x1E, 6) { Math.toDegrees(s16(it, 2) / 1e4) },
            yaw = c(0x1E, 6) { (Math.toDegrees(s16(it, 4) / 1e4) + 360) % 360 },
            volt = c(0x08, 8) { u16(it, 0) / 10.0 }, amp = c(0x08, 8) { u16(it, 2) / 10.0 },
            mah = c(0x08, 8) { (u8(it, 4) shl 16) or u16(it, 5) }, percent = c(0x08, 8) { u8(it, 7) },
            lat = c(0x02, 15) { s32(it, 0) / 1e7 }, lon = c(0x02, 15) { s32(it, 4) / 1e7 }, sats = c(0x02, 15) { u8(it, 14) },
            fix = a(0x5002)?.let { b(it, 4, 2) },
            homeDistance = a(0x5004)?.let { v -> var d = b(v, 2, 10); repeat(b(v, 0, 2)) { d *= 10 }; d },
            homeBearing = a(0x5004)?.let { b(it, 25, 7) * 3.0 % 360 },          // from the aircraft to home, from north
            mode = modeRaw?.trimEnd('*')?.trim(),
            // a mode without * means armed only from a flight controller that has shown a * before: ArduPilot sends none by default, PX4 never
            armed = a(0x5001)?.let { b(it, 8, 1) == 1 } ?: modeRaw?.let { if (it.endsWith("*")) false else if (starSeen) true else null },
            upRssi = c(0x14, 10) { dbm(it, 0) }, upLq = c(0x14, 10) { u8(it, 2) }, upSnr = if (snrSeen) c(0x14, 10) { it[3].toInt() } else null,          // mLRS does not know it and always sends 255
            downRssi = c(0x14, 10) { dbm(it, 7) }, downLq = c(0x14, 10) { u8(it, 8) }, downSnr = c(0x14, 10) { it[9].toInt() },
            txPower = c(0x14, 10) { POWER.getOrNull(u8(it, 6)) })
    }

    companion object {
        private const val AIRSPEED = 0x15005
        const val REPEAT_MS = 2200L
        const val SILENT_MS = 3000L
        private val LINK = setOf(0x14, 0x1C, 0x1D, 0x3A, 0x82)
        private val POWER = listOf(0, 10, 25, 100, 500, 1000, 2000, 250, 50)
        private fun u8(b: ByteArray, o: Int) = b[o].toInt() and 255
        private fun u16(b: ByteArray, o: Int) = (u8(b, o) shl 8) or u8(b, o + 1)
        private fun s16(b: ByteArray, o: Int) = u16(b, o).toShort().toInt()
        private fun s32(b: ByteArray, o: Int) = (u16(b, o) shl 16) or u16(b, o + 2)
    }
}
