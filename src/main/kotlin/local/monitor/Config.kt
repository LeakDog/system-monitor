package local.monitor

import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import com.fasterxml.jackson.module.kotlin.readValue
import java.net.URI
import java.nio.file.Files
import java.nio.file.Path

val json = jacksonObjectMapper()

data class Website(val name: String, val url: String, val minStatus: Int = 200, val maxStatus: Int = 399)
data class PortTarget(val name: String, val host: String, val port: Int)
data class InstanceTarget(val name: String, val daemonId: String, val uuid: String, val allowControl: Boolean = false)
data class McsmConfig(val baseUrl: String = "http://127.0.0.1:23333", val instances: List<InstanceTarget> = emptyList())
data class OneBotConfig(
    val enabled: Boolean = false,
    val apiUrl: String = "http://127.0.0.1:3001",
    val eventUrl: String = "ws://127.0.0.1:3001",
    val adminIds: Set<String> = emptySet(),
    val commandPrefix: String = "/监控"
)
data class AlertConfig(
    val enabled: Boolean = false,
    val checkSeconds: Long = 60,
    val consecutiveFailures: Int = 3,
    val repeatSeconds: Long = 1800,
    val recovery: Boolean = true,
    val cpuPercent: Double? = 90.0,
    val memoryPercent: Double? = 90.0,
    val diskPercent: Double? = 95.0,
    val checkProcesses: Boolean = true,
    val checkServices: Boolean = true,
    val checkEndpoints: Boolean = true,
    val instances: List<String> = emptyList()
)
data class PushConfig(val enabled: Boolean = false, val intervalMinutes: Long = 60)
data class NotificationConfig(
    val privateIds: Set<String> = emptySet(),
    val groupIds: Set<String> = emptySet(),
    val alerts: AlertConfig = AlertConfig(),
    val push: PushConfig = PushConfig()
)
data class Config(
    val name: String = "Windows 系统监控",
    val sampleSeconds: Long = 10,
    val processes: List<String> = emptyList(),
    val services: List<String> = emptyList(),
    val websites: List<Website> = emptyList(),
    val ports: List<PortTarget> = emptyList(),
    val mcsm: McsmConfig = McsmConfig(),
    val onebot: OneBotConfig = OneBotConfig(),
    val notifications: NotificationConfig = NotificationConfig()
) {
    fun validate() {
        require(sampleSeconds in 2..3600) { "sampleSeconds 必须在 2～3600 之间" }
        require(mcsm.instances.map { it.name }.distinct().size == mcsm.instances.size) { "实例名称不能重复" }
        require(mcsm.instances.all { it.name.isNotBlank() && it.uuid.matches(Regex("[a-zA-Z0-9-]+")) && it.daemonId.matches(Regex("[a-zA-Z0-9-]+")) }) { "实例名称或 ID 无效" }
        require(ports.all { it.port in 1..65535 && it.host.isNotBlank() }) { "TCP 目标无效" }
        require(websites.all { URI(it.url).scheme in listOf("http", "https") && it.minStatus in 100..599 && it.maxStatus in it.minStatus..599 }) { "网站目标无效" }
        require(URI(mcsm.baseUrl).scheme in listOf("http", "https")) { "MCSM 地址必须是 HTTP(S)" }
        val notifications = notifications
        require((notifications.privateIds + notifications.groupIds).all { it.matches(Regex("[0-9]+")) }) { "推送目标必须是 QQ 号或群号" }
        val alerts = notifications.alerts
        require(alerts.checkSeconds in 10..3600 && alerts.consecutiveFailures in 1..60) { "告警检查间隔须为 10～3600 秒，连续异常次数须为 1～60" }
        require(alerts.repeatSeconds in 60..604800) { "告警重复提醒间隔须为 60～604800 秒" }
        require(listOf(alerts.cpuPercent, alerts.memoryPercent, alerts.diskPercent).all { it == null || it.isFinite() && it > 0 && it <= 100 }) { "告警阈值须大于 0 且不超过 100，null 表示关闭该项" }
        require(alerts.instances.distinct().size == alerts.instances.size && alerts.instances.all { name -> mcsm.instances.any { it.name == name } }) { "告警实例须填写已配置实例的完整名称，且不能重复" }
        require(notifications.push.intervalMinutes in 1..10080) { "定时推送间隔须为 1～10080 分钟" }
        if (alerts.enabled || notifications.push.enabled) {
            require(onebot.enabled) { "启用告警或定时推送前需启用 OneBot" }
            require(notifications.privateIds.isNotEmpty() || notifications.groupIds.isNotEmpty()) { "请先配置 notifications.privateIds 或 groupIds 推送目标" }
        }
        if (onebot.enabled) {
            require(onebot.adminIds.isNotEmpty() && onebot.adminIds.all { it.matches(Regex("[0-9]+")) }) { "启用 OneBot 前必须配置管理员 QQ" }
            require(onebot.commandPrefix.isNotBlank()) { "指令前缀不能为空" }
            require(URI(onebot.apiUrl).scheme in listOf("http", "https"))
            require(URI(onebot.eventUrl).scheme in listOf("ws", "wss"))
        }
    }
}
data class Secrets(val mcsmApiKey: String = "", val onebotAccessToken: String = "")

fun loadConfig(): Pair<Config, Secrets> {
    val file = Path.of("config/monitor.json")
    if (!Files.exists(file)) Files.copy(Path.of("config/monitor.example.json"), file)
    val config: Config = json.readValue(file.toFile())
    config.validate()
    val secretFile = Path.of("config/secrets.json")
    val secrets = if (Files.exists(secretFile)) json.readValue<Secrets>(secretFile.toFile()) else Secrets()
    return config to secrets
}
