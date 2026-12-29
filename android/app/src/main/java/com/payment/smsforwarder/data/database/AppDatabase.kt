package com.payment.smsforwarder.data.database

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [PaymentEventEntity::class, FormSubmissionEntity::class],
    version = 3,
    exportSchema = false
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun paymentEventDao(): PaymentEventDao
    abstract fun formSubmissionDao(): FormSubmissionDao

    companion object {
        @Volatile
        private var INSTANCE: AppDatabase? = null

        private val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `form_submissions` (
                        `id` TEXT NOT NULL,
                        `source_name` TEXT NOT NULL,
                        `form_name` TEXT NOT NULL,
                        `sender_name` TEXT NOT NULL,
                        `sender_email` TEXT,
                        `sender_phone` TEXT,
                        `subject` TEXT NOT NULL,
                        `message` TEXT NOT NULL,
                        `fields_json` TEXT NOT NULL,
                        `attachments_json` TEXT NOT NULL DEFAULT '[]',
                        `source_url` TEXT,
                        `status` TEXT NOT NULL,
                        `is_read` INTEGER NOT NULL,
                        `is_starred` INTEGER NOT NULL,
                        `notes` TEXT,
                        `received_at_iso` TEXT NOT NULL,
                        `created_at_ms` INTEGER NOT NULL,
                        `updated_at_ms` INTEGER NOT NULL,
                        PRIMARY KEY(`id`)
                    )
                    """.trimIndent()
                )
            }
        }

        private val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "ALTER TABLE `form_submissions` ADD COLUMN `attachments_json` TEXT NOT NULL DEFAULT '[]'"
                )
            }
        }

        fun getInstance(context: Context): AppDatabase {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: Room.databaseBuilder(
                    context.applicationContext,
                    AppDatabase::class.java,
                    "sms_gateway.db"
                )
                    .addMigrations(MIGRATION_1_2, MIGRATION_2_3)
                    .fallbackToDestructiveMigration()
                    .build()
                    .also { INSTANCE = it }
            }
        }
    }
}
