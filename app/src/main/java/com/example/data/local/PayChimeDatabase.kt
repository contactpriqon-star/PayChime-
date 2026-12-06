package com.example.data.local

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase

@Database(
    entities = [LocalTransactionEntity::class],
    version = 2,
    exportSchema = false,
)
abstract class PayChimeDatabase : RoomDatabase() {

    abstract fun localTransactionDao(): LocalTransactionDao

    companion object {
        private const val DATABASE_NAME = "paychime_offline.db"

        @Volatile
        private var instance: PayChimeDatabase? = null

        fun getInstance(context: Context): PayChimeDatabase {
            return instance ?: synchronized(this) {
                instance ?: Room.databaseBuilder(
                    context.applicationContext,
                    PayChimeDatabase::class.java,
                    DATABASE_NAME,
                )
                    .fallbackToDestructiveMigration(dropAllTables = true)
                    .build()
                    .also { instance = it }
            }
        }
    }
}
