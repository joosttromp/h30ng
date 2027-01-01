package org.h30ng.tool

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.location.GnssStatus
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Bundle
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.util.Log

/**
 * State of the controller's own GPS: satellites and accuracy, for the overview. The position itself is never read, kept or
 * logged here. Only the GPS chip is used; Android's network location goes through Baidu on Skydroid's builds.
 */
object Gps {
    private val lm get() = Local.ctx.getSystemService(LocationManager::class.java)
    private fun now() = SystemClock.elapsedRealtime()
    @Volatile var used = 0; private set
    @Volatile var seen = 0; private set
    @Volatile private var accuracy = 0f
    @Volatile private var statusAt = 0L
    @Volatile private var fixAt = 0L
    /** The chip is working, for us or for another app. */
    val running get() = statusAt != 0L && now() - statusAt < 5000
    /** Accuracy in metres (68 % of the time within it), null = no position now. */
    val metres: Float? get() = if (running && fixAt != 0L && now() - fixAt < 5000 && accuracy > 0) accuracy else null
    fun enabled() = try { lm.isProviderEnabled(LocationManager.GPS_PROVIDER) } catch (e: Exception) { false }

    private val status = object : GnssStatus.Callback() {
        override fun onSatelliteStatusChanged(s: GnssStatus) { seen = (0 until s.satelliteCount).count { s.getCn0DbHz(it) > 0f }; used = (0 until s.satelliteCount).count { s.usedInFix(it) }; statusAt = now() }
        override fun onStopped() { statusAt = 0; fixAt = 0; used = 0; seen = 0 }
    }
    private fun listener() = object : LocationListener {
        override fun onLocationChanged(l: Location) { if (l.provider == LocationManager.GPS_PROVIDER && l.hasAccuracy()) { accuracy = l.accuracy; fixAt = now() } }
        override fun onStatusChanged(p: String?, s: Int, b: Bundle?) {}
        override fun onProviderEnabled(p: String?) {}
        override fun onProviderDisabled(p: String?) {}
    }
    private val passive = listener(); private val active = listener()
    private val users = HashSet<String>()

    /** Listens along; "keep" also runs the chip, "page" only looks at what other apps have started. Main thread. */
    fun hold(who: String) { try {
        if (!users.add(who)) return
        if (users.size == 1) lm.registerGnssStatusCallback(status)
        if (who == KEEP) lm.requestLocationUpdates(LocationManager.GPS_PROVIDER, 1000, 0f, active, Looper.getMainLooper())
        else lm.requestLocationUpdates(LocationManager.PASSIVE_PROVIDER, 0, 0f, passive, Looper.getMainLooper())
    } catch (e: Exception) { Log.w(Local.TAG, "gps: $e") } }
    fun release(who: String) { try {
        if (!users.remove(who)) return
        lm.removeUpdates(if (who == KEEP) active else passive)
        if (users.isEmpty()) { lm.unregisterGnssStatusCallback(status); statusAt = 0; fixAt = 0 }
    } catch (e: Exception) { Log.w(Local.TAG, "gps: $e") } }

    const val KEEP = "keep"
    private fun prefs(c: Context) = c.getSharedPreferences("h30ng", 0)
    fun kept(c: Context) = prefs(c).getBoolean("gps_keep", false)
    fun setKept(c: Context, on: Boolean) { prefs(c).edit().putBoolean("gps_keep", on).apply(); sync(c) }
    /** Also after a start of the controller and an update of the app. */
    fun sync(c: Context) { val i = Intent(c, GpsService::class.java); if (Local.isSystem && kept(c)) c.startForegroundService(i) else c.stopService(i) }
}

/** Keeps the GPS chip working, also with another app in front, so that a position is there at once. */
class GpsService : Service() {
    override fun onBind(i: Intent?): IBinder? = null
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        Local.init(this)
        getSystemService(NotificationManager::class.java).createNotificationChannel(NotificationChannel("gps", "GPS kept active", NotificationManager.IMPORTANCE_LOW))
        val open = PendingIntent.getActivity(this, 3, Intent(this, MainActivity::class.java).putExtra("page", "overview"), PendingIntent.FLAG_UPDATE_CURRENT)
        startForeground(3, Notification.Builder(this, "gps").setSmallIcon(R.drawable.ic_link).setContentIntent(open)
            .setContentTitle("GPS kept active").setContentText("Can be disabled on the H30NG overview page").build())
        Gps.hold(Gps.KEEP)
        return START_STICKY
    }
    override fun onDestroy() { Gps.release(Gps.KEEP) }
}
