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
import com.johnw.emberfin.data.runCatchingCancellable
import com.johnw.emberfin.ui.SpoilerGuard
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Google TV / Android TV global search ("find The Expanse on Emberfin"): answers the system's
 * `search_suggest_query` with the server's search for the active profile (or else the most
 * recently used profile without a PIN). Each row opens `emberfin://item/<id>`, the title's Details page.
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
                runCatchingCancellable {
                    // Never restore(): that would activate a profile behind the UI's back. A PIN-locked
                    // profile's titles stay out of system search until someone unlocks it.
                    val session = app.sessions.backgroundSession() ?: return@runCatchingCancellable emptyList()
                    val items = app.library.search(session, term, limit = limit * 2)
                    // Read from disk: this may be the first thing the app does, before the settings are in memory.
                    val spoilers = SpoilerGuard(app.settings.settings(session.account.key).first().spoilerFree)
                    VoiceSearchRows.from(items, { ImageUrls.landscape(session.api, it)?.url ?: ImageUrls.poster(session.api, it)?.url }, limit, spoilers)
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
