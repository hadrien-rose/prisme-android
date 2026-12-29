package fr.hadrienrose.prisme

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ContentValues
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Message
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.provider.Settings
import android.util.Base64
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.PermissionRequest
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.Toast
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.File
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.URL

/**
 * L'app Prisme = LA PAGE DE PRISME (`chat.hadrien-rose.com`, protégée par Cloudflare Access) dans une WebView, telle
 * quelle : chat, Mails, Pièces, Dictée, Apprendre. L'app n'ajoute que ce qu'une WebView ne fait pas seule :
 *  - plusieurs fenêtres : un lien « nouvel onglet » de Prisme (une pièce, un mail) s'ouvre PAR-DESSUS, Retour le referme ;
 *  - les champs <input type="file"> (fichiers, galerie, appareil photo) et le micro de la page (dictée du chat) ;
 *  - « Partager → Prisme » depuis une autre app (texte, fichiers), rendu à la page comme son share_target ;
 *  - les téléchargements (⤓ d'une pièce, un Word, un blob de la page) : enregistrés dans Téléchargements ;
 *  - les notifications (Push : Firebase, chiffrées comme les notifications web) et la mise à jour en deux touchers.
 * Une fenêtre ne va que sur Prisme et le login Cloudflare ; tout autre lien s'ouvre dans le navigateur.
 */
class MainActivity : Activity() {
    companion object {
        const val SITE = BuildConfig.SITE
        const val START_URL = "$SITE/"
        const val ACTION_CHECK = "fr.hadrienrose.prisme.CHECK_UPDATE"
        /** L'assistant (AssistActivity) : ouvrir la conversation « Divers ». */
        const val ACTION_DIVERS = "fr.hadrienrose.prisme.DIVERS"
        const val PREF_DIVERS = "divers_cid"
        /** Retrouve l'id de « Divers » par son titre (une fois : il est ensuite gardé, pour l'écran verrouillé). */
        private const val DIVERS_JS = """(async function(){
  try {
    const r = await fetch('/api/conversations', {credentials:'same-origin'});
    if (!r.ok) return;
    const d = await r.json();
    const norm = t => (t||'').normalize('NFD').replace(/[\u0300-\u036f]/g,'').replace(/[^a-z0-9 ]/gi,' ').trim().toLowerCase();
    const c = (d.conversations||[]).find(c => norm(c.title) === 'divers');
    if (!c || !/^[0-9a-fA-F-]{36}$/.test(c.id)) return;
    PrismeNative.diversFound(c.id);
  } catch (e) {}
})();"""
        /** Suit la pastille de vive voix (#viveBar) : visible = un appel en cours → PrismeNative.voixAppel ; et ôte
         *  « Rattacher un dossier » de « Divers ». */
        private const val CALL_JS = """(function(){
  if (window.__prismeAppel) return; window.__prismeAppel = 1;
  let avant = null;
  setInterval(function(){
    const b = document.getElementById('viveBar');
    const on = !!(b && !b.hidden);
    if (on !== avant) { avant = on; try { PrismeNative.voixAppel(on); } catch (e) {} }
    // « Divers » dans l'app : pas de « Rattacher un dossier » (la pastille vide seulement ; un dossier rattaché reste visible)
    const t = document.getElementById('topTitle'), mp = document.getElementById('mailPill');
    if (t && mp) {
      const n = (t.textContent||'').normalize('NFD').replace(/[\u0300-\u036f]/g,'').replace(/[^a-z0-9 ]/gi,' ').trim().toLowerCase();
      const cache = n === 'divers' && !!document.getElementById('mpBtn');
      if (cache !== (mp.style.display === 'none')) mp.style.display = cache ? 'none' : '';
    }
  }, 700);
})();"""
        private const val HANG_UP_JS = "(function(){ const x = document.getElementById('viveX'); if (x) x.click(); })();"
        const val REQ_FILES = 21
        const val REQ_MIC = 22
        const val REQ_NOTIF = 23
        private const val CHUNK = 512 * 1024
        private const val WINDOWS_MAX = 6

        /** Un <a download href="blob:…">.click() de la page passe par l'app, par morceaux (une WebView ne sait pas l'enregistrer). */
        private const val DOWNLOAD_HOOK_JS = """(function(){
if(window.__prismeApp||!window.PrismeNative)return;window.__prismeApp=1;
var orig=HTMLAnchorElement.prototype.click;
HTMLAnchorElement.prototype.click=function(){
 var h=String(this.href||'');
 if(!this.hasAttribute('download')||(h.indexOf('blob:')!==0&&h.indexOf('data:')!==0))return orig.apply(this,arguments);
 var name=this.getAttribute('download')||'prisme';
 fetch(h).then(function(r){return r.blob();}).then(async function(b){
  var id=PrismeNative.saveBegin(name,b.type||'application/octet-stream',b.size);
  if(!id)return;
  for(var o=0;o<b.size;o+=%CHUNK%){
   var s=await new Promise(function(res,rej){var fr=new FileReader();fr.onload=function(){res(String(fr.result));};fr.onerror=rej;fr.readAsDataURL(b.slice(o,o+%CHUNK%));});
   if(!PrismeNative.saveChunk(id,s.slice(s.indexOf(',')+1)))return;
  }
  PrismeNative.saveEnd(id);
 }).catch(function(e){PrismeNative.saveFail(String(e&&e.message||e));});
};})();"""

        /**
         * Un partage : la page fabrique le même POST multipart que le share_target du manifeste ; le service worker de Prisme le
         * reçoit (`shareKeep`) et ouvre /?partage=<id>, où le chat demande dans quelle conversation le déposer.
         */
        private const val SHARE_JS = """(async function(){
var go='/?partage=erreur';
try{
 if(navigator.serviceWorker){
  if(!navigator.serviceWorker.controller){try{await navigator.serviceWorker.register('/sw.js');}catch(e){}}
  await Promise.race([navigator.serviceWorker.ready,new Promise(function(r){setTimeout(r,5000);})]);
  if(!navigator.serviceWorker.controller)await new Promise(function(r){navigator.serviceWorker.addEventListener('controllerchange',r);setTimeout(r,3000);});
 }
 var fd=new FormData();
 fd.append('title',PrismeNative.shareTitle());fd.append('text',PrismeNative.shareText());fd.append('url','');
 var n=PrismeNative.shareCount();
 for(var i=0;i<n;i++){
  var m=JSON.parse(PrismeNative.shareMeta(i));if(!m.ok)continue;
  var parts=[],k=0,c;
  while((c=PrismeNative.shareChunk(i,k++))){var bin=atob(c),u=new Uint8Array(bin.length);for(var j=0;j<bin.length;j++)u[j]=bin.charCodeAt(j);parts.push(u);}
  fd.append('files',new File(parts,m.name,{type:m.type}));
 }
 var r=await fetch('/partage',{method:'POST',body:fd,credentials:'same-origin'});
 if(r.url&&r.url.indexOf('partage=')>=0)go=r.url;
}catch(e){}
PrismeNative.shareDone();
location.replace(go);
})();"""
    }

