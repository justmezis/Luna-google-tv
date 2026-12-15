package pl.lunatv

import android.content.Context
import android.os.Build
import android.webkit.WebSettings
import android.webkit.WebView
import androidx.webkit.UserAgentMetadata
import androidx.webkit.WebSettingsCompat
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature

/**
 * Luna web wymaga "obslugiwanej przegladarki". WebView przedstawia sie jako "Android WebView",
 * wiec podmieniamy User-Agent oraz Client Hints (navigator.userAgentData) na Chrome.
 */
object UserAgents {
    const val DESKTOP = 0
    const val ANDROID = 1
    const val DEFAULT = 2

    private val labels = arrayOf(
        "Chrome na komputerze (zalecane)",
        "Chrome na Androidzie",
        "Domyślny WebView",
    )

    fun labels(): Array<String> = labels.copyOf()
    fun label(mode: Int): String = labels.getOrElse(mode) { labels[0] }

    private fun fullVersion(ctx: Context): String =
        runCatching {
            Regex("Chrome/([\\d.]+)").find(WebSettings.getDefaultUserAgent(ctx))?.groupValues?.get(1)
        }.getOrNull() ?: "131.0.0.0"

    /** Wywolywac na swiezo utworzonym WebView (zmiana trybu = nowy WebView). */
    fun apply(wv: WebView, mode: Int) {
        val full = fullVersion(wv.context)
        val major = full.substringBefore('.')
        when (mode) {
            DESKTOP -> {
                wv.settings.userAgentString =
                    "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
                        "(KHTML, like Gecko) Chrome/$major.0.0.0 Safari/537.36"
                val ok = applyMetadata(wv, full, major, "Windows", "10.0.0", "x86", "", 64)
                if (!ok) injectClientHintsShim(wv, full, major, "Windows", false)
            }
            ANDROID -> {
                wv.settings.userAgentString =
                    "Mozilla/5.0 (Linux; Android 10; K) AppleWebKit/537.36 " +
                        "(KHTML, like Gecko) Chrome/$major.0.0.0 Safari/537.36"
                val ok = applyMetadata(wv, full, major, "Android", Build.VERSION.RELEASE ?: "", "", "", 0)
                if (!ok) injectClientHintsShim(wv, full, major, "Android", false)
            }
            else -> wv.settings.userAgentString = null
        }
    }

    private fun brands(full: String, major: String) = listOf(
        UserAgentMetadata.BrandVersion.Builder()
            .setBrand("Google Chrome").setMajorVersion(major).setFullVersion(full).build(),
        UserAgentMetadata.BrandVersion.Builder()
            .setBrand("Chromium").setMajorVersion(major).setFullVersion(full).build(),
        UserAgentMetadata.BrandVersion.Builder()
            .setBrand("Not_A Brand").setMajorVersion("24").setFullVersion("24.0.0.0").build(),
    )

    private fun applyMetadata(
        wv: WebView, full: String, major: String, platform: String, platformVersion: String,
        arch: String, model: String, bitness: Int,
    ): Boolean {
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.USER_AGENT_METADATA)) return false
        return runCatching {
            val builder = UserAgentMetadata.Builder()
                .setBrandVersionList(brands(full, major))
                .setFullVersion(full)
                .setPlatform(platform)
                .setPlatformVersion(platformVersion)
                .setArchitecture(arch)
                .setModel(model)
                .setMobile(false)
            if (bitness > 0) builder.setBitness(bitness)
            WebSettingsCompat.setUserAgentMetadata(wv.settings, builder.build())
            true
        }.getOrElse {
            CrashLog.write("Nie udało się ustawić UserAgentMetadata: $it")
            false
        }
    }

    /** Zapasowo: nadpisanie navigator.userAgentData skryptem uruchamianym przed skryptami strony. */
    private fun injectClientHintsShim(wv: WebView, full: String, major: String, platform: String, mobile: Boolean) {
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) return
        val js = """
            (function(){try{
              var b=[{brand:'Google Chrome',version:'$major'},{brand:'Chromium',version:'$major'},{brand:'Not_A Brand',version:'24'}];
              var fl=[{brand:'Google Chrome',version:'$full'},{brand:'Chromium',version:'$full'},{brand:'Not_A Brand',version:'24.0.0.0'}];
              var d={brands:b,mobile:$mobile,platform:'$platform',
                getHighEntropyValues:function(){return Promise.resolve({brands:b,mobile:$mobile,platform:'$platform',
                  platformVersion:'10.0.0',architecture:'x86',bitness:'64',model:'',uaFullVersion:'$full',fullVersionList:fl});},
                toJSON:function(){return {brands:b,mobile:$mobile,platform:'$platform'};}};
              Object.defineProperty(Navigator.prototype,'userAgentData',{get:function(){return d;},configurable:true});
            }catch(e){}})();
        """.trimIndent()
        runCatching { WebViewCompat.addDocumentStartJavaScript(wv, js, setOf("*")) }
            .onFailure { CrashLog.write("Nie udało się wstrzyknąć skryptu Client Hints: $it") }
    }
}
