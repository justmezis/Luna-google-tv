package pl.lunatv.update

import android.app.Activity
import android.app.AlertDialog
import android.app.PendingIntent
import android.content.Intent
import android.content.pm.PackageInstaller
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.widget.Toast
import org.json.JSONObject
import pl.lunatv.BuildConfig
import pl.lunatv.CrashLog
import pl.lunatv.Prefs
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.concurrent.Executors

/**
 * Autoaktualizacja z GitHub Releases.
 *
 * Kazde wydanie zawiera plik `update.json`:
 * `{"versionCode": 2, "versionName": "1.1.0", "apk": "luna-tv-1.1.0.apk", "sha256": "..."}`
 * oraz wskazany plik APK. Pobrany APK jest weryfikowany sumą SHA-256, a Android dodatkowo
 * sprawdza, czy jest podpisany tym samym kluczem co zainstalowana wersja.
 */
class Updater(
    private val activity: Activity,
    private val prefs: Prefs,
    private val isBusy: () -> Boolean,
) {
    data class Release(
        val versionCode: Int,
        val versionName: String,
        val apkUrl: String,
        val sha256: String,
        val notes: String,
    )

    private val executor = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    @Volatile private var running = false

    private val repo get() = BuildConfig.UPDATE_REPO.trim()

    fun checkIfDue(interactive: Boolean) {
        if (repo.isEmpty()) {
            if (interactive) toast("Aktualizacje nie są skonfigurowane w tej wersji.")
            return
        }
        if (!interactive && System.currentTimeMillis() - prefs.lastUpdateCheck < CHECK_INTERVAL_MS) return
        if (!interactive && isBusy()) return
        if (running) return
        running = true
        if (interactive) toast("Sprawdzam aktualizacje…")
        executor.execute {
            val result = runCatching { fetchLatest() }
            main.post {
                running = false
                if (activity.isFinishing || activity.isDestroyed) return@post
                result.onFailure {
                    CrashLog.write("Sprawdzanie aktualizacji nie powiodło się: $it")
                    if (interactive) toast("Nie udało się sprawdzić aktualizacji: ${it.message}")
                }
                result.onSuccess { rel -> onChecked(rel, interactive) }
            }
        }
    }

    private fun onChecked(rel: Release?, interactive: Boolean) {
        if (rel == null || rel.versionCode <= BuildConfig.VERSION_CODE) {
            prefs.lastUpdateCheck = System.currentTimeMillis()
            if (interactive) toast("Masz najnowszą wersję (${BuildConfig.VERSION_NAME}).")
            return
        }
        if (!interactive && isBusy()) return // sprobujemy przy nastepnym powrocie do aplikacji
        prefs.lastUpdateCheck = System.currentTimeMillis()
        val notes = rel.notes.trim().take(800)
        AlertDialog.Builder(activity, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle("Dostępna aktualizacja ${rel.versionName}")
            .setMessage("Masz wersję ${BuildConfig.VERSION_NAME}." + if (notes.isNotEmpty()) "\n\n$notes" else "")
            .setPositiveButton("Zainstaluj") { _, _ -> install(rel) }
            .setNegativeButton("Później", null)
            .show()
    }

    private fun install(rel: Release) {
        if (!activity.packageManager.canRequestPackageInstalls()) {
            AlertDialog.Builder(activity, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle("Wymagane uprawnienie")
                .setMessage(
                    "Aby Luna TV mogła się aktualizować, zezwól jej na instalowanie aplikacji " +
                        "z nieznanych źródeł. Po włączeniu wróć i wybierz ponownie „Sprawdź aktualizacje”."
                )
                .setPositiveButton("Otwórz ustawienia") { _, _ ->
                    runCatching {
                        activity.startActivity(
                            Intent(
                                Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                                Uri.parse("package:${activity.packageName}"),
                            )
                        )
                    }.onFailure { toast("Nie można otworzyć ustawień: ${it.message}") }
                }
                .setNegativeButton("Anuluj", null)
                .show()
            return
        }
        toast("Pobieram aktualizację ${rel.versionName}…")
        executor.execute {
            val result = runCatching {
                val file = download(rel)
                commitInstall(file)
            }
            main.post {
                result.onFailure {
                    CrashLog.write("Instalacja aktualizacji nie powiodła się: $it")
                    toast("Aktualizacja nie powiodła się: ${it.message}")
                }
            }
        }
    }

    // ---------------------------------------------------------------- siec

    private fun fetchLatest(): Release? {
        val release = JSONObject(httpGetText("https://api.github.com/repos/$repo/releases/latest"))
        val assets = release.getJSONArray("assets")
        val urls = HashMap<String, String>()
        for (i in 0 until assets.length()) {
            val a = assets.getJSONObject(i)
            urls[a.getString("name")] = a.getString("browser_download_url")
        }
        val metaUrl = urls["update.json"] ?: return null
        val meta = JSONObject(httpGetText(metaUrl))
        val apkName = meta.getString("apk")
        val apkUrl = urls[apkName] ?: error("Brak pliku $apkName w wydaniu")
        return Release(
            versionCode = meta.getInt("versionCode"),
            versionName = meta.getString("versionName"),
            apkUrl = apkUrl,
            sha256 = meta.getString("sha256").lowercase(),
            notes = release.optString("body", ""),
        )
    }

    private fun open(url: String): HttpURLConnection {
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.connectTimeout = 15_000
        conn.readTimeout = 30_000
        conn.instanceFollowRedirects = true
        conn.setRequestProperty("User-Agent", "LunaTV-Updater/${BuildConfig.VERSION_NAME}")
        conn.setRequestProperty("Accept", "application/vnd.github+json, application/octet-stream, */*")
        val code = conn.responseCode
        if (code !in 200..299) {
            conn.disconnect()
            error("HTTP $code dla $url")
        }
        return conn
    }

    private fun httpGetText(url: String): String {
        val conn = open(url)
        try {
            return conn.inputStream.bufferedReader().use { it.readText() }
        } finally {
            conn.disconnect()
        }
    }

    private fun download(rel: Release): File {
        val dir = File(activity.cacheDir, "updates").apply { mkdirs() }
        dir.listFiles()?.forEach { it.delete() }
        val file = File(dir, "update-${rel.versionCode}.apk")
        val digest = MessageDigest.getInstance("SHA-256")
        val conn = open(rel.apkUrl)
        try {
            conn.inputStream.use { input ->
                file.outputStream().use { out ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        digest.update(buf, 0, n)
                        out.write(buf, 0, n)
                    }
                }
            }
        } finally {
            conn.disconnect()
        }
        val actual = digest.digest().joinToString("") { "%02x".format(it) }
        if (actual != rel.sha256) {
            file.delete()
            error("Niezgodna suma kontrolna pobranego pliku")
        }
        return file
    }

    private fun commitInstall(file: File) {
        val installer = activity.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(activity.packageName)
            setSize(file.length())
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                // Od drugiej aktualizacji (gdy aplikacja sama jest instalatorem) Android moze nie pytac.
                setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
            }
        }
        val sessionId = installer.createSession(params)
        installer.openSession(sessionId).use { session ->
            session.openWrite("base.apk", 0, file.length()).use { out ->
                file.inputStream().use { it.copyTo(out) }
                session.fsync(out)
            }
            val intent = Intent(activity, InstallResultReceiver::class.java)
            val flags = PendingIntent.FLAG_UPDATE_CURRENT or
                (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0)
            val pending = PendingIntent.getBroadcast(activity, sessionId, intent, flags)
            session.commit(pending.intentSender)
        }
        CrashLog.write("Przekazano aktualizację do instalatora (sesja $sessionId)")
    }

    private fun toast(msg: String) = main.post { Toast.makeText(activity, msg, Toast.LENGTH_LONG).show() }

    companion object {
        private const val CHECK_INTERVAL_MS = 12 * 60 * 60 * 1000L
    }
}
