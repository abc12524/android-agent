package com.androidagent.data.tools

import android.content.Context
import com.androidagent.AndroidAgentApp
import com.google.gson.Gson

/**
 * Python 代码执行工具
 * 通过嵌入式 Termux Python 二进制在 Android 本地运行 Python 代码。
 *
 * Python 环境在 App 启动时后台解压，首次调用 execute_python 会等待解压完成。
 *
 * 支持:
 * - code:  执行 Python 代码片段（mode 缺省；cmd / exec / run 等别名内部同样按 code 执行）
 * - script: 运行 Python 脚本文件
 * - pip:   pip install 安装第三方包
 * - info:  查询 Python 环境信息
 */
class PythonTool : Tool {

    private val gson = Gson()

    override val name: String = "execute_python"

    override val description: String =
        "在 Android 设备本地执行 Python 代码。内置 Python 3.13 + pip（清华源），" +
        "支持标准库和 pip 安装的第三方包。可执行代码片段、运行脚本文件、pip 安装包。"

    override val parameters: Map<String, Any> = mapOf(
        "type" to "object",
        "properties" to mapOf(
            "action" to mapOf(
                "type" to "string",
                "description" to "操作类型: 'code'（执行代码）、'script'（运行脚本文件）、'pip'（pip install 安装包）、'info'（查环境信息）",
                "enum" to listOf("code", "script", "pip", "info")
            ),
            "code" to mapOf(
                "type" to "string",
                "description" to "要执行的 Python 代码（action=code 时必填）"
            ),
            "script_path" to mapOf(
                "type" to "string",
                "description" to "Python 脚本文件路径（action=script 时必填，如 /PATH/TO/FILE）"
            ),
            "packages" to mapOf(
                "type" to "string",
                "description" to "pip install 的包名（action=pip 时必填，多个用空格隔开，如 'requests pandas'）"
            )
        ),
        "required" to listOf("action")
    )

    override suspend fun execute(args: Map<String, Any>): String {
        val rawMode = ((args["mode"] as? String) ?: (args["action"] as? String)).orEmpty()
        val action = resolveMode(rawMode, args)

        // 等待 Python 环境初始化（最多等 60 秒）
        if (!PythonManager.isReady()) {
            if (PythonManager.status == PythonManager.InitStatus.FAILED) {
                return """{"error": "Python 环境初始化失败: ${PythonManager.getInitError()}，请重启 App 重试"}"""
            }
            val ready = PythonManager.waitForInit(60000)
            if (!ready) {
                return """{"error": "Python 环境初始化失败: ${PythonManager.getInitError()}"}"""
            }
        }

        return try {
            when (action) {
                "code" -> {
                    val code = extractCode(args)
                        ?: return """{"error": "缺少 code 参数"}"""
                    val result = PythonManager.executeCode(code)
                    gson.toJson(mapOf(
                        "success" to result.success,
                        "output" to result.output,
                        "exit_code" to result.exitCode
                    ))
                }
                "script" -> {
                    val scriptPath = args["script_path"] as? String ?: return """{"error": "缺少 script_path 参数"}"""
                    val result = PythonManager.executeScript(scriptPath)
                    gson.toJson(mapOf(
                        "success" to result.success,
                        "output" to result.output,
                        "exit_code" to result.exitCode
                    ))
                }
                "pip" -> {
                    val packages = args["packages"] as? String ?: return """{"error": "缺少 packages 参数"}"""
                    val result = PythonManager.pipInstall(packages)
                    gson.toJson(mapOf(
                        "success" to result.success,
                        "output" to result.output,
                        "exit_code" to result.exitCode
                    ))
                }
                "info" -> {
                    val result = PythonManager.systemInfo()
                    gson.toJson(mapOf(
                        "success" to result.success,
                        "output" to result.output,
                        "exit_code" to result.exitCode
                    ))
                }
                else -> """{"error": "未知操作: $action"}"""
            }
        } catch (e: Exception) {
            """{"error":"Python 调用失败: ${e.message}"}"""
        }
    }

    /**
     * mode 归一化（纯内部兼容行为，不暴露给 LLM，工具 schema/usage 保持不变）：
     * - 缺省/空白 → code；
     * - cmd / exec / run 等别名 → code；
     * - 未知 mode 但带了 code 类参数 → 按 code 执行；
     * - script / pip / info 保持原语义。
     */
    private fun resolveMode(raw: String, args: Map<String, Any>): String {
        val m = raw.trim().lowercase()
        if (m.isEmpty()) return "code"
        if (m in CODE_ALIASES) return "code"
        return when (m) {
            "script", "pip", "info" -> m
            else -> if (extractCode(args) != null) "code" else m
        }
    }

    /** 取代码正文：code 缺失时兼容 cmd / command / source / content 等参数名。 */
    private fun extractCode(args: Map<String, Any>): String? {
        for (k in CODE_KEYS) {
            val v = args[k]
            if (v is String && v.isNotBlank()) return v
        }
        return null
    }

    private companion object {
        val CODE_ALIASES = setOf(
            "code", "cmd", "command", "exec", "execute", "run", "eval",
            "python", "python3", "py"
        )
        val CODE_KEYS = listOf("code", "cmd", "command", "source", "content")
    }
}
