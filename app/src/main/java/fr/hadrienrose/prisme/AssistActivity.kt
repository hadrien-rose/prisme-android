package fr.hadrienrose.prisme

import android.app.Activity
import android.app.KeyguardManager
import android.content.Intent
import android.os.Bundle

/**
 * L'assistant du téléphone (appui long sur le bouton d'alimentation) : Prisme, sur la conversation « Divers ».
 * Téléphone verrouillé : Android demande d'abord l'empreinte (requestDismissKeyguard) ; rien de Prisme ne s'affiche
 * avant — « Divers » contient des dossiers clients. Annulé : on referme, sans rien montrer.
 */
class AssistActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val km = getSystemService(KeyguardManager::class.java)
        if (km != null && km.isKeyguardLocked) {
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
