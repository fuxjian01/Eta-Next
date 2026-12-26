package io.github.mangi.eta.agent.model.provider.openai

import org.json.JSONObject

/** 订阅接口独立编译根联合的对象分支；实现已并入 [OpenAiToolSchema]，此处保留 Next 既有入口。 */
internal object GrokToolSchema {
    fun project(parameters: JSONObject): JSONObject = OpenAiToolSchema.normalize(parameters)
}
