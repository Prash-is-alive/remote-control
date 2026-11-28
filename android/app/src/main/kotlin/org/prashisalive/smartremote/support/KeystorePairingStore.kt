package org.prashisalive.smartremote.support

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import android.util.Log
import androidx.core.content.edit
import org.prashisalive.tvkit.PairingStore
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * The pairing key and pinned certificate per TV host (Android counterpart of `KeychainPairingStore`).
 * Values are encrypted with an AES-GCM key that lives in the Android Keystore and never leaves it. The
 * preferences file is excluded from backup and device transfer (`data_extraction_rules.xml`), like the
 * iOS `…ThisDeviceOnly` Keychain items.
 */
class KeystorePairingStore(context: Context) : PairingStore {
    private val prefs = context.getSharedPreferences("pairing", Context.MODE_PRIVATE)

    override fun clientKey(host: String) = read("client-key:$host")
    override fun setClientKey(key: String?, host: String) = write("client-key:$host", key)
    override fun certificatePin(host: String) = read("cert-pin:$host")
    override fun setCertificatePin(pin: String?, host: String) = write("cert-pin:$host", pin)

    @Synchronized
    private fun read(account: String): String? {
        val stored = prefs.getString(account, null) ?: return null
        return try {
            val bytes = Base64.decode(stored, Base64.NO_WRAP)
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, bytes, 0, IV_LENGTH))
            String(cipher.doFinal(bytes, IV_LENGTH, bytes.size - IV_LENGTH), Charsets.UTF_8)
        } catch (e: Exception) {
            // The Keystore key was lost (e.g. the app's data was restored elsewhere): treat it as not paired.
            Log.w(TAG, "Could not decrypt $account: $e")
            null
        }
    }

    @Synchronized
    private fun write(account: String, value: String?) {
        if (value == null) {
            prefs.edit { remove(account) }
            return
        }
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, key())
        val sealed = cipher.iv + cipher.doFinal(value.toByteArray(Charsets.UTF_8))
        prefs.edit { putString(account, Base64.encodeToString(sealed, Base64.NO_WRAP)) }
    }

    private fun key(): SecretKey {
        val keyStore = KeyStore.getInstance(KEYSTORE).apply { load(null) }
        (keyStore.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE)
        generator.init(
            KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build(),
        )
        return generator.generateKey()
    }

    private companion object {
        const val TAG = "PairingStore"
        const val KEYSTORE = "AndroidKeyStore"
        const val ALIAS = "smartremote-pairing"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val IV_LENGTH = 12
    }
}
