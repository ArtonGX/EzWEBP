package com.artongx.ezwebp

import com.artongx.ezwebp.data.LibraryRepository
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class LibraryFavoritesTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun favoritesStaySyncedAcrossRenameMoveAndDelete() {
        val repo = LibraryRepository(tempFolder.newFolder("library"))
        val src = tempFolder.newFile("sample.webp").apply { writeBytes(byteArrayOf(1, 2, 3, 4)) }

        val saved = repo.saveToLibrary(src, "cat", "", "webp")
        assertTrue(repo.toggleFavorite(saved.relativePath))
        assertEquals(1, repo.scan().favoritesCount)

        val renamed = repo.renameItem(saved.relativePath, "happy_cat")
        assertTrue(repo.scan().items.first { it.relativePath == renamed.relativePath }.isFavorite)

        repo.createFolder("memes")
        val movedPaths = repo.moveItems(listOf(renamed.relativePath), "memes")
        assertEquals(listOf("memes/happy_cat.webp"), movedPaths)
        assertTrue(repo.scan().items.first { it.relativePath == "memes/happy_cat.webp" }.isFavorite)

        repo.renameFolder("memes", "reactions")
        assertTrue(repo.scan().items.first { it.relativePath == "reactions/happy_cat.webp" }.isFavorite)

        repo.deleteItems(listOf("reactions/happy_cat.webp"))
        assertEquals(0, repo.scan().favoritesCount)
        assertFalse(repo.scan().items.any { it.isFavorite })
    }
}
