package com.pocketgit.host.storage

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import androidx.documentfile.provider.DocumentFile
import com.pocketgit.host.data.SettingsDao
import java.io.File
import java.io.IOException

/**
 * Two-tier storage (see ARCHITECTURE.md):
 *  - working store: app-private filesDir/repos (JGit needs real File paths)
 *  - SAF folder: user-picked shared folder, mirrored to/from the working store
 *    via DocumentFile copies. Mirroring is best-effort and never fails a git op.
 */
class StorageManager(
    private val context: Context,
    private val settings: SettingsDao,
) {
    val workingRoot: File = File(context.filesDir, "repos").apply { mkdirs() }
    val assetsRoot: File = File(context.filesDir, "release-assets").apply { mkdirs() }

    companion object {
        const val KEY_SAF_URI = "storage.saf_uri"
        const val KEY_SAF_LABEL = "storage.saf_label"
    }

    suspend fun safUri(): Uri? {
        val raw = settings.get(KEY_SAF_URI) ?: return null
        return runCatching { Uri.parse(raw) }.getOrNull()
    }

    suspend fun safLabel(): String? = settings.get(KEY_SAF_LABEL)

    suspend fun setSafFolder(uri: Uri, label: String) {
        try {
            context.contentResolver.takePersistableUriPermission(
                uri,
                android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION or android.content.Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
            )
        } catch (_: SecurityException) {
            // Persistable permission may not be grantable in some contexts; the
            // grant still works for the current process. Mirror attempts will
            // report failure in the GUI rather than crashing.
        }
        settings.put(com.pocketgit.host.data.SettingEntity(KEY_SAF_URI, uri.toString()))
        settings.put(com.pocketgit.host.data.SettingEntity(KEY_SAF_LABEL, label))
    }

    suspend fun clearSafFolder() {
        settings.put(com.pocketgit.host.data.SettingEntity(KEY_SAF_URI, ""))
        settings.put(com.pocketgit.host.data.SettingEntity(KEY_SAF_LABEL, ""))
    }

    private suspend fun safRoot(): DocumentFile? {
        val uri = safUri() ?: return null
        return DocumentFile.fromTreeUri(context, uri)
    }

    /**
     * Mirrors a bare repo directory into the SAF folder at
     * `<saf>/<owner>/<repo>.git`. Returns true on success, false when no SAF
     * folder is set or the copy fails (never throws).
     */
    suspend fun mirrorRepo(owner: String, repo: String): Boolean = runCatching {
        val root = safRoot() ?: return false
        val src = File(workingRoot, "$owner/$repo.git")
        if (!src.isDirectory) return false
        val ownerDir = ensureDir(root, owner)
        val destDir = ensureDir(ownerDir, "$repo.git")
        copyTree(src, destDir)
        true
    }.getOrDefault(false)

    suspend fun mirrorFile(relativePath: String, source: File): Boolean = runCatching {
        val root = safRoot() ?: return false
        val parts = relativePath.split('/').filter { it.isNotEmpty() }
        var dir = root
        for (part in parts.dropLast(1)) dir = ensureDir(dir, part)
        val name = parts.last()
        val existing = dir.findFile(name)
        if (existing != null && existing.exists()) existing.delete()
        val dest = dir.createFile("application/octet-stream", name) ?: return false
        context.contentResolver.openOutputStream(dest.uri)?.use { out ->
            source.inputStream().use { it.copyTo(out) }
        } ?: return false
        true
    }.getOrDefault(false)

    /** Copies SAF `<owner>/<repo>.git` back into the working store if missing. */
    suspend fun restoreRepoFromSaf(owner: String, repo: String): Boolean = runCatching {
        val root = safRoot() ?: return false
        val dest = File(workingRoot, "$owner/$repo.git")
        if (dest.exists()) return false
        val srcDir = root.findFile(owner)?.findFile("$repo.git") ?: return false
        dest.parentFile?.mkdirs()
        dest.mkdirs()
        copyDocumentTree(srcDir, dest)
        true
    }.getOrDefault(false)

    private fun ensureDir(parent: DocumentFile, name: String): DocumentFile {
        val existing = parent.findFile(name)
        if (existing != null && existing.isDirectory) return existing
        return parent.createDirectory(name) ?: throw IOException("Cannot create SAF directory $name")
    }

    private fun copyTree(src: File, dest: DocumentFile) {
        for (child in src.listFiles().orEmpty()) {
            if (child.isDirectory) {
                copyTree(child, ensureDir(dest, child.name))
            } else {
                val existing = dest.findFile(child.name)
                if (existing != null && existing.exists()) existing.delete()
                val fileDoc = dest.createFile("application/octet-stream", child.name)
                    ?: throw IOException("Cannot create SAF file ${child.name}")
                context.contentResolver.openOutputStream(fileDoc.uri)?.use { out ->
                    child.inputStream().use { it.copyTo(out) }
                } ?: throw IOException("Cannot open SAF file ${child.name} for writing")
            }
        }
    }

    private fun copyDocumentTree(src: DocumentFile, dest: File) {
        for (child in src.listFiles()) {
            if (child.isDirectory) {
                val sub = File(dest, child.name).apply { mkdirs() }
                copyDocumentTree(child, sub)
            } else {
                context.contentResolver.openInputStream(child.uri)?.use { input ->
                    File(dest, child.name).outputStream().use { input.copyTo(it) }
                }
            }
        }
    }

    fun workingPath(owner: String, repo: String): String =
        File(workingRoot, "$owner/$repo.git").absolutePath

}
