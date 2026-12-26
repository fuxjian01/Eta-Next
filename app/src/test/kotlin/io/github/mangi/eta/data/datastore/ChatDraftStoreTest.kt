package io.github.mangi.eta.data.datastore

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

class ChatDraftPolicyTest {
    @Test
    fun keyForIsolatesConversationsAndUnboundDrafts() {
        assertEquals("chat_draft_v1:conv:conv-1", ChatDraftPolicy.keyFor("conv-1", null))
        assertEquals("chat_draft_v1:conv:conv-1", ChatDraftPolicy.keyFor("conv-1", "project-1"))
        assertEquals("chat_draft_v1:new", ChatDraftPolicy.keyFor(null, null))
        assertEquals(
            "chat_draft_v1:new:project:project-1",
            ChatDraftPolicy.keyFor(null, "project-1"),
        )
    }

    @Test
    fun normalizeTruncatesAndMapsEmptyToNull() {
        assertNull(ChatDraftPolicy.normalize(""))
        assertEquals("abc", ChatDraftPolicy.normalize("abc"))
        assertEquals("  ", ChatDraftPolicy.normalize("  "))
        val long = "x".repeat(ChatDraftPolicy.MAX_DRAFT_CHARS + 500)
        assertEquals(ChatDraftPolicy.MAX_DRAFT_CHARS, ChatDraftPolicy.normalize(long)?.length)
    }

    @Test
    fun shouldApplyRestoreProtectsProgrammaticInput() {
        // 磁盘无草稿时不覆盖内存中的程序化输入（如分支带入文本）。
        assertFalse(
            ChatDraftPolicy.shouldApplyRestore(
                currentInput = "branch draft",
                lastAppliedInput = null,
                restored = null,
                forceSync = false,
            ),
        )
        // 当前为空时正常恢复。
        assertTrue(
            ChatDraftPolicy.shouldApplyRestore(
                currentInput = "",
                lastAppliedInput = null,
                restored = "saved",
                forceSync = false,
            ),
        )
        // 当前是上次恢复写入的值时可用更新的草稿覆盖。
        assertTrue(
            ChatDraftPolicy.shouldApplyRestore(
                currentInput = "old restored",
                lastAppliedInput = "old restored",
                restored = "newer",
                forceSync = false,
            ),
        )
        // 当前是其间程序化填充的内容时不覆盖。
        assertFalse(
            ChatDraftPolicy.shouldApplyRestore(
                currentInput = "shared text",
                lastAppliedInput = "old restored",
                restored = "newer",
                forceSync = false,
            ),
        )
        // 强制同步（新建对话）总是写入，包括清空残留文本。
        assertTrue(
            ChatDraftPolicy.shouldApplyRestore(
                currentInput = "stale",
                lastAppliedInput = null,
                restored = null,
                forceSync = true,
            ),
        )
    }

    @Test
    fun shouldClearAfterSendOnlyWhenSubmittedTextIsTheDraft() {
        assertTrue(ChatDraftPolicy.shouldClearAfterSend("hello", "hello", ""))
        assertTrue(ChatDraftPolicy.shouldClearAfterSend("hello ", "hello", ""))
        assertTrue(ChatDraftPolicy.shouldClearAfterSend("", "anything", ""))
        assertTrue(ChatDraftPolicy.shouldClearAfterSend(null, "anything", ""))
        assertTrue(ChatDraftPolicy.shouldClearAfterSend("draft", null, "draft"))
        // 编辑已发送消息后发出：发出文本等于当前输入，清除编辑前草稿。
        assertTrue(ChatDraftPolicy.shouldClearAfterSend("old draft", "edited", "edited"))
        // 建议词点击发送与输入框草稿无关，不清除未发出的草稿。
        assertFalse(ChatDraftPolicy.shouldClearAfterSend("my draft", "suggestion", "my draft"))
    }
}

class ChatDraftControllerTest {
    private val job = SupervisorJob()
    private val scope = CoroutineScope(job + Dispatchers.Default)

    @After
    fun tearDown() {
        scope.cancel()
    }

