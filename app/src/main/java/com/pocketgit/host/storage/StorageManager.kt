package com.pocketgit.host.storage

import android.content.Context
import android.os.StatFs
import com.pocketgit.host.data.LfsObjectEntity
import com.pocketgit.host.data.PocketGitDatabase
import com.pocketgit.host.data.RepoEntity
import java.io.File
import java.util.concurrent.atomic.AtomicLong

// How long a storage measurement may be reused.
private const val MEASURE_CACHE_NANOS = 3_000_000_000L

/**
 * PocketGit keeps all hosted bytes in its app-private working store:
 *
 *   filesDir/repos           bare git repositories (JGit needs real paths)
 *   filesDir/release-assets  uploaded release assets
 *   filesDir/lfs             Git LFS objects, sharded by repo id
 *
 * The old "SAF folder mirror" was removed in v1.2: it was a best-effort,
 * never-restored copy that could go stale and gave a false sense of safety.
 * Replica pairing (and the web ZIP download) are the supported copies.
 */
class StorageManager(private val context: Context) {
    val workingRoot: File = File(context.filesDir, "repos").apply { mkdirs() }
    val assetsRoot: File = File(context.filesDir, "release-assets").apply { mkdirs() }
    val lfsRoot: File = File(context.filesDir, "lfs").apply { mkdirs() }

    fun freeBytes(): Long = runCatching { StatFs(context.filesDir.path).availableBytes }.getOrDefault(0L)

    fun workingPath(owner: String, repo: String): String =
        File(workingRoot, "$owner/$repo.git").absolutePath

    private val measuredAt = AtomicLong(Long.MIN_VALUE / 4)
    @Volatile private var lastMeasurement: StorageUsage? = null

    /**
     * [measureStorage], but reused for a few seconds: measuring walks every
     * repository, and the dashboard asks on each refresh.
     */
    suspend fun measure(db: PocketGitDatabase): StorageUsage {
        val cached = lastMeasurement
        if (cached != null && System.nanoTime() - measuredAt.get() < MEASURE_CACHE_NANOS) return cached
        return measureStorage(this, db).also {
            lastMeasurement = it
            measuredAt.set(System.nanoTime())
        }
    }
}

data class RepoUsage(
    val repoId: Long,
    val owner: String,
    val name: String,
    val gitBytes: Long,
    val lfsCount: Int,
    val lfsBytes: Long,
)

data class StorageUsage(
    val repoCount: Int,
    val gitBytes: Long,
    val lfsCount: Int,
    val lfsBytes: Long,
    val assetsBytes: Long,
    val freeBytes: Long,
    val repos: List<RepoUsage>,
)

fun File.directoryBytes(): Long = walkTopDown().filter { it.isFile }.sumOf { it.length() }

/**
 * Measures the local store for the phone storage dashboard. Runs file walks
 * and small Room queries; call it from Dispatchers.IO.
 */
suspend fun measureStorage(storage: StorageManager, db: PocketGitDatabase): StorageUsage {
    val repos = db.repos().all()
    val lfs = db.lfsObjects().all().groupBy { it.repoId }
    // Owners looked up once, not per repository.
    val orgs = db.orgs().all().associateBy { it.id }
    val users = db.users().all().associateBy { it.id }
    val usages = repos.map { repo: RepoEntity ->
        val owner = if (repo.ownerOrgId != null) orgs[repo.ownerOrgId]?.name.orEmpty()
        else users[repo.ownerId]?.username.orEmpty()
        val dir = File(storage.workingRoot, "$owner/${repo.name}.git")
        val objects: List<LfsObjectEntity> = lfs[repo.id].orEmpty()
        RepoUsage(
            repoId = repo.id,
            owner = owner,
            name = repo.name,
            gitBytes = if (dir.isDirectory) dir.directoryBytes() else 0L,
            lfsCount = objects.size,
            lfsBytes = objects.sumOf { it.size },
        )
    }.sortedByDescending { it.gitBytes + it.lfsBytes }
    val assetsBytes = storage.assetsRoot.listFiles()?.sumOf { if (it.isDirectory) it.directoryBytes() else it.length() } ?: 0L
    return StorageUsage(
        repoCount = repos.size,
        gitBytes = usages.sumOf { it.gitBytes },
        lfsCount = lfs.values.sumOf { it.size },
        lfsBytes = lfs.values.sumOf { list -> list.sumOf { it.size } },
        assetsBytes = assetsBytes,
        freeBytes = storage.freeBytes(),
        repos = usages,
    )
}
