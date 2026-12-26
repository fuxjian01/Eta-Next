package io.github.mangi.eta.agent.inspect

import io.github.mangi.eta.agent.device.BoundedRootCommandExecutor
import io.github.mangi.eta.core.AndroidAgentLogger
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * artseek 适配层单测：native_views → 兼容 nodes（parent/child_count/
 * bounds 两种形态）、extract_list 层级聚合、instances 形态归一。
 * 引擎本身（libartseek_exec.so）不在单测范围，真机验证微信/抖音。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class AppInspectToolTest {

    private fun tool(): AppInspectTool {
        val context = RuntimeEnvironment.getApplication()
        return AppInspectTool(
            context = context,
            logger = AndroidAgentLogger,
            root = BoundedRootCommandExecutor(AndroidAgentLogger) { true },
            rootAvailable = { true },
            settings = { AppInspectSettings.State(enabled = true, advanced = true) },
        )
    }

    private fun nativeViews(): JSONArray = JSONArray()
        .put(
            JSONObject().put("depth", 0).put("className", "android.widget.FrameLayout")
                .put("addr", "0x1000")
                .put("screenBounds", JSONArray(listOf(0, 0, 1080, 2400))),
        )
        .put(
            JSONObject().put("depth", 1)
                .put("className", "androidx.recyclerview.widget.RecyclerView")
                .put("a11yViewId", 7847).put("resourceIdInt", 2131298194)
                .put("scrollable", true).put("addr", "0x2000")
                .put(
                    "screenBounds",
                    JSONObject().put("left", 0).put("top", 100)
                        .put("right", 1080).put("bottom", 2200),
                ),
        )
        .put(
            JSONObject().put("depth", 2).put("className", "android.widget.LinearLayout")
                .put("clickable", true).put("addr", "0x3000")
                .put("screenBounds", JSONArray(listOf(0, 100, 1080, 300))),
        )
        .put(
            JSONObject().put("depth", 3).put("className", "android.widget.TextView")
                .put("text", "文件传输助手").put("addr", "0x4000")
                .put("screenBounds", JSONArray(listOf(100, 150, 600, 220))),
        )
        .put(
            JSONObject().put("depth", 2).put("className", "android.widget.LinearLayout")
                .put("clickable", true).put("addr", "0x5000")
                .put("screenBounds", JSONArray(listOf(0, 300, 1080, 500))),
        )
        .put(
            JSONObject().put("depth", 3).put("className", "android.widget.TextView")
                .put("text", "抖音 https://v.douyin.com/abc/").put("addr", "0x6000")
                .put(
                    "screenBounds",
                    JSONObject().put("x", 100).put("y", 350)
                        .put("width", 500).put("height", 70),
                ),
        )

    @Test
    fun nativeViewsConvertToCompatibleNodes() {
        val nodes = AppInspectTool.nodesFromNativeViews(nativeViews()) { id ->
            if (id == 2131298194) "list" else ""
        }
        assertEquals(6, nodes.size)
        assertEquals(-1, nodes[0].parentIndex)
        assertEquals(0, nodes[1].parentIndex)
        assertEquals(1, nodes[2].parentIndex)
        assertEquals(2, nodes[3].parentIndex)
        assertEquals(1, nodes[4].parentIndex)
        assertEquals(4, nodes[5].parentIndex)
        assertEquals(1, nodes[0].childCount)
        assertEquals(2, nodes[1].childCount)
        assertEquals("list", nodes[1].viewId)
        assertEquals(2131298194, nodes[1].resourceIdInt)
        assertEquals(7847, nodes[1].a11yViewId)
        assertEquals(listOf(0, 100, 1080, 2200), nodes[1].bounds)
        assertEquals(listOf(100, 350, 600, 420), nodes[5].bounds)
        assertEquals("文件传输助手", nodes[3].text)
        assertEquals("0x4000", nodes[3].addr)
    }

    @Test
    fun compactLayersMergeBackToFullNodes() {
        // 富节点 + 骨架 + 文字骨架合并还原全量：parent/bounds/flags/view_id 不丢。
        val data = JSONObject()
            .put(
                "classes",
                JSONArray(
                    listOf(
                        "android.widget.FrameLayout",
                        "androidx.recyclerview.widget.RecyclerView",
                        "android.widget.TextView",
                    ),
                ),
            )
            .put(
                "native_views",
                JSONArray().put(
                    JSONObject().put("index", 3).put("parent", 2).put("depth", 3)
                        .put("class_idx", 2).put("text", "文件传输助手")
                        .put("addr", "0x4000")
                        .put("screenBounds", JSONArray(listOf(100, 150, 600, 220))),
                ),
            )
            .put(
                "skeleton",
                JSONArray()
                    .put(JSONArray(listOf(0, -1, 0, 0, 0, 0, 1080, 2400, 0, 0)))
                    .put(
                        JSONArray(
                            listOf(1, 0, 1, 1, 0, 100, 1080, 2200, 2, 2131298194),
                        ),
                    )
                    .put(JSONArray(listOf(2, 1, 2, 0, 0, 100, 1080, 300, 1, 0))),
            )
            .put("text_skeleton", JSONArray())
        val nodes = AppInspectTool.nodesFromCompact(data) { id ->
            if (id == 2131298194) "list" else ""
        }
        assertEquals(4, nodes.size)
        assertEquals(listOf(0, 1, 2, 3), nodes.map { it.index })
        assertEquals(1, nodes[0].childCount)
        assertEquals("list", nodes[1].viewId)
        assertTrue(nodes[1].scrollable)
        assertTrue(nodes[2].clickable)
        assertEquals(listOf(0, 100, 1080, 300), nodes[2].bounds)
        assertEquals("文件传输助手", nodes[3].text)
        assertEquals(2, nodes[3].parentIndex)
    }

    @Test
    fun extractListAggregatesContainerItems() {
        val nodes = AppInspectTool.nodesFromNativeViews(nativeViews())
        val extracted = tool().extractItems(
            nodes,
            AppInspectSettings.State(enabled = true),
            maskAllText = false,
            offset = 0,
            limit = 20,
        )
        assertEquals("androidx.recyclerview.widget.RecyclerView", extracted.containerClass)
        assertEquals(2, extracted.totalItems)
        assertEquals(2, extracted.items.length())
        val first = extracted.items.getJSONObject(0)
        assertEquals("文件传输助手", first.getJSONArray("texts").getString(0))
        assertEquals("0x3000", first.getString("target_ref"))
        val second = extracted.items.getJSONObject(1)
        assertTrue(
            second.getJSONArray("urls").getString(0).startsWith("https://v.douyin.com/"),
        )
    }

    @Test
    fun extractListMasksAllTextWhenSecureUnknown() {
        val nodes = AppInspectTool.nodesFromNativeViews(nativeViews())
        val extracted = tool().extractItems(
            nodes,
            AppInspectSettings.State(enabled = true),
            maskAllText = true,
            offset = 0,
            limit = 20,
        )
        val texts = extracted.items.getJSONObject(0).getJSONArray("texts")
        assertEquals(AppInspectPolicy.MASK, texts.getString(0))
    }

    @Test
    fun instanceItemsNormalizeRefAndClassName() {
        val data = JSONObject().put(
            "instances",
            JSONArray().put(
                JSONObject().put("addr", "0xabc").put("className", "com.example.Foo"),
            ),
        )
        val items = tool().instanceItems(data)
        assertEquals(1, items.size)
        assertEquals("0xabc", items[0].getString("target_ref"))
        assertEquals("com.example.Foo", items[0].getString("class_name"))
        assertTrue(tool().instanceItems(JSONObject()).isEmpty())
    }

    @Test
    fun disabledAndAdvancedGatesStillApply() {
        val context = RuntimeEnvironment.getApplication()
        val disabled = AppInspectTool(
            context = context,
            logger = AndroidAgentLogger,
            root = BoundedRootCommandExecutor(AndroidAgentLogger) { true },
            rootAvailable = { true },
            settings = { AppInspectSettings.State(enabled = false) },
        )
        val result = disabled.execute(JSONObject().put("action", "view_tree"))
        assertEquals(false, result.getBoolean("ok"))
        assertEquals("APP_INSPECT_DISABLED", result.getString("code"))
        assertEquals("artseek", result.getString("engine"))

        val standard = AppInspectTool(
            context = context,
            logger = AndroidAgentLogger,
            root = BoundedRootCommandExecutor(AndroidAgentLogger) { true },
            rootAvailable = { true },
            settings = { AppInspectSettings.State(enabled = true, advanced = false) },
        )
        val advancedResult = standard.execute(
            JSONObject().put("action", "find_instances").put("class_query", "Foo"),
        )
        assertEquals("APP_INSPECT_ADVANCED_REQUIRED", advancedResult.getString("code"))
    }
}
