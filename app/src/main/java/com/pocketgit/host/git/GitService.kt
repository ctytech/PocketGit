package com.pocketgit.host.git

import org.eclipse.jgit.api.Git
import org.eclipse.jgit.api.MergeResult
import org.eclipse.jgit.merge.MergeStrategy
import org.eclipse.jgit.diff.DiffFormatter
import org.eclipse.jgit.lib.Constants
import org.eclipse.jgit.lib.ObjectId
import org.eclipse.jgit.lib.Repository
import org.eclipse.jgit.lib.Ref
import org.eclipse.jgit.revwalk.RevCommit
import org.eclipse.jgit.revwalk.RevWalk
import org.eclipse.jgit.treewalk.filter.TreeFilter
import org.eclipse.jgit.treewalk.TreeWalk
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.OutputStream
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.util.Date
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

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
)

data class BranchInfo(val name: String, val sha: String)
data class TagInfo(val name: String, val sha: String)

class GitException(message: String, cause: Throwable? = null) : Exception(message, cause)

/** Discards diff output. `OutputStream.nullOutputStream()` only exists from API 33. */
private val discardOutputStream: OutputStream = object : OutputStream() {
    override fun write(b: Int) = Unit
    override fun write(b: ByteArray) = Unit
    override fun write(b: ByteArray, off: Int, len: Int) = Unit
}

/**
 * Bare-repository operations backed by JGit. Pure JVM (java.io.File only),
 * so the whole service is unit-tested on the host.
 */
class GitService(private val root: File) {

    fun repoDir(owner: String, repo: String): File = File(root, "$owner/$repo.git")

    fun exists(owner: String, repo: String): Boolean = File(repoDir(owner, repo), Constants.HEAD).exists()

    fun createBare(owner: String, repo: String, initializeReadme: Boolean = false, authorName: String = "PocketGit", authorEmail: String = "noreply@pocketgit.local"): File {
        val dir = repoDir(owner, repo)
        if (dir.exists()) throw GitException("Repository $owner/$repo already exists")
        dir.parentFile?.mkdirs()
        Git.init().setBare(true).setDirectory(dir).call().use { }
        // JGit defaults HEAD to refs/heads/master; point it at main.
        File(dir, Constants.HEAD).writeText("ref: ${Constants.R_HEADS}main\n")
        if (initializeReadme) {
            val content = "# $repo\n\nCreated with PocketGit.\n".toByteArray(StandardCharsets.UTF_8)
            commitFiles(owner, repo, mapOf("README.md" to content), "Initial commit", authorName, authorEmail)
        }
        return dir
    }

    fun delete(owner: String, repo: String) {
        val dir = repoDir(owner, repo)
        if (dir.exists()) dir.deleteRecursively()
    }

    /**
     * Creates a bare fork of [srcOwner]/[srcRepo] at [dstOwner]/[dstRepo],
     * copying all branches and tags. Returns the new repo directory.
     */
    fun forkRepo(srcOwner: String, srcRepo: String, dstOwner: String, dstRepo: String): File {
        val src = repoDir(srcOwner, srcRepo)
        val dst = repoDir(dstOwner, dstRepo)
        if (!src.exists()) throw GitException("Repository $srcOwner/$srcRepo not found")
        if (dst.exists()) throw GitException("Repository $dstOwner/$dstRepo already exists")
        dst.parentFile?.mkdirs()
        val default = runCatching { defaultBranch(srcOwner, srcRepo) }.getOrDefault("main")
        runCatching {
            Git.cloneRepository().setURI(src.absolutePath).setDirectory(dst)
                .setBare(true).setCloneAllBranches(true).call().use { }
        }.onFailure {
            // Empty source (no commits yet): clone has nothing to copy.
            if (!exists(dstOwner, dstRepo)) {
                Git.init().setBare(true).setDirectory(dst).call().use { }
            }
        }
        if (!exists(dstOwner, dstRepo)) throw GitException("Fork failed")
        File(dst, Constants.HEAD).writeText("ref: ${Constants.R_HEADS}$default\n")
        return dst
    }

