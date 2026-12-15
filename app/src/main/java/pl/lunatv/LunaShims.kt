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
              var out = [null, null, null, null];
              for(var j = 0; j < filtered.length && j < 4; j++){
                (function(pad, slot){
                  if(pad.index === slot){
                    out[slot] = pad;
                  } else {
                    out[slot] = new Proxy(pad, {
                      get: function(t, p){
                        if(p === 'index') return slot;
                        var v = t[p];
                        return typeof v === 'function' ? v.bind(t) : v;
                      }
                    });
                  }
                })(filtered[j], j);
              }
              return out;
            };
          }
        })();
    """.trimIndent()

    /**
     * Loguje oferowane przez Lune kodeki WebRTC i (gdy wybrano konkretny kodek)
     * ustawia go na pierwszym miejscu w odpowiedzi SDP (lub przez setCodecPreferences).
     */
    private fun webrtcCodecShimJs(codecMode: Int): String {
        val pref = Prefs.CODEC_NAMES.getOrElse(codecMode) { "" }
        return """
            (function(){
              if(window.__lunaCodecFix) return;
              window.__lunaCodecFix = '$pref';
              if(typeof RTCPeerConnection === 'undefined') return;

              function parseVideoCodecs(sdp){
                var lines = sdp.split(/\r?\n/);
                var inVideo = false;
                var map = {};
                var rtxApt = {};
                var mLineIdx = -1;
                for(var i=0;i<lines.length;i++){
                  var l = lines[i];
                  if(l.indexOf('m=') === 0){
                    inVideo = l.indexOf('m=video ') === 0;
                    if(inVideo) mLineIdx = i;
                  } else if(inVideo){
                    var m = /^a=rtpmap:(\d+)\s+([^\/\s]+)/i.exec(l);
                    if(m) map[m[1]] = m[2].toUpperCase();
                    var f = /^a=fmtp:(\d+)\s+.*apt=(\d+)/i.exec(l);
                    if(f) rtxApt[f[1]] = f[2];
                  }
                }
                return {lines:lines, mLineIdx:mLineIdx, map:map, rtxApt:rtxApt};
              }

              function preferCodec(sdp, target, dropOthers){
                if(!sdp) return sdp;
                var info = parseVideoCodecs(sdp);
                if(info.mLineIdx < 0) return sdp;
                var parts = info.lines[info.mLineIdx].split(' ');
                var header = parts.slice(0, 3);
                var pts = parts.slice(3);
                var offered = [];
                for(var i=0;i<pts.length;i++){
                  var name = info.map[pts[i]];
                  if(name && name !== 'RTX' && name !== 'RED' && name !== 'ULPFEC' && offered.indexOf(name) < 0){
                    offered.push(name);
                  }
                }
                console.warn('[LunaCodec] Oferowane przez serwer: ' + offered.join(', ') + ' | wybrany: ' + (target || 'AUTO'));
                if(!target) return sdp;

                var matchPts = [];
                var helperPts = [];
                var otherPts = [];
                for(var j=0;j<pts.length;j++){
                  var pt = pts[j];
                  var nm = info.map[pt] || '';
                  var isTarget = (nm === target) || (target === 'H265' && nm === 'HEVC');
                  if(isTarget){
                    matchPts.push(pt);
                  } else if(nm === 'RTX'){
                    var apt = info.rtxApt[pt];
                    var aptNm = info.map[apt] || '';
                    if(aptNm === target || (target === 'H265' && aptNm === 'HEVC')) matchPts.push(pt);
                    else otherPts.push(pt);
                  } else if(nm === 'RED' || nm === 'ULPFEC'){
                    helperPts.push(pt);
                  } else {
                    otherPts.push(pt);
                  }
                }
                if(matchPts.length === 0){
                  console.warn('[LunaCodec] Serwer nie oferuje ' + target + ' – zostawiam domyślny.');
                  return sdp;
                }
                // W ofercie przesuwamy wybrany kodek na poczatek; w odpowiedzi usuwamy pozostale, zeby wymusic wybor
                var nextPts = dropOthers ? matchPts.concat(helperPts) : matchPts.concat(otherPts, helperPts);
                info.lines[info.mLineIdx] = header.concat(nextPts).join(' ');
                console.warn('[LunaCodec] Preferowany kodek: ' + target + ' (pt: ' + matchPts.join(',') + ', drop=' + !!dropOthers + ')');
                return info.lines.join('\r\n');
              }

              var origSetRemote = RTCPeerConnection.prototype.setRemoteDescription;
              RTCPeerConnection.prototype.setRemoteDescription = function(desc){
                try{
                  if(desc && desc.sdp){
                    var newSdp = preferCodec(desc.sdp, '$pref', false);
                    desc = {type: desc.type, sdp: newSdp};
                  }
                }catch(e){ console.warn('[LunaCodec] błąd setRemote: ' + e); }
                return origSetRemote.call(this, desc);
              };

              var origSetLocal = RTCPeerConnection.prototype.setLocalDescription;
              RTCPeerConnection.prototype.setLocalDescription = function(desc){
                try{
                  if(desc && desc.sdp && '$pref'){
                    var newSdp = preferCodec(desc.sdp, '$pref', true);
                    desc = {type: desc.type, sdp: newSdp};
                  }
                }catch(e){ console.warn('[LunaCodec] błąd setLocal: ' + e); }
                return origSetLocal.call(this, desc);
              };
            })();
        """.trimIndent()
    }
}
