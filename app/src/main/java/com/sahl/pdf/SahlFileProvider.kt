package com.sahl.pdf

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import java.io.File

/**
 * Lightweight zero-dependency ContentProvider for temporary camera scan photos (cacheDir/scans)
 * and locally cached recent external PDFs (filesDir/recent_pdfs).
 */
class SahlFileProvider : ContentProvider() {
    override fun onCreate() = true

    private fun isSafeSegment(seg: String?): Boolean =
        !seg.isNullOrBlank() && !seg.contains('/') && !seg.contains('\\') && !seg.contains("..")

    private fun resolve(uri: Uri): File? {
        val ctx = context ?: return null
        val segs = uri.pathSegments
        return when {
            segs.size == 1 && isSafeSegment(segs[0]) -> {
                val dir = File(ctx.cacheDir, "scans").apply { mkdirs() }
                File(dir, segs[0])
            }
            segs.size == 3 && segs[0] == RECENT_DIR && isSafeSegment(segs[1]) && isSafeSegment(segs[2]) -> {
                val dir = File(File(ctx.filesDir, "recent_pdfs"), segs[1]).apply { mkdirs() }
                File(dir, segs[2])
            }
            else -> null
        }
    }

    override fun getType(uri: Uri): String =
        if (uri.pathSegments.firstOrNull() == RECENT_DIR) "application/pdf" else "image/jpeg"

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor? {
        val file = resolve(uri) ?: return null
        file.parentFile?.mkdirs()
        var pfdMode = when {
            mode.contains("w") && mode.contains("r") ->
                ParcelFileDescriptor.MODE_READ_WRITE or ParcelFileDescriptor.MODE_CREATE
            mode.contains("w") ->
                ParcelFileDescriptor.MODE_WRITE_ONLY or ParcelFileDescriptor.MODE_CREATE
            else -> ParcelFileDescriptor.MODE_READ_ONLY
        }
        if (mode.contains("w") && mode.contains("t")) {
            pfdMode = pfdMode or ParcelFileDescriptor.MODE_TRUNCATE
        }
        return ParcelFileDescriptor.open(file, pfdMode)
    }

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?,
    ): Cursor? {
        val file = resolve(uri) ?: return null
        val cols = projection ?: arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)
        val c = MatrixCursor(cols)
        val row = Array<Any?>(cols.size) { i ->
            when (cols[i]) {
                OpenableColumns.DISPLAY_NAME -> file.name
                OpenableColumns.SIZE -> file.length()
                else -> null
            }
        }
        c.addRow(row)
        return c
    }

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?) = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?) = 0

    companion object {
        private const val RECENT_DIR = "recent"

        fun authority(c: Context): String = "${c.packageName}.scanprovider"

        fun uriFor(c: Context, file: File): Uri =
            Uri.Builder().scheme("content").authority(authority(c)).appendPath(file.name).build()

        fun recentPdfUriFor(c: Context, hash: String, fileName: String): Uri =
            Uri.Builder().scheme("content").authority(authority(c))
                .appendPath(RECENT_DIR)
                .appendPath(hash)
                .appendPath(fileName)
                .build()
    }
}
