package fr.hadrienrose.prisme

import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * Les règles PURES de l'app (testées sans Android, app/src/test) : où une fenêtre peut aller et ce qu'elle peut charger,
 * le fichier confiné d'une photo, ce que demande un champ <input type="file">, le partage, les notifications, les versions.
 */
object Rules {
    /** Le site de Prisme : la fenêtre y va partout (chat, Mails, Pièces, Dictée, Apprendre…). */
    const val HOST = "chat.hadrien-rose.com"
    /** Les autres sites d'Hadrien que la page peut charger (jamais une navigation : un lien vers eux s'ouvre dehors). */
    private const val FAMILY = "hadrien-rose.com"
    private val LOCKED_VERROU = listOf("etat", "defi", "ouvrir", "usage").map { "/api/verrou/$it" }
    private val LOGIN_HOSTS = listOf("cloudflareaccess.com")
    const val RELEASES = "https://github.com/hadrien-rose/prisme-android/releases/download/"

    val ZONE: ZoneId = ZoneId.of("Europe/Paris")
    const val DAY_MS = 24 * 3600 * 1000L

    private val PHOTO_RE = Regex("^photo-[0-9]{8}-[0-9]{6}(-[0-9]{1,3})?\\.jpg$")
    private val IMAGE_EXT = setOf(".png", ".jpg", ".jpeg", ".gif", ".webp", ".heic", ".heif")

    fun isSiteHost(host: String?): Boolean = host.equals(HOST, ignoreCase = true)

    fun isFamilyHost(host: String?): Boolean {
        val h = host?.lowercase() ?: return false
        return h == FAMILY || h.endsWith(".$FAMILY")
    }

    fun isLoginHost(host: String?): Boolean {
        if (host.isNullOrBlank()) return false
        val h = host.lowercase()
        return LOGIN_HOSTS.any { h == it || h.endsWith(".$it") }
    }

    fun isCleanPath(path: String?): Boolean {
        if (path == null || !path.startsWith("/")) return false
        val low = path.lowercase()
        if ('\\' in path || "//" in path || "%2e" in low || "%2f" in low || "%5c" in low) return false
        return path.split('/').none { it == "." || it == ".." }
    }

    /** Une fenêtre de l'app peut-elle aller là ? Prisme et le login Access ; sinon le lien s'ouvre dans le navigateur. */
    fun canNavigate(scheme: String?, host: String?, path: String?): Boolean {
        if (!scheme.equals("https", ignoreCase = true)) return false
        if (isLoginHost(host)) return true
        if (!isSiteHost(host)) return false
        return isCleanPath(if (path.isNullOrEmpty()) "/" else path)
    }

    /** La page peut-elle charger cette adresse ? Les sites d'Hadrien (https), et tout pour le login Cloudflare. */
    fun canLoad(pageHost: String?, scheme: String?, host: String?, path: String?): Boolean {
        if (!scheme.equals("https", ignoreCase = true)) return false
        if (isFamilyHost(host)) return isCleanPath(if (path.isNullOrEmpty()) "/" else path)
        if (isLoginHost(host)) return true
        return isLoginHost(pageHost)
    }

    /**
     * Téléphone verrouillé (LockedActivity) : seule la conversation « Divers » passe. La page de Prisme (`/`), ses
     * fichiers statiques, l'API de cette conversation-là ; rien d'autre de Prisme (liste des conversations, mails,
     * pièces…), aucun autre site d'Hadrien. Le login Access reste possible. C'est une barrière de l'app : le serveur
     * devra faire la même chose pour de bon.
     */
    fun lockedAllows(mainFrame: Boolean, scheme: String?, host: String?, path: String?, cid: String?): Boolean {
        if (!scheme.equals("https", ignoreCase = true)) return false
        if (isLoginHost(host)) return true
        if (!isSiteHost(host) || !cidOk(cid)) return false
        val p = if (path.isNullOrEmpty()) "/" else path
        if (!isCleanPath(p)) return false
        if (mainFrame) return p == "/"
        if (!p.startsWith("/api/")) return true
        if (p.startsWith("/api/vive-voix/")) return true   // la conversation de vive voix : le serveur l'écrit dans « Divers » seule
        if (p in LOCKED_VERROU) return true                // la session de Prisme finie : la rouvrir d'une empreinte, sans plus
        val base = "/api/conversations/$cid"
        return p == base || p.startsWith("$base/")
    }

    // ---------- les fichiers : <input type="file" accept=… capture=…> ----------

    fun acceptList(types: Array<String>?): List<String> =
        (types ?: emptyArray()).flatMap { it.split(',') }.map { it.trim().lowercase() }.filter { it.isNotEmpty() }

    private fun isImageType(t: String) = t.startsWith("image/") || t in IMAGE_EXT
    fun imagesOnly(accept: List<String>): Boolean = accept.isNotEmpty() && accept.all { isImageType(it) }
    fun acceptsImages(accept: List<String>): Boolean = accept.isEmpty() || accept.any { isImageType(it) }
    fun cameraDirect(accept: List<String>, capture: Boolean): Boolean = capture && imagesOnly(accept)
    /** Les sélecteurs filtrent mal un .docx ou un .msg par type : tout, sauf un champ d'images ; c'est le serveur qui refuse. */
    fun pickerMime(accept: List<String>): String = if (imagesOnly(accept)) "image/*" else "*/*"

    fun pickResult(chosen: List<String>, photo: String?, photoBytes: Long): List<String> = when {
        chosen.isNotEmpty() -> chosen
        photo != null && photoBytes > 0 -> listOf(photo)
        else -> emptyList()
    }