    /**
     * Syncs a fork with its upstream: fetches every upstream branch into
     * the refs/remotes/upstream namespace, then fast-forwards any fork
     * branch that has not diverged. Returns the sorted upstream branch
     * names that were fetched.
     */
    fun syncFork(forkOwner: String, forkRepo: String, upstreamOwner: String, upstreamRepo: String): List<String> {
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
                .setRefSpecs(org.eclipse.jgit.transport.RefSpec("+refs/heads/*:refs/remotes/upstream/*"))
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
                    update.setNewObjectId(org.eclipse.jgit.lib.ObjectId.fromString(upstreamSha))
                    update.setForceUpdate(true)
                    update.update()
                }
            }
        }
        return upstreamBranches.sorted()
    }

    /**
     * Merges [headBranch] from [headOwner]/[headRepo] into [baseBranch] of
     * [baseOwner]/[baseRepo], always as a merge commit (cross-repo merges
     * never fast-forward, matching GitHub behaviour). Returns the merge
     * commit sha. Throws GitException on conflict.
     */
    fun mergeCrossRepo(
        baseOwner: String, baseRepo: String, headOwner: String, headRepo: String,
        baseBranch: String, headBranch: String, authorName: String, authorEmail: String, message: String,
    ): String {
        val base = repoDir(baseOwner, baseRepo)
        val head = repoDir(headOwner, headRepo)
        if (!exists(baseOwner, baseRepo)) throw GitException("Repository $baseOwner/$baseRepo not found")
        if (!exists(headOwner, headRepo)) throw GitException("Repository $headOwner/$headRepo not found")
        val tmp = Files.createTempDirectory("pocketgit-xmerge").toFile()
        try {
            Git.cloneRepository().setURI(base.absolutePath).setDirectory(tmp).setCloneAllBranches(true).call().use { git ->
                git.repository.config.setString("user", null, "name", authorName)
                git.repository.config.setString("user", null, "email", authorEmail)
                git.repository.config.save()
                git.remoteAdd().setName("fork").setUri(org.eclipse.jgit.transport.URIish(head.absolutePath)).call()
                git.fetch().setRemote("fork")
                    .setRefSpecs(org.eclipse.jgit.transport.RefSpec("+refs/heads/$headBranch:refs/remotes/fork/$headBranch"))
                    .call()
                git.checkout().setName(baseBranch).call()
                val headRef = git.repository.resolve(Constants.R_REMOTES + "fork/$headBranch")
                    ?: throw GitException("Head branch '$headBranch' not found in $headOwner/$headRepo")
                val result: MergeResult = git.merge()
                    .include(headRef)
                    .setFastForward(org.eclipse.jgit.api.MergeCommand.FastForwardMode.NO_FF)
                    .setCommit(true)
                    .setMessage(message)
                    .setStrategy(MergeStrategy.RESOLVE)
                    .call()
                if (result.mergeStatus == MergeResult.MergeStatus.CONFLICTING) {
                    throw GitException("Merge conflict between $baseBranch and $headBranch")
                }
                val merged = git.repository.resolve(Constants.HEAD) ?: throw GitException("Merge did not produce a commit")
                git.push().setRefSpecs(org.eclipse.jgit.transport.RefSpec(Constants.R_HEADS + baseBranch + ":" + Constants.R_HEADS + baseBranch)).call()
                return merged.name()
            }
        } finally {
            tmp.deleteRecursively()
        }
    }

    /**
     * Diff between a base branch in [baseOwner]/[baseRepo] and a head
     * branch in [headOwner]/[headRepo] (same repo when the owners match).
     * Fetches the head commit into a temp clone so both trees are local.
     */
    fun diffCrossRepo(
        baseOwner: String, baseRepo: String, headOwner: String, headRepo: String,
        baseBranch: String, headBranch: String,
    ): List<DiffFile> {
        val base = repoDir(baseOwner, baseRepo)
        val head = repoDir(headOwner, headRepo)
        if (!exists(baseOwner, baseRepo)) throw GitException("Repository $baseOwner/$baseRepo not found")
        if (!exists(headOwner, headRepo)) throw GitException("Repository $headOwner/$headRepo not found")
        val tmp = Files.createTempDirectory("pocketgit-xdiff").toFile()
        try {
            Git.cloneRepository().setURI(base.absolutePath).setDirectory(tmp).setCloneAllBranches(true).call().use { git ->
                if (headOwner != baseOwner || headRepo != baseRepo) {
                    git.remoteAdd().setName("fork").setUri(org.eclipse.jgit.transport.URIish(head.absolutePath)).call()
                    git.fetch().setRemote("fork")
                        .setRefSpecs(org.eclipse.jgit.transport.RefSpec("+refs/heads/$headBranch:refs/remotes/fork/$headBranch"))
                        .call()
                }
                val repoObj = git.repository
                val from = repoObj.resolve("$baseBranch^{commit}")
                    ?: repoObj.resolve("refs/remotes/origin/$baseBranch^{commit}")
                    ?: throw GitException("Ref '$baseBranch' not found")
                val to = if (headOwner == baseOwner && headRepo == baseRepo) {
                    // A clone only creates a local branch for the default
                    // branch; other branches are remote-tracking only.
                    repoObj.resolve("$headBranch^{commit}")
                        ?: repoObj.resolve("refs/remotes/origin/$headBranch^{commit}")
                } else {
                    repoObj.resolve("refs/remotes/fork/$headBranch^{commit}")
                } ?: throw GitException("Head branch '$headBranch' not found")
                RevWalk(repoObj).use { walk ->
                    val entries = DiffFormatter(discardOutputStream).apply { setRepository(repoObj) }
                        .scan(walk.parseCommit(from).tree, walk.parseCommit(to).tree)
                    return entries.map { entry ->
                        val out = ByteArrayOutputStream()
                        DiffFormatter(out).apply { setRepository(repoObj) }.format(entry)
                        DiffFile(
                            path = entry.newPath ?: entry.oldPath ?: "",
                            oldPath = entry.oldPath, newPath = entry.newPath,
                            changeType = entry.changeType.name,
                            patch = String(out.toByteArray(), StandardCharsets.UTF_8),
                        )
                    }
                }
            }
        } finally {
            tmp.deleteRecursively()
        }
    }

    fun open(owner: String, repo: String): Repository {
        val dir = repoDir(owner, repo)
        if (!dir.exists()) throw GitException("Repository $owner/$repo not found")
        return org.eclipse.jgit.storage.file.FileRepositoryBuilder.create(dir)
    }

    fun defaultBranch(owner: String, repo: String): String {
        open(owner, repo).use { repoObj ->
            val head = repoObj.resolve(Constants.HEAD)
            val symbolic = repoObj.refDatabase.getRef(Constants.HEAD)?.target?.name
            return symbolic?.removePrefix(Constants.R_HEADS) ?: "main"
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

    fun listTree(owner: String, repo: String, ref: String, path: String = ""): List<FileEntry> {
        val commitId = resolveCommit(owner, repo, ref) ?: throw GitException("Ref '$ref' not found")
        open(owner, repo).use { repoObj ->
            RevWalk(repoObj).use { walk ->
                val commit = walk.parseCommit(commitId)
                TreeWalk(repoObj).use { tw ->
                    tw.setFilter(TreeFilter.ALL)
                    tw.reset(commit.tree)
                    // Subpath listing walks recursively and filters to one level below.
                    tw.isRecursive = path.isNotEmpty()
                    val prefix = if (path.isEmpty()) "" else "$path/"
                    val result = mutableListOf<FileEntry>()
                    while (tw.next()) {
                        val p = tw.pathString
                        if (p == prefix.trimEnd('/')) continue
                        if (!p.startsWith(prefix)) continue
                        val remainder = p.removePrefix(prefix)
                        if (remainder.contains('/')) continue // deeper than one level
                        val size = if (tw.fileMode == org.eclipse.jgit.lib.FileMode.TREE) 0L else {
                            try { repoObj.open(tw.getObjectId(0)).size.toLong() } catch (_: Exception) { 0L }
                        }
                        result += FileEntry(
                            name = remainder.substringAfterLast('/'),
                            path = p,
                            isDirectory = tw.fileMode == org.eclipse.jgit.lib.FileMode.TREE,
                            size = size,
                            sha = tw.getObjectId(0).name(),
                        )
                    }
                    return result.sortedWith(compareBy<FileEntry> { !it.isDirectory }.thenBy { it.name.lowercase() })
                }
            }
        }
    }

    /** Reads a blob. Returns null if path is not a file at ref. */
    fun readBlob(owner: String, repo: String, ref: String, path: String): ByteArray? {
        val commitId = resolveCommit(owner, repo, ref) ?: return null
        open(owner, repo).use { repoObj ->
            RevWalk(repoObj).use { walk ->
                val commit = walk.parseCommit(commitId)
                TreeWalk(repoObj).use { tw ->
                    tw.reset(commit.tree)
                    tw.isRecursive = true
                    while (tw.next()) {
                        if (tw.pathString == path && tw.fileMode != org.eclipse.jgit.lib.FileMode.TREE) {
                            return repoObj.open(tw.getObjectId(0)).getBytes()
                        }
                    }
                }
                return null
            }
        }
    }

    fun listCommits(owner: String, repo: String, ref: String, path: String? = null, limit: Int = 100): List<CommitInfo> {
        val commitId = resolveCommit(owner, repo, ref) ?: throw GitException("Ref '$ref' not found")
        open(owner, repo).use { repoObj ->
            RevWalk(repoObj).use { walk ->
                val commit = walk.parseCommit(commitId)
                walk.markStart(commit)
                val result = mutableListOf<CommitInfo>()
                for (rev in walk) {
                    if (result.size >= limit) break
                    if (path != null && !path.isBlank()) {
                        // Only include commits that touched the path.
                        if (!commitTouchesPath(repoObj, rev, path)) continue
                    }
                    result += rev.toInfo()
                }
                return result
            }
        }
    }

    fun getCommit(owner: String, repo: String, sha: String): CommitInfo {
        val id = resolveCommit(owner, repo, sha) ?: throw GitException("Commit '$sha' not found")
        open(owner, repo).use { repoObj ->
            RevWalk(repoObj).use { walk -> return walk.parseCommit(id).toInfo() }
        }
    }

    private fun commitTouchesPath(repoObj: Repository, commit: RevCommit, path: String): Boolean {
        if (commit.parentCount == 0) return true
        val parent = commit.getParent(0)
        val fmt = DiffFormatter(discardOutputStream)
        fmt.setRepository(repoObj)
        return fmt.scan(parent.tree, commit.tree).any {
            it.oldPath?.startsWith(path) == true || it.newPath?.startsWith(path) == true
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

    fun diff(owner: String, repo: String, fromRef: String, toRef: String): List<DiffFile> {
        val from = resolveCommit(owner, repo, fromRef) ?: throw GitException("Ref '$fromRef' not found")
        val to = resolveCommit(owner, repo, toRef) ?: throw GitException("Ref '$toRef' not found")
        open(owner, repo).use { repoObj ->
            RevWalk(repoObj).use { walk ->
                val entries = DiffFormatter(discardOutputStream).apply { setRepository(repoObj) }
                    .scan(walk.parseCommit(from).tree, walk.parseCommit(to).tree)
                return entries.map { entry ->
                    val out = ByteArrayOutputStream()
                    DiffFormatter(out).apply { setRepository(repoObj) }.format(entry)
                    DiffFile(
                        path = entry.newPath ?: entry.oldPath ?: "",
                        oldPath = entry.oldPath,
                        newPath = entry.newPath,
                        changeType = entry.changeType.name,
                        patch = String(out.toByteArray(), StandardCharsets.UTF_8),
                    )
                }
            }
        }
    }

    fun listBranches(owner: String, repo: String): List<BranchInfo> {
        open(owner, repo).use { repoObj ->
            return repoObj.refDatabase.getRefsByPrefix(Constants.R_HEADS)
                .map { ref -> BranchInfo(ref.name.removePrefix(Constants.R_HEADS), ref.objectId?.name() ?: "") }
                .sortedBy { it.name }
        }
    }

    fun listTags(owner: String, repo: String): List<TagInfo> {
        open(owner, repo).use { repoObj ->
            return repoObj.refDatabase.getRefsByPrefix(Constants.R_TAGS)
                .mapNotNull { ref ->
                    val commitId = repoObj.resolve(ref.name + "^{commit}") ?: return@mapNotNull null
                    TagInfo(ref.name.removePrefix(Constants.R_TAGS), commitId.name())
                }.sortedBy { it.name }
        }
    }

    fun createTag(owner: String, repo: String, name: String, ref: String): String {
        val target = resolveCommit(owner, repo, ref) ?: throw GitException("Ref '$ref' not found")
        open(owner, repo).use { repoObj ->
            RevWalk(repoObj).use { walk ->
                Git.wrap(repoObj).tag().setName(name).setAnnotated(true)
                    .setMessage("Created with PocketGit").setObjectId(walk.parseCommit(target)).call()
            }
        }
        return target.name()
    }

    fun deleteBranch(owner: String, repo: String, name: String) {
        open(owner, repo).use { repoObj ->
            repoObj.updateRef(Constants.R_HEADS + name).delete()
        }
    }

    fun deleteTag(owner: String, repo: String, name: String) {
        open(owner, repo).use { repoObj ->
            repoObj.updateRef(Constants.R_TAGS + name).delete()
        }
    }

    /** Commits a set of files (path -> content) onto the current default branch. Returns commit sha. */
    fun commitFiles(owner: String, repo: String, files: Map<String, ByteArray>, message: String, authorName: String, authorEmail: String): String {
        val branch = defaultBranch(owner, repo)
        val parentId = resolveCommit(owner, repo, branch)
        open(owner, repo).use { repoObj ->
            val inserter = repoObj.newObjectInserter()
            val entries = mutableMapOf<String, ObjectId>()
            if (parentId != null) {
                RevWalk(repoObj).use { walk ->
                    TreeWalk(repoObj).use { tw ->
                        tw.reset(walk.parseCommit(parentId).tree)
                        tw.isRecursive = true
                        while (tw.next()) {
                            if (tw.fileMode != org.eclipse.jgit.lib.FileMode.TREE) {
                                entries[tw.pathString] = tw.getObjectId(0)
                            }
                        }
                    }
                }
            }
            for ((path, bytes) in files) {
                entries[path] = inserter.insert(Constants.OBJ_BLOB, bytes)
            }
            val rootTreeId = buildTree(inserter, entries)
            val commitBuilder = org.eclipse.jgit.lib.CommitBuilder()
            commitBuilder.setTreeId(rootTreeId)
            commitBuilder.setAuthor(org.eclipse.jgit.lib.PersonIdent(authorName, authorEmail))
            commitBuilder.setCommitter(org.eclipse.jgit.lib.PersonIdent(authorName, authorEmail))
            commitBuilder.setMessage(message)
            if (parentId != null) commitBuilder.setParentId(parentId)
            val commitId = inserter.insert(commitBuilder)
            inserter.flush()
            val update = repoObj.updateRef(Constants.R_HEADS + branch)
            update.setNewObjectId(commitId)
            update.setForceUpdate(true)
            update.update()
            return commitId.name()
        }
    }

    /** Recursively builds a nested tree from flat path -> blob ObjectId entries. */
    private fun buildTree(inserter: org.eclipse.jgit.lib.ObjectInserter, entries: Map<String, ObjectId>): ObjectId {
        val formatter = org.eclipse.jgit.lib.TreeFormatter()
        val dirs = mutableMapOf<String, MutableMap<String, ObjectId>>()
        for ((path, blobId) in entries) {
            val slash = path.indexOf('/')
            if (slash < 0) {
                formatter.append(path, org.eclipse.jgit.lib.FileMode.REGULAR_FILE, blobId)
            } else {
                dirs.getOrPut(path.substring(0, slash)) { mutableMapOf() }[path.substring(slash + 1)] = blobId
            }
        }
        for ((dirName, subEntries) in dirs.toSortedMap()) {
            formatter.append(dirName, org.eclipse.jgit.lib.FileMode.TREE, buildTree(inserter, subEntries))
        }
        return formatter.insertTo(inserter)
    }

    /**
     * Web upload: extracts a zip or tar.gz (zip-slip guarded) into a temp
     * directory, then commits the resulting files onto the default branch.
     * Returns commit sha.
     */
    fun commitArchive(
        owner: String, repo: String, archiveBytes: ByteArray, isTarGz: Boolean,
        message: String, authorName: String, authorEmail: String,
    ): String {
        val tmp = Files.createTempDirectory("pocketgit-upload").toFile()
        try {
            if (isTarGz) extractTarGz(tmp, archiveBytes) else extractZip(tmp, archiveBytes)
            val files = mutableMapOf<String, ByteArray>()
            tmp.walkTopDown().filter { it.isFile }.forEach { file ->
                files[file.relativeTo(tmp).path.replace(File.separatorChar, '/')] = file.readBytes()
            }
            return commitFiles(owner, repo, files, message, authorName, authorEmail)
        } finally {
            tmp.deleteRecursively()
        }
    }

    private fun safeTarget(root: File, entryName: String): File? {
        val target = File(root, entryName).canonicalFile
        return if (target.path.startsWith(root.canonicalPath + File.separator) || target.path == root.canonicalPath) target else null
    }

    private fun extractZip(root: File, bytes: ByteArray) {
        java.util.zip.ZipInputStream(java.io.ByteArrayInputStream(bytes)).use { zip ->
            var entry = zip.nextEntry
            while (entry != null) {
                val target = safeTarget(root, entry.name) ?: throw GitException("Unsafe path in archive: ${entry.name}")
                if (entry.isDirectory) {
                    target.mkdirs()
                } else {
                    target.parentFile?.mkdirs()
                    target.outputStream().use { zip.copyTo(it) }
                }
                entry = zip.nextEntry
            }
        }
    }

    private fun extractTarGz(root: File, bytes: ByteArray) {
        val tar = org.apache.commons.compress.archivers.tar.TarArchiveInputStream(
            org.apache.commons.compress.compressors.gzip.GzipCompressorInputStream(java.io.ByteArrayInputStream(bytes))
        )
        var entry = tar.nextEntry
        while (entry != null) {
            val target = safeTarget(root, entry.name) ?: throw GitException("Unsafe path in archive: ${entry.name}")
            if (entry.isDirectory) {
                target.mkdirs()
            } else {
                target.parentFile?.mkdirs()
                tar.copyTo(target.outputStream())
            }
            entry = tar.nextEntry
        }
    }

    /**
     * Merges headBranch into baseBranch. Returns the resulting commit sha.
     * Fast-forwards when possible, otherwise creates a merge commit.
     * Throws GitException on conflict.
     */
    fun mergeBranches(owner: String, repo: String, baseBranch: String, headBranch: String, authorName: String, authorEmail: String, message: String): String {
        val bare = repoDir(owner, repo)
        val tmp = Files.createTempDirectory("pocketgit-merge").toFile()
        try {
            Git.cloneRepository().setURI(bare.absolutePath).setDirectory(tmp).setCloneAllBranches(true).call().use { git ->
                git.checkout().setName(baseBranch).call()
                val headRef = git.repository.resolve(Constants.R_REMOTES + "origin/" + headBranch)
                    ?: git.repository.resolve(Constants.R_HEADS + headBranch)
                    ?: throw GitException("Head branch '$headBranch' not found")
                val result: MergeResult = git.merge()
                    .include(headRef)
                    .setFastForward(org.eclipse.jgit.api.MergeCommand.FastForwardMode.FF_ONLY)
                    .setCommit(false)
                    .setMessage(message)
                    .call()
                return when (result.mergeStatus) {
                    MergeResult.MergeStatus.FAST_FORWARD -> {
                        // Fast-forward the local base ref to the head commit.
                        val update = git.repository.updateRef(Constants.R_HEADS + baseBranch)
                        update.setNewObjectId(headRef)
                        update.setForceUpdate(true)
                        update.update()
                        git.push().setRefSpecs(org.eclipse.jgit.transport.RefSpec(Constants.R_HEADS + baseBranch + ":" + Constants.R_HEADS + baseBranch)).call()
                        headRef.name()
                    }
                    MergeResult.MergeStatus.CONFLICTING -> throw GitException("Merge conflict between $baseBranch and $headBranch")
                    else -> throw GitException("Unexpected merge result: ${result.mergeStatus}")
                }
            }
        } finally {
            tmp.deleteRecursively()
        }
    }

    /**
     * Merge commit path used when fast-forward is not possible.
     * Kept separate so tests can exercise both paths.
     */
    fun mergeCommit(owner: String, repo: String, baseBranch: String, headBranch: String, authorName: String, authorEmail: String, message: String): String {
        val bare = repoDir(owner, repo)
        val tmp = Files.createTempDirectory("pocketgit-merge2").toFile()
        try {
            Git.cloneRepository().setURI(bare.absolutePath).setDirectory(tmp).setCloneAllBranches(true).call().use { git ->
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
                    .setFastForward(org.eclipse.jgit.api.MergeCommand.FastForwardMode.NO_FF)
                    .setCommit(true)
                    .setMessage(message)
                    .setStrategy(MergeStrategy.RESOLVE)
                    .call()
                if (result.mergeStatus == MergeResult.MergeStatus.CONFLICTING) {
                    throw GitException("Merge conflict between $baseBranch and $headBranch")
                }
                val merged = git.repository.resolve(Constants.HEAD) ?: throw GitException("Merge did not produce a commit")
                git.push().setRefSpecs(org.eclipse.jgit.transport.RefSpec(Constants.R_HEADS + baseBranch + ":" + Constants.R_HEADS + baseBranch)).call()
                return merged.name()
            }
        } finally {
            tmp.deleteRecursively()
        }
    }

    /** True when [ancestor] is reachable from [descendant]. */
    fun isAncestor(owner: String, repo: String, ancestorSha: String, descendantSha: String): Boolean {
        val anc = resolveCommit(owner, repo, ancestorSha) ?: return false
        val desc = resolveCommit(owner, repo, descendantSha) ?: return false
        open(owner, repo).use { repoObj ->
            RevWalk(repoObj).use { walk ->
                walk.markStart(walk.parseCommit(desc))
                for (commit in walk) {
                    if (commit.id.name() == anc.name()) return true
                }
                return false
            }
        }
    }

    /** Code search: substring match over blobs on [ref], capped at [limit] hits. */
    fun searchCode(owner: String, repo: String, ref: String, query: String, limit: Int = 50): List<CodeHit> {
        if (query.isBlank()) return emptyList()
        val commitId = resolveCommit(owner, repo, ref) ?: return emptyList()
        val needle = query.lowercase()
        open(owner, repo).use { repoObj ->
            RevWalk(repoObj).use { walk ->
                val commit = walk.parseCommit(commitId)
                TreeWalk(repoObj).use { tw ->
                    tw.reset(commit.tree)
                    tw.isRecursive = true
                    val hits = mutableListOf<CodeHit>()
                    while (tw.next() && hits.size < limit) {
                        if (tw.fileMode == org.eclipse.jgit.lib.FileMode.TREE) continue
                        val size = try { repoObj.open(tw.getObjectId(0)).size.toLong() } catch (_: Exception) { continue }
                        if (size > 256 * 1024) continue
                        val text = try {
                            String(repoObj.open(tw.getObjectId(0)).getBytes(), StandardCharsets.UTF_8)
                        } catch (_: Exception) { continue }
                        val line = text.lines().firstOrNull { it.lowercase().contains(needle) } ?: continue
                        hits += CodeHit(path = tw.pathString, sha = tw.getObjectId(0).name(), snippet = line.trim().take(200))
                    }
                    return hits
                }
            }
        }
    }

    fun searchCommits(owner: String, repo: String, query: String, limit: Int = 50): List<CommitInfo> {
        val branch = try { defaultBranch(owner, repo) } catch (_: Exception) { return emptyList() }
        val needle = query.lowercase()
        return listCommits(owner, repo, branch, limit = 500)
            .filter { it.message.lowercase().contains(needle) }
            .take(limit)
    }

    /** Build a ZIP of every blob at [ref] (stored entries, no top-level folder). */
    fun archiveZip(owner: String, repo: String, ref: String): ByteArray {
        val commitId = resolveCommit(owner, repo, ref) ?: throw GitException("Ref not found: $ref")
        val out = ByteArrayOutputStream()
        open(owner, repo).use { repoObj ->
            RevWalk(repoObj).use { walk ->
                val commit = walk.parseCommit(commitId)
                ZipOutputStream(out).use { zip ->
                    TreeWalk(repoObj).use { tw ->
                        tw.isRecursive = true
                        tw.addTree(commit.tree)
                        while (tw.next()) {
                            val mode = tw.fileMode
                            if (mode == org.eclipse.jgit.lib.FileMode.TREE ||
                                mode == org.eclipse.jgit.lib.FileMode.GITLINK) continue
                            val entry = ZipEntry(tw.pathString).apply { time = commit.commitTime.toLong() * 1000L }
                            zip.putNextEntry(entry)
                            repoObj.open(tw.getObjectId(0)).copyTo(zip)
                            zip.closeEntry()
                        }
                    }
                }
            }
        }
        return out.toByteArray()
    }

    companion object {
        /** Repo/owner names: letters, digits, '.', '_', '-'; no leading dot/dash, no '..'. */
        fun isValidName(name: String): Boolean =
            name.length in 1..100 && name[0] != '.' && name[0] != '-' && !name.contains("..") && name.matches(Regex("[A-Za-z0-9._-]+"))

        fun hex(bytes: ByteArray): String = bytes.joinToString("") { "%02x".format(it) }
    }
}

data class CodeHit(val path: String, val sha: String, val snippet: String)
