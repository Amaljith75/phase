package app.phase.stem.data

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

enum class TrackStatus {
    /** Copying/decoding the imported file. */
    IMPORTING,
    /** Full mix playable; not separated yet. */
    READY,
    /** Waiting for the separation worker. */
    QUEUED,
    SEPARATING,
    SEPARATED,
    FAILED,
}

@Entity(tableName = "tracks")
data class TrackEntity(
    @PrimaryKey val id: String,
    val title: String,
    val artist: String?,
    val album: String?,
    val durationMs: Long,
    val sourceFileName: String,
    val mimeType: String?,
    val hasArtwork: Boolean,
    val importedAt: Long,
    val lastPlayedAt: Long? = null,
    val favorite: Boolean = false,
    val sampleRate: Int = 0,
    val stemSampleRate: Int = 0,
    val status: TrackStatus = TrackStatus.IMPORTING,
    val progress: Float = 0f,
    val statusMessage: String? = null,
    val separationModel: String? = null,
    val bpm: Float? = null,
    /** Seconds of the first beat (beat grid phase), when known. */
    @androidx.room.ColumnInfo(defaultValue = "0") val beatOffset: Float = 0f,
    val lyricsLrc: String? = null,
    val lastMixJson: String? = null,
    val sizeBytes: Long = 0,
) {
    val isSeparated get() = status == TrackStatus.SEPARATED
    val isPlayable get() = status != TrackStatus.IMPORTING && sampleRate > 0
}

@Entity(tableName = "projects")
data class ProjectEntity(
    @PrimaryKey val id: String,
    val trackId: String,
    val name: String,
    val mixJson: String,
    val createdAt: Long,
    val updatedAt: Long,
)

@Entity(tableName = "presets")
data class PresetEntity(
    @PrimaryKey val id: String,
    val name: String,
    val mixJson: String,
    val createdAt: Long,
)

@Entity(tableName = "exports")
data class ExportEntity(
    @PrimaryKey val id: String,
    val trackId: String?,
    val title: String,
    val path: String,
    val format: String,
    val kind: String, // "export" | "recording"
    val durationMs: Long,
    val sizeBytes: Long,
    val createdAt: Long,
)

@Dao
interface TrackDao {
    @Query("SELECT * FROM tracks ORDER BY importedAt DESC")
    fun all(): Flow<List<TrackEntity>>

    @Query("SELECT * FROM tracks")
    suspend fun allOnce(): List<TrackEntity>

    @Query("SELECT * FROM tracks WHERE id = :id")
    fun observe(id: String): Flow<TrackEntity?>

    @Query("SELECT * FROM tracks WHERE id = :id")
    suspend fun get(id: String): TrackEntity?

    @Query("SELECT * FROM tracks WHERE lastPlayedAt IS NOT NULL ORDER BY lastPlayedAt DESC LIMIT :limit")
    fun recentlyPlayed(limit: Int): Flow<List<TrackEntity>>

    @Query("SELECT * FROM tracks WHERE status IN ('QUEUED','SEPARATING')")
    suspend fun pendingSeparations(): List<TrackEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(t: TrackEntity)

    @Update
    suspend fun update(t: TrackEntity)

    @Query("UPDATE tracks SET status = :status, progress = :progress, statusMessage = :message WHERE id = :id")
    suspend fun setStatus(id: String, status: TrackStatus, progress: Float, message: String?)

    @Query("UPDATE tracks SET favorite = :fav WHERE id = :id")
    suspend fun setFavorite(id: String, fav: Boolean)

    @Query("UPDATE tracks SET lastPlayedAt = :t WHERE id = :id")
    suspend fun touchPlayed(id: String, t: Long)

    @Query("UPDATE tracks SET lastMixJson = :json WHERE id = :id")
    suspend fun saveMix(id: String, json: String)

    @Query("UPDATE tracks SET lyricsLrc = :lrc WHERE id = :id")
    suspend fun saveLyrics(id: String, lrc: String?)

    @Query("UPDATE tracks SET bpm = :bpm, beatOffset = :beatOffset WHERE id = :id")
    suspend fun saveTempo(id: String, bpm: Float?, beatOffset: Float)

