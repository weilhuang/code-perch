# 从选区到旧修订 · 0.1.61

在 Linux 云端的 IDEA 2026.1.3（261.25134.95）使用两套独立配置，分别从磁盘安装 [0.1.60 的原包](https://github.com/weilhuang/code-perch/actions/runs/47037874466) 和 0.1.61 本地候选包。在同一订单夹具上选中 `ReceiptPolicy.java` 第 4–9 行，保存两个问题。第二条使用本地公开 JSON 导入合成回复，固定一条后续发现。未连接模型、业务工程或数据库。

| 原来的操作 | 本次改动 | 复验条件 |
|---|---|---|
| 空态的主要按钮是导入，选取源码只靠文字提示 | 从 Java 选区开始，有选区直接发问，无文件打开 IDEA 文件搜索。导入始终在工具栏 | 从空窗口按空格找到夹具，再用编辑器右键提问 |
| 下拉框切换问题时看不到其他记录 | 可搜索列表展示问题和来源。在窄窗逐级进入，在宽窗并排阅读 | 方向键选择，Enter 阅读，IDEA 后退返回原行，Esc 返回编辑器 |
| 历史在操作菜单中，正文和当前版本分处两个窗口 | 直接从当前审查打开只读修订，保留选择和同一个阅读器 | 修订 2 不含修订 3 的追加文本，改变窗口宽度后仍可复制同一段摘要 |
| 当前问题和迟到的正文可能不一致 | 加载时隐藏旧正文，过期结果和错误都丢弃，读取失败有重试 | 用临时管道延迟一条本机记录，先完成另一条再放行。损坏测试指针，恢复后按空格重试 |

## 同一组问题在改版前后

[0.1.60 下拉选择](workspace-061/before.png) · [0.1.61 并排审查](workspace-061/after.png) · [窄窗的只读修订](workspace-061/history.png)

![同一夹具的并排审查](workspace-061/after.png)

插件复用 IDEA 的[工具窗口](https://plugins.jetbrains.com/docs/intellij/tool-window.html)、[工具栏](https://plugins.jetbrains.com/docs/intellij/toolbar.html)和[动作系统](https://plugins.jetbrains.com/docs/intellij/action-system.html)。分栏最小尺寸、保留选择以及工具栏只放常用操作参考了 Apple 的[分栏](https://developer.apple.com/design/human-interface-guidelines/split-views)与[工具栏](https://developer.apple.com/design/human-interface-guidelines/toolbars)指南。快捷键沿用当前 IDEA 映射，未在 macOS 上验证 Cmd+C、焦点和系统缩放。

## 复测

在 analysis 下使用 `:verification:isolatedIdeTest -PreviewScenario=review-picker`，指定 `-PtestIdeaHome` 和 `-PtestArchive` 的绝对路径。旧包升级改用 `-PreviewScenario=language-upgrade` 并传入 `-PpreviousArchive`。两者使用隔离的 Xvfb 桌面。测试配置为“打开 CodePerch 分析”和关闭通知设置了测试快捷键，保留默认的 F4、Esc、后退与复制映射。运行结果和截屏在 verification/build/real-ide 对应目录。

本地候选包的 SHA-256 为 `d4226fe70382a161c02c46586b8f32c8d75f4de68f710ed9b66e0f0f2790f431`。在最低版重启切换英文后，十个历史文件字节保持一致，逐段核对了 CRLF、LF、制表符和行尾空格。本轮在 Java 21 和 Gradle 9.5.0 上通过 Spotless、95 项 Java 测试、13 项 Python 测试、构建和插件结构检查。CI 原包验收另记。
