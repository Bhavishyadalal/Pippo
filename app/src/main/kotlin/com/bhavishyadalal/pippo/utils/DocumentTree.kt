// DocumentTree.kt

package com.bhavishyadalal.pippo.utils

import android.content.ContentResolver
import android.net.Uri
import android.provider.DocumentsContract
import java.io.IOException
import java.io.OutputStream
import java.security.DigestOutputStream
import java.security.MessageDigest
import java.util.UUID

// characters most file systems refuse in a name, plus anything invisible
private val BadNameChars = Regex("[\\\\/:*?\"<>|\\p{Cntrl}]")

// a folder the user picked in the system picker, filled with plain documentscontract calls; each folder is listed once and remembered
class DocumentTree(private val resolver: ContentResolver, private val tree: Uri) {
    val rootId: String = DocumentsContract.getTreeDocumentId(tree)
    private val listed = HashMap<String, MutableMap<String, String>>()

    // the folder called [name] inside [parentId], made if it isn't there yet
    fun folder(parentId: String, name: String): String {
        val children = childrenOf(parentId)
        children[name]?.let { return it }
        val uri = DocumentsContract.createDocument(resolver, documentUri(parentId), DocumentsContract.Document.MIME_TYPE_DIR, name)
            ?: throw IOException("couldn't make the folder $name")
        val id = DocumentsContract.getDocumentId(uri)
        children[name] = id
        return id
    }

    // writes a file called [name] inside [parentId], replacing one that's already there so an export run twice stays tidy
    fun write(parentId: String, name: String, block: (OutputStream) -> Unit) {
        val children = childrenOf(parentId)
        val old = children[name]?.let(::documentUri)
        val temporaryName = if (old == null) name else ".export-${UUID.randomUUID()}"
        // a generic type, so the provider never tacks a second extension onto the name
        var uri = DocumentsContract.createDocument(resolver, documentUri(parentId), "application/octet-stream", temporaryName)
            ?: throw IOException("couldn't make the file $name")
        var backup: Uri? = null
        var promoted = false
        try {
            val stream = resolver.openOutputStream(uri, "w") ?: throw IOException("couldn't open $name")
            stream.buffered(256 * 1024).use(block)
            if (old != null) {
                // Only rename the original after the complete replacement has been closed.
                // Providers without rename support fail here with the original still intact.
                backup = DocumentsContract.renameDocument(resolver, old, ".export-backup-${UUID.randomUUID()}")
                    ?: throw IOException("this folder cannot safely replace $name")
                uri = DocumentsContract.renameDocument(resolver, uri, name)
                    ?: throw IOException("couldn't finish replacing $name")
            }
            promoted = true
            children[name] = DocumentsContract.getDocumentId(uri)
            backup?.let { runCatching { DocumentsContract.deleteDocument(resolver, it) } }
        } catch (error: Throwable) {
            if (!promoted) {
                runCatching { DocumentsContract.deleteDocument(resolver, uri) }
                backup?.let {
                    // If rollback is refused, keep the original bytes under the backup name.
                    runCatching { DocumentsContract.renameDocument(resolver, it, name) }
                }
            }
            // A provider can change document IDs on rename; list again before another write.
            listed.remove(parentId)
            throw error
        }
    }

    /** Publish a completed file once without replacing a document already in the chosen folder. */
    fun writeNew(parentId: String, name: String, block: (OutputStream) -> Unit) {
        val directoryKey = tree.authority to parentId
        val lock = exportLocks[(directoryKey.hashCode() and Int.MAX_VALUE) % exportLocks.size]
        synchronized(lock) {
            listed.remove(parentId)
            writeNewInDirectory(parentId, name, block)
        }
    }