    private class FakeStorage : ChatDraftStorage {
        val values = mutableMapOf<String, String>()
        var saveCount = 0
        var loadGate: CompletableDeferred<Unit>? = null

        override suspend fun load(key: String): String? {
            loadGate?.await()
            return values[key]
        }

        override suspend fun save(key: String, text: String) {
            saveCount += 1
            values[key] = text
        }

        override suspend fun clear(key: String) {
            values.remove(key)
        }
    }

    private fun controller(
        storage: FakeStorage,
        debounceMs: Long = 30L,
    ): ChatDraftController = ChatDraftController(
        scope = scope,
        storage = storage,
        debounceMs = debounceMs,
        ioDispatcher = Dispatchers.Unconfined,
        mainDispatcher = Dispatchers.Unconfined,
    )

    private fun awaitCondition(description: String, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + 5_000
        while (!condition()) {
            if (System.currentTimeMillis() > deadline) {
                throw AssertionError("Timed out waiting for: $description")
            }
            Thread.sleep(10)
        }
    }

    @Test
    fun userEditsAreDebouncedAndCoalescedToLatestText() {
        val storage = FakeStorage()
        val drafts = controller(storage)
        val key = ChatDraftPolicy.keyFor("conv-1", null)

        drafts.noteUserEdit(key, "h")
        drafts.noteUserEdit(key, "he")
        drafts.noteUserEdit(key, "hello")
        assertTrue(storage.values.isEmpty())

        awaitCondition("debounced save") { storage.values[key] == "hello" }
        assertEquals(1, storage.saveCount)
    }

    @Test
    fun draftsAreIsolatedPerConversationAndUnboundKey() {
        val storage = FakeStorage()
        val drafts = controller(storage)
        val first = ChatDraftPolicy.keyFor("conv-1", null)
        val second = ChatDraftPolicy.keyFor("conv-2", null)
        val unbound = ChatDraftPolicy.keyFor(null, null)
        val projectDraft = ChatDraftPolicy.keyFor(null, "project-1")

        drafts.noteUserEdit(first, "first draft")
        drafts.noteUserEdit(second, "second draft")
        drafts.noteUserEdit(unbound, "new draft")
        drafts.noteUserEdit(projectDraft, "project draft")
        drafts.flushPending()

        assertEquals("first draft", storage.values[first])
        assertEquals("second draft", storage.values[second])
        assertEquals("new draft", storage.values[unbound])
        assertEquals("project draft", storage.values[projectDraft])

        val restored = mutableMapOf<String, String>()
        listOf(first, second, unbound, projectDraft).forEach { key ->
            drafts.restore(
                key = key,
                isStillCurrent = { true },
                currentInput = { "" },
            ) { restored[key] = it }
        }
        assertEquals("first draft", restored[first])
        assertEquals("second draft", restored[second])
        assertEquals("new draft", restored[unbound])
        assertEquals("project draft", restored[projectDraft])
    }

    @Test
    fun restoreLoadsFromStorageOnColdStart() {
        val storage = FakeStorage()
        val key = ChatDraftPolicy.keyFor("conv-1", null)
        storage.values[key] = "saved before process death"
        val drafts = controller(storage)

        var applied: String? = null
        drafts.restore(
            key = key,
            isStillCurrent = { true },
            currentInput = { "" },
        ) { applied = it }

        awaitCondition("cold restore") { applied != null }
        assertEquals("saved before process death", applied)
    }

    @Test
    fun restoreDoesNotOverwriteTypingThatHappenedWhileLoading() {
        val storage = FakeStorage()
        val key = ChatDraftPolicy.keyFor("conv-1", null)
        storage.values[key] = "old saved draft"
        storage.loadGate = CompletableDeferred()
        val drafts = controller(storage)

        var applied: String? = null
        drafts.restore(
            key = key,
            isStillCurrent = { true },
            currentInput = { "" },
        ) { applied = it }
        // 读盘未完成时用户已经开始输入，恢复必须放弃。
        drafts.noteUserEdit(key, "typing now")
        storage.loadGate?.complete(Unit)

        awaitCondition("debounced save of new typing") {
            storage.values[key] == "typing now"
        }
        assertNull(applied)
        assertEquals("typing now", drafts.cachedDraft(key))
    }

