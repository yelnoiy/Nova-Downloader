package com.nova.downloader.browser

import android.webkit.WebView
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import com.nova.downloader.core.Urls

/**
 * Adresinde .m3u8 yazmayan yayınları da bulur: sayfanın kendi indirdiği yanıtlardan yayın listesi olanların ve
 * <video>/<audio> öğelerinin adresini bildirir. Yalnızca adres iletir; isteği ve yanıtı değiştirmez.
 */
object PageHook {
    /** Eski WebView sürümlerinde desteklenmez; o zaman yalnızca adrese bakan yöntem çalışır. */
    fun attach(web: WebView, onFound: (String, Map<String, String>) -> Unit) {
        runCatching {
            if (!WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER) || !WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) return
            val agent = web.settings.userAgentString
            WebViewCompat.addWebMessageListener(web, "novaMedya", setOf("*")) { _, message, origin, _, _ ->
                message.data?.takeIf { it.length < MAX_URL && Urls.isValid(it) }?.let { onFound(it, headers(origin.toString(), agent)) }
            }
            WebViewCompat.addDocumentStartJavaScript(web, SCRIPT, setOf("*"))
        }
    }

    /** Oynatıcı ayrı bir çerçevedeyse Referer o çerçevenin adresidir. */
    fun headers(origin: String, agent: String?): Map<String, String> = buildMap {
        if (Urls.isValid(origin)) put("Referer", origin.trimEnd('/') + "/")
        if (!agent.isNullOrBlank()) put("User-Agent", agent)
    }

    private const val MAX_URL = 8_000

    const val SCRIPT = """(function(){
  var port=window.novaMedya; if(!port||window.__novaIzler)return; window.__novaIzler=true;
  var seen={}, none=function(){};
  function tell(u){ try{u=new URL(u,location.href).href}catch(e){return} if(!/^https?:/.test(u)||seen[u])return; seen[u]=1; port.postMessage(u) }
  function isList(t){ return /^\uFEFF?\s*(#EXTM3U|(<\?xml[^>]*>\s*)?(<!--[\s\S]*?-->\s*)?<MPD)/.test(t) }
  function text(bytes){ return new TextDecoder().decode(bytes.subarray(0,1000)) }
  var realFetch=window.fetch;
  if(realFetch) window.fetch=function(){
    var p=realFetch.apply(this,arguments);
    p.then(function(r){ try{
      var type=(r.headers.get('content-type')||'').toLowerCase();
      if(/mpegurl|dash\+xml/.test(type)) return tell(r.url);
      if(!r.ok||!r.body||/^(image|font)\/|css|javascript/.test(type)||+r.headers.get('content-length')>6e6) return;
      var reader=r.clone().body.getReader();
      reader.read().then(function(c){ if(c.value&&isList(text(c.value))) tell(r.url); return reader.cancel() }).catch(none);
    }catch(e){} },none);
    return p;
  };
  var realSend=XMLHttpRequest.prototype.send;
  XMLHttpRequest.prototype.send=function(){
    var x=this;
    x.addEventListener('load',function(){ try{
      var t=x.responseType, s='';
      if(t===''||t==='text') s=(x.responseText||'').slice(0,1000);
      else if(t==='arraybuffer'&&x.response) s=text(new Uint8Array(x.response));
      if(isList(s)) tell(x.responseURL);
    }catch(e){} });
    return realSend.apply(this,arguments);
  };
  function media(e){ var m=e.target; if(m&&(m.tagName==='VIDEO'||m.tagName==='AUDIO')) tell(m.currentSrc||m.src) }
  document.addEventListener('loadstart',media,true); document.addEventListener('loadedmetadata',media,true);
})()"""
}
