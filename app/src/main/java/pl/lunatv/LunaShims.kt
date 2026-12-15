package pl.lunatv

import android.webkit.WebView
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature

/**
 * Skrypty wstrzykiwane przed kodem strony (DocumentStartJavaScript):
 * 1. Skalowanie interfejsu Luna na ekranach TV (domyslnie 1920x1080 zamiast 960x540 przy density=2).
 * 2. Filtrowanie pilota TV z Gamepad API (np. "BT_RC833_U1 Consumer Control" zajmujacego slot 0)
 *    i przesuniecie prawdziwego pada (DualShock/DualSense/Xbox) na indeks 0.
 */
object LunaShims {

    private val LUNA_ORIGINS = setOf(
        "https://luna.amazon.pl",
        "https://luna.amazon.com",
        "https://luna.amazon.de",
        "https://luna.amazon.co.uk",
        "https://luna.amazon.fr",
        "https://luna.amazon.it",
        "https://luna.amazon.es",
    )

    fun install(wv: WebView, uiScaleMode: Int, codecMode: Int) {
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
            CrashLog.write("DOCUMENT_START_SCRIPT niedostępny – użyję wstrzykiwania w onPageFinished")
            return
        }
        runCatching {
            WebViewCompat.addDocumentStartJavaScript(wv, gamepadShimJs(), LUNA_ORIGINS)
            WebViewCompat.addDocumentStartJavaScript(wv, webrtcCodecShimJs(codecMode), LUNA_ORIGINS)
            val vpJs = viewportShimJs(wv, uiScaleMode)
            if (vpJs != null) {
                WebViewCompat.addDocumentStartJavaScript(wv, vpJs, LUNA_ORIGINS)
            }
        }.onFailure {
            CrashLog.write("Błąd wstrzykiwania skryptów LunaShims: $it")
        }
    }

    /** Zapasowe zastosowanie viewportu po zaladowaniu strony – wymusza przeliczenie przez Chromium. */
    fun applyViewportNow(wv: WebView, uiScaleMode: Int) {
        val targetWidth = when (uiScaleMode) {
            Prefs.SCALE_1080P -> 1920
            Prefs.SCALE_720P -> 1280
            else -> return
        }
        val content = viewportContent(wv, targetWidth)
        val js = """
            (function(){
              if(window.innerWidth >= ${targetWidth - 10}) return;
              var h=document.head; if(!h) return;
              var all=document.querySelectorAll('meta[name="viewport"]');
              for(var i=1;i<all.length;i++){ all[i].parentNode && all[i].parentNode.removeChild(all[i]); }
              var m=all[0];
              if(!m){ m=document.createElement('meta'); m.name='viewport'; h.appendChild(m); }
              m.content='';
              m.content='$content';
            })();
        """.trimIndent()
        wv.evaluateJavascript(js, null)
    }

    private fun viewportContent(wv: WebView, targetWidth: Int): String {
        val dm = wv.resources.displayMetrics
        val physW = maxOf(dm.widthPixels, dm.heightPixels).coerceAtLeast(1280)
        val scale = physW.toFloat() / targetWidth.toFloat() / dm.density
        val scaleStr = "%.4f".format(java.util.Locale.US, scale)
        return "width=$targetWidth, initial-scale=$scaleStr, maximum-scale=$scaleStr, user-scalable=0, viewport-fit=cover"
    }

    private fun viewportShimJs(wv: WebView, uiScaleMode: Int): String? {
        val targetWidth = when (uiScaleMode) {
            Prefs.SCALE_1080P -> 1920
            Prefs.SCALE_720P -> 1280
            else -> return null
        }
        val content = viewportContent(wv, targetWidth)
        return """
            (function(){
              var target='$content';
              function fix(){
                try{
                  var h=document.head;
                  if(!h) return;
                  var all=document.querySelectorAll('meta[name="viewport"]');
                  for(var i=1;i<all.length;i++){ all[i].parentNode && all[i].parentNode.removeChild(all[i]); }
                  var m=all[0];
                  if(!m){ m=document.createElement('meta'); m.name='viewport'; h.appendChild(m); }
                  if(m.content!==target) m.content=target;
                }catch(e){}
              }
              fix();
              if(document.readyState==='loading'){
                document.addEventListener('DOMContentLoaded', fix, {once:true});
              }
              window.addEventListener('load', fix, {once:true});
              try{
                new MutationObserver(fix).observe(document.documentElement,{childList:true,subtree:true,attributes:true,attributeFilter:['content']});
              }catch(e){}
            })();
        """.trimIndent()
    }

    private fun gamepadShimJs(): String = """
        (function(){
          if(window.__lunaGamepadFix) return;
          window.__lunaGamepadFix = true;

          var REMOTE_RE = /consumer control|remote|keyboard|mouse|ir receiver|cec|\brc\d/i;
          function isRemote(g){
            if(!g) return true;
            var id = String(g.id || '');
            return REMOTE_RE.test(id);
          }

          // Blokuj zdarzenia podlaczenia pilota TV jako pada
          ['gamepadconnected','gamepaddisconnected'].forEach(function(type){
            window.addEventListener(type, function(e){
              var g = e && e.gamepad;
              if(!g || isRemote(g) || (g.mapping !== 'standard' && g.buttons && g.buttons.length < 12)){
                e.stopImmediatePropagation();
              }
            }, true);
          });

          // Filtruj piloty z navigator.getGamepads() i przesun prawdziwe pady na slot 0, 1, ...
          var orig = Navigator.prototype.getGamepads;
          if(typeof orig === 'function'){
            Navigator.prototype.getGamepads = function(){
              var raw = orig.call(this);
              if(!raw) return raw;
              var all = [];
              var hasStandard = false;
              for(var i = 0; i < raw.length; i++){
                var g = raw[i];
                if(g && !isRemote(g)){
                  all.push(g);
                  if(g.mapping === 'standard') hasStandard = true;
                }
              }
              var filtered = hasStandard ? all.filter(function(g){ return g.mapping === 'standard'; }) : all;
              var allowed = {};
              for(var j = 0; j < filtered.length; j++) allowed[filtered[j].index] = filtered[j];
              // Zostawiamy prawdziwe pady pod ich oryginalnym indeksem (zgodnym z gamepadconnected),
              // a piloty TV zamieniamy na null – bez Proxy i bez zmiany indeksu.
              var out = [];
              for(var k = 0; k < raw.length; k++){
                out.push(allowed[k] || null);
              }
              return out;
            };
          }
        })();
    """.trimIndent()

    /**
     * Loguje oferowane przez Lune kodeki WebRTC i (gdy wybrano konkretny kodek)
     * ustawia preferencje przez RTCRtpTransceiver.setCodecPreferences (z zachowaniem fallbacku,
     * zeby gra nigdy nie przestala sie uruchamiac).
     */
    private fun webrtcCodecShimJs(codecMode: Int): String {
        val pref = Prefs.CODEC_NAMES.getOrElse(codecMode) { "" }
        return """
            (function(){
              if(window.__lunaCodecFix !== undefined) return;
              window.__lunaCodecFix = '$pref';
              if(typeof RTCPeerConnection === 'undefined') return;

              function logOffered(sdp){
                if(!sdp) return;
                var lines = sdp.split(/\r?\n/);
                var inVideo = false;
                var offered = [];
                for(var i=0;i<lines.length;i++){
                  var l = lines[i];
                  if(l.indexOf('m=') === 0){ inVideo = l.indexOf('m=video ') === 0; continue; }
                  if(!inVideo) continue;
                  var m = /^a=rtpmap:\d+\s+([^\/\s]+)/i.exec(l);
                  if(m){
                    var nm = m[1].toUpperCase();
                    if(nm !== 'RTX' && nm !== 'RED' && nm !== 'ULPFEC' && nm !== 'FLEXFEC-03' && offered.indexOf(nm) < 0){
                      offered.push(nm);
                    }
                  }
                }
                if(offered.length){
                  window.__lunaOfferedCodecs = offered.join(', ');
                  console.warn('[LunaCodec] Oferowane przez serwer: ' + offered.join(', ') + ' | preferowany: ' + ('$pref' || 'AUTO'));
                }
              }

              function applyPrefs(pc){
                var target = '$pref';
                if(!target || !pc.getTransceivers) return;
                try{
                  var caps = RTCRtpReceiver.getCapabilities && RTCRtpReceiver.getCapabilities('video');
                  if(!caps || !caps.codecs) return;
                  var preferred = [];
                  var rest = [];
                  for(var i=0;i<caps.codecs.length;i++){
                    var c = caps.codecs[i];
                    var nm = (c.mimeType || '').replace(/^video\//i, '').toUpperCase();
                    if(nm === target || (target === 'H265' && nm === 'HEVC')) preferred.push(c);
                    else rest.push(c);
                  }
                  if(!preferred.length) return;
                  var ordered = preferred.concat(rest);
                  var trs = pc.getTransceivers();
                  for(var j=0;j<trs.length;j++){
                    var t = trs[j];
                    var kind = (t.receiver && t.receiver.track && t.receiver.track.kind) ||
                               (t.sender && t.sender.track && t.sender.track.kind) || '';
                    if((kind === 'video' || !kind) && typeof t.setCodecPreferences === 'function'){
                      try{ t.setCodecPreferences(ordered); }catch(e){}
                    }
                  }
                  console.warn('[LunaCodec] Ustawiono setCodecPreferences: ' + target + ' na pierwszym miejscu');
                }catch(e){ console.warn('[LunaCodec] błąd setCodecPreferences: ' + e); }
              }

              var origSetRemote = RTCPeerConnection.prototype.setRemoteDescription;
              RTCPeerConnection.prototype.setRemoteDescription = function(desc){
                try{ if(desc && desc.sdp) logOffered(desc.sdp); }catch(e){}
                var p = origSetRemote.call(this, desc);
                applyPrefs(this);
                return p;
              };

              var origCreateAnswer = RTCPeerConnection.prototype.createAnswer;
              RTCPeerConnection.prototype.createAnswer = function(){
                applyPrefs(this);
                return origCreateAnswer.apply(this, arguments);
              };
            })();
        """.trimIndent()
    }
}
