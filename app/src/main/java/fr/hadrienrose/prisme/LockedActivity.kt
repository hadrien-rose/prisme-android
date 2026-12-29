package fr.hadrienrose.prisme

import android.annotation.SuppressLint
import android.app.Activity
import android.app.KeyguardManager
import android.content.Intent
import android.net.Uri
import android.graphics.Color
import android.os.Bundle
import android.Manifest
import android.content.pm.PackageManager
import android.view.WindowManager
import android.webkit.CookieManager
import android.webkit.PermissionRequest
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import java.io.ByteArrayInputStream

/**
 * Prisme par-dessus l'écran de verrouillage, sans empreinte : la conversation « Divers » et rien d'autre
 * (Rules.lockedAllows). Pas de fichiers, pas de téléchargements, pas de fenêtres, pas de liens vers l'extérieur.
 * Se referme dès qu'on la quitte : elle ne reste jamais derrière l'écran de verrouillage.
 */
class LockedActivity : Activity() {
    companion object { const val EXTRA_CID = "cid" }

    private var web: WebView? = null
    @Volatile private var host: String? = null     // l'hôte de la page affichée (le pont ne répond qu'au site)
    @Volatile private var graceUntil = 0L          // l'Horloge passe un instant devant pour lancer un minuteur : ne pas se fermer

    /** Les actions sur le téléphone demandées par la page (les mêmes bornes que dans l'app déverrouillée). */
    inner class Bridge {
        private fun ok() = Rules.isSiteHost(host)

        /** Le verrou de Prisme (Verrou) : la réponse revient à la page par `window.verrouSigne`, si elle est encore la nôtre. */
        @android.webkit.JavascriptInterface
        fun verrouSigner(defi: String?) {
            if (!ok()) return
            runOnUiThread { if (!isFinishing) Verrou.signer(this@LockedActivity, defi) { if (ok()) web?.evaluateJavascript(Verrou.js(it), null) } }
        }

        @android.webkit.JavascriptInterface
        fun minuteur(secondes: Int, libelle: String?): Boolean {
            if (!ok() || !Rules.timerOk(secondes)) return false
            val i = Intent(android.provider.AlarmClock.ACTION_SET_TIMER)
                .putExtra(android.provider.AlarmClock.EXTRA_LENGTH, secondes)
                .putExtra(android.provider.AlarmClock.EXTRA_SKIP_UI, true)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            Rules.timerLabel(libelle).takeIf { it.isNotEmpty() }?.let { i.putExtra(android.provider.AlarmClock.EXTRA_MESSAGE, it) }
            graceUntil = android.os.SystemClock.elapsedRealtime() + 4000
            return try { startActivity(i); true } catch (_: Exception) { graceUntil = 0; false }
        }

        /** Un lien https : le téléphone demande l'empreinte s'il est verrouillé, puis l'ouvre (Google Maps dans son app). */
        @android.webkit.JavascriptInterface
        fun ouvrir(url: String?): Boolean {
            if (!ok() || !Rules.actionUrlOk(url)) return false
            val i = Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            runOnUiThread {
                val km = getSystemService(KeyguardManager::class.java)
                val go = { try { startActivity(i) } catch (_: Exception) {} }
                if (km != null && km.isKeyguardLocked) {
                    km.requestDismissKeyguard(this@LockedActivity, object : KeyguardManager.KeyguardDismissCallback() {
                        override fun onDismissSucceeded() { go() }
                    })
                } else go()
            }
            return true
        }

        @android.webkit.JavascriptInterface
        fun itineraire(destination: String?): Boolean = ouvrir(Rules.mapsDirUrl(destination))
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val cid = intent.getStringExtra(EXTRA_CID)
        if (!Rules.cidOk(cid)) { finish(); return }
        setShowWhenLocked(true)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)   // éteint, le micro de la page est coupé
        val w = WebView(this)
        w.setBackgroundColor(Color.parseColor("#101010"))
        val s: WebSettings = w.settings
        s.javaScriptEnabled = true
        s.domStorageEnabled = true
        s.allowFileAccess = false
        s.allowContentAccess = false
        s.mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
        s.mediaPlaybackRequiresUserGesture = false   // la voix parle sans qu'on touche l'écran
        s.setSupportMultipleWindows(false)
        s.javaScriptCanOpenWindowsAutomatically = false
        s.userAgentString = s.userAgentString + " PrismeApp/" + BuildConfig.VERSION_NAME + " PrismeVerrouille"
        CookieManager.getInstance().apply { setAcceptCookie(true); setAcceptThirdPartyCookies(w, true) }
        w.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                val u = request.url
                return !Rules.lockedAllows(true, u.scheme, u.host, u.path, cid)
            }
            override fun onPageStarted(view: WebView, url: String, favicon: android.graphics.Bitmap?) {
                host = Uri.parse(url).host
            }
            override fun onPageFinished(view: WebView, url: String) {
                // « Divers » seule : ni « Rattacher un dossier », ni les pastilles de dossier
                view.evaluateJavascript("(function(){var s=document.createElement('style');s.textContent='#mailPill,#srvPill,#pcPill{display:none!important}';document.head.appendChild(s);})();", null)
            }
            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
                val u = request.url
                val sch = u.scheme?.lowercase()
                if (sch != "http" && sch != "https") return null
                if (Rules.lockedAllows(request.isForMainFrame, u.scheme, u.host, u.path, cid)) return null
                return WebResourceResponse("application/json", "utf-8", 403, "Forbidden", null,
                    ByteArrayInputStream("""{"error":"verrouillé"}""".toByteArray()))
            }
        }
        w.webChromeClient = object : WebChromeClient() {
            // le micro seul, et seulement si l'app l'a déjà (aucune demande d'autorisation par-dessus l'écran verrouillé)
            override fun onPermissionRequest(request: PermissionRequest) {
                val audio = request.resources.contains(PermissionRequest.RESOURCE_AUDIO_CAPTURE) &&
                    Rules.isSiteHost(request.origin.host) &&
                    checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
                if (audio) request.grant(arrayOf(PermissionRequest.RESOURCE_AUDIO_CAPTURE)) else request.deny()
            }
        }
        w.addJavascriptInterface(Bridge(), "PrismeNative")
        w.setDownloadListener { _, _, _, _, _ -> }
        val root = android.widget.FrameLayout(this).apply { setBackgroundColor(Color.parseColor("#101010")); addView(w) }
        root.setOnApplyWindowInsetsListener { v, insets ->
            val i = insets.getInsets(android.view.WindowInsets.Type.systemBars() or android.view.WindowInsets.Type.ime() or
                android.view.WindowInsets.Type.displayCutout())
            v.setPadding(i.left, i.top, i.right, i.bottom)
            android.view.WindowInsets.CONSUMED
        }
        setContentView(root)
        web = w
        w.loadUrl(Rules.voiceUrl(MainActivity.SITE))
    }

    override fun onStop() {
        super.onStop()
        if (android.os.SystemClock.elapsedRealtime() < graceUntil) { graceUntil = 0; return }
        finish()
    }

    override fun onDestroy() {
        web?.apply { stopLoading(); destroy() }
        web = null
        super.onDestroy()
    }
}
