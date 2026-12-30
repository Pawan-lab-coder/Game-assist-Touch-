package com.example.data

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.TypeConverters
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

// [BLOCK: DATA_PERSISTENCE_ROOM_DB]
@Database(
    entities = [
        PresetEntity::class,
        OverlayTriggerEntity::class,
        SimulationSequenceEntity::class,
        GestureStepEntity::class
    ],
    version = 5,
    exportSchema = false
)
@TypeConverters(Converters::class)
abstract class GameAssistDatabase : RoomDatabase() {

    abstract fun gameAssistDao(): GameAssistDao

    companion object {
        private const val DB_NAME = "game_assist_touch.db"

        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "ALTER TABLE presets ADD COLUMN autoMinimizeToEdge INTEGER NOT NULL DEFAULT 1"
                )
                db.execSQL(
                    "ALTER TABLE overlay_triggers ADD COLUMN allowTapThrough INTEGER NOT NULL DEFAULT 0"
                )
                db.execSQL(
                    "ALTER TABLE overlay_triggers ADD COLUMN holdToRelease INTEGER NOT NULL DEFAULT 0"
                )
                db.execSQL(
                    "ALTER TABLE overlay_triggers ADD COLUMN triggerSource TEXT NOT NULL DEFAULT 'TOUCH'"
                )
                db.execSQL(
                    "ALTER TABLE overlay_triggers ADD COLUMN volumeKeyBinding TEXT NOT NULL DEFAULT 'NONE'"
                )
                db.execSQL(
                    "ALTER TABLE overlay_triggers ADD COLUMN consumeVolumeKey INTEGER NOT NULL DEFAULT 0"
                )
                db.execSQL(
                    "ALTER TABLE gesture_steps ADD COLUMN executeOnRelease INTEGER NOT NULL DEFAULT 0"
                )
            }
        }

        val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "ALTER TABLE gesture_steps ADD COLUMN holdAtEndUntilRelease INTEGER NOT NULL DEFAULT 0"
                )
            }
        }

        val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "ALTER TABLE gesture_steps ADD COLUMN holdUntilRelease INTEGER NOT NULL DEFAULT 0"
                )
                db.execSQL(
                    "ALTER TABLE presets ADD COLUMN recordedWidthPx INTEGER NOT NULL DEFAULT 0"
                )
                db.execSQL(
                    "ALTER TABLE presets ADD COLUMN recordedHeightPx INTEGER NOT NULL DEFAULT 0"
                )
            }
        }

        val MIGRATION_4_5 = object : Migration(4, 5) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "ALTER TABLE presets ADD COLUMN showConnections INTEGER NOT NULL DEFAULT 0"
                )
                db.execSQL(
                    "ALTER TABLE overlay_triggers ADD COLUMN triggerUuid TEXT NOT NULL DEFAULT ''"
                )
                db.execSQL(
                    "ALTER TABLE overlay_triggers ADD COLUMN touchPolicy TEXT NOT NULL DEFAULT 'PASS_THROUGH'"
                )
                db.execSQL(
                    "ALTER TABLE overlay_triggers ADD COLUMN releaseMode TEXT NOT NULL DEFAULT 'NONE'"
                )
                db.execSQL(
                    "ALTER TABLE overlay_triggers ADD COLUMN releaseDelayMs INTEGER NOT NULL DEFAULT 0"
                )
                db.execSQL(
                    "ALTER TABLE overlay_triggers ADD COLUMN debounceMs INTEGER NOT NULL DEFAULT 50"
                )
                db.execSQL(
                    "ALTER TABLE overlay_triggers ADD COLUMN dispatchMode TEXT NOT NULL DEFAULT 'AUTO'"
                )
                db.execSQL(
                    "ALTER TABLE overlay_triggers ADD COLUMN pressActionJson TEXT"
                )
                db.execSQL(
                    "ALTER TABLE overlay_triggers ADD COLUMN releaseActionJson TEXT"
                )
            }
        }

        @Volatile
        private var INSTANCE: GameAssistDatabase? = null

        fun getInstance(context: Context): GameAssistDatabase {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: Room.databaseBuilder(
                    context.applicationContext,
                    GameAssistDatabase::class.java,
                    DB_NAME
                )
                    .addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5)
                    .fallbackToDestructiveMigration(dropAllTables = true)
                    .build()
                    .also { INSTANCE = it }
            }
        }
    }
}
