package io.github.universalprogressions.nexus.account

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.security.KeyStore
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * e-hentai / exhentai 的登录 cookie 串。
 *
 * 与 Danbooru 凭据相同：只写应用私有 SharedPreferences，用 Android Keystore 的
 * AES-GCM 加密；不进 sidecar、外部存储或日志。cookie 串由用户从浏览器粘贴，
 * 仅发送给 e-hentai.org / exhentai.org 的元数据请求。
 */
object EhentaiAccountStore {
    private const val PREFS_NAME = "ehentai_account"
    private const val KEY_BLOB = "cookie_v1"
    private const val KEY_ALIAS = "nexus.ehentai.account.v1"
    private const val TRANSFORMATION = "AES/GCM/NoPadding"

    @Volatile
    private var cached: String? = null

    @Synchronized
    fun initialize(context: Context) {
        val app = context.applicationContext
        cached = runCatching { read(app) }.getOrNull()
        if (cached == null) {
            app.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit().remove(KEY_BLOB).apply()
        }
    }

    fun cookieHeader(): String? = cached

    @Synchronized
    fun save(context: Context, cookieHeader: String) {
        val clean = cookieHeader.trim().replace("\r", "").replace("\n", "")
        require(clean.isNotEmpty()) { "e-hentai cookie header is empty" }
        val app = context.applicationContext
        val blob = try {
            encrypt(clean)
        } catch (e: Exception) {
            resetKeystoreKey()
            encrypt(clean)
        }
        app.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
            .putString(KEY_BLOB, blob)
            .apply()
        cached = clean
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

    private fun read(context: Context): String? {
        val blob = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_BLOB, null)
            ?: return null
        return decrypt(blob).trim().takeIf { it.isNotEmpty() }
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
        require(parts.size == 2) { "invalid encrypted e-hentai cookie" }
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
