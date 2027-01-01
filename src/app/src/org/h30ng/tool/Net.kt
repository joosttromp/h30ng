package org.h30ng.tool

import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.provider.Settings
import android.util.Log
import org.h30ng.root.Main
import java.io.File

/** Settings the boot patch reads at every start: /data/system/h30ng/boot.conf, lines "name=value". */
object BootConf {
    private val F = File("/data/system/h30ng/boot.conf")
    fun writable() = F.parentFile?.canWrite() == true
    fun all(): Map<String, String> = try {
        F.readLines().filter { '=' in it }.associate { it.substringBefore('=').trim() to it.substringAfter('=').trim() }
    } catch (e: Exception) { emptyMap() }
    fun on(name: String): Boolean? = when (all()[name]) { "on" -> true; "off" -> false; else -> null }
    /** null removes the line (= the patch's default). */
    @Synchronized fun set(name: String, value: String?) {
        val m = LinkedHashMap(all()); if (value == null) m.remove(name) else m[name] = value
        val tmp = File(F.path + ".new"); tmp.writeText(m.entries.joinToString("") { "${it.key}=${it.value}\n" })
        check(tmp.renameTo(F)) { "the setting could not be saved" }
        Log.i(Local.TAG, "boot.conf $name=${value ?: "(default)"}")
    }
}

/** How much of a USB-PD charger's rated current is asked for (boot patch 1.11+; h30ng_pd9v.sh reads it within 2 seconds). */
object PdLevel {
    const val MIN = 70; const val MAX = 100; const val DEFAULT = 85
    fun supported() = BootConf.writable() && BootInstall.has("pdlevel")
    fun percent() = BootConf.all()["pd_percent"]?.toIntOrNull()?.takeIf { it in MIN..MAX } ?: DEFAULT
    fun set(p: Int) { BootConf.set("pd_percent", if (p == DEFAULT) null else "$p"); Adb.syncOff() }
    /** What the service is doing: state, offer / target (mA), percent, learned (mA, after a cut-out). */
    fun state(): Map<String, String> = try { File("/dev/h30ng_pd").readLines().filter { '=' in it }.associate { it.substringBefore('=') to it.substringAfter('=') } } catch (e: Exception) { emptyMap() }
}

/** The boot patch's root services, started through init's control properties. */
object InitService {
    private fun ctl(what: String, name: String) =
        Class.forName("android.os.SystemProperties").getMethod("set", String::class.java, String::class.java).invoke(null, what, name)
    fun state(name: String) = Main.prop("init.svc.$name")
    fun start(name: String) = ctl("ctl.start", name)
    fun stop(name: String) = ctl("ctl.stop", name)
    /** Waits until a service reaches (or leaves) "running". */
    fun wait(name: String, running: Boolean, ms: Long): Boolean {
        val end = System.currentTimeMillis() + ms
        while (System.currentTimeMillis() < end) { if ((state(name) == "running") == running) return true; Thread.sleep(150) }
        return false
    }
    /** Runs a one-shot service to its end. */
    fun run(name: String, ms: Long): Boolean { start(name); Thread.sleep(300); return wait(name, false, ms) }
}

/** The RJ45 port, the built-in radio and Android's eth0 share one internal switch; this decides how Android uses eth0. */
object Eth {
    private val IPCONFIG = File("/data/misc/ethernet/ipconfig.txt")
    private val cr get() = Local.ctx.contentResolver
    private fun get(k: String) = Settings.System.getInt(cr, k, 0)
    private fun put(k: String, v: Int) = check(Settings.System.putInt(cr, k, v)) { "Android refused the setting $k" }

    /** true = normal Android network (DHCP), false = Skydroid radio link (fixed 192.168.144.x). */
    fun android() = on() && get("isEthernetStaticOpen") == 0
    /** Factory state on some units: Android doesn't use the port at all, so it has no address in either mode. */
    fun on() = get("isEthernetOpen") == 1

