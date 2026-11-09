package local.monitor

import io.ktor.http.Url
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import love.forte.simbot.application.Application
import love.forte.simbot.application.listeners
import love.forte.simbot.component.onebot.v11.core.bot.OneBotBotConfiguration
import love.forte.simbot.component.onebot.v11.core.event.message.OneBotMessageEvent
import love.forte.simbot.component.onebot.v11.core.oneBot11Bots
import love.forte.simbot.component.onebot.v11.core.useOneBot11
import love.forte.simbot.component.onebot.v11.message.segment.OneBotImage
import love.forte.simbot.core.application.launchSimpleApplication
import love.forte.simbot.event.process
import org.slf4j.LoggerFactory
import java.util.Base64

class OneBotBridge(private val config: OneBotConfig, private val token: String, private val commands: Commands) : AutoCloseable {
    private var app: Application? = null
    private val policy = AccessPolicy(config)
    private val log = LoggerFactory.getLogger(javaClass)

    suspend fun start() {
        val application = launchSimpleApplication { useOneBot11() }
        app = application
        application.listeners {
            process<OneBotMessageEvent> { event ->
                val actor = event.authorId.toString()
                val command = policy.command(actor, event.messageContent.plainText ?: "")
                if (command != null) {
                    val result = withContext(Dispatchers.IO) { commands.execute(command, actor) }
                    try {
                        if (result.image != null) {
                            val file = "base64://" + Base64.getEncoder().encodeToString(result.image)
                            event.reply(OneBotImage.create(file).toElement())
                        } else event.reply(result.text)
                    } catch (e: Exception) { log.warn("OneBot 回复失败: {}", e.javaClass.simpleName) }
                }
            }
        }
        application.oneBot11Bots {
            register(OneBotBotConfiguration().apply {
                botUniqueId = "system-monitor"
                apiServerHost = Url(config.apiUrl)
                eventServerHost = Url(config.eventUrl)
                apiAccessToken = token.ifBlank { null }
                eventAccessToken = token.ifBlank { null }
                apiHttpRequestTimeoutMillis = 10000
                apiHttpConnectTimeoutMillis = 5000
                apiHttpSocketTimeoutMillis = 10000
            }).start()
        }
        log.info("OneBot 连接已启动")
    }

    override fun close() {
        app?.botManagers?.forEach { it.cancel() }
        app?.cancel()
    }
}
