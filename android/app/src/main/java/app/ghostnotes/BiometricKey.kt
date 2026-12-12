package app.ghostnotes

import android.content.Context
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.security.keystore.KeyProperties
import android.security.keystore.StrongBoxUnavailableException
import android.util.Base64
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricManager.Authenticators.BIOMETRIC_STRONG
import androidx.biometric.BiometricManager.Authenticators.DEVICE_CREDENTIAL
import androidx.biometric.BiometricPrompt
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Quick unlock with the phone's own screen lock: PIN / pattern / password, fingerprint or face.
 * The vault data key is encrypted with an AES key in Android Keystore that only works right after
 * one of those checks. Face unlock is offered only where the phone rates it "strong" (Class 3);
 * weaker face unlock cannot release Keystore keys. The master password always still unlocks.
 */
object BiometricKey {
    private const val ALIAS = "ghostnotes_vault_key"
    private const val PREFS = "biometric"

    // Screen-lock credentials can guard a Keystore key per use only from Android 11.
    private val AUTHENTICATORS = if (Build.VERSION.SDK_INT >= 30) BIOMETRIC_STRONG or DEVICE_CREDENTIAL else BIOMETRIC_STRONG

    private fun prefs(ctx: Context) = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private fun keyStore() = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }

    /** The phone has a secure screen lock (or enrolled strong biometrics on Android 8-10). */
    fun available(ctx: Context) = BiometricManager.from(ctx).canAuthenticate(AUTHENTICATORS) == BiometricManager.BIOMETRIC_SUCCESS

    fun isEnabled(ctx: Context) = prefs(ctx).contains("blob")

    /** The user wants quick unlock (default on); it is set up again after it gets reset. */
    fun wanted(ctx: Context) = prefs(ctx).getBoolean("wanted", true)

    /**
     * The key lives in the phone's StrongBox security chip when it has one (a separate tamper-resistant
     * chip), otherwise in the TEE. Either way it never leaves secure hardware and works only while
     * the phone is unlocked.
     */
    private fun createKey(): SecretKey {
        fun spec(strongBox: Boolean) = KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .setUserAuthenticationRequired(true)
            .setInvalidatedByBiometricEnrollment(true)
            .apply {
                if (Build.VERSION.SDK_INT >= 30) setUserAuthenticationParameters(0, KeyProperties.AUTH_BIOMETRIC_STRONG or KeyProperties.AUTH_DEVICE_CREDENTIAL)
                if (Build.VERSION.SDK_INT >= 28) {
                    setUnlockedDeviceRequired(true)
                    setIsStrongBoxBacked(strongBox)
                }
            }
            .build()
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        return try {
            gen.init(spec(strongBox = Build.VERSION.SDK_INT >= 28))
            gen.generateKey()
        } catch (e: StrongBoxUnavailableException) {
            gen.init(spec(strongBox = false))
            gen.generateKey()
        }
    }

    fun encryptCipher(): Cipher {
        runCatching { keyStore().deleteEntry(ALIAS) }
        return Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, createKey()) }
    }

    /** Null when not enabled or when the key was reset (new fingerprint/face, screen lock removed). */
    fun decryptCipher(ctx: Context): Cipher? {
        val iv = prefs(ctx).getString("iv", null) ?: return null
        val key = keyStore().getKey(ALIAS, null) as? SecretKey ?: return null.also { clearKey(ctx) }
        return try {
            Cipher.getInstance("AES/GCM/NoPadding").apply {
                init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, Base64.decode(iv, Base64.NO_WRAP)))
            }
        } catch (e: KeyPermanentlyInvalidatedException) {
            clearKey(ctx)
            null
        }
    }

    fun save(ctx: Context, cipher: Cipher, dataKey: ByteArray) {
        val blob = cipher.doFinal(dataKey)
        dataKey.fill(0)
        prefs(ctx).edit()
            .putString("iv", Base64.encodeToString(cipher.iv, Base64.NO_WRAP))
            .putString("blob", Base64.encodeToString(blob, Base64.NO_WRAP))
            .putBoolean("wanted", true)
            .apply()
    }

    fun load(ctx: Context, cipher: Cipher): ByteArray =
        cipher.doFinal(Base64.decode(prefs(ctx).getString("blob", ""), Base64.NO_WRAP))

    private fun clearKey(ctx: Context) {
        prefs(ctx).edit().remove("iv").remove("blob").apply()
        runCatching { keyStore().deleteEntry(ALIAS) }
    }

    /** Turned off by the user: forget the key and do not offer it again. */
    fun disable(ctx: Context) {
        clearKey(ctx)
        prefs(ctx).edit().putBoolean("wanted", false).apply()
    }

    /** For a brand-new vault: forget a key from an older vault but keep the user's choice. */
    fun reset(ctx: Context) = clearKey(ctx)

    fun prompt(activity: FragmentActivity, title: String, cipher: Cipher, onSuccess: (Cipher) -> Unit, onError: (String) -> Unit) {
        val callback = object : BiometricPrompt.AuthenticationCallback() {
            override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                result.cryptoObject?.cipher?.let(onSuccess) ?: onError(tr("The phone returned no key"))
            }

            override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                val cancelled = errorCode == BiometricPrompt.ERROR_NEGATIVE_BUTTON ||
                    errorCode == BiometricPrompt.ERROR_USER_CANCELED || errorCode == BiometricPrompt.ERROR_CANCELED
                if (!cancelled) onError(errString.toString())
            }
        }
        val info = BiometricPrompt.PromptInfo.Builder()
            .setTitle(title)
            .setSubtitle(tr("Use your PIN, fingerprint or face"))
            .setAllowedAuthenticators(AUTHENTICATORS)
        // A cancel button is not allowed when the screen lock is offered (it has its own).
        if (AUTHENTICATORS and DEVICE_CREDENTIAL == 0) info.setNegativeButtonText(tr("Use master password"))
        BiometricPrompt(activity, ContextCompat.getMainExecutor(activity), callback)
            .authenticate(info.build(), BiometricPrompt.CryptoObject(cipher))
    }

    /** Sets up quick unlock if the user wants it and it is not on yet (after setup or a password unlock). */
    fun offerSetup(activity: FragmentActivity, vaultKey: () -> ByteArray, onDone: (String?) -> Unit) {
        if (!wanted(activity) || isEnabled(activity) || !available(activity)) return
        prompt(activity, tr("Turn on biometric unlock"), encryptCipher(), onSuccess = { c ->
            onDone(runCatching { save(activity, c, vaultKey()) }.exceptionOrNull()?.message)
        }, onError = onDone)
    }
}
