package com.pocketgit.host.backup

import com.pocketgit.host.data.*
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import org.junit.Assert.*
import org.junit.Test

class SnapshotRoundTripTest {
    @Test fun `snapshot encodes and decodes losslessly`() {
        val snapshot = SnapshotDto(
            exportedAt = 12345L,
            users = listOf(UserEntity(id = 7, username = "alice", passwordHash = "aa", passwordSalt = "bb", role = UserRole.ADMIN)),
            repos = listOf(RepoEntity(id = 3, ownerId = 7, name = "demo", description = "d", visibility = Visibility.PRIVATE)),
            issues = listOf(IssueEntity(id = 9, repoId = 3, number = 1, authorId = 7, title = "Bug", body = "broken")),
            pullRequests = listOf(PullRequestEntity(id = 4, repoId = 3, number = 1, authorId = 7, title = "PR", headBranch = "feature", baseBranch = "main")),
            webhooks = listOf(WebhookEntity(id = 5, repoId = 3, url = "http://example.test/hook", secret = "s3cr3t")),
            lfsObjects = listOf(LfsObjectEntity(repoId = 3, oid = "a".repeat(64), size = 42)),
        )
        val json = SnapshotJson.encodeToString(snapshot)
        val decoded = SnapshotJson.decodeFromString<SnapshotDto>(json)
        assertEquals(snapshot, decoded)
    }

    @Test fun `empty snapshot round-trips`() {
        val decoded = SnapshotJson.decodeFromString<SnapshotDto>(SnapshotJson.encodeToString(SnapshotDto(exportedAt = 1L)))
        assertEquals(1L, decoded.exportedAt)
        assertTrue(decoded.users.isEmpty())
    }
}