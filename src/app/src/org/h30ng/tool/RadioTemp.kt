package org.h30ng.tool

import java.net.InetSocketAddress
import java.net.Socket

/**
 * Temperature of the built-in Skydroid radio, and of the one in the air unit over the radio link. Their own system only gives it over the network, through the shell of its web page
 * (no password). One fixed command that only reads; writing to that file would change the radio's heat protection.
 */
object RadioTemp {
    private const val HOST = "192.168.144.66"
    private const val BODY = "FormShellcmd_Param_Shellcmd=cat%20%2Fproc%2Fdriver%2Fcomip-thermal"

    /** The Ethernet port has the radio link's address, so the radio can be reached. */
    fun reachable() = Device.ipv4("eth0")?.startsWith("192.168.144.") == true

    /** Degrees Celsius, null = no answer (it needs some seconds after switching on). Background thread. */
    fun read(host: String = HOST): Int? = try {
        Socket().use { s ->
            s.connect(InetSocketAddress(host, 80), 1500); s.soTimeout = 2500
            s.getOutputStream().write(("POST /boafrm/formShellCmdProcess HTTP/1.0\r\nHost: $host\r\nContent-Type: application/x-www-form-urlencoded\r\n" +
                "Content-Length: ${BODY.length}\r\n\r\n$BODY").toByteArray())
            val b = ByteArray(4096); var n = 0; var t: Int? = null
            while (n < b.size && t == null) {
                val k = s.getInputStream().read(b, n, b.size - n); if (k < 0) break
                n += k; t = Regex("last is (-?\\d+)\\s").find(String(b, 0, n, Charsets.ISO_8859_1))?.groupValues?.get(1)?.toInt()
            }
            t?.takeIf { it in -40..150 && it != 0 }                                            // 0 = not measured yet, just after a start
        }
    } catch (e: java.io.IOException) { null }
}
