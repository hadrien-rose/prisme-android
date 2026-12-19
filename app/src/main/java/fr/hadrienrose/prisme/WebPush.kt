package fr.hadrienrose.prisme

import java.math.BigInteger
import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.interfaces.ECPrivateKey
import java.security.interfaces.ECPublicKey
import java.security.spec.ECGenParameterSpec
import java.security.spec.ECParameterSpec
import java.security.spec.ECPoint
import java.security.spec.ECPrivateKeySpec
import java.security.spec.ECPublicKeySpec
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyAgreement
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Le chiffrement des notifications, le MÊME que celui des notifications web de Prisme (RFC 8291 sur RFC 8188, aes128gcm,
 * `prisme/push.py::chiffrer`) : le serveur chiffre pour la clé publique de CE téléphone (p256dh + auth), Firebase ne
 * transporte qu'un bloc illisible. Pur Java (testé en JVM sur le vecteur de la RFC 8291, RulesTest).
 */
object WebPush {
    private val params: ECParameterSpec by lazy {
        val g = KeyPairGenerator.getInstance("EC"); g.initialize(ECGenParameterSpec("secp256r1"))
        (g.generateKeyPair().public as ECPublicKey).params
    }

    fun b64u(b: ByteArray): String = Base64.getUrlEncoder().withoutPadding().encodeToString(b)
    fun b64uDec(s: String): ByteArray = Base64.getUrlDecoder().decode(s.trim().trimEnd('='))

    fun newKeyPair(): KeyPair {
        val g = KeyPairGenerator.getInstance("EC"); g.initialize(ECGenParameterSpec("secp256r1"))
        return g.generateKeyPair()
    }

    /** 32 octets, grand-boutiste, complétés à gauche. */
    private fun fixed32(v: BigInteger): ByteArray {
        val b = v.toByteArray()
        return when {
            b.size == 32 -> b
            b.size > 32 -> b.copyOfRange(b.size - 32, b.size)
            else -> ByteArray(32 - b.size) + b
        }
    }

    /** La clé publique non compressée (65 octets : 0x04 ‖ x ‖ y), ce que la page donne comme `p256dh`. */
    fun publicBytes(k: ECPublicKey): ByteArray = byteArrayOf(4) + fixed32(k.w.affineX) + fixed32(k.w.affineY)

    fun privateBytes(k: ECPrivateKey): ByteArray = fixed32(k.s)

    fun publicFrom(raw: ByteArray): ECPublicKey {
        require(raw.size == 65 && raw[0] == 4.toByte()) { "clé publique invalide" }
        val p = ECPoint(BigInteger(1, raw.copyOfRange(1, 33)), BigInteger(1, raw.copyOfRange(33, 65)))
        return KeyFactory.getInstance("EC").generatePublic(ECPublicKeySpec(p, params)) as ECPublicKey
    }

    fun privateFrom(raw: ByteArray): ECPrivateKey =
        KeyFactory.getInstance("EC").generatePrivate(ECPrivateKeySpec(BigInteger(1, raw), params)) as ECPrivateKey

    private fun hmac(key: ByteArray, data: ByteArray): ByteArray {
        val m = Mac.getInstance("HmacSHA256"); m.init(SecretKeySpec(key, "HmacSHA256")); return m.doFinal(data)
    }

    /**
     * Le message en clair d'un corps aes128gcm (un seul enregistrement, ce qu'envoie Prisme) : sel(16) ‖ rs(4) ‖ idlen(1) ‖
     * clé publique de l'émetteur(65) ‖ chiffré. Lève une exception si le corps est abîmé ou n'est pas pour cette clé.
     */
    fun decrypt(body: ByteArray, uaPriv: ECPrivateKey, uaPub: ByteArray, auth: ByteArray): ByteArray {
        require(body.size > 21 + 65 + 16) { "corps trop court" }
        val salt = body.copyOfRange(0, 16)
        val idlen = body[20].toInt() and 0xff
        require(idlen == 65) { "clé de l'émetteur absente" }
        val asPub = body.copyOfRange(21, 21 + idlen)
        val ct = body.copyOfRange(21 + idlen, body.size)
        val ka = KeyAgreement.getInstance("ECDH"); ka.init(uaPriv); ka.doPhase(publicFrom(asPub), true)
        val ecdh = ka.generateSecret()
        val prkKey = hmac(auth, ecdh)
        val ikm = hmac(prkKey, "WebPush: info".toByteArray() + byteArrayOf(0) + uaPub + asPub + byteArrayOf(1))
        val prk = hmac(salt, ikm)
        val cek = hmac(prk, "Content-Encoding: aes128gcm".toByteArray() + byteArrayOf(0, 1)).copyOf(16)
        val nonce = hmac(prk, "Content-Encoding: nonce".toByteArray() + byteArrayOf(0, 1)).copyOf(12)
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.DECRYPT_MODE, SecretKeySpec(cek, "AES"), GCMParameterSpec(128, nonce))
        val plain = c.doFinal(ct)
        // le remplissage : des zéros, précédés du délimiteur 0x02 (dernier enregistrement)
        var end = plain.size - 1
        while (end >= 0 && plain[end] == 0.toByte()) end--
        require(end >= 0 && plain[end] == 2.toByte()) { "délimiteur absent" }
        return plain.copyOf(end)
    }
}
