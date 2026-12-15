package pl.lunatv

import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.content.ComponentCallbacks2
import android.graphics.Bitmap
import android.graphics.Color
import android.net.ConnectivityManager
import android.net.Network
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Message
import android.os.SystemClock
import android.view.Gravity
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.webkit.ConsoleMessage
import android.webkit.CookieManager
import android.webkit.PermissionRequest
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebStorage
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.TextView
import pl.lunatv.update.Updater

class MainActivity : Activity() {

    private lateinit var prefs: Prefs
    private lateinit var root: FrameLayout
    private lateinit var statusView: TextView
    private lateinit var cursor: CursorOverlay
    private lateinit var updater: Updater
    private val handler = Handler(Looper.getMainLooper())

    private var webView: WebView? = null
    private var popup: WebView? = null
    private var customView: View? = null
    private var customViewCallback: WebChromeClient.CustomViewCallback? = null

    private var currentUrl: String? = null
    private var mainFrameError = false
    private var failedUrl: String? = null
    private var retryAttempt = 0
    private val rendererGoneTimes = ArrayDeque<Long>()
    private var rendererRestarts = 0
    private var backLongHandled = false
    private var statusSticky = false
    private var networkCallback: ConnectivityManager.NetworkCallback? = null
    private var wifiLock: WifiManager.WifiLock? = null
    private var dialog: AlertDialog? = null

    private val retryRunnable = Runnable { retryLoad() }
    private val hideStatusRunnable = Runnable { statusView.visibility = View.GONE }

