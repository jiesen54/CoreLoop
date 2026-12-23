package com.example.data.local

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import kotlinx.coroutines.flow.Flow

@Dao
interface SessionDao {
    @Query("SELECT * FROM chat_sessions ORDER BY updatedAt DESC")
    fun observeAll(): Flow<List<ChatSessionEntity>>

    @Query("SELECT * FROM chat_sessions ORDER BY updatedAt DESC")
    suspend fun getAll(): List<ChatSessionEntity>

    @Query("SELECT * FROM chat_sessions WHERE id = :id LIMIT 1")
    suspend fun getById(id: String): ChatSessionEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(session: ChatSessionEntity)

    @Query("UPDATE chat_sessions SET title = :title, updatedAt = :ts WHERE id = :id")
    suspend fun rename(id: String, title: String, ts: Long = System.currentTimeMillis())

    @Query("UPDATE chat_sessions SET updatedAt = :ts WHERE id = :id")
    suspend fun touch(id: String, ts: Long = System.currentTimeMillis())

    @Query("DELETE FROM chat_sessions WHERE id = :id")
    suspend fun deleteById(id: String)
}

@Dao
interface MessageDao {
    @Query("SELECT * FROM chat_messages WHERE sessionId = :sessionId ORDER BY timestamp ASC")
    fun observeBySession(sessionId: String): Flow<List<ChatMessageEntity>>

    @Query("SELECT * FROM chat_messages WHERE sessionId = :sessionId ORDER BY timestamp ASC")
    suspend fun getBySession(sessionId: String): List<ChatMessageEntity>

    @Query("SELECT * FROM chat_messages WHERE id = :id LIMIT 1")
    suspend fun getById(id: String): ChatMessageEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(message: ChatMessageEntity)

    @Query("DELETE FROM chat_messages WHERE id = :id")
    suspend fun deleteById(id: String)

    @Query("DELETE FROM chat_messages WHERE sessionId = :sessionId")
    suspend fun clearSession(sessionId: String)
}

@Dao
interface ModelDao {
    @Query("SELECT * FROM local_models ORDER BY lastUsedAt DESC, addedAt DESC")
    fun observeAll(): Flow<List<LocalModelEntity>>

    @Query("SELECT * FROM local_models WHERE id = :id LIMIT 1")
    suspend fun getById(id: String): LocalModelEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(model: LocalModelEntity)

    @Query("UPDATE local_models SET localFilePath = :path WHERE id = :id")
    suspend fun updateLocalPath(id: String, path: String)

    @Query("UPDATE local_models SET supportsThinking = :supports, supportsVision = :supportsVision, architecture = :arch WHERE id = :id")
    suspend fun updateModelCapabilities(id: String, supports: Boolean, supportsVision: Boolean, arch: String)

    @Query("UPDATE local_models SET mmprojPath = :path WHERE id = :id")
    suspend fun updateMmprojPath(id: String, path: String)

    @Query("UPDATE local_models SET lastUsedAt = :ts WHERE id = :id")
    suspend fun markUsed(id: String, ts: Long = System.currentTimeMillis())

    @Query("DELETE FROM local_models WHERE id = :id")
    suspend fun deleteById(id: String)
}

@Dao
interface BenchmarkDao {
    @Query("SELECT * FROM benchmarks ORDER BY createdAt DESC LIMIT 50")
    fun observeAll(): Flow<List<BenchmarkEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(entry: BenchmarkEntity)

    @Query("DELETE FROM benchmarks")
    suspend fun clearAll()
}

@Dao
interface WorkspaceDao {
    @Query("SELECT * FROM workspace_projects ORDER BY updatedAt DESC")
    fun observeProjects(): Flow<List<WorkspaceProjectEntity>>

    @Query("SELECT * FROM workspace_projects ORDER BY updatedAt DESC")
    suspend fun getProjects(): List<WorkspaceProjectEntity>

    @Query("SELECT * FROM workspace_projects WHERE folderName = :folderName LIMIT 1")
    suspend fun getProjectByFolder(folderName: String): WorkspaceProjectEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertProject(project: WorkspaceProjectEntity)

    @Query("DELETE FROM workspace_projects WHERE id = :id")
    suspend fun deleteProjectById(id: String)

    @Query("DELETE FROM workspace_projects")
    suspend fun clearProjects()

    @Query("SELECT * FROM workspace_files ORDER BY updatedAt DESC")
    fun observeFiles(): Flow<List<WorkspaceFileEntity>>

    @Query("SELECT * FROM workspace_files ORDER BY updatedAt DESC")
    suspend fun getFiles(): List<WorkspaceFileEntity>

