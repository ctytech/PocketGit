package com.pocketgit.host

import org.eclipse.jgit.api.Git
import org.eclipse.jgit.transport.UsernamePasswordCredentialsProvider
import org.junit.Assume
import org.junit.Test
import java.io.File
import java.util.UUID

/**
 * Live test: JGit (as used by the replica sync) cloning over HTTP from a
 * running primary. Skipped unless POCKETGIT_TEST_URL is set, e.g.:
 *   POCKETGIT_TEST_URL=http://backup:TOKEN@127.0.0.1:28082/admin/demo.git
 */
class JGitHttpCloneTest {
    @Test
    fun jgitCloneOverHttp() {
        val url = System.getenv("POCKETGIT_TEST_URL")
        Assume.assumeNotNull(url)
        val dir = File("/private/var/folders/5q/wr6931396d7c6p81l7zc02mc0000gn/T/opencode/jgit-test-${UUID.randomUUID()}")
        val token = System.getenv("POCKETGIT_TEST_TOKEN").orEmpty()
        Git.cloneRepository().setURI(url)
            .setDirectory(dir)
            .setBare(true)
            .setCredentialsProvider(UsernamePasswordCredentialsProvider("backup", token))
            .call().use { }
        check(dir.resolve("HEAD").exists()) { "bare clone did not create HEAD" }
        dir.deleteRecursively()
    }
}
