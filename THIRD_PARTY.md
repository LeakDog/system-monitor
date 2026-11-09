# 第三方组件

本项目通过 Maven 引用第三方库，不在源码归档中附带其二进制文件或复制其源码。依赖版本见 `pom.xml`，完整依赖树可通过 `mvn dependency:tree` 查看。

主要组件：

| 组件 | 上游 | 许可证 |
|---|---|---|
| Simple Robot / OneBot 组件 | https://github.com/simple-robot/simpler-robot | LGPL-3.0（具体以所用版本的上游声明为准） |
| Kotlin / kotlinx | https://github.com/JetBrains/kotlin | Apache-2.0 |
| Ktor | https://github.com/ktorio/ktor | Apache-2.0 |
| OSHI | https://github.com/oshi/oshi | MIT |
| Jackson | https://github.com/FasterXML/jackson | Apache-2.0 |
| SLF4J | https://www.slf4j.org/ | MIT |
| Logback | https://logback.qos.ch/ | EPL-1.0 / LGPL-2.1 |
| JUnit 5（测试） | https://github.com/junit-team/junit5 | EPL-2.0 |

构建使用 Apache Maven（Apache-2.0）。发布含依赖的二进制包时，应按实际依赖版本保留相应许可证及通知。项目自身的许可证由仓库所有者决定；此清单不为项目源码另行授予许可证。