    @Query("DELETE FROM tracks WHERE id = :id")
    suspend fun delete(id: String)
}

@Dao
interface ProjectDao {
    @Query("SELECT * FROM projects ORDER BY updatedAt DESC")
    fun all(): Flow<List<ProjectEntity>>

    @Query("SELECT * FROM projects WHERE id = :id")
    suspend fun get(id: String): ProjectEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(p: ProjectEntity)

    @Query("DELETE FROM projects WHERE id = :id")
    suspend fun delete(id: String)

    @Query("DELETE FROM projects WHERE trackId = :trackId")
    suspend fun deleteForTrack(trackId: String)
}

@Dao
interface PresetDao {
    @Query("SELECT * FROM presets ORDER BY createdAt DESC")
    fun all(): Flow<List<PresetEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(p: PresetEntity)

    @Query("DELETE FROM presets WHERE id = :id")
    suspend fun delete(id: String)
}

/** A mashup: several separated songs layered on one beat-synced timeline. */
@Entity(tableName = "mashups")
data class MashupEntity(
    @PrimaryKey val id: String,
    val name: String,
    val decksJson: String,
    val mixJson: String?,
    val createdAt: Long,
    val updatedAt: Long,
)

@Dao
interface MashupDao {
    @Query("SELECT * FROM mashups ORDER BY updatedAt DESC")
    fun all(): Flow<List<MashupEntity>>

    @Query("SELECT * FROM mashups WHERE id = :id")
    suspend fun get(id: String): MashupEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(m: MashupEntity)

    @Query("DELETE FROM mashups WHERE id = :id")
    suspend fun delete(id: String)
}

@Dao
interface ExportDao {
    @Query("SELECT * FROM exports ORDER BY createdAt DESC")
    fun all(): Flow<List<ExportEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(e: ExportEntity)

    @Query("DELETE FROM exports WHERE id = :id")
    suspend fun delete(id: String)

    @Query("SELECT * FROM exports WHERE trackId = :trackId")
    suspend fun forTrack(trackId: String): List<ExportEntity>
}

/** A user playlist. */
@Entity(tableName = "playlists")
data class PlaylistEntity(
    @PrimaryKey val id: String,
    val name: String,
    val createdAt: Long,
    val updatedAt: Long,
)

/** A song in a playlist, in [position] order. */
@Entity(tableName = "playlist_tracks", primaryKeys = ["playlistId", "trackId"])
data class PlaylistTrackEntity(
    val playlistId: String,
    val trackId: String,
    val position: Int,
    val addedAt: Long,
)

/** Playlist with its song count and first songs (for cover art). */
data class PlaylistSummary(
    val id: String,
    val name: String,
    val updatedAt: Long,
    val count: Int,
    val firstTrackId: String?,
)

@Dao
interface PlaylistDao {
    @Query(
        """SELECT p.id, p.name, p.updatedAt,
           (SELECT COUNT(*) FROM playlist_tracks pt JOIN tracks t ON t.id = pt.trackId WHERE pt.playlistId = p.id) AS count,
           (SELECT pt.trackId FROM playlist_tracks pt JOIN tracks t ON t.id = pt.trackId WHERE pt.playlistId = p.id ORDER BY pt.position LIMIT 1) AS firstTrackId
           FROM playlists p ORDER BY p.updatedAt DESC""",
    )
    fun all(): Flow<List<PlaylistSummary>>

    @Query("SELECT * FROM playlists WHERE id = :id")
    fun observe(id: String): Flow<PlaylistEntity?>

    @Query("SELECT t.* FROM playlist_tracks pt JOIN tracks t ON t.id = pt.trackId WHERE pt.playlistId = :id ORDER BY pt.position")
    fun tracks(id: String): Flow<List<TrackEntity>>

    @Query("SELECT t.* FROM playlist_tracks pt JOIN tracks t ON t.id = pt.trackId WHERE pt.playlistId = :id ORDER BY pt.position")
    suspend fun tracksOnce(id: String): List<TrackEntity>

