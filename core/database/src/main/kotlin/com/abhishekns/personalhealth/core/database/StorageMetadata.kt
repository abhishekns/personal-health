package com.abhishekns.personalhealth.core.database

import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query

@Entity(tableName = "storage_metadata")
data class StorageMetadata(
    @PrimaryKey
    val name: String,
    val value: String,
    @ColumnInfo(name = "updated_at_epoch_millis", defaultValue = "0")
    val updatedAtEpochMillis: Long,
)

@Dao
interface StorageMetadataDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun put(metadata: StorageMetadata)

    @Query("SELECT * FROM storage_metadata WHERE name = :name")
    fun find(name: String): StorageMetadata?
}
