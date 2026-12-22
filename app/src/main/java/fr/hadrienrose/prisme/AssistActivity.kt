package fr.hadrienrose.prisme

import android.app.Activity
import android.app.KeyguardManager
import android.app.AppOpsManager
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Intent
import android.os.Bundle
import android.os.Process

/**
 * L'assistant du téléphone (appui long sur le bouton d'alimentation) : Prisme, sur la conversation « Divers ».
 * Téléphone verrouillé : « Divers » seule, par-dessus l'écran de verrouillage, sans empreinte (LockedActivity), mais
 * seulement si le téléphone a été déverrouillé dans les 15 dernières minutes ; au-delà (ou si l'app ne connaît pas encore
 * « Divers », ou ne peut pas lire l'heure du dernier déverrouillage), l'empreinte d'abord, puis l'app normale.
 */
class AssistActivity : Activity() {
    companion object { const val RECENT_MS = 15 * 60 * 1000L }

    /** Un déverrouillage (KEYGUARD_HIDDEN) dans les 15 dernières minutes ? Faute d'« accès aux données d'utilisation » : non. */
    private fun unlockedRecently(): Boolean = try {
        val ops = getSystemService(AppOpsManager::class.java)
        if (ops.unsafeCheckOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), packageName) != AppOpsManager.MODE_ALLOWED) false
        else {
            val now = System.currentTimeMillis()
            val ev = getSystemService(UsageStatsManager::class.java).queryEvents(now - RECENT_MS, now)
            val e = UsageEvents.Event()
            var found = false
            while (ev.hasNextEvent()) { ev.getNextEvent(e); if (e.eventType == UsageEvents.Event.KEYGUARD_HIDDEN) { found = true; break } }
            found
        }
    } catch (_: Exception) { false }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val km = getSystemService(KeyguardManager::class.java)
        val cid = getSharedPreferences("prisme", MODE_PRIVATE).getString(MainActivity.PREF_DIVERS, null)
        if (km != null && km.isKeyguardLocked && Rules.cidOk(cid) && unlockedRecently()) {
            startActivity(Intent(this, LockedActivity::class.java).putExtra(LockedActivity.EXTRA_CID, cid)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            finish()
            overridePendingTransition(0, 0)
        } else if (km != null && km.isKeyguardLocked) {
            setShowWhenLocked(true)
            km.requestDismissKeyguard(this, object : KeyguardManager.KeyguardDismissCallback() {
                override fun onDismissSucceeded() { open() }
                override fun onDismissCancelled() { finish() }
                override fun onDismissError() { finish() }
            })
        } else open()
    }

    private fun open() {
        startActivity(Intent(this, MainActivity::class.java).setAction(MainActivity.ACTION_DIVERS)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        finish()
        overridePendingTransition(0, 0)
    }
}
