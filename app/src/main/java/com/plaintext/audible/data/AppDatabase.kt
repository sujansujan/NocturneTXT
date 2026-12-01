package com.plaintext.audible.data

import android.content.Context
import androidx.room.*
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import kotlinx.coroutines.flow.Flow

@Dao
interface TrackerDao {
    @Query("SELECT * FROM tracked_items ORDER BY type, queryValue ASC")
    fun observeTrackedItems(): Flow<List<TrackedItemEntity>>

    @Query("SELECT * FROM tracked_items")
    suspend fun getAllTrackedItems(): List<TrackedItemEntity>

    @Query(
        "SELECT * FROM tracked_items WHERE type = :type AND LOWER(TRIM(queryValue)) = LOWER(TRIM(:queryValue)) LIMIT 1"
    )
    suspend fun findTrackedItem(type: TrackType, queryValue: String): TrackedItemEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertTrackedItem(item: TrackedItemEntity): Long

    @Delete
    suspend fun deleteTrackedItem(item: TrackedItemEntity)

    @Query("DELETE FROM tracked_items WHERE id = :id")
    suspend fun deleteTrackedItemById(id: Long)

    @Query("DELETE FROM tracked_items")
    suspend fun clearAllTrackedItems()

    @Query("UPDATE tracked_items SET lastReadSequence = :seq WHERE id = :id")
    suspend fun updateSeriesReadSequence(id: Long, seq: Int)

    @Query("UPDATE tracked_items SET thumbnailUrl = :url WHERE id = :id")
    suspend fun updateTrackedItemThumbnail(id: Long, url: String)

    @Query("UPDATE tracked_items SET queryValue = :queryValue, externalId = :extId, thumbnailUrl = :url WHERE id = :id")
    suspend fun updateTrackedItemDetails(id: Long, queryValue: String, extId: String?, url: String)

    @Query("SELECT * FROM dnd_rules ORDER BY createdAt DESC")
    fun observeDndRules(): Flow<List<DndRuleEntity>>

    @Query("SELECT * FROM dnd_rules")
    suspend fun getAllDndRules(): List<DndRuleEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertDndRule(rule: DndRuleEntity)

    @Delete
    suspend fun deleteDndRule(rule: DndRuleEntity)

    @Query("DELETE FROM dnd_rules")
    suspend fun clearAllDndRules()

    @Query("SELECT * FROM releases ORDER BY releaseDateIso ASC, title ASC")
    fun observeReleases(): Flow<List<ReleaseEntity>>

    @Query("SELECT * FROM releases")
    suspend fun getAllReleases(): List<ReleaseEntity>

    @Query("SELECT * FROM releases WHERE LOWER(asin) = LOWER(:asin) LIMIT 1")
    suspend fun findReleaseByAsin(asin: String): ReleaseEntity?

    @Query("DELETE FROM releases")
    suspend fun clearAllReleases()

    @Query("DELETE FROM releases WHERE lastSyncedEpochMs < :syncTimestampMs")
    suspend fun deleteReleasesSyncedBefore(syncTimestampMs: Long)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertReleases(releases: List<ReleaseEntity>)

    @Transaction
    suspend fun replaceSyncedReleases(releases: List<ReleaseEntity>, syncTimestampMs: Long) {
        if (releases.isEmpty()) {
            clearAllReleases()
        } else {
            upsertReleases(releases)
            deleteReleasesSyncedBefore(syncTimestampMs)
        }
    }

    @Query("DELETE FROM releases WHERE LOWER(asin) = LOWER(:asin)")
    suspend fun deleteReleaseByAsin(asin: String)

    @Query("DELETE FROM releases WHERE LOWER(seriesTitle) = LOWER(:seriesKey) OR LOWER(seriesAsin) = LOWER(:seriesKey)")
    suspend fun deleteReleasesBySeries(seriesKey: String)

    @Query(
        "UPDATE releases SET isNewDiscovery = 0, narratorJustAnnounced = 0, previousReleaseDateIso = '' " +
            "WHERE isNewDiscovery = 1 OR narratorJustAnnounced = 1 OR previousReleaseDateIso != ''"
    )
    suspend fun clearNewDiscoveryFlags()

    @Query("UPDATE releases SET notifiedSevenDay = :sevenDay, notifiedReleaseDay = :releaseDay WHERE asin = :asin")
    suspend fun updateNotificationFlags(asin: String, sevenDay: Boolean, releaseDay: Boolean)

    @Query("UPDATE releases SET abbAvailable = :available, abbPostUrl = :postUrl, abbMagnetUri = :magnetUri WHERE asin = :asin")
    suspend fun updateAbbAvailability(asin: String, available: Boolean, postUrl: String, magnetUri: String)

    @Query("UPDATE releases SET notifiedAbbAvailable = :notified WHERE asin = :asin")
    suspend fun updateAbbNotifiedFlag(asin: String, notified: Boolean)

    @Query("UPDATE releases SET notifiedDateShift = :notified WHERE asin = :asin")
    suspend fun updateDateShiftNotified(asin: String, notified: Boolean)

    @Query("UPDATE releases SET notifiedNarratorAnnounced = :notified WHERE asin = :asin")
    suspend fun updateNarratorNotified(asin: String, notified: Boolean)

    @Query("SELECT * FROM read_books ORDER BY readAtEpochMs DESC")
    fun observeReadBooks(): Flow<List<ReadBookEntity>>

    @Query("SELECT * FROM read_books ORDER BY readAtEpochMs DESC")
    suspend fun getAllReadBooks(): List<ReadBookEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertReadBook(book: ReadBookEntity)

    @Query("DELETE FROM read_books WHERE asin = :asin")
    suspend fun deleteReadBookByAsin(asin: String)

