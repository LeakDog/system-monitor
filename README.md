# System Monitor

一个基于 **Kotlin/JVM、OSHI 和 [Simple Robot（simbot）](https://github.com/simple-robot/simpler-robot)** 的 Windows 系统监控工具，支持 OneBot 11 接入和 MCSManager 管理。

## 功能

- 查看 CPU、内存、磁盘、网络速率及系统运行时间。
- 监控指定进程、Windows 服务、网站和 TCP 端口。
- 查看硬件信息，支持时读取 CPU 温度。
- 生成中文图片、JSON 和文本报告。
- 查询、启动、停止和重启 MCSManager 实例，获取最近的控制台日志快照。
- 通过 OneBot 接收管理员指令并回复监控结果。
- 可独立开启自动告警和定时文本推送，支持恢复通知、连续异常判定和重复提醒间隔。

## 快速开始

需要 **Windows、PowerShell 和 JDK 21+**。设置 `JAVA_HOME`，或将 JDK 放在 `.tools/jdk-21`。首次构建需要联网下载 Maven 和依赖。

```powershell
git clone https://github.com/LeakDog/system-monitor.git
cd system-monitor
Copy-Item config/monitor.example.json config/monitor.json
Copy-Item config/secrets.example.json config/secrets.json
# 按下文修改配置后构建、启动
powershell -NoProfile -ExecutionPolicy Bypass -File .\build.ps1
.\start.bat
```

已有配置时跳过复制步骤。构建会运行测试；Maven、依赖缓存和临时文件保存在项目内。启动后在控制台输入 `help` 查看指令，`status` 查看状态，`report` 生成报告，单独输入 `stop` 正常退出监控。

## 配置说明

### 监控目标

编辑 `config/monitor.json`：

| 字段 | 用途 |
|---|---|
| `name` | 报告标题 |
| `sampleSeconds` | 采样间隔，2～3600 秒，默认 10 秒 |
| `processes` | 进程名数组，例如 `["java.exe", "node.exe"]` |
| `services` | Windows 服务名称数组，例如 `["Spooler"]`，使用服务名而非显示名称 |
| `websites` | 网站检测目标，例如 `[{"name":"本地网页","url":"http://127.0.0.1:8080/","minStatus":200,"maxStatus":399}]` |
| `ports` | TCP 检测目标，例如 `[{"name":"游戏服务","host":"127.0.0.1","port":25565}]` |

空数组表示不监控该类目标。CPU 和网络速率需要连续采样，首次查询可能显示“采样中”。修改配置后重启监控生效；`refresh` 只刷新采样，不重新加载配置。

### MCSManager 接入

在 `monitor.json` 的 `mcsm` 中填写面板地址及允许访问的实例：

```json
{
  "baseUrl": "http://127.0.0.1:23333",
  "instances": [
    {
      "name": "MaiBot",
      "daemonId": "YOUR-DAEMON-ID",
      "uuid": "YOUR-INSTANCE-ID",
      "allowControl": false
    }
  ]
}
```

将占位 ID 替换为面板中的节点 ID 和实例 ID，名称由你自定义且不能重复。`baseUrl` 使用面板 HTTP 地址。`allowControl: false` 允许状态、详情和日志查询；改为 `true` 才允许启动、停止和重启。面板 API Key 本身也需要具备访问对应实例的权限。

在 `config/secrets.json` 中填写凭据：

```json
{
  "mcsmApiKey": "YOUR-MCSM-API-KEY",
  "onebotAccessToken": "YOUR-ONEBOT-ACCESS-TOKEN"
}
```

### OneBot 11 接入

在协议端为机器人账号启用 **HTTP API 服务**和**正向 WebSocket 服务**，设置相同访问令牌。HTTP 与 WS 可以使用不同端口，避免多个账号重复占用端口。在 `monitor.json` 中配置：

```json
{
  "onebot": {
    "enabled": true,
    "apiUrl": "http://127.0.0.1:3002",
    "eventUrl": "ws://127.0.0.1:3003",
    "adminIds": ["YOUR-ADMIN-QQ"],
    "commandPrefix": "/监控"
  }
}
```

将管理员占位符替换为真实 QQ 号字符串，`secrets.json` 的 `onebotAccessToken` 与协议端令牌一致。上述端口仅为示例，按实际服务地址填写。程序通过正向 WS 接收消息，通过 HTTP 发送回复。默认 `enabled: false`，仍可使用本地控制台。

启动后，用管理员账号发送 `/mon ping`、`/mon help` 验证接入。QQ 指令只接受 `adminIds` 内的发送者。

## 常用指令

QQ 支持配置的中文前缀（默认 `/监控`）和 `/mon`，前缀与指令之间需留空格。英文不区分大小写；`<参数>` 表示必填，`[参数]` 表示可选，实际输入不包含括号。

| 简写示例 | 功能 |
|---|---|
| `/mon h` | 帮助 |
| `/mon s` | 系统状态 |
| `/mon cpu` / `/mon mem` | CPU / 内存 |
| `/mon disk` / `/mon net` | 磁盘 / 网络速率 |
| `/mon uptime` | 系统及监控运行时长 |
| `/mon img` | 图片报告 |
| `/mon ps` | 进程 |
| `/mon svc` | 服务 |
| `/mon hw` | 硬件 |
| `/mon chk` | 网站与端口检测 |
| `/mon list [关键词]` 或 `/mon ls` | 实例列表及运行状态，可按关键词筛选 |
| `/mon status 实例名称` | 单个实例状态 |
| `/mon info 实例名称` | 实例详情及控制权限 |
| `/mon log 实例名称` | 日志快照（也支持 `/监控 日志 实例名称`） |
| `/mon up 实例名称` | 启动实例 |
| `/mon down 实例名称` | 申请停止实例，返回确认码 |
| `/mon confirm 确认码` | 60 秒内确认停止（仅原操作者） |
| `/mon cancel` | 取消待确认的停止操作 |
| `/mon rs 实例名称` | 重启实例 |
| `/mon ping` | 确认机器人响应 |
| `/mon refresh` | 刷新系统采样 |
| `/mon help 指令` | 指令用法及别名 |
| `/mon alert on` / `off` / `status` | 开启、关闭、查询自动告警 |
| `/mon push on` / `off` / `status` | 开启、关闭、查询定时推送 |
| `/mon push interval 60` | 设置推送间隔为 60 分钟 |

控制台使用相同指令但无需 `/mon` 前缀。中文示例：`/监控 系统状态`、`/监控 实例`、`/监控 日志 MaiBot`、`/监控 停止 MaiBot`、`/监控 确认 确认码`。

帮助按系统监控、实例管理和工具分组；`/mon help stop` 可查看单条指令的详细用法及全部别名。`refresh` 的手动刷新间隔至少为 5 秒；同一实例的控制请求间隔至少为 5 秒。

### 名称匹配与日志快照

日志查询仅限管理员及已配置实例，返回最近最多 40 行 / 3000 字符，自动清理终端颜色与控制字符；只读实例也可查询。

实例名称按以下顺序解析：精确匹配 → 忽略大小写的完整匹配 → 忽略大小写的包含关键词匹配。状态、详情、日志、启动、停止和重启均支持。例如：

```text
/mon list mcc
/mon status MAIBOT
/mon log mai
```

`list mcc` 返回所有名称包含 `mcc` 的实例；其他单实例指令若出现多个候选，会列出名称并要求补全，不会自动选择。名称中的空格直接输入，无需引号。

### 停止二步确认

```text
/mon stop mai
```

机器人先显示解析后的完整实例名称及确认码，尚不发送停止请求。核对目标后，由**同一操作者在 60 秒内**发送：

```text
/mon confirm 返回的确认码
```

可发送 `/mon cancel` 取消。确认码单次有效；新的停止请求会替换自己的旧请求，监控程序重启后待确认操作失效。控制台停止其他实例也采用此流程，但单独输入 `stop` 是退出监控程序。

启动和重启直接提交请求，不使用此确认流程。收到“已提交”后，用 `/mon status 实例名称` 查询最终状态。

## 自动告警与定时推送

两项功能默认关闭，独立开关。先启用 OneBot，再在 `monitor.json` 的 `notifications` 中填写接收目标；私聊和群聊可同时配置，例如：

```json
{
  "notifications": {
    "privateIds": ["YOUR-ADMIN-QQ"],
    "groupIds": [],
    "alerts": {
      "enabled": false,
      "checkSeconds": 60,
      "consecutiveFailures": 3,
      "repeatSeconds": 1800,
      "recovery": true,
      "cpuPercent": 90,
      "memoryPercent": 90,
      "diskPercent": 95,
      "checkProcesses": true,
      "checkServices": true,
      "checkEndpoints": true,
      "instances": ["MaiBot"]
    },
    "push": { "enabled": false, "intervalMinutes": 60 }
  }
}
```

将 QQ 占位符替换为真实数字 ID；群消息目标填写在 `groupIds` 中，机器人需能向目标发送消息。`alerts.instances` 只填写**预期持续运行**的已配置实例完整名称；空数组不告警实例状态，避免把主动停止的实例当作故障。

| 设置 | 行为 |
|---|---|
| `checkSeconds` | 告警检查间隔，10～3600 秒 |
| `consecutiveFailures` | 连续异常检查次数达到此值才告警，1～60 |
| `repeatSeconds` | 异常持续时的重复提醒间隔，60～604800 秒 |
| `recovery` | 已成功发送告警的目标，在指标恢复时接收一次恢复通知 |
| `cpuPercent` / `memoryPercent` / `diskPercent` | 大于等于阈值时异常；`null` 关闭该指标 |
| `checkProcesses` / `checkServices` / `checkEndpoints` | 检查已配置进程缺失、服务异常、网站和 TCP 检测失败 |
| `push.intervalMinutes` | 定时文本报告间隔，1～10080 分钟 |

修改接收目标、阈值或检查项目后重启监控。随后用管理员指令控制开关：

```text
/mon alert status
/mon alert on
/mon alert off
/mon push interval 60
/mon push on
/mon push off
```

也支持 `/监控 告警 开启`、`/监控 推送 关闭`、`/监控 推送 间隔 60`。指令修改的开关和推送间隔立即生效，并保存到 `config/monitor.json`，重启后保留。未配置接收目标时不能启用。

告警首次检查等待一个检查间隔，只有连续异常达到设定次数才发送；采样不可用不视为恢复。每个接收目标分别记录成功发送状态，告警发送失败在下一轮检查重试，已成功的目标遵守重复提醒间隔。关闭告警会清除本轮告警状态。

定时推送包含系统、磁盘、网络、进程、服务、网站 / TCP 和全部已配置实例的文本概况。开启、修改间隔或重启程序后，等待一个完整间隔首次发送；离线期间不补发历史报告，定时报送失败等待下一次周期。长消息按文本分段发送。

## 在 MCSManager 中运行

创建实例，将工作目录设为本项目目录：

- 启动命令：`cmd.exe /d /c start.bat`
- 停止命令：`stop`
- 启动前先执行 `build.ps1` 完成构建。

同一个项目目录仅允许运行一个监控进程。需要更新时，停止监控、重新构建，再启动实例。

## 输出与排查

- 图片、JSON 和文本报告：`reports/latest.png`、`reports/latest.json`、`reports/latest.txt`，由图片报告指令生成。
- 运行日志：`logs/monitor.log`；构建日志：`logs/build.log`。
- QQ 无回复：核对账号在线状态、HTTP / WS 地址、令牌、管理员 QQ 和指令前缀。
- MCSM 查询失败：核对面板地址、API Key 权限、节点及实例 ID；客户端使用 HTTP/1.1 兼容面板。
- 提示“未开放控制”：在对应实例配置中设置 `allowControl: true` 并重启监控。

源码仓库只包含代码及示例配置。实际配置、凭据、依赖缓存、运行日志和报告均已加入 Git 忽略规则。

本项目通过 QQ 和本地控制台使用，不规划网页面板。
