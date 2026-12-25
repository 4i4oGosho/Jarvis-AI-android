package bg.gerdjika.jarvis.core

import android.content.Context
import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import java.util.concurrent.ConcurrentHashMap
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** API keys, encrypted with a key that never leaves the phone's secure hardware. */
object Vault {
    private const val ALIAS = "jarvis_vault"
    private lateinit var sp: SharedPreferences
    private val open = ConcurrentHashMap<String, String>()

    fun init(ctx: Context) {
        sp = ctx.getSharedPreferences("vault", Context.MODE_PRIVATE)
    }

    private fun key(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getEntry(ALIAS, null) as? KeyStore.SecretKeyEntry)?.let { return it.secretKey }
        val g = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        g.init(
            KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
        )
        return g.generateKey()
    }

    fun put(name: String, value: String) {
        open.remove(name)
        if (value.isBlank()) {
            sp.edit().remove(name).apply()
            return
        }
        runCatching {
            val c = Cipher.getInstance("AES/GCM/NoPadding")
            c.init(Cipher.ENCRYPT_MODE, key())
            val out = c.iv + c.doFinal(value.toByteArray())
            sp.edit().putString(name, Base64.encodeToString(out, Base64.NO_WRAP)).apply()
        }.onFailure { JLog.w("vault", "put failed", it) }
    }

    fun get(name: String): String {
        open[name]?.let { return it }
        val raw = sp.getString(name, null) ?: return ""
        return runCatching {
            val b = Base64.decode(raw, Base64.NO_WRAP)
            val c = Cipher.getInstance("AES/GCM/NoPadding")
            c.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, b, 0, 12))
            String(c.doFinal(b, 12, b.size - 12)).also { open[name] = it }
        }.onFailure { JLog.w("vault", "get failed", it) }.getOrDefault("")
    }

    /** One key per line. */
    val geminiKeys: List<String>
        get() = get("gemini").split('\n', ',', ' ').map { it.trim() }.filter { it.length > 15 }
}
