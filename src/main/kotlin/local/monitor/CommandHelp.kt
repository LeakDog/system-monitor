package local.monitor

import java.util.Locale

private data class CommandGuide(
    val name: String, val aliases: String, val usage: String, val description: String, val group: String
)

object CommandHelp {
    private val guides = listOf(
        CommandGuide("系统状态", "s stat status 状态", "s [实例名称]", "不填名称查看系统概况；填写名称查询单个 MCSM 实例状态。", "系统监控"),
        CommandGuide("CPU", "cpu", "cpu", "CPU 型号、核心数和最近采样的使用率。", "系统监控"),
        CommandGuide("内存", "mem memory ram", "mem", "物理内存已用、可用和使用率。", "系统监控"),
        CommandGuide("磁盘", "disk df", "disk", "各磁盘容量和使用率。", "系统监控"),
        CommandGuide("网络", "net network", "net", "网卡最近采样的接收、发送速率。", "系统监控"),
        CommandGuide("运行时长", "uptime", "uptime", "系统开机时长和监控程序运行时长。", "系统监控"),
        CommandGuide("进程", "ps proc", "ps", "已配置进程的数量、内存和 CPU 使用率。", "系统监控"),
        CommandGuide("服务", "svc services", "svc", "已配置 Windows 服务的状态。", "系统监控"),
        CommandGuide("硬件", "hw hardware", "hw", "硬件信息及支持的温度数据。", "系统监控"),
        CommandGuide("检测", "chk check", "check", "检查已配置的网站和 TCP 端口。", "系统监控"),
        CommandGuide("图片", "img pic report", "img", "生成系统、检测及实例状态的图片报告。", "系统监控"),
        CommandGuide("实例", "ls list instances", "list [关键词]", "查询全部已配置实例及运行状态；可用关键词筛选，不区分大小写。", "实例管理"),
        CommandGuide("详情", "info detail", "info <实例名称>", "查看实例状态、节点 ID、实例 ID 和控制权限。", "实例管理"),
        CommandGuide("日志", "log logs tail", "log <实例名称>", "获取一次日志快照，最多 40 行 / 3000 字符；只读实例也可查询。", "实例管理"),
        CommandGuide("启动", "start up", "start <实例名称>", "提交启动请求；实例需启用 allowControl。", "实例管理"),
        CommandGuide("停止", "stop down", "stop <实例名称>", "先显示完整目标和确认码；同一操作者须在 60 秒内发送 confirm <确认码> 才会提交停止。实例需启用 allowControl。", "实例管理"),
        CommandGuide("确认", "confirm", "confirm <确认码>", "确认自己的待停止实例；确认码仅用一次，60 秒过期。新停止请求会替换旧请求，程序重启后失效。", "实例管理"),
        CommandGuide("取消", "cancel", "cancel", "取消自己的待确认停止操作。", "实例管理"),
        CommandGuide("重启", "restart rs", "restart <实例名称>", "提交重启请求；实例需启用 allowControl。", "实例管理"),
        CommandGuide("连通", "ping", "ping", "回复 pong，确认机器人能够接收指令和发送回复；不测量网络延迟。", "工具"),
        CommandGuide("刷新", "refresh", "refresh", "立即刷新系统采样并返回概况，两次手动刷新至少间隔 5 秒。", "工具"),
        CommandGuide("告警", "alert alerts", "alert [on|off|status]", "开启、关闭或查看自动告警。需先配置 notifications 接收目标；设置立即生效并保存。阈值、连续异常次数和恢复通知在配置文件中调整。", "自动通知"),
        CommandGuide("推送", "push", "push [on|off|status]", "开启、关闭或查看定时文本推送。push interval <分钟> 修改间隔（1～10080）；设置立即生效并保存。首次推送等待一个完整间隔。", "自动通知"),
        CommandGuide("帮助", "h help ?", "help [指令]", "显示分组帮助，或查询单条指令的用法与别名。", "工具")
    )

    fun normalize(word: String): String {
        val key = word.lowercase(Locale.ROOT)
        return guides.firstOrNull { it.name.equals(key, true) || key in it.aliases.split(' ') }?.name ?: key
    }

    fun render(prefix: String, topic: String? = null): String {
        if (!topic.isNullOrBlank()) {
            val guide = guides.firstOrNull { it.name == normalize(topic) }
                ?: return "未找到指令：$topic\n输入 /mon help 查看全部指令。"
            return "【${guide.name} · 指令帮助】\n用法：/mon ${guide.usage}\n中文：$prefix ${guide.name}\n别名：${guide.aliases.split(' ').joinToString(" / ")}\n\n${guide.description}"
        }
        return buildString {
            appendLine("【监控助手 · 指令帮助】")
            appendLine("前缀：/mon 或 $prefix")
            appendLine("下列指令均在前面加 /mon")
            for ((group, entries) in guides.groupBy { it.group }) {
                appendLine("\n【$group】")
                entries.forEach { appendLine("${it.usage}  ·  ${it.name}") }
            }
            appendLine("\n【示例】")
            appendLine("/mon list")
            appendLine("/mon status MaiBot")
            appendLine("/mon log MaiBot")
            appendLine("/mon help restart")
            appendLine("\n【说明】")
            appendLine("QQ 仅管理员可用；实例名优先精确匹配，其次忽略大小写，再按包含关键词匹配。")
            appendLine("多项匹配须补全名称；list <关键词> 可筛选。名称中的空格无需引号。")
            appendLine("英文不区分大小写；help <指令> 可查全部别名。")
            appendLine("控制操作需开放权限，提交后用 status <名称> 确认状态。")
            appendLine("停止须二次确认：stop <名称> → confirm <确认码>（60 秒内）；cancel 取消。")
            append("控制台无需前缀，单独 stop 退出监控；QQ 不提供退出监控指令。")
        }
    }
}
