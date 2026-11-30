package app.redrive.storage

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Stores secrets (GitHub token, etc.) encrypted with an Android Keystore AES-GCM key. No extra deps. */
class SecureStore(context: Context) {
    private val prefs = context.getSharedPreferences("secure", Context.MODE_PRIVATE)

    private fun key(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        gen.init(
            KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .build()
        )
        return gen.generateKey()
    }

    fun put(name: String, value: String) {
        cache[name] = value
        val c = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, key()) }
        val out = c.iv + c.doFinal(value.toByteArray())
        prefs.edit().putString(name, Base64.encodeToString(out, Base64.NO_WRAP)).apply()
    }

    fun get(name: String): String? {
        cache[name]?.let { return it }
        val raw = prefs.getString(name, null) ?: return null
        return runCatching {
            val b = Base64.decode(raw, Base64.NO_WRAP)
            val c = Cipher.getInstance("AES/GCM/NoPadding")
                .apply { init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, b, 0, 12)) }
            String(c.doFinal(b, 12, b.size - 12))
        }.getOrNull()?.also { cache[name] = it }
    }

    fun remove(name: String) {
        cache.remove(name)
        prefs.edit().remove(name).apply()
    }

    private companion object {
        const val ALIAS = "redrive_key"
        /** Decrypted values, shared by every SecureStore in the process (Keystore calls are slow). */
        val cache = java.util.concurrent.ConcurrentHashMap<String, String>()
    }
}

/** Builds the GitHub backend from saved credentials, or null if not connected. */
fun SecureStore.githubBackend(): GitHubBackend? {
    val owner = get("gh_owner") ?: return null
    val repo = get("gh_repo") ?: return null
    val token = get("gh_token") ?: return null
    return GitHubBackend(owner, repo, token, get("gh_branch") ?: "main")
}
