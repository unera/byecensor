package ru.uvw.byecensor

import org.junit.Assert.assertEquals
import org.junit.Test
import ru.uvw.byecensor.logic.JournalExport

class JournalExportTest {
    @Test
    fun `safe path strips separators and dot-dot`() {
        assertEquals("DSH/sub" to "j.txt", JournalExport.safePath("DSH/../sub", "../j.txt"))
        assertEquals("" to "byecensor-journal.txt", JournalExport.safePath("..", ".."))
        assertEquals("a/b" to "b.txt", JournalExport.safePath("a\\b", "c/b.txt"))
    }
}