    // ---------------------------------------------------------------- cykl zycia

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            // Prosi TV o tryb gry / minimalny post-processing (ALLM) – mniejsze opoznienia i mniej klatkowania.
            window.setPreferMinimalPostProcessing(true)
        }
        prefs = Prefs(this)
        updater = Updater(this, prefs) { isBusy() }

        root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        statusView = TextView(this).apply {
            setTextColor(Color.WHITE)
            textSize = 18f
            setBackgroundColor(0xDD101018.toInt())
            val p = (24 * resources.displayMetrics.density).toInt()
            setPadding(p, p / 2, p, p / 2)
            gravity = Gravity.CENTER
            visibility = View.GONE
        }
        cursor = CursorOverlay(this)
        root.addView(statusView, FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.CENTER))
        root.addView(cursor, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        setContentView(root)
        cursor.enabledMode = prefs.cursorMode

        // Pozwala debugowac strone przez chrome://inspect przy podlaczonym ADB.
        WebView.setWebContentsDebuggingEnabled(true)

        createWebView(prefs.startUrl)
        registerNetworkCallback()
        hideSystemUi()
        handler.postDelayed({ updater.checkIfDue(interactive = false) }, 8_000)
    }

    override fun onStart() {
        super.onStart()
        acquireWifiLock()
        webView?.onResume()
        popup?.onResume()
        webView?.resumeTimers()
    }

    override fun onResume() {
        super.onResume()
        hideSystemUi()
        activeWebView()?.requestFocus()
        updater.checkIfDue(interactive = false)
    }

    // Wstrzymujemy WebView dopiero w onStop (aplikacja niewidoczna), a nie w onPause -
    // panel systemowy Google TV nad gra nie powinien zatrzymywac streamu.
    override fun onStop() {
        releaseWifiLock()
        webView?.onPause()
        popup?.onPause()
        webView?.pauseTimers()
        CookieManager.getInstance().flush()
        super.onStop()
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        dialog?.dismiss()
        unregisterNetworkCallback()
        destroyWebView(popup); popup = null
        destroyWebView(webView); webView = null
        super.onDestroy()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) hideSystemUi()
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW) CrashLog.write("onTrimMemory($level)")
    }

    // ---------------------------------------------------------------- WebView

    @SuppressLint("SetJavaScriptEnabled")
    private fun newConfiguredWebView(): WebView {
        val wv = WebView(this)
        wv.setBackgroundColor(Color.BLACK)
        wv.isFocusable = true
        wv.isFocusableInTouchMode = true
        wv.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            mediaPlaybackRequiresUserGesture = false
            javaScriptCanOpenWindowsAutomatically = true
            setSupportMultipleWindows(true)
            useWideViewPort = true
            loadWithOverviewMode = true
            setSupportZoom(false)
            builtInZoomControls = false
            displayZoomControls = false
            cacheMode = WebSettings.LOAD_DEFAULT
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            textZoom = 100
            allowFileAccess = false
        }
        UserAgents.apply(wv, prefs.uaMode)
        LunaShims.install(wv, prefs.uiScaleMode, prefs.codecMode)
        CookieManager.getInstance().setAcceptCookie(true)
        CookieManager.getInstance().setAcceptThirdPartyCookies(wv, true)
        // Proces renderera ma wysoki priorytet - system nie powinien go ubijac przy braku pamieci.
        wv.setRendererPriorityPolicy(WebView.RENDERER_PRIORITY_IMPORTANT, false)
        wv.webViewClient = client
        wv.webChromeClient = chromeClient
        return wv
    }

    private fun createWebView(url: String) {
        try {
            val wv = newConfiguredWebView()
            root.addView(wv, 0, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
            webView = wv
            wv.requestFocus()
            wv.loadUrl(url)
        } catch (t: Throwable) {
            // np. trwa aktualizacja Android System WebView
            CrashLog.write("Nie można utworzyć WebView: $t")
            showStatus("Silnik przeglądarki jest niedostępny (aktualizacja?).\nPonowna próba za 5 s…")
            handler.postDelayed({ if (webView == null && !isFinishing) createWebView(url) }, 5_000)
        }
    }

    private fun recreateWebView(url: String) {
        exitCustomView()
        closePopup()
        destroyWebView(webView)
        webView = null
        createWebView(url)
    }

    private fun destroyWebView(wv: WebView?) {
        wv ?: return
        runCatching {
            root.removeView(wv)
            wv.stopLoading()
            wv.webChromeClient = null
            wv.destroy()
        }
    }

    private fun activeWebView(): WebView? = popup ?: webView

    private fun closePopup() {
        val p = popup ?: return
        popup = null
        destroyWebView(p)
        webView?.requestFocus()
    }

    private fun exitCustomView() {
        val v = customView ?: return
        customView = null
        root.removeView(v)
        customViewCallback?.onCustomViewHidden()
        customViewCallback = null
        activeWebView()?.requestFocus()
        hideSystemUi()
    }

    /** Proces renderera padl lub zostal ubity przez system - odtwarzamy WebView zamiast crashowac aplikacje. */
    private fun handleRendererGone(view: WebView, detail: RenderProcessGoneDetail) {
        if (view !== webView && view !== popup) return // juz obsluzone (wszystkie WebView dziela renderer)
        val url = currentUrl ?: prefs.startUrl
        CrashLog.write(
            "Renderer zakończony: crash=${detail.didCrash()} priorytet=${detail.rendererPriorityAtExit()} url=$url"
        )
        rendererRestarts++
        val now = SystemClock.elapsedRealtime()
        rendererGoneTimes.addLast(now)
        while (rendererGoneTimes.isNotEmpty() && now - rendererGoneTimes.first() > 60_000) rendererGoneTimes.removeFirst()

        customView?.let { root.removeView(it) }
        customView = null
        customViewCallback = null
        val p = popup
        popup = null
        val w = webView
        webView = null
        destroyWebView(p)
        destroyWebView(w)

        val target = if (rendererGoneTimes.size >= 3) prefs.startUrl else url
        showStatus("Silnik strony został zrestartowany – wczytuję ponownie…", autoHideMs = 4_000)
        handler.postDelayed({ if (!isFinishing && webView == null) createWebView(target) }, 400)
    }

    private val client = object : WebViewClient() {
        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean =
            when (request.url.scheme?.lowercase()) {
                "http", "https" -> false
                else -> true // intent://, market:// itp. - ignorujemy
            }

        override fun onPageStarted(view: WebView, url: String, favicon: Bitmap?) {
            if (view === webView) {
                currentUrl = url
                mainFrameError = false
            }
        }

        override fun onPageFinished(view: WebView, url: String) {
            CookieManager.getInstance().flush()
            if (view === webView) {
                currentUrl = url
                if (url.contains("://luna.amazon.")) {
                    LunaShims.applyViewportNow(view, prefs.uiScaleMode)
                }
                if (!mainFrameError) {
                    retryAttempt = 0
                    failedUrl = null
                    handler.removeCallbacks(retryRunnable)
                    if (statusSticky) hideStatus()
                }
            }
        }

        override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
            if (view !== webView || !request.isForMainFrame) return
            mainFrameError = true
            failedUrl = request.url.toString()
            CrashLog.write("Błąd ładowania ${error.errorCode} ${error.description} ${request.url}")
            val delay = minOf(5_000L shl minOf(retryAttempt, 3), 30_000L)
            retryAttempt++
            showStatus("Brak połączenia z Luną (${error.description}).\nPonowna próba za ${delay / 1000} s…")
            handler.removeCallbacks(retryRunnable)
            handler.postDelayed(retryRunnable, delay)
        }

        override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
            handleRendererGone(view, detail)
            return true
        }
    }

    private val chromeClient = object : WebChromeClient() {
        override fun onPermissionRequest(request: PermissionRequest) {
            val allowed = request.resources.filter { it == PermissionRequest.RESOURCE_PROTECTED_MEDIA_ID }
            if (allowed.isEmpty()) request.deny() else request.grant(allowed.toTypedArray())
        }

        override fun onShowCustomView(view: View, callback: CustomViewCallback) {
            if (customView != null) {
                callback.onCustomViewHidden(); return
            }
            customView = view
            customViewCallback = callback
            root.addView(view, root.indexOfChild(statusView), FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
            view.isFocusable = true
            view.requestFocus()
            hideSystemUi()
        }

        override fun onHideCustomView() = exitCustomView()

        override fun onCreateWindow(view: WebView, isDialog: Boolean, isUserGesture: Boolean, resultMsg: Message): Boolean {
            closePopup()
            val child = newConfiguredWebView()
            val index = webView?.let { root.indexOfChild(it) + 1 } ?: 0
            root.addView(child, index, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
            popup = child
            child.requestFocus()
            (resultMsg.obj as WebView.WebViewTransport).webView = child
            resultMsg.sendToTarget()
            return true
        }

        override fun onCloseWindow(window: WebView) {
            if (window === popup) closePopup()
        }

        // Zapobiega szaremu symbolowi "play" przed startem strumienia wideo.
        override fun getDefaultVideoPoster(): Bitmap = Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888)

        override fun onConsoleMessage(msg: ConsoleMessage): Boolean {
            val text = msg.message()
            if (text != null && text.startsWith("[Luna")) CrashLog.write(text)
            return false
        }
    }

    // ---------------------------------------------------------------- siec

    private fun registerNetworkCallback() {
        val cm = getSystemService(ConnectivityManager::class.java) ?: return
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                handler.post { if (mainFrameError) retryLoad() }
            }
        }
        runCatching { cm.registerDefaultNetworkCallback(cb) }.onSuccess { networkCallback = cb }
    }

    private fun unregisterNetworkCallback() {
        val cb = networkCallback ?: return
        runCatching { getSystemService(ConnectivityManager::class.java)?.unregisterNetworkCallback(cb) }
        networkCallback = null
    }

    private fun retryLoad() {
        handler.removeCallbacks(retryRunnable)
        val wv = webView ?: return
        wv.loadUrl(failedUrl ?: prefs.startUrl)
    }

    // ---------------------------------------------------------------- klawisze i pad

    private fun isGamepadEvent(source: Int): Boolean =
        (source and InputDevice.SOURCE_GAMEPAD) == InputDevice.SOURCE_GAMEPAD ||
            (source and InputDevice.SOURCE_JOYSTICK) == InputDevice.SOURCE_JOYSTICK

    override fun dispatchGenericMotionEvent(ev: MotionEvent): Boolean {
        // W pelnym ekranie (customView) galki/triggery pada musza nadal trafiac do WebView (Gamepad API).
        if (customView != null && isGamepadEvent(ev.source)) {
            if (webView?.dispatchGenericMotionEvent(ev) == true) return true
        }
        return super.dispatchGenericMotionEvent(ev)
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val target = activeWebView()
        if (target != null && cursor.handleKey(event, target)) return true

        // W pelnym ekranie gry przyciski pada musza trafiac do WebView, a nie ginac w customView.
        if (customView != null && isGamepadEvent(event.source) &&
            event.keyCode != KeyEvent.KEYCODE_BACK && event.keyCode != KeyEvent.KEYCODE_MENU
        ) {
            if (webView?.dispatchKeyEvent(event) == true) return true
        }

        when (event.keyCode) {
            KeyEvent.KEYCODE_MENU -> {
                if (event.action == KeyEvent.ACTION_UP && !event.isCanceled) showMenu()
                return true
            }
            KeyEvent.KEYCODE_BACK -> {
                if (event.action == KeyEvent.ACTION_DOWN) {
                    if (event.repeatCount == 0) {
                        backLongHandled = false
                    } else if (!backLongHandled && event.eventTime - event.downTime > 700) {
                        backLongHandled = true
                        showMenu() // dlugie przytrzymanie Wstecz zawsze otwiera menu
                    }
                } else if (event.action == KeyEvent.ACTION_UP && !event.isCanceled && !backLongHandled) {
                    onBackShort()
                }
                return true
            }
        }
        return super.dispatchKeyEvent(event)
    }

    private fun onBackShort() {
        val p = popup
        val wv = webView
        when {
            p != null -> if (p.canGoBack()) p.goBack() else closePopup()
            prefs.backNavigates && customView == null && wv?.canGoBack() == true -> wv.goBack()
            else -> showMenu()
        }
    }

    // ---------------------------------------------------------------- menu

    private fun showMenu() {
        if (dialog?.isShowing == true) return
        val wv = webView
        val items = mutableListOf<Pair<String, () -> Unit>>()
        items += "Wróć do Luny" to {}
        if (wv?.canGoBack() == true) items += "Wstecz (poprzednia strona)" to { webView?.goBack() }
        items += "Strona główna Luny" to { webView?.loadUrl(prefs.startUrl) ?: createWebView(prefs.startUrl) }
        items += "Odśwież" to { webView?.reload() }
        if (customView != null) items += "Wyjdź z pełnego ekranu" to { exitCustomView() }
        items += "Kursor pilota: ${if (prefs.cursorMode) "WŁ" else "WYŁ"}" to { toggleCursor() }
        items += "Region: ${prefs.startUrl.removePrefix("https://").trimEnd('/')}" to { chooseRegion() }
        items += "Skala interfejsu: ${Prefs.SCALE_LABELS.getOrElse(prefs.uiScaleMode) { Prefs.SCALE_LABELS[0] }}" to { chooseUiScale() }
        items += "Kodek wideo WebRTC: ${Prefs.CODEC_LABELS.getOrElse(prefs.codecMode) { Prefs.CODEC_LABELS[0] }}" to { chooseCodec() }
        items += "Tryb przeglądarki: ${UserAgents.label(prefs.uaMode)}" to { chooseUaMode() }
        items += "Krótkie Wstecz: ${if (prefs.backNavigates) "cofa stronę" else "otwiera to menu"}" to {
            prefs.backNavigates = !prefs.backNavigates
        }
        items += "Test jakości połączenia" to { runNetDiagnostics() }
        items += "Sprawdź aktualizacje (masz ${BuildConfig.VERSION_NAME})" to { updater.checkIfDue(interactive = true) }
        items += "Diagnostyka" to { showDiagnostics() }
        items += "Wyloguj i wyczyść dane" to { confirmClearData() }
        items += "Zamknij aplikację" to { finishAndRemoveTask() }

        dialog = AlertDialog.Builder(this, DIALOG_THEME)
            .setTitle("Luna TV")
            .setItems(items.map { it.first }.toTypedArray()) { _, which -> items[which].second() }
            .setOnDismissListener { onDialogClosed() }
            .show()
    }

    private fun onDialogClosed() {
        hideSystemUi()
        activeWebView()?.requestFocus()
    }

    private fun toggleCursor() {
        prefs.cursorMode = !prefs.cursorMode
        cursor.enabledMode = prefs.cursorMode
        showStatus(
            if (prefs.cursorMode) "Kursor włączony: strzałki przesuwają, OK klika" else "Kursor wyłączony",
            autoHideMs = 2_500,
        )
    }

    private fun chooseRegion() {
        val regions = Prefs.REGIONS
        val current = regions.indexOfFirst { it.second == prefs.startUrl }
        dialog = AlertDialog.Builder(this, DIALOG_THEME)
            .setTitle("Region Luny")
            .setSingleChoiceItems(regions.map { it.first }.toTypedArray(), current) { d, which ->
                prefs.startUrl = regions[which].second
                d.dismiss()
                webView?.loadUrl(prefs.startUrl)
            }
            .setOnDismissListener { onDialogClosed() }
            .show()
    }

    private fun chooseUiScale() {
        dialog = AlertDialog.Builder(this, DIALOG_THEME)
            .setTitle("Skala interfejsu Luny")
            .setSingleChoiceItems(Prefs.SCALE_LABELS, prefs.uiScaleMode) { d, which ->
                d.dismiss()
                if (which != prefs.uiScaleMode) {
                    prefs.uiScaleMode = which
                    recreateWebView(currentUrl ?: prefs.startUrl)
                }
            }
            .setOnDismissListener { onDialogClosed() }
            .show()
    }

    private fun chooseCodec() {
        dialog = AlertDialog.Builder(this, DIALOG_THEME)
            .setTitle("Kodek wideo WebRTC")
            .setSingleChoiceItems(Prefs.CODEC_LABELS, prefs.codecMode) { d, which ->
                d.dismiss()
                if (which != prefs.codecMode) {
                    prefs.codecMode = which
                    recreateWebView(currentUrl ?: prefs.startUrl)
                }
            }
            .setOnDismissListener { onDialogClosed() }
            .show()
    }

    private fun runNetDiagnostics() {
        showStatus("Testuję połączenie sieciowe (ok. 5 s)…")
        val lockHeld = wifiLock?.isHeld == true
        Thread {
            val report = NetDiagnostics.run(this, lockHeld)
            handler.post {
                hideStatus()
                if (isFinishing || isDestroyed) return@post
                dialog = AlertDialog.Builder(this, DIALOG_THEME)
                    .setTitle("Jakość połączenia")
                    .setMessage(report)
                    .setPositiveButton("Zamknij", null)
                    .setNeutralButton("Powtórz test") { _, _ -> runNetDiagnostics() }
                    .setOnDismissListener { onDialogClosed() }
                    .show()
            }
        }.start()
    }

    private fun acquireWifiLock() {
        if (wifiLock?.isHeld == true) return
        runCatching {
            val wm = applicationContext.getSystemService(WifiManager::class.java) ?: return
            val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                WifiManager.WIFI_MODE_FULL_LOW_LATENCY
            } else {
                @Suppress("DEPRECATION")
                WifiManager.WIFI_MODE_FULL_HIGH_PERF
            }
            wifiLock = wm.createWifiLock(mode, "LunaTV:LowLatency").apply {
                setReferenceCounted(false)
                acquire()
            }
        }.onFailure { CrashLog.write("Nie udało się włączyć WifiLock: $it") }
    }

    private fun releaseWifiLock() {
        runCatching {
            if (wifiLock?.isHeld == true) wifiLock?.release()
        }
        wifiLock = null
    }

    private fun chooseUaMode() {
        dialog = AlertDialog.Builder(this, DIALOG_THEME)
            .setTitle("Tryb przeglądarki")
            .setSingleChoiceItems(UserAgents.labels(), prefs.uaMode) { d, which ->
                d.dismiss()
                if (which != prefs.uaMode) {
                    prefs.uaMode = which
                    recreateWebView(currentUrl ?: prefs.startUrl)
                }
            }
            .setOnDismissListener { onDialogClosed() }
            .show()
    }

    private fun showDiagnostics() {
        val pkg = WebView.getCurrentWebViewPackage()
        val text = buildString {
            appendLine("Luna TV ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})")
            appendLine("Urządzenie: ${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
            appendLine("WebView: ${pkg?.packageName} ${pkg?.versionName}")
            appendLine("User-Agent: ${webView?.settings?.userAgentString}")
            appendLine("Aktualizacje: ${BuildConfig.UPDATE_REPO.ifBlank { "nie skonfigurowane" }}")
            appendLine("Restarty silnika w tej sesji: $rendererRestarts")
            appendLine()
            appendLine("Dziennik:")
            append(CrashLog.read().takeLast(5_000))
        }
        val b = AlertDialog.Builder(this, DIALOG_THEME)
            .setTitle("Diagnostyka")
            .setMessage(text)
            .setPositiveButton("Zamknij", null)
            .setNeutralButton("Wyczyść dziennik") { _, _ -> CrashLog.clear() }
            .setOnDismissListener { onDialogClosed() }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            b.setNegativeButton("Test restartu silnika") { _, _ ->
                CrashLog.write("Ręczny test restartu renderera")
                webView?.webViewRenderProcess?.terminate()
            }
        }
        dialog = b.show()
    }

    private fun confirmClearData() {
        dialog = AlertDialog.Builder(this, DIALOG_THEME)
            .setTitle("Wyczyścić dane?")
            .setMessage("Zostaniesz wylogowany z konta Amazon, a dane strony Luna zostaną usunięte.")
            .setPositiveButton("Wyczyść") { _, _ -> clearData() }
            .setNegativeButton("Anuluj", null)
            .setOnDismissListener { onDialogClosed() }
            .show()
    }

    private fun clearData() {
        val cm = CookieManager.getInstance()
        cm.removeAllCookies { cm.flush() }
        WebStorage.getInstance().deleteAllData()
        webView?.clearCache(true)
        webView?.clearHistory()
        CrashLog.write("Dane strony wyczyszczone przez użytkownika")
        recreateWebView(prefs.startUrl)
    }

    // ---------------------------------------------------------------- pomocnicze

    /** W trakcie gry (pelny ekran) nie pokazujemy okna aktualizacji. */
    private fun isBusy(): Boolean = customView != null || dialog?.isShowing == true || isFinishing

    private fun showStatus(text: String, autoHideMs: Long = 0) {
        handler.removeCallbacks(hideStatusRunnable)
        statusSticky = autoHideMs <= 0
        statusView.text = text
        statusView.visibility = View.VISIBLE
        statusView.bringToFront()
        cursor.bringToFront()
        if (autoHideMs > 0) handler.postDelayed(hideStatusRunnable, autoHideMs)
    }

    private fun hideStatus() {
        handler.removeCallbacks(hideStatusRunnable)
        statusSticky = false
        statusView.visibility = View.GONE
    }

    @Suppress("DEPRECATION")
    private fun hideSystemUi() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            window.insetsController?.let {
                it.hide(WindowInsets.Type.systemBars())
                it.systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            }
        } else {
            window.decorView.systemUiVisibility = (View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                or View.SYSTEM_UI_FLAG_FULLSCREEN
                or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                or View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION)
        }
    }

    companion object {
        private val DIALOG_THEME = android.R.style.Theme_DeviceDefault_Dialog_Alert
    }
}