    @Query("SELECT * FROM workspace_files WHERE relativePath = :path LIMIT 1")
    suspend fun getFileByPath(path: String): WorkspaceFileEntity?

    @Query("SELECT * FROM workspace_files WHERE projectId = :projectId ORDER BY relativePath ASC")
    suspend fun getFilesByProject(projectId: String): List<WorkspaceFileEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertFile(file: WorkspaceFileEntity)

    @Query("DELETE FROM workspace_files WHERE relativePath = :path")
    suspend fun deleteFileByPath(path: String)

    @Query("DELETE FROM workspace_files WHERE projectId = :projectId")
    suspend fun deleteFilesByProject(projectId: String)

    @Query("DELETE FROM workspace_files")
    suspend fun clearFiles()

    @Query("SELECT * FROM workspace_notes ORDER BY updatedAt DESC")
    fun observeNotes(): Flow<List<WorkspaceNoteEntity>>

    @Query("SELECT * FROM workspace_notes ORDER BY updatedAt DESC")
    suspend fun getNotes(): List<WorkspaceNoteEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertNote(note: WorkspaceNoteEntity)

    @Query("DELETE FROM workspace_notes")
    suspend fun clearNotes()
}

@Database(
    entities = [
        ChatSessionEntity::class,
        ChatMessageEntity::class,
        LocalModelEntity::class,
        BenchmarkEntity::class,
        WorkspaceProjectEntity::class,
        WorkspaceFileEntity::class,
        WorkspaceNoteEntity::class
    ],
    version = 6,
    exportSchema = false
)
abstract class PocketDatabase : RoomDatabase() {
    abstract fun sessionDao(): SessionDao
    abstract fun messageDao(): MessageDao
    abstract fun modelDao(): ModelDao
    abstract fun benchmarkDao(): BenchmarkDao
    abstract fun workspaceDao(): WorkspaceDao

    companion object {
        @Volatile
        private var INSTANCE: PocketDatabase? = null

        private val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE local_models ADD COLUMN supportsThinking INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE local_models ADD COLUMN enableThinking INTEGER")
            }
        }

        private val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE chat_messages ADD COLUMN attachmentsJson TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE local_models ADD COLUMN supportsVision INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE local_models ADD COLUMN mmprojUri TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE local_models ADD COLUMN mmprojPath TEXT NOT NULL DEFAULT ''")
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS workspace_projects (
                        id TEXT NOT NULL PRIMARY KEY,
                        folderName TEXT NOT NULL,
                        displayName TEXT NOT NULL,
                        category TEXT NOT NULL,
                        summary TEXT NOT NULL,
                        tags TEXT NOT NULL,
                        entryFile TEXT NOT NULL,
                        createdAt INTEGER NOT NULL,
                        updatedAt INTEGER NOT NULL
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS workspace_files (
                        id TEXT NOT NULL PRIMARY KEY,
                        projectId TEXT NOT NULL,
                        relativePath TEXT NOT NULL,
                        fileName TEXT NOT NULL,
                        category TEXT NOT NULL,
                        mimeType TEXT NOT NULL,
                        sizeBytes INTEGER NOT NULL,
                        updatedAt INTEGER NOT NULL
                    )
                    """.trimIndent()
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS index_workspace_files_projectId ON workspace_files(projectId)")
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS index_workspace_files_relativePath ON workspace_files(relativePath)")
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS workspace_notes (
                        id TEXT NOT NULL PRIMARY KEY,
                        scope TEXT NOT NULL,
                        title TEXT NOT NULL,
                        relativePath TEXT NOT NULL,
                        tags TEXT NOT NULL,
                        updatedAt INTEGER NOT NULL
                    )
                    """.trimIndent()
                )
            }
        }

        private val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE workspace_projects ADD COLUMN treeSummary TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE workspace_projects ADD COLUMN memoryFile TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE workspace_projects ADD COLUMN lastBackupAt INTEGER NOT NULL DEFAULT 0")
            }
        }

        private val MIGRATION_4_5 = object : Migration(4, 5) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE chat_messages ADD COLUMN totalTokens INTEGER NOT NULL DEFAULT 0")
            }
        }

        private val MIGRATION_5_6 = object : Migration(5, 6) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE chat_messages ADD COLUMN toolTraceJson TEXT NOT NULL DEFAULT ''")
            }
        }

        fun getInstance(context: Context): PocketDatabase {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: Room.databaseBuilder(
                    context.applicationContext,
                    PocketDatabase::class.java,
                    "pocketpal_core.db"
                ).addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5, MIGRATION_5_6)
                    .build()
                    .also { INSTANCE = it }
            }
        }
    }
}
