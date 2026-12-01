# CodePerch 分析插件

在本目录运行 Gradle Wrapper。Java 21 业务代码与夹具独立于仓库根的历史模板。最低目标为 IntelliJ IDEA 2026.1.3，build 261.25134.95。

## 工程与数据流

编辑器动作捕获用户选中的 Java 文本及其版本，右侧工具窗口显示问题、来源、固定发现和仍缺的证据。首个纵切面只需本机。由用户选择导航、分享或运行实验。

| 边界 | 输入与处理 | 生命周期与失败行为 |
|---|---|---|
| analysis-core | 项目别名、相对路径、1 起始闭区间、内容基础和 SHA-256；问题、证据和发现有稳定 ID | 内容吻合才允许精确导航。每次修订有独立身份，缺引用或不认识的 schema 要拒绝 |
| idea-plugin | 独立身份 com.github.weilhuang.codeperch.analysis。编辑器保留焦点，用户点引用才导航；窗口按 IDE 主题和语言显示 | 项目服务隔离记录。索引忙时先提供文本；历史 Diff 固定两侧，不跟随活动分支 |
| 本机记录与分享 | 非漫游目录 codeperch-analysis，按规范项目根派生键。快照原子替换；导入基于允许字段 | 分享前展示将导出的字段。绝对路径、凭据、原始调试值和未选源码留在本机 |
| 可选来源 | Java、Git、Debugger、Database Tools 和 MCP 分别检查当前项目与目标能力 | 缺失时在相应操作显示原因。AI 的上下文限于用户授权的选区与脱敏证据。实验和查询只能由用户从 IDE 发起 |
| order-review 与 verification | 独立 Java 文件、临时 Git 根、库及订单运行；干净的 IDE 配置和发行 ZIP | 源码条件、运行、数据库及 UI 各自收集事实；复查时保留版本、范围、缺失项 |

## 阶段退出条件

| 阶段 | 必须观察到的结果 | 主要风险及处理 |
|---|---|---|
| M0 | 0/1/2 行三例、独立打包与结构校验、全新 IDEA 从 ZIP 打开右侧窗口 | 校验真实发行版 build；在最低版和较新版分别验证 |
| M1a | 离线从 Java/Diff 到 sources JAR、追问、固定、重开、分享往返；协议重放和真实宿主分别测试 | 历史版本漂移、模块分歧、并发写分别返回缺项或冲突 |
| M1b | 本地启动、选中真实帧、OTLP/JFR 导入及 A/B/C 对照可追溯 | 根据运行代次、加载器和文件摘要归属；缺事件保持未知 |
| M2 | 短时受限观察、手动实验、夹具库的只读新查询可单独验证 | 限时限量、断开即停；实验超时冻结，参数及 SQL 原值排除出分享 |
| M3 | 按作用域关联事务、写入者、分支与异步；反例退回候选 | 并发同键需调用和事务身份；异步需显式传播；行级映射需匹配构建 |

## 需求与验收矩阵

下表描述退出时应能复核的事实。当前执行结果及证据见 verification。一个局部测试只覆盖其报告所列范围。

| CP | 阶段 | T | 验收事实及反例 |
|---|---|---|---|
| 01 | M1a | 01/03/05 | 新项目离线从 Java 或 Diff 提问，关闭重开恢复同一来源 |
| 02 | M1a | 01/02/04 | 从重载定位声明、调用者与实现；限制每向一层 20 项，追问返回保留原位置 |
| 03 | M1a | 03 | 提交、分支、索引及未保存版本逐侧固定；多根、重命名、删除及缺对象不误定位 |
| 04 | M1a | 04 | 两模块同名库不同版本均核验坐标与源码摘要；仅 binary 时降级到符号 |
| 05 | M1a | 02/10 | 结论区分来源、观测、推断及未知；存疑与重审保留旧版，拒绝错误引用 |
| 06 | M1a | 05/17 | 离线请求按项目领取；租约过期、重试、异载荷同键和原子替换前后中断可复验 |
| 07 | M0/M1a | 06/17 | 新 ID 的 ZIP 可安装，未知版本导入保留现有记录；宿主与协议版本可核验 |
| 08 | M1b | 07/09 | 并行 JVM、加载器、重启与旧批次分开；区分启动、连接、加载和命中 |
| 09 | M1b | 08 | 在选定帧读取允许字段；恢复后历史仍可读，变量表缺失可解释 |
| 10 | M1b | 09/10 | 导入真实 OTLP 与 JFR，A/B 首个已观察分歧与 C 回滚分别核对；聚合不分配到请求 |
| 11 | M2 | 07/11/15 | 观察受用户选定目标及预算约束；断线、过期、满载与停止后仍保持业务结果 |
| 12 | M2 | 12 | 用户确认目标与脱敏参数；计数证明超时、重连不重跑，可区分代理与真实入口 |
| 13 | M2 | 13/14 | 测试库按 schema、租户、键和列投影；应用事实与独立连接查询有各自时刻 |
| 14 | M3 | 10/14 | A/B/C 的提交、回滚及可见性有对应证据，处理池化、批处理和副本滞后 |
| 15 | M3 | 13/14 | 从原生数据库行列出候选；只有调用、事务和数据作用域吻合才标记观测写入者 |
| 16 | M1a+ | 01/15/16 | 明暗与中英、键盘和焦点实测；万份 Java 源码预热后测 30 次 p95 |
| 17 | M1a+ | 06/13/16/17 | 分享往返、Markdown、隐私哨兵、路径逃逸及体积上限；预览可审查 |
| 18 | M3 | 14/18 | 同行双条件核验精确位置；跨线程需要显式因果，缺传播保留候选 |

