package com.aissist.sync

import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/**
 * End-to-end encryption for cloud sync.
 *
 * - A random 256-bit data key encrypts every record (AES-256-GCM, fresh 96-bit nonce each time).
 *   The record's document id is bound in as associated data, so ciphertexts can't be swapped.
 * - Document ids are an HMAC of "type/id" under a key derived from the data key, so the cloud
 *   never sees what a record is.
 * - The data key itself is stored in the cloud only wrapped (AES-GCM) under a key derived from
 *   the user's sync passphrase with PBKDF2-HMAC-SHA256. Without the passphrase it is useless,
 *   and the passphrase never leaves the phone.
 */
object SyncCrypto {
    const val DEFAULT_ITERATIONS = 600_000
    private const val NONCE = 12
    private val random = SecureRandom()

    fun randomBytes(n: Int): ByteArray = ByteArray(n).also { random.nextBytes(it) }

    fun deriveKek(passphrase: CharArray, salt: ByteArray, iterations: Int): ByteArray {
        val spec = PBEKeySpec(passphrase, salt, iterations, 256)
        try {
            return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
        } finally {
            spec.clearPassword()
        }
    }

    fun seal(key: ByteArray, plain: ByteArray, aad: ByteArray): ByteArray {
        val nonce = randomBytes(NONCE)
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, nonce))
        c.updateAAD(aad)
        return nonce + c.doFinal(plain)
    }

    /** Throws javax.crypto.AEADBadTagException if the key is wrong or the data was altered. */
    fun open(key: ByteArray, sealed: ByteArray, aad: ByteArray): ByteArray {
        require(sealed.size > NONCE + 16) { "ciphertext too short" }
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, sealed, 0, NONCE))
        c.updateAAD(aad)
        return c.doFinal(sealed, NONCE, sealed.size - NONCE)
    }

    fun hmac(key: ByteArray, data: ByteArray): ByteArray =
        Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(key, "HmacSHA256")) }.doFinal(data)

    fun hex(b: ByteArray): String = b.joinToString("") { "%02x".format(it) }

    fun wrapAad(uid: String) = "aissist-key/v1/$uid".toByteArray()
}

/** Keys derived from the data key. */
class SyncKeys(dataKey: ByteArray) {
    private val encKey = SyncCrypto.hmac(dataKey, "aissist/enc/v1".toByteArray())
    private val idKey = SyncCrypto.hmac(dataKey, "aissist/ids/v1".toByteArray())

    fun docId(recordKey: String): String = SyncCrypto.hex(SyncCrypto.hmac(idKey, recordKey.toByteArray())).take(40)

    fun encrypt(docId: String, plain: ByteArray): ByteArray = SyncCrypto.seal(encKey, plain, docId.toByteArray())

    fun decrypt(docId: String, sealed: ByteArray): ByteArray = SyncCrypto.open(encKey, sealed, docId.toByteArray())
}
