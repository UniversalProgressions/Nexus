package io.github.universalprogressions.nexus.account

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import io.github.universalprogressions.nexus.gallerydl.DanbooruClient
import org.json.JSONObject
import java.security.KeyStore
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Danbooru 账号凭据（用户名 + 只读 API key）。
 *
 * - 只写应用私有的 SharedPreferences；内容用 Android Keystore 的 AES-GCM 加密；
 * - 不进入 Nexus 外部存储、Markdown、sidecar 或日志；
 * - 只有官方 API 源站才拿到 Authorization，CDN / 镜像站请求不附带凭据。
 *
 * 这是进程级缓存：应用启动时由 MainActivity 调用 [initialize]。
 */
object DanbooruAccountStore {

    data class Credentials(
        val login: String,
        val apiKey: String,
    ) {
        fun authorization(): String = DanbooruClient.basicAuth(login, apiKey)
    }

    private const val PREFS_NAME = "danbooru_account"
    private const val KEY_BLOB = "credentials_v1"
    private const val KEY_ALIAS = "nexus.danbooru.account.v1"
    private const val TRANSFORMATION = "AES/GCM/NoPadding"
    private const val OFFICIAL_SITE_PREFIX = "https://danbooru.donmai.us/"

    @Volatile
    private var cached: Credentials? = null

    /** 应用启动时从加密存储恢复；损坏的密文会丢弃，等待用户重新登录。 */
    @Synchronized
    fun initialize(context: Context) {
        val app = context.applicationContext
        cached = runCatching { read(app) }.getOrNull()
        if (cached == null) {
            app.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit().remove(KEY_BLOB).apply()
        }
    }

    fun current(): Credentials? = cached

    fun currentAuthorization(): String? = cached?.authorization()

    /** 只有官方 API 源站才附上 Authorization；不要把 key 发给 CDN 或镜像站。 */
    fun authorizationFor(url: String): String? {
        if (!url.startsWith(OFFICIAL_SITE_PREFIX, ignoreCase = true)) return null
        return currentAuthorization()
    }

    @Synchronized
    fun save(context: Context, login: String, apiKey: String) {
        val cleanLogin = login.trim()
        val cleanKey = apiKey.trim()
        require(cleanLogin.isNotEmpty()) { "Danbooru username is empty" }
        require(cleanKey.isNotEmpty()) { "Danbooru API key is empty" }

        val app = context.applicationContext
        val payload = JSONObject().apply {
            put("login", cleanLogin)
            put("apiKey", cleanKey)
        }.toString()
        val blob = try {
            encrypt(payload)
        } catch (e: Exception) {
            // Keystore key may have been invalidated after a lock-screen reset.
            resetKeystoreKey()
            encrypt(payload)
        }
        app.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
            .putString(KEY_BLOB, blob)
            .apply()
        cached = Credentials(cleanLogin, cleanKey)
    }

    @Synchronized
    fun clear(context: Context) {
        cached = null
        context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .remove(KEY_BLOB)
            .apply()
    }

    private fun read(context: Context): Credentials? {
        val blob = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_BLOB, null)
            ?: return null
        val payload = decrypt(blob)
        val obj = JSONObject(payload)
        val login = obj.optString("login").trim()
        val apiKey = obj.optString("apiKey").trim()
        if (login.isEmpty() || apiKey.isEmpty()) return null
        return Credentials(login, apiKey)
    }

    private fun encrypt(payload: String): String {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
        val ciphertext = cipher.doFinal(payload.toByteArray(Charsets.UTF_8))
        val iv = Base64.getEncoder().encodeToString(cipher.iv)
        val body = Base64.getEncoder().encodeToString(ciphertext)
        return "$iv.$body"
    }

    private fun decrypt(blob: String): String {
        val parts = blob.split('.', limit = 2)
        require(parts.size == 2) { "invalid encrypted credentials" }
        val iv = Base64.getDecoder().decode(parts[0])
        val ciphertext = Base64.getDecoder().decode(parts[1])
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, getOrCreateKey(), GCMParameterSpec(128, iv))
        return String(cipher.doFinal(ciphertext), Charsets.UTF_8)
    }

    private fun getOrCreateKey(): SecretKey {
        val keyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (keyStore.getEntry(KEY_ALIAS, null) as? KeyStore.SecretKeyEntry)?.secretKey?.let {
            return it
        }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        generator.init(
            KeyGenParameterSpec.Builder(
                KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build(),
        )
        return generator.generateKey()
    }

    private fun resetKeystoreKey() {
        runCatching {
            val keyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
            if (keyStore.containsAlias(KEY_ALIAS)) keyStore.deleteEntry(KEY_ALIAS)
        }
    }
}
