package io.github.mangi.eta.agent.quark

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * 夸克网盘设置与登录态（1.7.0）。
 *
 * 设置（并发/目录/仅 Wi-Fi）走普通 SharedPreferences，下载引擎每次开工时真读；
 * 登录 Cookie 走 Android Keystore AES/GCM 加密存储（与 PluginAuthStore 同做法、
 * 独立别名与文件），绝不写日志、绝不进对话与工具结果。
 */
internal object QuarkSettings {
    private const val PREFS = "next_quark_settings"
    private const val KEY_CONCURRENCY = "concurrency"
    private const val KEY_WIFI_ONLY = "wifi_only"
    private const val KEY_DOWNLOAD_DIR = "download_dir"
    private const val KEY_DOWNLOAD_DIR_MODE = "download_dir_mode"
    private const val KEY_CUSTOM_DOWNLOAD_DIR = "custom_download_dir"
    private const val KEY_CUSTOM_TREE_URI = "custom_download_tree_uri"
    private const val KEY_ACCOUNT_LABEL = "account_label"
    private const val KEY_LOGIN_AT = "login_at_ms"

    const val DEFAULT_CONCURRENCY = 16
    const val MIN_CONCURRENCY = 1
    const val MAX_CONCURRENCY = 32
    const val DEFAULT_DOWNLOAD_DIR = "Download/Next"

    /** 可选下载目录（相对公共存储，MediaStore RELATIVE_PATH）。 */
    val DOWNLOAD_DIR_OPTIONS: List<String> = listOf(
        "Download/Next",
        "Download/Next/Quark",
        "Download/Quark",
    )

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun concurrency(context: Context): Int =
        prefs(context).getInt(KEY_CONCURRENCY, DEFAULT_CONCURRENCY)
            .coerceIn(MIN_CONCURRENCY, MAX_CONCURRENCY)

    fun setConcurrency(context: Context, value: Int) {
        prefs(context).edit()
            .putInt(KEY_CONCURRENCY, value.coerceIn(MIN_CONCURRENCY, MAX_CONCURRENCY))
            .apply()
    }

    fun wifiOnly(context: Context): Boolean = prefs(context).getBoolean(KEY_WIFI_ONLY, false)

    fun setWifiOnly(context: Context, value: Boolean) {
        prefs(context).edit().putBoolean(KEY_WIFI_ONLY, value).apply()
    }

    /** 下载目录：默认（Download/Next）或自定义（手填相对路径 / 系统选目录）。 */
    fun downloadDirCustom(context: Context): Boolean =
        prefs(context).getString(KEY_DOWNLOAD_DIR_MODE, "default") == "custom"

    fun setDownloadDirCustom(context: Context, custom: Boolean) {
        prefs(context).edit()
            .putString(KEY_DOWNLOAD_DIR_MODE, if (custom) "custom" else "default")
            .apply()
    }

    fun customDownloadDir(context: Context): String =
        prefs(context).getString(KEY_CUSTOM_DOWNLOAD_DIR, "").orEmpty()

    /** 手填相对路径校验：相对公共存储，不许 .. 穿越与绝对路径。 */
    fun setCustomDownloadDir(context: Context, value: String): Boolean {
        val cleaned = value.trim().trim('/').replace('\\', '/')
        if (cleaned.isBlank() || cleaned.length > 200 ||
            cleaned.split('/').any { it.isBlank() || it == "." || it == ".." }
        ) return false
        prefs(context).edit()
            .putString(KEY_CUSTOM_DOWNLOAD_DIR, cleaned)
            .putString(KEY_DOWNLOAD_DIR_MODE, "custom")
            .remove(KEY_CUSTOM_TREE_URI)
            .apply()
        return true
    }

    fun customTreeUri(context: Context): String =
        prefs(context).getString(KEY_CUSTOM_TREE_URI, "").orEmpty()

