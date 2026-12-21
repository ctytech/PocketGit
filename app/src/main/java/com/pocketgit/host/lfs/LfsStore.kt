package com.pocketgit.host.lfs

import com.pocketgit.host.data.LfsObjectDao
import com.pocketgit.host.data.LfsObjectEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest

const val LFS_MAX_OBJECT_BYTES = 100L * 1024L * 1024L
private val LFS_OID = Regex("^[0-9a-f]{64}$")

class LfsObjectTooLargeException(val limit: Long) : IOException("LFS object exceeds the ${limit / (1024 * 1024)} MB limit")
class LfsObjectMismatchException(message: String) : IOException(message)

fun isValidLfsOid(oid: String): Boolean = LFS_OID.matches(oid)

/**
 * Git LFS object store. Git stores only small pointer files; bytes are
 * addressed by their SHA-256 content id and live under files/lfs/<repoId>.
 * The database row is metadata so snapshots can tell replicas what to fetch.
 */
class LfsStore(
    private val root: File,
    private val dao: LfsObjectDao,
    val maxObjectBytes: Long = LFS_MAX_OBJECT_BYTES,
) {
    init { root.mkdirs() }

    fun objectFile(repoId: Long, oid: String): File = File(File(root, repoId.toString()), oid)

    suspend fun record(repoId: Long, oid: String): LfsObjectEntity? = dao.find(repoId, oid)

    suspend fun isAvailable(repoId: Long, oid: String): Boolean =
        dao.find(repoId, oid) != null && objectFile(repoId, oid).isFile

    /**
     * Streams an upload to a temp file while hashing it. The object becomes
     * visible only after both the declared oid and the size limit check pass.
     */
    suspend fun upload(repoId: Long, oid: String, input: InputStream): Long = withContext(Dispatchers.IO) {
        require(isValidLfsOid(oid)) { "Invalid LFS object id" }
        val dir = File(root, repoId.toString()).apply { mkdirs() }
        val tmp = File.createTempFile("upload-", ".part", dir)
        val digest = MessageDigest.getInstance("SHA-256")
        var total = 0L
        try {
            input.use { source ->
                tmp.outputStream().use { out ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        val n = source.read(buf)
                        if (n < 0) break
                        total += n
                        if (total > maxObjectBytes) throw LfsObjectTooLargeException(maxObjectBytes)
                        digest.update(buf, 0, n)
                        out.write(buf, 0, n)
                    }
                }
            }
            val actual = digest.digest().joinToString("") { "%02x".format(it) }
            if (actual != oid) throw LfsObjectMismatchException("LFS object hash mismatch: expected $oid, got $actual")
            val dest = File(dir, oid)
            if (dest.exists()) dest.delete()
            if (!tmp.renameTo(dest)) {
                tmp.copyTo(dest, overwrite = true)
                tmp.delete()
            }
            val existing = dao.find(repoId, oid)
            dao.insert(LfsObjectEntity(repoId = repoId, oid = oid, size = total, createdAt = existing?.createdAt ?: System.currentTimeMillis()))
            total
        } finally {
            if (tmp.exists()) tmp.delete()
        }
    }

    suspend fun deleteForRepo(repoId: Long) {
        dao.deleteForRepo(repoId)
        withContext(Dispatchers.IO) { File(root, repoId.toString()).deleteRecursively() }
    }

    companion object {
        fun sha256Hex(bytes: ByteArray): String =
            MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
    }
}