    private fun dhcp(): ByteArray = java.io.ByteArrayOutputStream().also { b -> java.io.DataOutputStream(b).run {
        writeInt(3); for (s in listOf("ipAssignment", "DHCP", "proxySettings", "NONE", "id")) writeUTF(s); writeUTF("eth0"); writeUTF("eos") } }.toByteArray()

    /** Skydroid's factory address for the radio link; its H30 tool also expects the controller there. The same on every unit. */
    private val RADIO = listOf("ethernet_static_ip" to "192.168.144.100", "ethernet_static_netmask" to "255.255.255.0", "ethernet_static_gateway" to "192.168.144.1",
        "ethernet_static_dns1" to "192.168.144.1", "ethernet_static_dns2" to "114.114.114.114")
    private fun static(): ByteArray = java.io.ByteArrayOutputStream().also { b -> java.io.DataOutputStream(b).run {
        val (ip, _, gw, dns1, dns2) = RADIO.map { it.second }
        writeInt(3); for (x in listOf("ipAssignment", "STATIC", "linkAddress", ip)) writeUTF(x); writeInt(24)
        writeUTF("gateway"); writeInt(0); writeInt(1); writeUTF(gw)
        for (x in listOf("dns", dns1, "dns", dns2, "proxySettings", "NONE", "id", "eth0", "eos")) writeUTF(x) } }.toByteArray()

    private fun store(d: ByteArray) {
        val tmp = File(IPCONFIG.path + ".new"); tmp.writeBytes(d); tmp.setReadable(false, false); tmp.setReadable(true, true)
        check(tmp.renameTo(IPCONFIG)) { "the Ethernet settings could not be saved" }
    }
    @Synchronized fun setAndroid(on: Boolean) {
        if (on) {
            put("isEthernetOpen", 0); Thread.sleep(500); store(dhcp()); put("isEthernetStaticOpen", 0); Thread.sleep(500); put("isEthernetOpen", 1)
        } else {
            put("isEthernetOpen", 0); Thread.sleep(500)
            for ((k, v) in RADIO) check(Settings.System.putString(cr, k, v)) { "Android refused the setting $k" }
            store(static())
            put("isEthernetStaticOpen", 1); Thread.sleep(500); put("isEthernetOpen", 1)     // always on: the unit's own setting may have been off
        }
        Log.i(Local.TAG, "ethernet ${if (on) "Android network" else "radio link"}")
    }

    fun mac() = try { File("/sys/class/net/eth0/address").readText().trim() } catch (e: Exception) { "" }
    fun fixedMac() = BootConf.all()["eth_mac"]
    /** On: keep the address the port has now. Off: random again from the next start (the chip has none of its own). */
    fun fixMac(on: Boolean) {
        if (!on) { BootConf.set("eth_mac", null); return }
        val m = mac().lowercase()
        require(Regex("[0-9a-f][26ae](:[0-9a-f]{2}){5}").matches(m)) { if (m.isEmpty()) "the Ethernet port is off" else "this address cannot be fixed: $m" }
        BootConf.set("eth_mac", m); InitService.start("h30ng_mac")
    }
}

/** SSH server of the boot patch: root login, by key and/or by a password the user chooses. Off by default. */
object Ssh {
    private val DIR = File("/data/system/h30ng/ssh")
    private val KEYS = File(DIR, "authorized_keys"); private val PW = File(DIR, "password")
    fun running() = InitService.state("h30ng_ssh") == "running"
    fun hasPassword() = PW.length() > 0
    fun keys(): List<String> = try { KEYS.readLines().map { it.trim() }.filter { it.isNotEmpty() } } catch (e: Exception) { emptyList() }
    fun fingerprint() = try { File(DIR, "fingerprint").readText().trim() } catch (e: Exception) { "" }