    fun setCustomTreeUri(context: Context, uri: String) {
        prefs(context).edit()
            .putString(KEY_CUSTOM_TREE_URI, uri)
            .putString(KEY_DOWNLOAD_DIR_MODE, "custom")
            .apply()
    }

    fun downloadDir(context: Context): String {
        if (!downloadDirCustom(context)) return DEFAULT_DOWNLOAD_DIR
        val tree = customTreeUri(context)
        if (tree.isNotBlank()) {
            val decoded = runCatching { android.net.Uri.decode(tree) }.getOrDefault(tree)
            return decoded.substringAfterLast(':').substringAfterLast('/')
                .ifBlank { "自定义目录" }
        }
        return customDownloadDir(context).ifBlank { DEFAULT_DOWNLOAD_DIR }
    }

    fun setDownloadDir(context: Context, value: String) {
        if (value == DEFAULT_DOWNLOAD_DIR) {
            setDownloadDirCustom(context, false)
        } else if (value in DOWNLOAD_DIR_OPTIONS) {
            setCustomDownloadDir(context, value)
        }
    }

    /** 非秘密的账号展示名（昵称），仅供页面显示已登录账号。 */
    fun accountLabel(context: Context): String =
        prefs(context).getString(KEY_ACCOUNT_LABEL, "").orEmpty()

    fun loginAtMs(context: Context): Long = prefs(context).getLong(KEY_LOGIN_AT, 0L)

    fun saveAccountLabel(context: Context, label: String) {
        prefs(context).edit()
            .putString(KEY_ACCOUNT_LABEL, label.trim().take(64))
            .putLong(KEY_LOGIN_AT, System.currentTimeMillis())
            .apply()
    }

    fun clearAccountLabel(context: Context) {
        prefs(context).edit().remove(KEY_ACCOUNT_LABEL).remove(KEY_LOGIN_AT).apply()
    }
}

/** 夸克登录 Cookie 的加密存取。读不到/解密失败一律按未登录处理，不抛秘密细节。 */
internal object QuarkSessionStore {
    private const val PREFS = "next_quark_secrets"
    private const val KEY_COOKIE = "cookie_v1"
    private const val KEY_ALIAS = "next_quark_credentials_v1"
    private const val TRANSFORMATION = "AES/GCM/NoPadding"
    private const val IV_BYTES = 12
    private const val TAG_BITS = 128

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    @Synchronized
    fun saveCookie(context: Context, cookie: String) {
        val normalized = cookie.trim()
        require(normalized.isNotBlank()) { "登录态为空" }
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, secretKey())
        val payload = cipher.iv + cipher.doFinal(normalized.toByteArray(Charsets.UTF_8))
        check(
            prefs(context).edit()
                .putString(KEY_COOKIE, Base64.encodeToString(payload, Base64.NO_WRAP))
                .commit(),
        ) { "夸克登录态保存失败，请重试登录" }
    }

    @Synchronized
    fun cookie(context: Context): String? {
        val encoded = prefs(context).getString(KEY_COOKIE, null) ?: return null
        return runCatching {
            val payload = Base64.decode(encoded, Base64.NO_WRAP)
            require(payload.size > IV_BYTES)
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(
                Cipher.DECRYPT_MODE,
                secretKey(),
                GCMParameterSpec(TAG_BITS, payload, 0, IV_BYTES),
            )
            cipher.doFinal(payload, IV_BYTES, payload.size - IV_BYTES).toString(Charsets.UTF_8)
        }.getOrNull()?.takeIf { it.isNotBlank() }
    }

    fun isLoggedIn(context: Context): Boolean = cookie(context) != null

    @Synchronized
    fun clear(context: Context) {
        prefs(context).edit().remove(KEY_COOKIE).commit()
        QuarkSettings.clearAccountLabel(context)
    }

    private fun secretKey(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(KEY_ALIAS, null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
            init(
                KeyGenParameterSpec.Builder(
                    KEY_ALIAS,
                    KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
                )
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setRandomizedEncryptionRequired(true)
                    .build(),
            )
            generateKey()
        }
    }
}
