package org.h30ng.tool

import android.content.Context
import android.provider.Settings.Global
import android.telephony.ServiceState
import android.telephony.SubscriptionManager
import android.telephony.TelephonyManager
import android.util.Log
import org.json.JSONObject
import java.net.Inet4Address
import java.net.NetworkInterface

/**
 * The phone modem inside the Snapdragon (4G with a SIM card), through Android's own telephony. Not the Skydroid radio.
 * Deliberately leaves out everything that identifies the SIM, the modem or the place (IMEI, number, cell).
 */
object Mobile {
    private val tm get() = Local.ctx.getSystemService(TelephonyManager::class.java)

    /** Slot whose SIM is in use: a ready one first, then one that needs something (PIN); null = no SIM. */
    private fun slot(): Int? {
        val s = (0 until tm.phoneCount).associateWith { tm.getSimState(it) }
        return s.entries.firstOrNull { it.value == TelephonyManager.SIM_STATE_READY }?.key
            ?: s.entries.firstOrNull { it.value !in listOf(TelephonyManager.SIM_STATE_ABSENT, TelephonyManager.SIM_STATE_UNKNOWN, TelephonyManager.SIM_STATE_NOT_READY) }?.key
    }
    fun sim() = try { slot() != null } catch (e: Exception) { false }
    private fun of(slot: Int): Pair<Int, TelephonyManager>? =
        Local.ctx.getSystemService(SubscriptionManager::class.java).getActiveSubscriptionInfoForSimSlotIndex(slot)
            ?.subscriptionId?.let { it to tm.createForSubscriptionId(it) }

    private fun generation(type: Int) = when (type) {
        TelephonyManager.NETWORK_TYPE_LTE, 19 -> "4G"                               // 19 = LTE with carrier aggregation
        TelephonyManager.NETWORK_TYPE_UMTS, TelephonyManager.NETWORK_TYPE_HSDPA, TelephonyManager.NETWORK_TYPE_HSUPA,
        TelephonyManager.NETWORK_TYPE_HSPA, TelephonyManager.NETWORK_TYPE_HSPAP, TelephonyManager.NETWORK_TYPE_TD_SCDMA -> "3G"
        TelephonyManager.NETWORK_TYPE_GPRS, TelephonyManager.NETWORK_TYPE_EDGE, TelephonyManager.NETWORK_TYPE_GSM -> "2G"
        else -> ""
    }

    private fun address(): String? = try {
        NetworkInterface.getNetworkInterfaces().toList().filter { it.name.startsWith("rmnet_data") && it.isUp }
            .flatMap { it.inetAddresses.toList() }.firstOrNull { it is Inet4Address }?.hostAddress
    } catch (e: Exception) { null }

    fun read(): JSONObject {
        val o = JSONObject()
        try {
            if (tm.phoneType == TelephonyManager.PHONE_TYPE_NONE && tm.phoneCount == 0) return o.put("modem", false)
            o.put("modem", Device.prop("gsm.version.baseband").isNotEmpty())
            o.put("airplane", android.provider.Settings.Global.getInt(Local.ctx.contentResolver, "airplane_mode_on", 0) == 1)
            val s = slot()
            if (s == null) {
                // Without a SIM the modem still looks around; "emergency only" means that it hears a network.
                val st = tm.serviceState
                val reach = st != null && (st.state == ServiceState.STATE_EMERGENCY_ONLY || try { ServiceState::class.java.getMethod("isEmergencyOnly").invoke(st) == true } catch (e: Exception) { false })
                return o.put("sim", "none").put("reach", reach)
            }
            o.put("sim", when (tm.getSimState(s)) {
                TelephonyManager.SIM_STATE_READY -> "ready"
                TelephonyManager.SIM_STATE_PIN_REQUIRED -> "pin"
                TelephonyManager.SIM_STATE_PUK_REQUIRED -> "puk"
                TelephonyManager.SIM_STATE_NETWORK_LOCKED -> "locked"
                else -> "error" })
            val (sub, t) = of(s) ?: return o
            val st = t.serviceState
            o.put("in_service", st?.state == ServiceState.STATE_IN_SERVICE).put("roaming", st?.roaming == true)
            o.put("operator", t.networkOperatorName.orEmpty()).put("type", generation(t.dataNetworkType))
            t.signalStrength?.let { g ->
                o.put("level", g.level)
                (try { g.javaClass.getMethod("getDbm").invoke(g) as Int } catch (e: Exception) { 0 }).takeIf { it in -140..-20 }?.let { o.put("dbm", it) }
            }
            o.put("data", t.isDataEnabled).put("connected", t.dataState == TelephonyManager.DATA_CONNECTED)
            o.put("data_roaming", roaming(sub))
            address()?.let { o.put("ip", it) }
        } catch (e: Exception) { Log.w(Local.TAG, "mobile: $e"); o.put("error", e.message ?: e.toString()) }
        return o
    }

    private fun active() = slot()?.let { of(it) } ?: throw IllegalStateException("no usable SIM card")
    fun setData(on: Boolean) { active().second.isDataEnabled = on; Log.i(Local.TAG, "mobile data $on") }
    /** Android 9 has no function for this: the modem service watches the setting, one per SIM on a controller with two slots. */
    private fun roamingKey(sub: Int) = "data_roaming" + if (tm.phoneCount > 1) "$sub" else ""
    private fun roaming(sub: Int) = Global.getInt(Local.ctx.contentResolver, roamingKey(sub), 0) == 1
    fun setRoaming(on: Boolean) {
        val sub = active().first
        check(Global.putInt(Local.ctx.contentResolver, roamingKey(sub), if (on) 1 else 0)) { "The setting was not accepted" }
        Log.i(Local.TAG, "data roaming $on")
    }

