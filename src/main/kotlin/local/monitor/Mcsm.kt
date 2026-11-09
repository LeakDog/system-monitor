package local.monitor

import com.fasterxml.jackson.databind.JsonNode
import java.net.URI
import java.net.URLEncoder
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration

class Mcsm(private val config: McsmConfig, private val apiKey: String) : AutoCloseable {
    // MCSM's HTTP server can close Java's default h2c upgrade requests without a response.
    private val http = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1)
        .connectTimeout(Duration.ofSeconds(3)).build()

    fun statuses(query: String? = null): List<CheckResult> = config.instances
        .filter { query == null || it.name.contains(query.trim(), ignoreCase = true) }
        .map { status(it.name) }

    fun status(name: String): CheckResult {
        val target = target(name)
        return try {
            val code = request("/api/instance", target).path("status").asInt(-1)
            val state = when (code) { 0 -> "已停止"; 1 -> "正在停止"; 2 -> "正在启动"; 3 -> "运行中"; -1 -> "状态缺失"; else -> "未知状态 $code" }
            CheckResult(target.name, code == 3, state)
        } catch (e: Exception) { CheckResult(target.name, false, e.message ?: "MCSM 请求失败") }
    }

    fun info(name: String): String {
        val target = target(name)
        val state = status(name)
        return "【实例详情 · ${target.name}】\n状态：${state.detail}\n节点 ID：${target.daemonId}\n实例 ID：${target.uuid}\n控制权限：${if (target.allowControl) "已开放（启动 / 停止 / 重启）" else "只读（状态 / 日志）"}"
    }

    fun target(name: String): InstanceTarget {
        val query = name.trim()
        require(query.isNotEmpty()) { "请提供实例名称" }
        config.instances.singleOrNull { it.name == query }?.let { return it }
        val exact = config.instances.filter { it.name.equals(query, ignoreCase = true) }
        val matches = exact.ifEmpty { config.instances.filter { it.name.contains(query, ignoreCase = true) } }
        check(matches.isNotEmpty()) { "实例未配置或未匹配：$query。使用 /mon list 查看实例。" }
        check(matches.size == 1) { "匹配到多个实例，请输入更完整的名称：\n" + matches.joinToString("\n") { "· ${it.name}" } }
        return matches.single()
    }

    fun controlTarget(name: String): InstanceTarget = target(name).also {
        require(it.allowControl) { "该实例未开放控制：${it.name}" }
    }

    fun control(name: String, action: String): String {
        val target = controlTarget(name)
        val route = when (action) { "启动" -> "open"; "停止" -> "stop"; "重启" -> "restart"; else -> error("不支持的操作") }
        val data = request("/api/protected_instance/$route", target)
        // MCSM may return an empty object after a timeout: never claim completion.
        return if (data.path("instances").isArray && data.path("instances").size() > 0) {
            "已提交${action}请求：${target.name}。使用“实例”查询最终状态。"
        } else "MCSM 已响应，操作结果尚未确认：${target.name}。请查询实例状态。"
    }

    fun logs(name: String): String {
        val target = target(name)
        val data = request("/api/protected_instance/outputlog", target, mapOf("size" to "16384"))
        check(data.isTextual) { "MCSM 日志响应格式无效" }
        val text = data.asText()
            .replace(Regex("(?:\u001B\\]|\u009D)[^\u0007\u001B\u009C]*(?:\u0007|\u001B\\\\|\u009C|$)"), "")
            .replace(Regex("(?:\u001B\\[|\u009B)[0-?]*[ -/]*[@-~]"), "")
            .replace(Regex("\u001B[ -/]*[@-Z\\\\-_]"), "")
            .replace("\r\n", "\n").replace('\r', '\n')
            .filter { it == '\n' || it == '\t' || !it.isISOControl() }
            .trimEnd()
        if (text.isBlank()) return "实例日志快照：${target.name}\n暂无控制台日志"
        val lines = text.lines().takeLast(40).joinToString("\n")
        var tail = lines.takeLast(3000)
        if (tail.firstOrNull()?.isLowSurrogate() == true) tail = tail.drop(1)
        val notice = if (tail.length < text.length) "（较早内容已截断）\n" else ""
        return "实例日志快照：${target.name}（最近日志，最多 40 行 / 3000 字符）\n$notice$tail"
    }

    private fun request(path: String, target: InstanceTarget, extra: Map<String, String> = emptyMap()): JsonNode {
        check(apiKey.isNotBlank()) { "待配置 MCSM API Key" }
        fun encode(s: String) = URLEncoder.encode(s, Charsets.UTF_8)
        val query = (mapOf("daemonId" to target.daemonId, "uuid" to target.uuid) + extra)
            .entries.joinToString("&") { (key, value) -> "${encode(key)}=${encode(value)}" }
        val uri = URI(config.baseUrl.trimEnd('/') + path + "?" + query)
        val response = try {
            http.send(HttpRequest.newBuilder(uri).header("x-request-api-key", apiKey).timeout(Duration.ofSeconds(8)).GET().build(), HttpResponse.BodyHandlers.ofString())
        } catch (_: Exception) { error("MCSM 连接失败或请求超时") }
        check(response.statusCode() in 200..299) { "MCSM HTTP ${response.statusCode()}" }
        val body = try { json.readTree(response.body()) } catch (_: Exception) { error("MCSM 返回无效 JSON") }
        check(body.path("status").asInt() == 200) { "MCSM API 失败（状态 ${body.path("status").asInt()}），请检查权限及实例 ID" }
        return body.get("data") ?: error("MCSM 响应缺少 data")
    }

    override fun close() { http.close() }
}
