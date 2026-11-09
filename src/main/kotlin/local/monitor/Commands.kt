package local.monitor

import org.slf4j.LoggerFactory
import java.time.Instant
import java.time.Clock
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

data class Reply(val text: String, val image: ByteArray? = null)

class AccessPolicy(private val config: OneBotConfig) {
    fun command(userId: String, text: String): String? {
        if (userId !in config.adminIds) return null
        val input = text.trim()
        for (prefix in listOf(config.commandPrefix, "/mon")) {
            if (input.equals(prefix, ignoreCase = true)) return "帮助"
            if (!input.startsWith(prefix, ignoreCase = true)) continue
            val remaining = input.substring(prefix.length)
            if (remaining.firstOrNull()?.isWhitespace() == true) return remaining.trim()
        }
        return null
    }
}

class Commands(private val config: Config, private val metrics: Metrics, private val probes: Probes, private val mcsm: Mcsm, private val clock: Clock = Clock.systemUTC(), private val notifications: NotificationSettings = NotificationSettings(config)) {
    private val log = LoggerFactory.getLogger(javaClass)
    private val cooldowns = ConcurrentHashMap<String, Instant>()
    private val startedNanos = System.nanoTime()
    private var lastRefresh: Instant? = null
    private data class PendingStop(val name: String, val code: String, val expires: Instant)
    private val pendingStops = mutableMapOf<String, PendingStop>()
    @Volatile private var snapshot: Snapshot? = null

    fun sample() { snapshot = metrics.collect() }

    fun notificationSettings() = notifications

    private fun current(): Snapshot {
        val data = snapshot
        return if (data == null) metrics.collect().also { snapshot = it } else data
    }

    fun notificationReport(full: Boolean): Report {
        val alerts = notifications.current.alerts
        val checks = if (full || alerts.checkEndpoints) probes.check(config) else emptyList()
        val instances = if (full) mcsm.statuses() else alerts.instances.map { mcsm.status(it) }
        return Report(config.name, current(), checks, instances)
    }

