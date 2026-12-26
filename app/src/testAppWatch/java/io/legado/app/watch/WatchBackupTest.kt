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

    /** 本地没打包成，云端有了：不用再备份一次，但要说清楚手表上没有 */
    @Test
    fun cloudSuccessIsNotReportedAsFailure() {
        val result = BackupResult(packed = false) + BackupResult(packed = true, uploaded = true)
        assertNull(backupProblem(result))
        assertEquals("已备份到云端，手表上没有存", backupSummary(result))
        val both = BackupResult(packed = true, savedLocally = true) + BackupResult(packed = true, uploaded = true)
        assertEquals("备份完成，云端已经有这份备份", backupSummary(both))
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