    private lateinit var root: FrameLayout
    /** Les fenêtres ouvertes : la première est Prisme, les suivantes les « nouvel onglet » de la page, par-dessus. */
    private val windows = ArrayList<WebView>()
    private val web: WebView get() = windows.last()
    private val main = Handler(Looper.getMainLooper())
    /** L'hôte de la page de CHAQUE fenêtre (le pont ne répond qu'à Prisme). */
    private val hosts = HashMap<WebView, String>()
    private var fileCallback: ValueCallback<Array<Uri>>? = null
    private var photo: File? = null
    private var pendingInstall = false
    private var progress: AlertDialog? = null
    private var pendingMic: PermissionRequest? = null

    private class Shared(val title: String, val text: String, val uris: List<Uri>) { val cache = HashMap<Int, ByteArray>() }
    @Volatile private var share: Shared? = null
    @Volatile private var shareSent = false
    @Volatile private var findDivers = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        root = FrameLayout(this).apply { setBackgroundColor(Color.parseColor("#101010")) }
        setContentView(root)
        fitBars(root)
        val first = newWindow()
        PhotoProvider.purge(this)
        if (savedInstanceState == null || first.restoreState(savedInstanceState) == null) first.loadUrl(urlFor(intent) ?: START_URL)
        handleIntent(intent, false)
        askNotificationsOnce()
        Push.register(this)
        Updater.checkLater(this) { info -> main.post { if (!isFinishing && Updater.shouldPrompt(this, info)) showUpdate(info) } }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        windows.firstOrNull()?.saveState(outState)
    }

    private fun fitBars(root: FrameLayout) {
        if (Build.VERSION.SDK_INT < 30) return
        @Suppress("DEPRECATION") window.setDecorFitsSystemWindows(false)
        window.insetsController?.setSystemBarsAppearance(0,
            WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS)
        root.setOnApplyWindowInsetsListener { v, insets ->
            val i = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.ime() or WindowInsets.Type.displayCutout())
            v.setPadding(i.left, i.top, i.right, i.bottom)
            WindowInsets.CONSUMED
        }
    }

    private fun isSite(w: WebView) = Rules.isSiteHost(hosts[w])

    /** Une fenêtre neuve, réglée, posée par-dessus les autres. */
    private fun newWindow(): WebView {
        val w = WebView(this)
        val s: WebSettings = w.settings
        s.javaScriptEnabled = true
        s.domStorageEnabled = true
        s.allowFileAccess = false
        s.allowContentAccess = false
        s.mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
        s.cacheMode = WebSettings.LOAD_DEFAULT
        s.setSupportMultipleWindows(true)            // window.open(…, '_blank') → onCreateWindow : une fenêtre par-dessus
        s.javaScriptCanOpenWindowsAutomatically = true
        s.mediaPlaybackRequiresUserGesture = false    // un son lancé par la page après un toucher (podcast, écoute)
        s.userAgentString = s.userAgentString + " PrismeApp/" + BuildConfig.VERSION_NAME
        WebView.setWebContentsDebuggingEnabled(BuildConfig.DEBUG)
        val cm = CookieManager.getInstance()
        cm.setAcceptCookie(true)
        cm.setAcceptThirdPartyCookies(w, true)
        w.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                val u = request.url
                if (Rules.canNavigate(u.scheme, u.host, u.path)) return false
                openOutside(u)
                if (view !== windows.firstOrNull() && view.url.isNullOrEmpty()) main.post { closeWindow(view) }   // fenêtre née pour un lien extérieur
                return true
            }
            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
                val u = request.url
                val scheme = u.scheme?.lowercase()
                if (scheme != "http" && scheme != "https") return null
                if (request.isForMainFrame) {
                    if (!Rules.canNavigate(u.scheme, u.host, u.path)) return blocked()
                    synchronized(hosts) { hosts[view] = u.host ?: "" }
                    return null
                }
                val ph = synchronized(hosts) { hosts[view] }
                return if (Rules.canLoad(ph, u.scheme, u.host, u.path)) null else blocked()
            }
            override fun onPageStarted(view: WebView, url: String, favicon: android.graphics.Bitmap?) {
                if (url.startsWith("http")) synchronized(hosts) { hosts[view] = Uri.parse(url).host ?: "" }
            }
            override fun onPageFinished(view: WebView, url: String) {
                CookieManager.getInstance().flush()
                if (!Rules.isSiteHost(Uri.parse(url).host)) return
                view.evaluateJavascript(DOWNLOAD_HOOK_JS.replace("%CHUNK%", CHUNK.toString()), null)
                if (view === windows.firstOrNull()) {
                    if (share != null && !shareSent) { shareSent = true; view.evaluateJavascript(SHARE_JS, null) }
                    if (findDivers && Rules.isCleanPath(Uri.parse(url).path) && Uri.parse(url).path.let { it == null || it == "/" }) {
                        findDivers = false; view.evaluateJavascript(DIVERS_JS, null)
                    }
                    view.evaluateJavascript(CALL_JS, null)
                    Push.register(this@MainActivity)   // après un login : la session Access existe enfin
                }
            }
            override fun onReceivedError(view: WebView, request: WebResourceRequest, error: android.webkit.WebResourceError) {
                if (request.isForMainFrame && Rules.isSiteHost(request.url.host)) showOffline(view, error.description?.toString() ?: "")
            }
        }
        w.webChromeClient = object : WebChromeClient() {
            override fun onPermissionRequest(request: PermissionRequest) = micRequest(w, request)
            override fun onShowFileChooser(view: WebView, cb: ValueCallback<Array<Uri>>, params: FileChooserParams): Boolean =
                chooseFiles(cb, params)
            override fun onCreateWindow(view: WebView, isDialog: Boolean, isUserGesture: Boolean, resultMsg: Message): Boolean {
                if (windows.size >= WINDOWS_MAX) return false
                val child = newWindow()
                (resultMsg.obj as WebView.WebViewTransport).webView = child
                resultMsg.sendToTarget()
                return true
            }
            override fun onCloseWindow(window: WebView) { closeWindow(window) }
        }
        w.setDownloadListener { url, _, cd, mime, _ -> download(w, url, cd, mime) }
        w.addJavascriptInterface(NativeBridge(w), "PrismeNative")
        root.addView(w, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        windows.add(w)
        return w
    }

    private fun closeWindow(w: WebView) {
        if (windows.size <= 1 || w === windows.first() || w !in windows) return
        windows.remove(w); synchronized(hosts) { hosts.remove(w) }
        root.removeView(w); w.destroy()
    }

    private fun closeOverlays() { while (windows.size > 1) closeWindow(windows.last()) }

    // ---------- le micro de la page ----------

    private fun micRequest(w: WebView, request: PermissionRequest) {
        val audio = request.resources.contains(PermissionRequest.RESOURCE_AUDIO_CAPTURE)
        if (!audio || !isSite(w)) { request.deny(); return }
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
            request.grant(arrayOf(PermissionRequest.RESOURCE_AUDIO_CAPTURE)); return
        }
        pendingMic?.deny(); pendingMic = request
        requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), REQ_MIC)
    }

    private fun askNotificationsOnce() {
        if (Build.VERSION.SDK_INT < 33 || !Push.configured()) return
        if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) return
        val p = getSharedPreferences("prisme", MODE_PRIVATE)
        if (p.getBoolean("notif_asked", false)) return
        p.edit().putBoolean("notif_asked", true).apply()
        requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), REQ_NOTIF)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQ_MIC) {
            val r = pendingMic; pendingMic = null
            if (grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED) r?.grant(arrayOf(PermissionRequest.RESOURCE_AUDIO_CAPTURE))
            else { r?.deny(); Toast.makeText(this, R.string.mic_denied, Toast.LENGTH_LONG).show() }
        }
    }

    // ---------- le pont : téléchargements et partage ----------

    private class Saving(val uri: Uri, val out: OutputStream, val name: String, val max: Long) { var written = 0L }
    private val savings = HashMap<String, Saving>()

    private fun beginSave(name: String?, mime: String?): Saving? = try {
        val fname = Rules.downloadName(name)
        val cv = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, fname)
            put(MediaStore.Downloads.MIME_TYPE, mime?.substringBefore(';')?.trim()?.takeIf { it.contains('/') } ?: "application/octet-stream")
            put(MediaStore.Downloads.IS_PENDING, 1)
        }
        val uri = contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, cv) ?: throw IllegalStateException("MediaStore")
        val out = contentResolver.openOutputStream(uri) ?: throw IllegalStateException("écriture")
        Saving(uri, out, fname, Rules.SAVE_MAX_BYTES)
    } catch (e: Exception) { toastMain(getString(R.string.save_failed, e.message ?: "")); null }

    private fun endSave(sv: Saving) {
        try {
            sv.out.close()
            contentResolver.update(sv.uri, ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }, null, null)
            toastMain(getString(R.string.saved, sv.name))
        } catch (e: Exception) { dropSave(sv); toastMain(getString(R.string.save_failed, e.message ?: "")) }
    }

    private fun dropSave(sv: Saving) {
        try { sv.out.close() } catch (_: Exception) { }
        try { contentResolver.delete(sv.uri, null, null) } catch (_: Exception) { }
    }

    /** Un téléchargement https de Prisme (⤓) : récupéré avec la session de la WebView, enregistré dans Téléchargements. */
    private fun download(w: WebView, url: String, cd: String?, mime: String?) {
        if (url.startsWith("blob:") || url.startsWith("data:")) return   // la page passe par le pont (DOWNLOAD_HOOK_JS)
        val u = Uri.parse(url)
        if (!Rules.isSiteHost(u.host) || u.scheme != "https") { openOutside(u); return }
        val guess = Rules.dispositionName(cd) ?: u.lastPathSegment
        toastMain(getString(R.string.downloading, Rules.downloadName(guess)))
        val cookie = CookieManager.getInstance().getCookie(url)
        val ua = w.settings.userAgentString
        Thread {
            var sv: Saving? = null
            try {
                val c = (URL(url).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 20_000; readTimeout = 60_000; instanceFollowRedirects = false
                    if (cookie != null) setRequestProperty("Cookie", cookie)
                    setRequestProperty("User-Agent", ua)
                }
                if (c.responseCode != 200) throw IllegalStateException("HTTP " + c.responseCode)
                val name = Rules.dispositionName(c.getHeaderField("Content-Disposition")) ?: guess
                sv = beginSave(name, c.contentType ?: mime) ?: return@Thread
                c.inputStream.use { ins ->
                    val buf = ByteArray(65536)
                    while (true) {
                        val n = ins.read(buf); if (n < 0) break
                        sv.written += n
                        if (sv.written > sv.max) throw IllegalStateException("trop lourd")
                        sv.out.write(buf, 0, n)
                    }
                }
                c.disconnect()
                endSave(sv)
            } catch (e: Exception) {
                sv?.let { dropSave(it) }
                toastMain(getString(R.string.save_failed, e.message ?: ""))
            }
        }.start()
    }

    inner class NativeBridge(private val w: WebView) {
        private fun ok() = Rules.isSiteHost(synchronized(hosts) { hosts[w] })

        @JavascriptInterface
        fun saveBegin(name: String?, mime: String?, size: Double): String {
            if (!ok() || size < 0 || size > Rules.SAVE_MAX_BYTES) return ""
            val sv = beginSave(name, mime) ?: return ""
            val id = java.util.UUID.randomUUID().toString()
            synchronized(savings) { savings[id] = sv }
            return id
        }

        @JavascriptInterface
        fun saveChunk(id: String?, b64: String?): Boolean {
            val sv = synchronized(savings) { savings[id] } ?: return false
            return try {
                val bytes = Base64.decode(b64 ?: "", Base64.DEFAULT)
                sv.written += bytes.size
                if (sv.written > sv.max) throw IllegalStateException("trop lourd")
                sv.out.write(bytes); true
            } catch (e: Exception) {
                synchronized(savings) { savings.remove(id) }; dropSave(sv)
                toastMain(getString(R.string.save_failed, e.message ?: "")); false
            }
        }

        /** Le verrou de Prisme (Verrou) : la réponse revient à la page par `window.verrouSigne`, si elle est encore la nôtre. */
        @JavascriptInterface
        fun verrouSigner(defi: String?) {
            if (!ok()) return
            main.post { if (!isFinishing) Verrou.signer(this@MainActivity, defi) { if (ok() && w in windows) w.evaluateJavascript(Verrou.js(it), null) } }
        }

        @JavascriptInterface
        fun diversFound(cid: String?) {
            if (ok() && Rules.cidOk(cid)) getSharedPreferences("prisme", MODE_PRIVATE).edit().putString(PREF_DIVERS, cid).apply()
        }

        /** Un minuteur dans l'app Horloge, sans l'ouvrir (demandé par Prisme : « mets-moi un minuteur de dix minutes »). */
        @JavascriptInterface
        fun minuteur(secondes: Int, libelle: String?): Boolean {
            if (!ok() || !Rules.timerOk(secondes)) return false
            val i = Intent(android.provider.AlarmClock.ACTION_SET_TIMER)
                .putExtra(android.provider.AlarmClock.EXTRA_LENGTH, secondes)
                .putExtra(android.provider.AlarmClock.EXTRA_SKIP_UI, true)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            Rules.timerLabel(libelle).takeIf { it.isNotEmpty() }?.let { i.putExtra(android.provider.AlarmClock.EXTRA_MESSAGE, it) }
            return try { startActivity(i); true } catch (_: Exception) { false }
        }

        /** Un lien https ouvert par le téléphone (Google Maps l'ouvre dans son app). */
        @JavascriptInterface
        fun ouvrir(url: String?): Boolean {
            if (!ok() || !Rules.actionUrlOk(url)) return false
            return try { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); true } catch (_: Exception) { false }
        }

        /** L'itinéraire Google Maps vers une adresse. */
        @JavascriptInterface
        fun itineraire(destination: String?): Boolean = ouvrir(Rules.mapsDirUrl(destination))

        @JavascriptInterface
        fun voixAppel(on: Boolean) {
            if (!ok() || w !== windows.firstOrNull()) return
            main.post {
                if (on) {
                    CallService.hangUp = { main.post { windows.firstOrNull()?.evaluateJavascript(HANG_UP_JS, null) } }
                    CallService.start(this@MainActivity)
                } else {
                    CallService.hangUp = null
                    CallService.stop(this@MainActivity)
                }
            }
        }

        @JavascriptInterface
        fun saveEnd(id: String?) { synchronized(savings) { savings.remove(id) }?.let { endSave(it) } }

        @JavascriptInterface
        fun saveFail(msg: String?) { if (ok()) toastMain(getString(R.string.save_failed, (msg ?: "").take(80))) }

        @JavascriptInterface fun shareTitle(): String = if (ok()) share?.title ?: "" else ""
        @JavascriptInterface fun shareText(): String = if (ok()) share?.text ?: "" else ""
        @JavascriptInterface fun shareCount(): Int = if (ok()) share?.uris?.size ?: 0 else 0

        @JavascriptInterface
        fun shareMeta(i: Int): String {
            val sh = share
            if (!ok() || sh == null || i !in sh.uris.indices) return "{\"ok\":false}"
            val uri = sh.uris[i]
            return try {
                var name: String? = null
                contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c -> if (c.moveToFirst()) name = c.getString(0) }
                val bytes = contentResolver.openInputStream(uri)?.use { ins ->
                    val buf = java.io.ByteArrayOutputStream(); val b = ByteArray(65536); var total = 0L
                    while (true) { val n = ins.read(b); if (n < 0) break; total += n; if (total > Rules.SHARE_FILE_BYTES) throw IllegalStateException("trop lourd"); buf.write(b, 0, n) }
                    buf.toByteArray()
                } ?: throw IllegalStateException("illisible")
                sh.cache[i] = bytes
                JSONObject().put("ok", true).put("name", Rules.shareName(name, i)).put("type", Rules.shareMime(contentResolver.getType(uri))).toString()
            } catch (e: Exception) {
                toastMain(getString(R.string.share_failed, e.message ?: "")); "{\"ok\":false}"
            }
        }

        @JavascriptInterface
        fun shareChunk(i: Int, k: Int): String {
            if (!ok()) return ""
            val bytes = share?.cache?.get(i) ?: return ""
            val from = k.toLong() * CHUNK
            if (k < 0 || from >= bytes.size) { share?.cache?.remove(i); return "" }
            val to = minOf(bytes.size.toLong(), from + CHUNK).toInt()
            return Base64.encodeToString(bytes, from.toInt(), to - from.toInt(), Base64.NO_WRAP)
        }

        @JavascriptInterface
        fun shareDone() { if (ok()) share = null }
    }

    private fun toastMain(msg: String) = main.post { if (!isFinishing) Toast.makeText(this, msg, Toast.LENGTH_LONG).show() }

    private fun blocked() = WebResourceResponse("text/plain", "utf-8", 403, "Forbidden",
        mapOf("Cache-Control" to "no-store"), ByteArrayInputStream(ByteArray(0)))

    // ---------- les champs <input type="file"> ----------

    private fun chooseFiles(cb: ValueCallback<Array<Uri>>, params: WebChromeClient.FileChooserParams): Boolean {
        fileCallback?.onReceiveValue(null)
        fileCallback = cb
        photo = null
        val accept = Rules.acceptList(params.acceptTypes)
        val camera = if (Rules.acceptsImages(accept)) cameraIntent() else null
        val intent = if (Rules.cameraDirect(accept, params.isCaptureEnabled) && camera != null) camera else {
            val pick = Intent(Intent.ACTION_GET_CONTENT).addCategory(Intent.CATEGORY_OPENABLE).setType(Rules.pickerMime(accept))
            if (params.mode == WebChromeClient.FileChooserParams.MODE_OPEN_MULTIPLE) pick.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
            Intent.createChooser(pick, getString(R.string.pick_title)).apply {
                if (camera != null) putExtra(Intent.EXTRA_INITIAL_INTENTS, arrayOf(camera))
            }
        }
        return try { startActivityForResult(intent, REQ_FILES); true } catch (_: ActivityNotFoundException) {
            fileCallback = null; photo?.delete(); photo = null; false
        }
    }

    private fun cameraIntent(): Intent? {
        val i = Intent(MediaStore.ACTION_IMAGE_CAPTURE)
        val apps = packageManager.queryIntentActivities(i, 0)
        if (apps.isEmpty()) return null
        val f = try { PhotoProvider.newPhoto(this) } catch (_: Exception) { return null }
        val uri = PhotoProvider.uriFor(this, f)
        photo = f
        val grant = Intent.FLAG_GRANT_WRITE_URI_PERMISSION or Intent.FLAG_GRANT_READ_URI_PERMISSION
        apps.forEach { grantUriPermission(it.activityInfo.packageName, uri, grant) }
        return i.putExtra(MediaStore.EXTRA_OUTPUT, uri).addFlags(grant).apply { clipData = ClipData.newRawUri("", uri) }
    }

    private fun filesResult(resultCode: Int, data: Intent?) {
        val cb = fileCallback ?: return
        fileCallback = null
        val p = photo; photo = null
        val chosen = ArrayList<String>()
        if (resultCode == RESULT_OK && data != null) {
            val clip = data.clipData
            if (clip != null) for (k in 0 until clip.itemCount) clip.getItemAt(k).uri?.let { chosen.add(it.toString()) }
            else data.data?.let { chosen.add(it.toString()) }
        }
        val pUri = p?.let { PhotoProvider.uriFor(this, it).toString() }
        val out = if (resultCode == RESULT_OK) Rules.pickResult(chosen.filter { it != pUri }, pUri, p?.length() ?: 0) else emptyList()
        if (p != null && pUri !in out) p.delete()
        if (p != null) revokeUriPermission(PhotoProvider.uriFor(this, p), Intent.FLAG_GRANT_WRITE_URI_PERMISSION or Intent.FLAG_GRANT_READ_URI_PERMISSION)
        cb.onReceiveValue(if (out.isEmpty()) null else out.map { Uri.parse(it) }.toTypedArray())
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        if (requestCode == REQ_FILES) filesResult(resultCode, data) else super.onActivityResult(requestCode, resultCode, data)
    }

    // ---------- partage entrant, notifications, raccourci ----------

    @Suppress("DEPRECATION")
    private fun sharedUris(i: Intent): List<Uri> {
        val out = ArrayList<Uri>()
        if (i.action == Intent.ACTION_SEND_MULTIPLE) i.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM)?.let { out.addAll(it) }
        else (i.getParcelableExtra<Uri>(Intent.EXTRA_STREAM))?.let { out.add(it) }
        return out.filter { it.scheme == "content" }.take(Rules.SHARE_FILES_MAX)
    }

    override fun onStop() {
        super.onStop()
        window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)   // l'écran gardé allumé ne vaut que pour la voix lancée
    }

    private fun urlFor(i: Intent?): String? {
        if (i == null) return null
        i.getStringExtra(Push.EXTRA_CID)?.let { cid -> i.removeExtra(Push.EXTRA_CID); return Rules.convUrl(SITE, cid) }
        return when (i.action) {
            ACTION_DIVERS -> {
                val cid = getSharedPreferences("prisme", MODE_PRIVATE).getString(PREF_DIVERS, null)
                if (!Rules.cidOk(cid)) findDivers = true
                window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)   // éteint, le micro de la page est coupé
                Rules.voiceUrl(SITE)
            }
            Intent.ACTION_SEND, Intent.ACTION_SEND_MULTIPLE -> {
                share = Shared((i.getStringExtra(Intent.EXTRA_SUBJECT) ?: "").take(500),
                    (i.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString() ?: "").take(Rules.SHARE_TEXT_MAX), sharedUris(i))
                shareSent = false
                START_URL
            }
            else -> null
        }
    }

    private fun handleIntent(i: Intent?, fresh: Boolean = true) {
        if (i?.action == ACTION_CHECK) { main.post { checkNow() }; return }
        if (fresh) urlFor(i)?.let { u -> main.post { closeOverlays(); windows.first().loadUrl(u) } }
    }

    // ---------- la mise à jour ----------

    private fun checkNow() {
        Toast.makeText(this, R.string.checking, Toast.LENGTH_SHORT).show()
        Thread {
            val r = Updater.check(this)
            main.post {
                if (isFinishing) return@post
                when {
                    !r.optBoolean("ok") -> Toast.makeText(this, getString(R.string.check_failed, r.optString("error")), Toast.LENGTH_LONG).show()
                    r.optBoolean("available") -> showUpdate(r)
                    else -> Toast.makeText(this, getString(R.string.up_to_date, BuildConfig.VERSION_NAME), Toast.LENGTH_LONG).show()
                }
            }
        }.start()
    }

    private fun showUpdate(info: JSONObject) {
        val latest = info.optJSONObject("latest") ?: return
        Updater.markPrompted(this, info)
        val size = latest.optLong("size")
        val msg = StringBuilder()
        latest.optString("notes").takeIf { it.isNotBlank() }?.let { msg.append(it).append("\n\n") }
        msg.append(getString(R.string.upd_installed, BuildConfig.VERSION_NAME))
        if (size > 0) msg.append(" · ").append(String.format("%.1f Mo", size / 1048576.0))
        AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
            .setTitle(getString(R.string.upd_title, latest.optString("name")))
            .setMessage(msg.toString())
            .setPositiveButton(R.string.upd_go) { _, _ -> startInstall() }
            .setNegativeButton(R.string.later, null)
            .show()
    }

    private fun startInstall() {
        if (!packageManager.canRequestPackageInstalls()) {
            pendingInstall = true
            AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
                .setTitle(R.string.unknown_title).setMessage(R.string.unknown_body)
                .setPositiveButton(R.string.unknown_open) { _, _ ->
                    try { startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:$packageName"))) } catch (_: Exception) { }
                }
                .setNegativeButton(R.string.later) { _, _ -> pendingInstall = false }
                .show()
            return
        }
        pendingInstall = false
        val dlg = AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
            .setTitle(R.string.upd_running).setMessage(getString(R.string.upd_download, 0)).setCancelable(false).show()
        progress = dlg
        val r = Updater.install(this) { ev, data ->
            main.post {
                when (ev) {
                    "update-progress" -> {
                        val total = data.optLong("total"); val done = data.optLong("done")
                        dlg.setMessage(if (data.optBoolean("verified")) getString(R.string.upd_verified)
                            else getString(R.string.upd_download, if (total > 0) (done * 100 / total).toInt() else 0))
                    }
                    "update-ready" -> { dlg.dismiss(); Toast.makeText(this, R.string.upd_confirm, Toast.LENGTH_LONG).show() }
                    "update-error" -> {
                        dlg.dismiss()
                        AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
                            .setTitle(R.string.upd_failed).setMessage(data.optString("error")).setPositiveButton(R.string.close, null).show()
                    }
                }
            }
        }
        if (!r.optBoolean("ok")) {
            dlg.dismiss()
            Toast.makeText(this, getString(R.string.upd_refused, r.optString("error")), Toast.LENGTH_LONG).show()
        }
    }

    // ---------- le reste ----------

    private fun showOffline(w: WebView, detail: String) {
        val html = """<!doctype html><html lang="fr"><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
<body style="margin:0;background:#101010;color:#fdfbf0;font:16px system-ui;display:flex;min-height:100vh;align-items:center;justify-content:center;text-align:center">
<div style="padding:24px;max-width:360px"><h2 style="font-weight:600;margin:0 0 10px">${getString(R.string.offline_title)}</h2>
<p style="color:#a8a39a;line-height:1.45">${getString(R.string.offline_body)}</p><p style="color:#6b675f;font-size:12px">${detail.replace("<", "&lt;")}</p>
<a href="$START_URL" style="display:inline-block;margin-top:14px;padding:12px 22px;border-radius:999px;background:#fdfbf0;color:#101010;text-decoration:none;font-weight:600">${getString(R.string.offline_retry)}</a></div></body></html>"""
        w.loadDataWithBaseURL("about:blank", html, "text/html", "utf-8", null)
    }

    private fun openOutside(u: Uri) {
        val s = u.scheme?.lowercase()
        if (s != "https" && s != "http" && s != "mailto" && s != "tel") return
        try { startActivity(Intent(Intent.ACTION_VIEW, u).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } catch (_: Exception) { }
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        val w = web
        when {
            w.canGoBack() && isSite(w) -> w.goBack()            // une couche de la page (elle tient son historique)
            windows.size > 1 -> closeWindow(w)                  // une fenêtre « nouvel onglet » se referme
            else -> moveTaskToBack(true)
        }
    }

    override fun onNewIntent(intent: Intent?) { super.onNewIntent(intent); setIntent(intent); handleIntent(intent) }

    override fun onResume() {
        super.onResume()
        if (pendingInstall && packageManager.canRequestPackageInstalls()) startInstall()
    }

    override fun onDestroy() {
        fileCallback?.onReceiveValue(null); fileCallback = null
        progress?.dismiss()
        pendingMic?.deny(); pendingMic = null
        synchronized(savings) { savings.values.forEach { dropSave(it) }; savings.clear() }
        CallService.hangUp = null
        CallService.stop(this)
        windows.forEach { it.destroy() }; windows.clear()
        super.onDestroy()
    }
}
