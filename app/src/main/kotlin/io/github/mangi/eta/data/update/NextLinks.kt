package io.github.mangi.eta.data.update

/**
 * Next 更新与支持入口配置。
 *
 * Next 默认不绑定任何外部仓库、网盘或反馈渠道：所有链接保持空值，
 * 更新检查在未配置时直接返回明确的“未配置更新渠道”，不会访问外部地址。
 */
internal object NextLinks {
    const val REPO_URL = ""
    const val ISSUES_URL = ""
    const val LATEST_RELEASE_API_URL = ""
    const val LATEST_RELEASE_WEB_URL = ""

    const val FEEDBACK_FORM_URL = ""

    const val QQ_GROUP_NAME = ""
    const val QQ_GROUP_NUMBER = ""
    const val QQ_GROUP_JOIN_URL = ""

    const val DEFAULT_QUARK_URL = ""
    const val DEFAULT_QUARK_PASSCODE = ""

    const val DEFAULT_BAIDU_URL = ""
    const val DEFAULT_BAIDU_PASSCODE = ""

    const val CHANGELOG_WEB_URL = ""
    const val KNOWN_ISSUES_RAW_URL = ""

    /** 无缓存实时反代优先，末位直连兜底；未配置时为空列表。 */
    val UPDATE_MANIFEST_URLS: List<String> = emptyList()

    val KNOWN_ISSUES_URLS: List<String> = emptyList()
}
