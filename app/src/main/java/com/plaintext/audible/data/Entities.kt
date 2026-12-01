package com.plaintext.audible.data

import androidx.compose.runtime.Immutable
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

enum class TrackType {
    SERIES, AUTHOR, NARRATOR, BOOK
}

enum class DndTargetType {
    BOOK, SERIES
}

@Immutable
@Entity(
    tableName = "tracked_items",
    indices = [Index(value = ["type", "queryValue"])]
)
data class TrackedItemEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val type: TrackType,
    val queryValue: String,
    val externalId: String? = null,
    val lastReadSequence: Int = 0,
    val createdAt: Long = System.currentTimeMillis(),
    val thumbnailUrl: String = ""
) {
    val pinnedAsin: String
        get() = externalId?.substringBefore("|")?.trim().orEmpty()

    val pinnedAuthor: String
        get() = if (externalId?.contains("|") == true) {
            externalId.substringAfter("|").trim()
        } else ""
}

@Immutable
@Entity(tableName = "dnd_rules")
data class DndRuleEntity(
    @PrimaryKey val targetKey: String,
    val targetType: DndTargetType,
    val displayTitle: String,
    val createdAt: Long = System.currentTimeMillis()
)

@Immutable
@Entity(tableName = "releases")
data class ReleaseEntity(
    @PrimaryKey val asin: String,
    val title: String,
    val subtitle: String = "",
    val authors: String,
    val narrators: String,
    val seriesTitle: String = "",
    val seriesAsin: String = "",
    val seriesSequence: Int? = null,
    val releaseDateIso: String,
    val language: String = "English",
    val isAbridged: Boolean = false,
    val isDramatized: Boolean = false,
    val matchedTags: String,
    val isNewDiscovery: Boolean = true,
    val notifiedSevenDay: Boolean = false,
    val notifiedReleaseDay: Boolean = false,
    val firstSeenEpochMs: Long = System.currentTimeMillis(),
    val coverUrl: String = "",
    val synopsis: String = "",
    val runtimeMinutes: Int = 0,
    val publisher: String = "",
    val altAsins: String = "",
    val previousReleaseDateIso: String = "",
    val narratorJustAnnounced: Boolean = false,
    val abbAvailable: Boolean = false,
    val abbPostUrl: String = "",
    val abbMagnetUri: String = "",
    val notifiedAbbAvailable: Boolean = false,
    val notifiedDateShift: Boolean = false,
    val notifiedNarratorAnnounced: Boolean = false,
    val lastSyncedEpochMs: Long = 0L,
    val isReissue: Boolean = false
)

@Immutable
@Entity(tableName = "read_books")
data class ReadBookEntity(
    @PrimaryKey val asin: String,
    val groupKey: String = "",
    val title: String,
    val authors: String,
    val narrators: String = "",
    val seriesTitle: String = "",
    val seriesAsin: String = "",
    val seriesSequence: Int? = null,
    val runtimeMinutes: Int = 0,
    val coverUrl: String = "",
    val releaseDateIso: String = "",
    val readAtEpochMs: Long = System.currentTimeMillis()
)

@Immutable
@Entity(tableName = "pinned_releases")
data class PinnedReleaseEntity(
    @PrimaryKey val asin: String,
    val groupKey: String = "",
    val title: String,
    val createdAt: Long = System.currentTimeMillis()
)