    private fun write(f: File, s: String) {
        DIR.mkdirs(); DIR.setWritable(false, false); DIR.setWritable(true, true); DIR.setReadable(false, false); DIR.setReadable(true, true); DIR.setExecutable(false, false); DIR.setExecutable(true, true)
        val tmp = File(f.path + ".new"); tmp.createNewFile(); tmp.setReadable(false, false); tmp.setReadable(true, true); tmp.writeText(s)
        check(tmp.renameTo(f)) { "could not be saved" }
    }
    fun setPassword(pw: String?) {
        if (pw == null) { PW.delete(); reload(); return }
        require(pw.length >= 8) { "use at least 8 characters" }
        val salt = ByteArray(16).also { java.security.SecureRandom().nextBytes(it) }; val n = 60000
        val h = javax.crypto.SecretKeyFactory.getInstance("PBKDF2withHmacSHA256")
            .generateSecret(javax.crypto.spec.PBEKeySpec(pw.toCharArray(), salt, n, 256)).encoded
        fun hex(b: ByteArray) = b.joinToString("") { "%02x".format(it) }
        write(PW, "h30$$n$${hex(salt)}$${hex(h)}\n"); reload()
    }
    fun addKeys(text: String): Int {
        val ok = text.lines().map { it.trim() }.filter { Regex("(ssh-ed25519|ssh-rsa|ecdsa-sha2-nistp(256|384|521)) [A-Za-z0-9+/=]{40,}( .*)?").matches(it) }
        require(ok.isNotEmpty()) { "no public key found (a line that starts with ssh-ed25519, ssh-rsa or ecdsa-…)" }
        val all = (keys() + ok).distinct(); write(KEYS, all.joinToString("\n", postfix = "\n")); reload(); return ok.size
    }
    fun clearKeys() { KEYS.delete(); reload() }

    /** The server reads its files when it starts. */
    private fun reload() {
        if (!running()) return
        if (hasPassword() || keys().isNotEmpty()) { InitService.stop("h30ng_ssh"); InitService.wait("h30ng_ssh", false, 4000); InitService.start("h30ng_ssh") } else set(false)
    }
    fun set(on: Boolean) {
        if (on) require(hasPassword() || keys().isNotEmpty()) { "a password or key is required first" }
        BootConf.set("ssh", if (on) "on" else "off")
        if (on) { InitService.start("h30ng_ssh"); check(InitService.wait("h30ng_ssh", true, 8000)) { "the SSH server did not start" } }
        else { InitService.stop("h30ng_ssh"); InitService.wait("h30ng_ssh", false, 4000) }
    }
}

/** Small resource add-ons (overlays) the app installs itself: they only replace values in Android's own screens. */
object Overlays {
    const val LABEL = "com.h30ng.overlay.chargelabel"
    fun installed(pkg: String) = try { Local.ctx.packageManager.getPackageInfo(pkg, 0); true } catch (e: Exception) { false }
    fun install(pkg: String, asset: String) {
        if (installed(pkg)) return
        val apk = Local.ctx.assets.open(asset).use { it.readBytes() }
        // Through the installer service: `cmd package install` is only allowed for the shell on Android build 20230908.
        val ctx = Local.ctx; val action = "org.h30ng.tool.ADDON_RESULT"; val done = java.util.concurrent.CountDownLatch(1); var msg = "no answer"
        val rec = object : android.content.BroadcastReceiver() { override fun onReceive(c: Context, i: Intent) {
            msg = i.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE) ?: "status ${i.getIntExtra(PackageInstaller.EXTRA_STATUS, -1)}"; done.countDown() } }
        ctx.registerReceiver(rec, android.content.IntentFilter(action), "android.permission.INSTALL_PACKAGES", null)
        try {
            val inst = ctx.packageManager.packageInstaller
            val id = inst.createSession(PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply { setAppPackageName(pkg) })
            inst.openSession(id).use { s ->
                s.openWrite("addon.apk", 0, apk.size.toLong()).use { it.write(apk); s.fsync(it) }
                s.commit(android.app.PendingIntent.getBroadcast(ctx, id, Intent(action).setPackage(ctx.packageName), android.app.PendingIntent.FLAG_UPDATE_CURRENT).intentSender)
            }
            done.await(300, java.util.concurrent.TimeUnit.SECONDS)
        } finally { ctx.unregisterReceiver(rec) }
        check(installed(pkg)) { "add-on not installed: $msg" }
    }
    fun enable(pkg: String, on: Boolean) {
        if (!on && !installed(pkg)) return
        val r = Local.run(20, "cmd", "overlay", if (on) "enable" else "disable", pkg)
        Log.i(Local.TAG, "overlay $pkg $on: ${r.first} ${r.second}"); check(r.first == 0) { "add-on: ${r.second}" }
    }
}

