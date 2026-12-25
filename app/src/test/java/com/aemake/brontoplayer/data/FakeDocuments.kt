package com.aemake.brontoplayer.data

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileNotFoundException

/** A one-folder document provider whose documents are the files in [root]. */
class FakeDocuments : ContentProvider() {

    lateinit var root: File

    fun document(name: String): Uri = DocumentsContract.buildDocumentUri(AUTHORITY, name)
    val tree: Uri get() = DocumentsContract.buildTreeDocumentUri(AUTHORITY, ROOT_ID)
    fun documentInTree(name: String): Uri = DocumentsContract.buildDocumentUriUsingTree(tree, name)

    override fun onCreate() = true

    override fun query(
        uri: Uri,
        projection: Array<String>?,
        selection: String?,
        selectionArgs: Array<String>?,
        sortOrder: String?,
    ): Cursor {
        val columns = projection ?: arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE)
        val ids = if (uri.lastPathSegment == "children") root.list()!!.sorted() else listOf(DocumentsContract.getDocumentId(uri))
        return MatrixCursor(columns).apply {
            ids.forEach { id -> addRow(columns.map { column -> value(id, column) }) }
        }
    }

    private fun value(id: String, column: String): Any? = when (column) {
        Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME -> id
        Document.COLUMN_MIME_TYPE -> if (id == ROOT_ID) Document.MIME_TYPE_DIR else "application/octet-stream"
        else -> null
    }

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        val file = File(root, DocumentsContract.getDocumentId(uri))
        if (!file.exists()) throw FileNotFoundException(file.name)
        return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
    }

    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<String>?) = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<String>?) = 0

    companion object {
        const val AUTHORITY = "com.example.documents"
        const val ROOT_ID = "root"
    }
}

/** Builds the smallest audiobook the parser accepts: a header, an audio track and Nero chapters. */
fun tinyAudiobook(durationMs: Int = 30_000, chapterStartsMs: List<Int> = listOf(0, 10_000, 20_000)): ByteArray {
    fun bytes(write: DataOutputStream.() -> Unit) =
        ByteArrayOutputStream().also { DataOutputStream(it).write() }.toByteArray()
    fun box(type: String, vararg content: ByteArray) = bytes {
        writeInt(8 + content.sumOf { it.size })
        writeBytes(type)
        content.forEach(::write)
    }

    val movieHeader = box("mvhd", bytes { repeat(3) { writeInt(0) }; writeInt(1000); writeInt(durationMs); write(ByteArray(80)) })
    val trackHeader = box("tkhd", bytes { repeat(3) { writeInt(0) }; writeInt(1); write(ByteArray(68)) })
    val mediaHeader = box("mdhd", bytes { repeat(3) { writeInt(0) }; writeInt(1000); writeInt(durationMs); writeInt(0) })
    val handler = box("hdlr", bytes { writeInt(0); writeInt(0); writeBytes("soun"); write(ByteArray(13)) })
    val chapters = box(
        "chpl",
        bytes {
            writeInt(0)
            writeByte(chapterStartsMs.size)
            chapterStartsMs.forEachIndexed { i, start ->
                writeLong(start * 10_000L)
                val title = "Part ${i + 1}"
                writeByte(title.length)
                writeBytes(title)
            }
        },
    )
    return box("ftyp", bytes { writeBytes("M4B "); writeInt(0) }) +
        box("moov", movieHeader, box("trak", trackHeader, box("mdia", mediaHeader, handler)), box("udta", chapters))
}