    @Query("DELETE FROM read_books WHERE groupKey = :groupKey AND groupKey != ''")
    suspend fun deleteReadBookByGroupKey(groupKey: String)

    @Query("DELETE FROM read_books")
    suspend fun clearAllReadBooks()

    @Query("SELECT * FROM pinned_releases ORDER BY createdAt DESC")
    fun observePinnedReleases(): Flow<List<PinnedReleaseEntity>>

    @Query("SELECT * FROM pinned_releases")
    suspend fun getAllPinnedReleases(): List<PinnedReleaseEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertPinnedRelease(pin: PinnedReleaseEntity)

    @Query("DELETE FROM pinned_releases WHERE asin = :asin")
    suspend fun deletePinnedReleaseByAsin(asin: String)

    @Query("DELETE FROM pinned_releases WHERE groupKey = :groupKey AND groupKey != ''")
    suspend fun deletePinnedReleaseByGroupKey(groupKey: String)

    @Query("DELETE FROM pinned_releases")
    suspend fun clearAllPinnedReleases()
}

@Database(
    entities = [
        TrackedItemEntity::class,
        DndRuleEntity::class,
        ReleaseEntity::class,
        ReadBookEntity::class,
        PinnedReleaseEntity::class
    ],
    version = 11,
    exportSchema = true
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun dao(): TrackerDao

    companion object {
        @Volatile
        private var INSTANCE: AppDatabase? = null

        private val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE releases ADD COLUMN coverUrl TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE releases ADD COLUMN synopsis TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE releases ADD COLUMN runtimeMinutes INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE releases ADD COLUMN publisher TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE releases ADD COLUMN altAsins TEXT NOT NULL DEFAULT ''")
            }
        }

        private val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "DELETE FROM tracked_items WHERE id NOT IN (" +
                        "SELECT MIN(id) FROM tracked_items GROUP BY type, LOWER(TRIM(queryValue))" +
                        ")"
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS index_tracked_items_type_queryValue ON tracked_items(type, queryValue)"
                )
            }
        }

        private val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE tracked_items ADD COLUMN thumbnailUrl TEXT NOT NULL DEFAULT ''")
            }
        }

        private val MIGRATION_4_5 = object : Migration(4, 5) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE releases ADD COLUMN previousReleaseDateIso TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE releases ADD COLUMN narratorJustAnnounced INTEGER NOT NULL DEFAULT 0")
            }
        }

        private val MIGRATION_5_6 = object : Migration(5, 6) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE releases ADD COLUMN abbAvailable INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE releases ADD COLUMN abbPostUrl TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE releases ADD COLUMN abbMagnetUri TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE releases ADD COLUMN notifiedAbbAvailable INTEGER NOT NULL DEFAULT 0")
            }
        }

        private val MIGRATION_6_7 = object : Migration(6, 7) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "UPDATE releases SET abbAvailable = 0, abbPostUrl = '', abbMagnetUri = '', notifiedAbbAvailable = 0"
                )
            }
        }

        private val MIGRATION_7_8 = object : Migration(7, 8) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE releases ADD COLUMN notifiedDateShift INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE releases ADD COLUMN notifiedNarratorAnnounced INTEGER NOT NULL DEFAULT 0")
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS read_books (
                        asin TEXT NOT NULL PRIMARY KEY,
                        groupKey TEXT NOT NULL,
                        title TEXT NOT NULL,
                        authors TEXT NOT NULL,
                        narrators TEXT NOT NULL,
                        seriesTitle TEXT NOT NULL,
                        seriesAsin TEXT NOT NULL,
                        seriesSequence INTEGER,
                        runtimeMinutes INTEGER NOT NULL,
                        coverUrl TEXT NOT NULL,
                        releaseDateIso TEXT NOT NULL,
                        readAtEpochMs INTEGER NOT NULL
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS pinned_releases (
                        asin TEXT NOT NULL PRIMARY KEY,
                        groupKey TEXT NOT NULL,
                        title TEXT NOT NULL,
                        createdAt INTEGER NOT NULL
                    )
                    """.trimIndent()
                )
            }
        }

        private val MIGRATION_8_9 = object : Migration(8, 9) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE releases ADD COLUMN lastSyncedEpochMs INTEGER NOT NULL DEFAULT 0")
            }
        }

        private val MIGRATION_9_10 = object : Migration(9, 10) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE releases ADD COLUMN isReissue INTEGER NOT NULL DEFAULT 0")
            }
        }

        private val MIGRATION_10_11 = object : Migration(10, 11) {
            override fun migrate(db: SupportSQLiteDatabase) {
                // Purge poisoned "Similar Authors" carousel thumbnails (_SX100_CR0,0,100,100_)
                // and blurred color-splash backgrounds (_RO112) so next sync resolves cleanly.
                db.execSQL(
                    "UPDATE tracked_items SET thumbnailUrl = '' " +
                        "WHERE type = 'AUTHOR' AND (" +
                        "thumbnailUrl LIKE '%_SX100_CR0,0,100,100_%' OR " +
                        "thumbnailUrl LIKE '%_RO112%')"
                )
            }
        }

        fun get(context: Context): AppDatabase {
            return INSTANCE ?: synchronized(this) {
                Room.databaseBuilder(
                    context.applicationContext,
                    AppDatabase::class.java,
                    "plaintext_audible.db"
                )
                    .addMigrations(
                        MIGRATION_1_2,
                        MIGRATION_2_3,
                        MIGRATION_3_4,
                        MIGRATION_4_5,
                        MIGRATION_5_6,
                        MIGRATION_6_7,
                        MIGRATION_7_8,
                        MIGRATION_8_9,
                        MIGRATION_9_10,
                        MIGRATION_10_11
                    )
                    .build()
                    .also { INSTANCE = it }
            }
        }
    }
}
