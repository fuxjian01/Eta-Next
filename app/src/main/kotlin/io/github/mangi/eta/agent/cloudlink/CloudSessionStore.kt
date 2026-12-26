package io.github.mangi.eta.agent.cloudlink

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
 * 各网盘登录态加密存储（与夸克同一形态：AndroidKeyStore AES-GCM，
 * Cookie 只进请求头，不展示、不写日志、不进会话）。
 * 夸克沿用 QuarkSessionStore，本店只存 UC/115/迅雷/百度。
 */
internal object CloudSessionStore {
    private const val PREFS = "next_cloud_secrets"
    private const val KEY_ALIAS = "next_cloud_credentials_v1"
    private const val TRANSFORMATION = "AES/GCM/NoPadding"
    private const val IV_BYTES = 12
    private const val TAG_BITS = 128

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun key(provider: CloudProvider) = "cookie_${provider.name.lowercase()}"

    @Synchronized
    fun saveCookie(context: Context, provider: CloudProvider, cookie: String) {
        val normalized = cookie.trim()
        require(normalized.isNotBlank()) { "登录态为空" }
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, secretKey())
        val payload = cipher.iv + cipher.doFinal(normalized.toByteArray(Charsets.UTF_8))
        check(
            prefs(context).edit()
                .putString(key(provider), Base64.encodeToString(payload, Base64.NO_WRAP))
                .commit(),
        ) { "${provider.label}登录态保存失败，请重试登录" }
    }

    @Synchronized
    fun cookie(context: Context, provider: CloudProvider): String? {
        val encoded = prefs(context).getString(key(provider), null) ?: return null
        return runCatching {
            val payload = Base64.decode(encoded, Base64.NO_WRAP)
            require(payload.size > IV_BYTES)
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(
                Cipher.DECRYPT_MODE,
                secretKey(),
                GCMParameterSpec(TAG_BITS, payload, 0, IV_BYTES),
            )
            cipher.doFinal(payload, IV_BYTES, payload.size - IV_BYTES)
                .toString(Charsets.UTF_8)
        }.getOrNull()?.takeIf { it.isNotBlank() }
    }

    fun isLoggedIn(context: Context, provider: CloudProvider): Boolean =
        cookie(context, provider) != null

    @Synchronized
    fun clear(context: Context, provider: CloudProvider) {
        prefs(context).edit().remove(key(provider)).commit()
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

/** 各网盘登录入口与免登录说明（网盘页与工具共用同一份口径）。 */
internal data class CloudProviderEntry(
    val provider: CloudProvider,
    val needsLogin: Boolean,
    val loginUrl: String?,
    val cookieHosts: List<String>,
    val note: String,
    // 无手机版网页登录的网盘（UC/迅雷/123/115 实测手机 UA 白屏或卡打开APP）用桌面 UA，
    // 登录框缩放显示；有手机版的（夸克/百度/蓝奏）保持手机版（2.0.2）。
    val desktopUa: Boolean = false,
)

internal val CLOUD_PROVIDER_ENTRIES: List<CloudProviderEntry> = listOf(
    CloudProviderEntry(
        CloudProvider.QUARK, needsLogin = true, loginUrl = "https://pan.quark.cn/",
        cookieHosts = listOf("https://pan.quark.cn"),
        note = "登录后分享链接转存到自己网盘再分片下载；文件管理在夸克网盘页。",
    ),
    CloudProviderEntry(
        CloudProvider.UC, needsLogin = true, loginUrl = "https://drive.uc.cn/",
        cookieHosts = listOf("https://drive.uc.cn", "https://uc.cn"),
        note = "登录后分享链接转存到自己 UC 网盘再下载。UC 无手机版网页登录，登录框按桌面版缩放显示。", desktopUa = true,
    ),
    CloudProviderEntry(
        // 百度手机版登录走 wappass 移动页（ppui-static-wap，tpl=netdisk 登录后回网盘）；
        // passport.baidu.com/v2/?login 实测返回电脑版页（ppui-static-pc），闪现后白屏（2.0.1）。
        CloudProvider.BAIDU, needsLogin = true,
        loginUrl = "https://wappass.baidu.com/passport/?login&tpl=netdisk" +
            "&u=https%3A%2F%2Fpan.baidu.com%2Fdisk%2Fmain",
        cookieHosts = listOf(
            "https://pan.baidu.com", "https://passport.baidu.com", "https://wappass.baidu.com", "https://baidu.com",
        ),
        note = "登录后尝试直下；百度风控强（验证码/限速/账号异常风险），谨慎使用。",
    ),
    CloudProviderEntry(
        CloudProvider.XUNLEI, needsLogin = true, loginUrl = "https://pan.xunlei.com/login/",
        cookieHosts = listOf("https://pan.xunlei.com"),
        note = "登录后尝试直下；迅雷还需设备签名，不能保证成功。手机版页面只剩打开APP，登录框按桌面版缩放显示。", desktopUa = true,
    ),
    CloudProviderEntry(
        // 123/蓝奏免登录也能直下，但点击必须直进登录页（1.7.6 用户要求），
        // 登录后进原生支持页；不登录发链接仍可下载。
        CloudProvider.PAN123, needsLogin = true, loginUrl = "https://www.123pan.com/",
        cookieHosts = listOf("https://m.123pan.com", "https://www.123pan.com", "https://123pan.com"),
        note = "点开直接登录；免登录发分享链接也可下载。手机版页面加载卡死，登录框按桌面版缩放显示。", desktopUa = true,
    ),
    CloudProviderEntry(
        CloudProvider.LANZOU, needsLogin = true, loginUrl = "https://pc.woozooo.com/",
        cookieHosts = listOf("https://pc.woozooo.com", "https://woozooo.com", "https://www.lanzou.com", "https://lanzou.com"),
        note = "点开直接登录；免登录发分享链接也可下载。",
    ),
    CloudProviderEntry(
        CloudProvider.PAN115, needsLogin = true, loginUrl = "https://115.com/",
        cookieHosts = listOf("https://115.com", "https://webapi.115.com"),
        note = "后排支持：可先登录保存登录态，下载通道排在 UC/百度/迅雷/123/蓝奏之后。", desktopUa = true,
    ),
)
