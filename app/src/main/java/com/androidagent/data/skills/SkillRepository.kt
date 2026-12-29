package com.androidagent.data.skills

import android.content.Context
import com.androidagent.data.AppPreferences
import com.androidagent.data.HttpClientProvider
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Request
import java.io.File

/**
 * 远程技能仓库的配置。`type` 留空时：配了 Gitea 基址按 gitea，否则按 github。
 */
data class SkillRepoConfig(
    val repo: String = "",
    val branch: String = "",
    val base: String = "",
    val type: String = "",
    val token: String = "",
) {
    val kind: String
        get() = when (type.trim().lowercase()) {
            "github" -> "github"
            "gitea" -> "gitea"
            else -> if (baseUrl.isNotBlank()) "gitea" else "github"
        }

    val repoId: String get() = repo.trim().trim('/').ifBlank { DEFAULT_REPO }
    val branchName: String get() = branch.trim().ifBlank { "main" }
    val baseUrl: String get() = base.trim().trimEnd('/')

    fun label(): String = if (kind == "gitea") {
        "${baseUrl.ifBlank { "https://gitea.com" }}/$repoId@$branchName (gitea)"
    } else {
        "$repoId@$branchName (github)"
    }

    companion object {
        const val DEFAULT_REPO = "abc12524/shell-skills"

        fun fromPrefs(): SkillRepoConfig = SkillRepoConfig(
            repo = AppPreferences.skillHubRepo,
            branch = AppPreferences.skillHubBranch,
            base = AppPreferences.skillHubBase,
            type = AppPreferences.skillHubType,
            token = AppPreferences.skillHubToken,
        )
    }
}

data class RemoteSkill(
    val name: String,
    val description: String,
    val platform: List<String>,
    val requires: List<String>,
    val path: String,
    val installed: Boolean,
    val enabled: Boolean,
    val version: String = "",
    val installedVersion: String = "",
)

data class SkillInstallResult(
    val name: String,
    val path: String,
    val files: List<String>,
    val overwritten: Boolean,
    val configCreated: Boolean,
    val configKept: Boolean,
    /** 这次安装从 App 设置继承进 config.json 的键数（0 表示没有可继承的配置） */
    val inherited: Int,
    val requires: List<String>,
    val version: String = "",
)

/** 远程技能目录内单个文件条目（contents API）。 */
data class RemoteFileEntry(
    val name: String,
    val sha: String,
    val downloadUrl: String,
)

/** skill_hub update 单个技能的结果。 */
data class SkillUpdateResult(
    val name: String,
    val updated: Boolean,
    val needsUpdate: Boolean,
    /** updated / up_to_date / skipped / error */
    val action: String,
    val fromVersion: String,
    val toVersion: String,
    val filesWritten: List<String>,
    val filesSkipped: Int,
    val configPreserved: Boolean,
    val error: String? = null,
    val reason: String = "",
)

/**
 * 远程技能仓库客户端（GitHub / Gitea 的 contents API）。
 *
 * 仓库根放 `index.json`：
 *   { "skills": [ { "name": "...", "description": "...", "platform": [...],
 *                   "requires": [...], "path": "可选，默认同名" } ] }
 * 安装时列出技能文件夹并逐个下载到 `skills/<name>/`，随后由 SkillTool 按签名自动重扫。
 */
