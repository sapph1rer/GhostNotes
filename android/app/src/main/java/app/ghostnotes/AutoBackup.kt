package app.ghostnotes

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import java.time.LocalDate

/**
 * Daily encrypted backups in a folder the user picked (Storage Access Framework, so no storage
 * permission), as in GhostAuth. They open with the master password: Settings > Import.
 */
object AutoBackup {
    private const val PREFIX = "GhostNotes-auto-"
    private const val KEEP = 7

    fun write(ctx: Context, tree: Uri, bytes: ByteArray) {
        val cr = ctx.contentResolver
        val treeId = DocumentsContract.getTreeDocumentId(tree)
        val existing = mutableMapOf<String, String>()
        cr.query(
            DocumentsContract.buildChildDocumentsUriUsingTree(tree, treeId),
            arrayOf(Document.COLUMN_DISPLAY_NAME, Document.COLUMN_DOCUMENT_ID), null, null, null,
        )?.use { c -> while (c.moveToNext()) existing[c.getString(0)] = c.getString(1) }

        val name = "$PREFIX${LocalDate.now()}.gnbak"
        val doc = existing[name]?.let { DocumentsContract.buildDocumentUriUsingTree(tree, it) }
            ?: DocumentsContract.createDocument(cr, DocumentsContract.buildDocumentUriUsingTree(tree, treeId), "application/octet-stream", name)
            ?: error("Couldn't write the file")
        cr.openOutputStream(doc, "wt")?.use { it.write(bytes) } ?: error("Couldn't write the file")

        // Names sort by date; keep the newest KEEP days.
        existing.filterKeys { it.startsWith(PREFIX) && it != name }.toSortedMap().keys.toList().dropLast(KEEP - 1).forEach {
            runCatching { DocumentsContract.deleteDocument(cr, DocumentsContract.buildDocumentUriUsingTree(tree, existing.getValue(it))) }
        }
    }
}
