package com.nova.downloader.engine

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.MediaStore
import androidx.documentfile.provider.DocumentFile
import com.nova.downloader.core.ErrorKind
import com.nova.downloader.core.Errors
import com.nova.downloader.core.FileTypes
import com.nova.downloader.core.MediaKind
import com.nova.downloader.core.NovaException
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.io.OutputStream
import java.security.MessageDigest
import javax.inject.Inject
import javax.inject.Singleton

data class Published(val uri: String, val name: String, val size: Long, val sha256: String)

/** Biten dosyayı İndirilenler/Zembil altına türüne göre ayırarak ya da kullanıcının seçtiği klasöre doğrudan taşır. */
interface Publisher {
    suspend fun publish(file: File, name: String, kind: MediaKind, folder: String, treeUri: String): Published
    suspend fun delete(uri: String): Boolean
    suspend fun exists(uri: String): Boolean
    /** Dosyaların kaydedildiği klasörde şu an duranlar. [treeUri] boşsa İndirilenler/Zembil; okunamazsa liste boştur. */
    suspend fun stored(treeUri: String): List<Stored> = emptyList()
}

@Singleton
class AndroidPublisher @Inject constructor(@ApplicationContext private val context: Context) : Publisher {
    private val resolver get() = context.contentResolver

    override suspend fun publish(file: File, name: String, kind: MediaKind, folder: String, treeUri: String): Published = withContext(Dispatchers.IO) {
        if ((file.parentFile?.usableSpace ?: Long.MAX_VALUE) < file.length()) throw NovaException(ErrorKind.STORAGE_FULL)
        try {
            if (treeUri.isEmpty()) toDownloads(file, name, listOf(categoryFolder(kind), folder).filter { it.isNotEmpty() }.joinToString("/")) else toTree(file, name, treeUri)
        } catch (e: SecurityException) {
            throw NovaException(ErrorKind.STORAGE, cause = e)
        } catch (e: IllegalArgumentException) {
            throw NovaException(ErrorKind.STORAGE, cause = e)
        } catch (e: IllegalStateException) {
            throw NovaException(ErrorKind.STORAGE, cause = e)
        } catch (e: FileNotFoundException) {
            throw NovaException(ErrorKind.STORAGE, cause = e)
        } catch (e: IOException) {
            throw Errors.from(e)
        }
    }

    private suspend fun toDownloads(file: File, name: String, path: String): Published {
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, FileTypes.mimeOf(name))
            put(MediaStore.MediaColumns.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/${com.nova.downloader.core.Brand.FOLDER}/$path")
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: throw NovaException(ErrorKind.STORAGE)
        try {
            val sha = copy(file, resolver.openOutputStream(uri, "w"))
            resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
            val finalName = resolver.query(uri, arrayOf(MediaStore.MediaColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null } ?: name
            return Published(uri.toString(), finalName, file.length(), sha)
        } catch (e: Throwable) {
            resolver.delete(uri, null, null)
            throw e
        }
    }

    /** Kullanıcı klasörü kendi seçtiyse içinde alt klasör açılmaz; aynı adlı dosyaya sistem numara ekler. */
    private suspend fun toTree(file: File, name: String, treeUri: String): Published {
        val dir = DocumentFile.fromTreeUri(context, Uri.parse(treeUri))?.takeIf { it.canWrite() } ?: throw NovaException(ErrorKind.STORAGE)
        val doc = dir.createFile(FileTypes.mimeOf(name), name) ?: throw NovaException(ErrorKind.STORAGE)
        try {
            val sha = copy(file, resolver.openOutputStream(doc.uri, "w"))
            return Published(doc.uri.toString(), doc.name ?: name, file.length(), sha)
        } catch (e: Throwable) {
            doc.delete()
            throw e
        }
    }

    private suspend fun copy(file: File, target: OutputStream?): String {
        val digest = MessageDigest.getInstance("SHA-256")
        (target ?: throw NovaException(ErrorKind.STORAGE)).use { out ->
            file.inputStream().use { input ->
                val buffer = ByteArray(256 * 1024)
                while (true) {
                    val n = input.read(buffer)
                    if (n < 0) break
                    currentCoroutineContext().ensureActive()
                    digest.update(buffer, 0, n)
                    out.write(buffer, 0, n)
                }
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    override suspend fun delete(uri: String): Boolean = withContext(Dispatchers.IO) {
        val u = Uri.parse(uri)
        runCatching {
            if (u.authority == MediaStore.AUTHORITY) resolver.delete(u, null, null) > 0
            else DocumentFile.fromSingleUri(context, u)?.delete() == true
        }.getOrDefault(false)
    }

    override suspend fun exists(uri: String): Boolean = withContext(Dispatchers.IO) {
        runCatching { resolver.openFileDescriptor(Uri.parse(uri), "r")?.use { true } }.getOrNull() ?: false
    }

    override suspend fun stored(treeUri: String): List<Stored> = withContext(Dispatchers.IO) {
        try {
            if (treeUri.isEmpty()) resolver.query(MediaStore.Downloads.EXTERNAL_CONTENT_URI, arrayOf(MediaStore.MediaColumns.DISPLAY_NAME, MediaStore.MediaColumns.SIZE),
                "${MediaStore.MediaColumns.RELATIVE_PATH} LIKE ?", arrayOf("${Environment.DIRECTORY_DOWNLOADS}/${com.nova.downloader.core.Brand.FOLDER}/%"), null).read()
            else Uri.parse(treeUri).let { tree ->
                // DocumentFile her dosya için ayrı sorgu yapar; kalabalık klasörde saniyeler sürerdi.
                resolver.query(DocumentsContract.buildChildDocumentsUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree)),
                    arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME, DocumentsContract.Document.COLUMN_SIZE), null, null, null).read()
            }
        } catch (e: RuntimeException) { emptyList() }
    }

    /** Boş dosyalar yarım kalmış kayıtlardır; klasörlerin boyutu da çoğunlukla sıfırdır. */
    private fun android.database.Cursor?.read(): List<Stored> = this?.use { c -> buildList { while (c.moveToNext()) { val name = c.getString(0) ?: continue; val size = c.getLong(1); if (size > 0 && '.' in name) add(Stored(name, size)) } } }.orEmpty()

    companion object {
        fun categoryFolder(kind: MediaKind) = when (kind) {
            MediaKind.MOVIE -> "Filmler"
            MediaKind.VIDEO -> "Videolar"
            MediaKind.IMAGE, MediaKind.GALLERY -> "Görseller"
            MediaKind.AUDIO -> "Sesler"
            MediaKind.FILE -> "Diğer"
        }
    }
}
