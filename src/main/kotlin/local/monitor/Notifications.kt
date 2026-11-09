package local.monitor

import org.slf4j.LoggerFactory
import java.time.Clock
import java.time.Instant

data class AlertReading(val key: String, val label: String, val bad: Boolean?)

fun alertReadings(report: Report, config: AlertConfig): List<AlertReading> = buildList {
    fun threshold(key: String, label: String, value: Double?, limit: Double?) {
        if (limit != null) add(AlertReading(key, "$label：${percent(value)}（阈值 ${percent(limit)}）", value?.let { it >= limit }))
    }
    val s = report.snapshot
    threshold("cpu", "CPU", s.cpuPercent, config.cpuPercent)
    threshold("memory", "内存", if (s.memoryTotal > 0) s.memoryUsed * 100.0 / s.memoryTotal else null, config.memoryPercent)
    s.disks.forEach { threshold("disk:${it.name}", "磁盘 ${it.name}", if (it.total > 0) it.used * 100.0 / it.total else null, config.diskPercent) }
    if (config.checkProcesses) s.processes.forEach { add(AlertReading("process:${it.name}", "进程 ${it.name}：${it.count} 个", it.count == 0)) }
    if (config.checkServices) s.services.forEach { add(AlertReading("service:${it.name}", "服务 ${it.name}：${it.detail}", !it.ok)) }
    if (config.checkEndpoints) report.checks.forEachIndexed { i, it -> add(AlertReading("endpoint:$i:${it.name}", "网站 / TCP ${it.name}：${it.detail}", !it.ok)) }
    report.instances.filter { it.name in config.instances }.forEach { add(AlertReading("instance:${it.name}", "实例 ${it.name}：${it.detail}", !it.ok)) }
}

class Notifications(
    private val settings: NotificationSettings,
    private val report: (Boolean) -> Report,
    private val send: (NotificationTarget, String) -> Unit,
    private val clock: Clock = Clock.systemUTC()
) {
    private val log = LoggerFactory.getLogger(javaClass)
    private data class State(var failures: Int = 0, val delivered: MutableMap<NotificationTarget, Instant> = mutableMapOf())
    private val states = mutableMapOf<String, State>()
    private var lastAlerts: AlertConfig? = null
    private var lastPush: PushConfig? = null
    private var nextCheck: Instant? = null
    private var nextPush: Instant? = null

    // Shared lock makes an OFF acknowledgement a boundary after which no old tick can send.
    fun tick() = synchronized(settings) {
        val config = settings.current
        val now = clock.instant()
        if (config.alerts != lastAlerts) {
            states.clear()
            nextCheck = if (config.alerts.enabled) now.plusSeconds(config.alerts.checkSeconds) else null
            lastAlerts = config.alerts
        }
        if (config.push != lastPush) {
            nextPush = if (config.push.enabled) now.plusSeconds(config.push.intervalMinutes * 60) else null
            lastPush = config.push
        }
        val checkDue = nextCheck?.let { !now.isBefore(it) } == true
        val pushDue = nextPush?.let { !now.isBefore(it) } == true
        if (!checkDue && !pushDue) return@synchronized
        // Advance before collection: failures never cause a one-second retry storm.
        if (checkDue) nextCheck = now.plusSeconds(config.alerts.checkSeconds)
        if (pushDue) nextPush = now.plusSeconds(config.push.intervalMinutes * 60)
        val value = report(pushDue)
        val targets = config.privateIds.map { NotificationTarget("private", it) } + config.groupIds.map { NotificationTarget("group", it) }
        if (checkDue) {
            val readings = alertReadings(value, config.alerts)
            val present = readings.map { it.key }.toSet()
            states.filterKeys { it !in present }.values.forEach { it.failures = 0 }
            val notices = targets.associateWith { mutableListOf<Pair<String, () -> Unit>>() }
            for (reading in readings) {
                val state = states.getOrPut(reading.key) { State() }
                if (reading.bad == null) { state.failures = 0; continue }
                if (reading.bad) {
                    state.failures = (state.failures + 1).coerceAtMost(config.alerts.consecutiveFailures)
                    if (state.failures < config.alerts.consecutiveFailures) continue
                    for (target in targets) {
                        val last = state.delivered[target]
                        if (last == null || !now.isBefore(last.plusSeconds(config.alerts.repeatSeconds))) {
                            notices.getValue(target).add("【告警】${reading.label}" to { state.delivered[target] = now })
                        }
                    }
                } else {
                    state.failures = 0
                    if (!config.alerts.recovery) state.delivered.clear()
                    else for (target in targets.filter { it in state.delivered }) {
                        notices.getValue(target).add("【恢复】${reading.label}" to { state.delivered.remove(target); Unit })
                    }
                }
            }
            for ((target, pending) in notices) if (pending.isNotEmpty()) {
                deliver(target, "${value.name} · 自动告警\n${value.snapshot.timestamp}\n" + pending.joinToString("\n") { it.first }) {
                    pending.forEach { it.second() }
                }
            }
        }
        if (pushDue) targets.forEach { target ->
            deliver(target, "【定时推送】\n" + value.text(setOf("系统", "磁盘", "网络", "进程", "Windows 服务", "网站 / TCP", "MCSManager 实例", "采集提示"))) {}
        }
    }

    private fun deliver(target: NotificationTarget, text: String, success: () -> Unit) {
        try { send(target, text); success() }
        catch (e: Exception) { log.warn("自动推送失败 targetType={} type={}", target.type, e.javaClass.simpleName) }
    }
}
