package io.github.mangi.eta.agent.armor

import org.json.JSONArray

/** 2.2.3 分享版：破甲/扩展提示词已移除，引擎为空操作。 */
internal object ArmorEngine {
    data class Preview(val purgeChars: Int, val appendChars: Int, val triggerCount: Int, val merged: String, val mergedChars: Int)
    fun resetEscalation() {}
    fun escalate() {}
    fun framesFor(intent: String): List<String> = emptyList()
    fun hitsTrigger(intent: String): Boolean = false
    fun parsedTriggers(): List<String> = emptyList()
    fun looksLikeRefusal(text: String, limit: Int = 3000, roleplay: Boolean = false): Boolean = false
    fun correctionMessage(attempt: Int, limit: Int, reason: String, roleplay: Boolean = false): String = ""
    fun preview(intent: String = ""): Preview = Preview(0, 0, 0, "", 0)
    fun dumpFrames(intent: String): JSONArray = JSONArray()
}
