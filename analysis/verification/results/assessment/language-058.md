# 0.1.58–0.1.59 界面语言

CodePerch 默认使用简体中文，包括英文 IDEA 中的首次安装，以及从 0.1.57 升级后首次打开。英文入口位于审查窗口的 **操作 → 界面语言 / Language**，也可以从 **Settings → Tools → CodePerch** 进入。选择语言后重启 IDE，所有打开的项目统一使用新选择。

0.1.57 随 IDE 的界面语言显示，没有插件自己的语言选项。0.1.58 把用户选择记在 IDEA 配置下的 `options/codeperch-language.xml`。未设置或未知的语言值使用简体中文。项目中的分析记录、修订和证据继续使用原协议。

## 源文件范围

以下路径相对于 `analysis/idea-plugin/src/main`。Java 类位于 `java/org/codeperch/analysis/idea`。

| 用户看到的入口 | 文案和实现 |
|---|---|
| 菜单、查找动作、工具窗口 | `resources/META-INF/plugin.xml` 与可选动作描述符保留既有 ID。`OpenAnalysis`、`AnalyzeSelection`、`AnalyzeMethod`、`AnalyzeDiff`、`JavaRelations`、`FollowLibrary`、`CaptureDebugFrame` 和 `GrantSelection` 为十个动作提供插件所选语言的名称。 |
| 首次打开、选区提问、发现、复制和修订 | `AnalysisWindow` 与 `AnalysisPanel` 从同一套资源取词。`ReviewReader`、`ReviewCopy`、`ReplyBlocks` 保留正文、Java 缩进、制表符和原始换行。`CitationDetails` 负责依据种类、来源、采集范围和完整性。 |
| 错误、无结果、运行、实验与数据库 | `SavedSourceStatus`、`SourceNavigation`、`RecordingPanel`、`LocalRunsPanel` 与 `FixtureDatabasePanel` 使用该语言。界面解释与错误码并列。订单观察提示给出高频开销和导入 JFR 的实际标签页。 |
| 设置与持久化 | `LanguageConfigurable` 提供原生设置页，`LanguageSettings` 仅保存插件设置。`PluginLanguage` 显式选择 UTF-8 资源和格式化语言。重启时应用设置，避免已打开的历史对话框和运行选项在一次会话内混用两套文案。 |
| 翻译与原文 | `resources/messages/CodePerch.properties` 和 `CodePerch_zh_CN.properties` 提供英文与简体中文。两份资源各 371 个键，含已有的 360 个。标识符、签名、用户输入、模型回复及操作系统剪贴板中的源代码保持原值。IDE 自带菜单继续使用宿主语言。安装器在插件启动前从 XML 读取简介，该处附有中英文两个段落。 |

## 261 开发候选实拍

英文宿主中的中文编辑器菜单与重启后的英文查找动作均来自同一个自建订单项目。[中文编辑器菜单](language-058/zh-editor-menu.png) · [英文 Find Action](language-058/en-find-action.png)

在 1040×680 项目窗口中，复制菜单实际返回两段原始 Java。两种语言下的剪贴板保留了第一段的 CRLF、制表符及行尾空格，第二段使用 LF。[中文审查窗口](language-058/zh-narrow.png) · [英文审查窗口](language-058/en-narrow.png)

## 从旧版升级与原生搜索

