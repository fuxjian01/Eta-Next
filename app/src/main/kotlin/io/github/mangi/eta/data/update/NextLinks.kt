package io.github.mangi.eta.data.update

/**
 * Eta 更新与支持入口配置。
 *
 * Eta 的更新源固定为本仓库的 GitHub Releases；国内镜像与网盘渠道按需另配，
 * 未配置时更新检查直接回落 GitHub Release / 302 探测，不访问其他外部地址。
 */
internal object NextLinks {
    const val REPO_URL = "https://github.com/Mangi-11/Eta"
    const val ISSUES_URL = "https://github.com/Mangi-11/Eta/issues"
    const val LATEST_RELEASE_API_URL = "https://api.github.com/repos/Mangi-11/Eta/releases/latest"
    const val LATEST_RELEASE_WEB_URL = "https://github.com/Mangi-11/Eta/releases/latest"

    const val FEEDBACK_FORM_URL = ""

    const val QQ_GROUP_NAME = ""
    const val QQ_GROUP_NUMBER = ""
    const val QQ_GROUP_JOIN_URL = ""

    const val DEFAULT_QUARK_URL = ""
    const val DEFAULT_QUARK_PASSCODE = ""

    const val DEFAULT_BAIDU_URL = ""
    const val DEFAULT_BAIDU_PASSCODE = ""

    const val CHANGELOG_WEB_URL = "https://github.com/Mangi-11/Eta/blob/main/CHANGELOG.md"
    const val KNOWN_ISSUES_RAW_URL = ""

    /** 无缓存实时反代优先，末位直连兜底；未配置时为空列表。 */
    val UPDATE_MANIFEST_URLS: List<String> = emptyList()

    val KNOWN_ISSUES_URLS: List<String> = emptyList()
}
