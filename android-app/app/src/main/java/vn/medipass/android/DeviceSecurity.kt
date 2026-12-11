package vn.medipass.android

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey

object DeviceSecurity {
    private const val KEY_ALIAS = "medipass-step-up-key"
    private const val KEYSTORE = "AndroidKeyStore"

    fun authenticate(
        activity: FragmentActivity,
        subtitle: String = "Xác thực để tạo phiên chia sẻ hồ sơ",
        onResult: (Boolean, String?) -> Unit
    ) {
        val available = BiometricManager.from(activity).canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_STRONG)
        if (available != BiometricManager.BIOMETRIC_SUCCESS) {
            onResult(false, "Thiết bị chưa sẵn sàng cho xác thực sinh trắc học.")
            return
        }

        try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, key())
            val prompt = BiometricPrompt(
                activity,
                ContextCompat.getMainExecutor(activity),
                object : BiometricPrompt.AuthenticationCallback() {
                    override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                        try {
                            result.cryptoObject?.cipher?.doFinal(byteArrayOf(1))
                            onResult(true, null)
                        } catch (error: Exception) {
                            onResult(false, error.message ?: "Không thể hoàn tất xác thực.")
                        }
                    }

                    override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                        onResult(false, errString.toString())
                    }
                }
            )
            prompt.authenticate(
                BiometricPrompt.PromptInfo.Builder()
                    .setTitle("Xác nhận danh tính")
                    .setSubtitle(subtitle)
                    .setNegativeButtonText("Hủy")
                    .build(),
                BiometricPrompt.CryptoObject(cipher)
            )
        } catch (error: Exception) {
            onResult(false, error.message ?: "Không thể khởi tạo xác thực sinh trắc học.")
        }
    }

    private fun key(): SecretKey {
        val store = KeyStore.getInstance(KEYSTORE).apply { load(null) }
        (store.getKey(KEY_ALIAS, null) as? SecretKey)?.let { return it }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE)
        generator.init(
            KeyGenParameterSpec.Builder(
                KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .setUserAuthenticationRequired(true)
                .setInvalidatedByBiometricEnrollment(true)
                .build()
        )
        return generator.generateKey()
    }
}
