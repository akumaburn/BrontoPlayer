package com.aemake.brontoplayer.data.repository

import android.content.ContentResolver
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import android.util.Log
import androidx.core.net.toUri

/** Manages the persisted read grants that keep library files accessible across restarts. */
class UriGrants(private val resolver: ContentResolver) {

    fun held(): List<Uri> = resolver.persistedUriPermissions.filter { it.isReadPermission }.map { it.uri }

    /** Persists read access to [uri]; returns false if the provider doesn't allow it. */
    fun persist(uri: Uri): Boolean = try {
        resolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        true
    } catch (e: SecurityException) {
        Log.w(TAG, "No persistable read access was offered", e)
        false
    }

    /** Releases every held grant that no book in [bookIds] depends on. */
    fun releaseUnused(bookIds: List<String>) {
        val books = bookIds.map(String::toUri)
        held().filter { grant -> books.none { covers(grant, it) } }.forEach(::release)
    }

    fun release(grant: Uri) {
        try {
            resolver.releasePersistableUriPermission(grant, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        } catch (e: SecurityException) {
            Log.w(TAG, "Grant was already released", e)
        }
    }

    companion object {
        private const val TAG = "UriGrants"

        /** Whether [grant] gives access to [document], directly or through a picked folder. */
        fun covers(grant: Uri, document: Uri): Boolean {
            if (grant == document) return true
            return DocumentsContract.isTreeUri(grant) &&
                DocumentsContract.isTreeUri(document) &&
                grant.authority == document.authority &&
                DocumentsContract.getTreeDocumentId(grant) == DocumentsContract.getTreeDocumentId(document)
        }

        /**
         * Identifies the underlying document regardless of whether it was picked directly or found
         * through a folder, which yield different URIs for the same file.
         */
        fun documentKey(uri: Uri): String = try {
            "${uri.authority}|${DocumentsContract.getDocumentId(uri)}"
        } catch (_: IllegalArgumentException) {
            uri.toString()
        }
    }
}
