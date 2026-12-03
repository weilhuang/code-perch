# 0.1.58 界面语言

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
| 翻译与原文 | `resources/messages/CodePerch.properties` 和 `CodePerch_zh_CN.properties` 提供英文与简体中文。两份资源各 371 个键，含已有的 360 个。标识符、签名、用户输入、模型回复及操作系统剪贴板中的源代码保持原值。IDE 自带菜单继续使用宿主语言。 |

## 261 开发候选实拍

英文宿主中的中文编辑器菜单与重启后的英文查找动作均来自同一个自建订单项目。[中文编辑器菜单](language-058/zh-editor-menu.png) · [英文 Find Action](language-058/en-find-action.png)

在 1040×680 项目窗口中，复制菜单实际返回两段原始 Java。两种语言下的剪贴板保留了第一段的 CRLF、制表符及行尾空格，第二段使用 LF。[中文审查窗口](language-058/zh-narrow.png) · [英文审查窗口](language-058/en-narrow.png)

## 复测

`PluginLanguageTest` 核对无设置、未知值、手动选择、跨会话恢复，以及两份资源的原始键和格式化参数集合。它也检查未知键及含大括号、引号、表情和换行的用户文本。

真实窗口脚本使用英文 Linux IDEA、独立 Xvfb、原生磁盘安装和系统剪贴板，依赖 Tesseract 的英文及简体中文语言包。可从 `analysis` 运行以下两种场景。第二种先安装旧版，在界面内保存问题和修订，然后用同一配置升级。

```sh
./gradlew -PtestIdeaHome=/path/to/idea -PtestArchive=/path/to/CodePerch-Analysis-0.1.58.zip -PreviewScenario=language :verification:isolatedIdeTest
./gradlew -PtestIdeaHome=/path/to/idea -PtestArchive=/path/to/CodePerch-Analysis-0.1.58.zip -PpreviousArchive=/path/to/CodePerch-Analysis-0.1.57.zip -PreviewScenario=language-upgrade :verification:isolatedIdeTest
```

窗口结果写入 `verification/build/real-ide/install-*/result.json`，截图与结果保存在同一目录。语言切换、真实菜单和复制使用未启用焦点追踪的 IDEA 进程。

固定方法观察的开销和原生数据库授权仍受已有实验条件限制。[请求计量](../method/request-budget-057.md) · [分阶段验收表](../../STATUS.md)
