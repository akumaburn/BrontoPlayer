package com.aemake.brontoplayer.data.db

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [BookEntity::class, ChapterEntity::class, BookmarkEntity::class],
    version = 1,
    exportSchema = true,
)
abstract class BrontoDatabase : RoomDatabase() {
    abstract fun bookDao(): BookDao
    abstract fun chapterDao(): ChapterDao
    abstract fun bookmarkDao(): BookmarkDao

    companion object {
        @Volatile
        private var instance: BrontoDatabase? = null

        fun get(context: Context): BrontoDatabase = instance ?: synchronized(this) {
            instance ?: Room.databaseBuilder(
                context.applicationContext,
                BrontoDatabase::class.java,
                "bronto.db",
            )
                // Write-Ahead Logging keeps the UI's observing reads from blocking the playback
                // service's progress writes. Its downside is durability: Android runs WAL with
                // `synchronous = NORMAL`, which only fsyncs the WAL at checkpoint time -- so a
                // resume position committed seconds before a battery-death / hard power-off can
                // silently roll back (SQLite: a NORMAL/WAL commit "might roll back following a
                // power loss or hard reset"). Forcing `synchronous = FULL` fsyncs every commit, so
                // the last saved position survives power loss. The extra fsync per ~5s write is
                // negligible for this app's tiny write volume.
                .setJournalMode(RoomDatabase.JournalMode.WRITE_AHEAD_LOGGING)
                .addCallback(object : RoomDatabase.Callback() {
                    override fun onOpen(db: SupportSQLiteDatabase) {
                        super.onOpen(db)
                        db.execSQL("PRAGMA synchronous = FULL")
                    }
                })
                // No destructive fallback: this database is the only copy of the user's progress and
                // bookmarks, so a schema change must ship with a Migration.
                .build()
                .also { instance = it }
        }
    }
}
