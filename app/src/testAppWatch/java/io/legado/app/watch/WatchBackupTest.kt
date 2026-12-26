package io.legado.app.watch

import io.legado.app.help.storage.BackupResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WatchBackupTest {

    @Test
    fun successOnlyWhenTheCloudHasIt() {
        assertNull(backupProblem(BackupResult(packed = true, savedLocally = true, uploaded = true)))
        val failed = backupProblem(BackupResult(true, savedLocally = true, uploaded = false, uploadError = "HTTP 507"))!!
        assertTrue(failed, "HTTP 507" in failed && "手表上存了一份" in failed)
        assertTrue("没有备份成功" in backupProblem(BackupResult(packed = false))!!)
    }

    @Test
    fun separatePackagesAreCombined() {
        val local = BackupResult(packed = true, savedLocally = true)
        val cloud = BackupResult(packed = true, uploaded = false, uploadError = "断开")
        val both = local + cloud
        assertTrue(both.savedLocally)
        assertEquals(false, both.uploaded)
        assertTrue("断开" in backupProblem(both)!!)
        assertTrue("云端备份打包失败" in backupProblem(local + BackupResult(packed = false))!!)
    }
}