/** Android's "Charging slowly / rapidly" limits that fit the H30 (10 and 20 W). */
object ChargeLabel {
    fun sync() {
        if (!Local.isSystem || !BootInstall.has("label") || Local.ctx.getSharedPreferences("h30ng", 0).getBoolean("label_done", false)) return
        // Google's Play Protect can ask the user about it, so not at every start: once per version of this app.
        val sp = Local.ctx.getSharedPreferences("h30ng", 0); val me = Local.ctx.packageManager.getPackageInfo(Local.ctx.packageName, 0).lastUpdateTime
        if (sp.getLong("label_try", 0) == me && !Overlays.installed(Overlays.LABEL)) return
        sp.edit().putLong("label_try", me).apply()
        try { Overlays.install(Overlays.LABEL, "h30ng_label.apk"); Overlays.enable(Overlays.LABEL, true)
            Local.ctx.getSharedPreferences("h30ng", 0).edit().putBoolean("label_done", true).apply()
        } catch (e: Exception) { Log.w(Local.TAG, "charge label: $e") }
    }
}

/** "Save diagnostics": what the system user can read, plus the kernel log through the boot patch. The logs can contain network names. */
object Diagnostics {
    fun save(): String {
        val name = "H30NG_diagnostics_" + java.text.SimpleDateFormat("yyyyMMdd_HHmmss", java.util.Locale.US).format(java.util.Date()) + ".zip"
        val f = File(android.os.Environment.getExternalStoragePublicDirectory(android.os.Environment.DIRECTORY_DOWNLOADS), name)
        val sh = linkedMapOf(
            "version.txt" to "getprop ro.build.display.id; getprop ro.boot.slot_suffix; cat /proc/version; uptime; cat /data/system/h30ng/running_boot; grep -v eth_mac /data/system/h30ng/boot.conf",
            "services.txt" to "getprop | grep init.svc", "memory.txt" to "cat /proc/meminfo; df -h",
            "power.txt" to "for p in /sys/class/power_supply/*; do echo \"== \$p\"; cat \$p/uevent; done",
            "thermal.txt" to "for t in /sys/class/thermal/thermal_zone*; do echo \"\$(cat \$t/type) \$(cat \$t/temp)\"; done",
            "usb.txt" to "for d in /sys/bus/usb/devices/*; do [ -f \$d/idVendor ] && echo \"\$(cat \$d/idVendor):\$(cat \$d/idProduct) \$(cat \$d/speed) \$(cat \$d/product)\"; done",
            "network.txt" to "ip route; cat /proc/net/dev", "processes.txt" to "ps -A -o USER,PID,NAME", "logcat.txt" to "logcat -d -t 4000 -b main,system,crash")
        if (BootInstall.has("dmesg")) { InitService.run("h30ng_dmesg", 8000); sh["dmesg.txt"] = "cat /data/system/h30ng/dmesg.txt; rm /data/system/h30ng/dmesg.txt" }
        f.parentFile?.mkdirs()
        java.util.zip.ZipOutputStream(f.outputStream()).use { z -> for ((n, c) in sh) {
            z.putNextEntry(java.util.zip.ZipEntry(n)); z.write(Local.run(25, "sh", "-c", c).second.toByteArray()); z.closeEntry() } }
        return "Saved in Downloads: $name (${f.length() / 1024} KB)" + if (BootInstall.has("dmesg")) "" else ". Kernel log not included: H30NG boot patch required."
    }
}

