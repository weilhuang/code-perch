# 0.1.56 · 从 Java 选区读到解释和证据

## 问题与改动

两版 IDEA 都从磁盘安装了 main 提交 `c1fc316` 的 0.1.55 工件。选中订单夹具第 4–9 行，输入中英混合问题，导入含两段 Java 的本地模拟解释。旧窗口将围栏和代码一起显示。回到源码并编辑后，导航正确报告版本不符。关闭提示，原窗口仍只显示采集时的“完整”。最近修订里的代码也以围栏原文显示。[0.1.55 基线工件](https://github.com/weilhuang/code-perch/actions/runs/46982104749/artifacts/15661525010)

| 用户动作 | 0.1.56 的行为 |
| --- | --- |
| 选中 Java 并提问 | 仍由源码编辑器保存选区、路径、行号与摘要。工具窗口保留原始代码的复制入口。 |
| 阅读解释与证据 | 识别完整的 Java 反引号围栏，用编号和当前编辑器的 Java 配色显示代码。引用写明完整性对应采集时刻。 |
| 复制一段 Java | 用“复制…”中的编号与首行选择区块。Esc 返回，键盘可重新打开。复制取自保存的回复，独立于屏幕软换行。 |
| 打开源码 | 校验项目范围、摘要及编辑器状态。匹配时选中原行。文件已变更或无法定位时，原因保留在问题上方。 |
| 回看旧修订 | 历史以只读编辑器显示当时的问题、发现、路径、行号和 SHA-256。进入时核对所选问题的工作树来源，代码块也可单独复制。 |

只处理带 `java` 标签并完整闭合的代码块。其他语言、未闭合围栏及超出本视图前 32 个的代码块保留原文。为控制高亮成本，词法标记数有上限。IDE 编辑器统一显示换行符时同步换算位置，另存原字符串供复制。保存和导入使用原有的版本化记录。原生组件使用当前主题和 Java 语法配色。[JetBrains 编辑器组件文档](https://plugins.jetbrains.com/docs/intellij/editor-components.html)

## 实装与复测

两边使用同一个自建 Java 工程及本地模拟回复。通过公开 JSON 导入入口确认与工程根绑定，全程在独立 Linux 桌面操作 IDEA。两段代码分别含 CRLF、制表符、行尾空格，以及 LF。通过键盘打开复制菜单，按 Esc 返回，再逐块复制，由另一个 JVM 读取系统剪贴板并核对 UTF-8 字节。

两版实装的本地候选 ZIP SHA-256 均为 `44514c151b73311e9ab6d3e9c5fce3aed4faf093fecdb99df4126f2d4303dd8f`。逐个核对了安装目录中的六个 JAR；每版留存 13 张改后实拍。[安装与剪贴板校验记录](replies-056/verification.json)

在 4096 字符的中英混合回复中，逐项选到第 32 段并复制，后续代码和未闭合围栏按原文保留。4097 字符触发 `INVALID_RECORD`，之前的修订仍可读取。为复核历史漂移，测试在夹具中保存一条注释，读取修订 2 时核对 `SOURCE_DRIFT`，并确认修订 3 新增的笔记没有混入旧内容。移走夹具文件、重开项目后，再核对 `MISSING_SOURCE`。

| 操作与窗口 | 0.1.55 | 0.1.56 本地候选包 |
| --- | --- | --- |
| 261 英文深色，阅读两段 Java | ![围栏和解释混排](replies-056/261-before.png) | ![两段带编号的原生 Java 高亮](replies-056/261-answer.png) |
| 263 中文浅色，1040×680 重开 | ![窄窗中的围栏原文](replies-056/263-before-narrow.png) | ![窄窗保留源码状态、复制入口和 Java 高亮](replies-056/263-reopened.png) |

[263 的原生复制菜单与通知](replies-056/263-copy.png) · [261 源码变化后的依据](replies-056/261-drift.png) · [261 只读旧修订](replies-056/261-history.png) · [263 源文件缺失时的说明](replies-056/263-missing.png)

本地构建使用 Temurin 21.0.13.1+2 与 Gradle 9.5.0。将 `CODEPERCH_JFR25_HOME` 指向夹具 JDK 25，在 `analysis` 目录下使用 Wrapper 运行 `spotlessCheck test :idea-plugin:buildPlugin :idea-plugin:verifyPluginStructure`。真实窗口用 `verification/window_test.py <IDE目录> <插件ZIP> <空测试目录> reply-audit` 在独立 Xvfb 重跑。基线场景为 `reply-baseline`。ZIP 从 IDEA 设置中的“插件 → 从磁盘安装插件”安装，之后从“视图 → 工具窗口 → CodePerch”进入。此轮验收覆盖 T16 的阅读交互；参考资源配置和运行时指标的既有范围见[总验收表](../../STATUS.md)。
