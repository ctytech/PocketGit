package com.pocketgit.host.git

import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.compressors.gzip.GzipCompressorInputStream
import org.eclipse.jgit.api.Git
import org.eclipse.jgit.api.MergeCommand
import org.eclipse.jgit.api.MergeResult
import org.eclipse.jgit.api.errors.GitAPIException
import org.eclipse.jgit.api.errors.JGitInternalException
import org.eclipse.jgit.diff.DiffEntry
import org.eclipse.jgit.diff.DiffFormatter
import org.eclipse.jgit.diff.RawText
import org.eclipse.jgit.lib.Constants
import org.eclipse.jgit.lib.FileMode
import org.eclipse.jgit.lib.ObjectId
import org.eclipse.jgit.lib.ObjectInserter
import org.eclipse.jgit.lib.PersonIdent
import org.eclipse.jgit.lib.RefUpdate
import org.eclipse.jgit.lib.Repository
import org.eclipse.jgit.lib.TreeFormatter
import org.eclipse.jgit.merge.MergeStrategy
import org.eclipse.jgit.revwalk.RevCommit
import org.eclipse.jgit.revwalk.RevWalk
import org.eclipse.jgit.revwalk.filter.RevFilter
import org.eclipse.jgit.treewalk.TreeWalk
import org.eclipse.jgit.treewalk.filter.AndTreeFilter
import org.eclipse.jgit.treewalk.filter.PathFilterGroup
import org.eclipse.jgit.treewalk.filter.TreeFilter
import org.eclipse.jgit.transport.PreReceiveHook
import org.eclipse.jgit.transport.PushResult
import org.eclipse.jgit.transport.RefSpec
import org.eclipse.jgit.transport.RemoteRefUpdate
import org.eclipse.jgit.transport.ReceiveCommand
import org.eclipse.jgit.transport.URIish
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.apache.commons.compress.archivers.zip.ZipFile as ZipArchive

data class FileEntry(
    val name: String, val path: String, val isDirectory: Boolean, val size: Long, val sha: String,
)

data class CommitInfo(
    val sha: String, val shortSha: String, val message: String, val shortMessage: String,
    val authorName: String, val authorEmail: String, val authorTime: Long,
    val parentShas: List<String>,
)

data class DiffFile(
    val path: String, val oldPath: String?, val newPath: String?,
    val changeType: String, val patch: String,
    // True when the patch was cut off at the server's size cap.
    val truncated: Boolean = false,
)

data class BranchInfo(val name: String, val sha: String)
data class TagInfo(val name: String, val sha: String)

open class GitException(message: String, cause: Throwable? = null) : Exception(message, cause)

/** The file exists but is too large to preview in the web UI. */
class BlobTooLargeException(val size: Long, val limit: Long) : GitException(
    "File is too large to preview (" + size / (1024 * 1024) + " MB; the limit is " + limit / (1024 * 1024) + " MB)",
)

/** An uploaded archive would expand past the limit; the API answers 413. */
class ArchiveTooLargeException(val limit: Long) : GitException(
    "Archive expands to more than " + limit / (1024 * 1024) + " MB",
)

/** Discards diff output. `OutputStream.nullOutputStream()` only exists from API 33. */
private val discardOutputStream: OutputStream = object : OutputStream() {
    override fun write(b: Int) = Unit
    override fun write(b: ByteArray) = Unit
    override fun write(b: ByteArray, off: Int, len: Int) = Unit
}

/** Collects up to [limit] bytes and remembers whether anything beyond that was dropped. */
private class BoundedOutputStream(private val limit: Int) : OutputStream() {
    private var buffer = ByteArrayOutputStream(limit.coerceAtMost(64 * 1024))
    var truncated = false
        private set

    fun reset() { buffer.reset(); truncated = false }
    fun bytes(): ByteArray = buffer.toByteArray()

    override fun write(b: Int) {
        if (buffer.size() < limit) buffer.write(b) else truncated = true
    }

    override fun write(b: ByteArray, off: Int, len: Int) {
        val room = limit - buffer.size()
        if (room >= len) { buffer.write(b, off, len); return }
        if (room > 0) buffer.write(b, off, room)
        truncated = true
    }
}

/** A tree entry to write: either an object already in the repository, or a blob to stream in. */
private class TreeSource(
    val mode: FileMode,
    private val knownId: ObjectId? = null,
    private val size: Long = 0,
    private val open: (() -> InputStream)? = null,
) {
    private var insertedId: ObjectId? = knownId

    fun objectId(inserter: ObjectInserter): ObjectId {
        insertedId?.let { return it }
        val stream = open?.invoke() ?: throw IllegalStateException("Tree entry without content")
        return stream.use { inserter.insert(Constants.OBJ_BLOB, size, it) }.also { insertedId = it }
    }
}

/**
 * Runs a JGit operation and folds its checked, internal and argument
 * exceptions into GitException, so routes map every git failure to a 4xx
 * with a useful message instead of a 500.
 */
private inline fun <T> gitOp(block: () -> T): T = try {
    block()
} catch (e: GitException) {
    throw e
} catch (e: IOException) {
    throw GitException(e.message ?: "Git I/O failed", e)
} catch (e: GitAPIException) {
    throw GitException(e.message ?: e.javaClass.simpleName, e)
} catch (e: JGitInternalException) {
    throw GitException(e.message ?: e.javaClass.simpleName, e)
} catch (e: IllegalArgumentException) {
    throw GitException(e.message ?: "Invalid git argument", e)
}

/**
 * Bare-repository operations backed by JGit. Pure JVM (java.io.File only),
 * so the whole service is unit-tested on the host.
 */
class GitService(private val root: File, private val maxArchiveExpandedBytes: Long = MAX_ARCHIVE_EXPANDED_BYTES) {

    fun repoDir(owner: String, repo: String): File = File(root, "$owner/$repo.git")

    fun exists(owner: String, repo: String): Boolean = File(repoDir(owner, repo), Constants.HEAD).exists()

    /** Every bare repository on disk as (owner, repo), whether or not the database lists it. */
    fun allRepoDirs(): List<Pair<String, String>> =
        root.listFiles { f -> f.isDirectory }.orEmpty().flatMap { ownerDir ->
            ownerDir.listFiles { f -> f.isDirectory && f.name.endsWith(".git") }.orEmpty()
                .map { ownerDir.name to it.name.removeSuffix(".git") }
        }

