package com.nova.downloader.database

import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.RoomDatabase
import com.nova.downloader.core.MediaKind
import com.nova.downloader.core.Transport
import kotlinx.coroutines.flow.Flow

enum class DownloadStatus { QUEUED, RUNNING, PROCESSING, PAUSED, DONE, FAILED }

@Entity(tableName = "downloads", indices = [Index("status"), Index("finishedAt"), Index("groupId")])
data class DownloadEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val url: String,
    val pageUrl: String,
    val title: String,
    val fileName: String,
    val folder: String = "",
    val kind: MediaKind,
    val transport: Transport,
    val thumbnail: String? = null,
    val platform: String = "",
    val quality: String? = null,
    /** JSON: istek başlıkları. */
    val headers: String = "{}",
    /** JSON: yt-dlp seçenekleri. */
    val options: String = "{}",
    /** Bir videonun altyazıları "sub:<id>" kimliğiyle ona bağlanır. */
    val groupId: String? = null,
    val priority: Int = 0,
    val status: DownloadStatus = DownloadStatus.QUEUED,
    val totalBytes: Long = -1,
    val doneBytes: Long = 0,
    val error: String? = null,
    val errorKind: String? = null,
    val fileUri: String? = null,
    val sha256: String? = null,
    val favorite: Boolean = false,
    @ColumnInfo(defaultValue = "0") val createdAt: Long = System.currentTimeMillis(),
    val finishedAt: Long? = null
)

@Dao
interface DownloadDao {
    @Insert suspend fun insert(items: List<DownloadEntity>): List<Long>

    @Query("SELECT * FROM downloads WHERE status != 'DONE' ORDER BY priority DESC, id") fun observeActive(): Flow<List<DownloadEntity>>
    @Query("SELECT * FROM downloads WHERE status = 'DONE' ORDER BY finishedAt DESC") fun observeDone(): Flow<List<DownloadEntity>>
    @Query("SELECT * FROM downloads WHERE status = 'DONE' ORDER BY finishedAt DESC LIMIT :n") fun observeRecent(n: Int): Flow<List<DownloadEntity>>
    @Query("SELECT COUNT(*) FROM downloads WHERE status = 'QUEUED' AND (transport = 'CONVERT') = :convert") suspend fun queued(convert: Boolean): Int
    @Query("SELECT * FROM downloads WHERE id = :id") suspend fun get(id: Long): DownloadEntity?
    @Query("SELECT * FROM downloads WHERE groupId = :group ORDER BY id") suspend fun group(group: String): List<DownloadEntity>
    @Query("SELECT * FROM downloads WHERE status = 'QUEUED' AND id NOT IN (:running) AND (transport = 'CONVERT') = :convert ORDER BY priority DESC, id LIMIT 1") suspend fun next(running: List<Long>, convert: Boolean): DownloadEntity?
    @Query("SELECT id FROM downloads WHERE status IN ('RUNNING','PROCESSING') AND (transport = 'CONVERT') = :convert") suspend fun runningIds(convert: Boolean): List<Long>

    @Query("UPDATE downloads SET status = :status, error = NULL, errorKind = NULL WHERE id = :id") suspend fun setStatus(id: Long, status: DownloadStatus)
    @Query("UPDATE downloads SET status = :to WHERE status IN (:from)") suspend fun moveAll(from: List<DownloadStatus>, to: DownloadStatus)
    @Query("UPDATE downloads SET status = 'PAUSED' WHERE status IN ('QUEUED','RUNNING','PROCESSING') AND transport != 'CONVERT'") suspend fun pauseDownloads()
    @Query("UPDATE downloads SET status = :to WHERE status IN ('RUNNING','PROCESSING') AND (transport = 'CONVERT') = :convert") suspend fun moveRunning(to: DownloadStatus, convert: Boolean)
    @Query("UPDATE downloads SET doneBytes = :done, totalBytes = :total WHERE id = :id") suspend fun setProgress(id: Long, done: Long, total: Long)
    @Query("UPDATE downloads SET status = 'FAILED', error = :error, errorKind = :kind WHERE id = :id") suspend fun fail(id: Long, error: String, kind: String)
    @Query("UPDATE downloads SET status = 'DONE', fileName = :name, fileUri = :uri, sha256 = :sha, totalBytes = :size, doneBytes = :size, kind = :kind, finishedAt = :at, error = NULL, errorKind = NULL WHERE id = :id")
    suspend fun finish(id: Long, name: String, uri: String, sha: String?, size: Long, kind: MediaKind, at: Long)
    @Query("UPDATE downloads SET favorite = :fav WHERE id = :id") suspend fun setFavorite(id: Long, fav: Boolean)
    @Query("UPDATE downloads SET priority = :p WHERE id = :id") suspend fun setPriority(id: Long, p: Int)
    @Query("DELETE FROM downloads WHERE id IN (:ids)") suspend fun delete(ids: List<Long>)
    @Query("DELETE FROM downloads WHERE status = 'DONE'") suspend fun clearHistory()
}

@Database(entities = [DownloadEntity::class], version = 1, exportSchema = false)
abstract class NovaDatabase : RoomDatabase() {
    abstract fun downloads(): DownloadDao
}