    @Test
    fun clearAfterSendRemovesDraftAndPendingSaveDoesNotResurrectIt() {
        val storage = FakeStorage()
        val drafts = controller(storage)
        val key = ChatDraftPolicy.keyFor("conv-1", null)

        drafts.noteUserEdit(key, "to be sent")
        drafts.clearAfterSend(key, submittedText = "to be sent", currentInput = "")

        awaitCondition("draft cleared") { storage.values.isEmpty() }
        Thread.sleep(100)
        assertTrue(storage.values.isEmpty())
        assertEquals("", drafts.cachedDraft(key))
    }

    @Test
    fun clearAfterSendKeepsDraftWhenSuggestionWasSentInstead() {
        val storage = FakeStorage()
        val drafts = controller(storage)
        val key = ChatDraftPolicy.keyFor("conv-1", null)

        drafts.noteUserEdit(key, "my unfinished draft")
        drafts.flushPending()
        drafts.clearAfterSend(key, submittedText = "suggestion", currentInput = "my unfinished draft")

        assertEquals("my unfinished draft", storage.values[key])
        assertEquals("my unfinished draft", drafts.cachedDraft(key))
    }

    @Test
    fun deletingAllTextClearsStoredDraft() {
        val storage = FakeStorage()
        val drafts = controller(storage)
        val key = ChatDraftPolicy.keyFor("conv-1", null)

        drafts.noteUserEdit(key, "draft")
        drafts.flushPending()
        assertEquals("draft", storage.values[key])

        drafts.noteUserEdit(key, "")
        drafts.flushPending()
        awaitCondition("empty draft removed") { storage.values.isEmpty() }
    }

    @Test
    fun longDraftIsTruncatedBeforeSaving() {
        val storage = FakeStorage()
        val drafts = controller(storage)
        val key = ChatDraftPolicy.keyFor("conv-1", null)

        drafts.noteUserEdit(key, "x".repeat(ChatDraftPolicy.MAX_DRAFT_CHARS + 1_000))
        drafts.flushPending()

        assertEquals(ChatDraftPolicy.MAX_DRAFT_CHARS, storage.values[key]?.length)
        assertEquals(ChatDraftPolicy.MAX_DRAFT_CHARS, drafts.cachedDraft(key)?.length)
    }

    @Test
    fun forceSyncRestoreClearsStaleInputWhenNoDraftExists() {
        val storage = FakeStorage()
        val drafts = controller(storage)
        val key = ChatDraftPolicy.keyFor(null, "project-1")

        var applied: String? = null
        drafts.restore(
            key = key,
            forceSync = true,
            isStillCurrent = { true },
            currentInput = { "stale text from previous draft" },
        ) { applied = it }

        awaitCondition("force sync restore") { applied != null }
        assertEquals("", applied)
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "en-rUS")
class DataStoreChatDraftStorageTest {
    @Test
    fun saveLoadClearRoundTripWithPerKeyIsolation() = runBlocking {
        val storage = DataStoreChatDraftStorage(RuntimeEnvironment.getApplication())
        val first = ChatDraftPolicy.keyFor("test-conv-1", null)
        val second = ChatDraftPolicy.keyFor("test-conv-2", null)
        try {
            storage.save(first, "first draft")
            storage.save(second, "second draft")
            assertEquals("first draft", storage.load(first))
            assertEquals("second draft", storage.load(second))

            storage.clear(first)
            assertNull(storage.load(first))
            assertEquals("second draft", storage.load(second))

            storage.save(second, "x".repeat(ChatDraftPolicy.MAX_DRAFT_CHARS + 10))
            assertEquals(ChatDraftPolicy.MAX_DRAFT_CHARS, storage.load(second)?.length)
        } finally {
            storage.clear(first)
            storage.clear(second)
        }
    }
}