    private fun writeNewInDirectory(parentId: String, name: String, block: (OutputStream) -> Unit) {
        val children = childrenOf(parentId)
        children[name]?.let { existing ->
            // A retry can reuse the existing document only if it contains the exact intended bytes.
            // Never overwrite a user's file if the name collides.
            val expected = MessageDigest.getInstance("SHA-256")
            DigestOutputStream(object : OutputStream() {
                override fun write(b: Int) = Unit
                override fun write(b: ByteArray, off: Int, len: Int) = Unit
            }, expected).use(block)
            val actual = MessageDigest.getInstance("SHA-256")
            val input = resolver.openInputStream(documentUri(existing))
                ?: throw IOException("Couldn't read the existing export")
            input.use {
                val buffer = ByteArray(256 * 1024)
                while (true) {
                    val count = it.read(buffer)
                    if (count < 0) break
                    actual.update(buffer, 0, count)
                }
            }
            if (!MessageDigest.isEqual(expected.digest(), actual.digest())) {
                throw IOException("An existing export has different contents; choose another folder")
            }
            return
        }
        // A previous partial may belong to another worker or another app.
        val temporaryName = ".pippo-${UUID.randomUUID()}.partial"
        val temp = DocumentsContract.createDocument(
            resolver, documentUri(parentId), "application/octet-stream", temporaryName,
        ) ?: throw IOException("Couldn't create a temporary document")
        var owned = temp
        var published = false
        try {
            val output = resolver.openOutputStream(temp, "w") ?: throw IOException("Couldn't open the document")
            output.buffered(256 * 1024).use(block)
            // The folder may have changed while the bytes were being written.
            listed.remove(parentId)
            val currentChildren = childrenOf(parentId)
            if (currentChildren.containsKey(name)) {
                throw IOException("A document with this name appeared during export; retry or choose another folder")
            }
            val result = DocumentsContract.renameDocument(resolver, temp, name)
                ?: throw IOException("This folder cannot publish a completed file")
            owned = result
            val actualName = resolver.query(
                result, arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME), null, null, null,
            )?.use { cursor -> if (cursor.moveToFirst()) cursor.getString(0) else null }
            if (actualName != name) throw IOException("The folder provider changed the export name")
            published = true
            currentChildren[name] = DocumentsContract.getDocumentId(result)
        } finally {
            if (!published) {
                listed.remove(parentId)
                runCatching { DocumentsContract.deleteDocument(resolver, owned) }
            }
        }
    }

    /** A strict lookup for download cleanup, where an unreadable folder must fail. */
    internal fun findDocument(name: String): Uri? {
        val query = DocumentsContract.buildChildDocumentsUriUsingTree(tree, rootId)
        val columns = arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME)
        val cursor = resolver.query(query, columns, null, null, null)
            ?: throw IOException("Couldn't read the download folder")
        cursor.use {
            while (it.moveToNext()) {
                if (it.getString(1) == name) return documentUri(it.getString(0))
            }
            if (it.extras.getBoolean(DocumentsContract.EXTRA_LOADING)) {
                throw IOException("The download folder is still loading")
            }
        }
        return null
    }

    private fun documentUri(id: String): Uri = DocumentsContract.buildDocumentUriUsingTree(tree, id)

    private fun childrenOf(parentId: String): MutableMap<String, String> = listed.getOrPut(parentId) {
        val out = HashMap<String, String>()
        val query = DocumentsContract.buildChildDocumentsUriUsingTree(tree, parentId)
        val columns = arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME)
        val cursor = resolver.query(query, columns, null, null, null)
            ?: throw IOException("Couldn't read the destination folder")
        cursor.use {
            while (it.moveToNext()) {
                val id = it.getString(0) ?: continue
                val name = it.getString(1) ?: continue
                out[name] = id
            }
            if (it.extras.getBoolean(DocumentsContract.EXTRA_LOADING)) {
                throw IOException("The destination folder is still loading")
            }
        }
        out
    }

    companion object {
        private val exportLocks = Array(32) { Any() }

        // a name any drive takes: no slashes or colons, no trailing dots, not too long
        fun safeName(raw: String, fallback: String): String {
            val cleaned = raw.replace(BadNameChars, " ").replace(Regex("\\s+"), " ").trim().trimEnd('.', ' ')
            return cleaned.take(120).trim().ifEmpty { fallback }
        }
    }
}
