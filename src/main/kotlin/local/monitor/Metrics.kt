package local.monitor

import oshi.SystemInfo
import oshi.software.os.OSProcess
import org.slf4j.LoggerFactory
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

data class DiskMetric(val name: String, val total: Long, val used: Long)
data class NetMetric(val name: String, val receivePerSecond: Double?, val sendPerSecond: Double?)
data class ProcessMetric(val name: String, val count: Int, val memory: Long, val cpuPercent: Double?)
data class CheckResult(val name: String, val ok: Boolean, val detail: String)
data class Snapshot(
    val timestamp: String,
    val os: String,
    val cpuName: String,
    val cpuPercent: Double?,
    val logicalCpus: Int,
    val memoryTotal: Long,
    val memoryUsed: Long,
    val uptime: Long,
    val disks: List<DiskMetric>,
    val networks: List<NetMetric>,
    val processes: List<ProcessMetric>,
    val services: List<CheckResult>,
    val hardware: List<String>,
    val warnings: List<String>
)

fun bytes(value: Long): String = when {
    value >= 1L shl 30 -> "%.2f GiB".format(Locale.ROOT, value / 1073741824.0)
    value >= 1L shl 20 -> "%.1f MiB".format(Locale.ROOT, value / 1048576.0)
    value >= 1L shl 10 -> "%.1f KiB".format(Locale.ROOT, value / 1024.0)
    else -> "$value B"
}
fun percent(value: Double?): String = value?.let { "%.1f%%".format(Locale.ROOT, it) } ?: "采样中/不可用"
fun rate(value: Double?): String = value?.let { bytes(it.toLong()) + "/s" } ?: "采样中"

class Metrics(private val config: Config) {
    private val system = SystemInfo()
    private var ticks: LongArray? = null
    private var lastNanos = 0L
    private var networks = emptyMap<String, Pair<Long, Long>>()
    private var processes = emptyMap<Int, OSProcess>()
    private val log = LoggerFactory.getLogger(javaClass)

    @Synchronized
    fun collect(): Snapshot {
        val warnings = mutableListOf<String>()
        fun <T> optional(label: String, fallback: T, action: () -> T): T = try { action() } catch (e: Exception) {
            warnings += "$label 数据不可用（${e.javaClass.simpleName}）"
            log.warn("{} 数据不可用: {}", label, e.javaClass.simpleName)
            fallback
        }
        val hw = system.hardware
        val os = system.operatingSystem
        val cpu = hw.processor
        val cpuLoad = optional<Double?>("CPU", null) { ticks?.let { (cpu.getSystemCpuLoadBetweenTicks(it) * 100).coerceIn(0.0, 100.0) } }
        ticks = cpu.systemCpuLoadTicks
        val now = System.nanoTime()
        val seconds = if (lastNanos == 0L) 0.0 else (now - lastNanos) / 1e9
        val newNets = mutableMapOf<String, Pair<Long, Long>>()
        val net = optional("网络", emptyList()) {
            hw.networkIFs.map { nic ->
                nic.updateAttributes()
                val current = nic.bytesRecv to nic.bytesSent
                val prev = networks[nic.name]
                newNets[nic.name] = current
                fun delta(a: Long, b: Long?) = if (b != null && seconds > 0 && a >= b) (a - b) / seconds else null
                NetMetric(nic.displayName, delta(current.first, prev?.first), delta(current.second, prev?.second))
            }
        }
        networks = newNets
        lastNanos = now
        val proc = optional("进程", emptyList()) {
            val current = if (config.processes.isEmpty()) emptyList() else os.processes
            val result = config.processes.map { target ->
                val found = current.filter { it.name.removeSuffix(".exe").equals(target.removeSuffix(".exe"), true) }
                val loads = found.mapNotNull { p -> processes[p.processID]?.takeIf { it.startTime == p.startTime }?.let { p.getProcessCpuLoadBetweenTicks(it) * 100 / cpu.logicalProcessorCount } }
                ProcessMetric(target, found.size, found.sumOf { it.residentSetSize }, if (loads.isEmpty()) null else loads.sum().coerceIn(0.0, 100.0))
            }
            processes = current.filter { p -> config.processes.any { p.name.removeSuffix(".exe").equals(it.removeSuffix(".exe"), true) } }.associateBy { it.processID }
            result
        }
        val services = optional("Windows 服务", emptyList()) {
            if (config.services.isEmpty()) emptyList() else {
                val all = os.services
                config.services.map { target ->
                    val service = all.firstOrNull { it.name.equals(target, true) }
                    CheckResult(target, service?.state?.name == "RUNNING", service?.state?.name ?: "未找到，请使用服务名称")
                }
            }
        }
        val hardware = optional("硬件", emptyList()) {
            buildList {
                hw.graphicsCards.forEach { add("GPU: ${it.name} | 显存 ${bytes(it.vRam)}") }
                val temperature = hw.sensors.cpuTemperature
                add(if (temperature.isFinite() && temperature > 0) "CPU 温度: %.1f °C".format(Locale.ROOT, temperature) else "CPU 温度: 当前传感器未提供数据")
                add("GPU 占用/温度: 当前采集器未提供数据")
            }
        }
        val memory = hw.memory
        return Snapshot(
            ZonedDateTime.now().format(DateTimeFormatter.ISO_OFFSET_DATE_TIME), os.toString(), cpu.processorIdentifier.name,
            cpuLoad, cpu.logicalProcessorCount, memory.total, memory.total - memory.available, os.systemUptime,
            optional("磁盘", emptyList()) { os.fileSystem.fileStores.filter { it.totalSpace > 0 }.map { DiskMetric(it.mount, it.totalSpace, it.totalSpace - it.usableSpace) } },
            net, proc, services, hardware, warnings
        )
    }
}

class Probes : AutoCloseable {
    private val pool = Executors.newFixedThreadPool(4) { r -> Thread(r, "target-probe").apply { isDaemon = true } }
    private val http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).followRedirects(HttpClient.Redirect.NEVER).build()

    fun check(config: Config): List<CheckResult> {
        val tasks = config.websites.map { target -> java.util.concurrent.Callable {
            measure(target.name) {
                val response = http.send(HttpRequest.newBuilder(URI(target.url)).timeout(Duration.ofSeconds(5)).GET().build(), HttpResponse.BodyHandlers.discarding())
                (response.statusCode() in target.minStatus..target.maxStatus) to "HTTP ${response.statusCode()}"
            }
        } } + config.ports.map { target -> java.util.concurrent.Callable {
            measure(target.name) {
                Socket().use { it.connect(InetSocketAddress(target.host, target.port), 3000) }
                true to "TCP 可连接"
            }
        } }
        val futures = pool.invokeAll(tasks, 20, TimeUnit.SECONDS)
        val names = config.websites.map { it.name } + config.ports.map { it.name }
        return futures.mapIndexed { i, future ->
            if (future.isCancelled) CheckResult(names[i], false, "检测超时/队列繁忙") else future.get()
        }
    }

    private fun measure(name: String, block: () -> Pair<Boolean, String>): CheckResult {
        val start = System.nanoTime()
        return try {
            val (ok, detail) = block()
            CheckResult(name, ok, "$detail · ${(System.nanoTime() - start) / 1_000_000} ms")
        } catch (e: Exception) { CheckResult(name, false, "连接失败（${e.javaClass.simpleName}）") }
    }

    override fun close() { pool.shutdownNow(); http.close() }
}
