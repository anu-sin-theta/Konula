package app.redrive.smart

import android.util.Base64
import app.redrive.storage.SecureStore
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/**
 * End-to-end encryption for the parts of the index that are personal (face fingerprints, people's
 * names, text read from photos and documents). The key comes from a passcode the user picks:
 * PBKDF2-HMAC-SHA256 (210,000 rounds, random salt) -> 256-bit AES-GCM key. Only the salt and a
 * check value go to GitHub; the passcode never leaves the phone, and the derived key is kept in the
 * Keystore-backed SecureStore so it's asked for once per phone.
 */
object IndexCrypto {
    const val ITERATIONS = 210_000
    private val MAGIC = "RDX1".toByteArray()
    private const val CHECK_PLAIN = "redrive-index-v1"

    data class Params(val salt: ByteArray, val iterations: Int, val check: ByteArray)

    fun derive(passcode: String, salt: ByteArray, iterations: Int = ITERATIONS): ByteArray {
        val spec = PBEKeySpec(passcode.toCharArray(), salt, iterations, 256)
        return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
    }

    fun encrypt(key: ByteArray, plain: ByteArray): ByteArray {
        val iv = ByteArray(12).also { SecureRandom().nextBytes(it) }
        val c = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, iv)) }
        return MAGIC + iv + c.doFinal(plain)
    }

    fun isEncrypted(data: ByteArray) = data.size > 16 && data.copyOfRange(0, 4).contentEquals(MAGIC)

    fun decrypt(key: ByteArray, data: ByteArray): ByteArray {
        require(isEncrypted(data)) { "not encrypted" }
        val iv = data.copyOfRange(4, 16)
        val c = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, iv)) }
        return c.doFinal(data, 16, data.size - 16)
    }

    /** New passcode: fresh salt, derived key, and a check value that later proves a passcode is right. */
    fun create(passcode: String): Pair<ByteArray, Params> {
        val salt = ByteArray(16).also { SecureRandom().nextBytes(it) }
        val key = derive(passcode, salt)
        return key to Params(salt, ITERATIONS, encrypt(key, CHECK_PLAIN.toByteArray()))
    }

    /** The key if [passcode] matches the check value, else null. */
    fun unlock(passcode: String, p: Params): ByteArray? {
        val key = derive(passcode, p.salt, p.iterations)
        return runCatching { if (String(decrypt(key, p.check)) == CHECK_PLAIN) key else null }.getOrNull()
    }

    // ---- local storage of the key / params ----

    fun key(s: SecureStore): ByteArray? = s.get("idx_key")?.let { Base64.decode(it, Base64.NO_WRAP) }
    fun oldKey(s: SecureStore): ByteArray? = s.get("idx_key_old")?.let { Base64.decode(it, Base64.NO_WRAP) }

    fun params(s: SecureStore): Params? {
        val salt = s.get("idx_salt") ?: return null
        val check = s.get("idx_check") ?: return null
        return Params(Base64.decode(salt, Base64.NO_WRAP), s.get("idx_iter")?.toIntOrNull() ?: ITERATIONS, Base64.decode(check, Base64.NO_WRAP))
    }

    fun save(s: SecureStore, key: ByteArray, p: Params) {
        s.put("idx_key", Base64.encodeToString(key, Base64.NO_WRAP))
        s.put("idx_salt", Base64.encodeToString(p.salt, Base64.NO_WRAP))
        s.put("idx_check", Base64.encodeToString(p.check, Base64.NO_WRAP))
        s.put("idx_iter", p.iterations.toString())
    }

    /** Changing the passcode: remember the old key until every shard has been rewritten. */
    fun rotate(s: SecureStore, newKey: ByteArray, p: Params) {
        key(s)?.let { s.put("idx_key_old", Base64.encodeToString(it, Base64.NO_WRAP)) }
        save(s, newKey, p)
        s.put("idx_reencrypt", "1")
    }

    fun needsReencrypt(s: SecureStore) = s.get("idx_reencrypt") == "1"
    fun reencrypted(s: SecureStore) { s.remove("idx_reencrypt"); s.remove("idx_key_old") }

    /** GitHub has an encrypted index but this phone doesn't know the passcode yet. */
    fun needsPasscode(s: SecureStore) = s.get("idx_need") == "1"
    fun setNeedsPasscode(s: SecureStore, on: Boolean) = if (on) s.put("idx_need", "1") else s.remove("idx_need")

    fun toJson(p: Params): org.json.JSONObject = org.json.JSONObject()
        .put("kdf", "pbkdf2-hmac-sha256").put("iterations", p.iterations)
        .put("salt", Base64.encodeToString(p.salt, Base64.NO_WRAP))
        .put("check", Base64.encodeToString(p.check, Base64.NO_WRAP))

    fun fromJson(o: org.json.JSONObject): Params = Params(
        Base64.decode(o.getString("salt"), Base64.NO_WRAP), o.optInt("iterations", ITERATIONS), Base64.decode(o.getString("check"), Base64.NO_WRAP),
    )
}
