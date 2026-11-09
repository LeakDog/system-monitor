package local.monitor

import kotlinx.coroutines.runBlocking
import org.slf4j.LoggerFactory
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

fun main(args: Array<String>) {
    Files.createDirectories(Path.of(".cache/tmp"))
    Files.createDirectories(Path.of("logs"))
    System.setProperty("jna.tmpdir", Path.of(".cache/tmp").toAbsolutePath().toString())
    val log = LoggerFactory.getLogger("Monitor")
    FileChannel.open(Path.of(".cache/monitor.lock"), StandardOpenOption.CREATE, StandardOpenOption.WRITE).use { channel ->
        val lock = channel.tryLock() ?: error("监控程序已运行，请从 MCSM 控制台使用现有实例")
        lock.use {
            val (config, secrets) = loadConfig()
            val metrics = Metrics(config)
            Probes().use { probes -> Mcsm(config.mcsm, secrets.mcsmApiKey).use { mcsm ->
                val commands = Commands(config, metrics, probes, mcsm)
                commands.sample()
                if (args.isNotEmpty()) {
                    Thread.sleep(1100)
                    commands.sample()
                    val result = commands.execute(args.joinToString(" "))
                    println(result.text)
                    return
                }
                val scheduler = Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "metrics-sampler").apply { isDaemon = true } }
                val notificationScheduler = Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "notifications").apply { isDaemon = true } }
                val notifier = OneBotNotifier(config.onebot, secrets.onebotAccessToken)
                val settings = commands.notificationSettings()
                val notifications = Notifications(settings, commands::notificationReport, notifier::send)
                val done = CountDownLatch(1)
                val closed = AtomicBoolean()
                val bridge = OneBotBridge(config.onebot, secrets.onebotAccessToken, commands)
                fun stop() {
                    if (closed.compareAndSet(false, true)) {
                        scheduler.shutdownNow()
                        notificationScheduler.shutdownNow()
                        bridge.close()
                        done.countDown()
                    }
                }
                val hook = Thread({ stop() }, "shutdown")
                Runtime.getRuntime().addShutdownHook(hook)
                try {
                    scheduler.scheduleWithFixedDelay({
                        try { commands.sample() } catch (e: Exception) { log.error("采样失败: {}", e.javaClass.simpleName) }
                    }, config.sampleSeconds, config.sampleSeconds, TimeUnit.SECONDS)
                    notificationScheduler.scheduleWithFixedDelay({
                        try { notifications.tick() } catch (e: Exception) { log.warn("自动推送检查失败: {}", e.javaClass.simpleName) }
                    }, 1, 1, TimeUnit.SECONDS)
                    log.info("{} 已启动；每 {} 秒采样；OneBot {}", config.name, config.sampleSeconds, if (config.onebot.enabled) "启用" else "关闭（暂缓连接）")
                    log.info("控制台输入 help 查看指令，report 生成图片，stop 正常退出")
                    Thread({
                        val reader = System.`in`.bufferedReader(Charsets.UTF_8)
                        while (!closed.get()) {
                            val line = reader.readLine() ?: break // Detached MCSM sessions can have no stdin; remain running.
                            if (line.trim() in listOf("stop", "exit", "quit")) { stop(); break }
                            if (line.isNotBlank()) println(commands.execute(line).text)
                        }
                    }, "console-input").apply { isDaemon = true }.start()
                    if (config.onebot.enabled) Thread({
                        try { runBlocking { bridge.start() } }
                        catch (e: Exception) { log.error("OneBot 启动失败: {}；监控继续运行", e.javaClass.simpleName) }
                    }, "onebot-start").apply { isDaemon = true }.start()
                    done.await()
                } finally {
                    stop()
                    scheduler.awaitTermination(5, TimeUnit.SECONDS)
                    notificationScheduler.awaitTermination(15, TimeUnit.SECONDS)
                    notifier.close()
                    try { Runtime.getRuntime().removeShutdownHook(hook) } catch (_: IllegalStateException) { }
                }
                log.info("监控程序已正常退出")
            } }
        }
    }
}