261 实装 0.1.58 CI ZIP 后，在设置中手选 English 并重启，编辑器动作和已保存的审查窗口都使用英文。在 263 中先安装 0.1.57，保存问题、导入含中英文回复的夹具并固定发现，再从磁盘升级到同一份 0.1.58。重启后的右键动作为“用 CodePerch 分析”。两条路径都核对了历史文件摘要和两段 Java 的剪贴板字节。这次核对分段完成。原包 SHA-256 为 `80b8e5ac647baa80380b634587164677cac6ba2e791c4054fcb1463dfe118f95`。[构建记录](https://github.com/weilhuang/code-perch/actions/runs/47020904069) · [263 升级后实拍](language-058/263-ci-upgrade-chinese.png)

0.1.58 的实拍还显示，英文 Find Action 里有一条中文的重启提示。它来自 Gradle 在生成安装包时采集的设置搜索索引。0.1.59 通过平台扩展 `com.intellij.search.optionContributor` 在运行时注册当前语言的设置标题。实现位于 `LanguageConfigurable.SearchOptions`。为了让已安装 0.1.58 的用户能直接升级，这次修改使用新的补丁版本号。[261 问题实拍](language-058/261-ci-english-before.png) · [JetBrains 运行时设置搜索接口](https://github.com/JetBrains/intellij-community/blob/master/platform/platform-api/src/com/intellij/ide/ui/search/SearchableOptionContributor.kt)

261 的 0.1.59 本地候选包从干净配置完成整轮验收。原生 Find Action 中，中文设置项显示“CodePerch · 界面语言 / Language”，重启后的英文项显示“CodePerch · Interface language”。10 个审查与历史文件的摘要在语言切换前后一致。[中文搜索实拍](language-058/261-local-search-zh.png) · [英文搜索实拍](language-058/261-local-search-en.png)

## 0.1.59 CI 原包验收

GitHub Actions 从 `main` 提交 `7991f2903482bdec1638aaf062be68d2cb59624f` 构建。四个英文 Linux IDEA 配置从磁盘安装，最终六个 JAR 的字节均与下载包一致。安装 ZIP 的 SHA-256 为 `eade276469d1da7d2e1e4bf7a17a7c7fbcdadeb042b01fc4606cd4f2cfe49469`。本地有 93 项 JUnit 和 13 项 Python 测试通过。[CI 工作流](https://github.com/weilhuang/code-perch/actions/runs/47026340782) · [CI 工件](https://github.com/weilhuang/code-perch/actions/runs/47026340782/artifacts/15681568820) · [四组原始回执及逐项摘要](language-059/ci-7991f29.json)

| IDEA build | 安装与结果 |
|---|---|
| 261.25134.95 和 263.7307.353 | 全新安装后默认中文，从原生查找动作和编辑器右键打开插件。两版都在插件设置手选 English 后重启，核对英文入口。[261 中文首次搜索](language-059/261-default-zh.png) |
| 263.7307.353 | 在 0.1.57 中保存问题和修订，再安装 0.1.59。重启后默认中文，原记录仍可读。[升级后的中文右键菜单](language-059/263-upgrade-zh.png) |
| 261.25134.95 | 在 0.1.58 设置中手选英文并重启，再升级到 0.1.59。新版本保留了该选择。[升级后的英文搜索](language-059/261-upgrade-en.png) |

各场景均在 1040×680 窄窗用键盘关闭、重开复制菜单。两段 Java 保留 CRLF 或 LF、制表符和行尾空格。每组测试的 10 个审查及历史文件在语言切换或升级前后摘要一致。最低版另从已保存的发现展开引用依据，打开修订 2 并从历史窗口复制原代码。[历史修订实拍](language-059/261-history-en.png)

深色窗口使用上述原生安装流程。在最低版的同一安装中，另用夹具配置 Islands Light 和中英文两种插件语言，复核浅色背景像素、窄窗和两段代码的剪贴板字节。首轮英文补测在重开时未找到工程窗口，等待真实窗口就绪后两种语言均完成。[中文浅色窄窗](language-059/261-light-zh.png)

## 复测

`PluginLanguageTest` 核对无设置、未知值、手动选择、跨会话恢复，以及两份资源的原始键和格式化参数集合。它也检查未知键及含大括号、引号、表情和换行的用户文本。

真实窗口脚本使用英文 Linux IDEA、独立 Xvfb、原生磁盘安装和系统剪贴板，依赖 Tesseract 的英文及简体中文语言包。可从 `analysis` 运行以下命令。以 0.1.57 为起点时，脚本检验无插件语言设置的升级。以 0.1.58 为起点时，脚本在旧版设置里手选英文，重启后再安装新版，核对原选择、审查和修订。

```sh
./gradlew -PtestIdeaHome=/path/to/idea -PtestArchive=/path/to/CodePerch-Analysis-0.1.59.zip -PreviewScenario=language :verification:isolatedIdeTest
./gradlew -PtestIdeaHome=/path/to/idea -PtestArchive=/path/to/CodePerch-Analysis-0.1.59.zip -PpreviousArchive=/path/to/CodePerch-Analysis-0.1.57.zip -PreviewScenario=language-upgrade :verification:isolatedIdeTest
./gradlew -PtestIdeaHome=/path/to/idea -PtestArchive=/path/to/CodePerch-Analysis-0.1.59.zip -PpreviousArchive=/path/to/CodePerch-Analysis-0.1.58.zip -PreviewScenario=language-upgrade :verification:isolatedIdeTest
```

窗口结果写入 `verification/build/real-ide/install-*/result.json`，截图与结果保存在同一目录。语言切换、真实菜单和复制使用未启用焦点追踪的 IDEA 进程。

固定方法观察的开销和原生数据库授权仍受已有实验条件限制。[请求计量](../method/request-budget-057.md) · [分阶段验收表](../../STATUS.md)