    @Synchronized
    fun execute(input: String, actor: String = "console"): Reply {
        val parts = input.trim().split(Regex("\\s+"), limit = 2)
        val verb = CommandHelp.normalize(parts.first())
        val argument = parts.getOrNull(1)?.takeIf { it.isNotBlank() }
        return try {
            require(argument == null || verb in setOf("帮助", "系统状态", "实例", "详情", "日志", "启动", "停止", "重启", "确认", "告警", "推送")) {
                "该指令不接受参数，请使用 /mon help ${parts.first()} 查看用法"
            }
            when (verb) {
                "帮助" -> Reply(CommandHelp.render(config.onebot.commandPrefix, argument))
                "告警" -> Reply(notifications.command("alert", argument))
                "推送" -> Reply(notifications.command("push", argument))
                "连通" -> Reply("pong · 监控助手在线")
                "刷新" -> {
                    require(lastRefresh?.let { secondsSince(it) < 5 } != true) { "刷新过于频繁，请 5 秒后再试" }
                    sample()
                    lastRefresh = clock.instant()
                    Reply("采样已刷新\n" + systemText())
                }
                "图片", "report" -> {
                    val report = Report(config.name, current(), probes.check(config), mcsm.statuses())
                    Reply("图片已生成：reports/latest.png", ReportWriter.write(report))
                }
                "系统状态" -> Reply(if (argument == null) systemText() else checkLine(mcsm.status(argument)))
                "CPU" -> Reply(current().let { "【CPU · ${it.timestamp}】\n${it.cpuName}\n${it.logicalCpus} 逻辑核心 · 使用率 ${percent(it.cpuPercent)}" })
                "内存" -> Reply(current().let {
                    "【内存 · ${it.timestamp}】\n已用 ${bytes(it.memoryUsed)} / ${bytes(it.memoryTotal)}\n可用 ${bytes((it.memoryTotal - it.memoryUsed).coerceAtLeast(0))} · 使用率 ${percent(if (it.memoryTotal > 0) it.memoryUsed * 100.0 / it.memoryTotal else null)}"
                })
                "磁盘", "网络" -> {
                    val report = Report(config.name, current(), emptyList(), emptyList())
                    Reply(if (report.sections().any { it.title == verb }) report.text(setOf(verb)) else "暂无${verb}数据")
                }
                "运行时长" -> Reply("【运行时长】\n系统开机：${duration(current().uptime)}\n监控程序：${duration((System.nanoTime() - startedNanos) / 1_000_000_000)}")
                "进程" -> Reply(current().processes.takeIf { it.isNotEmpty() }?.let { Report(config.name, current(), emptyList(), emptyList()).text(setOf("进程")) } ?: "未配置进程目标")
                "服务" -> Reply(current().services.takeIf { it.isNotEmpty() }?.joinToString("\n", transform = ::checkLine) ?: "未配置 Windows 服务")
                "硬件" -> Reply(current().hardware.joinToString("\n"))
                "检测" -> Reply(probes.check(config).takeIf { it.isNotEmpty() }?.joinToString("\n", transform = ::checkLine) ?: "未配置网站 / TCP 目标")
                "实例" -> Reply(mcsm.statuses(argument).takeIf { it.isNotEmpty() }?.joinToString("\n", transform = ::checkLine)
                    ?: if (argument == null) "未配置 MCSM 实例" else "没有匹配的实例：$argument")
                "详情" -> {
                    require(argument != null) { "用法：/mon info <实例名称>" }
                    Reply(mcsm.info(argument))
                }
                "日志" -> {
                    require(parts.size == 2 && parts[1].isNotBlank()) { "用法：/mon log <实例名称> 或 /监控 日志 <实例名称>" }
                    Reply(mcsm.logs(parts[1]))
                }
                "启动", "停止", "重启" -> {
                    require(parts.size == 2 && parts[1].isNotBlank()) { "用法：$verb <实例名称>" }
                    val name = mcsm.controlTarget(parts[1]).name
                    if (verb == "停止") {
                        pendingStops.entries.removeIf { !clock.instant().isBefore(it.value.expires) }
                        val code = UUID.randomUUID().toString().replace("-", "").take(8)
                        pendingStops[actor] = PendingStop(name, code, clock.instant().plusSeconds(60))
                        val prefix = if (actor == "console") "" else "/mon "
                        Reply("【停止确认】\n目标实例：$name\n尚未发送停止请求。请在 60 秒内由当前操作者发送：\n${prefix}confirm $code\n取消：${prefix}cancel\n新的停止请求会替换此前待确认操作。")
                    } else submitControl(name, verb, actor)
                }
                "确认" -> {
                    require(argument != null) { "用法：/mon confirm <确认码>" }
                    val pending = pendingStops[actor] ?: error("没有待确认的停止操作，请先发送 stop <实例名称>")
                    if (!clock.instant().isBefore(pending.expires)) {
                        pendingStops.remove(actor)
                        error("停止确认已过期，请重新发送 stop <实例名称>")
                    }
                    require(pending.code.equals(argument, ignoreCase = true)) { "确认码不正确，请核对停止确认提示" }
                    pendingStops.remove(actor)
                    submitControl(pending.name, "停止", actor)
                }
                "取消" -> {
                    val pending = pendingStops.remove(actor)
                    Reply(if (pending == null) "没有待确认的停止操作" else "已取消停止：${pending.name}")
                }
                else -> Reply("未知指令，请输入 /mon help 查看帮助")
            }
        } catch (e: Exception) {
            log.warn("指令失败 actor={} command={} type={}", actor, verb, e.javaClass.simpleName)
            Reply("操作失败：${e.message ?: e.javaClass.simpleName}")
        }
    }

    private fun submitControl(name: String, action: String, actor: String): Reply {
        val last = cooldowns[name]
        require(last == null || secondsSince(last) >= 5) { "该实例操作过于频繁，请稍后再试" }
        cooldowns[name] = clock.instant()
        val result = mcsm.control(name, action)
        log.info("实例操作 actor={} action={} instance={}", actor, action, name)
        return Reply(result)
    }

    private fun secondsSince(time: Instant) = java.time.Duration.between(time, clock.instant()).seconds

    private fun systemText() = Report(config.name, current(), emptyList(), emptyList()).text(setOf("系统", "磁盘", "网络", "采集提示"))

    private fun duration(seconds: Long) = "${seconds / 86400} 天 ${seconds % 86400 / 3600} 小时 ${seconds % 3600 / 60} 分钟 ${seconds % 60} 秒"
}
