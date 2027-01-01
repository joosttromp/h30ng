package org.h30ng.tool

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.ParcelFileDescriptor
import android.util.Log

/**
 * Internet sharing with the computer on the USB port. Android has a USB function that is used whenever a computer is connected
 * (kept over restarts); Skydroid sets it to "rndis" = sharing. Off = no USB network at all, so the computer uses its own internet
 * at once. Only stopping the routing is not enough: the computer then keeps using a dead connection. adb is a separate function.
 */
object Share {
    private const val RNDIS = 32L; private const val NONE = 0L                // UsbManager.FUNCTION_*
    private val cm get() = Local.ctx.getSystemService(ConnectivityManager::class.java)
    private val usb get() = Local.ctx.getSystemService(UsbManager::class.java)
    private val prefs get() = Local.ctx.getSharedPreferences("h30ng", Context.MODE_PRIVATE)
    fun on() = prefs.getBoolean("share_usb", true)                            // as from the factory
    fun mobile() = prefs.getBoolean("share_mobile", false)

    data class State(val computer: Boolean, val shared: Boolean, val source: String, val blocked: Boolean)
    @Volatile private var blockedAt = ""                                      // networks at the moment mobile data was refused
    @Volatile private var started = false                                     // once per connection: a later choice for files stays

    private fun get(m: String) = UsbManager::class.java.getMethod(m).invoke(usb) as Long
    private fun put(m: String, f: Long) { UsbManager::class.java.getMethod(m, Long::class.java).invoke(usb, f); Log.i(Local.TAG, "$m $f") }
    private fun now() = get("getCurrentFunctions")
    private fun computer() = Local.ctx.registerReceiver(null, IntentFilter("android.hardware.usb.action.USB_STATE"))?.getBooleanExtra("connected", false) == true
    /** The connected networks, e.g. "cell wifi". */
    private fun nets() = cm.allNetworks.mapNotNull { cm.getNetworkCapabilities(it) }.filter { it.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) }.mapNotNull { when {
        it.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "wifi"; it.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "cell"
        it.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "eth"; else -> null } }.distinct().sorted().joinToString(" ")
    /** The network Android uses for sharing at this moment; only its own report tells. */
    private fun upstream(): String = try {
        val b = Class.forName("android.os.ServiceManager").getMethod("getService", String::class.java).invoke(null, "connectivity") as IBinder
        val (r, w) = ParcelFileDescriptor.createPipe()
        Thread { try { b.dump(w.fileDescriptor, arrayOf("tethering")) } catch (e: Exception) { Log.w(Local.TAG, "sharing: $e") } finally { w.close() } }.start()
        val t = ParcelFileDescriptor.AutoCloseInputStream(r).bufferedReader().use { it.readText() }
        t.lineSequence().firstOrNull { "Current upstream interface" in it }.orEmpty().substringAfter('[', "").substringBefore(']')
    } catch (e: Exception) { "" }

    /** The watcher is only needed when a SIM card could be used without permission. */
    fun watch() = on() && !mobile() && Mobile.sim()

    /** Makes Android do what was chosen. [user] = the switch was touched; otherwise another USB function chosen by the user (files) stays. */
    @Synchronized fun apply(user: Boolean = false) {
        if (!Local.isSystem) return
        // With the watcher Android itself starts nothing: sharing only begins after the check, also right after a restart
        val std = if (on() && !watch()) RNDIS else NONE
        val old = get("getScreenUnlockedFunctions")
        if (old != std && (old == RNDIS || old == NONE || user)) { put("setScreenUnlockedFunctions", std); Thread.sleep(500) }
        val c = Local.ctx; val svc = Intent(c, ShareService::class.java)
        if (watch()) c.startForegroundService(svc) else c.stopService(svc)
        check()
    }
    @Synchronized fun check() {
        val f = now(); val n = nets(); val pc = computer()
        if (!pc || f == RNDIS) started = pc
        if (!on()) { if (f == RNDIS) put("setCurrentFunctions", NONE); return }
        val refused = !mobile() && (("cell" in n && "wifi" !in n) || (f == RNDIS && "rmnet" in upstream()))
        if (f == RNDIS && refused) { blockedAt = n; started = false; put("setCurrentFunctions", NONE) }
        else if ((f == NONE || !started) && f != RNDIS && !refused && pc && blockedAt != n) { blockedAt = ""; started = true; put("setCurrentFunctions", RNDIS) }
    }
    fun set(on: Boolean) { prefs.edit().putBoolean("share_usb", on).apply(); blockedAt = ""; started = false; apply(true) }
    fun setMobile(on: Boolean) { prefs.edit().putBoolean("share_mobile", on).apply(); blockedAt = ""; started = false; apply(true) }

    fun state(): State {
        val pc = computer(); val s = now() == RNDIS; val up = if (s) upstream() else ""
        return State(pc, s, when { "wlan" in up -> "Wi-Fi"; "rmnet" in up -> "mobile network"; "eth" in up && Eth.android() -> "Ethernet"; else -> "" },
            on() && !mobile() && !s && "cell" in nets())
    }
}

/** Keeps the computer off the mobile network. Android only reports network changes to an app that is running. */
class ShareService : Service() {
    private val th = HandlerThread("share").apply { start() }
    private val h by lazy { Handler(th.looper) }
    private val job = Runnable { try { Share.check() } catch (e: Exception) { Log.w(Local.TAG, "sharing: $e") } }
    private val later = Runnable { job.run() }
    private fun soon() { h.removeCallbacks(job); h.removeCallbacks(later); h.postDelayed(job, 300); h.postDelayed(later, 4000) }
    private val rx = object : BroadcastReceiver() { override fun onReceive(c: Context, i: Intent) = soon() }
    override fun onBind(i: Intent?): IBinder? = null
    override fun onCreate() {
        super.onCreate(); Local.init(this)
        getSystemService(NotificationManager::class.java).createNotificationChannel(NotificationChannel("share", "Internet sharing", NotificationManager.IMPORTANCE_MIN))
        startForeground(5, Notification.Builder(this, "share").setSmallIcon(R.drawable.ic_network).setContentTitle("Internet sharing over USB").setContentText("Mobile data is not shared").build())
        registerReceiver(rx, IntentFilter().apply { addAction(ConnectivityManager.CONNECTIVITY_ACTION); addAction("android.net.conn.TETHER_STATE_CHANGED"); addAction("android.hardware.usb.action.USB_STATE") }, null, h)
    }
    override fun onStartCommand(i: Intent?, f: Int, id: Int): Int { soon(); return START_STICKY }
    override fun onDestroy() { unregisterReceiver(rx); th.quitSafely(); super.onDestroy() }
}
