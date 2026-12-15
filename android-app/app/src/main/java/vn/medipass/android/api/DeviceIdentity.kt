package vn.medipass.android.api

import android.content.Context
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import okhttp3.Request
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.util.UUID

class DeviceIdentity(context: Context) {
    private val preferences = context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)
    private val keyPair by lazy { loadOrCreateKeyPair() }

    val id: String
        get() {
            preferences.getString(DEVICE_ID, null)?.let { return it }
            val generated = UUID.randomUUID().toString()
            check(preferences.edit().putString(DEVICE_ID, generated).commit()) {
                "Could not persist the device identity."
            }
            return generated
        }

    val label: String
        get() = "${Build.MANUFACTURER} ${Build.MODEL} - Android ${Build.VERSION.RELEASE}"
            .replace(Regex("[^\\x20-\\x7E]"), "")
            .take(180)

    fun registration(): DeviceRegistrationInput =
        DeviceRegistrationInput(id, label, Base64.encodeToString(keyPair.public.encoded, Base64.NO_WRAP))

    fun sign(request: Request): Map<String, String> {
        val timestamp = System.currentTimeMillis().toString()
        val payload = "${request.method}|${request.url.encodedPath}|$timestamp|$id"
        val signer = Signature.getInstance("SHA256withECDSA")
        signer.initSign(keyPair.private)
        signer.update(payload.toByteArray(Charsets.UTF_8))
        return mapOf(
            "X-MediPass-Device-ID" to id,
            "X-MediPass-Device-Time" to timestamp,
            "X-MediPass-Device-Signature" to Base64.encodeToString(signer.sign(), Base64.NO_WRAP),
            "X-MediPass-Device" to toAsciiHeaderValue(label)
        )
    }

    private fun toAsciiHeaderValue(value: String): String =
        value.map { if (it in '\u0020'..'\u007e') it else '-' }.joinToString("")

    private fun loadOrCreateKeyPair(): KeyPair {
        val store = KeyStore.getInstance(ANDROID_KEY_STORE).apply { load(null) }
        val privateKey = store.getKey(KEY_ALIAS, null) as? java.security.PrivateKey
        val certificate = store.getCertificate(KEY_ALIAS)
        if (privateKey != null && certificate != null) {
            return KeyPair(certificate.publicKey, privateKey)
        }
        val generator = KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, ANDROID_KEY_STORE)
        generator.initialize(
            KeyGenParameterSpec.Builder(
                KEY_ALIAS,
                KeyProperties.PURPOSE_SIGN or KeyProperties.PURPOSE_VERIFY
            )
                .setAlgorithmParameterSpec(ECGenParameterSpec("secp256r1"))
                .setDigests(KeyProperties.DIGEST_SHA256)
                .build()
        )
        return generator.generateKeyPair()
    }

    companion object {
        private const val PREFERENCES = "medipass_device_identity"
        private const val DEVICE_ID = "device_id"
        private const val KEY_ALIAS = "medipass_device_signing_key"
        private const val ANDROID_KEY_STORE = "AndroidKeyStore"
    }
}

data class DeviceRegistrationInput(val deviceId: String, val label: String, val publicKey: String)
data class DeviceSignals(val rootIndicators: Boolean, val emulator: Boolean)
