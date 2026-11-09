package local.monitor

import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration

data class NotificationTarget(val type: String, val id: String)

class OneBotNotifier(private val config: OneBotConfig, private val token: String) : AutoCloseable {
    private val http = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1)
        .connectTimeout(Duration.ofSeconds(3)).build()

    fun send(target: NotificationTarget, text: String) {
        // Text segments prevent log/report content from being interpreted as CQ codes.
        var remaining = text
        while (remaining.isNotEmpty()) {
            var end = minOf(3000, remaining.length)
            if (end < remaining.length && remaining[end - 1].isHighSurrogate()) end--
            val part = remaining.substring(0, end)
            val payload = mapOf(
                "message_type" to target.type,
                (if (target.type == "group") "group_id" else "user_id") to target.id,
                "message" to listOf(mapOf("type" to "text", "data" to mapOf("text" to part)))
            )
            val builder = HttpRequest.newBuilder(URI(config.apiUrl.trimEnd('/') + "/send_msg"))
                .timeout(Duration.ofSeconds(10)).header("Content-Type", "application/json")
            if (token.isNotBlank()) builder.header("Authorization", "Bearer $token")
            val response = try {
                http.send(builder.POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(payload))).build(), HttpResponse.BodyHandlers.ofString())
            } catch (_: Exception) { error("OneBot 推送连接失败或超时") }
            check(response.statusCode() in 200..299) { "OneBot 推送 HTTP ${response.statusCode()}" }
            val result = try { json.readTree(response.body()) } catch (_: Exception) { error("OneBot 推送响应格式无效") }
            check(result.path("status").asText() == "ok" && result.path("retcode").asInt(-1) == 0) { "OneBot 推送失败，请检查目标和协议端状态" }
            remaining = remaining.substring(end)
        }
    }

    override fun close() { http.close() }
}
