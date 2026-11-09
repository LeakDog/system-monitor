package local.monitor

import com.sun.net.httpserver.HttpServer
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

class IntegrationTest {
    @Test
    fun `QQ authorization requires trusted sender and exact prefix boundary`() {
        val policy = AccessPolicy(OneBotConfig(adminIds = setOf("12345")))
        assertNull(policy.command("54321", "/监控 重启 demo"))
        assertNull(policy.command("12345", "/监控重启 demo"))
        assertNull(policy.command("12345", "其他消息 /监控 重启 demo"))
        assertEquals("重启 demo", policy.command("12345", " /监控 重启 demo "))
        assertNull(policy.command("54321", "/mon rs demo"))
        assertNull(policy.command("12345", "/monitor rs demo"))
        assertEquals("帮助", policy.command("12345", "/MON"))
        assertEquals("RS demo", policy.command("12345", "/MON RS demo"))
        assertThrows(IllegalArgumentException::class.java) { Config(onebot = OneBotConfig(enabled = true)).validate() }
    }

    @Test
    fun `MCSM allowlist and API envelope are enforced before control`() {
        val calls = AtomicInteger()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/api/") { exchange ->
            calls.incrementAndGet()
            val query = exchange.requestURI.rawQuery
            assertEquals("HTTP/1.1", exchange.protocol)
            assertNull(exchange.requestHeaders.getFirst("Upgrade"), "MCSM does not accept h2c upgrade requests")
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
                Probes().use { probes ->
                    val config = Config(mcsm = McsmConfig(url, listOf(readOnly)))
                    val commands = Commands(config, Metrics(config), probes, client)
                    val previous = calls.get()
                    assertTrue(commands.execute("STATUS demo").text.contains("运行中"))
                    assertEquals(previous + 1, calls.get())
                    val info = commands.execute("详情 demo").text
                    assertTrue(info.contains("instance1"))
                    assertTrue(info.contains("只读"))
                    assertTrue(commands.execute("status Demo").text.contains("正常 · demo"))
                    assertEquals(previous + 3, calls.get())
                    assertTrue(commands.execute("info").text.contains("用法"))
                    assertEquals("pong · 监控助手在线", commands.execute("PING").text)
                    assertTrue(commands.execute("list unexpected").text.contains("没有匹配"))
                    assertEquals(previous + 3, calls.get())
                    val help = commands.execute("help").text
                    assertTrue(help.contains("【系统监控】"))
                    assertTrue(help.contains("【实例管理】"))
                    assertTrue(help.contains("【工具】"))
                    assertTrue(commands.execute("help TAIL").text.contains("40 行 / 3000 字符"))
                    assertTrue(commands.execute("帮助 rs").text.contains("allowControl"))
                    assertTrue(commands.execute("help unknown").text.contains("未找到指令"))
                }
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
    fun `log snapshots enforce access and preserve only bounded readable recent output`() {
        val calls = AtomicInteger()
        val output = AtomicReference<Any>("\u001B]0;window title\u0007\u001B[31m旧行\u001B[0m\r\n最新\u0000\u001B[?25l\n")
        val status = AtomicInteger(200)
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/api/protected_instance/outputlog") { exchange ->
            calls.incrementAndGet()
            assertEquals("GET", exchange.requestMethod)
            assertNull(exchange.requestHeaders.getFirst("Upgrade"))
            assertEquals("testKey", exchange.requestHeaders.getFirst("x-request-api-key"))
            assertEquals("daemonId=daemon1&uuid=instance1&size=16384", exchange.requestURI.rawQuery)
            val body = json.writeValueAsBytes(mapOf("status" to status.get(), "data" to output.get()))
            exchange.sendResponseHeaders(200, body.size.toLong())
            exchange.responseBody.use { it.write(body) }
        }
        server.start()
        try {
            val config = Config(
                mcsm = McsmConfig("http://127.0.0.1:${server.address.port}", listOf(InstanceTarget("Demo server", "daemon1", "instance1"))),
                onebot = OneBotConfig(adminIds = setOf("12345"))
            )
            Probes().use { probes -> Mcsm(McsmConfig(), "").use { empty ->
                assertEquals("未配置 MCSM 实例", Commands(Config(), Metrics(Config()), probes, empty).execute("LIST").text)
            } }
            Probes().use { probes -> Mcsm(config.mcsm, "testKey").use { client ->
                val commands = Commands(config, Metrics(config), probes, client)
                val policy = AccessPolicy(config.onebot)
                policy.command("54321", "/mon log Demo server")?.let { commands.execute(it) }
                assertTrue(commands.execute("log").text.contains("用法"))
                assertTrue(commands.execute("log missing").text.contains("实例未配置"))
                assertEquals(0, calls.get())
                val reply = commands.execute(policy.command("12345", "/MON LOG DEMO")!!).text
                assertTrue(reply.startsWith("实例日志快照：Demo server"))
                assertTrue(reply.endsWith("旧行\n最新"))
                assertFalse(reply.contains('\u001B'))
                assertFalse(reply.contains("window title"))
                output.set((1..60).joinToString("\n") { "line-$it" })
                val lines = commands.execute("logs Demo server").text.substringAfter("（较早内容已截断）\n").lines()
                assertEquals(40, lines.size)
                assertEquals("line-21", lines.first())
                assertEquals("line-60", lines.last())
                output.set("old" + "😀" + "x".repeat(2999))
                val tail = client.logs("Demo server").substringAfter("（较早内容已截断）\n")
                assertEquals("x".repeat(2999), tail)
                output.set("\u001B[0m\r\n")
                assertTrue(commands.execute("日志 Demo server").text.contains("暂无控制台日志"))
                output.set(mapOf("unexpected" to "secret backend error"))
                assertTrue(clientError(client).contains("日志响应格式无效"))
                output.set("secret backend error")
                status.set(403)
                val error = commands.execute("log Demo server").text
                assertTrue(error.contains("403"))
                assertFalse(error.contains("secret backend"))
                Mcsm(config.mcsm, "").use { missingKey ->
                    val previous = calls.get()
                    assertTrue(clientError(missingKey).contains("API Key"))
                    assertEquals(previous, calls.get())
                }
            } }
        } finally { server.stop(0) }
    }

    private fun clientError(client: Mcsm): String =
        assertThrows(IllegalStateException::class.java) { client.logs("Demo server") }.message!!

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
