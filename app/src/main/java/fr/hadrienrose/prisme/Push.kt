package fr.hadrienrose.prisme

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.util.Log
import android.webkit.CookieManager
import com.google.firebase.FirebaseApp
import com.google.firebase.FirebaseOptions
import com.google.firebase.messaging.FirebaseMessaging
import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.security.interfaces.ECPublicKey

/**
 * Les notifications de Prisme dans l'app (ce que le service worker fait pour la page installée par Chrome) :
 *  - l'app a SA paire de clés (p256dh + auth, gardées dans ses préférences privées) ;
 *  - elle s'abonne chez Prisme par la même porte que la page (`POST /api/push/abonnement`), avec pour endpoint
 *    `fcm:<jeton Firebase>` et la session Cloudflare Access de la WebView ;
 *  - le serveur chiffre {titre, texte, tag, cid} pour ces clés et l'envoie par Firebase (donnée `c`, base64url) ;
 *  - l'app déchiffre et montre la notification ; un toucher ouvre la conversation (/?conv=<cid>).
 */
object Push {
    private const val TAG = "Prisme"
    private const val PREF = "prisme-push"
    const val CHANNEL = "prisme"
    const val EXTRA_CID = "fr.hadrienrose.prisme.CID"

    fun configured() = BuildConfig.FB_APP.isNotEmpty() && BuildConfig.FB_KEY.isNotEmpty() && BuildConfig.FB_PROJECT.isNotEmpty()

    /** Démarre Firebase avec les identifiants posés à la construction (aucun google-services.json dans l'APK). */
    fun init(ctx: Context): Boolean {
        if (!configured()) return false
        if (FirebaseApp.getApps(ctx).isNotEmpty()) return true
        return try {
            FirebaseApp.initializeApp(ctx, FirebaseOptions.Builder()
                .setApplicationId(BuildConfig.FB_APP).setApiKey(BuildConfig.FB_KEY)
                .setProjectId(BuildConfig.FB_PROJECT).setGcmSenderId(BuildConfig.FB_SENDER).build())
            true
        } catch (e: Exception) { Log.w(TAG, "Firebase : " + e.message); false }
    }

    private fun prefs(ctx: Context) = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE)

    /** (privée brute, publique 65 octets, auth 16 octets) : créées une fois, puis les mêmes. */
    @Synchronized
    fun keys(ctx: Context): Triple<ByteArray, ByteArray, ByteArray> {
        val p = prefs(ctx)
        val priv = p.getString("priv", null); val pub = p.getString("pub", null); val auth = p.getString("auth", null)
        if (priv != null && pub != null && auth != null) return Triple(WebPush.b64uDec(priv), WebPush.b64uDec(pub), WebPush.b64uDec(auth))
        val kp = WebPush.newKeyPair()
        val a = ByteArray(16).also { java.security.SecureRandom().nextBytes(it) }
        val pr = WebPush.privateBytes(kp.private as java.security.interfaces.ECPrivateKey)
        val pu = WebPush.publicBytes(kp.public as ECPublicKey)
        p.edit().putString("priv", WebPush.b64u(pr)).putString("pub", WebPush.b64u(pu)).putString("auth", WebPush.b64u(a)).commit()
        return Triple(pr, pu, a)
    }

    /** Demande le jeton Firebase puis s'abonne chez Prisme (à chaque ouverture : idempotent côté serveur). */
    fun register(ctx: Context) {
        if (!init(ctx)) return
        try {
            FirebaseMessaging.getInstance().token.addOnCompleteListener { t ->
                if (t.isSuccessful) Thread { subscribe(ctx.applicationContext, t.result) }.start()
                else Log.w(TAG, "jeton Firebase : " + t.exception?.message)
            }
        } catch (e: Exception) { Log.w(TAG, "jeton Firebase : " + e.message) }
    }

    /** POST /api/push/abonnement, avec les cookies de la WebView (la session Access). Rend le code HTTP (0 = injoignable). */
    fun subscribe(ctx: Context, token: String?): Int {
        val ep = Rules.fcmEndpoint(token) ?: return 0
        val (_, pub, auth) = keys(ctx)
        val body = JSONObject().put("endpoint", ep)
            .put("keys", JSONObject().put("p256dh", WebPush.b64u(pub)).put("auth", WebPush.b64u(auth)))
            .put("appareil", "App Prisme · " + Build.MODEL).toString().toByteArray()
        val cookie = CookieManager.getInstance().getCookie(BuildConfig.SITE) ?: return 0
        return try {
            val c = (URL(BuildConfig.SITE + "/api/push/abonnement").openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"; doOutput = true; connectTimeout = 15_000; readTimeout = 15_000
                instanceFollowRedirects = false
                setRequestProperty("Content-Type", "application/json"); setRequestProperty("Cookie", cookie)
                setRequestProperty("User-Agent", "PrismeApp/" + BuildConfig.VERSION_NAME)
            }
            c.outputStream.use { it.write(body) }
            val code = c.responseCode
            if (code == 200) prefs(ctx).edit().putString("subscribed", token).putLong("subscribed_at", System.currentTimeMillis()).apply()
            else Log.w(TAG, "abonnement : HTTP $code")
            c.disconnect(); code
        } catch (e: Exception) { Log.w(TAG, "abonnement : " + e.message); 0 }
    }

    fun ensureChannel(ctx: Context) {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(CHANNEL) != null) return
        nm.createNotificationChannel(NotificationChannel(CHANNEL, ctx.getString(R.string.notif_channel), NotificationManager.IMPORTANCE_HIGH)
            .apply { description = ctx.getString(R.string.notif_channel_desc) })
    }

    /** Le message chiffré (donnée `c`) → la notification ; un message illisible n'affiche rien (journal seulement). */
    fun show(ctx: Context, data: Map<String, String>) {
        val c = data["c"] ?: return
        val json = try {
            val (priv, pub, auth) = keys(ctx)
            JSONObject(String(WebPush.decrypt(WebPush.b64uDec(c), WebPush.privateFrom(priv), pub, auth), Charsets.UTF_8))
        } catch (e: Exception) { Log.w(TAG, "notification illisible : " + e.message); return }
        val titre = json.optString("titre").ifBlank { "Prisme" }.take(200)
        val texte = json.optString("texte").take(1000)
        val tag = json.optString("tag").ifBlank { "prisme" }.take(64)
        val cid = json.optString("cid").takeIf { Rules.cidOk(it) }
        ensureChannel(ctx)
        val open = Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            .putExtra(EXTRA_CID, cid ?: "")
        val pi = PendingIntent.getActivity(ctx, tag.hashCode(), open, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val n = android.app.Notification.Builder(ctx, CHANNEL)
            .setSmallIcon(R.drawable.ic_notif).setContentTitle(titre).setContentText(texte)
            .setStyle(android.app.Notification.BigTextStyle().bigText(texte))
            .setAutoCancel(true).setContentIntent(pi).setCategory(android.app.Notification.CATEGORY_MESSAGE).build()
        try { ctx.getSystemService(NotificationManager::class.java).notify(tag, 1, n) } catch (_: SecurityException) { }
    }
}

/** Firebase : un nouveau jeton → réabonnement ; un message → la notification déchiffrée. */
class PrismeMessaging : FirebaseMessagingService() {
    override fun onNewToken(token: String) { Thread { Push.subscribe(applicationContext, token) }.start() }
    override fun onMessageReceived(message: RemoteMessage) { Push.show(applicationContext, message.data) }
}
