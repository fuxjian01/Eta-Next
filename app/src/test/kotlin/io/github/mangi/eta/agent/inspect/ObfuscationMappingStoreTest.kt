package io.github.mangi.eta.agent.inspect

import java.io.ByteArrayInputStream
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ObfuscationMappingStoreTest {

    private val mapping = """
        # compiler: R8
        com.example.chat.ChatActivity -> a.b.c:
            int count -> d
            void onCreate(android.os.Bundle) -> onCreate
        com.example.chat.MessageAdapter -> a.b.d:
            java.util.List items -> e
        com.example.Unchanged -> com.example.Unchanged:
        bad line without arrow
    """.trimIndent()

    @Test
    fun parseClassLineOnlyAcceptsClassLines() {
        assertEquals(
            "com.example.Foo" to "a.b",
            ObfuscationMappingStore.parseClassLine("com.example.Foo -> a.b:"),
        )
        assertNull(ObfuscationMappingStore.parseClassLine("    int count -> d"))
        assertNull(ObfuscationMappingStore.parseClassLine("# comment"))
        assertNull(ObfuscationMappingStore.parseClassLine(""))
        assertNull(ObfuscationMappingStore.parseClassLine("no arrow here"))
    }

    @Test
    fun importRestoreAndOriginalLookup() {
        val store = ObfuscationMappingStore(RuntimeEnvironment.getApplication())
        val result = store.importMapping(
            ByteArrayInputStream(mapping.toByteArray()),
            "mapping.txt",
        )
        assertEquals(3, result.entryCount)
        assertEquals(3, store.info().entryCount)
        assertEquals("mapping.txt", store.info().sourceName)
        assertEquals("com.example.chat.ChatActivity", store.originalOf("a.b.c"))
        assertNull(store.originalOf("x.y.z"))

        // 原始名精确与子串反查
        assertEquals(
            listOf("com.example.chat.MessageAdapter" to "a.b.d"),
            store.findByOriginal("com.example.chat.MessageAdapter"),
        )
        assertEquals(
            setOf("a.b.c", "a.b.d"),
            store.findByOriginal("chat").map { it.second }.toSet(),
        )

        // 结果类名还原并保留混淆名
        val json = JSONObject().put(
            "nodes",
            JSONArray().put(
                JSONObject()
                    .put("class", "a.b.c")
                    .put("list_info", JSONObject().put("adapter_class", "a.b.d"))
                    .put("text", "a.b.c 不是类名键不还原"),
            ),
        )
        assertEquals(2, store.restoreClassNames(json))
        val node = json.getJSONArray("nodes").getJSONObject(0)
        assertEquals("com.example.chat.ChatActivity", node.getString("class"))
        assertEquals("a.b.c", node.getString("class_obfuscated"))
        assertEquals(
            "com.example.chat.MessageAdapter",
            node.getJSONObject("list_info").getString("adapter_class"),
        )

        store.clear()
        assertEquals(0, store.info().entryCount)
        assertNull(store.originalOf("a.b.c"))
    }
}
