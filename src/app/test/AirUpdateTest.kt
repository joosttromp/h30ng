import org.h30ng.tool.*
import java.io.File
/** Against sim.py, which plays the bootloader and loses answers: AirUpdateTest <port> <own image> <file the simulator writes> [original] */
fun main(a: Array<String>) {
    var bad = 0; fun check(n: String, ok: Boolean, x: Any? = "") { println((if (ok) "ok   " else "BAD  ") + "$n  $x"); if (!ok) bad++ }
    fun refused(f: () -> Unit) = try { f(); false } catch (e: IllegalArgumentException) { true }
    val own = File(a[1]).readBytes(); val org = a.getOrNull(3)?.let { File(it).readBytes() }; val i = AirUpdate.own(own)
    check("own image recognised", i.version!!.startsWith("H30NG "), i.version); if (org != null) check("original recognised", AirUpdate.original(org).version == null && refused { AirUpdate.own(org) } && refused { AirUpdate.original(org.copyOf(org.size - 1)) })
    check("wrong files refused", refused { AirUpdate.original(own) } && refused { AirUpdate.own(own.copyOf(200)) } && refused { AirUpdate.own(ByteArray(40_000)) })
    var last = ""; var f = -1f; var order = true
    AirUpdate("127.0.0.1", a[0].toInt()).use { u -> u.write(i) { t, x -> if (x < f) order = false; f = x; last = t } }
    check("written over a bad connection, complete and in order", File(a[2]).readBytes().contentEquals(own) && order, last)
    val l = AirLink.of("lq=93 rssi=-71,-93 snr=24 known=1 armed=yes pairing=0", "up=305099 good=27799 bad=0 gap=440@89004 gaps=43 pass=1@4637 cause=1c net=0 from=1000")
    check("counters read", l != null && l.quality == 93 && l.rssi == listOf(-71, -93) && l.snr == 24 && l.armed == true && l.gap == 440 && l.gapAt == 89004L && l.gaps == 43 && l.from == 1000L)
    check("no signal yet, armed unknown", AirLink.of("lq=0 rssi=-0,-0 snr=0 known=0 armed=? pairing=0", "up=5 good=0 bad=0 gap=0@0 gaps=0 pass=0@0 cause=c net=0 from=0")!!.let { it.rssi.isEmpty() && it.snr == null && it.armed == null }); check("other answer", AirLink.of("NO", "NO") == null)
    println("AirUpdateTest: ${if (bad == 0) "ok" else "FAIL"}"); if (bad > 0) System.exit(1)
}
