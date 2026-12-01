# CodePerch

[![CodePerch Analysis CI](https://github.com/weilhuang/code-perch/actions/workflows/analysis.yml/badge.svg?branch=main)](https://github.com/weilhuang/code-perch/actions/workflows/analysis.yml)

[CodePerch Analysis](analysis/) 是 IntelliJ IDEA 的源码审查插件。选中 Java 代码或将光标放在方法中，即可记录问题、固定发现、追问，重开项目后返回原行。工具窗口入口是 **View → Tool Windows → CodePerch**。离线审查使用本机存储，无需模型。

## 安装

1. 在 [CodePerch Analysis 构建记录](https://github.com/weilhuang/code-perch/actions/workflows/analysis.yml?query=branch%3Amain)打开成功的构建，下载 Artifacts 中的 `codeperch-analysis`。解开 GitHub 提供的外层归档，取出 `CodePerch-Analysis-<版本>.zip`。如果已收到单独的插件 ZIP，可直接使用。
2. 在 IDEA 选择 **Settings → Plugins → ⚙ → Install Plugin from Disk…**，选中这个内层 ZIP 并确认安装。最低目标为 IntelliJ IDEA 2026.1.3（IU-261.25134.95）。

[分阶段验收记录](analysis/verification/STATUS.md)列出实测平台、入口与剩余用例。可选的[本地 AI 宿主](analysis/clients/llm/)需要单独配置。

## 开发

在 [analysis/](analysis/) 使用 JDK 21 和该目录的 Gradle Wrapper 运行构建。

```sh
cd analysis
./gradlew :analysis-core:test :fixtures:order-review:test :idea-plugin:buildPlugin :idea-plugin:verifyPluginStructure
```

发行包位于 `analysis/idea-plugin/build/distributions/`。模块划分、需求和验收矩阵见[工程说明](analysis/README.md)。仓库根的历史工程源自 [IntelliJ Platform Plugin Template](https://github.com/JetBrains/intellij-platform-plugin-template)，使用独立的构建配置。
