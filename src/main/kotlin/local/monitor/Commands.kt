package local.monitor

import org.slf4j.LoggerFactory
import java.time.Instant
import java.util.concurrent.ConcurrentHashMap

data class Reply(val text: String, val image: ByteArray? = null)

class AccessPolicy(private val config: OneBotConfig) {
    fun command(userId: String, text: String): String? {
        if (userId !in config.adminIds) return null
        val input = text.trim()
        if (input == config.commandPrefix) return "帮助"
        if (!input.startsWith(config.commandPrefix)) return null
        val remaining = input.substring(config.commandPrefix.length)
        if (remaining.isEmpty() || !remaining.first().isWhitespace()) return null
        return remaining.trim()
    }
}

class Commands(private val config: Config, private val metrics: Metrics, private val probes: Probes, private val mcsm: Mcsm) {
    private val log = LoggerFactory.getLogger(javaClass)
    private val cooldowns = ConcurrentHashMap<String, Instant>()
    @Volatile private var snapshot: Snapshot? = null

    fun sample() { snapshot = metrics.collect() }

    private fun current(): Snapshot {
        val data = snapshot
        return if (data == null) metrics.collect().also { snapshot = it } else data
    }

    @Synchronized
    fun execute(input: String, actor: String = "console"): Reply {
        val parts = input.trim().split(Regex("\\s+"), limit = 2)
        val verb = parts.first()
        return try {
            when (verb) {
                "帮助", "help", "?" -> Reply("系统状态 / status\n图片 / report\n进程 · 服务 · 硬件 · 检测 · 实例\n启动 <实例名称>\n停止 <实例名称>\n重启 <实例名称>\n控制台退出：stop（QQ 不支持退出监控程序）\nQQ 指令前缀：${config.onebot.commandPrefix}，例如 ${config.onebot.commandPrefix} 图片")
                "图片", "report" -> {
                    val report = Report(config.name, current(), probes.check(config), mcsm.statuses())
                    Reply("图片已生成：reports/latest.png", ReportWriter.write(report))
                }
                "系统状态", "状态", "status" -> Reply(Report(config.name, current(), emptyList(), emptyList()).text(setOf("系统", "磁盘", "网络", "采集提示")))
                "进程" -> Reply(current().processes.takeIf { it.isNotEmpty() }?.let { Report(config.name, current(), emptyList(), emptyList()).text(setOf("进程")) } ?: "未配置进程目标")
                "服务" -> Reply(current().services.takeIf { it.isNotEmpty() }?.joinToString("\n", transform = ::checkLine) ?: "未配置 Windows 服务")
                "硬件" -> Reply(current().hardware.joinToString("\n"))
                "检测" -> Reply(probes.check(config).takeIf { it.isNotEmpty() }?.joinToString("\n", transform = ::checkLine) ?: "未配置网站 / TCP 目标")
                "实例" -> Reply(mcsm.statuses().takeIf { it.isNotEmpty() }?.joinToString("\n", transform = ::checkLine) ?: "未配置 MCSM 实例")
                "启动", "停止", "重启" -> {
                    require(parts.size == 2 && parts[1].isNotBlank()) { "用法：$verb <实例名称>" }
                    val name = parts[1]
                    val last = cooldowns[name]
                    require(last == null || secondsSince(last) >= 5) { "该实例操作过于频繁，请稍后再试" }
                    cooldowns[name] = Instant.now()
                    val result = mcsm.control(name, verb)
                    log.info("实例操作 actor={} action={} instance={}", actor, verb, name)
                    Reply(result)
                }
                else -> Reply("未知指令，请输入“帮助”")
            }
        } catch (e: Exception) {
            log.warn("指令失败 actor={} command={} type={}", actor, verb, e.javaClass.simpleName)
            Reply("操作失败：${e.message ?: e.javaClass.simpleName}")
        }
    }

    private fun secondsSince(time: Instant) = java.time.Duration.between(time, Instant.now()).seconds
}
