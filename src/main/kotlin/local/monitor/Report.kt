package local.monitor

import java.awt.Color
import java.awt.Font
import java.awt.RenderingHints
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import javax.imageio.ImageIO

data class Section(val title: String, val lines: List<String>)
data class Report(val name: String, val snapshot: Snapshot, val checks: List<CheckResult>, val instances: List<CheckResult>) {
    fun sections(): List<Section> = listOf(
        Section("系统", listOf(snapshot.os, snapshot.cpuName,
            "CPU ${percent(snapshot.cpuPercent)} · ${snapshot.logicalCpus} 逻辑核心",
            "内存 ${bytes(snapshot.memoryUsed)} / ${bytes(snapshot.memoryTotal)}",
            "开机时长 ${snapshot.uptime / 86400} 天 ${snapshot.uptime % 86400 / 3600} 小时 ${snapshot.uptime % 3600 / 60} 分钟")),
        Section("磁盘", snapshot.disks.map { "${it.name}  ${bytes(it.used)} / ${bytes(it.total)} · 已用 ${percent(it.used * 100.0 / it.total)}" }),
        Section("网络", snapshot.networks.map { "${it.name}  ↓ ${rate(it.receivePerSecond)}  ↑ ${rate(it.sendPerSecond)}" }),
        Section("进程", snapshot.processes.map { "${it.name} · ${it.count} 个 · 内存 ${bytes(it.memory)} · CPU ${percent(it.cpuPercent)}" }),
        Section("Windows 服务", snapshot.services.map(::checkLine)),
        Section("网站 / TCP", checks.map(::checkLine)),
        Section("MCSManager 实例", instances.map(::checkLine)),
        Section("硬件", snapshot.hardware),
        Section("采集提示", snapshot.warnings)
    ).filter { it.lines.isNotEmpty() }

    fun text(filter: Set<String>? = null): String = buildString {
        appendLine("$name · ${snapshot.timestamp}")
        sections().filter { filter == null || it.title in filter }.forEach { section ->
            appendLine("【${section.title}】")
            section.lines.forEach { appendLine(it) }
        }
    }.trimEnd()
}

fun checkLine(check: CheckResult) = "${if (check.ok) "正常" else "注意"} · ${check.name} · ${check.detail}"

object ReportWriter {
    @Synchronized
    fun write(report: Report): ByteArray {
        Files.createDirectories(Path.of("reports"))
        val font = Font("Microsoft YaHei", Font.PLAIN, 19)
        val measure = BufferedImage(1, 1, BufferedImage.TYPE_INT_RGB).createGraphics()
        measure.font = font
        val sections = report.sections().map { s ->
            s.copy(lines = s.lines.flatMap { text ->
                val lines = mutableListOf<String>()
                var line = ""
                for (c in text) {
                    if (measure.fontMetrics.stringWidth(line + c) > 1020) { lines += line; line = "" }
                    line += c
                }
                lines + line
            })
        }
        measure.dispose()
        val height = 155 + sections.sumOf { 55 + it.lines.size * 30 }
        val image = BufferedImage(1120, height, BufferedImage.TYPE_INT_RGB)
        val g = image.createGraphics()
        try {
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
            g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
            g.color = Color(15, 23, 42); g.fillRect(0, 0, image.width, image.height)
            g.color = Color(56, 189, 248); g.font = font.deriveFont(Font.BOLD, 32f)
            g.drawString(report.name, 40, 58)
            g.font = font.deriveFont(16f); g.color = Color(148, 163, 184)
            g.drawString(report.snapshot.timestamp + "  |  手动报告", 40, 94)
            var y = 130
            sections.forEach { section ->
                g.color = Color(30, 41, 59)
                g.fillRoundRect(24, y - 5, 1072, 40 + section.lines.size * 30, 16, 16)
                g.color = Color(125, 211, 252); g.font = font.deriveFont(Font.BOLD, 21f)
                g.drawString(section.title, 40, y + 24)
                y += 52
                g.color = Color(226, 232, 240); g.font = font
                section.lines.forEach { g.drawString(it, 40, y); y += 30 }
                y += 3
            }
        } finally { g.dispose() }
        val png = ByteArrayOutputStream().use { out -> ImageIO.write(image, "png", out); out.toByteArray() }
        atomicWrite(Path.of("reports/latest.png"), png)
        atomicWrite(Path.of("reports/latest.json"), json.writerWithDefaultPrettyPrinter().writeValueAsBytes(report))
        atomicWrite(Path.of("reports/latest.txt"), report.text().toByteArray(Charsets.UTF_8))
        return png
    }

    fun atomicWrite(path: Path, data: ByteArray) {
        val temp = path.resolveSibling(path.fileName.toString() + ".tmp")
        Files.write(temp, data)
        try { Files.move(temp, path, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE) }
        catch (_: java.nio.file.AtomicMoveNotSupportedException) { Files.move(temp, path, StandardCopyOption.REPLACE_EXISTING) }
    }
}
