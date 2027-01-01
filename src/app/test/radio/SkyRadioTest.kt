import org.h30ng.tool.SkyRadio
import java.net.URL
fun ctl(q: String = "") = URL("http://127.0.0.1:8066/ctl?$q").readText().lines().associate { it.substringBefore("=") to it.substringAfter("=") }
var bad = 0
fun check(n: String, v: Boolean) { println((if (v) "ok   " else "FAIL ") + n); if (!v) bad++ }
fun until(ms: Long, f: () -> Boolean): Boolean { val e = System.currentTimeMillis() + ms; while (System.currentTimeMillis() < e) { if (f()) return true; Thread.sleep(100) }; return false }
fun main() {
    val P = SkyRadio.Pairing; val old = "1111111111111111"
    var s = SkyRadio.read()
    check("read", s.linked && s.key == old && s.band == 8 && s.ownPower == 27 && s.airPower == 27 && s.bandwidth == 3 && s.hopping == true && s.version == "CX6602N-RC_TEST" && s.profile == "2023-04")
    val g = SkyRadio.signal(); check("signal", g.size == 2 && g[0].rsrp == -80 && g[1].snr == 9 && g[0].mhz == 2476.5 && g[0].metres == 50 && g[0].errors == 4)
    check("power", SkyRadio.setPower(14) == (14 to 14)); ctl().let { check("power keeps bandwidth split, transmitter on", it["ssb"] == "3,0" && it["cfun"] == "1") }
    ctl("refuse=AT^DSSMTP%3D"); check("refused command reported", try { SkyRadio.setPower(20); false } catch (e: java.io.IOException) { true }); check("transmitter on after an error", ctl("refuse=")["cfun"] == "1"); SkyRadio.setPower(14)
    SkyRadio.setBand(4); check("band", SkyRadio.read().band == 4 && "AT^POWERCTL=1" in ctl()["log"]!!)
    SkyRadio.setChannel(5, 3); SkyRadio.read().let { check("channel: more video", it.bandwidth == 5 && it.split == 3 && it.ownPower == 14 && ctl()["ssb"] == "5,2" && it.up == 2 && ctl()["spec9"] == "0") }
    SkyRadio.setFixed(1430.5); SkyRadio.read().let { check("fixed frequency", it.hopping == false && it.fixed == 1430.5) }
    check("frequency outside the band refused", try { SkyRadio.setFixed(2450.0); false } catch (e: IllegalArgumentException) { SkyRadio.read().fixed == 1430.5 })
    SkyRadio.airUnit().let { check("air unit: version and speeds", it?.controller == "1.19" && it.serial == listOf(3, 4)) }; SkyRadio.setSpeed(0, 9); check("air unit: speed set, other port kept", SkyRadio.airUnit()?.serial == listOf(9, 4))
    SkyRadio.setEncryption(true); check("encryption on", SkyRadio.read().cipher == 2); SkyRadio.setEncryption(false); check("encryption off", SkyRadio.read().cipher == 0)
    ctl("auto=1"); SkyRadio.defaults(); SkyRadio.read().let { check("defaults", it.band == 8 && it.bandwidth == 3 && it.split == 0 && it.hopping == true && it.fixed == null) }
    Thread.sleep(6000); check("newer radio raises the power itself", SkyRadio.read().ownPower == 27 && ctl()["autopid"] == "321")
    check("limit is set again after the start", until(40000) { SkyRadio.read().ownPower == 14 && ctl()["autopid"] == "0" }); ctl("auto=0"); SkyRadio.setBand(4)
    SkyRadio.save("One", old)
    P.start(); check("pairing waits", until(5000) { P.step == SkyRadio.Pairing.Step.WAIT_SET }); check("busy: band refused", try { SkyRadio.setBand(8); false } catch (e: IllegalStateException) { true })
    P.cancel(); check("cancel restores the old key", until(8000) { !P.running } && SkyRadio.read().let { it.key == old && it.linked } && !P.interrupted())
    P.start(); until(5000) { P.step == SkyRadio.Pairing.Step.WAIT_SET }; ctl("set=1"); check("pairing completes", until(20000) { P.step == SkyRadio.Pairing.Step.DONE })
    s = SkyRadio.read(); val k1 = s.key; check("own key, linked, saved", s.linked && k1 != old && k1.length == 16 && SkyRadio.name(k1) == "Air unit 1" && ctl()["air"] == k1 && !P.interrupted())
    SkyRadio.use(old); check("other saved unit", SkyRadio.read().let { it.key == old && !it.linked }); SkyRadio.use(k1); check("and back", SkyRadio.read().linked)
    // the air unit stores the key, but its answer is lost
    ctl("lose_ok=1"); P.start(); until(5000) { P.step == SkyRadio.Pairing.Step.WAIT_SET }; ctl("set=1"); until(20000) { P.step == SkyRadio.Pairing.Step.NEW_KEY }; Thread.sleep(3000); P.cancel()
    check("lost answer: new key is found", until(30000) { P.step == SkyRadio.Pairing.Step.DONE }); s = SkyRadio.read(); check("lost answer: linked, saved", s.linked && s.key == ctl()["air"] && SkyRadio.name(s.key) != null)
    // the same without anybody cancelling, starting from a pairing that was never saved
    val u = SkyRadio.read().key; SkyRadio.remove(u); P.start(); until(5000) { P.step == SkyRadio.Pairing.Step.WAIT_SET }; ctl("set=1")
    check("lost answer: solved without help", until(45000) { P.step == SkyRadio.Pairing.Step.DONE }); s = SkyRadio.read()
    check("linked; unsaved pairing kept", s.linked && s.key == ctl()["air"] && SkyRadio.name(u) == "Previous pairing 1")
    println(if (bad == 0) "ALL OK" else "$bad FAILED"); System.exit(bad)
}
