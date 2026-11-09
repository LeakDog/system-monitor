package local.monitor

import com.sun.net.httpserver.HttpServer
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.net.InetSocketAddress
import java.nio.file.Files
import java.nio.file.Path
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.concurrent.atomic.AtomicInteger

class NotificationsTest {
    @TempDir lateinit var directory: Path
    private class TestClock : Clock() {
        var now = Instant.parse("2026-11-10T00:00:00Z")
        override fun instant() = now
        override fun getZone(): ZoneId = ZoneOffset.UTC
        override fun withZone(zone: ZoneId): Clock = Clock.fixed(now, zone)
        fun advance(seconds: Long) { now = now.plusSeconds(seconds) }
    }
    private fun config() = Config(
        onebot = OneBotConfig(enabled = true, adminIds = setOf("12345")),
        notifications = NotificationConfig(privateIds = setOf("12345"), alerts = AlertConfig(
            enabled = true, checkSeconds = 10, consecutiveFailures = 2, repeatSeconds = 60,
            memoryPercent = null, diskPercent = null
        ), push = PushConfig(enabled = true, intervalMinutes = 1))
    )
    private fun report(cpu: Double?) = Report("test", Snapshot("now", "os", "cpu", cpu, 4, 100, 20, 60,
        emptyList(), emptyList(), emptyList(), emptyList(), emptyList(), emptyList()), emptyList(), emptyList())

    @Test
    fun `alerts debounce repeat recover and switches stop future sends`() {
        val settings = NotificationSettings(config(), null)
        val clock = TestClock()
        var cpu: Double? = 95.0
        val sent = mutableListOf<String>()
        val engine = Notifications(settings, { report(cpu) }, { _, text -> sent += text }, clock)
        engine.tick()
        clock.advance(10); engine.tick()
        assertEquals(0, sent.size)
        cpu = null
        clock.advance(10); engine.tick() // Unknown resets consecutive failures, without claiming recovery.
        cpu = 95.0
        clock.advance(10); engine.tick()
        assertEquals(0, sent.size)
        clock.advance(10); engine.tick()
        assertTrue(sent.single().contains("【告警】"))
        clock.advance(20); engine.tick()
        assertTrue(sent.last().contains("【定时推送】"))
        assertEquals(2, sent.size)
        clock.advance(40); engine.tick()
        assertEquals(3, sent.size)
        cpu = 20.0
        clock.advance(10); engine.tick()
        assertTrue(sent.last().contains("【恢复】"))
        settings.command("alert", "off")
        settings.command("push", "off")
        clock.advance(1000); engine.tick()
        assertEquals(4, sent.size)
        settings.command("push", "interval 2")
        settings.command("push", "on")
        engine.tick()
        clock.advance(119); engine.tick()
        assertEquals(4, sent.size)
        clock.advance(1); engine.tick()
        assertEquals(5, sent.size)
    }

    @Test
    fun `failed deliveries retry only on checks without duplicating successful targets`() {
        val base = config()
        val settings = NotificationSettings(base.copy(notifications = base.notifications.copy(
            privateIds = setOf("12345", "67890"), push = PushConfig(),
            alerts = base.notifications.alerts.copy(consecutiveFailures = 1)
        )), null)
        val clock = TestClock()
        val delivered = mutableListOf<String>()
        var fail = true
        val engine = Notifications(settings, { report(95.0) }, { target, _ ->
            if (target.id == "67890" && fail) error("offline")
            delivered += target.id
        }, clock)
        engine.tick(); clock.advance(10); engine.tick()
        assertEquals(listOf("12345"), delivered)
        fail = false
        engine.tick()
        assertEquals(1, delivered.size)
        clock.advance(10); engine.tick()
        assertEquals(listOf("12345", "67890"), delivered)
    }

    @Test
    fun `settings persist independently and validate targets and intervals`() {
        val file = directory.resolve("monitor.json")
        val base = config()
        Files.writeString(file, json.writeValueAsString(base))
        val settings = NotificationSettings(base, file)
        settings.command("alert", "off")
        settings.command("push", "interval 5")
        val saved = json.readTree(Files.readString(file))
        assertFalse(saved.path("notifications").path("alerts").path("enabled").asBoolean())
        assertEquals(5, saved.path("notifications").path("push").path("intervalMinutes").asInt())
        assertEquals("12345", saved.path("onebot").path("adminIds").first().asText())
        assertThrows(IllegalArgumentException::class.java) { settings.command("push", "interval 0") }
        assertEquals(5L, settings.current.push.intervalMinutes)
        val empty = NotificationSettings(Config(), null)
        assertThrows(IllegalArgumentException::class.java) { empty.command("alert", "on") }
        val broken = NotificationSettings(base, directory.resolve("missing/monitor.json"))
        assertThrows(IllegalStateException::class.java) { broken.command("alert", "off") }
        assertTrue(broken.current.alerts.enabled)
    }

    @Test
    fun `notifier sends authenticated text segments to private and group targets and rejects errors`() {
        val calls = mutableListOf<com.fasterxml.jackson.databind.JsonNode>()
        val status = AtomicInteger(0)
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/send_msg") { e ->
            assertEquals("Bearer test-token", e.requestHeaders.getFirst("Authorization"))
            calls.add(json.readTree(e.requestBody))
            val body = json.writeValueAsBytes(mapOf("status" to if (status.get() == 0) "ok" else "failed", "retcode" to status.get()))
            e.sendResponseHeaders(200, body.size.toLong())
            e.responseBody.use { it.write(body) }
        }
        server.start()
        try {
            OneBotNotifier(OneBotConfig(apiUrl = "http://127.0.0.1:${server.address.port}"), "test-token").use { notifier ->
                val message = "x".repeat(2999) + "😀[CQ:at,qq=all]"
                notifier.send(NotificationTarget("private", "12345"), message)
                assertEquals(2, calls.size)
                assertEquals(message, calls.joinToString("") { it.path("message").first().path("data").path("text").asText() })
                assertEquals("text", calls.first().path("message").first().path("type").asText())
                assertEquals("12345", calls.first().path("user_id").asText())
                notifier.send(NotificationTarget("group", "67890"), "hello")
                assertEquals("67890", calls.last().path("group_id").asText())
                status.set(100)
                assertThrows(IllegalStateException::class.java) { notifier.send(NotificationTarget("private", "12345"), "failure") }
            }
        } finally { server.stop(0) }
    }
}
