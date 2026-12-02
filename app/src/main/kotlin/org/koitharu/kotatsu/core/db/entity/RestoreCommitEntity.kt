package org.koitharu.kotatsu.core.db.entity

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query

@Entity(tableName = "restore_commits")
data class RestoreCommitEntity(@PrimaryKey val operationId: String, val committedAt: Long)

@Dao
interface RestoreCommitDao {
	@Insert(onConflict = OnConflictStrategy.ABORT)
	suspend fun insert(entry: RestoreCommitEntity)

	@Query("SELECT * FROM restore_commits WHERE operationId = :operationId")
	suspend fun find(operationId: String): RestoreCommitEntity?

	@Query("DELETE FROM restore_commits WHERE operationId = :operationId")
	suspend fun delete(operationId: String)
}