    fun createBare(owner: String, repo: String, initializeReadme: Boolean = false, authorName: String = "PocketGit", authorEmail: String = "noreply@pocketgit.local"): File = gitOp {
        val dir = repoDir(owner, repo)
        if (dir.exists()) throw GitException("Repository $owner/$repo already exists")
        dir.parentFile?.mkdirs()
        try {
            Git.init().setBare(true).setDirectory(dir).call().use { }
            // JGit defaults HEAD to refs/heads/master; point it at main.
            File(dir, Constants.HEAD).writeText("ref: ${Constants.R_HEADS}main\n")
            if (initializeReadme) {
                val content = "# $repo\n\nCreated with PocketGit.\n".toByteArray(StandardCharsets.UTF_8)
                commitFiles(owner, repo, mapOf("README.md" to content), "Initial commit", authorName, authorEmail)
            }
        } catch (e: Exception) {
            // Do not leave a half-made directory behind: it would make the
            // name look taken without the database knowing about it.
            dir.deleteRecursively()
            throw e
        }
        dir
    }

    fun delete(owner: String, repo: String) {
        val dir = repoDir(owner, repo)
        if (dir.exists()) dir.deleteRecursively()
    }

    /**
     * Creates a bare fork of [srcOwner]/[srcRepo] at [dstOwner]/[dstRepo],
     * copying all branches and tags. Returns the new repo directory.
     */
    fun forkRepo(srcOwner: String, srcRepo: String, dstOwner: String, dstRepo: String): File = gitOp {
        val src = repoDir(srcOwner, srcRepo)
        val dst = repoDir(dstOwner, dstRepo)
        if (!exists(srcOwner, srcRepo)) throw GitException("Repository $srcOwner/$srcRepo not found")
        if (dst.exists()) throw GitException("Repository $dstOwner/$dstRepo already exists")
        dst.parentFile?.mkdirs()
        val default = runCatching { defaultBranch(srcOwner, srcRepo) }.getOrDefault("main")
        if (listBranches(srcOwner, srcRepo).isEmpty() && listTags(srcOwner, srcRepo).isEmpty()) {
            // Empty source (no commits yet): there is nothing to clone.
            Git.init().setBare(true).setDirectory(dst).call().use { }
        } else {
            Git.cloneRepository().setURI(src.absolutePath).setDirectory(dst)
                .setBare(true).setCloneAllBranches(true).call().use { }
        }
        if (!exists(dstOwner, dstRepo)) throw GitException("Fork failed")
        File(dst, Constants.HEAD).writeText("ref: ${Constants.R_HEADS}$default\n")
        dst
    }

    /**
     * Syncs a fork with its upstream: fetches every upstream branch into
     * the refs/remotes/upstream namespace, then fast-forwards any fork
     * branch that has not diverged. Returns the sorted upstream branch
     * names that were fetched.
     */
    fun syncFork(forkOwner: String, forkRepo: String, upstreamOwner: String, upstreamRepo: String): List<String> = gitOp {
        val upstream = repoDir(upstreamOwner, upstreamRepo)
        if (!exists(forkOwner, forkRepo)) throw GitException("Repository $forkOwner/$forkRepo not found")
        if (!exists(upstreamOwner, upstreamRepo)) throw GitException("Upstream $upstreamOwner/$upstreamRepo not found")
        open(forkOwner, forkRepo).use { repoObj ->
            val remote = repoObj.config.getString("remote", "upstream", "url")
            if (remote != upstream.absolutePath) {
                repoObj.config.setString("remote", "upstream", "url", upstream.absolutePath)
                repoObj.config.setString("remote", "upstream", "fetch", "+refs/heads/*:refs/remotes/upstream/*")
                repoObj.config.save()
            }
            Git.wrap(repoObj).fetch()
                .setRemote("upstream")
                .setRefSpecs(RefSpec("+refs/heads/*:refs/remotes/upstream/*"))
                .call()
        }
        // Fast-forward local branches that are behind and haven't diverged.
        val upstreamBranches = listBranches(upstreamOwner, upstreamRepo).map { it.name }
        for (branch in upstreamBranches) {
            val localSha = resolveCommit(forkOwner, forkRepo, branch)?.name()
            val upstreamSha = resolveCommit(forkOwner, forkRepo, "refs/remotes/upstream/$branch")?.name()
            if (localSha != null && upstreamSha != null && localSha != upstreamSha &&
                isAncestor(forkOwner, forkRepo, localSha, upstreamSha)
            ) {
                open(forkOwner, forkRepo).use { repoObj ->
                    val update = repoObj.updateRef(Constants.R_HEADS + branch)
                    update.setNewObjectId(ObjectId.fromString(upstreamSha))
                    update.setForceUpdate(true)
                    update.update()
                }
            }
        }
        upstreamBranches.sorted()
    }

    /** Full clone of a bare repo, for a merge that needs a working tree. */
    private fun cloneForMerge(bare: File, dir: File): Git =
        Git.cloneRepository().setURI(bare.absolutePath).setDirectory(dir).setCloneAllBranches(true).call()

    /** Fails unless every ref of a merge's push was accepted by the bare repo. */
    private fun verifyPush(results: Iterable<PushResult>) {
        val rejected = results.flatMap { it.remoteUpdates }
            .filter { it.status != RemoteRefUpdate.Status.OK && it.status != RemoteRefUpdate.Status.UP_TO_DATE }
        if (rejected.isNotEmpty()) {
            throw GitException("The merge could not be saved: " +
                rejected.joinToString(", ") { "${it.srcRef} ${it.status}" })
        }
    }

    private fun pushBranch(git: Git, branch: String): PushResult? =
        git.push().setRefSpecs(RefSpec(Constants.R_HEADS + branch + ":" + Constants.R_HEADS + branch)).call().firstOrNull()

