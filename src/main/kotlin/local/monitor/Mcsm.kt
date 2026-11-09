package local.monitor

import com.fasterxml.jackson.databind.JsonNode
import java.net.URI
import java.net.URLEncoder
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration

class Mcsm(private val config: McsmConfig, private val apiKey: String) : AutoCloseable {
    private val http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build()

    fun statuses(): List<CheckResult> = config.instances.map { target ->
        if (apiKey.isBlank()) CheckResult(target.name, false, "待配置 MCSM API Key")
        else try {
            val data = request("/api/instance", target)
            val code = data.path("status").asInt(-1)
            val state = when (code) { 0 -> "已停止"; 1 -> "正在停止"; 2 -> "正在启动"; 3 -> "运行中"; -1 -> "状态缺失"; else -> "未知状态 $code" }
            CheckResult(target.name, code == 3, state)
        } catch (e: Exception) { CheckResult(target.name, false, e.message ?: "MCSM 请求失败") }
    }

    fun control(name: String, action: String): String {
        val target = config.instances.singleOrNull { it.name == name } ?: error("实例未配置：$name")
        require(target.allowControl) { "该实例未开放控制：$name" }
        val route = when (action) { "启动" -> "open"; "停止" -> "stop"; "重启" -> "restart"; else -> error("不支持的操作") }
        val data = request("/api/protected_instance/$route", target)
        // MCSM may return an empty object after a timeout: never claim completion.
        return if (data.path("instances").isArray && data.path("instances").size() > 0) {
            "已提交${action}请求：$name。使用“实例”查询最终状态。"
        } else "MCSM 已响应，操作结果尚未确认：$name。请查询实例状态。"
    }

    private fun request(path: String, target: InstanceTarget): JsonNode {
        check(apiKey.isNotBlank()) { "待配置 MCSM API Key" }
        fun encode(s: String) = URLEncoder.encode(s, Charsets.UTF_8)
        val uri = URI(config.baseUrl.trimEnd('/') + path + "?daemonId=${encode(target.daemonId)}&uuid=${encode(target.uuid)}")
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
