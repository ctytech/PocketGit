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
}