    /** One short line, for the overview. The flag says whether it is a working connection. */
    fun line(m: JSONObject?): Pair<String, Boolean> = when {
        m == null || !m.optBoolean("modem") -> "not available" to false
        m.optBoolean("airplane") -> "airplane mode" to false
        m.optString("sim") == "none" -> "no SIM card" to false
        m.optString("sim") == "pin" -> "SIM PIN required" to false
        m.optString("sim") != "ready" -> "SIM not usable" to false
        !m.optBoolean("in_service") -> "searching" to false
        else -> listOf(m.optString("operator"), m.optString("type"), if (m.optBoolean("data")) "" else "data off")
            .filter { it.isNotEmpty() }.joinToString(" · ").ifEmpty { "connected" } to m.optBoolean("connected")
    }
}

/** Network page: SIM, network, signal and the two data switches. PIN and APN are Android's own screens. */
class MobileCard(private val act: MainActivity) {
    private val p = Theme.p
    val view: android.widget.LinearLayout = Ui.card(act, gapDp = 8)
    private val v = HashMap<String, android.widget.TextView>()
    private val data = ToggleRow(act, "Mobile data", "Used when Ethernet and Wi-Fi have no internet access") { on -> bg { Mobile.setData(on) } }
    private val roam = ToggleRow(act, "Data while roaming", "Additional charges may apply") { on -> bg { Mobile.setRoaming(on) } }
    private val note = Ui.text(act, "", 13f, 400, p.muted)
    private val apn = Ui.button(act, "Access point (APN)…") { open(android.provider.Settings.ACTION_APN_SETTINGS) }
    private var busy = false
    private val needSim = ArrayList<android.view.View>()     // left out while there is no SIM card

    init {
        view.addView(Ui.h2(act, "Mobile network (4G)"))
        val keys = listOf("SIM card", "Network", "Signal", "Address")
        keys.forEachIndexed { i, k -> val r = Ui.kvRow(act, k, "–", last = i == keys.size - 1); v[k] = r.findViewWithTag("value"); view.addView(r); if (i >= 2) needSim += r }
        needSim += data.view; needSim += roam.view; needSim += apn
        view.addView(data.view); view.addView(roam.view)
        val b = Ui.hbox(act, 10); b.addView(apn); view.addView(b); view.addView(note)
    }
    private fun open(action: String) = try { act.startActivity(android.content.Intent(action)) } catch (e: Exception) {
        android.widget.Toast.makeText(act, "This Android version has no such settings page", android.widget.Toast.LENGTH_LONG).show() }
    private fun bg(f: () -> Unit) { busy = true
        Thread { val e = try { f(); Thread.sleep(700); null } catch (x: Exception) { (x.cause ?: x).message ?: x.toString() }
            act.runOnUiThread { busy = false; if (e != null) android.widget.Toast.makeText(act, e, android.widget.Toast.LENGTH_LONG).show() } }.start() }

    fun update(m: JSONObject?) {
        if (busy) return
        val sim = m?.optString("sim").orEmpty(); val ready = sim == "ready"; val on = m?.optBoolean("in_service") == true
        v["SIM card"]?.text = when (sim) { "ready" -> "ready"; "none" -> "not inserted"; "pin" -> "PIN required"; "puk" -> "blocked (PUK)"; "locked" -> "locked to another operator"; "error" -> "not readable"; else -> "–" }
        v["Network"]?.text = when { m == null || !m.optBoolean("modem") -> "no modem detected"; m.optBoolean("airplane") -> "airplane mode"
            on -> listOf(m.optString("operator"), m.optString("type"), if (m.optBoolean("roaming")) "roaming" else "").filter { it.isNotEmpty() }.joinToString(" · ").ifEmpty { "connected" }
            sim == "none" -> if (m.optBoolean("reach")) "available, SIM required" else "not available"
            else -> "searching" }
        v["Signal"]?.text = if (on && m!!.has("level")) listOf("weak", "weak", "fair", "good", "very good")[m.optInt("level").coerceIn(0, 4)] + (if (m.has("dbm")) " · ${m.getInt("dbm")} dBm" else "") else "–"
        v["Address"]?.text = m?.optString("ip").orEmpty().ifEmpty { "none" }
        for (x in needSim) x.visibility = if (sim == "none") android.view.View.GONE else android.view.View.VISIBLE
        for (t in listOf(data, roam)) t.toggle.isEnabled = ready
        data.toggle.set(ready && m!!.optBoolean("data")); roam.toggle.set(ready && m!!.optBoolean("data_roaming"))
        apn.isEnabled = ready; apn.alpha = if (ready) 1f else 0.4f
        note.text = when (sim) { "none" -> "Switch off the controller before inserting a SIM card."
            "pin" -> "Enter the PIN on the Android lock screen."
            else -> "" }
        note.visibility = if (note.text.isEmpty()) android.view.View.GONE else android.view.View.VISIBLE
    }
}
