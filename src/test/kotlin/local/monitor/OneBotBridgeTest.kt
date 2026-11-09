package local.monitor

import io.ktor.http.ContentType
import io.ktor.server.application.call
import io.ktor.server.application.install
import io.ktor.server.cio.CIO
import io.ktor.server.engine.embeddedServer
import io.ktor.server.request.receiveText
import io.ktor.server.response.respondText
import io.ktor.server.routing.post
import io.ktor.server.routing.routing
import io.ktor.server.websocket.WebSockets
import io.ktor.server.websocket.webSocket
import io.ktor.websocket.Frame
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import java.util.concurrent.CopyOnWriteArrayList

class OneBotBridgeTest {
    @Test
    fun `real simbot adapter receives websocket event and replies over HTTP`() = runBlocking {
        val events = Channel<String>(Channel.UNLIMITED)
        val replies = Channel<String>(Channel.UNLIMITED)
        val authorization = CopyOnWriteArrayList<String?>()
        val server = embeddedServer(CIO, host = "127.0.0.1", port = 0) {
            install(WebSockets)
            routing {
                post("/{action}") {
                    authorization += call.request.headers["Authorization"]
                    val body = call.receiveText()
                    val data = when (call.parameters["action"]) {
                        "get_login_info" -> """{"user_id":10000001,"nickname":"test-bot"}"""
                        "send_msg" -> { replies.send(body); """{"message_id":123}""" }
                        else -> "{}"
                    }
                    call.respondText("""{"status":"ok","retcode":0,"data":$data}""", ContentType.Application.Json)
                }
                webSocket("/events") {
                    authorization += call.request.headers["Authorization"]
                    for (event in events) send(Frame.Text(event))
                }
            }
        }.start(wait = false)
        val port = server.resolvedConnectors().single().port
        val config = Config(onebot = OneBotConfig(
            enabled = true, apiUrl = "http://127.0.0.1:$port", eventUrl = "ws://127.0.0.1:$port/events", adminIds = setOf("12345")
        ))
        try {
            Probes().use { probes -> Mcsm(config.mcsm, "").use { mcsm ->
                val commands = Commands(config, Metrics(config), probes, mcsm)
                OneBotBridge(config.onebot, "test-token", commands).use { bridge ->
                    withTimeout(15000) {
                        bridge.start()
                        fun event(user: Long, id: Int): String = """{
                          "time":1794236400,"self_id":10000001,"post_type":"message",
                          "message_type":"private","sub_type":"friend","message_id":$id,
                          "user_id":$user,"message":[{"type":"text","data":{"text":"/监控 帮助"}}],
                          "raw_message":"/监控 帮助","font":0,"sender":{"user_id":$user,"nickname":"tester","sex":"unknown","age":0}
                        }"""
                        events.send(event(54321, 1))
                        events.send(event(12345, 2))
                        val reply = json.readTree(replies.receive())
                        assertEquals("12345", reply.path("user_id").asText())
                        assertTrue(reply.path("message").toString().contains("系统状态"))
                        assertTrue(authorization.size >= 3)
                        assertTrue(authorization.all { it == "Bearer test-token" })
                    }
                }
            } }
        } finally {
            events.close()
            server.stop(0, 1000)
        }
    }
}