    @Query("SELECT playlistId FROM playlist_tracks WHERE trackId = :trackId")
    suspend fun playlistsWith(trackId: String): List<String>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(p: PlaylistEntity)

    @Query("UPDATE playlists SET name = :name, updatedAt = :now WHERE id = :id")
    suspend fun rename(id: String, name: String, now: Long)

    @Query("UPDATE playlists SET updatedAt = :now WHERE id = :id")
    suspend fun touch(id: String, now: Long)

    @Query("SELECT COALESCE(MAX(position), -1) + 1 FROM playlist_tracks WHERE playlistId = :id")
    suspend fun nextPosition(id: String): Int

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertTrack(e: PlaylistTrackEntity)

    @Query("DELETE FROM playlist_tracks WHERE playlistId = :id AND trackId = :trackId")
    suspend fun removeTrack(id: String, trackId: String)

    @Query("UPDATE playlist_tracks SET position = :position WHERE playlistId = :id AND trackId = :trackId")
    suspend fun setPosition(id: String, trackId: String, position: Int)

    @Query("DELETE FROM playlist_tracks WHERE trackId = :trackId")
    suspend fun removeTrackEverywhere(trackId: String)

    @Query("DELETE FROM playlist_tracks WHERE playlistId = :id")
    suspend fun clear(id: String)

    @Query("DELETE FROM playlists WHERE id = :id")
    suspend fun deletePlaylist(id: String)

    @androidx.room.Transaction
    suspend fun add(id: String, trackIds: List<String>, now: Long) {
        var pos = nextPosition(id)
        trackIds.forEach { insertTrack(PlaylistTrackEntity(id, it, pos++, now)) }
        touch(id, now)
    }

    @androidx.room.Transaction
    suspend fun reorder(id: String, trackIds: List<String>, now: Long) {
        trackIds.forEachIndexed { i, t -> setPosition(id, t, i) }
        touch(id, now)
    }

    @androidx.room.Transaction
    suspend fun delete(id: String) {
        clear(id)
        deletePlaylist(id)
    }
}

@Database(
    entities = [
        TrackEntity::class, ProjectEntity::class, PresetEntity::class, ExportEntity::class, MashupEntity::class,
        PlaylistEntity::class, PlaylistTrackEntity::class,
    ],
    version = 3,
    exportSchema = true,
)
abstract class PhaseDatabase : RoomDatabase() {
    abstract fun tracks(): TrackDao
    abstract fun projects(): ProjectDao
    abstract fun presets(): PresetDao
    abstract fun exports(): ExportDao
    abstract fun mashups(): MashupDao
    abstract fun playlists(): PlaylistDao

    companion object {
        private val MIGRATION_1_2 = object : androidx.room.migration.Migration(1, 2) {
            override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE tracks ADD COLUMN beatOffset REAL NOT NULL DEFAULT 0")
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `mashups` (`id` TEXT NOT NULL, `name` TEXT NOT NULL, `decksJson` TEXT NOT NULL, " +
                        "`mixJson` TEXT, `createdAt` INTEGER NOT NULL, `updatedAt` INTEGER NOT NULL, PRIMARY KEY(`id`))",
                )
            }
        }

        private val MIGRATION_2_3 = object : androidx.room.migration.Migration(2, 3) {
            override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `playlists` (`id` TEXT NOT NULL, `name` TEXT NOT NULL, " +
                        "`createdAt` INTEGER NOT NULL, `updatedAt` INTEGER NOT NULL, PRIMARY KEY(`id`))",
                )
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `playlist_tracks` (`playlistId` TEXT NOT NULL, `trackId` TEXT NOT NULL, " +
                        "`position` INTEGER NOT NULL, `addedAt` INTEGER NOT NULL, PRIMARY KEY(`playlistId`, `trackId`))",
                )
            }
        }

        fun create(context: Context) = Room.databaseBuilder(context, PhaseDatabase::class.java, "phase.db")
            .addMigrations(MIGRATION_1_2, MIGRATION_2_3)
            .build()
    }
}
