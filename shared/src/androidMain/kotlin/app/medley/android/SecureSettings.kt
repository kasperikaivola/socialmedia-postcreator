package app.medley.android

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import androidx.core.content.edit
import app.medley.engine.Prefs
import app.medley.platform.CloudSettings
import app.medley.platform.SettingsStore
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Plain preferences, except the API key: that is encrypted with a key that cannot leave the phone. */
class SecureSettings(context: Context) : SettingsStore {
    private val prefs by lazy { context.getSharedPreferences("settings", Context.MODE_PRIVATE) }
    @Volatile private var cached: CloudSettings? = null

    override fun loadPrefs(): Prefs = Prefs.decode(prefs.getString("prefs", null))

    override fun savePrefs(prefs: Prefs) = this.prefs.edit { putString("prefs", prefs.encode()) }

    override fun loadCloud(): CloudSettings = cached ?: CloudSettings(
        prefs.getBoolean("cloud", false), prefs.getString("endpoint", "")!!, prefs.getString("model", "")!!, prefs.getString("key", null)?.let(::decrypt).orEmpty(),
    ).also { cached = it }

    override fun saveCloud(settings: CloudSettings) {
        cached = settings
        prefs.edit {
            putBoolean("cloud", settings.enabled); putString("endpoint", settings.endpoint); putString("model", settings.model)
            if (settings.key.isEmpty()) remove("key") else putString("key", encrypt(settings.key))
        }
    }

    private fun secret(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
            init(KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
        }.generateKey()
    }

    private fun encrypt(text: String): String {
        val c = Cipher.getInstance(MODE).apply { init(Cipher.ENCRYPT_MODE, secret()) }
        return Base64.encodeToString(c.iv + c.doFinal(text.encodeToByteArray()), Base64.NO_WRAP)
    }

    private fun decrypt(text: String): String? = runCatching {
        val b = Base64.decode(text, Base64.NO_WRAP)
        Cipher.getInstance(MODE).apply { init(Cipher.DECRYPT_MODE, secret(), GCMParameterSpec(128, b, 0, 12)) }.doFinal(b, 12, b.size - 12).decodeToString()
    }.getOrNull()

    private companion object { const val ALIAS = "medley-settings"; const val MODE = "AES/GCM/NoPadding" }
}
