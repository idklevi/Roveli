package org.koitharu.kotatsu.core.db.migrations

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

class Migration30To31 : Migration(30, 31) {
	override fun migrate(db: SupportSQLiteDatabase) {
		db.execSQL("CREATE TABLE IF NOT EXISTS `reading_achievements` (`event_id` TEXT NOT NULL, `achievement_type` TEXT NOT NULL, `title_id` INTEGER, `title_snapshot` TEXT, `content_type` TEXT NOT NULL, `period_key` TEXT, `progress_percent` INTEGER, `created_at` INTEGER NOT NULL, `expires_at` INTEGER NOT NULL, `delivery_state` TEXT NOT NULL, `delivered_at` INTEGER, PRIMARY KEY(`event_id`))")
		db.execSQL("CREATE INDEX IF NOT EXISTS `index_reading_achievements_created_at` ON `reading_achievements` (`created_at`)")
		db.execSQL("CREATE INDEX IF NOT EXISTS `index_reading_achievements_delivery_state_created_at` ON `reading_achievements` (`delivery_state`, `created_at`)")
	}
}