    fun photoName(now: Long, k: Int = 0): String {
        val s = Instant.ofEpochMilli(now).atZone(ZONE).format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss"))
        return if (k > 0) "photo-$s-$k.jpg" else "photo-$s.jpg"
    }

    fun photoFile(root: File, name: String?): File? {
        if (name == null || !PHOTO_RE.matches(name)) return null
        val f = File(root, name)
        val rootC = root.canonicalFile.path + File.separator
        return if (f.canonicalFile.path.startsWith(rootC)) f else null
    }

    // ---------- « Partager → Prisme » ----------

    const val SHARE_TEXT_MAX = 20_000
    const val SHARE_FILES_MAX = 20
    /** Un fichier partagé passe en mémoire par le pont : 60 Mo au plus. */
    const val SHARE_FILE_BYTES = 60L * 1024 * 1024

    fun shareName(name: String?, k: Int): String {
        val clean = (name ?: "").substringAfterLast('/').replace(Regex("[\\u0000-\\u001f<>:\"|?*\\\\]"), "_").trim().take(120)
        return if (clean.isNotEmpty() && clean != "." && clean != "..") clean else "piece-${k + 1}"
    }

    fun shareMime(mime: String?): String {
        val m = mime?.lowercase()?.substringBefore(';')?.trim() ?: ""
        return if (Regex("^[a-z0-9.+-]+/[a-z0-9.+-]+$").matches(m) && m.length < 120) m else "application/octet-stream"
    }

    // ---------- enregistrer un fichier ----------

    fun downloadName(name: String?): String {
        val clean = (name ?: "").substringAfterLast('/').substringAfterLast('\\')
            .replace(Regex("[\\u0000-\\u001f<>:\"|?*]"), "_").trim().trimStart('.').take(120)
        return clean.ifEmpty { "prisme" }
    }

    /** Le nom d'un fichier d'après Content-Disposition (filename*=UTF-8'' d'abord, puis filename=). */
    fun dispositionName(cd: String?): String? {
        if (cd.isNullOrBlank()) return null
        Regex("filename\\*\\s*=\\s*UTF-8''([^;]+)", RegexOption.IGNORE_CASE).find(cd)?.let {
            return try { java.net.URLDecoder.decode(it.groupValues[1].trim().trim('"'), "UTF-8") } catch (_: Exception) { null }
        }
        Regex("filename\\s*=\\s*\"([^\"]*)\"", RegexOption.IGNORE_CASE).find(cd)?.let { return it.groupValues[1] }
        Regex("filename\\s*=\\s*([^;]+)", RegexOption.IGNORE_CASE).find(cd)?.let { return it.groupValues[1].trim() }
        return null
    }

    const val SAVE_MAX_BYTES = 300L * 1024 * 1024

    // ---------- les notifications ----------

    /** Un identifiant de conversation (uuid) : seul ce motif ouvre `/?conv=<cid>`. */
    private val CID_RE = Regex("^[0-9a-fA-F-]{8,64}$")
    fun cidOk(cid: String?): Boolean = cid != null && CID_RE.matches(cid)
    // ---------- les actions sur le téléphone que la page demande (PrismeNative.minuteur / ouvrir / itineraire) ----------

    const val TIMER_MAX_S = 24 * 3600
    fun timerOk(secondes: Int): Boolean = secondes in 1..TIMER_MAX_S
    /** Le libellé d'un minuteur : une ligne, 60 caractères au plus. */
    fun timerLabel(l: String?): String = (l ?: "").replace(Regex("[\\r\\n\\t]+"), " ").trim().take(60)
    /** Un lien que la page fait ouvrir au téléphone : https seulement, sans identifiants, 2 000 caractères au plus. */
    fun actionUrlOk(url: String?): Boolean {
        if (url == null || url.length > 2000) return false
        val m = Regex("^https://([^/?#@\\s]+)(/[^\\s]*)?$", RegexOption.IGNORE_CASE).find(url) ?: return false
        return m.groupValues[1].isNotEmpty()
    }
    /** L'itinéraire Google Maps vers une adresse (l'app Maps ouvre ce lien). */
    fun mapsDirUrl(destination: String?): String? {
        val d = (destination ?: "").trim().take(300)
        if (d.isEmpty()) return null
        return "https://www.google.com/maps/dir/?api=1&destination=" + java.net.URLEncoder.encode(d, "UTF-8")
    }

    /** La conversation de vive voix dans « Divers », l'écoute lancée tout de suite (docs/VIVE-VOIX.md côté serveur). */
    fun voiceUrl(site: String): String = "$site/?conv=divers&voix=1"

    fun convUrl(site: String, cid: String?): String = if (cidOk(cid)) "$site/?conv=$cid" else "$site/"

    /** L'endpoint que l'app donne à Prisme pour son jeton Firebase (le serveur le reconnaît à son préfixe). */
    const val FCM_PREFIX = "fcm:"
    private val TOKEN_RE = Regex("^[A-Za-z0-9_:.-]{20,4096}$")
    fun fcmEndpoint(token: String?): String? = if (token != null && TOKEN_RE.matches(token)) FCM_PREFIX + token else null

    // ---------- les versions ----------

    fun isNewer(latestCode: Int, installedCode: Int): Boolean = latestCode > installedCode

    fun shouldPrompt(latestCode: Int, installedCode: Int, promptedCode: Int, promptedAt: Long, now: Long): Boolean =
        isNewer(latestCode, installedCode) && (promptedCode != latestCode || now - promptedAt >= DAY_MS)

    fun isReleaseApk(url: String?): Boolean =
        url != null && url.startsWith(RELEASES) && url.endsWith(".apk") && isCleanPath(url.removePrefix("https://github.com"))
}
