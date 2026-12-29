package com.androidagent.data.skills

import com.google.gson.GsonBuilder
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.io.File
import java.security.MessageDigest

/**
 * skill 更新计划纯逻辑（JVM 可单测，不依赖 Android）：
 * compare 本地 `.hub.json`（version / 文件 SHA / 本地改动）与远程 index / 文件列表。
 */
object SkillUpdatePlan {

    const val META_FILE = ".hub.json"

    /** `.hub.json` 内容模型：name / version / repo / branch / files{rel: blobSha} */
    data class HubMeta(
        val name: String = "",
        val version: String = "",
        val repo: String = "",
        val branch: String = "",
        val files: Map<String, String> = emptyMap()
    )

    /**
     * 更新计划：
     *  - needsUpdate：是否需要更新
     *  - action 由调用方按 needsUpdate 映射（updated / up_to_date）
     *  - filesToDownload：远程文件相对路径（sha 与本地不同或本地缺失）
     *  - filesUnchanged：sha 相同可跳过的文件
     *  - localModified：`.hub.json` 记录的文件中本地内容被改动/缺失者
     */
    data class Plan(
        val name: String,
        val needsUpdate: Boolean,
        val reason: String,
        val remoteVersion: String = "",
        val localVersion: String = "",
        val localModified: List<String> = emptyList(),
        val filesToDownload: List<String> = emptyList(),
        val filesUnchanged: List<String> = emptyList()
    )

    /** Git blob SHA-1（与 GitHub/Gitea contents API 的 sha 一致）。 */
    fun blobSha(bytes: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-1")
        digest.update("blob ${bytes.size}\u0000".toByteArray(Charsets.UTF_8))
        digest.update(bytes)
        val out = digest.digest()
        val sb = StringBuilder(out.size * 2)
        for (b in out) sb.append(String.format("%02x", b.toInt() and 0xff))
        return sb.toString()
    }

    fun blobSha(text: String): String = blobSha(text.toByteArray(Charsets.UTF_8))

    /** 本地保留文件：config.json、继承标记、.hub.json 及 *.conf，更新时不覆盖。 */
    fun isPreservedLocal(rel: String): Boolean {
        val base = rel.substringAfterLast('/')
        return base == "config.json" || base == META_FILE || base == ".inherited.json" || base.endsWith(".conf")
    }

    /** 计算本地文件的 blobSha（文件缺失返回 null）。 */
    fun localFileSha(file: File): String? = try {
        if (file.isFile) blobSha(file.readBytes()) else null
    } catch (_: Exception) {
        null
    }

    /**
     * 计算本地文件哈希映射：对 [relPaths] 中每个相对路径读 skillDir 下对应文件；
     * 缺失/不可读对应值为 null。
     */
    fun computeLocalHashes(skillDir: File, relPaths: Collection<String>): Map<String, String?> {
        val out = LinkedHashMap<String, String?>()
        for (rel in relPaths) {
            out[rel] = localFileSha(File(skillDir, rel))
        }
        return out
    }

