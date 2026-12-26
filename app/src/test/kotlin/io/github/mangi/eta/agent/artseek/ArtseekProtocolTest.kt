package io.github.mangi.eta.agent.artseek

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * 透视分批自动取全（2.2.1）：900–1000 节点不 OUTPUT_LIMIT、
 * 文本优先、骨架拼全，模型不猜 max_nodes。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ArtseekProtocolTest {

    private fun node(
        className: String,
        text: String = "",
        clickable: Boolean = false,
        children: List<JSONObject> = emptyList(),
    ): JSONObject {
        val json = JSONObject()
            .put("className", className)
            .put("addr", "0x" + (className.hashCode() and 0xffff).toString(16))
            .put("effectiveVisible", true)
            .put("screenBounds", JSONArray(listOf(0, 100, 1080, 300)))
        if (text.isNotEmpty()) json.put("text", text)
        if (clickable) json.put("clickable", true)
        if (children.isNotEmpty()) json.put("children", JSONArray(children))
        return json
    }

    private fun dataOf(root: JSONObject): JSONObject = JSONObject().put(
        "roots",
        JSONArray().put(
            JSONObject().put("rootAddr", "0x1").put("activityClass", "Main")
                .put("hasWindowFocus", true).put("tree", root),
        ),
    )

    private fun totalReturned(compact: JSONObject): Int =
        compact.getJSONArray("native_views").length() +
            compact.getJSONArray("skeleton").length() +
            compact.getJSONArray("text_skeleton").length()

    @Test
    fun thousandMixedNodesCompleteWithinBudget() {
        // 1 根 + 333 行 ×（行布局 + 文字 + 图标）= 1000 节点。
        val rows = (0 until 333).map { i ->
            node(
                "android.widget.LinearLayout",
                clickable = true,
                children = listOf(
                    node("android.widget.TextView", text = "会话标题$i"),
                    node("android.widget.ImageView"),
                ),
            )
        }
        val compact = ArtseekProtocol.compactTree(
            dataOf(node("android.widget.FrameLayout", children = rows)),
        )
        assertEquals(1_000, compact.getInt("returned_nodes"))
        assertEquals(1_000, totalReturned(compact))
        assertTrue(compact.getBoolean("complete"))
        assertEquals(false, compact.getBoolean("truncated"))
        assertEquals(333, compact.getInt("text_nodes"))
        assertTrue(
            "compact=${compact.toString().length}",
            compact.toString().length <= ArtseekProtocol.TREE_BUDGET_CHARS,
        )
        // 全部文字都在富节点或文字骨架里，一个不少。
        val richTexts = (0 until compact.getJSONArray("native_views").length())
            .map { compact.getJSONArray("native_views").getJSONObject(it).optString("text") }
            .filter { it.isNotEmpty() }
        val skeletonTexts = (0 until compact.getJSONArray("text_skeleton").length())
            .map { compact.getJSONArray("text_skeleton").getJSONArray(it).optString(4) }
        assertEquals(333, (richTexts + skeletonTexts).distinct().size)
    }

    @Test
    fun thousandTextNodesDemoteToTextSkeletonNotOutputLimit() {
        val rows = (0 until 999).map { i ->
            node("android.widget.TextView", text = "第${i}条消息内容文本")
        }
        val compact = ArtseekProtocol.compactTree(
            dataOf(node("android.widget.FrameLayout", children = rows)),
        )
        assertEquals(1_000, totalReturned(compact))
        assertTrue(compact.getBoolean("complete"))
        assertTrue(
            "compact=${compact.toString().length}",
            compact.toString().length <= ArtseekProtocol.TREE_BUDGET_CHARS,
        )
    }

    @Test
    fun smallTreeKeepsRichFieldsAndParentChain() {
        val root = node(
            "android.widget.FrameLayout",
            children = listOf(node("android.widget.TextView", text = "文件传输助手")),
        )
        val compact = ArtseekProtocol.compactTree(dataOf(root))
        assertEquals(2, totalReturned(compact))
        val rich = compact.getJSONArray("native_views")
        assertEquals(1, rich.length())
        assertEquals("文件传输助手", rich.getJSONObject(0).getString("text"))
        assertEquals(0, rich.getJSONObject(0).getInt("parent"))
        assertEquals(1, compact.getJSONArray("skeleton").length())
        assertEquals(
            "android.widget.FrameLayout",
            compact.getJSONArray("classes").getString(
                compact.getJSONArray("skeleton").getJSONArray(0).getInt(3),
            ),
        )
    }
}
