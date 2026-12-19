package com.programulsky.forgetmenot.data

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

/**
 * Содержимое этапа 4 — отдельной базой рядом с базой задач, как и служебные
 * данные синхронизации. Таблица задач с первого этапа не меняется, а значит,
 * обновление приложения не зависит от миграции: эта база просто создаётся
 * с нуля при первом запуске новой версии.
 */

/** Категории, теги, чек-лист и вложения одной записи — текстом JSON (data/ContentCodec.kt). */
@Entity(tableName = "content")
data class ContentEntity(
    @PrimaryKey val id: String,
    val json: String,
)

/**
 * Категория. [dirty] — изменена здесь и ещё не отправлена; [known] — сервер её
 * уже видел (удалять на сервере есть что, а пропажа из списка сервера значит,
 * что её удалили на другом устройстве).
 */
@Entity(tableName = "categories")
data class CategoryEntity(
    @PrimaryKey val id: String,
    val name: String,
    val color: String,
    val position: Int,
    val dirty: Boolean,
    val known: Boolean,
)

/** Удаление категории, ещё не отправленное на сервер. */
@Entity(tableName = "category_deletions")
data class CategoryDeletionEntity(
    @PrimaryKey val id: String,
    val at: Long,
)

/** Файл вложения на телефоне: [state] — "upload" (ждёт загрузки на сервер) или "local" (копия есть). */
@Entity(tableName = "files")
data class FileEntity(
    @PrimaryKey val id: String,
    val itemId: String,
    val state: String,
) {
    companion object {
        const val UPLOAD = "upload"
        const val LOCAL = "local"
    }
}

@Dao
interface ContentDao {
    @Query("SELECT * FROM content")
    fun observeAll(): Flow<List<ContentEntity>>

    @Query("SELECT * FROM content")
    suspend fun all(): List<ContentEntity>

    @Query("SELECT * FROM content WHERE id = :id")
    suspend fun get(id: String): ContentEntity?

    @Upsert
    suspend fun put(content: ContentEntity)

    @Query("DELETE FROM content WHERE id = :id")
    suspend fun delete(id: String)

    // -------------------------------------------------------------- категории

    @Query("SELECT * FROM categories ORDER BY position, name")
    fun observeCategories(): Flow<List<CategoryEntity>>

    @Query("SELECT * FROM categories ORDER BY position, name")
    suspend fun categories(): List<CategoryEntity>

    @Query("SELECT * FROM categories WHERE id = :id")
    suspend fun category(id: String): CategoryEntity?

    @Upsert
    suspend fun putCategory(category: CategoryEntity)

    @Query("DELETE FROM categories WHERE id = :id")
    suspend fun deleteCategory(id: String)

    /** Сервер принял правку категории. Если её успели поменять ещё раз, она остаётся неотправленной. */
    @Query(
        "UPDATE categories SET known = 1, dirty = CASE WHEN name = :name AND color = :color AND position = :position " +
            "THEN 0 ELSE dirty END WHERE id = :id",
    )
    suspend fun markCategorySynced(id: String, name: String, color: String, position: Int)

    @Query("UPDATE categories SET dirty = 1, known = 0")
    suspend fun markAllCategoriesForUpload()

    @Query("SELECT * FROM category_deletions ORDER BY at")
    suspend fun categoryDeletions(): List<CategoryDeletionEntity>

    @Upsert
    suspend fun putCategoryDeletion(deletion: CategoryDeletionEntity)

    @Query("DELETE FROM category_deletions WHERE id = :id")
    suspend fun deleteCategoryDeletion(id: String)

    @Query("DELETE FROM category_deletions")
    suspend fun clearCategoryDeletions()

    @Query("SELECT COUNT(*) FROM categories WHERE dirty = 1")
    fun observeDirtyCategories(): Flow<Int>

    // ----------------------------------------------------------------- файлы

    @Query("SELECT * FROM files")
    fun observeFiles(): Flow<List<FileEntity>>

    @Query("SELECT * FROM files")
    suspend fun files(): List<FileEntity>

    @Query("SELECT * FROM files WHERE state = 'upload'")
    suspend fun pendingUploads(): List<FileEntity>

    @Query("SELECT * FROM files WHERE id = :id")
    suspend fun file(id: String): FileEntity?

    @Upsert
    suspend fun putFile(file: FileEntity)

    @Query("DELETE FROM files WHERE id = :id")
    suspend fun deleteFile(id: String)

    @Query("UPDATE files SET itemId = :to WHERE itemId = :from")
    suspend fun moveFiles(from: String, to: String)
}

@Database(
    entities = [ContentEntity::class, CategoryEntity::class, CategoryDeletionEntity::class, FileEntity::class],
    version = 1,
    exportSchema = true,
)
abstract class ContentDatabase : RoomDatabase() {
    abstract fun content(): ContentDao

    companion object {
        fun create(context: Context): ContentDatabase =
            Room.databaseBuilder(context, ContentDatabase::class.java, "content.db").build()
    }
}
