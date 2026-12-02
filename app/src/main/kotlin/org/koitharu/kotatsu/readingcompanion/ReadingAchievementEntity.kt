package org.koitharu.kotatsu.readingcompanion

import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query

@Entity(
	tableName = "reading_achievements",
	indices = [
		Index(value = ["created_at"], name = "index_reading_achievements_created_at"),
		Index(value = ["delivery_state", "created_at"], name = "index_reading_achievements_delivery_state_created_at"),
	],
)
data class ReadingAchievementEntity(
	@PrimaryKey @ColumnInfo(name = "event_id") val eventId: String,
	@ColumnInfo(name = "achievement_type") val type: String,
	@ColumnInfo(name = "title_id") val titleId: Long?,
	@ColumnInfo(name = "title_snapshot") val title: String?,
	@ColumnInfo(name = "content_type") val contentType: String,
	@ColumnInfo(name = "period_key") val periodKey: String?,
	@ColumnInfo(name = "progress_percent") val progressPercent: Int?,
	@ColumnInfo(name = "created_at") val createdAt: Long,
	@ColumnInfo(name = "expires_at") val expiresAt: Long,
	@ColumnInfo(name = "delivery_state") val deliveryState: String = PENDING,
	@ColumnInfo(name = "delivered_at") val deliveredAt: Long? = null,
) {
	companion object {
		const val PENDING = "PENDING"
		const val DELIVERED = "DELIVERED"
	}
}

@Dao
interface ReadingAchievementDao {
	@Insert(onConflict = OnConflictStrategy.IGNORE)
	suspend fun insertIfNew(event: ReadingAchievementEntity): Long

	@Query("SELECT * FROM reading_achievements WHERE delivery_state = 'PENDING' AND expires_at >= :now AND created_at >= :cutoff ORDER BY CASE achievement_type WHEN 'BOOK_COMPLETED' THEN 100 WHEN 'DAILY_GOAL' THEN 90 WHEN 'WEEKLY_GOAL' THEN 90 WHEN 'MONTHLY_GOAL' THEN 90 WHEN 'STREAK' THEN 80 ELSE 60 END DESC, created_at ASC LIMIT :limit")
	suspend fun pending(now: Long, cutoff: Long, limit: Int = 1_000): List<ReadingAchievementEntity>

	@Query("UPDATE reading_achievements SET delivery_state = 'DELIVERED', delivered_at = :now WHERE event_id = :eventId AND delivery_state = 'PENDING'")
	suspend fun markDelivered(eventId: String, now: Long): Int

	@Query("SELECT COUNT(*) FROM reading_achievements WHERE achievement_type = 'BOOK_COMPLETED' AND created_at >= :from AND created_at < :until AND (:contentType = 'ALL' OR (:contentType = 'EPUB' AND content_type = 'EPUB') OR (:contentType = 'MANGA' AND content_type != 'EPUB'))")
	suspend fun countCompletions(from: Long, until: Long, contentType: String): Int

	@Query("SELECT COUNT(*) FROM reading_achievements WHERE event_id = :eventId")
	suspend fun contains(eventId: String): Int

	@Query("SELECT * FROM reading_achievements WHERE event_id = :eventId")
	suspend fun find(eventId: String): ReadingAchievementEntity?

	@Query("SELECT * FROM reading_achievements WHERE created_at >= :from AND created_at < :until ORDER BY created_at")
	suspend fun findInPeriod(from: Long, until: Long): List<ReadingAchievementEntity>
}
