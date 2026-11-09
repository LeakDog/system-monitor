# System Monitor

一个基于 **Kotlin/JVM、OSHI 和 [Simple Robot（simbot）](https://github.com/simple-robot/simpler-robot)** 的 Windows 系统监控工具，支持 OneBot 11 接入和 MCSManager 管理。

## 功能

- 查看 CPU、内存、磁盘、网络速率及系统运行时间。
- 监控指定进程、Windows 服务、网站和 TCP 端口。
- 查看硬件信息，支持时读取 CPU 温度。
- 生成中文图片、JSON 和文本报告。
- 查询、启动、停止和重启 MCSManager 实例。
- 通过 OneBot 接收管理员指令并回复监控结果。

## 使用

需要 **Windows 和 JDK 21+**。

1. 执行 `build.ps1` 构建程序。
2. 将 `config` 下的 `*.example.json` 复制为对应的 `*.json`，按需填写配置。
3. 运行 `start.bat`，输入 `help` 查看指令、`status` 查看状态、`report` 生成报告。

报告保存在 `reports` 目录。OneBot 默认关闭，启用前需要配置协议端地址、令牌和管理员 QQ。

可在 MCSManager 中使用项目目录作为工作目录，启动命令为 `cmd.exe /d /c start.bat`，停止命令为 `stop`。

当前版本以手动查询为主，暂不包含自动告警、定时推送或网页面板。
