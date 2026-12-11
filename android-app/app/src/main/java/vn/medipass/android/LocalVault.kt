package vn.medipass.android

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.io.File
import java.security.KeyStore
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

class LocalVault(context: Context) {
    private val preferences = context.getSharedPreferences("vault_metadata", Context.MODE_PRIVATE)
    private val filesDirectory = File(context.filesDir, "encrypted-documents").apply {
        check(mkdirs() || isDirectory) { "Could not create the encrypted document directory." }
    }

    fun databasePassphrase(): ByteArray {
        val saved = preferences.getString(DATABASE_KEY, null)
        if (saved != null) {
            val packed = Base64.decode(saved, Base64.NO_WRAP)
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, key(DATABASE_ALIAS), GCMParameterSpec(128, packed.copyOfRange(0, IV_SIZE)))
            return cipher.doFinal(packed.copyOfRange(IV_SIZE, packed.size))
        }

        val passphrase = ByteArray(32).also(SecureRandom()::nextBytes)
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, key(DATABASE_ALIAS))
        val packed = cipher.iv + cipher.doFinal(passphrase)
        check(preferences.edit().putString(DATABASE_KEY, Base64.encodeToString(packed, Base64.NO_WRAP)).commit()) {
            "Could not persist the encrypted database key."
        }
        return passphrase
    }

    fun encryptDocument(source: File, id: String): String {
        val plaintext = source.readBytes()
        val destination = File(filesDirectory, "$id.bin")
        try {
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.ENCRYPT_MODE, key(FILES_ALIAS))
            destination.writeBytes(cipher.iv + cipher.doFinal(plaintext))
            check(!source.exists() || source.delete()) {
                "The encrypted document was saved, but its temporary plaintext file could not be deleted."
            }
            return destination.absolutePath
        } catch (error: Exception) {
            destination.delete()
            throw error
        } finally {
            plaintext.fill(0)
        }
    }

    fun decryptDocument(path: String): ByteArray {
        val packed = File(path).readBytes()
        check(packed.size > IV_SIZE) { "Encrypted document is truncated." }
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(
            Cipher.DECRYPT_MODE,
            key(FILES_ALIAS),
            GCMParameterSpec(128, packed.copyOfRange(0, IV_SIZE))
        )
        return cipher.doFinal(packed.copyOfRange(IV_SIZE, packed.size))
    }

    fun clear() {
        filesDirectory.listFiles()?.forEach { file ->
            check(file.delete()) { "Could not delete an encrypted document from this device." }
        }
        val store = KeyStore.getInstance(ANDROID_KEY_STORE).apply { load(null) }
        listOf(DATABASE_ALIAS, FILES_ALIAS).forEach { alias ->
            if (store.containsAlias(alias)) store.deleteEntry(alias)
        }
        check(preferences.edit().clear().commit()) { "Could not clear local vault metadata." }
    }

    private fun key(alias: String): SecretKey {
        val store = KeyStore.getInstance(ANDROID_KEY_STORE).apply { load(null) }
        (store.getKey(alias, null) as? SecretKey)?.let { return it }

        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEY_STORE)
        generator.init(
            KeyGenParameterSpec.Builder(
                alias,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
        )
        return generator.generateKey()
    }

    companion object {
        private const val DATABASE_ALIAS = "medipass-room-key-wrapper"
        private const val FILES_ALIAS = "medipass-document-key"
        private const val DATABASE_KEY = "wrapped_room_key"
        private const val ANDROID_KEY_STORE = "AndroidKeyStore"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val IV_SIZE = 12
    }
}
