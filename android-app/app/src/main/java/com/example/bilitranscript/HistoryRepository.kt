package com.example.bilitranscript

import android.content.Context
import com.example.bilitranscript.data.db.AppDatabase
import com.example.bilitranscript.data.db.HistoryRecordEntity
import com.example.bilitranscript.data.db.toDomain
import com.example.bilitranscript.data.db.toEntity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import java.util.UUID

/**
 * 一条历史文案记录（不可变领域模型）。
 * v3 起同时持久化逐句时间轴 [segments]，历史回看同样支持时间轴浏览与 SRT 导出。
 */
@Serializable
data class HistoryRecord(
    val id: String,
    val bvid: String,
    val title: String,
    val text: String,
    val wordCount: Int,
    val durationSec: Int,
    val source: String,
    val createdAt: Long,
    val favorite: Boolean = false,
    val segments: List<TranscriptSegment> = emptyList()
)

/**
 * 历史仓库（Room 实现）：
 *  - 同 BV 号去重：复用原记录 ID 并清理旧重复项，保留收藏状态并置顶（修复旧版重复入库 Bug）
 */
class HistoryRepository(context: Context) {

    private val app = context.applicationContext
    private val db = AppDatabase.get(app)
    private val dao = db.historyDao()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _records = MutableStateFlow<List<HistoryRecord>>(emptyList())
    val records: StateFlow<List<HistoryRecord>> = _records

    init {
        scope.launch {
            dao.observeAll()
                .map { list -> list.map { it.toDomain() } }
                .collect { list -> _records.value = list }
        }
    }

    suspend fun load() = withContext(Dispatchers.IO) {
        val existing = dao.count()
        if (existing == 0) {
            val legacy = readLegacyJson()
            if (legacy.isNotEmpty()) {
                legacy.forEach { dao.insert(it) }
            }
        }
        _records.value = dao.getAll().map { it.toDomain() }
    }

    /** 新增一条；同 bvid 已存在时先清理旧记录并保留收藏状态，避免历史列表重复堆叠。 */
    suspend fun add(record: HistoryRecord) = withContext(Dispatchers.IO) {
        val existing = if (record.bvid.isNotBlank()) dao.getLatestByBvid(record.bvid) else null
        val keptFavorite = existing?.favorite == true
        if (existing != null && record.bvid.isNotBlank()) {
            dao.deleteByBvid(record.bvid)
        }
        val finalRecord = record.copy(
            id = existing?.id ?: record.id,
            favorite = record.favorite || keptFavorite
        )
        dao.insert(finalRecord.toEntity())
    }

    suspend fun delete(id: String) = withContext(Dispatchers.IO) {
        dao.deleteById(id)
    }

    suspend fun toggleFavorite(id: String) = withContext(Dispatchers.IO) {
        val cur = dao.getById(id) ?: return@withContext
        dao.setFavorite(id, !cur.favorite)
    }

    suspend fun clearAll() = withContext(Dispatchers.IO) {
        dao.clearAll()
    }

    fun newId(): String = UUID.randomUUID().toString()

    private fun readLegacyJson(): List<HistoryRecordEntity> {
        val file = java.io.File(app.filesDir, LEGACY_FILE_NAME)
        if (!file.exists()) return emptyList()
        return try {
            val json = Json { ignoreUnknownKeys = true }
            val list: List<HistoryRecord> = json.decodeFromString(
                ListSerializer(HistoryRecord.serializer()),
                file.readText()
            )
            val backup = java.io.File(app.filesDir, "$LEGACY_FILE_NAME.migrated")
            if (!backup.exists()) file.renameTo(backup)
            list.map { it.toEntity() }
        } catch (e: Exception) {
            android.util.Log.w(TAG, "legacy history JSON unreadable: ${e.message}")
            emptyList()
        }
    }

    companion object {
        private const val TAG = "HistoryRepository"
        private const val LEGACY_FILE_NAME = "transcript_history.json"
    }
}