    /**
     * 判定更新计划：
     *  - 无本地 meta / 来源 repo,branch 变更 / 版本不同 / 本地文件被改动 / 远程文件 sha 有变化 → 需要更新；
     *  - 版本相同且所有文件 sha 相同（且本地未改动）→ 不需要更新。
     *
     * @param remoteFiles 远程技能目录文件列表：相对路径 -> contents API 返回的 sha
     * @param localHashes 本地文件实际 blobSha：相对路径 -> sha（文件缺失为 null）。
     *                    未提供的键视为未检查，按 `.hub.json` 记录判断下载与否。
     */
    fun compute(
        name: String,
        remoteVersion: String,
        remoteFiles: Map<String, String>,
        meta: HubMeta?,
        repo: String,
        branch: String,
        localHashes: Map<String, String?> = emptyMap()
    ): Plan {
        val remoteVer = remoteVersion.trim()
        val metaFiles = (meta?.files ?: emptyMap()).filterKeys { !isPreservedLocal(it) }
        val remoteTracked = remoteFiles.filterKeys { !isPreservedLocal(it) }

        val localModified = ArrayList<String>()
        if (meta != null) {
            for ((rel, expected) in metaFiles) {
                if (!localHashes.containsKey(rel)) continue
                val actual = localHashes[rel]
                if (actual == null || actual != expected) localModified.add(rel)
            }
        }

        // 每个远程文件是否需要下载：本地实际 sha（若有）或 .hub.json 记录与远程 sha 不同
        val toDownload = ArrayList<String>()
        val unchanged = ArrayList<String>()
        for ((rel, sha) in remoteTracked) {
            val localEff = if (localHashes.containsKey(rel)) localHashes[rel] else metaFiles[rel]
            if (localEff != null && localEff == sha) {
                unchanged.add(rel)
            } else {
                toDownload.add(rel)
            }
        }

        var needs = false
        var reason = ""
        if (meta == null) {
            needs = true
            reason = "无本地版本记录"
        } else if (meta.repo != repo || meta.branch != branch) {
            needs = true
            reason = "来源仓库/分支已变更"
        } else if (remoteVer != meta.version) {
            needs = true
            reason = "版本 ${meta.version.ifBlank { "(空)" }} -> ${remoteVer.ifBlank { "(空)" }}"
        } else if (localModified.isNotEmpty()) {
            needs = true
            reason = "本地有改动（${localModified.size} 个文件），将覆盖"
        } else if (remoteTracked != metaFiles) {
            needs = true
            val added = remoteTracked.keys - metaFiles.keys
            val removed = metaFiles.keys - remoteTracked.keys
            val changed = remoteTracked.keys.intersect(metaFiles.keys)
                .count { remoteTracked[it] != metaFiles[it] }
            val detail = ArrayList<String>()
            if (changed > 0) detail.add("修改 $changed")
            if (added.isNotEmpty()) detail.add("新增 ${added.size}")
            if (removed.isNotEmpty()) detail.add("删除 ${removed.size}")
            reason = "远程文件有变化" + if (detail.isEmpty()) "" else "（${detail.joinToString("，")}）"
        } else {
            needs = false
            reason = "已是最新（文件未变）"
        }

        return Plan(
            name = name,
            needsUpdate = needs,
            reason = reason,
            remoteVersion = remoteVer,
            localVersion = meta?.version.orEmpty(),
            localModified = localModified,
            filesToDownload = toDownload,
            filesUnchanged = unchanged
        )
    }

    // ==================== .hub.json 读写 ====================

    private val gson = GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create()

    fun metaFile(skillDir: File): File = File(skillDir, META_FILE)

    fun readMeta(skillDir: File): HubMeta? {
        val file = metaFile(skillDir)
        if (!file.isFile) return null
        return try {
            val el = JsonParser.parseString(file.readText(Charsets.UTF_8))
            if (!el.isJsonObject) return null
            val obj = el.asJsonObject
            val files = LinkedHashMap<String, String>()
            obj.get("files")?.takeIf { it.isJsonObject }?.asJsonObject?.entrySet()?.forEach { e ->
                val v = e.value
                if (v != null && v.isJsonPrimitive) files[e.key] = v.asString
            }
            HubMeta(
                name = obj.str("name"),
                version = obj.str("version"),
                repo = obj.str("repo"),
                branch = obj.str("branch"),
                files = files
            )
        } catch (_: Exception) {
            null
        }
    }

    fun metaToJson(meta: HubMeta): String {
        val obj = JsonObject()
        obj.addProperty("name", meta.name)
        obj.addProperty("version", meta.version)
        obj.addProperty("repo", meta.repo)
        obj.addProperty("branch", meta.branch)
        val files = JsonObject()
        for ((k, v) in meta.files) files.addProperty(k, v)
        obj.add("files", files)
        return gson.toJson(obj)
    }

    /** 原子写 `.hub.json`（先写 .tmp 再 rename）；失败返回 false。 */
    fun writeMeta(skillDir: File, meta: HubMeta): Boolean = try {
        if (!skillDir.exists()) skillDir.mkdirs()
        val target = metaFile(skillDir)
        val tmp = File(skillDir, "$META_FILE.tmp")
        tmp.writeText(metaToJson(meta), Charsets.UTF_8)
        if (!tmp.renameTo(target)) {
            tmp.delete()
            target.writeText(metaToJson(meta), Charsets.UTF_8)
        }
        true
    } catch (_: Exception) {
        false
    }

    private fun JsonObject.str(key: String): String =
        get(key)?.takeIf { it.isJsonPrimitive }?.asString ?: ""
}