    /**
     * Merges [headBranch] from [headOwner]/[headRepo] into [baseBranch] of
     * [baseOwner]/[baseRepo], always as a merge commit (cross-repo merges
     * never fast-forward, matching GitHub behaviour). Returns the merge
     * commit sha. Throws GitException on conflict.
     */
    fun mergeCrossRepo(
        baseOwner: String, baseRepo: String, headOwner: String, headRepo: String,
        baseBranch: String, headBranch: String, authorName: String, authorEmail: String, message: String,
    ): String = gitOp {
        val base = repoDir(baseOwner, baseRepo)
        val head = repoDir(headOwner, headRepo)
        if (!exists(baseOwner, baseRepo)) throw GitException("Repository $baseOwner/$baseRepo not found")
        if (!exists(headOwner, headRepo)) throw GitException("Repository $headOwner/$headRepo not found")
        val tmp = Files.createTempDirectory("pocketgit-xmerge").toFile()
        try {
            cloneForMerge(base, tmp).use { git ->
                git.repository.config.setString("user", null, "name", authorName)
                git.repository.config.setString("user", null, "email", authorEmail)
                git.repository.config.save()
                git.remoteAdd().setName("fork").setUri(URIish(head.absolutePath)).call()
                git.fetch().setRemote("fork")
                    .setRefSpecs(RefSpec("+refs/heads/$headBranch:refs/remotes/fork/$headBranch"))
                    .call()
                git.checkout().setName(baseBranch).call()
                val headRef = git.repository.resolve(Constants.R_REMOTES + "fork/$headBranch")
                    ?: throw GitException("Head branch '$headBranch' not found in $headOwner/$headRepo")
                val result: MergeResult = git.merge()
                    .include(headRef)
                    .setFastForward(MergeCommand.FastForwardMode.NO_FF)
                    .setCommit(true)
                    .setMessage(message)
                    .setStrategy(MergeStrategy.RECURSIVE)
                    .call()
                if (result.mergeStatus == MergeResult.MergeStatus.CONFLICTING) {
                    throw GitException("Merge conflict between $baseBranch and $headBranch")
                }
                val merged = git.repository.resolve(Constants.HEAD) ?: throw GitException("Merge did not produce a commit")
                verifyPush(listOfNotNull(pushBranch(git, baseBranch)))
                merged.name()
            }
        } finally {
            tmp.deleteRecursively()
        }
    }

    /**
     * The changes a pull request shows: everything [headBranch] of
     * [headOwner]/[headRepo] did since it diverged from [baseBranch] of
     * [baseOwner]/[baseRepo] (a three-dot diff, like GitHub). Commits that
     * landed on the base branch afterwards are not part of it. The same
     * repository serves both sides when the owners match.
     */
    fun diffCrossRepo(
        baseOwner: String, baseRepo: String, headOwner: String, headRepo: String,
        baseBranch: String, headBranch: String,
    ): List<DiffFile> = gitOp {
        val base = repoDir(baseOwner, baseRepo)
        val head = repoDir(headOwner, headRepo)
        if (!exists(baseOwner, baseRepo)) throw GitException("Repository $baseOwner/$baseRepo not found")
        if (!exists(headOwner, headRepo)) throw GitException("Repository $headOwner/$headRepo not found")
        if (headOwner == baseOwner && headRepo == baseRepo) {
            open(baseOwner, baseRepo).use { repoObj ->
                RevWalk(repoObj).use { walk ->
                    val baseCommit = parseBranchCommit(repoObj, walk, baseBranch)
                    val headCommit = parseBranchCommit(repoObj, walk, headBranch)
                    renderDiffs(repoObj, forkPointTree(repoObj, walk, baseCommit, headCommit), headCommit.tree)
                }
            }
        } else {
            val tmp = Files.createTempDirectory("pocketgit-xdiff").toFile()
            try {
                // A bare clone is enough: both trees only have to be local.
                Git.cloneRepository().setURI(base.absolutePath).setDirectory(tmp).setBare(true)
                    .setCloneAllBranches(true).call().use { git ->
                    git.remoteAdd().setName("fork").setUri(URIish(head.absolutePath)).call()
                    git.fetch().setRemote("fork")
                        .setRefSpecs(RefSpec("+refs/heads/$headBranch:refs/remotes/fork/$headBranch"))
                        .call()
                    val repoObj = git.repository
                    RevWalk(repoObj).use { walk ->
                        val baseCommit = parseCommitAt(walk, repoObj.resolve("$baseBranch^{commit}"), "Ref '$baseBranch'")
                        val headCommit = parseCommitAt(walk, repoObj.resolve("refs/remotes/fork/$headBranch^{commit}"), "Head branch '$headBranch'")
                        renderDiffs(repoObj, forkPointTree(repoObj, walk, baseCommit, headCommit), headCommit.tree)
                    }
                }
            } finally {
                tmp.deleteRecursively()
            }
        }
    }

    private fun parseCommitAt(walk: RevWalk, id: ObjectId?, what: String): RevCommit {
        if (id == null) throw GitException("$what not found")
        return walk.parseCommit(id)
    }

    private fun parseBranchCommit(repo: Repository, walk: RevWalk, branch: String): RevCommit {
        val id = repo.resolve("$branch^{commit}")
        return parseCommitAt(walk, id, "Branch '$branch'")
    }

    /**
     * The tree the head branch started from: its merge base with the base
     * branch, or the empty tree when the histories are unrelated.
     */
    private fun forkPointTree(repo: Repository, walk: RevWalk, baseCommit: RevCommit, headCommit: RevCommit): ObjectId {
        walk.revFilter = RevFilter.MERGE_BASE
        walk.markStart(listOf(baseCommit, headCommit))
        return walk.first()?.tree ?: emptyTree(repo).let { walk.parseTree(it) }
    }
    fun open(owner: String, repo: String): Repository {
        val dir = repoDir(owner, repo)
        if (!dir.exists()) throw GitException("Repository $owner/$repo not found")
        return org.eclipse.jgit.storage.file.FileRepositoryBuilder.create(dir)
    }

    fun defaultBranch(owner: String, repo: String): String = gitOp {
        open(owner, repo).use { repoObj ->
            val symbolic = repoObj.exactRef(Constants.HEAD)?.target?.name
            symbolic?.removePrefix(Constants.R_HEADS) ?: "main"
        }
    }

