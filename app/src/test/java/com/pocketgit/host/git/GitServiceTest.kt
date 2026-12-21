package com.pocketgit.host.git

import org.eclipse.jgit.api.Git
import org.eclipse.jgit.lib.Constants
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
}