class SkillRepository(
    private val context: Context,
    private val config: SkillRepoConfig = SkillRepoConfig.fromPrefs(),
) {
    private val client = HttpClientProvider.get()

    // ==================== URL ====================

    private fun indexUrl(): String =
        if (config.kind == "gitea") "${config.baseUrl}/${config.repoId}/raw/branch/${config.branchName}/index.json"
        else "https://raw.githubusercontent.com/${config.repoId}/${config.branchName}/index.json"

    private fun contentsUrl(path: String): String =
        if (config.kind == "gitea") "${config.baseUrl}/api/v1/repos/${config.repoId}/contents/$path?ref=${config.branchName}"
        else "https://api.github.com/repos/${config.repoId}/contents/$path?ref=${config.branchName}"

    // ==================== HTTP ====================

    private fun authed(builder: Request.Builder): Request.Builder {
        val token = config.token.trim()
        if (token.isNotBlank()) {
            builder.header(
                "Authorization",
                if (config.kind == "gitea") "token $token" else "Bearer $token",
            )
        }
        return builder
    }

    private fun httpGetText(url: String): String {
        val req = authed(
            Request.Builder()
                .url(url)
                .header(
                    "Accept",
                    if (config.kind == "gitea") "application/json" else "application/vnd.github.v3+json",
                )
                .header("User-Agent", "android-agent"),
        ).build()
        client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) throw RuntimeException("HTTP ${resp.code} ${resp.message}")
            return resp.body?.string() ?: throw RuntimeException("响应为空")
        }
    }

    private fun httpGetBytes(url: String): ByteArray {
        val req = authed(
            Request.Builder()
                .url(url)
                .header("User-Agent", "android-agent"),
        ).build()
        client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) throw RuntimeException("HTTP ${resp.code} ${resp.message}")
            return resp.body?.bytes() ?: ByteArray(0)
        }
    }

    private fun fetchIndex(): JsonObject {
        val body = httpGetText(indexUrl())
        val el = JsonParser.parseString(body)
        if (!el.isJsonObject) throw RuntimeException("index.json 不是 JSON 对象")
        return el.asJsonObject
    }

    // ==================== 动作 ====================

    /** 远程仓库可装技能列表，并标注本地是否已安装 / 启用 / 版本。 */
    suspend fun listRemote(): List<RemoteSkill> = withContext(Dispatchers.IO) {
        val index = fetchIndex()
        val arr = index.getAsJsonArray("skills") ?: throw RuntimeException("索引缺少 skills 列表")
        val local = SkillStore.list(context).associateBy { it.name }
        val skillsDir = SkillStore.dir(context)
        arr.map { el ->
            val o = el.asJsonObject
            val name = o.get("name")?.asString ?: ""
            val installed = local[name] != null
            val installedVersion = if (installed) {
                SkillUpdatePlan.readMeta(File(skillsDir, name))?.version.orEmpty()
            } else ""
            RemoteSkill(
                name = name,
                description = o.get("description")?.asString ?: "",
                platform = strList(o, "platform"),
                requires = strList(o, "requires"),
                path = (o.get("path")?.asString ?: name).trim().trim('/'),
                installed = installed,
                enabled = local[name]?.enabled ?: false,
                version = o.get("version")?.asString ?: "",
                installedVersion = installedVersion,
            )
        }.filter { it.name.isNotBlank() }
    }

    /** 下载安装（覆盖安装，保留本地 config.json），并写 `<skill>/.hub.json` 记录版本与文件 sha。 */
    suspend fun install(name: String): SkillInstallResult = withContext(Dispatchers.IO) {
        if (!NAME_RE.matches(name)) throw RuntimeException("非法技能名 '$name'")

        val index = fetchIndex()
        val entry = findEntry(index, name)
            ?: throw RuntimeException("远程仓库没有技能 '$name'")

        val path = entryPath(entry, name)

        val remoteEntries = fetchRemoteFiles(path)
        if (remoteEntries.isEmpty()) throw RuntimeException("技能 '$path' 目录为空或未找到文件")

        val skillsDir = SkillStore.dir(context)
        if (!skillsDir.exists()) skillsDir.mkdirs()
        val tmp = File(skillsDir, "$name.tmp")
        tmp.deleteRecursively()
        if (!tmp.mkdirs()) throw RuntimeException("创建临时目录失败")

        val written = ArrayList<String>()
        val hashes = LinkedHashMap<String, String>()
        for (f in remoteEntries) {
            val bytes = httpGetBytes(f.downloadUrl)
            File(tmp, f.name).writeBytes(bytes)
            written.add(f.name)
            if (!SkillUpdatePlan.isPreservedLocal(f.name)) {
                hashes[f.name] = f.sha.ifBlank { SkillUpdatePlan.blobSha(bytes) }
            }
        }

        if (written.isEmpty()) {
            tmp.deleteRecursively()
            throw RuntimeException("技能 '$path' 目录为空或未找到文件")
        }

        val dest = File(skillsDir, name)
        val overwritten = dest.isDirectory || File(skillsDir, "$name.py").isFile
        // 覆盖安装：备份本地 config.json（若有），避免被模板重置
        val savedConfig = File(dest, "config.json").takeIf { it.isFile }?.readBytes()
        val savedMark = SkillStore.inheritedMarkFile(dest).takeIf { it.isFile }?.readBytes()
        dest.deleteRecursively()
        File(skillsDir, "$name.py").takeIf { it.isFile }?.delete() // 清掉同名扁平脚本，避免并存
        if (!tmp.renameTo(dest)) {
            tmp.copyRecursively(dest, overwrite = true)
            tmp.deleteRecursively()
        }

        // 配置：优先保留原有 config.json，否则用 config.example.json 生成待填
        var configCreated = false
        var configKept = false
        val real = File(dest, "config.json")
        if (savedConfig != null) {
            real.writeBytes(savedConfig)
            configKept = true
        } else {
            val example = File(dest, "config.example.json")
            if (example.isFile) {
                example.copyTo(real, overwrite = true)
                configCreated = true
            }
        }
        // 继承记录（区分「上次从 App 设置写入」与「用户手改」）随覆盖安装一起保留
        savedMark?.let { SkillStore.inheritedMarkFile(dest).writeBytes(it) }

        // 首次安装即用 App 设置填好 config.json（ov / objstore），省去手填同一份地址与密钥。
        // 模板里的占位值（your-xxx / 127.0.0.1）不算「用户手改」，会被设置值覆盖。
        val inherited = SkillStore.syncConfig(dest, SkillConfigDefaults.forSkill(name))
        if (inherited > 0 && !configKept) configCreated = true

        // 版本记录 `.hub.json`：version / repo / branch / files{rel: blobSha}
        SkillUpdatePlan.writeMeta(
            dest,
            SkillUpdatePlan.HubMeta(
                name = name,
                version = entry.get("version")?.asString ?: "",
                repo = config.repoId,
                branch = config.branchName,
                files = hashes
            )
        )

        SkillInstallResult(
            name = name,
            path = dest.absolutePath,
            files = written,
            overwritten = overwritten,
            configCreated = configCreated,
            configKept = configKept,
            inherited = inherited,
            requires = strList(entry, "requires"),
            version = entry.get("version")?.asString ?: ""
        )
    }

    /**
     * 更新已装技能（name 为空时更新全部已装技能；逐个处理并汇总）。
     * 只下载 sha 不同/本地缺失的文件，保留本地 config.json、继承标记与 .hub.json。
     */
    suspend fun updateSkills(name: String? = null): List<SkillUpdateResult> = withContext(Dispatchers.IO) {
        val index = fetchIndex()
        val targets: List<String> = if (!name.isNullOrBlank()) {
            listOf(name.trim())
        } else {
            SkillStore.list(context).map { it.name }
        }
        val out = ArrayList<SkillUpdateResult>()
        val skillsDir = SkillStore.dir(context)
        for (skillName in targets) {
            try {
                if (!NAME_RE.matches(skillName)) throw RuntimeException("非法技能名 '$skillName'")
                val dest = File(skillsDir, skillName)
                if (!dest.isDirectory || !File(dest, "skill.py").isFile) {
                    throw RuntimeException("未安装技能 '$skillName'")
                }
                val meta = SkillUpdatePlan.readMeta(dest)
                val entry = findEntry(index, skillName)
                if (entry == null) {
                    out.add(
                        SkillUpdateResult(
                            name = skillName,
                            updated = false,
                            needsUpdate = false,
                            action = "error",
                            fromVersion = meta?.version.orEmpty(),
                            toVersion = "",
                            filesWritten = emptyList(),
                            filesSkipped = 0,
                            configPreserved = File(dest, "config.json").isFile,
                            error = "远程仓库没有技能 '$skillName'"
                        )
                    )
                    continue
                }
                val remoteVersion = entry.get("version")?.asString ?: ""
                val path = entryPath(entry, skillName)
                val remoteEntries = fetchRemoteFiles(path)
                if (remoteEntries.isEmpty()) throw RuntimeException("技能 '$path' 目录为空或未找到文件")
                val byName = remoteEntries.associateBy { it.name }
                val remoteHashes = LinkedHashMap<String, String>()
                for (f in remoteEntries) {
                    if (isPreservedLocal(f.name)) continue
                    remoteHashes[f.name] = f.sha.ifBlank {
                        // 缺少 sha 时以文件内容计算（下载一次即可，此处仅哈希）
                        SkillUpdatePlan.blobSha(httpGetBytes(f.downloadUrl))
                    }
                }
                val checkPaths = LinkedHashSet<String>()
                checkPaths.addAll(remoteHashes.keys)
                meta?.files?.keys?.let { checkPaths.addAll(it) }
                val localHashes = SkillUpdatePlan.computeLocalHashes(dest, checkPaths)
                val plan = SkillUpdatePlan.compute(
                    name = skillName,
                    remoteVersion = remoteVersion,
                    remoteFiles = remoteHashes,
                    meta = meta,
                    repo = config.repoId,
                    branch = config.branchName,
                    localHashes = localHashes
                )
                val configPreserved = File(dest, "config.json").isFile
                if (!plan.needsUpdate) {
                    out.add(
                        SkillUpdateResult(
                            name = skillName,
                            updated = false,
                            needsUpdate = false,
                            action = "up_to_date",
                            fromVersion = meta?.version.orEmpty(),
                            toVersion = remoteVersion,
                            filesWritten = emptyList(),
                            filesSkipped = plan.filesUnchanged.size,
                            configPreserved = configPreserved,
                            reason = plan.reason
                        )
                    )
                    continue
                }

                val written = ArrayList<String>()
                for (rel in plan.filesToDownload) {
                    if (isPreservedLocal(rel)) continue
                    val f = byName[rel] ?: continue
                    if (f.name.contains('/') || f.name.contains('\\') || f.name.contains("..")) continue
                    val bytes = httpGetBytes(f.downloadUrl)
                    writeAtomically(File(dest, rel), bytes)
                    written.add(rel)
                }
                // 写回最新版本记录（保留本地的 config.json / 继承标记 / 原有未变文件）
                SkillUpdatePlan.writeMeta(
                    dest,
                    SkillUpdatePlan.HubMeta(
                        name = skillName,
                        version = remoteVersion,
                        repo = config.repoId,
                        branch = config.branchName,
                        files = remoteHashes
                    )
                )
                out.add(
                    SkillUpdateResult(
                        name = skillName,
                        updated = true,
                        needsUpdate = true,
                        action = "updated",
                        fromVersion = meta?.version.orEmpty(),
                        toVersion = remoteVersion,
                        filesWritten = written,
                        filesSkipped = plan.filesUnchanged.size,
                        configPreserved = configPreserved,
                        reason = plan.reason
                    )
                )
            } catch (e: Exception) {
                out.add(
                    SkillUpdateResult(
                        name = skillName,
                        updated = false,
                        needsUpdate = false,
                        action = "error",
                        fromVersion = SkillUpdatePlan.readMeta(File(skillsDir, skillName))?.version.orEmpty(),
                        toVersion = "",
                        filesWritten = emptyList(),
                        filesSkipped = 0,
                        configPreserved = File(File(skillsDir, skillName), "config.json").isFile,
                        error = e.message ?: e.javaClass.simpleName
                    )
                )
            }
        }
        // 更新完成后重扫注册：SkillTool 按 skill.py 签名自动重载；这里触发一次 SkillStore 扫描确保一致。
        runCatching { SkillStore.list(context) }
        out
    }

    private fun findEntry(index: JsonObject, name: String): JsonObject? =
        index.getAsJsonArray("skills")
            ?.map { it.asJsonObject }
            ?.firstOrNull { it.get("name")?.asString == name }

    private fun entryPath(entry: JsonObject, name: String): String {
        val path = (entry.get("path")?.asString ?: name).trim().trim('/')
        if (path.isEmpty() || path.contains("..")) throw RuntimeException("技能 path 非法")
        return path
    }

    private fun fetchRemoteFiles(path: String): List<RemoteFileEntry> {
        val listBody = httpGetText(contentsUrl(path))
        val listEl = JsonParser.parseString(listBody)
        if (!listEl.isJsonArray) throw RuntimeException("技能 '$path' 不是文件夹")
        val out = ArrayList<RemoteFileEntry>()
        for (el in listEl.asJsonArray) {
            val o = el.asJsonObject
            if ((o.get("type")?.asString ?: "") != "file") continue
            val fname = o.get("name")?.asString ?: continue
            // 目录内文件都在同一层，拒绝任何路径穿越
            if (fname.contains('/') || fname.contains('\\') || fname.contains("..")) continue
            val dl = o.get("download_url")?.asString ?: continue
            val sha = o.get("sha")?.asString ?: ""
            out.add(RemoteFileEntry(fname, sha, dl))
        }
        return out
    }

    private fun isPreservedLocal(name: String): Boolean =
        name == "config.json" || name == ".inherited.json" || name == SkillUpdatePlan.META_FILE || name.endsWith(".conf")

    private fun writeAtomically(target: File, bytes: ByteArray) {
        target.parentFile?.let { if (!it.exists()) it.mkdirs() }
        val tmp = File(target.parentFile, "${target.name}.tmp")
        tmp.writeBytes(bytes)
        if (!tmp.renameTo(target)) {
            tmp.delete()
            target.writeBytes(bytes)
        }
    }

    private fun strList(o: JsonObject, key: String): List<String> {
        val arr = o.getAsJsonArray(key) ?: return emptyList()
        return arr.mapNotNull { it.asString }
    }

    private companion object {
        val NAME_RE = Regex("^[A-Za-z0-9_.-]{1,64}$")
    }
}