## 构建

在 analysis 目录使用 JDK 21。

```sh
./gradlew :analysis-core:test :fixtures:order-review:test :idea-plugin:test :idea-plugin:buildPlugin :idea-plugin:verifyPluginStructure
./gradlew :verification:isolatedIdeTest
```

平台工具窗口及本地 SDK 接口依据 JetBrains SDK 文档。[工具窗口](https://plugins.jetbrains.com/docs/intellij/tool-windows.html) · [Gradle SDK 依赖](https://plugins.jetbrains.com/docs/intellij/tools-intellij-platform-gradle-plugin-dependencies-extension.html)

## 选区位置和问题创建授权（0.1.4）

当前在 261 系列启用选区分享，实际验收 build 为 261.25134.95。在 Java 编辑器选区右键选择“向 AI 分享选区位置”。预览列出项目相对路径、行区间及文档 SHA-256。确认后，插件在该项目的内存中保留一份 120 秒授权。重新授权会替换上一份，右键“收回 AI 选区授权”可提前撤销。关闭项目即释放授权。

0.1.4 的 MCP 提供 codeperch_analysis_capabilities、codeperch_analysis_context 和 codeperch_analysis_create。每次请求都需 projectPath，并与 IDEA 实际路由核对。context 只返回用户确认的位置、版本、选区 ID 及有效期；正文、笔记、运行及数据库均未进入此接口。IDEA MCP 是可选依赖，业务模块与授权数据使用 Java 21。原生挂起函数由一个 Kotlin 适配类实现。

隔离验证使用原生服务器的回环端口，客户端校验原生工具目录，并仅调用当版允许的 CodePerch 工具。263.7307.353 在过滤后仍列出宿主的通用路由工具。该系列的插件会报告位置分享不可用，离线编辑器审查仍可使用。-PreviewScenario=mcp 运行协议用例，-PreviewScenario=no-mcp 在禁用该可选插件的干净配置中验证捕获、重启、导入和原行导航。测过的版本及边界见 verification/STATUS.md。

授权默认只分享位置。选择“允许保存一个问题”后，客户端可用 selectionId、question 和 clientRequestId 在该版本的选区上建立一条分析。问题保存在当前项目，正在查看的记录保持选中。相同请求重试返回首次的 analysisId 和 revision；同键且载荷不同返回 REQUEST_CONFLICT，已经用于创建的授权不能用于第二个键。撤销或过期后可以凭原始请求重取此前的回执。新建、读取选区位置均需有效授权。完整源码、创建键和回执指纹不会进入分享文件。

创建调用的参数由同一打开项目提供。客户端先调用 context 取得短期 selectionId，再发送下列字段。

```json
{
  "projectPath": "/path/to/open-project",
  "selectionId": "<IDE 签发的选区 ID>",
  "question": "此版本中，什么条件会记录本地回执？",
  "clientRequestId": "receipt-policy-1"
}
```

首次成功与精确重放均返回 analysisId 和创建时的 revision。并发保存期间可能返回 BUSY，客户端可原样重试。失败且确认尚未提交时，本次授权可以改用另一个请求键；若已成功，另建问题需重新授权。

## 授权客户端读取审查记录（0.1.5）

在受支持的 IDEA 中，从 CodePerch 窗口选择“向 AI 分享审查记录”。填写可公开的问题和发现，核对完整字段后选择“允许读取审查记录”。只有这份预览快照进入本项目的短期授权目录。后续本地编辑不会自动发给客户端。选择“收回审查记录授权”可清空目录；各条授权在两分钟时到期，项目关闭也会清除授权。

codeperch_analysis_list 接收 projectPath 和可选 cursor，每页最多五条，提供分析 ID、修订和截止时刻。目录变化会使上一页的游标失效，客户端收到 STALE_CURSOR 后从第一页重读。codeperch_analysis_read 接收 projectPath、analysisId 和可选 questionId，可读取预览过的完整记录或指定问题及其引用。单份预览限 32 KiB，同时最多授权 20 份。超限或取消预览时仍可离线审查，原有授权按原定时间到期。

## 本地待处理问题（0.1.6）

Java 选区、原生 Diff 和已获授权的 MCP 创建都会把根问题加入本机队列。追问有自己的请求 ID。取消只影响当前问题的请求；再次排队会生成新 ID。旧记录和导入的分析可在窗口中选择“将问题加入本机队列”。

本机 current 提交点同时保存修订摘要和请求状态。旧版的纯摘要指针可直接打开。已带队列的记录需要 0.1.6 或更高版本读取，分享文件仍使用 schema 1。授权、请求 ID 和队列状态均留在分享 JSON 和 Markdown 之外。

向 AI 分享时，预览另列将公开的待处理请求 ID 和问题 ID。codeperch_analysis_requests 在已核对的项目内按页列出这些标识和修订，可选 analysisId 和 cursor，每页最多 20 条。取消、重新排队或修订变更后，旧授权不再列出相应请求。关闭 IDE 后本机队列仍在，客户端需要重新取得授权。

## 领取请求与带引用的回复（0.1.7）

在审查窗口选择待处理的问题，再选择“向 AI 分享审查记录”。确认“允许读取审查记录”时，客户端只能读取预览和请求目录。另选“允许一次带引用的回复”才授权客户端领取当前问题。其他问题继续按各自的授权处理。

1. 客户端从 requests 取得当前请求 ID，从 read 取得本次公开的证据 ID。
2. codeperch_analysis_claim 接收 projectPath、analysisId、requestId、clientId，返回私有 leaseToken、baseRevision 和 expiresAt。租约最多 120 秒，领取冲突返回 BUSY。丢失领取回包后可等待租约到期，并由用户重新确认已过期的共享授权。
3. codeperch_analysis_apply 接收项目、分析、请求、租约、整数 baseRevision、proposalId、kind、evidenceId 及 text。finding 保存带来源引用的客户端推断，followUp 在该请求对应的问题上建立追问。文本上限 4096 个字符。错误引用、过时修订、取消和失效租约均会阻止写入。
4. 新修订、请求消费和回执通过同一原子提交点保存。即使连接中断、授权撤销或项目重开，持原租约和完整原提案可取回同一 receiptId、resultId 与 revision。同键更改载荷会产生冲突。UI 显示领取截止时刻、待重审修订和已应用的回复。授权与租约均排除在导出文件之外。

保存租约和回执时使用本机提交点版本 2。旧版摘要和 0.1.6 本地队列继续可读，分享文件仍为 schema 1。

## 等待本机请求（0.1.8）

在已核验的 IDEA 261 沙箱中，codeperch_analysis_await 接受 projectPath、可选 analysisId、cursor 和 timeoutMs（0～30000）。它与 requests 使用同一份已授权目录和分页规则。等待期间可以继续编辑；原生确认共享后，挂起的客户端能读到该请求。每个项目最多同时等待四次，超时返回空 items，超额返回 BUSY。

需要主动取消时，客户端创建随机 UUID v4 作为 waitId，在同一个 MCP 会话中另发 await，仅传 projectPath 和 cancelWaitId。原调用收到 WAIT_CANCELLED，问题保留，名额可复用。另一会话无法取消它。当前最低版的原生 MCP 标准取消通知在实测中未及时释放等待名额，故 capabilities 单列 SESSION_WAIT_ID。命名等待需要带原生会话标识的 Streamable HTTP。

## 从 Java 方法提问（0.1.9）

在项目内的 Java 源文件中，将光标放入方法声明或方法体，打开编辑器菜单中的“用 CodePerch 分析此 Java 方法”。输入框列出参数类型和当前版本的行范围，便于辨认同名重载。保存后可在工具窗口继续追问或返回原始行。声明范围来自当前已提交到 PSI 的编辑器文档；方法识别无需搜索项目索引。已有选区时仍从选区入口提问。

### 本地模型宿主

可选的 [LLM CLI 工具箱](clients/llm/README.md) 将项目、问题和请求固定在宿主端，模型只对已分享的证据提出解读。IDE 用户分别确认读取和写回。真实本地模型的验收记录见 verification/results/host/llm-261.json。

## 复查固定发现（0.1.10）

在当前问题中选择“审查发现”，可接受、存疑或复查已引用的版本。填写本机理由后生成新修订，旧发现可在“最近修订”中查看。复查保留原证据与结论类型。导出与 AI 授权使用用户重新填写的公开摘要，审查理由保留在本机。

## 从依赖源码继续追问（0.1.11）

在 CodePerch 窗口选择父问题。在 Java 编辑器中对调用使用“用 CodePerch 查看 Java 方法关系”，打开声明后，选中附加源码 JAR 中的行，在右键菜单选择“在 CodePerch 中追问所选库源码”。核对模块、库、行号和父问题，再填写追问。子问题有自己的来源与证据 ID；在这里固定的发现引用该子问题的选区。窗口的“切换问题”可切回父问题。

重开项目后，选择该追问并点击“返回原始行”。定位需要本项目模块仍绑定同一库、归档内存在唯一的相对路径，而且原始字节与编辑器文本摘要都吻合。库来源描述的是追问时该模块所附加的源码。父问题中的历史 Git 比较有独立的两侧版本。

原有单来源记录继续用文件 schema 1。加入库来源的记录使用 schema 2，JSON 保留父子问题、来源、证据和固定发现的引用。导出时可在预览中选择 Markdown，供读者按问题阅读公开文本、来源行、SHA-256 和发现。原始归档的机器路径及私有评价理由留在本机。

## 未保存的 Java 文档（0.1.12）

从尚未保存的 Java 选区或方法提问时，插件在本机保留捕获时的文档文本，并用 UTF-8 摘要标识这一版。即使工作区文件后来改写，“返回原始行”也会打开独立的只读快照并选中原行。分享的是问题、来源位置与摘要，快照全文仅在本机保留。跨项目导回后，只有目标项目存在同一快照或当前文档摘要吻合时才跳转。

万文件项目的选区性能可用 `-PreviewScenario=selection-performance` 复测。夹具先生成 10,000 个 Java 源文件并等待 IDE 输出 Java 索引完成统计，再热身 6 次、计量 30 次。第一段从快捷键到问题框文字绘出；第二段从确认输入到工具窗口绘出新问题及来源摘要。每次都核对编辑器选区，原始毫秒样本保存在测试结果中。

## 本机 Java 启动回执（0.1.13）

在 CodePerch 窗口切到“本机 Java 运行”，勾选“在本次项目会话中记录本机 Java 启动”，然后用 IDEA 的 Run 或 Debug 启动本机 Java Application 配置。每次启动都有独立的 runId、IDE 执行 ID 和按配置递增的代次。PID、启动和实际观察到的退出时刻仅用于辨认。切换下拉项可以查看先前的启动；关闭项目后记录保留，下一次是否继续记录由用户选择。

当前适配范围是 IDEA 默认本机目标直接启动的 Java 可执行文件。Gradle、容器、远程目标及启动器生成的子 JVM 均未纳入。每份回执只反映该进程的生命周期。配置以摘要标识，参数、环境变量和命令行均未读取或保存。运行列表留在本项目的本机存储中。实现入口依据 JetBrains 的[运行与执行 API](https://plugins.jetbrains.com/docs/intellij/execution.html)。

## 捕获手动选定的 Java 帧（0.1.14）

先在“本机 Java 运行”启用记录，用 IDEA Debug 启动本机 Java Application。在断点处从原生 Debug 窗口选择帧，再使用 **Tools → 用 CodePerch 捕获所选 Java 帧** 或运行面板里的同名按钮。确认后将该帧与 runId、暂停代次、线程、帧序号、类加载器、类对象 ID、方法签名、字节码偏移和可取得的源位置一并保存。

当前字段范围限定为整型的 `affected`、`affectedRows` 和 `rowsAffected`。缺少局部变量表时仍保留方法及位置。插件没有求值表达式、调用 getter 或读取对象正文的入口。用户恢复执行后可在对应运行的“已保存的帧快照”中复核捕获时的内容。该视图只在本机显示；记录的行号来自运行字节码的调试信息，尚未核对源码构建映射。[JDI StackFrame](https://docs.oracle.com/en/java/javase/21/docs/api/jdk.jdi/com/sun/jdi/StackFrame.html)

### 导入运行记录

打开 CodePerch 窗口的“运行记录 / Recordings”，选择本机的 OTLP JSON（resourceSpans）或 JFR 文件。每份文件以类型和 SHA-256 标识。OTLP 只保存 trace/span 父子、时钟、状态、丢失标记及允许的操作和行数；JFR 按文件内的事件类型统计数量和时间范围。界面标出来源 JVM 尚未验证。选择两份 OTLP 中的 trace，可对照首个已观察到的更新行数、操作或状态差异。单文件上限 64 MiB。

自建 order-telemetry 夹具使用两条 H2 内存库连接、OpenTelemetry Java SDK 导出器和 JDK Flight Recorder。运行 `./gradlew :fixtures:order-telemetry:run --args="/tmp/order-example"` 生成 A/B/C 三次尝试及 JFR；使用新的输出目录。加入 `--omit-row-counts` 可复验缺少具体行数时的降级。
