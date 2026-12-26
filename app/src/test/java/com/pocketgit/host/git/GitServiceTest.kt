package com.pocketgit.host.git

import org.eclipse.jgit.api.Git
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class GitServiceTest {
    @get:Rule val tmp = TemporaryFolder()

    private val git by lazy { GitService(tmp.newFolder("repos")) }

    private fun initRepo(name: String = "demo", readme: Boolean = true): Pair<String, String> {
        git.createBare("alice", name, initializeReadme = readme, authorName = "alice", authorEmail = "alice@test.local")
        return "alice" to name
    }

    @Test fun `create bare repo with readme and list it`() {
        val (owner, repo) = initRepo()
        assertTrue(git.exists(owner, repo))
        val entries = git.listTree(owner, repo, "main")
        assertEquals(listOf("README.md"), entries.map { it.name })
        assertEquals("# $repo\n\nCreated with PocketGit.\n", String(git.readBlob(owner, repo, "main", "README.md")!!))
    }

    @Test fun `commit files creates history and blob content`() {
        val (owner, repo) = initRepo()
        val sha = git.commitFiles(owner, repo, mapOf("src/Main.kt" to "fun main() {}".toByteArray()), "Add Main", "alice", "alice@test.local")
        val commits = git.listCommits(owner, repo, "main")
        assertEquals(2, commits.size)
        assertEquals(sha, commits.first().sha)
        assertEquals("Add Main", commits.first().shortMessage)
        assertEquals("fun main() {}", String(git.readBlob(owner, repo, "main", "src/Main.kt")!!))
        val tree = git.listTree(owner, repo, "main", "src")
        assertEquals(listOf("Main.kt"), tree.map { it.name })
    }

    @Test fun `diff shows added and changed files`() {
        val (owner, repo) = initRepo()
        git.commitFiles(owner, repo, mapOf("a.txt" to "one".toByteArray()), "add a", "alice", "alice@test.local")
        git.commitFiles(owner, repo, mapOf("a.txt" to "two".toByteArray(), "b.txt" to "new".toByteArray()), "change a, add b", "alice", "alice@test.local")
        val diffs = git.diff(owner, repo, "HEAD~1", "HEAD")
        assertEquals(setOf("a.txt", "b.txt"), diffs.map { it.path }.toSet())
        assertTrue(diffs.first { it.path == "b.txt" }.patch.contains("+new"))
    }

    @Test fun `branches and tags can be created and listed`() {
        val (owner, repo) = initRepo()
        git.createTag(owner, repo, "v1.0.0", "main")
        assertEquals(listOf("v1.0.0"), git.listTags(owner, repo).map { it.name })
        assertEquals(listOf("main"), git.listBranches(owner, repo).map { it.name })
        assertEquals("main", git.defaultBranch(owner, repo))
    }

    @Test fun `fast-forward merge updates base branch`() {
        val (owner, repo) = initRepo()
        // Create a feature branch via a local clone, push a commit, then merge it.
        val bare = git.repoDir(owner, repo)
        val work = tmp.newFolder("work-ff")
        Git.cloneRepository().setURI(bare.absolutePath).setDirectory(work).call().use { g ->
            g.checkout().setCreateBranch(true).setName("feature").call()
            File(work, "feature.txt").writeText("feature")
            g.add().addFilepattern(".").call()
            g.commit().setMessage("feature commit").setAuthor("alice", "alice@test.local").setCommitter("alice", "alice@test.local").call()
            g.push().setPushAll().call()
        }
        val merged = git.mergeBranches(owner, repo, "main", "feature", "alice", "alice@test.local", "Merge feature")
        assertEquals(git.resolveCommit(owner, repo, "main")?.name(), merged)
        assertEquals("feature", String(git.readBlob(owner, repo, "main", "feature.txt")!!))
    }

    @Test fun `merge commit works when branches diverge`() {
        val (owner, repo) = initRepo()
        val bare = git.repoDir(owner, repo)
        val work1 = tmp.newFolder("work-a")
        Git.cloneRepository().setURI(bare.absolutePath).setDirectory(work1).call().use { g ->
            g.checkout().setCreateBranch(true).setName("feature").call()
            File(work1, "feature.txt").writeText("feature")
            g.add().addFilepattern(".").call()
            g.commit().setMessage("feature commit").setAuthor("alice", "alice@test.local").setCommitter("alice", "alice@test.local").call()
            g.push().setPushAll().call()
        }
        val work2 = tmp.newFolder("work-b")
        Git.cloneRepository().setURI(bare.absolutePath).setDirectory(work2).call().use { g ->
            File(work2, "main.txt").writeText("main work")
            g.add().addFilepattern(".").call()
            g.commit().setMessage("main commit").setAuthor("alice", "alice@test.local").setCommitter("alice", "alice@test.local").call()
            g.push().setPushAll().call()
        }
        val merged = git.mergeCommit(owner, repo, "main", "feature", "alice", "alice@test.local", "Merge feature into main")
        assertNotNull(merged)
        assertEquals("feature", String(git.readBlob(owner, repo, "main", "feature.txt")!!))
        assertEquals("main work", String(git.readBlob(owner, repo, "main", "main.txt")!!))
        assertEquals(2, git.getCommit(owner, repo, merged).parentShas.size)
    }

    @Test fun `isAncestor and code search`() {
        val (owner, repo) = initRepo()
        val first = git.commitFiles(owner, repo, mapOf("Hello.kt" to "fun hello() = \"PocketGit\"".toByteArray()), "hello", "alice", "alice@test.local")
        val second = git.commitFiles(owner, repo, mapOf("Other.kt" to "fun other() = 1".toByteArray()), "other", "alice", "alice@test.local")
        assertTrue(git.isAncestor(owner, repo, first, second))
        assertFalse(git.isAncestor(owner, repo, second, first))
        val hits = git.searchCode(owner, repo, "main", "fun hello")
        assertEquals(listOf("Hello.kt"), hits.map { it.path })
        assertEquals(1, git.searchCommits(owner, repo, "hello").size)
    }

    @Test fun `commit archive extracts zip`() {
        val (owner, repo) = initRepo()
        val zipBytes = java.io.ByteArrayOutputStream().use { out ->
            java.util.zip.ZipOutputStream(out).use { zip ->
                zip.putNextEntry(java.util.zip.ZipEntry("packaged.txt"))
                zip.write("zipped".toByteArray())
                zip.closeEntry()
                zip.putNextEntry(java.util.zip.ZipEntry("sub/nested.txt"))
                zip.write("nested".toByteArray())
                zip.closeEntry()
            }
            out.toByteArray()
        }
        git.commitArchive(owner, repo, zipBytes, isTarGz = false, message = "Web upload: bundle.zip", authorName = "alice", authorEmail = "alice@test.local")
        assertEquals("zipped", String(git.readBlob(owner, repo, "main", "packaged.txt")!!))
        assertEquals("nested", String(git.readBlob(owner, repo, "main", "sub/nested.txt")!!))
    }

    private fun pushCommit(owner: String, repo: String, branch: String, file: String, content: String, message: String) {
        val bare = git.repoDir(owner, repo)
        val work = tmp.newFolder("work-${branch}-${file.hashCode()}-${System.nanoTime()}")
        Git.cloneRepository().setURI(bare.absolutePath).setDirectory(work).call().use { g ->
            if (branch != "main") g.checkout().setCreateBranch(true).setName(branch).call()
            else g.checkout().setName("main").call()
            File(work, file).writeText(content)
            g.add().addFilepattern(".").call()
            g.commit().setMessage(message).setAuthor("alice", "alice@test.local").setCommitter("alice", "alice@test.local").call()
            g.push().setPushAll().call()
        }
    }

    @Test fun `fork copies branches and can receive independent commits`() {
        initRepo()
        git.commitFiles("alice", "demo", mapOf("a.txt" to "one".toByteArray()), "add a", "alice", "alice@test.local")
        git.forkRepo("alice", "demo", "bob", "demo")
        assertTrue(git.exists("bob", "demo"))
        assertEquals("one", String(git.readBlob("bob", "demo", "main", "a.txt")!!))
        git.commitFiles("bob", "demo", mapOf("b.txt" to "fork only".toByteArray()), "fork work", "bob", "bob@test.local")
        assertEquals("fork only", String(git.readBlob("bob", "demo", "main", "b.txt")!!))
        assertThrows(GitException::class.java) { git.readBlob("alice", "demo", "main", "b.txt")?.let { } ?: throw GitException("missing") }
    }

    @Test fun `sync fork fast-forwards a non-diverged branch`() {
        initRepo()
        git.forkRepo("alice", "demo", "bob", "demo")
        git.commitFiles("alice", "demo", mapOf("upstream.txt" to "new".toByteArray()), "upstream work", "alice", "alice@test.local")
        val synced = git.syncFork("bob", "demo", "alice", "demo")
        assertTrue("main" in synced)
        assertEquals("new", String(git.readBlob("bob", "demo", "main", "upstream.txt")!!))
        assertNotNull(git.resolveCommit("bob", "demo", "refs/remotes/upstream/main"))
    }

    @Test fun `sync fork leaves diverged branches alone but fetches upstream ref`() {
        initRepo()
        git.forkRepo("alice", "demo", "bob", "demo")
        git.commitFiles("bob", "demo", mapOf("fork.txt" to "mine".toByteArray()), "fork work", "bob", "bob@test.local")
        git.commitFiles("alice", "demo", mapOf("upstream.txt" to "theirs".toByteArray()), "upstream work", "alice", "alice@test.local")
        git.syncFork("bob", "demo", "alice", "demo")
        assertEquals("mine", String(git.readBlob("bob", "demo", "main", "fork.txt")!!))
        assertNotNull(git.resolveCommit("bob", "demo", "refs/remotes/upstream/main"))
    }

    @Test fun `cross-repo merge brings fork branch into upstream`() {
        initRepo()
        git.forkRepo("alice", "demo", "bob", "demo")
        pushCommit("bob", "demo", "feature", "feature.txt", "from fork", "fork feature")
        val merged = git.mergeCrossRepo("alice", "demo", "bob", "demo", "main", "feature", "alice", "alice@test.local", "Merge PR")
        assertEquals("from fork", String(git.readBlob("alice", "demo", "main", "feature.txt")!!))
        assertEquals(2, git.getCommit("alice", "demo", merged).parentShas.size)
        val diffs = git.diffCrossRepo("alice", "demo", "bob", "demo", "main", "feature")
        assertTrue(diffs.isEmpty() || diffs.all { it.path == "feature.txt" })
    }

    @Test fun `same-repo diffCrossRepo resolves a non-default feature branch`() {
        initRepo()
        pushCommit("alice", "demo", "feature", "feature.txt", "from feature", "feature commit")
        val diffs = git.diffCrossRepo("alice", "demo", "alice", "demo", "main", "feature")
        assertEquals(listOf("feature.txt"), diffs.map { it.path })
        assertTrue(diffs.single().patch.contains("+from feature"))
    }

    @Test fun `commit archive rejects zip-slip entries`() {
        val (owner, repo) = initRepo()
        val zipBytes = java.io.ByteArrayOutputStream().use { out ->
            java.util.zip.ZipOutputStream(out).use { zip ->
                zip.putNextEntry(java.util.zip.ZipEntry("../evil.txt"))
                zip.write("evil".toByteArray())
                zip.closeEntry()
            }
            out.toByteArray()
        }
        assertThrows(GitException::class.java) {
            git.commitArchive(owner, repo, zipBytes, isTarGz = false, message = "bad", authorName = "alice", authorEmail = "alice@test.local")
        }
    }

    @Test fun `archiveZip exports the selected tree as a zip`() {
        val (owner, repo) = initRepo()
        git.commitFiles(owner, repo, mapOf("src/App.kt" to "fun main() {}".toByteArray()), "add app", "alice", "alice@test.local")
        val zip = git.archiveZip(owner, repo, "main")
        val names = java.util.zip.ZipInputStream(zip.inputStream()).use { input ->
            generateSequence { input.nextEntry }.map { it.name }.toList()
        }
        assertTrue("README.md" in names)
        assertTrue("src/App.kt" in names)
        assertThrows(GitException::class.java) { git.archiveZip(owner, repo, "no-such-ref") }
    }

    // ---- regression tests for the audit fixes ----

    @Test fun `tree listing shows sub-folders inside a folder`() {
        val (owner, repo) = initRepo()
        git.commitFiles(owner, repo, mapOf(
            "src/main/App.kt" to "fun main() {}".toByteArray(),
            "src/notes.txt" to "notes".toByteArray(),
            "src/deep/leaf.txt" to "leaf".toByteArray(),
        ), "nested", "alice", "alice@test.local")

        val root = git.listTree(owner, repo, "main")
        assertEquals(setOf("README.md", "src"), root.map { it.name }.toSet())
        assertTrue(root.first { it.name == "src" }.isDirectory)

        val src = git.listTree(owner, repo, "main", "src")
        assertEquals(setOf("deep", "main", "notes.txt"), src.map { it.name }.toSet())
        assertTrue(src.first { it.name == "main" }.isDirectory)
        assertFalse(src.first { it.name == "notes.txt" }.isDirectory)
        assertEquals(src.map { it.name }, git.listTree(owner, repo, "main", "src/").map { it.name })

        // Only one level is listed, sizes are real, and paths are full.
        val main = git.listTree(owner, repo, "main", "src/main")
        assertEquals(listOf("App.kt"), main.map { it.name })
        assertEquals("src/main/App.kt", main.single().path)
        assertEquals(13L, main.single().size)
        assertEquals("src/main", main.single().path.substringBeforeLast('/'))

        // A file, a missing folder and a missing repo entry are all "empty", never an error.
        assertTrue(git.listTree(owner, repo, "main", "README.md").isEmpty())
        assertTrue(git.listTree(owner, repo, "main", "nope").isEmpty())

        assertEquals("fun main() {}", String(git.readBlob(owner, repo, "main", "src/main/App.kt")!!))
        assertEquals("leaf", String(git.readBlob(owner, repo, "main", "/src/deep/leaf.txt")!!))
        assertNull(git.readBlob(owner, repo, "main", "src"))
        assertNull(git.readBlob(owner, repo, "main", "src/missing.txt"))
    }

    @Test fun `blobs above the preview limit raise BlobTooLargeException`() {
        val (owner, repo) = initRepo()
        git.commitFiles(owner, repo, mapOf("big.txt" to ByteArray(5000)), "big", "alice", "alice@test.local")
        assertThrows(BlobTooLargeException::class.java) { git.readBlob(owner, repo, "main", "big.txt", maxBytes = 1024) }
        assertEquals(5000, git.readBlob(owner, repo, "main", "big.txt", maxBytes = 10_000)!!.size)
    }

    @Test fun `commitFiles keeps executable bits and symlinks from the previous commit`() {
        val (owner, repo) = initRepo()
        val bare = git.repoDir(owner, repo)
        val work = tmp.newFolder("modes")
        Git.cloneRepository().setURI(bare.absolutePath).setDirectory(work).call().use { g ->
            val script = File(work, "run.sh").apply { writeText("#!/bin/sh\n"); setExecutable(true) }
            java.nio.file.Files.createSymbolicLink(File(work, "link").toPath(), File("README.md").toPath())
            g.add().addFilepattern(".").call()
            g.commit().setMessage("modes").setAuthor("alice", "alice@test.local").setCommitter("alice", "alice@test.local").call()
            g.push().call()
            assertTrue(script.canExecute())
        }
        git.commitFiles(owner, repo, mapOf("added.txt" to "added".toByteArray()), "on top", "alice", "alice@test.local")

        val modes = git.open(owner, repo).use { repoObj ->
            org.eclipse.jgit.treewalk.TreeWalk(repoObj).use { tw ->
                tw.addTree(repoObj.resolve("main^{tree}"))
                tw.isRecursive = true
                val out = mutableMapOf<String, Int>()
                while (tw.next()) out[tw.pathString] = tw.fileMode.bits
                out
            }
        }
        assertEquals(org.eclipse.jgit.lib.FileMode.EXECUTABLE_FILE.bits, modes["run.sh"])
        assertEquals(org.eclipse.jgit.lib.FileMode.SYMLINK.bits, modes["link"])
        assertEquals(org.eclipse.jgit.lib.FileMode.REGULAR_FILE.bits, modes["added.txt"])
        assertEquals("README.md", String(git.readBlob(owner, repo, "main", "link")!!))
        assertEquals("added", String(git.readBlob(owner, repo, "main", "added.txt")!!))
    }

    @Test fun `trees written by commitFiles are in git canonical order`() {
        val (owner, repo) = initRepo()
        // "A.txt" sorts before "README.md"; "src" (a folder) sorts before "z.txt" but after "s.txt".
        git.commitFiles(owner, repo, mapOf(
            "A.txt" to "upper".toByteArray(),
            "z.txt" to "zed".toByteArray(),
            "s.txt" to "ess".toByteArray(),
            "src/x.txt" to "ex".toByteArray(),
        ), "order", "alice", "alice@test.local")
        val order = git.open(owner, repo).use { repoObj ->
            org.eclipse.jgit.treewalk.TreeWalk(repoObj).use { tw ->
                tw.addTree(repoObj.resolve("main^{tree}"))
                val names = mutableListOf<String>()
                while (tw.next()) names += if (tw.fileMode == org.eclipse.jgit.lib.FileMode.TREE) tw.nameString + "/" else tw.nameString
                names
            }
        }
        // Byte order with folders suffixed by '/': 'A' < 'R' < 's' < "src/" < 'z'.
        assertEquals(listOf("A.txt", "README.md", "s.txt", "src/", "z.txt"), order)
    }

    @Test fun `commitFiles refuses to overwrite a branch that moved underneath it`() {
        val (owner, repo) = initRepo()
        val first = git.commitFiles(owner, repo, mapOf("a.txt" to "one".toByteArray()), "one", "alice", "alice@test.local")
        // Simulate a concurrent push landing between building the tree and updating the ref.
        val bare = git.repoDir(owner, repo)
        val work = tmp.newFolder("race")
        Git.cloneRepository().setURI(bare.absolutePath).setDirectory(work).call().use { g ->
            File(work, "b.txt").writeText("two")
            g.add().addFilepattern(".").call()
            g.commit().setMessage("two").setAuthor("bob", "bob@test.local").setCommitter("bob", "bob@test.local").call()
            g.push().call()
        }
        assertNotEquals(first, git.resolveCommit(owner, repo, "main")!!.name())
        // commitSources reads the tip itself, so this one builds on the new tip and succeeds without losing b.txt.
        val sha = git.commitFiles(owner, repo, mapOf("c.txt" to "three".toByteArray()), "three", "alice", "alice@test.local")
        assertEquals(sha, git.resolveCommit(owner, repo, "main")!!.name())
        assertNotNull(git.readBlob(owner, repo, "main", "b.txt"))
    }

    @Test fun `tarball uploads keep executable bits and symlinks`() {
        val (owner, repo) = initRepo()
        val tar = java.io.ByteArrayOutputStream().use { bytes ->
            java.util.zip.GZIPOutputStream(bytes).use { gzip ->
                org.apache.commons.compress.archivers.tar.TarArchiveOutputStream(gzip).use { out ->
                    val script = org.apache.commons.compress.archivers.tar.TarArchiveEntry("run.sh").apply {
                        mode = 0b111_101_101 // 0755
                        setSize(2)
                    }
                    out.putArchiveEntry(script)
                    out.write("#!".toByteArray())
                    out.closeArchiveEntry()
                    val link = org.apache.commons.compress.archivers.tar.TarArchiveEntry(
                        "readme-link", org.apache.commons.compress.archivers.tar.TarConstants.LF_SYMLINK,
                    ).apply { linkName = "README.md" }
                    out.putArchiveEntry(link)
                    out.closeArchiveEntry()
                    val plain = org.apache.commons.compress.archivers.tar.TarArchiveEntry("sub/plain.txt").apply { setSize(5) }
                    out.putArchiveEntry(plain)
                    out.write("plain".toByteArray())
                    out.closeArchiveEntry()
                }
            }
            bytes.toByteArray()
        }
        git.commitArchive(owner, repo, tar, isTarGz = true, message = "tgz", authorName = "alice", authorEmail = "alice@test.local")
        assertEquals("#!", String(git.readBlob(owner, repo, "main", "run.sh")!!))
        assertEquals("README.md", String(git.readBlob(owner, repo, "main", "readme-link")!!))
        assertEquals("plain", String(git.readBlob(owner, repo, "main", "sub/plain.txt")!!))
        assertEquals(setOf("README.md", "run.sh", "readme-link", "sub"), git.listTree(owner, repo, "main").map { it.name }.toSet())
    }

    @Test fun `oversized archive expansions are rejected before being committed`() {
        val capped = GitService(tmp.newFolder("capped"), maxArchiveExpandedBytes = 100 * 1024)
        capped.createBare("alice", "demo", initializeReadme = false)
        val huge = java.io.ByteArrayOutputStream().use { bytes ->
            java.util.zip.ZipOutputStream(bytes).use { zip ->
                val entry = java.util.zip.ZipEntry("zeros.bin")
                val zeros = ByteArray(64 * 1024)
                zip.putNextEntry(entry)
                repeat(4) { zip.write(zeros) }
                zip.closeEntry()
            }
            bytes.toByteArray()
        }
        // The compressed archive is tiny; the guard is about the expanded size.
        assertTrue(huge.size < 8 * 1024)
        val e = assertThrows(GitException::class.java) {
            capped.commitArchive("alice", "demo", huge, isTarGz = false, message = "bomb", authorName = "alice", authorEmail = "alice@test.local")
        }
        assertTrue(e.message!!.contains("expands"))
        assertTrue(capped.listBranches("alice", "demo").isEmpty())
    }

    @Test fun `path-filtered commit history uses the walk filter`() {
        val (owner, repo) = initRepo()
        git.commitFiles(owner, repo, mapOf("src/a.txt" to "a".toByteArray()), "add a", "alice", "alice@test.local")
        git.commitFiles(owner, repo, mapOf("docs/b.txt" to "b".toByteArray()), "add b", "alice", "alice@test.local")
        git.commitFiles(owner, repo, mapOf("src/a.txt" to "a2".toByteArray()), "change a", "alice", "alice@test.local")
        val touchingSrc = git.listCommits(owner, repo, "main", "src")
        assertEquals(listOf("change a", "add a"), touchingSrc.map { it.shortMessage })
        assertEquals(listOf("change a", "add a"), git.listCommits(owner, repo, "main", "src/a.txt").map { it.shortMessage })
        assertEquals(listOf("add b"), git.listCommits(owner, repo, "main", "docs/b.txt").map { it.shortMessage })
        // A prefix that is not a path component ("sr") matches nothing, unlike the old startsWith check.
        assertTrue(git.listCommits(owner, repo, "main", "sr").isEmpty())
        assertEquals(4, git.listCommits(owner, repo, "main", limit = 10).size)
    }

    @Test fun `diffs are bounded and huge files are reported instead of diffed`() {
        val (owner, repo) = initRepo()
        val big = ByteArray(1024 * 1024) { 'x'.code.toByte() } // one long line, above the patch cap
        git.commitFiles(owner, repo, mapOf("big.txt" to big, "huge.txt" to ByteArray(5 * 1024 * 1024)), "big", "alice", "alice@test.local")
        git.commitFiles(owner, repo, mapOf("big.txt" to big + "y".toByteArray(), "huge.txt" to ByteArray(5 * 1024 * 1024) { 'z'.code.toByte() }), "bigger", "alice", "alice@test.local")
        val diffs = git.diff(owner, repo, "HEAD~1", "HEAD")
        val bigPatch = diffs.first { it.path == "big.txt" }
        assertTrue(bigPatch.truncated)
        assertTrue(bigPatch.patch.length <= GitService.MAX_PATCH_BYTES)
        val huge = diffs.first { it.path == "huge.txt" }
        assertTrue(huge.patch.startsWith("Diff not shown"))
    }

    @Test fun `pull request diffs ignore commits that landed on the base afterwards`() {
        val (owner, repo) = initRepo()
        val bare = git.repoDir(owner, repo)
        val work = tmp.newFolder("pr-diff")
        Git.cloneRepository().setURI(bare.absolutePath).setDirectory(work).call().use { g ->
            g.checkout().setCreateBranch(true).setName("feature").call()
            File(work, "feature.txt").writeText("from feature")
            g.add().addFilepattern(".").call()
            g.commit().setMessage("feature").setAuthor("alice", "alice@test.local").setCommitter("alice", "alice@test.local").call()
            g.checkout().setName("main").call()
            File(work, "main-only.txt").writeText("from main")
            g.add().addFilepattern(".").call()
            g.commit().setMessage("main moves on").setAuthor("alice", "alice@test.local").setCommitter("alice", "alice@test.local").call()
            g.push().setPushAll().call()
        }
        val pr = git.diffCrossRepo(owner, repo, owner, repo, "main", "feature")
        assertEquals(listOf("feature.txt"), pr.map { it.path })
        assertTrue(pr.single().patch.contains("+from feature"))
        // The generic diff endpoint still compares the two tips directly.
        assertEquals(setOf("feature.txt", "main-only.txt"), git.diff(owner, repo, "main", "feature").map { it.path }.toSet())
    }

    @Test fun `tags are validated and duplicates rejected`() {
        val (owner, repo) = initRepo()
        git.createTag(owner, repo, "v1.0.0", "main")
        assertThrows(GitException::class.java) { git.createTag(owner, repo, "v1.0.0", "main") }
        assertThrows(GitException::class.java) { git.createTag(owner, repo, "bad name", "main") }
        assertThrows(GitException::class.java) { git.createTag(owner, repo, "..locks", "main") }
        assertThrows(GitException::class.java) { git.createTag(owner, repo, "v2", "no-such-ref") }
        // The tag is attributed without touching the system user database.
        git.open(owner, repo).use { repoObj ->
            val tag = org.eclipse.jgit.revwalk.RevWalk(repoObj).use { it.parseTag(repoObj.exactRef("refs/tags/v1.0.0")!!.objectId) }
            assertEquals("PocketGit", tag.taggerIdent.name)
        }
        assertTrue(git.deleteTag(owner, repo, "v1.0.0"))
        assertFalse(git.deleteTag(owner, repo, "v1.0.0"))
        assertTrue(git.listTags(owner, repo).isEmpty())
    }

    @Test fun `merging an already-merged head is reported, not marked as a merge`() {
        val (owner, repo) = initRepo()
        pushCommit(owner, repo, "feature", "feature.txt", "from feature", "feature")
        git.mergeBranches(owner, repo, "main", "feature", "alice", "alice@test.local", "Merge feature")
        assertThrows(GitException::class.java) {
            git.mergeBranches(owner, repo, "main", "feature", "alice", "alice@test.local", "Merge feature")
        }
        assertTrue(git.isAncestor(owner, repo, "feature", "main"))
    }

    @Test fun `createBare leaves an existing file alone`() {
        // A name that is taken by a file (not a directory) fails up front and changes nothing.
        val blocked = git.repoDir("alice", "blocked")
        blocked.parentFile?.mkdirs()
        blocked.writeText("not a repo")
        assertThrows(GitException::class.java) { git.createBare("alice", "blocked", true) }
        assertEquals("not a repo", blocked.readText())
    }

    @Test fun `allRepoDirs lists repositories on disk`() {
        val (owner, repo) = initRepo()
        assertEquals(listOf(owner to repo), git.allRepoDirs())
        git.forkRepo(owner, repo, "bob", "forked")
        assertEquals(setOf(owner to repo, "bob" to "forked"), git.allRepoDirs().toSet())
    }
}
