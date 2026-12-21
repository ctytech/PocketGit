package com.pocketgit.host.lfs

import com.pocketgit.host.data.LfsObjectDao
import com.pocketgit.host.data.LfsObjectEntity
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.File

class LfsStoreTest {
    @get:Rule val tmp = TemporaryFolder()

    private class FakeDao : LfsObjectDao {
        val rows = mutableListOf<LfsObjectEntity>()
        override suspend fun insert(obj: LfsObjectEntity) { rows.removeAll { it.repoId == obj.repoId && it.oid == obj.oid }; rows += obj }
        override suspend fun find(repoId: Long, oid: String): LfsObjectEntity? = rows.firstOrNull { it.repoId == repoId && it.oid == oid }
        override suspend fun byRepo(repoId: Long): List<LfsObjectEntity> = rows.filter { it.repoId == repoId }
        override suspend fun all(): List<LfsObjectEntity> = rows.toList()
        override suspend fun deleteForRepo(repoId: Long) { rows.removeAll { it.repoId == repoId } }
        override suspend fun deleteAll() { rows.clear() }
    }

    @Test fun `object ids must be lowercase SHA-256`() {
        assertTrue(isValidLfsOid("a".repeat(64)))
        assertFalse(isValidLfsOid("A".repeat(64)))
        assertFalse(isValidLfsOid("a".repeat(63)))
        assertFalse(isValidLfsOid("../" + "a".repeat(61)))
        assertFalse(isValidLfsOid(""))
    }

    @Test fun `upload verifies content hash and stores metadata`() = runBlocking {
        val dao = FakeDao()
        val store = LfsStore(tmp.newFolder("lfs"), dao)
        val bytes = "hello large file".toByteArray()
        val oid = LfsStore.sha256Hex(bytes)
        assertEquals(oid, LfsStore.sha256Hex(bytes))
        val size = store.upload(1, oid, ByteArrayInputStream(bytes))
        assertEquals(bytes.size.toLong(), size)
        assertTrue(store.isAvailable(1, oid))
        assertArrayEquals(bytes, store.objectFile(1, oid).readBytes())
        assertEquals(oid, dao.find(1, oid)?.oid)
        assertFalse(store.isAvailable(2, oid))
        store.deleteForRepo(1)
        assertFalse(store.isAvailable(1, oid))
        assertFalse(File(tmp.root, "lfs/1").exists())
    }

    @Test fun `upload rejects a mismatched oid and leaves no partial file`() = runBlocking {
        val store = LfsStore(tmp.newFolder("lfs"), FakeDao())
        val bytes = "content".toByteArray()
        val wrong = "0".repeat(64)
        try {
            store.upload(1, wrong, ByteArrayInputStream(bytes))
            fail("expected a hash mismatch")
        } catch (e: LfsObjectMismatchException) {
            assertTrue(e.message!!.contains("hash mismatch"))
        }
        assertFalse(store.isAvailable(1, wrong))
        assertFalse(store.objectFile(1, wrong).exists())
        assertEquals(0, store.objectFile(1, wrong).parentFile?.listFiles()?.size ?: 0)
    }

    @Test fun `upload enforces the configured object size limit`() = runBlocking {
        val store = LfsStore(tmp.newFolder("lfs"), FakeDao(), maxObjectBytes = 4)
        val small = "four".toByteArray()
        assertEquals(4L, store.upload(1, LfsStore.sha256Hex(small), ByteArrayInputStream(small)))
        val big = "five!".toByteArray()
        try {
            store.upload(1, LfsStore.sha256Hex(big), ByteArrayInputStream(big))
            fail("expected the size limit to trip")
        } catch (e: LfsObjectTooLargeException) {
            assertEquals(4L, e.limit)
        }
        assertFalse(store.isAvailable(1, LfsStore.sha256Hex(big)))
    }
}
