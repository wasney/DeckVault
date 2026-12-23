package com.deckvault.offline.data

import android.content.Context
import com.deckvault.offline.model.SavedDeck
import org.json.JSONArray
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.Locale

class DeckRepository(private val rootDir: File) {

    constructor(context: Context) : this(context.filesDir)

    private val decksRoot: File
        get() = File(rootDir, "decks").apply { if (!exists()) mkdirs() }

    private val indexFile: File
        get() = File(rootDir, "decks_index.json")

    private val foldersFile: File
        get() = File(rootDir, "folders_index.json")

    fun getDeckDir(deckId: String): File = File(decksRoot, deckId)

    fun getAllDecks(): List<SavedDeck> = synchronized(repoLock) {
        readDecksLocked()
    }

    fun getDeckById(deckId: String): SavedDeck? = synchronized(repoLock) {
        readDecksLocked().firstOrNull { it.id == deckId }
    }

    fun upsertDeck(deck: SavedDeck) = synchronized(repoLock) {
        val current = readDecksLocked().filterNot { it.id == deck.id }.toMutableList()
        current.add(0, deck)
        saveListLocked(current)
        if (deck.category.isNotBlank() && !isReservedFolderName(deck.category)) {
            ensureFolderLocked(deck.category)
        }
    }

    fun renameDeck(deckId: String, newTitle: String) = synchronized(repoLock) {
        val current = readDecksLocked().toMutableList()
        val idx = current.indexOfFirst { it.id == deckId }
        val trimmed = newTitle.trim()
        if (idx >= 0 && trimmed.isNotEmpty()) {
            current[idx] = current[idx].copy(title = trimmed)
            saveListLocked(current)
        }
    }

    fun setDeckCategory(deckId: String, category: String) = synchronized(repoLock) {
        val current = readDecksLocked().toMutableList()
        val idx = current.indexOfFirst { it.id == deckId }
        if (idx < 0) return@synchronized
        val trimmed = category.trim()
        val resolved = if (trimmed.isEmpty()) {
            ""
        } else if (isReservedFolderName(trimmed)) {
            return@synchronized
        } else {
            ensureFolderLocked(trimmed)
        }
        current[idx] = current[idx].copy(category = resolved)
        saveListLocked(current)
    }

    fun deleteDeck(deckId: String) = synchronized(repoLock) {
        val updated = readDecksLocked().filterNot { it.id == deckId }
        saveListLocked(updated)
        getDeckDir(deckId).deleteRecursively()
    }

    fun recalculateDeckStats(deckId: String): SavedDeck? = synchronized(repoLock) {
        val current = readDecksLocked().toMutableList()
        val idx = current.indexOfFirst { it.id == deckId }
        if (idx < 0) return@synchronized null
        val dir = getDeckDir(deckId)
        var count = 0
        var bytes = 0L
        dir.walkTopDown().filter { it.isFile }.forEach {
            count++
            bytes += it.length()
        }
        val updated = current[idx].copy(fileCount = count, totalBytes = bytes)
        current[idx] = updated
        saveListLocked(current)
        updated
    }

    fun getFolders(): List<String> = synchronized(repoLock) {
        val merged = LinkedHashMap<String, String>()
        readStoredFoldersLocked().forEach { folder ->
            val trimmed = folder.trim()
            if (!isReservedFolderName(trimmed)) {
                merged.putIfAbsent(trimmed.lowercase(Locale.US), trimmed)
            }
        }
        readDecksLocked().forEach { deck ->
            val cat = deck.category.trim()
            if (!isReservedFolderName(cat)) {
                merged.putIfAbsent(cat.lowercase(Locale.US), cat)
            }
        }
        merged.values.sortedWith(String.CASE_INSENSITIVE_ORDER)
    }

    fun addFolder(name: String): String? = synchronized(repoLock) {
        val trimmed = name.trim()
        if (isReservedFolderName(trimmed)) return@synchronized null
        ensureFolderLocked(trimmed)
    }

    fun renameFolder(oldName: String, newName: String): Boolean = synchronized(repoLock) {
        val oldTrim = oldName.trim()
        val newTrim = newName.trim()
        if (oldTrim.isEmpty() || isReservedFolderName(newTrim)) return@synchronized false

        val folders = readMergedFoldersLocked()
        val oldKey = oldTrim.lowercase(Locale.US)
        val newKey = newTrim.lowercase(Locale.US)
        if (folders.none { it.lowercase(Locale.US) == oldKey }) return@synchronized false
        if (newKey != oldKey && folders.any { it.lowercase(Locale.US) == newKey }) {
            return@synchronized false
        }

        val updatedFolders = LinkedHashMap<String, String>()
        folders.forEach { folder ->
            if (folder.lowercase(Locale.US) == oldKey) {
                updatedFolders[newKey] = newTrim
            } else {
                updatedFolders.putIfAbsent(folder.lowercase(Locale.US), folder)
            }
        }
        saveFoldersLocked(updatedFolders.values.sortedWith(String.CASE_INSENSITIVE_ORDER))

        val decks = readDecksLocked()
        var decksChanged = false
        val updatedDecks = decks.map { deck ->
            if (deck.category.trim().lowercase(Locale.US) == oldKey) {
                decksChanged = true
                deck.copy(category = newTrim)
            } else {
                deck
            }
        }
        if (decksChanged) {
            saveListLocked(updatedDecks)
        }
        true
    }

