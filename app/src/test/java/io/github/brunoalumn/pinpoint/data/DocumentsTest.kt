package io.github.brunoalumn.pinpoint.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.IOException

class DocumentsTest {
    private var discarded = 0

    private fun save(empty: () -> Boolean, failure: Exception? = null, discard: () -> Unit = { discarded++ }) =
        fillOrDiscard(empty, discard) { failure?.let { throw it } }

    @Test fun `only a document made for a failed export is removed`() {
        save({ true })
        assertEquals("written", 0, discarded)
        assertThrows(BackupException::class.java) { save({ false }, BackupException("Too large")) }
        assertEquals("held something before", 0, discarded)
        assertThrows(BackupException::class.java) { save({ true }, BackupException("Too large")) }
        assertEquals(1, discarded)
    }

    @Test fun `a storage app that refuses does not hide why the export failed`() {
        assertThrows(BackupException::class.java) { save({ throw SecurityException() }, BackupException("Too large")) }
        assertEquals("not known to be empty", 0, discarded)
        assertThrows(IOException::class.java) { save({ true }, IOException()) { throw UnsupportedOperationException() } }
    }
}