/** The VPN app in use (WireGuard, Tailscale, ...). Android allows one at a time. "Connected" means that the tunnel is up, not that the other side answers. */
object Vpn {
    data class State(val app: String, val address: String)
    fun state(): State? = try {
        val cm = Local.ctx.getSystemService(android.net.ConnectivityManager::class.java)
        cm.allNetworks.firstOrNull { cm.getNetworkCapabilities(it)?.hasTransport(android.net.NetworkCapabilities.TRANSPORT_VPN) == true }?.let { n ->
            val a = cm.getLinkProperties(n)?.linkAddresses.orEmpty().map { it.address }
            State(app(cm), (a.firstOrNull { it is java.net.Inet4Address } ?: a.firstOrNull())?.hostAddress.orEmpty())
        }
    } catch (e: Exception) { null }
    private fun app(cm: android.net.ConnectivityManager): String = try {
        val svc = cm.javaClass.getDeclaredField("mService").apply { isAccessible = true }.get(cm)!!
        val c = svc.javaClass.getMethod("getVpnConfig", Int::class.java).apply { isAccessible = true }.invoke(svc, 0)!!
        label(c.javaClass.getField("user").get(c) as String)
    } catch (e: Exception) { android.util.Log.w(Local.TAG, "vpn app: $e"); "" }
    private fun label(pkg: String) = Local.ctx.packageManager.let { it.getApplicationLabel(it.getApplicationInfo(pkg, 0)).toString() }
    /** Installed VPN apps that can be opened: package to name. */
    fun apps(): List<Pair<String, String>> = Local.ctx.packageManager.let { pm ->
        pm.queryIntentServices(android.content.Intent("android.net.VpnService"), 0).map { it.serviceInfo.packageName }.distinct()
            .filter { pm.getLaunchIntentForPackage(it) != null }.map { it to label(it) }.sortedBy { it.second } }
}

/** Network page. The VPN app does the work; this only shows the state and the way to it. */
class VpnCard(act: MainActivity) : WorkCard(act, "VPN") {
    private val app = Ui.kvRow(act, "App", "–"); private val addr = Ui.kvRow(act, "Address", "–", last = true)
    private val buttons = Ui.vbox(act, 10)
    private var shown: List<Pair<String, String>>? = null
    @Volatile private var busy = false
    init { view.addView(app); view.addView(addr); view.addView(buttons) }
    private fun open(i: android.content.Intent?) = try { act.startActivity(i!!) } catch (e: Exception) {
        android.widget.Toast.makeText(act, "Not available on this controller", android.widget.Toast.LENGTH_LONG).show() }
    override fun refresh() {
        if (busy) return; busy = true
        Thread {
            val s = Vpn.state(); val l = try { Vpn.apps() } catch (e: Exception) { emptyList() }
            act.runOnUiThread { busy = false
                app.findViewWithTag<android.widget.TextView>("value").text = s?.app?.ifEmpty { null } ?: when (l.size) { 0 -> "not installed"; 1 -> l[0].second; else -> "${l.size} installed" }
                addr.findViewWithTag<android.widget.TextView>("value").text = if (s == null) "not connected" else s.address.ifEmpty { "connected" }
                if (l != shown) { shown = l; buttons.removeAllViews()
                    val all = l.map { (p, n) -> Ui.button(act, "Open $n") { open(act.packageManager.getLaunchIntentForPackage(p)) } } +
                        Ui.button(act, "Android VPN settings…") { open(android.content.Intent("android.net.vpn.SETTINGS")) }
                    all.chunked(2).forEach { c -> val r = Ui.hbox(act, 10); c.forEach { b -> r.addView(b) }; buttons.addView(r) } }
            }
        }.start()
    }
}
