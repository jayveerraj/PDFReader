package com.jayveerraj.pdfreader

import android.app.Application
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.edit
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class OpenDocument(
    val uri: Uri,
    val name: String,
    val file: PdfFile,
    val startPage: Int,
    /** Opened from another app ("Open with" or share), so going back returns to that app. */
    val external: Boolean,
    /** The app may keep reading this file later, so it is listed under Recent. */
    val remembered: Boolean,
)

/** A password-protected PDF waiting for its password. The password itself is never stored. */
data class PasswordRequest(val uri: Uri, val external: Boolean, val wrongPassword: Boolean)

/** How pages are coloured: white paper becomes [paper] and black text becomes [ink]. */
enum class PageTheme(val background: Long, val paper: Long, val ink: Long) {
    Light(0xFFE4E4E4, 0xFFFFFFFF, 0xFF000000),
    Paper(0xFFE2DCCF, 0xFFF6F1E7, 0xFF2E2A24),
    Sepia(0xFFD8CCB2, 0xFFF4ECD8, 0xFF5B4636),
    Dark(0xFF121212, 0xFF000000, 0xFFDDDDDD),
}

class ReaderViewModel(application: Application) : AndroidViewModel(application) {
    private val app get() = getApplication<Application>()
    private val prefs = application.getSharedPreferences("reader", Context.MODE_PRIVATE)

    var recents by mutableStateOf(RecentFiles.decode(prefs.getString(KEY_RECENTS, null)))
        private set
    var document by mutableStateOf<OpenDocument?>(null)
        private set
    var loading by mutableStateOf(false)
        private set
    var error by mutableStateOf<Int?>(null)
        private set
    var passwordRequest by mutableStateOf<PasswordRequest?>(null)
        private set
    var theme by mutableStateOf(
        PageTheme.entries.firstOrNull { it.name == prefs.getString(KEY_THEME, null) }
            // Night mode was the only choice before the themes.
            ?: if (prefs.getBoolean(KEY_NIGHT_MODE, false)) PageTheme.Dark else PageTheme.Light,
    )
        private set

    /** Zero-based page the reader is on, kept up to date by the viewer. */
    var currentPage = 0

    init {
        viewModelScope.launch(Dispatchers.IO) { PdfFile.deleteTempCopies(app) }
    }

    fun open(uri: Uri, external: Boolean, password: String? = null) {
        if (loading) return
        closeDocument()
        loading = true
        error = null
        passwordRequest = null
        viewModelScope.launch {
            val remembered = keepAccess(uri)
            try {
                val file = PdfFile.open(app, uri, password)
                val name = displayName(uri)
                val savedPage = recents.firstOrNull { it.uri == uri.toString() }?.page ?: 0
                val startPage = savedPage.coerceIn(0, file.pageCount - 1)
                currentPage = startPage
                document = OpenDocument(uri, name, file, startPage, external, remembered)
                if (remembered) updateRecents(RecentFiles.add(recents, RecentFile(uri.toString(), name, startPage)))
            } catch (e: PdfOpenException) {
                if (e.reason == PdfOpenException.Reason.Password && PdfSupport.advanced) {
                    // Access is kept while the password is asked for, and given up in cancelPassword.
                    passwordRequest = PasswordRequest(uri, external, wrongPassword = password != null)
                    return@launch
                }
                error = when (e.reason) {
                    PdfOpenException.Reason.NotFound -> R.string.error_not_found
                    PdfOpenException.Reason.Password -> R.string.error_password
                    PdfOpenException.Reason.Damaged -> R.string.error_damaged
                }
                if (e.reason == PdfOpenException.Reason.NotFound) {
                    recents.firstOrNull { it.uri == uri.toString() }?.let(::remove)
                }
                if (remembered && recents.none { it.uri == uri.toString() }) releaseAccess(uri)
            } finally {
                loading = false
            }
        }
    }

    fun submitPassword(password: String) {
        val request = passwordRequest ?: return
        open(request.uri, request.external, password)
    }

    fun cancelPassword() {
        val request = passwordRequest ?: return
        passwordRequest = null
        if (recents.none { it.uri == request.uri.toString() }) releaseAccess(request.uri)
    }

    /** Remembers the page the reader is on, so the file opens there next time. */
    fun savePosition() {
        val doc = document ?: return
        if (doc.remembered) updateRecents(RecentFiles.add(recents, RecentFile(doc.uri.toString(), doc.name, currentPage)))
    }

    fun closeDocument() {
        val doc = document ?: return
        savePosition()
        document = null
        doc.file.close()
    }

    fun remove(file: RecentFile) {
        updateRecents(recents.filter { it.uri != file.uri })
    }

    fun clearRecents() {
        updateRecents(emptyList())
    }

    fun clearError() {
        error = null
    }

    fun changeTheme(new: PageTheme) {
        theme = new
        prefs.edit {
            putString(KEY_THEME, new.name)
            remove(KEY_NIGHT_MODE)
        }
    }

    override fun onCleared() {
        closeDocument()
    }

    private fun updateRecents(files: List<RecentFile>) {
        val kept = files.map { it.uri }.toSet()
        // Files that drop off the list are no longer readable by the app.
        recents.filter { it.uri !in kept && it.uri != document?.uri?.toString() }.forEach { releaseAccess(Uri.parse(it.uri)) }
        recents = files
        prefs.edit { putString(KEY_RECENTS, RecentFiles.encode(files)) }
    }

    /** Asks to keep read access after the app closes; only possible for files picked in the system file picker (and some apps). */
    private fun keepAccess(uri: Uri): Boolean {
        val resolver = app.contentResolver
        try {
            resolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        } catch (e: SecurityException) {
            // Not offered by the app that shared the file.
        }
        return resolver.persistedUriPermissions.any { it.uri == uri && it.isReadPermission }
    }

    private fun releaseAccess(uri: Uri) {
        try {
            app.contentResolver.releasePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        } catch (e: SecurityException) {
            // Already gone.
        }
    }

    private suspend fun displayName(uri: Uri): String = withContext(Dispatchers.IO) {
        val fromProvider = try {
            app.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) cursor.getString(0) else null
            }
        } catch (e: Exception) {
            null
        }
        fromProvider?.takeIf { it.isNotBlank() } ?: uri.lastPathSegment?.substringAfterLast('/') ?: "PDF"
    }

    private companion object {
        const val KEY_RECENTS = "recent_files"
        const val KEY_NIGHT_MODE = "night_mode"
        const val KEY_THEME = "theme"
    }
}
