package io.github.mangi.eta.data.datastore

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import java.io.IOException
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first

private val Context.messageQueueDataStore: DataStore<Preferences> by
    preferencesDataStore(name = "eta_message_queue")

/**
 * 排队/插话队列的持久化存储：独立 DataStore 文件，按 conversationId 存一份队列 JSON。
 * 与草稿分离，避免队列里的大体积图片 dataUrl 影响草稿读写。
 */
internal class DataStoreMessageQueueStorage(context: Context) {
    private val appContext = context.applicationContext

    suspend fun loadAll(): Map<String, String> {
        val preferences = appContext.messageQueueDataStore.data
            .catch { cause ->
                if (cause is IOException) emit(emptyPreferences()) else throw cause
            }
            .first()
        return preferences.asMap().entries.mapNotNull { (key, value) ->
            (value as? String)?.let { key.name to it }
        }.toMap()
    }

    suspend fun save(conversationId: String, encoded: String?) {
        appContext.messageQueueDataStore.edit { preferences ->
            val key = stringPreferencesKey(conversationId)
            if (encoded.isNullOrEmpty()) {
                preferences.remove(key)
            } else {
                preferences[key] = encoded
            }
        }
    }

    suspend fun clear(conversationIds: Collection<String>) {
        if (conversationIds.isEmpty()) return
        appContext.messageQueueDataStore.edit { preferences ->
            conversationIds.forEach { preferences.remove(stringPreferencesKey(it)) }
        }
    }
}
