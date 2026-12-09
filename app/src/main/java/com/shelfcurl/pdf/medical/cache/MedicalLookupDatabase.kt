package com.shelfcurl.pdf.medical.cache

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

@Entity(tableName = "lookup_cache")
data class LookupCacheEntity(
    @PrimaryKey val cacheKey: String,
    val normalizedQuery: String,
    val language: String,
    val payloadJson: String,
    val updatedAtMs: Long,
    val sizeBytes: Int
)

@Entity(tableName = "search_history")
data class SearchHistoryEntity(
    @PrimaryKey val queryKey: String,
    val displayQuery: String,
    val bookId: String?,
    val pageIndex: Int?,
    val searchedAtMs: Long
)

@Entity(tableName = "saved_terms")
data class SavedTermEntity(
    @PrimaryKey val termKey: String,
    val term: String,
    val definition: String,
    val sourceName: String,
    val sourceUrl: String,
    val bookId: String?,
    val pageIndex: Int?,
    val savedAtMs: Long
)

@Entity(tableName = "saved_images")
data class SavedImageEntity(
    @PrimaryKey val imageId: String,
    val term: String,
    val title: String,
    val caption: String,
    val thumbnailUrl: String,
    val fullUrl: String,
    val author: String,
    val license: String,
    val sourceName: String,
    val sourceUrl: String,
    val savedAtMs: Long
)

@Entity(tableName = "saved_articles")
data class SavedArticleEntity(
    @PrimaryKey val articleId: String,
    val term: String,
    val title: String,
    val authors: String,
    val journal: String,
    val year: Int,
    val abstractText: String,
    val pmid: String?,
    val pmcid: String?,
    val doi: String?,
    val sourceUrl: String,
    val sourceName: String,
    val savedAtMs: Long
)

@Dao
interface MedicalLookupDao {
    @Query("SELECT * FROM lookup_cache WHERE cacheKey = :key LIMIT 1")
    suspend fun getCache(key: String): LookupCacheEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun putCache(entry: LookupCacheEntity)

    @Query("SELECT COALESCE(SUM(sizeBytes), 0) FROM lookup_cache")
    suspend fun totalCacheBytes(): Long

    @Query("SELECT cacheKey FROM lookup_cache ORDER BY updatedAtMs ASC LIMIT :count")
    suspend fun oldestCacheKeys(count: Int): List<String>

    @Query("DELETE FROM lookup_cache WHERE cacheKey IN (:keys)")
    suspend fun deleteCacheKeys(keys: List<String>)

    @Query("DELETE FROM lookup_cache")
    suspend fun clearCache()

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertHistory(entry: SearchHistoryEntity)

    @Query("SELECT * FROM search_history ORDER BY searchedAtMs DESC LIMIT 50")
    suspend fun getRecentHistory(): List<SearchHistoryEntity>

    @Query("DELETE FROM search_history")
    suspend fun clearHistory()

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun saveTerm(entry: SavedTermEntity)

    @Query("DELETE FROM saved_terms WHERE termKey = :termKey")
    suspend fun deleteSavedTerm(termKey: String)

    @Query("SELECT EXISTS(SELECT 1 FROM saved_terms WHERE termKey = :termKey)")
    suspend fun isTermSaved(termKey: String): Boolean

    @Query("SELECT * FROM saved_terms ORDER BY savedAtMs DESC")
    suspend fun getSavedTerms(): List<SavedTermEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun saveImage(entry: SavedImageEntity)

    @Query("SELECT * FROM saved_images ORDER BY savedAtMs DESC")
    suspend fun getSavedImages(): List<SavedImageEntity>

    @Query("DELETE FROM saved_images WHERE imageId = :id")
    suspend fun deleteSavedImage(id: String)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun saveArticle(entry: SavedArticleEntity)

    @Query("SELECT * FROM saved_articles ORDER BY savedAtMs DESC")
    suspend fun getSavedArticles(): List<SavedArticleEntity>

    @Query("DELETE FROM saved_articles WHERE articleId = :id")
    suspend fun deleteSavedArticle(id: String)
}

@Database(
    entities = [
        LookupCacheEntity::class,
        SearchHistoryEntity::class,
        SavedTermEntity::class,
        SavedImageEntity::class,
        SavedArticleEntity::class
    ],
    version = 1,
    exportSchema = false
)
abstract class MedicalLookupDatabase : RoomDatabase() {
    abstract fun dao(): MedicalLookupDao

    companion object {
        @Volatile
        private var instance: MedicalLookupDatabase? = null

        fun getInstance(context: Context): MedicalLookupDatabase {
            return instance ?: synchronized(this) {
                instance ?: Room.databaseBuilder(
                    context.applicationContext,
                    MedicalLookupDatabase::class.java,
                    "medora_lookup.db"
                ).build().also { instance = it }
            }
        }
    }
}
