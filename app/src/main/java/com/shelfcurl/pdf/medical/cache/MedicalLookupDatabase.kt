package com.shelfcurl.pdf.medical.cache

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

data class LookupCacheEntity(
    val cacheKey: String,
    val normalizedQuery: String,
    val language: String,
    val payloadJson: String,
    val updatedAtMs: Long,
    val sizeBytes: Int
)

data class SearchHistoryEntity(
    val queryKey: String,
    val displayQuery: String,
    val bookId: String?,
    val pageIndex: Int?,
    val searchedAtMs: Long
)

data class SavedTermEntity(
    val termKey: String,
    val term: String,
    val definition: String,
    val sourceName: String,
    val sourceUrl: String,
    val bookId: String?,
    val pageIndex: Int?,
    val savedAtMs: Long
)

data class SavedImageEntity(
    val imageId: String,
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

data class SavedArticleEntity(
    val articleId: String,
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

class MedicalLookupDao(private val dbHelper: MedicalLookupDatabase) {

    suspend fun getCache(key: String): LookupCacheEntity? = withContext(Dispatchers.IO) {
        dbHelper.readableDatabase.rawQuery(
            "SELECT cacheKey, normalizedQuery, language, payloadJson, updatedAtMs, sizeBytes FROM lookup_cache WHERE cacheKey = ? LIMIT 1",
            arrayOf(key)
        ).use { c ->
            if (!c.moveToFirst()) return@withContext null
            LookupCacheEntity(
                cacheKey = c.getString(0),
                normalizedQuery = c.getString(1),
                language = c.getString(2),
                payloadJson = c.getString(3),
                updatedAtMs = c.getLong(4),
                sizeBytes = c.getInt(5)
            )
        }
    }

    suspend fun putCache(entry: LookupCacheEntity): Unit = withContext(Dispatchers.IO) {
        val cv = ContentValues().apply {
            put("cacheKey", entry.cacheKey)
            put("normalizedQuery", entry.normalizedQuery)
            put("language", entry.language)
            put("payloadJson", entry.payloadJson)
            put("updatedAtMs", entry.updatedAtMs)
            put("sizeBytes", entry.sizeBytes)
        }
        dbHelper.writableDatabase.insertWithOnConflict("lookup_cache", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
    }

    suspend fun totalCacheBytes(): Long = withContext(Dispatchers.IO) {
        dbHelper.readableDatabase.rawQuery(
            "SELECT COALESCE(SUM(sizeBytes), 0) FROM lookup_cache",
            null
        ).use { c ->
            if (c.moveToFirst()) c.getLong(0) else 0L
        }
    }

    suspend fun oldestCacheKeys(count: Int): List<String> = withContext(Dispatchers.IO) {
        val list = mutableListOf<String>()
        dbHelper.readableDatabase.rawQuery(
            "SELECT cacheKey FROM lookup_cache ORDER BY updatedAtMs ASC LIMIT ?",
            arrayOf(count.toString())
        ).use { c ->
            while (c.moveToNext()) list.add(c.getString(0))
        }
        list
    }

    suspend fun deleteCacheKeys(keys: List<String>): Unit = withContext(Dispatchers.IO) {
        if (keys.isEmpty()) return@withContext
        val placeholders = keys.joinToString(",") { "?" }
        dbHelper.writableDatabase.delete("lookup_cache", "cacheKey IN ($placeholders)", keys.toTypedArray())
    }

    suspend fun clearCache(): Unit = withContext(Dispatchers.IO) {
        dbHelper.writableDatabase.delete("lookup_cache", null, null)
    }

    suspend fun upsertHistory(entry: SearchHistoryEntity): Unit = withContext(Dispatchers.IO) {
        val cv = ContentValues().apply {
            put("queryKey", entry.queryKey)
            put("displayQuery", entry.displayQuery)
            put("bookId", entry.bookId)
            put("pageIndex", entry.pageIndex)
            put("searchedAtMs", entry.searchedAtMs)
        }
        dbHelper.writableDatabase.insertWithOnConflict("search_history", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
    }

    suspend fun getRecentHistory(): List<SearchHistoryEntity> = withContext(Dispatchers.IO) {
        val list = mutableListOf<SearchHistoryEntity>()
        dbHelper.readableDatabase.rawQuery(
            "SELECT queryKey, displayQuery, bookId, pageIndex, searchedAtMs FROM search_history ORDER BY searchedAtMs DESC LIMIT 50",
            null
        ).use { c ->
            while (c.moveToNext()) {
                list.add(
                    SearchHistoryEntity(
                        queryKey = c.getString(0),
                        displayQuery = c.getString(1),
                        bookId = if (c.isNull(2)) null else c.getString(2),
                        pageIndex = if (c.isNull(3)) null else c.getInt(3),
                        searchedAtMs = c.getLong(4)
                    )
                )
            }
        }
        list
    }

    suspend fun clearHistory(): Unit = withContext(Dispatchers.IO) {
        dbHelper.writableDatabase.delete("search_history", null, null)
    }

    suspend fun saveTerm(entry: SavedTermEntity): Unit = withContext(Dispatchers.IO) {
        val cv = ContentValues().apply {
            put("termKey", entry.termKey)
            put("term", entry.term)
            put("definition", entry.definition)
            put("sourceName", entry.sourceName)
            put("sourceUrl", entry.sourceUrl)
            put("bookId", entry.bookId)
            put("pageIndex", entry.pageIndex)
            put("savedAtMs", entry.savedAtMs)
        }
        dbHelper.writableDatabase.insertWithOnConflict("saved_terms", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
    }

    suspend fun deleteSavedTerm(termKey: String): Unit = withContext(Dispatchers.IO) {
        dbHelper.writableDatabase.delete("saved_terms", "termKey = ?", arrayOf(termKey))
    }

    suspend fun isTermSaved(termKey: String): Boolean = withContext(Dispatchers.IO) {
        dbHelper.readableDatabase.rawQuery(
            "SELECT EXISTS(SELECT 1 FROM saved_terms WHERE termKey = ?)",
            arrayOf(termKey)
        ).use { c ->
            c.moveToFirst() && c.getInt(0) == 1
        }
    }

    suspend fun getSavedTerms(): List<SavedTermEntity> = withContext(Dispatchers.IO) {
        val list = mutableListOf<SavedTermEntity>()
        dbHelper.readableDatabase.rawQuery(
            "SELECT termKey, term, definition, sourceName, sourceUrl, bookId, pageIndex, savedAtMs FROM saved_terms ORDER BY savedAtMs DESC",
            null
        ).use { c ->
            while (c.moveToNext()) {
                list.add(
                    SavedTermEntity(
                        termKey = c.getString(0),
                        term = c.getString(1),
                        definition = c.getString(2),
                        sourceName = c.getString(3),
                        sourceUrl = c.getString(4),
                        bookId = if (c.isNull(5)) null else c.getString(5),
                        pageIndex = if (c.isNull(6)) null else c.getInt(6),
                        savedAtMs = c.getLong(7)
                    )
                )
            }
        }
        list
    }

    suspend fun saveImage(entry: SavedImageEntity): Unit = withContext(Dispatchers.IO) {
        val cv = ContentValues().apply {
            put("imageId", entry.imageId)
            put("term", entry.term)
            put("title", entry.title)
            put("caption", entry.caption)
            put("thumbnailUrl", entry.thumbnailUrl)
            put("fullUrl", entry.fullUrl)
            put("author", entry.author)
            put("license", entry.license)
            put("sourceName", entry.sourceName)
            put("sourceUrl", entry.sourceUrl)
            put("savedAtMs", entry.savedAtMs)
        }
        dbHelper.writableDatabase.insertWithOnConflict("saved_images", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
    }

    suspend fun getSavedImages(): List<SavedImageEntity> = withContext(Dispatchers.IO) {
        val list = mutableListOf<SavedImageEntity>()
        dbHelper.readableDatabase.rawQuery(
            "SELECT imageId, term, title, caption, thumbnailUrl, fullUrl, author, license, sourceName, sourceUrl, savedAtMs FROM saved_images ORDER BY savedAtMs DESC",
            null
        ).use { c ->
            while (c.moveToNext()) {
                list.add(
                    SavedImageEntity(
                        imageId = c.getString(0),
                        term = c.getString(1),
                        title = c.getString(2),
                        caption = c.getString(3),
                        thumbnailUrl = c.getString(4),
                        fullUrl = c.getString(5),
                        author = c.getString(6),
                        license = c.getString(7),
                        sourceName = c.getString(8),
                        sourceUrl = c.getString(9),
                        savedAtMs = c.getLong(10)
                    )
                )
            }
        }
        list
    }

    suspend fun deleteSavedImage(id: String): Unit = withContext(Dispatchers.IO) {
        dbHelper.writableDatabase.delete("saved_images", "imageId = ?", arrayOf(id))
    }

    suspend fun saveArticle(entry: SavedArticleEntity): Unit = withContext(Dispatchers.IO) {
        val cv = ContentValues().apply {
            put("articleId", entry.articleId)
            put("term", entry.term)
            put("title", entry.title)
            put("authors", entry.authors)
            put("journal", entry.journal)
            put("year", entry.year)
            put("abstractText", entry.abstractText)
            put("pmid", entry.pmid)
            put("pmcid", entry.pmcid)
            put("doi", entry.doi)
            put("sourceUrl", entry.sourceUrl)
            put("sourceName", entry.sourceName)
            put("savedAtMs", entry.savedAtMs)
        }
        dbHelper.writableDatabase.insertWithOnConflict("saved_articles", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
    }

    suspend fun getSavedArticles(): List<SavedArticleEntity> = withContext(Dispatchers.IO) {
        val list = mutableListOf<SavedArticleEntity>()
        dbHelper.readableDatabase.rawQuery(
            "SELECT articleId, term, title, authors, journal, year, abstractText, pmid, pmcid, doi, sourceUrl, sourceName, savedAtMs FROM saved_articles ORDER BY savedAtMs DESC",
            null
        ).use { c ->
            while (c.moveToNext()) {
                list.add(
                    SavedArticleEntity(
                        articleId = c.getString(0),
                        term = c.getString(1),
                        title = c.getString(2),
                        authors = c.getString(3),
                        journal = c.getString(4),
                        year = c.getInt(5),
                        abstractText = c.getString(6),
                        pmid = if (c.isNull(7)) null else c.getString(7),
                        pmcid = if (c.isNull(8)) null else c.getString(8),
                        doi = if (c.isNull(9)) null else c.getString(9),
                        sourceUrl = c.getString(10),
                        sourceName = c.getString(11),
                        savedAtMs = c.getLong(12)
                    )
                )
            }
        }
        list
    }

    suspend fun deleteSavedArticle(id: String): Unit = withContext(Dispatchers.IO) {
        dbHelper.writableDatabase.delete("saved_articles", "articleId = ?", arrayOf(id))
    }
}

/**
 * Lightweight zero-codegen SQLite database for Medora Medical Lookup cache,
 * search history, and saved medical references.
 */
class MedicalLookupDatabase private constructor(context: Context) :
    SQLiteOpenHelper(context.applicationContext, "medora_lookup.db", null, 1) {

    private val daoInstance by lazy { MedicalLookupDao(this) }

    fun dao(): MedicalLookupDao = daoInstance

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS lookup_cache (
                cacheKey TEXT PRIMARY KEY,
                normalizedQuery TEXT NOT NULL,
                language TEXT NOT NULL,
                payloadJson TEXT NOT NULL,
                updatedAtMs INTEGER NOT NULL,
                sizeBytes INTEGER NOT NULL
            )
            """.trimIndent()
        )
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS search_history (
                queryKey TEXT PRIMARY KEY,
                displayQuery TEXT NOT NULL,
                bookId TEXT,
                pageIndex INTEGER,
                searchedAtMs INTEGER NOT NULL
            )
            """.trimIndent()
        )
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS saved_terms (
                termKey TEXT PRIMARY KEY,
                term TEXT NOT NULL,
                definition TEXT NOT NULL,
                sourceName TEXT NOT NULL,
                sourceUrl TEXT NOT NULL,
                bookId TEXT,
                pageIndex INTEGER,
                savedAtMs INTEGER NOT NULL
            )
            """.trimIndent()
        )
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS saved_images (
                imageId TEXT PRIMARY KEY,
                term TEXT NOT NULL,
                title TEXT NOT NULL,
                caption TEXT NOT NULL,
                thumbnailUrl TEXT NOT NULL,
                fullUrl TEXT NOT NULL,
                author TEXT NOT NULL,
                license TEXT NOT NULL,
                sourceName TEXT NOT NULL,
                sourceUrl TEXT NOT NULL,
                savedAtMs INTEGER NOT NULL
            )
            """.trimIndent()
        )
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS saved_articles (
                articleId TEXT PRIMARY KEY,
                term TEXT NOT NULL,
                title TEXT NOT NULL,
                authors TEXT NOT NULL,
                journal TEXT NOT NULL,
                year INTEGER NOT NULL,
                abstractText TEXT NOT NULL,
                pmid TEXT,
                pmcid TEXT,
                doi TEXT,
                sourceUrl TEXT NOT NULL,
                sourceName TEXT NOT NULL,
                savedAtMs INTEGER NOT NULL
            )
            """.trimIndent()
        )
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit

    companion object {
        @Volatile
        private var instance: MedicalLookupDatabase? = null

        fun getInstance(context: Context): MedicalLookupDatabase {
            return instance ?: synchronized(this) {
                instance ?: MedicalLookupDatabase(context).also { instance = it }
            }
        }
    }
}
