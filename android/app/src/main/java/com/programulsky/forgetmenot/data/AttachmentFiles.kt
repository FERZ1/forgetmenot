package com.programulsky.forgetmenot.data

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import com.programulsky.forgetmenot.domain.ContentRules
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest

/** Почему файл не прикрепился. */
enum class AttachProblem { NO_ITEM, TOO_MANY, TOO_LARGE, EMPTY, UNREADABLE }

class AttachException(val problem: AttachProblem) : Exception(problem.name)

/** Файл, скопированный к себе: размер и sha256 — для сверки на сервере. */
data class ImportedFile(val size: Long, val sha256: String, val name: String, val mime: String)

/**
 * Файлы вложений на телефоне — в личной папке приложения (files/attachments,
 * имя файла — id вложения). Чужим приложениям она не видна; открыть файл
 * в другом приложении можно только через копию (см. [shareable]).
 */
class AttachmentFiles(private val context: Context) {
    private val dir: File
        get() = File(context.filesDir, "attachments").also { it.mkdirs() }

    /** Где лежит файл вложения. null — id не похож на id (из чужих данных путь не строится). */
    fun file(id: String): File? = if (SAFE_ID.matches(id)) File(dir, id) else null

    fun has(id: String): Boolean = file(id)?.isFile == true

    /** Скопировать файл, выбранный человеком, — размер и sha256 считаются по дороге. */
    fun importUri(id: String, uri: Uri): ImportedFile {
        val resolver = context.contentResolver
        var name = "file"
        var declared = -1L
        try {
            resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    val n = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (n >= 0 && !c.isNull(n)) name = c.getString(n)
                    val s = c.getColumnIndex(OpenableColumns.SIZE)
                    if (s >= 0 && !c.isNull(s)) declared = c.getLong(s)
                }
            }
        } catch (e: RuntimeException) {
            // Имя и размер — только подсказка; файл всё равно читается целиком ниже.
        }
        if (declared > ContentRules.MAX_ATTACHMENT_BYTES) throw AttachException(AttachProblem.TOO_LARGE)
        val target = file(id) ?: throw AttachException(AttachProblem.UNREADABLE)
        val input = try {
            resolver.openInputStream(uri)
        } catch (e: Exception) {
            null
        } ?: throw AttachException(AttachProblem.UNREADABLE)
        val (size, sha256) = try {
            input.use { copyChecked(it, target) }
        } catch (e: IOException) {
            throw AttachException(AttachProblem.UNREADABLE)
        } catch (e: SecurityException) {
            throw AttachException(AttachProblem.UNREADABLE)
        }
        if (size == 0L) {
            target.delete()
            throw AttachException(AttachProblem.EMPTY)
        }
        val clean = ContentRules.cleanFileName(name)
        val type = try {
            resolver.getType(uri)
        } catch (e: RuntimeException) {
            null
        }
        val mime = ContentRules.cleanMime(type?.takeIf { it != "application/octet-stream" } ?: ContentRules.mimeFor(clean))
        return ImportedFile(size, sha256, clean, mime)
    }

    /** Записать скачанный файл. false — содержимое не совпало с описанием (испортилось по дороге). */
    fun save(id: String, input: InputStream, expectedSha256: String): Boolean {
        val target = file(id) ?: return false
        val part = File(dir, "$id.part")
        val (_, sha256) = try {
            copyChecked(input, part)
        } catch (e: AttachException) {
            return false
        }
        if (expectedSha256.isNotEmpty() && sha256 != expectedSha256) {
            part.delete()
            return false
        }
        if (!part.renameTo(target)) {
            part.delete()
            throw IOException("файл не сохранился")
        }
        return true
    }

    fun remove(id: String) {
        file(id)?.delete()
        if (SAFE_ID.matches(id)) File(openDir, id).deleteRecursively()
    }

    /** Убрать файлы, на которые больше не ссылается ни одна запись. Возвращает, сколько убрано. */
    fun retain(keep: Set<String>): Int {
        var removed = 0
        for (f in dir.listFiles().orEmpty()) {
            if (f.name !in keep && f.delete()) removed++
        }
        for (f in openDir.listFiles().orEmpty()) {
            if (f.name !in keep) f.deleteRecursively()
        }
        return removed
    }

    /**
     * Копия под настоящим именем — чтобы открыть файл в другом приложении
     * (files/attachments чужим не видна). Лежит во временной папке приложения.
     */
    fun shareable(id: String, name: String): File? {
        val source = file(id)?.takeIf { it.isFile } ?: return null
        val folder = File(openDir, id).also { it.mkdirs() }
        val safe = ContentRules.cleanFileName(name).let { if (it == "." || it == "..") "file" else it }
        val target = File(folder, safe)
        if (!target.isFile || target.length() != source.length()) source.copyTo(target, overwrite = true)
        return target
    }

    private val openDir: File
        get() = File(context.cacheDir, OPEN_DIR)

    /** Скопировать с подсчётом размера и sha256; больше 25 МБ — отказ. Пишет через «.part». */
    private fun copyChecked(input: InputStream, target: File): Pair<Long, String> {
        val part = if (target.name.endsWith(".part")) target else File(target.parentFile, "${target.name}.part")
        val digest = MessageDigest.getInstance("SHA-256")
        var size = 0L
        try {
            FileOutputStream(part).use { out ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    val n = input.read(buffer)
                    if (n < 0) break
                    size += n
                    if (size > ContentRules.MAX_ATTACHMENT_BYTES) throw AttachException(AttachProblem.TOO_LARGE)
                    digest.update(buffer, 0, n)
                    out.write(buffer, 0, n)
                }
                out.fd.sync()
            }
        } catch (e: Exception) {
            part.delete()
            throw e
        }
        if (part != target && !part.renameTo(target)) {
            part.delete()
            throw IOException("файл не сохранился")
        }
        return size to hex(digest.digest())
    }

    companion object {
        /** Папка копий для открытия в других приложениях — её же отдаёт FileProvider (res/xml/file_paths.xml). */
        const val OPEN_DIR = "open"

        private val SAFE_ID = Regex("^[0-9A-Za-z-]{1,64}$")

        fun hex(bytes: ByteArray): String = bytes.joinToString("") { ((it.toInt() and 0xff) + 0x100).toString(16).substring(1) }
    }
}
