package fr.hadrienrose.prisme

import android.app.Activity
import android.app.KeyguardManager
import android.content.Intent
import android.os.Bundle

/**
 * L'assistant du téléphone (appui long sur le bouton d'alimentation) : Prisme, sur la conversation « Divers ».
 * Téléphone verrouillé : « Divers » seule, par-dessus l'écran de verrouillage, sans empreinte (LockedActivity) ; si
 * l'app ne connaît pas encore « Divers », l'empreinte d'abord, puis l'app normale (qui la retrouve et la garde).
 */
class AssistActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val km = getSystemService(KeyguardManager::class.java)
        val cid = getSharedPreferences("prisme", MODE_PRIVATE).getString(MainActivity.PREF_DIVERS, null)
        if (km != null && km.isKeyguardLocked && Rules.cidOk(cid)) {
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
