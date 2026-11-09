package local.monitor

import com.fasterxml.jackson.databind.node.ObjectNode
import java.nio.file.Files
import java.nio.file.Path

class NotificationSettings(private val config: Config, private val file: Path? = Path.of("config/monitor.json")) {
    @Volatile var current: NotificationConfig = config.notifications
        private set

    @Synchronized
    fun command(kind: String, argument: String?): String {
        val args = argument.orEmpty().trim().split(Regex("\\s+"))
        val operation = args.first().lowercase()
        if (operation in listOf("", "status", "状态")) {
            require(args.size == 1) { "状态查询不接受额外参数" }
            return status(kind)
        }
        val next = when (operation) {
            "on", "开启", "off", "关闭" -> {
                require(args.size == 1) { "用法：/mon $kind on 或 off" }
                val enabled = operation in listOf("on", "开启")
                if (kind == "alert") current.copy(alerts = current.alerts.copy(enabled = enabled))
                else current.copy(push = current.push.copy(enabled = enabled))
            }
            "interval", "间隔" -> {
                require(kind == "push" && args.size == 2) { "用法：/mon push interval <分钟>" }
                val minutes = args[1].toLongOrNull() ?: error("请输入整数分钟")
                current.copy(push = current.push.copy(intervalMinutes = minutes))
            }
            else -> error("用法：/mon $kind [on|off|status]" + if (kind == "push") "，或 /mon push interval <分钟>" else "")
        }
        config.copy(notifications = next).validate()
        if (file != null) {
            try {
                val root = json.readTree(Files.readString(file)) as ObjectNode
                root.set<ObjectNode>("notifications", json.valueToTree(next))
                ReportWriter.atomicWrite(file, json.writerWithDefaultPrettyPrinter().writeValueAsBytes(root))
            } catch (_: Exception) { error("无法保存推送设置，请检查配置文件及写入权限；本次设置未生效") }
        }
        current = next
        return "设置已生效${if (file != null) "并保存" else ""}\n" + status(kind)
    }

    private fun status(kind: String): String {
        val value = current
        val targets = "接收目标：${value.privateIds.size} 个私聊 / ${value.groupIds.size} 个群"
        return if (kind == "alert") {
            val a = value.alerts
            "【自动告警 · ${if (a.enabled) "开启" else "关闭"}】\n$targets\n检查间隔：${a.checkSeconds} 秒 · 连续异常：${a.consecutiveFailures} 次\n重复提醒：${a.repeatSeconds} 秒 · 恢复通知：${if (a.recovery) "开启" else "关闭"}\nCPU / 内存 / 磁盘阈值：${a.cpuPercent ?: "关闭"} / ${a.memoryPercent ?: "关闭"} / ${a.diskPercent ?: "关闭"}\n预期运行实例：${a.instances.joinToString().ifEmpty { "未配置" }}"
        } else "【定时推送 · ${if (value.push.enabled) "开启" else "关闭"}】\n$targets\n间隔：${value.push.intervalMinutes} 分钟\n推送文本概况；开启、修改间隔或重启后，等待一个完整间隔首次推送。"
    }
}
