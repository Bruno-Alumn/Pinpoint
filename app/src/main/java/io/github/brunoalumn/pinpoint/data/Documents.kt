package io.github.brunoalumn.pinpoint.data

import android.content.ContentResolver
import android.net.Uri
import android.provider.DocumentsContract
import java.io.IOException
import java.io.OutputStream

/**
 * Lets [write] fill the document the user chose. The picker creates it empty beforehand, so if nothing
 * can be written it is removed again. A document that already held something is never removed.
 */
internal fun ContentResolver.fillDocument(uri: Uri, write: (open: () -> OutputStream) -> Unit) = fillOrDiscard(
    isEmpty = { isEmpty(uri) },
    discard = { DocumentsContract.deleteDocument(this, uri) },
) { write { openOutputStream(uri, "wt") ?: throw IOException() } }

internal fun ContentResolver.discardIfEmpty(uri: Uri) {
    quietly { if (isEmpty(uri)) DocumentsContract.deleteDocument(this, uri) }
}

private fun ContentResolver.isEmpty(uri: Uri) = openFileDescriptor(uri, "r")?.use { it.statSize } == 0L

internal inline fun fillOrDiscard(isEmpty: () -> Boolean, discard: () -> Unit, write: () -> Unit) {
    // Asked first: afterwards, a document that lost its contents would look new as well.
    val created = quietly(isEmpty) == true
    try {
        write()
    } catch (e: Exception) {
        if (created) quietly(discard)
        throw e
    }
}

/** Storage apps may refuse either question in ways of their own, which must not hide the actual failure. */
internal inline fun <T> quietly(block: () -> T): T? = try {
    block()
} catch (_: Exception) {
    null
}
