package pl.lunatv

import android.app.ActivityManager
import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.wifi.WifiManager
import android.view.InputDevice
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.Inet4Address

/** Diagnostyka jakosci polaczenia sieciowego, pamieci i kontrolerow dla cloud gamingu. */
object NetDiagnostics {

    fun run(ctx: Context, wifiLockHeld: Boolean): String = buildString {
        // 1. Typ sieci i Wi-Fi
        val cm = ctx.getSystemService(ConnectivityManager::class.java)
        val net = cm?.activeNetwork
        val caps = net?.let { cm.getNetworkCapabilities(it) }
        val isWifi = caps?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
        val isEth = caps?.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) == true

        appendLine("Sieć: " + when {
            isEth -> "Ethernet (kabel – optymalne)"
            isWifi -> "Wi-Fi"
            else -> "Inna / brak"
        })

        if (isWifi) {
            @Suppress("DEPRECATION")
            val info = ctx.applicationContext.getSystemService(WifiManager::class.java)?.connectionInfo
            if (info != null) {
                val band = if (info.frequency >= 4900) "5 GHz" else "2.4 GHz (uwaga: wolniejsze!)"
                appendLine("Wi-Fi: $band (${info.frequency} MHz), sygnał ${info.rssi} dBm, łącze ${info.linkSpeed} Mb/s")
            }
            appendLine("Tryb niskich opóźnień Wi-Fi: ${if (wifiLockHeld) "AKTYWNY" else "nieaktywny"}")
        }

        // 2. Brama domyslna (router)
        val gateway = net?.let { cm.getLinkProperties(it) }?.routes
            ?.firstOrNull { it.isDefaultRoute && it.gateway is Inet4Address }
            ?.gateway?.hostAddress

        // 3. Testy ping (8 pakietow co 0.2 s)
        appendLine()
        appendLine("Opóźnienia (ping / jitter / straty):")
        if (gateway != null) appendLine("• Router ($gateway): ${pingSummary(gateway)}")
        appendLine("• Luna (luna.amazon.pl): ${pingSummary("luna.amazon.pl")}")
        appendLine("• AWS Frankfurt: ${pingSummary("dynamodb.eu-central-1.amazonaws.com")}")

        // 4. Pamiec RAM
        val am = ctx.getSystemService(ActivityManager::class.java)
        val mi = ActivityManager.MemoryInfo()
        am?.getMemoryInfo(mi)
        appendLine()
        appendLine("RAM: wolne ${mi.availMem / (1024 * 1024)} MB / ${mi.totalMem / (1024 * 1024)} MB" +
            if (mi.lowMemory) " (NISKA PAMIĘĆ!)" else "")

        // 5. Wykryte pady
        val pads = mutableListOf<String>()
        for (id in InputDevice.getDeviceIds()) {
            val d = InputDevice.getDevice(id) ?: continue
            val isPad = (d.sources and InputDevice.SOURCE_GAMEPAD) == InputDevice.SOURCE_GAMEPAD ||
                (d.sources and InputDevice.SOURCE_JOYSTICK) == InputDevice.SOURCE_JOYSTICK
            if (isPad && !d.isVirtual && d.name != null) pads += d.name
        }
        appendLine("Kontrolery: ${if (pads.isEmpty()) "brak" else pads.joinToString(", ")}")
    }

    private fun pingSummary(host: String): String = runCatching {
        val proc = ProcessBuilder("/system/bin/ping", "-c", "8", "-i", "0.2", "-W", "2", host)
            .redirectErrorStream(true)
            .start()
        val out = BufferedReader(InputStreamReader(proc.inputStream)).readText()
        proc.waitFor()
        val loss = Regex("(\\d+)% packet loss").find(out)?.groupValues?.get(1) ?: "?"
        val rtt = Regex("rtt min/avg/max/mdev = ([\\d.]+)/([\\d.]+)/([\\d.]+)/([\\d.]+)").find(out)
        if (rtt != null) {
            val min = rtt.groupValues[1].toFloatOrNull()?.toInt() ?: 0
            val avg = rtt.groupValues[2].toFloatOrNull()?.toInt() ?: 0
            val max = rtt.groupValues[3].toFloatOrNull()?.toInt() ?: 0
            val jitter = rtt.groupValues[4].toFloatOrNull()?.toInt() ?: 0
            "śr. ${avg} ms (min $min, maks $max, jitter $jitter ms), straty $loss%"
        } else {
            "brak odpowiedzi (straty $loss%)"
        }
    }.getOrElse { "błąd testu: ${it.message}" }
}
