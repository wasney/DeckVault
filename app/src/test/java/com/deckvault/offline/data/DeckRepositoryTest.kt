package com.deckvault.offline.data

import com.deckvault.offline.model.SavedDeck
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class DeckRepositoryTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun makeDeck(id: String, title: String, category: String = "", savedAt: Long = 1000L) = SavedDeck(
        id = id,
        title = title,
        sourceUrl = "https://example.com/$id/",
        baseDirUrl = "https://example.com/$id/",
        entryFile = "index.html",
        fileCount = 1,
        totalBytes = 1024L,
        savedAtMillis = savedAt,
        category = category
    )

    @Test
    fun `folder CRUD, deduplication, reserved names, rename, and safe delete`() {
        val repo = DeckRepository(tempFolder.newFolder("repo"))

        assertNull(repo.addFolder(""))
        assertNull(repo.addFolder("All"))
        assertNull(repo.addFolder("uncategorized"))

        val work = repo.addFolder("  Work Decks  ")
        assertEquals("Work Decks", work)
        // Case-insensitive duplicate returns existing canonical casing
        assertEquals("Work Decks", repo.addFolder("work decks"))
        assertEquals(listOf("Work Decks"), repo.getFolders())

        val site = makeDeck(id = "d1", title = "Sales Deck", category = "Work Decks", savedAt = 2000L)
        val siteDir = repo.getDeckDir("d1").apply { mkdirs() }
        File(siteDir, "index.html").writeText("<html>hi</html>")
        repo.upsertDeck(site)

        val game = makeDeck(id = "d2", title = "Retro Game", category = "Flash Games", savedAt = 3000L)
        repo.upsertDeck(game)
        assertEquals(listOf("Flash Games", "Work Decks"), repo.getFolders())

        // Cannot rename to reserved or colliding folder name
        assertFalse(repo.renameFolder("Work Decks", "All"))
        assertFalse(repo.renameFolder("Work Decks", "flash games"))

        // Rename propagates to decks
        assertTrue(repo.renameFolder("Work Decks", "Presentations"))
        assertEquals("Presentations", repo.getDeckById("d1")?.category)
        assertEquals(listOf("Flash Games", "Presentations"), repo.getFolders())

        // Delete folder moves sites to Uncategorized without deleting site files
        assertTrue(repo.deleteFolder("Presentations"))
        assertEquals("", repo.getDeckById("d1")?.category)
        assertTrue(File(siteDir, "index.html").exists())
        assertEquals(listOf("Flash Games"), repo.getFolders())

        // Move deck into existing or new folder
        repo.setDeckCategory("d1", "Reference Docs")
        assertEquals("Reference Docs", repo.getDeckById("d1")?.category)
        assertEquals(listOf("Flash Games", "Reference Docs"), repo.getFolders())

        // Move back to Uncategorized
        repo.setDeckCategory("d1", "")
        assertEquals("", repo.getDeckById("d1")?.category)
    }

    @Test
    fun `formatBytes uses stable US locale`() {
        assertEquals("512 B", DeckRepository.formatBytes(512L))
        assertEquals("1.5 KB", DeckRepository.formatBytes(1536L))
        assertEquals("2.0 MB", DeckRepository.formatBytes(2L * 1024L * 1024L))
        assertEquals("1.00 GB", DeckRepository.formatBytes(1024L * 1024L * 1024L))
    }

    @Test
    fun `recalculateDeckStats updates count and bytes accurately`() {
        val repo = DeckRepository(tempFolder.newFolder("stats_repo"))
        val deck = makeDeck("s1", "Docs")
        val dir = repo.getDeckDir("s1").apply { mkdirs() }
        File(dir, "index.html").writeText("0123456789")
        File(dir, "app.js").writeText("abc")
        repo.upsertDeck(deck)

        val updated = repo.recalculateDeckStats("s1")
        assertEquals(2, updated?.fileCount)
        assertEquals(13L, updated?.totalBytes)
    }
}
