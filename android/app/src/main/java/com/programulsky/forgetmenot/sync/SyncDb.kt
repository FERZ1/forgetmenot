package com.programulsky.forgetmenot.sync

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

/**
 * Служебные данные синхронизации — отдельной базой, рядом с базой задач.
 * Так основную базу не пришлось менять: таблица задач с первого этапа уже
 * умеет главное (ревизия сервера и признак «изменено здесь»), а всё остальное
 * живёт здесь и создаётся с нуля, без миграций.
 */

/** Запись в том виде, в каком сервер прислал её последний раз — база для слияния правок. */
@Entity(tableName = "bases")
data class BaseEntity(
    @PrimaryKey val id: String,
    val json: String,
)

/** Конфликт: запись поменяли и здесь, и на другом устройстве. serverJson пуст — её там удалили навсегда. */
@Entity(tableName = "conflicts")
data class ConflictEntity(
    @PrimaryKey val id: String,
    val serverJson: String?,
    val detail: String?,
    val at: Long,
)

/** Удаление навсегда, ещё не отправленное на сервер. */
@Entity(tableName = "deletions")
data class DeletionEntity(
    @PrimaryKey val id: String,
    val baseRev: Long,
    val at: Long,
)

/** Реакция на звонок, ещё не отправленная на сервер. */
@Entity(tableName = "acks")
data class AckEntity(
    @PrimaryKey(autoGenerate = true) val seq: Long = 0,
    val itemId: String,
    val fireAt: Long,
    val offsetMin: Int,
    val action: String,
    val snoozeUntil: Long?,
    val actedAt: Long,
)

@Dao
interface SyncDao {
    @Query("SELECT * FROM bases WHERE id = :id")
    suspend fun base(id: String): BaseEntity?

    @Query("SELECT * FROM bases")
    suspend fun bases(): List<BaseEntity>

    @Upsert
    suspend fun putBase(base: BaseEntity)

    @Query("DELETE FROM bases WHERE id = :id")
    suspend fun deleteBase(id: String)

    @Query("DELETE FROM bases")
    suspend fun clearBases()

    @Query("SELECT * FROM conflicts ORDER BY at")
    fun observeConflicts(): Flow<List<ConflictEntity>>

    @Query("SELECT * FROM conflicts WHERE id = :id")
    suspend fun conflict(id: String): ConflictEntity?

    @Query("SELECT id FROM conflicts")
    suspend fun conflictIds(): List<String>

    @Upsert
    suspend fun putConflict(conflict: ConflictEntity)

    @Query("DELETE FROM conflicts WHERE id = :id")
    suspend fun deleteConflict(id: String)

    @Query("DELETE FROM conflicts")
    suspend fun clearConflicts()

    @Query("SELECT * FROM deletions ORDER BY at LIMIT :limit")
    suspend fun deletions(limit: Int): List<DeletionEntity>

    @Query("SELECT id FROM deletions")
    suspend fun deletionIds(): List<String>

    @Upsert
    suspend fun putDeletion(deletion: DeletionEntity)

    @Query("DELETE FROM deletions WHERE id = :id")
    suspend fun deleteDeletion(id: String)

    @Query("SELECT COUNT(*) FROM deletions")
    fun observeDeletionCount(): Flow<Int>

    @Query("DELETE FROM deletions")
    suspend fun clearDeletions()

    @Insert
    suspend fun addAck(ack: AckEntity)

    @Query("SELECT * FROM acks ORDER BY seq LIMIT :limit")
    suspend fun acks(limit: Int): List<AckEntity>

    @Query("DELETE FROM acks WHERE seq <= :seq")
    suspend fun deleteAcksUpTo(seq: Long)

    @Query("DELETE FROM acks")
    suspend fun clearAcks()
}

@Database(
    entities = [BaseEntity::class, ConflictEntity::class, DeletionEntity::class, AckEntity::class],
    version = 1,
    exportSchema = true,
)
abstract class SyncDatabase : RoomDatabase() {
    abstract fun sync(): SyncDao

    companion object {
        fun create(context: Context): SyncDatabase =
            Room.databaseBuilder(context, SyncDatabase::class.java, "sync.db").build()
    }
}
