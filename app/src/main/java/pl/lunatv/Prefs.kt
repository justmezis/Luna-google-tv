package pl.lunatv

import android.content.Context

class Prefs(ctx: Context) {
    private val sp = ctx.getSharedPreferences("lunatv", Context.MODE_PRIVATE)

    var startUrl: String
        get() = sp.getString("startUrl", DEFAULT_URL) ?: DEFAULT_URL
        set(v) = sp.edit().putString("startUrl", v).apply()

    var uaMode: Int
        get() = sp.getInt("uaMode", UserAgents.DESKTOP)
        set(v) = sp.edit().putInt("uaMode", v).apply()

    /** 0 = 1080p (1920px), 1 = 720p (1280px), 2 = domyslna systemu. */
    var uiScaleMode: Int
        get() = sp.getInt("uiScaleMode", SCALE_1080P)
        set(v) = sp.edit().putInt("uiScaleMode", v).apply()

    /** Preferowany kodek wideo WebRTC (0=Auto, 1=VP8, 2=VP9, 3=H265, 4=AV1, 5=H264). */
    var codecMode: Int
        get() = sp.getInt("codecMode", CODEC_AUTO)
        set(v) = sp.edit().putInt("codecMode", v).apply()

    var cursorMode: Boolean
        get() = sp.getBoolean("cursorMode", false)
        set(v) = sp.edit().putBoolean("cursorMode", v).apply()

    /** false = przycisk Wstecz otwiera menu (bezpieczne w trakcie gry), true = cofa strone. */
    var backNavigates: Boolean
        get() = sp.getBoolean("backNavigates", false)
        set(v) = sp.edit().putBoolean("backNavigates", v).apply()

    var lastUpdateCheck: Long
        get() = sp.getLong("lastUpdateCheck", 0L)
        set(v) = sp.edit().putLong("lastUpdateCheck", v).apply()

    companion object {
        const val DEFAULT_URL = "https://luna.amazon.pl/"
        const val SCALE_1080P = 0
        const val SCALE_720P = 1
        const val SCALE_DEFAULT = 2

        val SCALE_LABELS = arrayOf(
            "1080p – pełny ekran TV (zalecane)",
            "720p – większy interfejs",
            "Domyślna systemu",
        )

        const val CODEC_AUTO = 0
        const val CODEC_VP8 = 1
        const val CODEC_VP9 = 2
        const val CODEC_H265 = 3
        const val CODEC_AV1 = 4
        const val CODEC_H264 = 5

        val CODEC_LABELS = arrayOf(
            "Auto (domyślny Luny)",
            "VP8 (osobny dekoder TV)",
            "VP9",
            "HEVC / H.265",
            "AV1",
            "H.264 / AVC",
        )

        val CODEC_NAMES = arrayOf("", "VP8", "VP9", "H265", "AV1", "H264")

        val REGIONS = listOf(
            "Polska – luna.amazon.pl" to "https://luna.amazon.pl/",
            "Niemcy – luna.amazon.de" to "https://luna.amazon.de/",
            "Wielka Brytania – luna.amazon.co.uk" to "https://luna.amazon.co.uk/",
            "Francja – luna.amazon.fr" to "https://luna.amazon.fr/",
            "Włochy – luna.amazon.it" to "https://luna.amazon.it/",
            "Hiszpania – luna.amazon.es" to "https://luna.amazon.es/",
            "USA – luna.amazon.com" to "https://luna.amazon.com/",
        )
    }
}
