package local.monitor

import com.sun.net.httpserver.HttpServer
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.util.concurrent.atomic.AtomicInteger

class IntegrationTest {
    @Test
    fun `QQ authorization requires trusted sender and exact prefix boundary`() {
        val policy = AccessPolicy(OneBotConfig(adminIds = setOf("12345")))
        assertNull(policy.command("54321", "/监控 重启 demo"))
        assertNull(policy.command("12345", "/监控重启 demo"))
        assertNull(policy.command("12345", "其他消息 /监控 重启 demo"))
        assertEquals("重启 demo", policy.command("12345", " /监控 重启 demo "))
        assertThrows(IllegalArgumentException::class.java) { Config(onebot = OneBotConfig(enabled = true)).validate() }
    }

    @Test
    fun `MCSM allowlist and API envelope are enforced before control`() {
        val calls = AtomicInteger()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/api/") { exchange ->
            calls.incrementAndGet()
            val query = exchange.requestURI.rawQuery
            assertEquals("testKey", exchange.requestHeaders.getFirst("x-request-api-key"))
            assertFalse(query.contains("apikey"))
            assertTrue(query.contains("daemonId=daemon1"))
            assertTrue(query.contains("uuid=instance1"))
            val body = when (exchange.requestURI.path) {
                "/api/instance" -> """{"status":200,"data":{"status":3}}"""
                "/api/protected_instance/open" -> """{"status":200,"data":{"instances":[{"instanceUuid":"instance1"}]}}"""
                "/api/protected_instance/stop" -> """{"status":403,"data":"secret backend error"}"""
                else -> "{}"
            }.toByteArray()
            exchange.sendResponseHeaders(200, body.size.toLong())
            exchange.responseBody.use { it.write(body) }
        }
        server.start()
        try {
            val url = "http://127.0.0.1:${server.address.port}"
            val readOnly = InstanceTarget("demo", "daemon1", "instance1")
            Mcsm(McsmConfig(url, listOf(readOnly)), "testKey").use { client ->
                assertThrows(IllegalArgumentException::class.java) { client.control("demo", "启动") }
                assertThrows(IllegalStateException::class.java) { client.control("missing", "启动") }
                assertEquals(0, calls.get())
                assertTrue(client.statuses().single().ok)
            }
            Mcsm(McsmConfig(url, listOf(readOnly.copy(allowControl = true))), "testKey").use { client ->
                assertTrue(client.control("demo", "启动").contains("已提交"))
                val error = assertThrows(IllegalStateException::class.java) { client.control("demo", "停止") }
                assertFalse(error.message!!.contains("secret backend"))
            }
            Mcsm(McsmConfig(url, listOf(readOnly)), "").use { client ->
                val previous = calls.get()
                assertFalse(client.statuses().single().ok)
                assertEquals(previous, calls.get())
            }
        } finally { server.stop(0) }
    }

    @Test
    fun `HTTP and TCP probes distinguish health failure and refused connections`() {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/ok") { e -> e.sendResponseHeaders(204, -1); e.close() }
        server.createContext("/fail") { e -> e.sendResponseHeaders(503, -1); e.close() }
        server.start()
        val closedPort = ServerSocket(0).use { it.localPort }
        try {
            Probes().use { probes ->
                val url = "http://127.0.0.1:${server.address.port}"
                val results = probes.check(Config(
                    websites = listOf(Website("ok", "$url/ok"), Website("fail", "$url/fail")),
                    ports = listOf(PortTarget("open", "127.0.0.1", server.address.port), PortTarget("closed", "127.0.0.1", closedPort))
                ))
                assertEquals(listOf(true, false, true, false), results.map { it.ok })
            }
        } finally { server.stop(0) }
    }
}