    fun deleteFolder(name: String): Boolean = synchronized(repoLock) {
        val targetTrim = name.trim()
        if (targetTrim.isEmpty()) return@synchronized false
        val targetKey = targetTrim.lowercase(Locale.US)

        val stored = readStoredFoldersLocked()
        val remainingStored = stored.filterNot { it.lowercase(Locale.US) == targetKey }
        val storedRemoved = remainingStored.size != stored.size

        val decks = readDecksLocked()
        var decksUpdated = false
        val updatedDecks = decks.map { deck ->
            if (deck.category.trim().lowercase(Locale.US) == targetKey) {
                decksUpdated = true
                deck.copy(category = "")
            } else {
                deck
            }
        }

        if (!storedRemoved && !decksUpdated) return@synchronized false
        if (storedRemoved) {
            saveFoldersLocked(remainingStored.sortedWith(String.CASE_INSENSITIVE_ORDER))
        }
        if (decksUpdated) {
            saveListLocked(updatedDecks)
        }
        true
    }

    private fun ensureFolderLocked(trimmed: String): String {
        val stored = readStoredFoldersLocked().toMutableList()
        val key = trimmed.lowercase(Locale.US)
        val existingStored = stored.firstOrNull { it.lowercase(Locale.US) == key }
        if (existingStored != null) return existingStored
        stored.add(trimmed)
        saveFoldersLocked(stored.sortedWith(String.CASE_INSENSITIVE_ORDER))
        return trimmed
    }

    private fun readMergedFoldersLocked(): List<String> {
        val merged = LinkedHashMap<String, String>()
        readStoredFoldersLocked().forEach { f ->
            if (!isReservedFolderName(f)) {
                merged.putIfAbsent(f.lowercase(Locale.US), f)
            }
        }
        readDecksLocked().forEach { d ->
            val cat = d.category.trim()
            if (!isReservedFolderName(cat)) {
                merged.putIfAbsent(cat.lowercase(Locale.US), cat)
            }
        }
        return merged.values.sortedWith(String.CASE_INSENSITIVE_ORDER)
    }

    private fun readDecksLocked(): List<SavedDeck> {
        if (!indexFile.exists()) return emptyList()
        return try {
            val arr = JSONArray(indexFile.readText(Charsets.UTF_8))
            (0 until arr.length())
                .map { SavedDeck.fromJson(arr.getJSONObject(it)) }
                .sortedByDescending { it.savedAtMillis }
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun readStoredFoldersLocked(): List<String> {
        if (!foldersFile.exists()) return emptyList()
        return try {
            val arr = JSONArray(foldersFile.readText(Charsets.UTF_8))
            val unique = LinkedHashMap<String, String>()
            for (i in 0 until arr.length()) {
                val trimmed = arr.optString(i, "").trim()
                if (!isReservedFolderName(trimmed)) {
                    unique.putIfAbsent(trimmed.lowercase(Locale.US), trimmed)
                }
            }
            unique.values.toList()
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun saveListLocked(list: List<SavedDeck>) {
        val arr = JSONArray()
        list.forEach { arr.put(it.toJson()) }
        writeFileAtomically(indexFile, arr.toString(2))
    }

    private fun saveFoldersLocked(folders: List<String>) {
        val arr = JSONArray()
        folders.forEach { arr.put(it) }
        writeFileAtomically(foldersFile, arr.toString(2))
    }

    private fun writeFileAtomically(target: File, content: String) {
        val parent = target.parentFile ?: rootDir
        if (!parent.exists()) parent.mkdirs()
        val temp = File(parent, "${target.name}.tmp")
        temp.writeText(content, Charsets.UTF_8)
        try {
            Files.move(
                temp.toPath(),
                target.toPath(),
                StandardCopyOption.REPLACE_EXISTING,
                StandardCopyOption.ATOMIC_MOVE
            )
        } catch (_: Exception) {
            try {
                Files.move(temp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
            } catch (_: Exception) {
                if (target.exists()) target.delete()
                if (!temp.renameTo(target)) {
                    temp.delete()
                    target.writeText(content, Charsets.UTF_8)
                }
            }
        }
    }

    companion object {
        private val repoLock = Any()

        fun isReservedFolderName(name: String): Boolean {
            val trimmed = name.trim()
            return trimmed.isEmpty() ||
                trimmed.equals("All", ignoreCase = true) ||
                trimmed.equals("Uncategorized", ignoreCase = true)
        }

        fun formatBytes(bytes: Long): String {
            if (bytes < 1024L) return "$bytes B"
            val kb = bytes / 1024.0
            if (kb < 1024.0) return String.format(Locale.US, "%.1f KB", kb)
            val mb = kb / 1024.0
            if (mb < 1024.0) return String.format(Locale.US, "%.1f MB", mb)
            return String.format(Locale.US, "%.2f GB", mb / 1024.0)
        }
    }
}
