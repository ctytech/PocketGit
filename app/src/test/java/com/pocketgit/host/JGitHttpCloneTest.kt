package com.pocketgit.host

import org.eclipse.jgit.api.Git
import org.eclipse.jgit.transport.UsernamePasswordCredentialsProvider
import org.junit.Assume
import org.junit.Test

/**
 * Live test: JGit cloning over HTTP from a running primary. Skipped unless
 * POCKETGIT_TEST_URL is set, e.g.:
 *   POCKETGIT_TEST_URL=http://backup:TOKEN@127.0.0.1:28082/admin/demo.git
 */
class JGitHttpCloneTest {
    @Test
    fun jgitCloneOverHttp() {
        val url = System.getenv("POCKETGIT_TEST_URL")
        Assume.assumeNotNull(url)
        // TemporaryFolder is not usable here only because the test body is skipped unless the env var is set;
        // a directory in the system temp folder is deleted at the end either way.
        val dir = java.nio.file.Files.createTempDirectory("pocketgit-jgit-clone").toFile()
        val token = System.getenv("POCKETGIT_TEST_TOKEN").orEmpty()
        Git.cloneRepository().setURI(url)
            .setDirectory(dir)
            .setBare(true)
            .setCredentialsProvider(UsernamePasswordCredentialsProvider("backup", token))
            .call().use { }
        try {
            check(dir.resolve("HEAD").exists()) { "bare clone did not create HEAD" }
        } finally {
            dir.deleteRecursively()
        }
    }
}
