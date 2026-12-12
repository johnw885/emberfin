package com.johnw.emberfin.search

import android.app.SearchManager
import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.util.Log
import com.johnw.emberfin.EmberfinApp
import com.johnw.emberfin.data.ImageUrls
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Google TV / Android TV global search ("find The Expanse on Emberfin"): answers the system's
 * `search_suggest_query` with the server's search for the active profile (or the only saved,
 * unlocked one). Each row opens `emberfin://item/<id>`, the title's Details page.
 * Readable only by apps holding GLOBAL_SEARCH (the system search).
 */
class VoiceSearchProvider : ContentProvider() {
    override fun onCreate(): Boolean = true

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?): Cursor? {
        if (uri.pathSegments.firstOrNull() != SearchManager.SUGGEST_URI_PATH_QUERY) return null
        val term = (selectionArgs?.firstOrNull() ?: uri.pathSegments.getOrNull(1))?.trim().orEmpty()
        val cursor = MatrixCursor(VoiceSearchRows.COLUMNS)
        if (term.length < 2) return cursor
        val limit = uri.getQueryParameter("limit")?.toIntOrNull()?.coerceIn(1, 50) ?: 20
        val app = context?.applicationContext as? EmberfinApp ?: return cursor
        val rows = runBlocking {
            withTimeoutOrNull(TIMEOUT_MS) {
                runCatching {
                    val session = app.sessions.current.value ?: run { app.sessions.restore(); app.sessions.current.value }
                        ?: return@runCatching emptyList()
                    val items = app.library.search(session, term, limit = limit * 2)
                    VoiceSearchRows.from(items, { ImageUrls.landscape(session.api, it)?.url ?: ImageUrls.poster(session.api, it)?.url }, limit)
                }.onFailure { Log.w(TAG, "Search failed", it) }.getOrDefault(emptyList())
            } ?: emptyList()
        }
        Log.i(TAG, "Global search: ${rows.size} results")
        rows.forEachIndexed { i, row -> cursor.addRow(VoiceSearchRows.values(i, row)) }
        return cursor
    }

    override fun getType(uri: Uri): String = SearchManager.SUGGEST_MIME_TYPE
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = 0

    private companion object {
        const val TAG = "VoiceSearch"
        const val TIMEOUT_MS = 8_000L
    }
}
