package io.github.mangi.eta.data.model

import kotlinx.serialization.Serializable

@Serializable
data class Settings(
    val selectedProviderId: String? = null,
    val selectedModelId: String? = null,
    val memoryEnabled: Boolean = true,
    /** 单轮自动注入的相关记忆要点上限（字符），约几百 token。 */
    val memoryInjectBudgetChars: Int = 900,
    val appearance: AppearanceSettings = AppearanceSettings(),
)
