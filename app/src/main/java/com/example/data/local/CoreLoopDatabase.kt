package com.example.data.local

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase

@Database(
    entities = [
        ChatSessionEntity::class,
        ChatMessageEntity::class,
        LocalModelEntity::class,
        CloudProviderEntity::class,
        PersonaEntity::class,
        ToolLogEntity::class,
        LoopRunEntity::class
    ],
    version = 1,
    exportSchema = false
)
abstract class CoreLoopDatabase : RoomDatabase() {
    abstract fun chatSessionDao(): ChatSessionDao
    abstract fun chatMessageDao(): ChatMessageDao
    abstract fun localModelDao(): LocalModelDao
    abstract fun cloudProviderDao(): CloudProviderDao
    abstract fun personaDao(): PersonaDao
    abstract fun toolLogDao(): ToolLogDao
    abstract fun loopRunDao(): LoopRunDao

    companion object {
        @Volatile
        private var INSTANCE: CoreLoopDatabase? = null

        fun getInstance(context: Context): CoreLoopDatabase {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: Room.databaseBuilder(
                    context.applicationContext,
                    CoreLoopDatabase::class.java,
                    "coreloop_local.db"
                ).fallbackToDestructiveMigration(true)
                    .build()
                    .also { INSTANCE = it }
            }
        }
    }
}
