# M0 云端验收

2026-12-01，Linux x86_64，4 vCPU 配额，内存上限 16 GiB。构建使用 Temurin JDK 21.0.13.1、Gradle Wrapper 9.5.0、IntelliJ Platform Gradle Plugin 2.16.0。SDK 使用经 JetBrains 发行摘要校验的 Linux 完整发行版。

| 范围 | 操作、预期与实际 |
|---|---|
| 订单夹具 | 纯 Java 参数化测试实际执行 3 例。0 → false，1 → true，2 → false。源码 SHA-256 为 2fb42bbb11f9f30e4fbf00e8247b4ea3acd5d0e9977a92209878ae08fcf02e6e，与需求给定 UTF-8/LF 夹具一致 |
| 源码位置 | 2 个核心测试验证项目边界、符号链接、范围、文档版本差异及 UTF-8 预算；通过 |
| 构建 | 从 analysis 运行 README 的 Gradle 测试、buildPlugin 和 verifyPluginStructure，全部成功。M0 的 idea-plugin:test 没有单元测试，窗口行为由独立进程检验 |
| T06 安装部分 | 发行 ZIP 解压至全新配置的 plugins 目录，只引入此第三方插件。在 Xvfb 启动独立 IDEA，经过原生 View → Tool Windows → CodePerch，观察到 No saved questions。最低版 JBR 25.0.3+9-329.124。较新版 IDEA 2026.3.0.1（263.7307.353，JBR 25.0.4.1+1-635.79）使用相同 ZIP 和全新配置，也观察到同一窗口内容。对应 JSON 含 build、入口和 ZIP SHA-256 |
| 交付物 | idea-plugin/build/distributions/CodePerch-Analysis-0.1.0.zip。源码和 CI 工件可分别复查。截图、原始 IDE 日志保留在隔离测试的 build 目录 |
| 后续范围 | M1a 尚需离线纵切面、Diff/PSI/依赖、真实客户端和分享。M1b、M2、M3 均未执行。realDatabase、nativeDatabaseTools、actualAIClient 均未执行 |

测试机需 Xvfb、xauth、xdotool、ImageMagick、Tesseract 英文识别及 Python 3。向 Gradle 提供 -PideaHome=/path/to/minimum-sdk，可另用 -PtestIdeaHome=/path/to/newer-sdk 测同一 ZIP。首次启动的协议由测试操作者决定，CODEPERCH_ACCEPT_JB_V2=1 仅用于明确同意 2025-04-10 v2.0 协议的临时沙箱。