    /** Resolve a branch/tag/sha to a commit ObjectId, or null. */
    fun resolveCommit(owner: String, repo: String, ref: String): ObjectId? {
        return try {
            open(owner, repo).use { repoObj ->
                repoObj.resolve("$ref^{commit}")
            }
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Lists one directory level at [path] under [ref]. An empty list means
     * the path is an empty folder, does not exist, or is a file.
     */
    fun listTree(owner: String, repo: String, ref: String, path: String = ""): List<FileEntry> = gitOp {
        val commitId = resolveCommit(owner, repo, ref) ?: throw GitException("Ref '$ref' not found")
        val clean = path.trim('/')
        open(owner, repo).use { repoObj ->
            RevWalk(repoObj).use { walk ->
                val commit = walk.parseCommit(commitId)
                var tree: ObjectId = commit.tree
                if (clean.isNotEmpty()) {
                    // Resolve the folder in O(path components) instead of
                    // walking the whole tree. (A recursive TreeWalk returns
                    // files only, which used to hide every sub-folder.)
                    val folder = TreeWalk.forPath(repoObj, clean, commit.tree) ?: return emptyList()
                    folder.use {
                        if (it.fileMode != FileMode.TREE) return emptyList()
                        tree = it.getObjectId(0)
                    }
                }
                val reader = walk.objectReader
                TreeWalk(repoObj).use { tw ->
                    tw.reset(tree)
                    val result = mutableListOf<FileEntry>()
                    while (tw.next()) {
                        val isDirectory = tw.fileMode == FileMode.TREE
                        val id = tw.getObjectId(0)
                        val size = if (isDirectory) 0L else try { reader.open(id).size } catch (_: IOException) { 0L }
                        result += FileEntry(
                            name = tw.nameString,
                            // The walk starts at the folder, so stitch the full path back on.
                            path = if (clean.isEmpty()) tw.pathString else "$clean/${tw.pathString}",
                            isDirectory = isDirectory,
                            size = size,
                            sha = id.name(),
                        )
                    }
                    result.sortedWith(compareBy<FileEntry> { !it.isDirectory }.thenBy { it.name.lowercase() })
                }
            }
        }
    }

    /** Reads a blob. Returns null if path is not a file at ref; throws [BlobTooLargeException] above [maxBytes]. */
    fun readBlob(owner: String, repo: String, ref: String, path: String, maxBytes: Long = Long.MAX_VALUE): ByteArray? = gitOp {
        val commitId = resolveCommit(owner, repo, ref) ?: return null
        val clean = path.trim('/')
        if (clean.isEmpty()) return null
        open(owner, repo).use { repoObj ->
            RevWalk(repoObj).use { walk ->
                val commit = walk.parseCommit(commitId)
                val entry = TreeWalk.forPath(repoObj, clean, commit.tree) ?: return null
                entry.use {
                    if (it.fileMode == FileMode.TREE) return null
                    val loader = repoObj.open(it.getObjectId(0))
                    if (loader.size > maxBytes) throw BlobTooLargeException(loader.size, maxBytes)
                    loader.getBytes()
                }
            }
        }
    }

    fun listCommits(owner: String, repo: String, ref: String, path: String? = null, limit: Int = 100): List<CommitInfo> = gitOp {
        val commitId = resolveCommit(owner, repo, ref) ?: throw GitException("Ref '$ref' not found")
        val clean = path?.trim('/')?.takeIf { !it.isNullOrBlank() }
        open(owner, repo).use { repoObj ->
            RevWalk(repoObj).use { walk ->
                val commit = walk.parseCommit(commitId)
                if (clean != null) {
                    // Let the walk prune history: only commits that changed
                    // this file or folder are parsed, instead of diffing
                    // every commit's full tree.
                    walk.setTreeFilter(AndTreeFilter.create(PathFilterGroup.createFromStrings(clean), TreeFilter.ANY_DIFF))
                }
                walk.markStart(commit)
                val result = mutableListOf<CommitInfo>()
                for (rev in walk) {
                    if (result.size >= limit) break
                    result += rev.toInfo()
                }
                result
            }
        }
    }

    fun getCommit(owner: String, repo: String, sha: String): CommitInfo = gitOp {
        val id = resolveCommit(owner, repo, sha) ?: throw GitException("Commit '$sha' not found")
        open(owner, repo).use { repoObj ->
            RevWalk(repoObj).use { walk -> walk.parseCommit(id).toInfo() }
        }
    }

    private fun RevCommit.toInfo() = CommitInfo(
        sha = id.name(),
        shortSha = name().take(7),
        message = fullMessage.trimEnd(),
        shortMessage = shortMessage,
        authorName = authorIdent.name,
        authorEmail = authorIdent.emailAddress,
        authorTime = authorIdent.getWhen().time,
        parentShas = parents.map { it.id.name() },
    )

    /** Plain diff between two commits of one repository. */
    fun diff(owner: String, repo: String, fromRef: String, toRef: String): List<DiffFile> = gitOp {
        val from = resolveCommit(owner, repo, fromRef) ?: throw GitException("Ref '$fromRef' not found")
        val to = resolveCommit(owner, repo, toRef) ?: throw GitException("Ref '$toRef' not found")
        open(owner, repo).use { repoObj ->
            RevWalk(repoObj).use { walk ->
                renderDiffs(repoObj, walk.parseCommit(from).tree, walk.parseCommit(to).tree)
            }
        }
    }

    private fun renderDiffs(repo: Repository, from: ObjectId, to: ObjectId): List<DiffFile> {
        val out = BoundedOutputStream(MAX_PATCH_BYTES)
        val formatter = DiffFormatter(out).apply { setRepository(repo) }
        formatter.use {
            val entries = it.scan(from, to)
            return entries.map { entry ->
                // JGit fills the missing side of an addition or deletion
                // with "/dev/null"; never report that placeholder as a path.
                val oldPath = entry.oldPath?.takeUnless { it == DiffEntry.DEV_NULL }
                val newPath = entry.newPath?.takeUnless { it == DiffEntry.DEV_NULL }
                val path = newPath ?: oldPath ?: ""
                if (diffInputTooLarge(repo, entry)) {
                    DiffFile(path, oldPath, newPath, entry.changeType.name,
                        "Diff not shown: this file is larger than ${MAX_DIFF_INPUT_BYTES / (1024 * 1024)} MB.")
                } else {
                    out.reset()
                    it.format(entry)
                    it.flush()
                    DiffFile(path, oldPath, newPath, entry.changeType.name,
                        String(out.bytes(), StandardCharsets.UTF_8), out.truncated)
                }
            }
        }
    }

    private fun diffInputTooLarge(repo: Repository, entry: DiffEntry): Boolean {
        val oldSize = entry.oldId?.toObjectId()?.let { sizeOf(repo, it) } ?: 0L
        val newSize = entry.newId?.toObjectId()?.let { sizeOf(repo, it) } ?: 0L
        return oldSize > MAX_DIFF_INPUT_BYTES || newSize > MAX_DIFF_INPUT_BYTES
    }

    private fun emptyTree(repo: Repository): ObjectId = repo.newObjectInserter().use { inserter ->
        TreeFormatter().insertTo(inserter).also { inserter.flush() }
    }

    private fun sizeOf(repo: Repository, id: ObjectId): Long = try { repo.open(id).size } catch (_: IOException) { 0L }

    fun listBranches(owner: String, repo: String): List<BranchInfo> = gitOp {
        open(owner, repo).use { repoObj ->
            repoObj.refDatabase.getRefsByPrefix(Constants.R_HEADS)
                .map { ref -> BranchInfo(ref.name.removePrefix(Constants.R_HEADS), ref.objectId?.name() ?: "") }
                .sortedBy { it.name }
        }
    }

    fun listTags(owner: String, repo: String): List<TagInfo> = gitOp {
        open(owner, repo).use { repoObj ->
            repoObj.refDatabase.getRefsByPrefix(Constants.R_TAGS)
                .mapNotNull { ref ->
                    val commitId = repoObj.resolve(ref.name + "^{commit}") ?: return@mapNotNull null
                    TagInfo(ref.name.removePrefix(Constants.R_TAGS), commitId.name())
                }.sortedBy { it.name }
        }
    }

    /** Creates an annotated tag. Returns the commit it points at. */
    fun createTag(
        owner: String, repo: String, name: String, ref: String,
        taggerName: String = "PocketGit", taggerEmail: String = "noreply@pocketgit.local",
    ): String = gitOp {
        val refName = Constants.R_TAGS + name
        if (name.isBlank() || !Repository.isValidRefName(refName)) {
            throw GitException("'$name' is not a valid tag name")
        }
        val target = resolveCommit(owner, repo, ref) ?: throw GitException("Ref '$ref' not found")
        open(owner, repo).use { repoObj ->
            if (repoObj.exactRef(refName) != null) throw GitException("Tag '$name' already exists")
            RevWalk(repoObj).use { walk ->
                // An explicit tagger keeps JGit from looking up a system
                // user name and hostname, which is slow or missing on Android.
                Git.wrap(repoObj).tag().setName(name).setAnnotated(true)
                    .setMessage("Created with PocketGit")
                    .setTagger(PersonIdent(taggerName, taggerEmail))
                    .setObjectId(walk.parseCommit(target)).call()
            }
        }
        target.name()
    }

    fun deleteBranch(owner: String, repo: String, name: String): Boolean = gitOp {
        open(owner, repo).use { repoObj ->
            val refName = Constants.R_HEADS + name
            if (repoObj.exactRef(refName) == null) return false
            deleteRef(repoObj, refName)
        }
    }

    /**
     * Deletes a ref. RefUpdate.delete() is refused as a non-fast-forward
     * unless the update is forced, which used to make this a silent no-op.
     */
    private fun deleteRef(repo: Repository, refName: String): Boolean {
        val update = repo.updateRef(refName)
        update.setForceUpdate(true)
        return update.delete() != RefUpdate.Result.NO_CHANGE
    }

    /** Deletes a tag; false when there was no such tag. */
    fun deleteTag(owner: String, repo: String, name: String): Boolean = gitOp {
        open(owner, repo).use { repoObj ->
            val refName = Constants.R_TAGS + name
            if (!Repository.isValidRefName(refName)) throw GitException("'$name' is not a valid tag name")
            if (repoObj.exactRef(refName) == null) return false
            deleteRef(repoObj, refName)
        }
    }

    /**
     * Refuses to delete the branch HEAD points at. A bare repository without
     * its default branch has nothing to clone and the web UI cannot browse
     * it; every other ref update (including force pushes) is left alone.
     */
    fun protectDefaultBranch(repository: Repository): PreReceiveHook = PreReceiveHook { _, commands ->
        val head = repository.exactRef(Constants.HEAD)?.takeIf { it.isSymbolic }?.target?.name
        if (head == null) return@PreReceiveHook
        for (command in commands) {
            if (command.type == ReceiveCommand.Type.DELETE && command.refName == head) {
                command.setResult(ReceiveCommand.Result.REJECTED_OTHER_REASON, "deletion of the current branch is prohibited")
            }
        }
    }

    /** Commits a set of files (path -> content) onto the current default branch. Returns commit sha. */
    fun commitFiles(owner: String, repo: String, files: Map<String, ByteArray>, message: String, authorName: String, authorEmail: String): String =
        commitSources(owner, repo, files.mapValues { (_, bytes) ->
            TreeSource(FileMode.REGULAR_FILE, size = bytes.size.toLong()) { ByteArrayInputStream(bytes) }
        }, message, authorName, authorEmail)

    /**
     * Commits [additions] (path -> blob) onto the default branch, keeping
     * every other entry of the parent tree with its original file mode
     * (executable bit, symlink, submodule). Fails instead of overwriting a
     * branch that moved while the tree was being built.
     */
    private fun commitSources(owner: String, repo: String, additions: Map<String, TreeSource>, message: String, authorName: String, authorEmail: String): String = gitOp {
        val branch = defaultBranch(owner, repo)
        val parentId = resolveCommit(owner, repo, branch)
        open(owner, repo).use { repoObj ->
            repoObj.newObjectInserter().use { inserter ->
                val entries = mutableMapOf<String, TreeSource>()
                if (parentId != null) {
                    RevWalk(repoObj).use { walk ->
                        TreeWalk(repoObj).use { tw ->
                            tw.addTree(walk.parseCommit(parentId).tree)
                            tw.isRecursive = true
                            while (tw.next()) {
                                // A recursive walk yields files only; these keep the mode they already have.
                                entries[tw.pathString] = TreeSource(tw.fileMode, knownId = tw.getObjectId(0))
                            }
                        }
                    }
                }
                for ((path, source) in additions) entries[path] = source
                val rootTreeId = buildTree(inserter, entries)
                val commitBuilder = org.eclipse.jgit.lib.CommitBuilder()
                commitBuilder.setTreeId(rootTreeId)
                commitBuilder.setAuthor(PersonIdent(authorName, authorEmail))
                commitBuilder.setCommitter(PersonIdent(authorName, authorEmail))
                commitBuilder.setMessage(message)
                if (parentId != null) commitBuilder.setParentId(parentId)
                val commitId = inserter.insert(commitBuilder)
                inserter.flush()
                val update = repoObj.updateRef(Constants.R_HEADS + branch)
                update.setNewObjectId(commitId)
                // Not forced and tied to the tip we built on: a concurrent
                // push makes this fail instead of silently losing commits.
                update.setExpectedOldObjectId(parentId)
                val result = update.update()
                if (result != RefUpdate.Result.NEW && result != RefUpdate.Result.FAST_FORWARD) {
                    throw GitException("Branch '$branch' changed while committing; try again")
                }
                commitId.name()
            }
        }
    }

    /**
     * Recursively builds a nested tree from flat path -> blob entries. Git
     * requires tree entries in canonical order (folders sort as "name/");
     * TreeFormatter appends in insertion order, so sort here.
     */
    private fun buildTree(inserter: ObjectInserter, entries: Map<String, TreeSource>): ObjectId {
        val formatter = TreeFormatter()
        val dirs = mutableMapOf<String, MutableMap<String, TreeSource>>()
        val files = mutableListOf<Pair<String, TreeSource>>()
        for ((path, source) in entries) {
            val slash = path.indexOf('/')
            if (slash < 0) files += path to source
            else dirs.getOrPut(path.substring(0, slash)) { mutableMapOf() }[path.substring(slash + 1)] = source
        }
        val byName = files.toMap()
        // Directories carry a trailing '/' when compared, which is how git orders "a." before "a/" before "a0".
        val ordered: List<Pair<String, Boolean>> =
            (files.map { it.first to false } + dirs.keys.map { it to true })
                .sortedWith { a, b -> compareTreeNames(a.first, a.second, b.first, b.second) }
        for ((name, isDir) in ordered) {
            if (isDir) {
                formatter.append(name, FileMode.TREE, buildTree(inserter, dirs.getValue(name)))
            } else {
                val source = byName.getValue(name)
                formatter.append(name, source.mode, source.objectId(inserter))
            }
        }
        return formatter.insertTo(inserter)
    }

    /** Git's tree order: byte-wise, with folder names compared as if they ended in '/'. */
    private fun compareTreeNames(a: String, aDir: Boolean, b: String, bDir: Boolean): Int {
        val keyA = (if (aDir) "$a/" else a).toByteArray(StandardCharsets.UTF_8)
        val keyB = (if (bDir) "$b/" else b).toByteArray(StandardCharsets.UTF_8)
        val n = minOf(keyA.size, keyB.size)
        for (i in 0 until n) {
            val d = (keyA[i].toInt() and 0xff) - (keyB[i].toInt() and 0xff)
            if (d != 0) return d
        }
        return keyA.size - keyB.size
    }

    /** Web upload from memory (tests, small archives). Larger uploads go through [commitArchiveFile]. */
    fun commitArchive(
        owner: String, repo: String, archiveBytes: ByteArray, isTarGz: Boolean,
        message: String, authorName: String, authorEmail: String,
    ): String = gitOp {
        val tmp = Files.createTempFile("pocketgit-upload", if (isTarGz) ".tgz" else ".zip").toFile()
        try {
            tmp.writeBytes(archiveBytes)
            commitArchiveFile(owner, repo, tmp, isTarGz, message, authorName, authorEmail)
        } finally {
            tmp.delete()
        }
    }

    /**
     * Web upload: streams a zip or tar.gz into the object database one
     * entry at a time and commits the result onto the default branch.
     * Nothing is unpacked to disk and no whole file is held in memory.
     * Paths that would escape the archive root are rejected. Returns commit sha.
     */
    fun commitArchiveFile(
        owner: String, repo: String, archive: File, isTarGz: Boolean,
        message: String, authorName: String, authorEmail: String,
    ): String = gitOp {
        val entries = LinkedHashMap<String, TreeSource>()
        open(owner, repo).use { repoObj ->
            repoObj.newObjectInserter().use { inserter ->
                if (isTarGz) readTarGz(archive, inserter, entries) else readZip(archive, inserter, entries)
                inserter.flush()
            }
        }
        commitSources(owner, repo, entries, message, authorName, authorEmail)
    }

    /**
     * Normalises an archive entry name to a repository path. Returns null
     * for the archive root and directory entries; throws for a path that
     * tries to climb out of the tree.
     */
    private fun archivePath(raw: String): String? {
        val parts = raw.replace('\\', '/').split('/').filter { it.isNotEmpty() && it != "." }
        if (parts.any { it == ".." }) throw GitException("Unsafe path in archive: $raw")
        return if (parts.isEmpty()) null else parts.joinToString("/")
    }

    private fun checkExpanded(total: Long) {
        if (total > maxArchiveExpandedBytes) throw ArchiveTooLargeException(maxArchiveExpandedBytes)
    }

    /** Inserts exactly [size] bytes of [stream] as a blob. JGit stops at `size`, so the stream stays positioned. */
    private fun storeBlob(inserter: ObjectInserter, size: Long, stream: InputStream): ObjectId =
        inserter.insert(Constants.OBJ_BLOB, size, stream)

    /** A symlink's content is its target. */
    private fun symlinkSource(target: String): TreeSource {
        val bytes = target.toByteArray(StandardCharsets.UTF_8)
        return TreeSource(FileMode.SYMLINK, size = bytes.size.toLong()) { ByteArrayInputStream(bytes) }
    }

    private fun readZip(archive: File, inserter: ObjectInserter, entries: MutableMap<String, TreeSource>) {
        // commons-compress rather than java.util.zip: Android's ZipEntry has
        // no way to read the Unix mode, so executable files lost their bit.
        ZipArchive.builder().setFile(archive).get().use { zip ->
            val members = zip.entries.asSequence().toList()
            // The central directory knows every size: check the expanded
            // size before inflating anything (zip bombs).
            checkExpanded(members.filter { !it.isDirectory }.sumOf { it.size })
            for (entry in members) {
                if (entry.isDirectory) continue
                val path = archivePath(entry.name) ?: continue
                val size = entry.size
                if (size < 0) throw GitException("Archive entry '${entry.name}' has no size")
                if (entry.isUnixSymlink && size <= MAX_SYMLINK_TARGET_BYTES) {
                    // A symlink's content is its target.
                    val target = zip.getInputStream(entry).use { it.readBytes() }
                    entries[path] = TreeSource(FileMode.SYMLINK, size = target.size.toLong()) { ByteArrayInputStream(target) }
                } else {
                    // Git marks a file executable from the owner bit alone.
                    val mode = if (entry.unixMode and UNIX_OWNER_EXEC != 0) FileMode.EXECUTABLE_FILE else FileMode.REGULAR_FILE
                    entries[path] = TreeSource(mode, knownId = zip.getInputStream(entry).use { storeBlob(inserter, size, it) })
                }
            }
        }
    }

    private fun readTarGz(archive: File, inserter: ObjectInserter, entries: MutableMap<String, TreeSource>) {
        var expanded = 0L
        archive.inputStream().use { fileIn ->
            GzipCompressorInputStream(fileIn).use { gzip ->
                TarArchiveInputStream(gzip).use { tar ->
                    while (true) {
                        val entry = tar.nextEntry ?: break
                        if (entry.isDirectory) continue
                        val path = archivePath(entry.name) ?: continue
                        expanded += entry.size
                        checkExpanded(expanded)
                        when {
                            entry.isSymbolicLink -> entries[path] = symlinkSource(entry.linkName)
                            entry.isLink -> {
                                // A hard link shares the content of an entry seen earlier.
                                val target = hardLinkTarget(path, entry.linkName, entries) ?: continue
                                entries[path] = TreeSource(target.mode, knownId = target.objectId(inserter))
                            }
                            else -> {
                                val mode = if (entry.mode and UNIX_OWNER_EXEC != 0) FileMode.EXECUTABLE_FILE else FileMode.REGULAR_FILE
                                // The tar stream is read in place; exactly entry.size bytes belong to this entry.
                                entries[path] = TreeSource(mode, knownId = storeBlob(inserter, entry.size, tar))
                            }
                        }
                    }
                }
            }
        }
    }

    /** Resolves a hard link's target (root-relative, or relative to the entry's folder) to an earlier regular file. */
    private fun hardLinkTarget(entryPath: String, linkName: String, entries: Map<String, TreeSource>): TreeSource? {
        val direct = runCatching { archivePath(linkName) }.getOrNull()
        val folder = entryPath.substringBeforeLast('/', "").takeIf { it.isNotEmpty() }
        val relative = folder?.let { runCatching { archivePath("$it/$linkName") }.getOrNull() }
        for (candidate in listOfNotNull(direct, relative)) {
            entries[candidate]
                ?.takeIf { it.mode == FileMode.REGULAR_FILE || it.mode == FileMode.EXECUTABLE_FILE }
                ?.let { return it }
        }
        return null
    }

    /**
     * Fast-forwards [baseBranch] to [headBranch]. Returns the new commit
     * sha. Throws GitException when the branches have diverged, when the
     * base already contains the head, or when the push is rejected.
     */
    fun mergeBranches(owner: String, repo: String, baseBranch: String, headBranch: String, authorName: String, authorEmail: String, message: String): String = gitOp {
        val bare = repoDir(owner, repo)
        if (!exists(owner, repo)) throw GitException("Repository $owner/$repo not found")
        val tmp = Files.createTempDirectory("pocketgit-merge").toFile()
        try {
            cloneForMerge(bare, tmp).use { git ->
                git.checkout().setName(baseBranch).call()
                val headRef = git.repository.resolve(Constants.R_REMOTES + "origin/" + headBranch)
                    ?: git.repository.resolve(Constants.R_HEADS + headBranch)
                    ?: throw GitException("Head branch '$headBranch' not found")
                val result: MergeResult = git.merge()
                    .include(headRef)
                    .setFastForward(MergeCommand.FastForwardMode.FF_ONLY)
                    .setCommit(false)
                    .setMessage(message)
                    .call()
                if (result.mergeStatus != MergeResult.MergeStatus.FAST_FORWARD) {
                    throw GitException("'$headBranch' cannot be fast-forwarded into '$baseBranch' (${result.mergeStatus})")
                }
                // Point the local base ref at the head commit, then publish it.
                val update = git.repository.updateRef(Constants.R_HEADS + baseBranch)
                update.setNewObjectId(headRef)
                update.setForceUpdate(true)
                update.update()
                verifyPush(listOfNotNull(pushBranch(git, baseBranch)))
                headRef.name()
            }
        } finally {
            tmp.deleteRecursively()
        }
    }

    /**
     * Merges [headBranch] into [baseBranch] with a merge commit. Returns the
     * merge commit sha. Throws GitException on conflict or a rejected push.
     */
    fun mergeCommit(owner: String, repo: String, baseBranch: String, headBranch: String, authorName: String, authorEmail: String, message: String): String = gitOp {
        val bare = repoDir(owner, repo)
        if (!exists(owner, repo)) throw GitException("Repository $owner/$repo not found")
        val tmp = Files.createTempDirectory("pocketgit-merge2").toFile()
        try {
            cloneForMerge(bare, tmp).use { git ->
                // MergeCommand has no author setters; set the clone's identity.
                git.repository.config.setString("user", null, "name", authorName)
                git.repository.config.setString("user", null, "email", authorEmail)
                git.repository.config.save()
                git.checkout().setName(baseBranch).call()
                val headRef = git.repository.resolve(Constants.R_REMOTES + "origin/" + headBranch)
                    ?: git.repository.resolve(Constants.R_HEADS + headBranch)
                    ?: throw GitException("Head branch '$headBranch' not found")
                val result: MergeResult = git.merge()
                    .include(headRef)
                    .setFastForward(MergeCommand.FastForwardMode.NO_FF)
                    .setCommit(true)
                    .setMessage(message)
                    .setStrategy(MergeStrategy.RECURSIVE)
                    .call()
                when (result.mergeStatus) {
                    MergeResult.MergeStatus.CONFLICTING -> throw GitException("Merge conflict between $baseBranch and $headBranch")
                    MergeResult.MergeStatus.MERGED, MergeResult.MergeStatus.FAST_FORWARD -> Unit
                    else -> throw GitException("Merge failed: ${result.mergeStatus}")
                }
                val merged = git.repository.resolve(Constants.HEAD) ?: throw GitException("Merge did not produce a commit")
                verifyPush(listOfNotNull(pushBranch(git, baseBranch)))
                merged.name()
            }
        } finally {
            tmp.deleteRecursively()
        }
    }

    /** True when [ancestorSha] is reachable from [descendantSha]. */
    fun isAncestor(owner: String, repo: String, ancestorSha: String, descendantSha: String): Boolean = try {
        open(owner, repo).use { repoObj ->
            RevWalk(repoObj).use { walk ->
                val anc = repoObj.resolve("$ancestorSha^{commit}") ?: return false
                val desc = repoObj.resolve("$descendantSha^{commit}") ?: return false
                walk.isMergedInto(walk.parseCommit(anc), walk.parseCommit(desc))
            }
        }
    } catch (_: Exception) {
        false
    }

    /** Code search: substring match over text blobs on [ref], capped at [limit] hits. */
    fun searchCode(owner: String, repo: String, ref: String, query: String, limit: Int = 50): List<CodeHit> = gitOp {
        if (query.isBlank()) return emptyList()
        val commitId = resolveCommit(owner, repo, ref) ?: return emptyList()
        val needle = query.lowercase()
        open(owner, repo).use { repoObj ->
            RevWalk(repoObj).use { walk ->
                val reader = walk.objectReader
                val commit = walk.parseCommit(commitId)
                TreeWalk(repoObj).use { tw ->
                    tw.addTree(commit.tree)
                    tw.isRecursive = true
                    val hits = mutableListOf<CodeHit>()
                    while (tw.next() && hits.size < limit) {
                        if (tw.fileMode == FileMode.TREE) continue
                        val id = tw.getObjectId(0)
                        // Open once; skip big and binary blobs before decoding anything.
                        val loader = try { reader.open(id) } catch (_: IOException) { continue }
                        if (loader.size > MAX_SEARCH_FILE_BYTES) continue
                        val bytes = try { loader.cachedBytes } catch (_: Exception) { continue }
                        if (RawText.isBinary(bytes)) continue
                        val line = String(bytes, StandardCharsets.UTF_8).lines().firstOrNull { it.lowercase().contains(needle) } ?: continue
                        hits += CodeHit(path = tw.pathString, sha = id.name(), snippet = line.trim().take(200))
                    }
                    hits
                }
            }
        }
    }

    fun searchCommits(owner: String, repo: String, query: String, limit: Int = 50): List<CommitInfo> {
        val branch = try { defaultBranch(owner, repo) } catch (_: Exception) { return emptyList() }
        val needle = query.lowercase()
        return try {
            listCommits(owner, repo, branch, limit = 500)
                .filter { it.message.lowercase().contains(needle) }
                .take(limit)
        } catch (_: Exception) {
            emptyList()
        }
    }

    /** Writes a ZIP of every blob at [ref] (no top-level folder) to [out], which is closed when done. */
    fun writeArchiveZip(owner: String, repo: String, ref: String, out: OutputStream) = gitOp {
        val commitId = resolveCommit(owner, repo, ref) ?: throw GitException("Ref not found: $ref")
        open(owner, repo).use { repoObj ->
            RevWalk(repoObj).use { walk ->
                val commit = walk.parseCommit(commitId)
                ZipOutputStream(out).use { zip ->
                    TreeWalk(repoObj).use { tw ->
                        tw.isRecursive = true
                        tw.addTree(commit.tree)
                        while (tw.next()) {
                            val mode = tw.fileMode
                            if (mode == FileMode.TREE || mode == FileMode.GITLINK) continue
                            val entry = ZipEntry(tw.pathString).apply { time = commit.commitTime.toLong() * 1000L }
                            zip.putNextEntry(entry)
                            repoObj.open(tw.getObjectId(0)).copyTo(zip)
                            zip.closeEntry()
                        }
                    }
                }
            }
        }
    }

    /** Build a ZIP of every blob at [ref] in memory. Use [writeArchiveZip] for anything large. */
    fun archiveZip(owner: String, repo: String, ref: String): ByteArray {
        val out = ByteArrayOutputStream()
        writeArchiveZip(owner, repo, ref, out)
        return out.toByteArray()
    }

    companion object {
        private val NAME_PATTERN = Regex("[A-Za-z0-9._-]+")

        /** Repo/owner names: letters, digits, '.', '_', '-'; no leading dot/dash, no '..'. */
        fun isValidName(name: String): Boolean =
            name.length in 1..100 && name[0] != '.' && name[0] != '-' && !name.contains("..") && NAME_PATTERN.matches(name)

        /** Per-file patch text kept in memory for the web UI; longer patches are cut off. */
        const val MAX_PATCH_BYTES = 512 * 1024

        /** Files larger than this are reported as "diff not shown" instead of loading both sides into memory. */
        const val MAX_DIFF_INPUT_BYTES = 4L * 1024 * 1024

        /** Largest file the web UI previews inline. */
        const val MAX_BLOB_BYTES = 2L * 1024 * 1024

        /** Total unpacked size accepted from one web archive upload. */
        const val MAX_ARCHIVE_EXPANDED_BYTES = 1024L * 1024 * 1024

        /** Largest file the code search reads. */
        const val MAX_SEARCH_FILE_BYTES = 256L * 1024

        private const val MAX_SYMLINK_TARGET_BYTES = 4096L

        // Unix mode bits in archive entries (Kotlin has no octal literals).
        private const val UNIX_FILE_TYPE_MASK = 0xF000
        private const val UNIX_SYMLINK = 0xA000
        private const val UNIX_OWNER_EXEC = 0x40

        fun hex(bytes: ByteArray): String = bytes.joinToString("") { "%02x".format(it) }
    }
}

data class CodeHit(val path: String, val sha: String, val snippet: String)
