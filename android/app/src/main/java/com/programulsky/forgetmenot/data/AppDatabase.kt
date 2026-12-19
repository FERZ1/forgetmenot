package com.programulsky.forgetmenot.data

import android.content.Context
import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.Upsert
import com.programulsky.forgetmenot.domain.Item
import com.programulsky.forgetmenot.domain.Priority
import com.programulsky.forgetmenot.domain.Status
import kotlinx.coroutines.flow.Flow
import java.time.Instant

/**
 * Запись на телефоне. Время — миллисекунды UTC, как и на сервере (timestamptz).
 * Категории, теги, чек-лист и вложения — в отдельной базе (data/ContentDatabase.kt):
 * эта таблица с первого этапа не меняется.
 *
 * [rev] и [dirty] понадобятся синхронизации на этапе 2: ревизия сервера и
 * признак «изменено здесь и ещё не отправлено». Поля заведены сразу, чтобы не
 * переписывать таблицу ради них потом.
 */
@Entity(tableName = "items")
data class ItemEntity(
    @PrimaryKey val id: String,
    val title: String,
    val body: String,
    val deadlineAt: Long?,
    val status: String,
    val priority: String,
    /** Смещения напоминаний в минутах через запятую: "60,15,0". */
    val reminders: String,
    val createdAt: Long,
    val updatedAt: Long,
    val completedAt: Long?,
    val deletedAt: Long?,
    /** Повтор звонка после «отложить»; только на этом устройстве. */
    val snoozeAt: Long?,
    @ColumnInfo(defaultValue = "0") val rev: Long = 0,
    @ColumnInfo(defaultValue = "1") val dirty: Boolean = true,
)

@Dao
interface ItemDao {
    @Query("SELECT * FROM items")
    fun observeAll(): Flow<List<ItemEntity>>

    @Query("SELECT * FROM items WHERE id = :id")
    suspend fun get(id: String): ItemEntity?

    /** Всё, что может зазвонить: открытые задачи со сроком или с отложенным повтором. */
    @Query(
        "SELECT * FROM items WHERE deletedAt IS NULL AND status IN ('planned', 'active') " +
            "AND (deadlineAt IS NOT NULL OR snoozeAt IS NOT NULL)",
    )
    suspend fun schedulable(): List<ItemEntity>

    @Upsert
    suspend fun upsert(item: ItemEntity)

    @Query("DELETE FROM items WHERE id = :id")
    suspend fun delete(id: String)

    @Query("DELETE FROM items WHERE deletedAt IS NOT NULL AND deletedAt < :before")
    suspend fun purgeTrash(before: Long): Int

    @Query("SELECT id FROM items WHERE deletedAt IS NOT NULL")
    suspend fun trashIds(): List<String>

    @Query("SELECT id FROM items")
    suspend fun ids(): List<String>

    // ---------------------------------------------------- синхронизация (этап 2)

    /** Изменённое здесь и ещё не отправленное, старое — первым. */
    @Query("SELECT * FROM items WHERE dirty = 1 ORDER BY updatedAt LIMIT :limit")
    suspend fun dirty(limit: Int): List<ItemEntity>

    @Query("SELECT COUNT(*) FROM items WHERE dirty = 1")
    fun observeDirtyCount(): Flow<Int>

    /** Сервер принял правку. Если запись успели поменять ещё раз, она остаётся неотправленной. */
    @Query("UPDATE items SET rev = :rev, dirty = 0 WHERE id = :id AND updatedAt = :updatedAt")
    suspend fun markSynced(id: String, rev: Long, updatedAt: Long): Int

    @Query("UPDATE items SET rev = :rev WHERE id = :id")
    suspend fun setRev(id: String, rev: Long)

    /** После сброса сервера: всё своё — заново на выгрузку. */
    @Query("UPDATE items SET dirty = 1, rev = 0")
    suspend fun markAllForUpload()
}

@Database(entities = [ItemEntity::class], version = 1, exportSchema = true)
abstract class AppDatabase : RoomDatabase() {
    abstract fun items(): ItemDao

    companion object {
        fun create(context: Context): AppDatabase =
            Room.databaseBuilder(context, AppDatabase::class.java, "forgetmenot.db").build()
    }
}

fun ItemEntity.toDomain(): Item = Item(
    id = id,
    title = title,
    body = body,
    deadlineAt = deadlineAt?.let(Instant::ofEpochMilli),
    status = Status.fromWire(status),
    priority = Priority.fromWire(priority),
    reminders = parseReminders(reminders),
    createdAt = Instant.ofEpochMilli(createdAt),
    updatedAt = Instant.ofEpochMilli(updatedAt),
    completedAt = completedAt?.let(Instant::ofEpochMilli),
    deletedAt = deletedAt?.let(Instant::ofEpochMilli),
    snoozeAt = snoozeAt?.let(Instant::ofEpochMilli),
)

fun Item.toEntity(rev: Long, dirty: Boolean): ItemEntity = ItemEntity(
    id = id,
    title = title,
    body = body,
    deadlineAt = deadlineAt?.toEpochMilli(),
    status = status.wire,
    priority = priority.wire,
    reminders = reminders.joinToString(","),
    createdAt = createdAt.toEpochMilli(),
    updatedAt = updatedAt.toEpochMilli(),
    completedAt = completedAt?.toEpochMilli(),
    deletedAt = deletedAt?.toEpochMilli(),
    snoozeAt = snoozeAt?.toEpochMilli(),
    rev = rev,
    dirty = dirty,
)

fun parseReminders(value: String): List<Int> =
    value.split(',').mapNotNull { it.trim().toIntOrNull() }
