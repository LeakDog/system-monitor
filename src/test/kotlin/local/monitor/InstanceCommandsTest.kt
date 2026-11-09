package local.monitor

import com.sun.net.httpserver.HttpServer
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import java.net.InetSocketAddress
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.concurrent.CopyOnWriteArrayList

class InstanceCommandsTest {
    private class MutableClock(var now: Instant = Instant.parse("2026-11-10T00:00:00Z")) : Clock() {
        override fun instant() = now
        override fun getZone(): ZoneId = ZoneOffset.UTC
        override fun withZone(zone: ZoneId): Clock = Clock.fixed(now, zone)
        fun advance(seconds: Long) { now = now.plusSeconds(seconds) }
    }

    @Test
    fun `instance matching prioritizes exact names and rejects ambiguous controls`() {
        val targets = listOf("MaiBot", "MaiBot Test", "SnowLuma", "demo", "DEMO").mapIndexed { i, name ->
            InstanceTarget(name, "daemon", "id$i", true)
        }
        Mcsm(McsmConfig(instances = targets), "").use { client ->
            assertEquals("MaiBot", client.target("MaiBot").name)
            assertEquals("MaiBot", client.target("maibot").name)
            assertEquals("SnowLuma", client.target("  SNOW  ").name)
            assertEquals("demo", client.target("demo").name)
            assertThrows(IllegalStateException::class.java) { client.target("Demo") }
            val error = assertThrows(IllegalStateException::class.java) { client.control("mai", "启动") }
            assertTrue(error.message!!.contains("MaiBot Test"))
            assertThrows(IllegalStateException::class.java) { client.logs("missing") }
            assertThrows(IllegalArgumentException::class.java) { client.target(" ") }
            assertEquals(listOf("MaiBot", "MaiBot Test"), client.statuses("MAI").map { it.name })
        }
    }

    @Test
    fun `stop requires actor bound expiring single use confirmation and canonical cooldown`() {
        val requests = CopyOnWriteArrayList<String>()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/api/") { exchange ->
            requests += exchange.requestURI.toString()
            val body = """{"status":200,"data":{"instances":[{"instanceUuid":"id0"}]}}""".toByteArray()
            exchange.sendResponseHeaders(200, body.size.toLong())
            exchange.responseBody.use { it.write(body) }
        }
        server.start()
        try {
            val config = Config(mcsm = McsmConfig("http://127.0.0.1:${server.address.port}", listOf(
                InstanceTarget("MaiBot", "daemon", "id0", true),
                InstanceTarget("MaiBot Test", "daemon", "id1", true),
                InstanceTarget("SnowLuma", "daemon", "id2", false)
            )))
            val clock = MutableClock()
            Probes().use { probes -> Mcsm(config.mcsm, "test-key").use { client ->
                val commands = Commands(config, Metrics(config), probes, client, clock)
                fun run(input: String, actor: String = "admin1") = commands.execute(input, actor).text
                fun request(name: String): String {
                    val text = run("stop $name")
                    assertTrue(text.contains("目标实例："))
                    return Regex("/mon confirm ([a-f0-9]{8})").find(text)!!.groupValues[1]
                }
                assertTrue(run("stop mai").contains("多个实例"))
                assertTrue(run("stop snow").contains("未开放控制"))
                val first = request("maibot")
                assertEquals(0, requests.size)
                assertTrue(run("confirm $first", "admin2").contains("没有待确认"))
                assertTrue(run("confirm incorrect").contains("确认码不正确"))
                assertEquals(0, requests.size)
                assertTrue(run("confirm ${first.uppercase()}").contains("已提交停止请求：MaiBot"))
                assertEquals(1, requests.size)
                assertTrue(requests.single().contains("/stop?daemonId=daemon&uuid=id0"))
                assertTrue(run("confirm $first").contains("没有待确认"))
                assertTrue(run("up MAIBOT").contains("过于频繁"))
                assertEquals(1, requests.size)

                clock.advance(5)
                val expired = request("maibot")
                clock.advance(60)
                assertTrue(run("confirm $expired").contains("已过期"))
                val cancelled = request("maibot")
                assertTrue(run("cancel").contains("已取消停止：MaiBot"))
                assertTrue(run("confirm $cancelled").contains("没有待确认"))
                val replaced = request("maibot")
                val replacement = request("test")
                assertTrue(run("confirm $replaced").contains("确认码不正确"))
                assertEquals(1, requests.size)
                assertTrue(run("confirm $replacement").contains("已提交停止请求：MaiBot Test"))
                assertEquals(2, requests.size)
                assertTrue(requests.last().contains("uuid=id1"))
                val beforeRestart = request("maibot")
                val fresh = Commands(config, Metrics(config), probes, client, clock)
                assertTrue(fresh.execute("confirm $beforeRestart", "admin1").text.contains("没有待确认"))
                assertEquals(2, requests.size)
            } }
        } finally { server.stop(0) }
    }
}
