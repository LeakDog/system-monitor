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
data class Config(
    val name: String = "Windows 系统监控",
    val sampleSeconds: Long = 10,
    val processes: List<String> = emptyList(),
    val services: List<String> = emptyList(),
    val websites: List<Website> = emptyList(),
    val ports: List<PortTarget> = emptyList(),
    val mcsm: McsmConfig = McsmConfig(),
    val onebot: OneBotConfig = OneBotConfig()
) {
    fun validate() {
        require(sampleSeconds in 2..3600) { "sampleSeconds 必须在 2～3600 之间" }
        require(mcsm.instances.map { it.name }.distinct().size == mcsm.instances.size) { "实例名称不能重复" }
        require(mcsm.instances.all { it.name.isNotBlank() && it.uuid.matches(Regex("[a-zA-Z0-9-]+")) && it.daemonId.matches(Regex("[a-zA-Z0-9-]+")) }) { "实例名称或 ID 无效" }
        require(ports.all { it.port in 1..65535 && it.host.isNotBlank() }) { "TCP 目标无效" }
        require(websites.all { URI(it.url).scheme in listOf("http", "https") && it.minStatus in 100..599 && it.maxStatus in it.minStatus..599 }) { "网站目标无效" }
        require(URI(mcsm.baseUrl).scheme in listOf("http", "https")) { "MCSM 地址必须是 HTTP(S)" }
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
