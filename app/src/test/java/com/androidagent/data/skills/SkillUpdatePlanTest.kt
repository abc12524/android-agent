package com.androidagent.data.skills

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class SkillUpdatePlanTest {

    private val tempDir: File = Files.createTempDirectory("skill-plan-test").toFile()

    @After
    fun cleanup() {
        tempDir.deleteRecursively()
    }

    private val remoteFiles = mapOf(
        "skill.py" to "sha-skill-1",
        "config.example.json" to "sha-example-1"
    )
    private val meta = SkillUpdatePlan.HubMeta(
        name = "demo",
        version = "1.0.0",
        repo = "owner/skills",
        branch = "main",
        files = remoteFiles
    )

    @Test
    fun sameVersionAndSameFilesAndUnmodified_isUpToDate() {
        val localHashes = mapOf("skill.py" to "sha-skill-1", "config.example.json" to "sha-example-1")
        val plan = SkillUpdatePlan.compute(
            name = "demo", remoteVersion = "1.0.0", remoteFiles = remoteFiles,
            meta = meta, repo = "owner/skills", branch = "main", localHashes = localHashes
        )
        assertFalse(plan.needsUpdate)
        assertTrue(plan.reason.contains("已是最新"))
        assertTrue(plan.filesToDownload.isEmpty())
        assertEquals(2, plan.filesUnchanged.size)
        assertTrue(plan.localModified.isEmpty())
    }

    @Test
    fun versionChanged_needsUpdate() {
        val plan = SkillUpdatePlan.compute(
            name = "demo", remoteVersion = "2.0.0", remoteFiles = remoteFiles,
            meta = meta, repo = "owner/skills", branch = "main"
        )
        assertTrue(plan.needsUpdate)
        assertEquals("1.0.0", plan.localVersion)
        assertEquals("2.0.0", plan.remoteVersion)
        assertTrue(plan.reason.contains("1.0.0"))
        assertTrue(plan.reason.contains("2.0.0"))
    }

    @Test
    fun remoteShaChanged_onlyChangedFileDownloaded() {
        val newRemote = mapOf(
            "skill.py" to "sha-skill-2",
            "config.example.json" to "sha-example-1"
        )
        val localHashes = mapOf("skill.py" to "sha-skill-1", "config.example.json" to "sha-example-1")
        val plan = SkillUpdatePlan.compute(
            name = "demo", remoteVersion = "1.0.0", remoteFiles = newRemote,
            meta = meta, repo = "owner/skills", branch = "main", localHashes = localHashes
        )
        assertTrue(plan.needsUpdate)
        assertEquals(listOf("skill.py"), plan.filesToDownload)
        assertEquals(listOf("config.example.json"), plan.filesUnchanged)
        assertTrue(plan.reason.contains("远程文件有变化"))
        assertTrue(plan.reason.contains("修改 1"))
    }

    @Test
    fun localFileModified_needsUpdateAndThatFileRedownloaded() {
        val localHashes = mapOf("skill.py" to "sha-local-edited", "config.example.json" to "sha-example-1")
        val plan = SkillUpdatePlan.compute(
            name = "demo", remoteVersion = "1.0.0", remoteFiles = remoteFiles,
            meta = meta, repo = "owner/skills", branch = "main", localHashes = localHashes
        )
        assertTrue(plan.needsUpdate)
        assertEquals(listOf("skill.py"), plan.localModified)
        assertEquals(listOf("skill.py"), plan.filesToDownload)
        assertTrue(plan.reason.contains("本地有改动"))
    }

    @Test
    fun missingLocalFile_isTreatedAsDownloadAndModified() {
        val localHashes = mapOf<String, String?>("skill.py" to null, "config.example.json" to "sha-example-1")
        val plan = SkillUpdatePlan.compute(
            name = "demo", remoteVersion = "1.0.0", remoteFiles = remoteFiles,
            meta = meta, repo = "owner/skills", branch = "main", localHashes = localHashes
        )
        assertTrue(plan.needsUpdate)
        assertTrue("skill.py" in plan.localModified)
        assertTrue("skill.py" in plan.filesToDownload)
    }

    @Test
    fun noMeta_needsUpdateAndDownloadsAll() {
        val plan = SkillUpdatePlan.compute(
            name = "demo", remoteVersion = "1.0.0", remoteFiles = remoteFiles,
            meta = null, repo = "owner/skills", branch = "main"
        )
        assertTrue(plan.needsUpdate)
        assertEquals("", plan.localVersion)
        assertTrue(plan.reason.contains("无本地版本记录"))
        assertEquals(remoteFiles.keys.toList(), plan.filesToDownload)
    }

    @Test
    fun repoOrBranchChanged_needsUpdate() {
        val plan = SkillUpdatePlan.compute(
            name = "demo", remoteVersion = "1.0.0", remoteFiles = remoteFiles,
            meta = meta, repo = "other/skills", branch = "dev"
        )
        assertTrue(plan.needsUpdate)
        assertTrue(plan.reason.contains("来源仓库/分支"))
    }

    @Test
    fun newAndRemovedRemoteFiles_detectedAndAddsDownloaded() {
        val newRemote = mapOf(
            "skill.py" to "sha-skill-1",
            "helper.py" to "sha-helper-1"
        )
        val localHashes = mapOf("skill.py" to "sha-skill-1")
        val plan = SkillUpdatePlan.compute(
            name = "demo", remoteVersion = "1.0.0", remoteFiles = newRemote,
            meta = meta, repo = "owner/skills", branch = "main", localHashes = localHashes
        )
        assertTrue(plan.needsUpdate)
        assertEquals(listOf("helper.py"), plan.filesToDownload)
        assertTrue(plan.reason.contains("新增 1"))
        assertTrue(plan.reason.contains("删除 1"))
    }

    @Test
    fun preservedLocalFilesAreNeverDownloadedOrRecorded() {
        val withConfig = mapOf(
            "skill.py" to "sha-skill-1",
            "config.json" to "sha-config-remote"
        )
        val plan = SkillUpdatePlan.compute(
            name = "demo", remoteVersion = "1.0.0", remoteFiles = withConfig,
            meta = null, repo = "owner/skills", branch = "main"
        )
        assertEquals(listOf("skill.py"), plan.filesToDownload)
        assertTrue(SkillUpdatePlan.isPreservedLocal("config.json"))
        assertTrue(SkillUpdatePlan.isPreservedLocal(".inherited.json"))
        assertTrue(SkillUpdatePlan.isPreservedLocal(".hub.json"))
        assertFalse(SkillUpdatePlan.isPreservedLocal("skill.py"))
    }

    @Test
    fun blobSha_matchesGitBlobHash() {
        // git hash-object -t blob /dev/null => e69de29bb2d1d6434b8b29ae775ad8c2e48c5391
        assertEquals("e69de29bb2d1d6434b8b29ae775ad8c2e48c5391", SkillUpdatePlan.blobSha(""))
    }

    @Test
    fun metaReadWrite_roundTripAndComputeLocalHashes() {
        val dir = File(tempDir, "demo").apply { mkdirs() }
        File(dir, "skill.py").writeText("print('hi')")
        File(dir, "config.json").writeText("{\"keep\":true}")
        val sha = SkillUpdatePlan.localFileSha(File(dir, "skill.py"))
        assertNotNull(sha)
        assertEquals(SkillUpdatePlan.blobSha("print('hi')"), sha)
        val m = SkillUpdatePlan.HubMeta(
            name = "demo",
            version = "1.2.3",
            repo = "owner/skills",
            branch = "main",
            files = mapOf("skill.py" to sha!!)
        )
        assertTrue(SkillUpdatePlan.writeMeta(dir, m))
        val read = SkillUpdatePlan.readMeta(dir)
        assertNotNull(read)
        assertEquals(m, read)
        val hashes = SkillUpdatePlan.computeLocalHashes(dir, listOf("skill.py", "missing.py"))
        assertEquals(sha, hashes["skill.py"])
        assertEquals(null, hashes["missing.py"])
        // config 改动不影响本地 hash 检查（不参与 files）
        File(dir, "config.json").writeText("{\"keep\":\"changed\"}")
        val plan = SkillUpdatePlan.compute(
            name = "demo", remoteVersion = "1.2.3",
            remoteFiles = mapOf("skill.py" to sha),
            meta = read, repo = "owner/skills", branch = "main",
            localHashes = SkillUpdatePlan.computeLocalHashes(dir, listOf("skill.py"))
        )
        assertFalse(plan.needsUpdate)
    }
}
