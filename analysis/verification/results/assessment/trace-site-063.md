# 从单份运行记录打开订单调用行 · 0.1.63

学习订单逻辑时，先看一次更新影响了几行，再找提交或回滚在哪一行发生。原来的[录制窗口](trace-site-063/before.png)只能导入、比较。精确打开调用行还需要先建问题、对照两条 trace 并固定分歧。现在导入一份有唯一运行回执的订单 OTLP 文件，即可选择 **打开录制中的调用行**。

[用方向键选择调用](trace-site-063/chooser.png) · [A 的提交行](trace-site-063/commit.png) · [C 的回滚行](trace-site-063/rollback.png) · [本地副本已变动](trace-site-063/changed.png)

![在订单追踪中打开回滚位置](trace-site-063/rollback.png)

## 用了哪些证据

- 在 IDEA 内启动自建的 `demo.OrderTelemetry`。用户手动开启启动记录与文件回执核对。夹具读取实际调用帧行号，使用编译时内联的源码 SHA-256，文件回执绑定该次启动和原件字节。
- [IDEA 原生选择列表](https://plugins.jetbrains.com/docs/intellij/popups.html)仅展示当前追踪内面板已列出、具备调用位置的步骤，保留 span ID 和已报告的更新行数。切换文件或追踪会使旧选择失效。
- 按 Enter 后重新核对项目内的唯一回执、所显示的录制及所选 span，再检查固定路径 `src/main/java/demo/OrderTelemetry.java` 的磁盘摘要、行号范围和编辑器状态。文件名不取自 OTLP 自由文本。定位到的是创建 span 的调用行，不能从这一行推断提交成功、消息送达或数据库写入者。
- 本地 OTLP 副本版本 6 另存导入 ID 与保留字段的 SHA-256，用于发现副本变动。它不能认证文件提供者，也不抵御同时重写本地数据和摘要。旧副本仍可读，重新提供同一原件才升级。JFR 与审查分享格式不变。

## 实测

Linux 云端，4 vCPU、16 GiB。最低版先从磁盘安装 [0.1.62 原包](https://github.com/weilhuang/code-perch/actions/runs/48934942197/artifacts/16599723737)，启动订单夹具，导入 A，重启并记录旧入口。新版 Java 读取程序核对了该真实旧记录的更新行数和唯一回执，读取前后文件字节相同。

在 261.25134.95 和 263.7307.353 两份新配置中，从磁盘安装 0.1.63 本地构建，逐个核对六个 JAR。IDEA 用英文插件界面，JDK 21、Gradle 9.5.0。两版结果如下。

| 用例 | 两版的实际结果 |
|---|---|
| 没有审查，只有 A 一份导入 | 打开 markPaid 第 87 行，记录更新 1 行 |
| 重启后再打开 A，另导入 C | commit 第 98 行，rollback 第 101 行 |
| C 末尾另加一个换行 | trace 与 span 保持相同，新文件独立展示，未出现调用行入口 |
| 已显示 C 后改动本地副本内的行号 | 拒绝定位并提示 CORRUPT_RECORDING。重新导入原件后文件恢复，能打开 applyPayment 第 86 行 |
| 在旧版源码开头插入一行 | 拒绝旧行号并提示 SOURCE_DRIFT |

每次跳转均由 IDEA 产生选区，用 Ctrl+C 复制，逐字符核对整行。该轮未使用用户工程、用户 Mac 或外部数据库。自动化曾把换行误写成反斜杠和字母 n，产生无效 JSON。修正后先断言 JSON 解析内容相同，再判断是否继承回执。另加无效 JSON 的独立回归测试。

本地包 SHA-256 为 `7c6b76a89dff269d3573c9ab5ac6ec273913a08ebaac838f452c260a5f6774e1`。Spotless、104 项 Java 测试、13 项 Python 测试、插件构建及结构检查通过。在 analysis 目录运行 `./gradlew :verification:isolatedIdeTest -PreviewScenario=trace-site`，用 `-PideaHome`、`-PtestIdeaHome` 和 `-PtestArchive` 指定构建 SDK、测试 IDE 及待测插件 ZIP 的绝对路径。
