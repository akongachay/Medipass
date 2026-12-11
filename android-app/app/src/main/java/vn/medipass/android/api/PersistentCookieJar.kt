package vn.medipass.android.api

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.HttpUrl
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

internal class PersistentCookieJar(context: Context) : CookieJar {
    private val preferences = context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)
    private val gson = Gson()
    private val cookiesByHost = mutableMapOf<String, List<Cookie>>()

    @Synchronized
    override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
        val existing = loadForHost(url.host).filterNot { old ->
            cookies.any { it.name == old.name && it.domain == old.domain && it.path == old.path }
        }
        cookiesByHost[url.host] = existing + cookies
        persist()
    }

    @Synchronized
    override fun loadForRequest(url: HttpUrl): List<Cookie> =
        loadForHost(url.host).filter { it.matches(url) }

    @Synchronized
    fun clear() {
        cookiesByHost.clear()
        check(preferences.edit().remove(COOKIE_DATA).commit()) {
            "Could not clear the encrypted login session."
        }
    }

    private fun loadForHost(host: String): List<Cookie> {
        cookiesByHost[host]?.let { return it }
        val encoded = preferences.getString(COOKIE_DATA, null) ?: return emptyList()
        val records = gson.fromJson<List<StoredCookie>>(
            decrypt(Base64.decode(encoded, Base64.NO_WRAP)),
            object : TypeToken<List<StoredCookie>>() {}.type
        )
        val restored = records.filter { it.expiresAt > System.currentTimeMillis() }
            .mapNotNull { it.toCookie() }
        cookiesByHost[host] = restored.filter { it.matches(HttpUrl.Builder().scheme("https").host(host).build()) }
        return cookiesByHost[host].orEmpty()
    }

    private fun persist() {
        val all = cookiesByHost.values.flatten().distinctBy { Triple(it.name, it.domain, it.path) }
        val encodedJson = gson.toJson(all.map(::StoredCookie)).toByteArray(Charsets.UTF_8)
        val packed = encrypt(encodedJson)
        check(preferences.edit().putString(COOKIE_DATA, Base64.encodeToString(packed, Base64.NO_WRAP)).commit()) {
            "Could not persist the encrypted login session."
        }
    }

    private fun encrypt(plaintext: ByteArray): ByteArray {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, key())
        return cipher.iv + cipher.doFinal(plaintext)
    }

    private fun decrypt(packed: ByteArray): String {
        check(packed.size > IV_SIZE) { "Encrypted login session is truncated." }
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, packed.copyOfRange(0, IV_SIZE)))
        return String(cipher.doFinal(packed.copyOfRange(IV_SIZE, packed.size)), Charsets.UTF_8)
    }

    private fun key(): SecretKey {
        val store = KeyStore.getInstance(ANDROID_KEY_STORE).apply { load(null) }
        (store.getKey(KEY_ALIAS, null) as? SecretKey)?.let { return it }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEY_STORE)
        generator.init(
            KeyGenParameterSpec.Builder(
                KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
        )
        return generator.generateKey()
    }

    private data class StoredCookie(
        val name: String,
        val value: String,
        val domain: String,
        val path: String,
        val expiresAt: Long,
        val secure: Boolean,
        val httpOnly: Boolean,
        val hostOnly: Boolean
    ) {
        constructor(cookie: Cookie) : this(
            cookie.name, cookie.value, cookie.domain, cookie.path, cookie.expiresAt,
            cookie.secure, cookie.httpOnly, cookie.hostOnly
        )

        fun toCookie(): Cookie? = try {
            Cookie.Builder()
                .name(name)
                .value(value)
                .path(path)
                .apply { if (hostOnly) hostOnlyDomain(domain) else domain(domain) }
                .apply { if (expiresAt != Long.MAX_VALUE) expiresAt(expiresAt) }
                .apply { if (secure) secure() }
                .apply { if (httpOnly) httpOnly() }
                .build()
        } catch (_: IllegalArgumentException) {
            null
        }
    }

    companion object {
        private const val PREFERENCES = "medipass_session"
        private const val COOKIE_DATA = "encrypted_cookies"
        private const val KEY_ALIAS = "medipass_session_cookie_key"
        private const val ANDROID_KEY_STORE = "AndroidKeyStore"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val IV_SIZE = 12
    }
}
