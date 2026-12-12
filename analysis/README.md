# CodePerch 分析插件

在本目录运行 Gradle Wrapper。Java 21 业务代码与夹具独立于仓库根的历史模板。最低目标为 IntelliJ IDEA 2026.1.3，build 261.25134.95。

从磁盘安装 ZIP 后，按 IDEA 的提示重启。首次使用和从 0.1.57 升级时，CodePerch 默认显示简体中文。升级会保留在 0.1.58 中手动选择的语言。要切换英文，在审查窗口选择 **操作 → 界面语言 / Language**，或打开 **Settings → Tools → CodePerch**，选择 **English** 并重启 IDE。这个设置仅作用于 CodePerch。已保存的问题、回复和原始代码使用录入时的文本。[界面语言与验收范围](verification/results/assessment/language-058.md)

在 Java 编辑器选中代码，右键选择 **用 CodePerch 分析**，输入问题。首次打开空窗口也可从 **审查 Java 选区** 找到文件。工具栏的加号发起审查，文件夹导入已有分析。

窄窗选择一条问题后按 Enter 阅读，在正文按 IDEA 的“后退”快捷键回到原列表。宽窗可以拖动分隔条并排查看。点击当前问题的 **修订** 可读旧版本，再点 **返回当前修订**。在正文用 **编辑源代码** 快捷键回到原行。Esc 切回编辑器。[界面和按键实测](verification/results/assessment/workspace-061.md)

0.1.62 打开本机记录时会检查文件摘要和修订所属的审查。如果提示文件不完整或已更改，可以恢复可信的本机副本，选择 **重试**。仅历史受损时仍可阅读完好的当前版本。[离线完整性与恢复](verification/results/assessment/integrity-062.md)

0.1.63 在“运行记录”中增加了 **打开录制中的调用行**。只有一份已核对的订单录制，也能从更新行数、提交或回滚记录进入相应 Java 调用行。[实测与限制](verification/results/assessment/trace-site-063.md)

## 工程与数据流

从 Java 选区或原生 Diff 保存问题后，可在右侧 CodePerch 窗口固定发现，重开项目并返回原行。这个流程可离线使用。0.1.57 还可查看 IDEA 启动的本机 JVM、采集选中暂停帧、导入 OTLP/JFR、比较订单夹具的运行，以及手动查询绑定的训练库。从 Java 方法关系可打开项目内的测试调用点，在 IDEA 中手动运行。勾选“在本次项目会话中记录本机 Java 启动”后，运行详情可显示 IDEA 原生 JUnit 的完成、失败和忽略计数以及进程退出码。自建订单夹具支持在本机控制台确认静态方法实验，并导入该 JVM 的 JFR。在自建 JDK 25 订单 Run 中，用户还可将一次固定方法观察绑定到当前调试连接，断开后自动封存。各项实测范围见[验收记录](verification/STATUS.md)。

固定方法观察用于显式协作的本地订单夹具。在本次单线程内存订单处理中，计数模式的活动窗口吞吐下降和单请求 p95 增幅中位数分别为 13.2%、13.8%，限额明细分别为 11.6%、12.8%。更高频的短方法压力测试有活动窗口超出 5% 吞吐或 10% 延时预算。每个明细窗口最多保存 20 次调用，随后累计省略数。[四轮请求实测](verification/results/method/request-budget-057.md) · [无代理、空代理与空闲观察代理的对照](verification/results/method/idle-062.md)

首次使用时，在 Java 编辑器选中源码行，打开右键菜单选择“用 CodePerch 分析”。阅读正文时再次执行“打开 CodePerch 分析”，焦点保留在原处。[键盘焦点实测](verification/results/assessment/focus-057.md)

在源码审查窗口阅读解释时，选择顶部的复制图标可单独复制一段 Java。有本地原选区时也可选“复制原始代码”。正文随宽度折行，剪贴板保留原始缩进、行尾空格和换行。展开引用或返回原行时，窗口会核对当时记录的源码。若已变化或无法定位，可继续阅读保存的依据，或从“操作 → 最近修订”回看旧问题与回复。[回复阅读与历史实测](verification/results/assessment/replies-056.md)

| 边界 | 输入与处理 | 生命周期与失败行为 |
|---|---|---|
| analysis-core | 项目别名、相对路径、1 起始闭区间、内容基础和 SHA-256；问题、证据和发现有稳定 ID | 内容吻合才允许精确导航。每次修订有独立身份，缺引用或不认识的 schema 要拒绝 |
| idea-plugin | 独立身份 com.github.weilhuang.codeperch.analysis。编辑器保留焦点，用户点引用才导航；窗口跟随 IDE 主题，插件语言默认为简体中文 | 项目服务隔离记录。索引忙时先提供文本；历史 Diff 固定两侧，不跟随活动分支 |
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

万文件项目的选区性能可用 `-PreviewScenario=selection-performance` 复测。夹具先生成 10,000 个 Java 源文件并等待 IDE 输出 Java 索引完成统计，再热身 6 次、计量 30 次。第一段从快捷键到问题框文字绘出；第二段从确认输入到工具窗口绘出新问题及来源摘要。每次都核对编辑器选区，结果保留 30 组毫秒样本、实际 CPU 和内存限额。`referenceLimitsMatch` 要求测量脚本与本次 IDEA 启动日志所指的真实 JVM 均具备 4 vCPU、8 GiB 有效限额。采样前后核对 cgroup 层级、挂载命名空间、CPU 亲和性和 JBR 身份。在此配置上超出延迟预算会使测试失败。

## 本机 Java 启动回执（0.1.13）

在 CodePerch 窗口切到“本机 Java 运行”，勾选“在本次项目会话中记录本机 Java 启动”，然后用 IDEA 的 Run 或 Debug 启动本机 Java Application 配置。每次启动都有独立的 runId、IDE 执行 ID 和按配置递增的代次。PID、启动和实际观察到的退出时刻仅用于辨认。切换下拉项可以查看先前的启动；关闭项目后记录保留，下一次是否继续记录由用户选择。

当前适配范围是 IDEA 默认本机目标直接启动的 Java 可执行文件。Gradle、容器、远程目标及启动器生成的子 JVM 均未纳入。每份回执只反映该进程的生命周期。配置以摘要标识，参数、环境变量和命令行均未读取或保存。运行列表留在本项目的本机存储中。实现入口依据 JetBrains 的[运行与执行 API](https://plugins.jetbrains.com/docs/intellij/execution.html)。

## 捕获手动选定的 Java 帧（0.1.14）

先在“本机 Java 运行”启用记录，用 IDEA Debug 启动本机 Java Application。在断点处从原生 Debug 窗口选择帧，再使用 **Tools → 用 CodePerch 捕获所选 Java 帧** 或运行面板里的同名按钮。确认后将该帧与 runId、暂停代次、线程、帧序号、类加载器、类对象 ID、方法签名、字节码偏移和可取得的源位置一并保存。

当前字段范围限定为整型的 `affected`、`affectedRows` 和 `rowsAffected`。缺少局部变量表时仍保留方法及位置。插件没有求值表达式、调用 getter 或读取对象正文的入口。用户恢复执行后可在对应运行的“已保存的帧快照”中复核捕获时的内容。该视图只在本机显示；记录的行号来自运行字节码的调试信息，尚未核对源码构建映射。[JDI StackFrame](https://docs.oracle.com/en/java/javase/21/docs/api/jdk.jdi/com/sun/jdi/StackFrame.html)

### 在同一个订单 JVM 上断开和重连

本机应用夹具 `demo.ReconnectOrders` 用于核对三种身份。IDEA 每次 Run 都有一个运行 ID 和启动代次。同一 JVM 可以接受多次用户发起的调试连接，每次连接单独编号。暂停 ID、类、线程和加载器的 JDI 编号只在各自的连接中解释。

在“本机 Java 运行”勾选记录，Run 启动夹具，在 `Checkpoint.rows` 的返回行设置断点。从该夹具的 Run 工具栏选择 **More → Attach Debugger**。夹具会打印自己的目录，在其中创建空文件 `order-1` 即可处理第一笔订单。到断点后在 Frames 选中调用方 `review`，从 CodePerch 确认保存。关闭 Debug 页签并选 **Disconnect**，夹具将继续等待下一笔订单。同一 Run 可以再次连接，每次采集都要确认。创建空文件 `finish` 可结束等待。

CodePerch 通过项目中原始 Run 的进程句柄、PID 和操作系统启动时刻核对 IDEA 本机连接。在撤销记录、进程退出或原生会话结束后，旧连接只可回看。缺少匹配身份或当前授权时，采集入口会显示原因。项目重开后可在对应运行下查看历史帧。该连接回执与手动方法实验、观察 Agent 的授权彼此独立。[夹具源码](fixtures/method-experiment/src/main/java/demo/ReconnectOrders.java) · [最低版 IDEA 的 Run 工具栏实现](https://github.com/JetBrains/intellij-community/blob/idea/261.25134.95/java/execution/impl/src/com/intellij/execution/impl/DefaultJavaProgramRunner.java#L370-L457)

### 导入运行记录

打开 CodePerch 窗口的“运行记录 / Recordings”，选择本机的 OTLP JSON（resourceSpans）或 JFR 文件。每份文件以类型和 SHA-256 标识。OTLP 只保存 trace/span 父子、时钟、状态、丢失标记及允许的操作和行数；JFR 按文件内的事件类型统计数量和时间范围。界面标出来源 JVM 尚未验证。选择两份 OTLP 中的 trace，可对照首个已观察到的更新行数、操作或状态差异。单文件上限 64 MiB。

自建 order-telemetry 夹具使用SQLite 文件 orders.sqlite、独立写连接和只读观察连接、OpenTelemetry Java SDK 导出器和 JDK Flight Recorder。运行 `./gradlew :fixtures:order-telemetry:run --args="/tmp/order-example"` 生成 A/B/C 三次尝试及 JFR；使用新的输出目录。加入 `--omit-row-counts` 可复验缺少具体行数时的降级。

在同意采集当前本机 Debug 帧后，插件也会用该帧声明类的完整名称查询同一 JVM 已加载的定义。历史窗口列出类对象标识与加载器标识，标出选中帧的定义。最多展示 20 项，历史记录保留采集时刻。

### 核对自建订单夹具的运行身份

在“本机 Java 运行”页勾选记录本项目的启动，再勾选核对订单夹具的文件回执。由用户通过 IDEA Run 启动本项目模块的 `demo.OrderTelemetry`。夹具结束时，从本次进程的标准输出逐个报告四份文件的摘要。插件只解析指定格式的回执行，核对 IDEA 分配的运行标识、实际 PID 和进程启动时刻、模块输出中的主类摘要以及生产者报告的录制时窗。选择导入文件后，只有字节摘要也吻合才显示来源运行。其他应用、缺回执或不同字节的导入保持独立身份。两个开关在 IDE 重启后需要重新选择。

在“源码审查”选中问题后，进入“运行记录”，对照两条各有唯一夹具运行回执的 trace。如果已观察到行数或路径分歧，可以选择“固定已观察到的差异”。新修订保留问题的源码版本。重新打开项目后，点“查看运行依据”可核对原文件摘要、运行和 span。脱敏导出只保留经过审阅的摘要与允许的观测字段。

原生 Git Diff 会在历史比较标题中列出可核实的提交、暂存区或工作树文档，以及项目内的 Git 根。选中已暂存侧时保存当时的索引文本，即使同一文件随后在磁盘上又有修改。版本 1–3 的记录可继续读取；新记录用版本 4 保存两侧来源。实现依据 IDEA 的 [Git 索引虚拟文件](https://github.com/JetBrains/intellij-community/blob/master/plugins/git4idea/backend/src/index/vfs/GitIndexVirtualFile.kt) 和实际 261 SDK。

Java 方法候选按调用方模块区分附加源码与二进制。模块库显示实际依赖名，SDK 显示已配置的 JDK 身份。仅有 class 时打开原生二进制声明，界面提示原始源码行未知。可用 IDEA 的 Back 回到调用方。

## 从单份录制返回夹具源码

勾选上面的两个选项后，在 IDEA 内运行自建的订单夹具。导入该次生成的 A.json，点击 **打开录制中的调用行**。用方向键选中 markPaid，按 Enter 在编辑器查看调用行。也可从 C.json 的 rollback 查看回滚位置。每次只列出当前 trace 中面板显示的、有行号的调用。没有唯一回执时不提供这个入口。

旧版录制依然可读。重新导入同一原件后，插件才会为旧版记录生成本地核对摘要。原件字节不同会产生独立记录。若源码摘要不同或编辑器存在未保存的改动，插件会提示版本变化并停止定位。

## 从运行对照返回夹具源码

在“运行记录”中选择已核对本机启动回执的两份订单 trace，比较并把观测固定到问题。重开问题后，点“查看运行依据”可核对 A、B 两侧的原始 span。夹具报告了调用位置时，选择 A 或 B 按钮会打开对应版本的 `OrderTelemetry.java`，并选中记录该 span 的调用行。源码摘要与磁盘版本不符时会提示 SOURCE_DRIFT。该位置描述夹具的插桩调用；SQL 执行位置、业务分支和消息投递需要各自的证据。

自建夹具在根 span 上报告实际启动的后代数量。导入缺失批次时，窗口显示已见数和声明数，首个差异保持未知。对未提供计数的外部 trace，缺少一个完整叶节点可能无法辨认。

对已固定的依赖源码行，移除 IDEA 的源码附件后，插件还会检查当前模块所解析制品旁的 sources JAR 和对应版本的本机 Gradle 缓存。只有归档内条目的实际字节、编辑器文本与已保存摘要都吻合时才返回原行。

在本机 Debug 的异常断点处，选中帧并保存快照。历史详情分别显示所选帧和 JDI 异常事件的方法、行与字节码位置。JDI 事件的暂停策略、IDEA 暂停上下文分别列出。只保存异常类型和允许的整数变量，恢复执行后仍可查看快照。

在已登记的本机 Debug 启动中，从原生 Frames 选中 Java 帧并采集。历史快照显示 JDI 采集时报告的方法状态。HotSwap 后仍在执行旧方法的帧保留线程、栈深、类与加载器身份；重新调用后可另存当前方法的快照。旧快照缺少此字段时显示版本未知。用 `-PreviewScenario=frame-hotswap` 复测。[JDI 方法过时状态](https://docs.oracle.com/en/java/javase/21/docs/api/jdk.jdi/com/sun/jdi/Method.html#isObsolete()) · [IDEA 原生 HotSwap](https://support.jetbrains.com/hc/en-us/articles/40251995302034-HotSwap-in-IntelliJ-IDEA)

可用 `-PreviewScenario=selection-index` 和 `-PreviewScenario=selection-index-drift` 复测索引恢复。测试仅在夹具的临时 IDEA 配置中启用内部索引动作，核对编辑器复制内容、声明和问题修订。

原生 Java Diff 问题可用“查看已保存行中的调用”按原侧的文本查找声明。候选项显示当前调用模块和可解析的库版本。该操作只读取保存范围、打开使用者选定的声明。运行 `-PreviewScenario=reviewed-calls` 可复验修改当前重载后返回历史调用的过程。

两个模块共用同一个 sources JAR 时，在库源码行上追问会列出实际挂载该来源的模块。选择后，项目重开和导入均按模块、制品与源码条目摘要定位。取消选择会保留当前问题修订。

使用 `-PreviewScenario=recording-coverage` 可复测订单对照和导入范围。夹具通过 SQLite JDBC 3.54.1.0 创建新的 orders.sqlite 文件，按租户与主键查询。观察连接使用 SQLite URI 的 `mode=ro`。场景另编译一个独立构建并生成只有批次总数的 JFR，验收界面分别保留文件身份和事件计数。

选中带固定发现的问题后，可以展开其引用依据，查看观测范围、完整性、时间和来源版本。用 Tab 与空格可打开依据对应的源码或运行对照。窄窗口中的动作会随键盘焦点滚动。

在 IDEA Debug 的 Frames 列表选定一帧后，打开右键菜单，选择“用 CodePerch 捕获所选 Java 帧”。此入口要求当前项目已登记的本机 Debug 进程，并核对原生会话和帧。明确确认后才保存快照。

## 在测试数据库中核对订单

在 IDEA 打开本目录作为项目根，使用新的夹具输出目录。运行 `./gradlew :fixtures:order-telemetry:run --args="$PWD/build/codeperch-fixture"` 可生成带标记的 SQLite 文件。为保留已有数据，夹具要求 orders.sqlite 尚未存在。

在 Database Tools 新建名为 `CodePerch training` 的 SQLite 数据源，驱动为 Xerial（org.sqlite.JDBC）。URL 使用 `jdbc:sqlite:`、本项目 `build/codeperch-fixture/orders.sqlite` 的完整 file URI 和 `?mode=ro`。回到 CodePerch 的“测试数据库”，点“绑定订单夹具”并核对会话范围。每次查询按 main.orders、training 租户和一个正整数订单号打开独立只读连接。可选列为 state、id。状态是查询时刻的独立观察；应用事务的结果由各自的运行证据表示。[JetBrains SQLite 数据源设置](https://www.jetbrains.com/help/idea/sqlite.html)

固定带更新行数的运行对照后，重开该问题，选“查看运行依据”，再选“查看独立测试行”。窗口保留所选证据和两侧的运行、trace、span 与文件摘要。重新绑定夹具，手工填写订单号后才会读取。查询时刻和状态单独列出。

夹具订单 1001 应为 PAID，1002 为 PENDING，1003 无行。点“在 Database 中打开已绑定数据源”可回到原生 Database 窗口中的对应数据源。查询结果仅在当前面板显示。运行 `-PreviewScenario=fixture-database` 与 `-PreviewScenario=database-unavailable` 可分别验收启用和禁用 Database Tools 的沙箱。

同一夹具重新启动时，文件回执同时匹配真实 PID 和进程启动时刻。旧回执和精确重送不占用本次运行的四个文件名额。已保存的 Java 帧和导入文件分别查看。当前运行详情会列出方法探针及手动实验的可用状态。

## 暂停帧的源码位置（0.1.33）

在本机运行的历史快照中，源码文件名和行号分别显示。调试信息缺失时可查看仍有记录的方法、加载器和字节码偏移。异常事件保留自己的位置。[JDI Location](https://docs.oracle.com/en/java/javase/21/docs/api/jdk.jdi/com/sun/jdi/Location.html)

## JDK 25 方法录制（0.1.34）

在“录制文件”中选择 JFR 原件。对于文件中完整符号为 `demo.ReceiptPolicy.shouldRecord(I)Z` 的 JDK 方法事件，可分别查看 `jdk.MethodTrace` 记录条数和 `jdk.MethodTiming` 最近一次调用计数、时刻及快照份数。类标识和加载器标识限于当前文件。计时快照可能反复上报相同计数。记录其余方法的参数、返回值和栈均不进入这份方法摘要。

`CODEPERCH_JFR25_HOME` 指向 JDK 25 时，可用 `./gradlew :verification:isolatedIdeTest -PreviewScenario=method-recording` 复测。命令沿用前述 `ideaHome` 配置。夹具在自己的 JVM 内开启和结束录制，IDE 读取用户选中的文件。[OpenJDK 计时事件实现](https://github.com/openjdk/jdk25u/blob/master/src/jdk.jfr/share/classes/jdk/jfr/internal/tracing/TimedClass.java)

## Spring/MyBatis 订单事务（0.1.35）

运行 `./gradlew :fixtures:order-transactions:run --args="/tmp/new-orders-run"`，参数是尚未存在的目录。在 CodePerch 的“录制文件”中导入生成的 `transactions.jfr`。每笔事务分别列出 Mapper 的更新行数、应用连接内读、独立只读连接在完成前后的观察，以及 Spring `afterCompletion` 回调和时刻。事务标识和业务键范围仅在该文件内可比。再次运行时换一个新目录，加上 `--omit-completion` 可以检查回调缺失的情况。

夹具采用 Spring Framework 7.0.11、MyBatis 3.5.19、MyBatis-Spring 4.1.0 和 SQLite JDBC 3.54.1.0。一次执行复用同一物理写连接，实际隔离级别为 SERIALIZABLE。观察使用单独的只读连接。投影保留最多 20 个事务，每个事务 16 步，范围冲突、回调重复和超限分别显示。通过 `./gradlew :verification:isolatedIdeTest -PreviewScenario=transaction-recording` 可在已配置的 IDEA 中复测。[MyBatis-Spring 事务管理](https://mybatis.org/spring/transactions.html)

0.1.36 也可读取订单夹具的连接池借用事件。在“录制文件”内，每笔事务分别显示文件内的物理连接和本次借用标识。两个并发请求可使用相同业务键；归还后再次借出同一物理连接会产生新的借用标识。同一事务的借用依据冲突时，面板会显示原因。

`./gradlew :verification:isolatedIdeTest -PreviewScenario=pooled-recording` 启动实际 MyBatis `PooledDataSource`，在两个 Spring 事务都开始后才允许更新相同的订单。第三笔事务操作另一个租户的同号订单并回滚。夹具另行核对 SQLite WAL 读事务与新快照的可见值。[MyBatis 连接池接口](https://mybatis.org/mybatis-3/apidocs/org/apache/ibatis/datasource/pooled/PooledDataSource.html)

## 异步任务的 OTLP 链接（0.1.37）

在“录制文件”选择一份 OTLP JSON，再选择 trace。每个 span 可以列出至多 16 个不同的标准 Link 目标。点击“打开链接的 span”会定位并选中同一文件中的目标，跨 trace 时也保留两端的标识。目标批次缺失时显示缺项；父 span 字段和显式 Link 分别展示。Link 的自由文本属性、tracestate 和原始队列载荷不进入投影。

`./gradlew :verification:isolatedIdeTest -PreviewScenario=async-links` 使用正式 OpenTelemetry Java SDK 和单线程执行器，核对实际返回的 Future、排队、工作执行及完成记录。旧文件摘要可继续离线阅读，重选同一份原件后才补读 Link。[OpenTelemetry Link 定义](https://opentelemetry.io/docs/specs/otel/trace/api/#link)

## 批处理与自动提交（0.1.38）

在“录制文件”导入订单夹具的 JFR，批内序号连接同一次 MyBatis flush 的入队顺序和 JDBC 驱动结果。入队时影响行数未知；驱动返回的成功但行数未知、执行失败分别显示。应用连接在 flush 前后的值、独立只读连接在提交前后的值各自带观察时刻。[MyBatis 批执行器](https://mybatis.org/mybatis-3/xref/org/apache/ibatis/executor/BatchExecutor.html) · [JDBC 批结果](https://docs.oracle.com/en/java/javase/21/docs/api/java.sql/java/sql/Statement.html#executeBatch())

`./gradlew :verification:isolatedIdeTest -PreviewScenario=boundary-recording` 同时验证独立的自动提交语句。只有同一文件、同一夹具事务内唯一且先后可分辨的开启自动提交及更新返回记录，才能显示该方式的完成证据。移除模式记录后，仍可查看 JDBC 实际返回的行数和另一个连接的读值。[JDBC 自动提交语义](https://docs.oracle.com/en/java/javase/21/docs/api/java.sql/java/sql/Connection.html#setAutoCommit(boolean))

## PostgreSQL 备库可见性（0.1.39）

在“录制文件”打开夹具的 JFR，可查看主库提交后的 WAL 采样、备库接收及回放位置、独立查询时刻和订单状态。只有两端的文件内集群及时间线标识匹配、位置完整，才能比较回放进度。提交后采样取自独立语句。主库实际更新行数和备库读值各有来源。[PostgreSQL 热备](https://www.postgresql.org/docs/17/hot-standby.html) · [WAL 位置和回放控制](https://www.postgresql.org/docs/17/functions-admin.html#FUNCTIONS-RECOVERY-CONTROL)

设置 `CODEPERCH_PG_BIN` 为官方 PostgreSQL 17 安装的 bin 目录，再运行 `./gradlew :verification:isolatedIdeTest -PreviewScenario=replica-recording`。测试在随机私有目录初始化主库、从真实基础备份启动物理备库，只通过 Unix 套接字连接。结束时关闭两端并清理临时数据库。插件只读取操作者选择的 JFR。

## 异步提交到工作入口（0.1.40）

自建夹具在调用执行器前和任务代码入口分别采样本 JVM 的相对单调时钟。打开工作 span 后，明确指向排队 span 的 Link、同一时钟标识、相同编译输入摘要及有序采样齐备时，面板才给出两个采样点之间的纳秒差。这个区间包含提交调用本身。原始 OTLP 的起止时间继续按各自的 span 展示。[Java 单调时钟](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/lang/System.html#nanoTime())

点击“打开链接的 span”，再点“打开提交采样的源码行”。IDE 会核验当前项目中 AsyncOrders.java 的编译输入摘要，再选中实际记录的那一行。相同路径的源码发生变化时会提示漂移。可用 `./gradlew :verification:isolatedIdeTest -PreviewScenario=async-timing` 复测。

## 同一行的条件与 JFR 指令位置（0.1.41）

在“录制文件”打开分支夹具的 JFR，面板会并列显示 JVM 记录的类、加载器、方法描述符、源码行和字节码偏移。这里支持一个经 `javap -c -l -s` 核对的固定订单夹具版本。第 5 行的两个条件有三个可区分的后继调用；第 9 行的两个失败路径汇入同一条指令，只能定位到方法。“打开已定位的条件”先校验当前项目的编译源摘要，再选中具体条件文本。[JFR 栈帧](https://docs.oracle.com/en/java/javase/21/docs/api/jdk.jfr/jdk/jfr/consumer/RecordedFrame.html)

`./gradlew :verification:isolatedIdeTest -PreviewScenario=branch-recording` 用 JDK 21 编译和运行原版、无行号表及重编译夹具，另用关闭重定义事件的录制检验覆盖缺失。精确定位要求原件中有该类初始定义、重定义和数据丢失监测的开启记录，且类与源摘要均匹配。受测范围限于独立夹具的初始类定义。

### 从 Java 方法打开项目测试

在 Java 编辑器使用“用 CodePerch 查看 Java 方法关系”。直接调用来自项目测试源目录，且 IDEA 的测试框架识别了外层方法时，列表显示“测试调用点”。选中后到达实际调用行，可用 IDEA 的“运行上下文配置”手动运行这个测试。普通辅助方法仍显示“调用点”。运行结果由 IDEA 的 Run 窗口展示，固定夹具的结构化实验见下文。[JetBrains 测试运行说明](https://www.jetbrains.com/help/idea/performing-tests.html) · [最低版测试方法识别接口](https://github.com/JetBrains/intellij-community/blob/idea/261.25134.95/java/java-psi-api/src/com/intellij/codeInsight/TestFrameworks.java)

### 查看本机 JUnit 运行结果

在“本机 Java 运行”勾选记录后，从 IDEA 原生 JUnit 配置启动 Run。CodePerch 按 IDEA 执行编号和实际 Java 进程核对测试树，显示完成、失败、忽略三个计数、观察时刻和进程退出码。同一配置的每次启动单独保存，重新打开项目后仍可阅读。测试名称、异常内容和控制台输出留在原生测试窗口。[最低版测试运行事件](https://github.com/JetBrains/intellij-community/blob/idea/261.25134.95/platform/smRunner/src/com/intellij/execution/testframework/sm/runner/SMTRunnerEventsListener.java)

可用 `./gradlew :verification:isolatedIdeTest -PreviewScenario=test-run-results` 复核同一参数化测试连续运行两次及项目重开。

### 在本机夹具预览并确认方法实验

在 IDEA 打开 `analysis` Gradle 工程，为 `fixtures:method-experiment` 模块创建本机 Java Application 运行配置，主类选 `demo.ReceiptExperiment`，JDK 选 21。运行配置的工作目录选项目根目录。在“本机 Java 运行”勾选记录启动和核对文件回执。

从 `ReceiptPolicy.shouldRecord(int)` 打开 Java 方法关系，选择“夹具实验调用点”。用 IDEA Run 启动夹具并在控制台输入 0、1 或 2。预览列出当前 PID、静态方法签名、夹具行数和本次编号。输入 `run 1` 确认第 1 次调用并分享布尔返回值。`private 1` 只分享开始事件，`cancel 1` 取消预览。每次确认只消费自己的编号，确认期限为 60 秒。

输入 `finish` 后，在“录制文件”中手选项目 `build/codeperch-fixture/manual-*.jfr`。面板逐次显示已观察的返回、取消、过期及缺少结果的状态。文件回执与 IDEA 启动的 JVM 匹配时会标明进程来源。一次控制台会话最多预览 8 次。可用 `./gradlew :verification:isolatedIdeTest -PreviewScenario=manual-experiment` 在独立 IDEA 中复测。

确认后，夹具最多等 2 秒取得结果。等待超时时，录制显示“等待结果超时 · 结果未知”。该调用可以继续执行，期间新的确认会得到“上次调用仍在执行”。在行数提示处输入 `status` 可查看是否已能发起下一项。重新输入已用编号不会再调用方法。抛出异常时仅分享 `IllegalStateException`、`IllegalArgumentException` 或“其他异常”分类。控制台中选择 `private` 的调用仅分享开始事件。[JDK 有时限的结果等待](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/util/concurrent/Future.html#get(long,java.util.concurrent.TimeUnit))

调试这个夹具时，可以在 `ReceiptPolicy.shouldRecord` 上设置只暂停当前线程的行断点。确认调用后，可在原生 Debugger 里选中该帧并用 CodePerch 保存现场。若停留超过 2 秒，控制台会报告等待超时。用 IDEA 的 Resume 恢复同一次调用；录制保留当时观察到的“结果未知”。[IDEA 断点暂停范围](https://www.jetbrains.com/help/idea/using-breakpoints.html)

如需在同一个进程里重新核对来源，在行数提示处输入 `save`。夹具保存一份 JFR，随后只接受 `receipt` 重发该文件回执和 `finish` 退出。在“本机 Java 运行”重新勾选“核对订单夹具文件回执”后输入 `receipt`，再手选原 JFR 导入。每次授权单独接收完整的回执行。可用 `-PreviewScenario=paused-experiment` 复测原生断点、撤销和重新授权。

### 比较同名重载和 Spring Bean

在同一夹具模块中把 Application 主类选为 `demo.ReceiptRoutes`。从 `ReceiptVariants.shouldRecord(long)` 的 Java 方法关系可进入已有实例的真实调用行。用 IDEA Run 启动后，每条命令先预览本次 JVM、签名、行数和调用入口，再按当前编号确认。

| 控制台输入 | 实际入口 |
|---|---|
| `static 0` | 调用静态 `shouldRecord(int)` |
| `bean 1` | 通过 Spring 容器里的 `receiptRule` 代理，调用 `shouldRecord(Integer)` |
| `long 2` | 通过当前夹具已有的对象，调用 `shouldRecord(long)` |
| `order 2` | 通过订单入口将同一订单的重复回执归并为一行，再交给 Spring Bean |
| `direct 2` | 直接在同一对象上将两行交给 `shouldRecord(Integer)` |

目标方法计算布尔值，代理在夹具内存中记录调用次数。订单入口和直接计算共享同一个目标对象。用 `finish` 保存，再手选该 JFR，可按尝试编号并列核对输入、签名、调用入口和返回值。这个自建夹具的五个入口都在编译时确定。可用 `-PreviewScenario=route-experiment` 复测。[Spring 7.0 的编程式代理](https://docs.spring.io/spring-framework/reference/7.0/core/aop-api/prog.html)

### 在本机订单夹具中观察方法

在 `analysis` 目录执行 `./gradlew :fixtures:method-experiment:receiptWatchAgent`。用 IDEA 为该模块创建本机 Application，主类选 `demo.ReceiptWatch`，目标 JDK 选 25，工作目录选项目根。在 VM options 中填写 `-javaagent:` 加上 `fixtures/method-experiment/build/libs/*-watch-agent.jar` 对应的完整文件名。CI 也单独提供 `codeperch-order-watch-agent` 工件。Agent 由这个运行配置显式加载。

在“本机 Java 运行”勾选记录启动和核对文件回执。从 IDEA Run 启动后，控制台接受下列操作。

| 输入 | 夹具的实际行为 |
|---|---|
| `status` | 核对启动 Agent、JDK 能力和当前窗口 |
| `start` | 为固定的 `demo.ReceiptPolicy.shouldRecord(int)` 启用 30 秒的 JDK 方法计数。重复输入保留已有窗口 |
| `orders` | 运行三笔自建订单，输入行数依次为 0、1、2 |
| `trace` | 开启 `demo.ReceiptWatch.review(I)Z` 的 30 秒逐次窗口，最多保留 20 次调用明细 |
| `prepare-link` | 为本次本机 Run 准备连接许可，保留 PID、启动时间及夹具类摘要 |
| `linked <窗口编号>` | 使用用户从“本机 Java 运行”复制的一次性命令，开启随该调试连接结束的逐次窗口 |
| `call-batch` | 执行一批含递归、正常返回和预期业务异常的固定订单 |
| `hold`、`release` | 在另一个线程开始并放行一笔固定订单，可跨过停止点核对退出归属 |
| `receipt` | 重发最近一次已保存文件的回执 |
| `stop` | 停止并保存当前窗口 |
| `finish` | 保存仍在进行的窗口并退出 |

窗口由 JFR 的时限自动停止，下一次控制台操作会保存已到期的录制。每次启动最多保存四个窗口。在“录制文件”手选项目下的 `build/codeperch-fixture/watch-*.jfr`，核对 JVM、文件摘要、类与加载器编号、最近一次实际计数。定期返回的多份累计快照保留最新数值。读到零次也会显示零。

计数模式使用 JDK 的 `jdk.MethodTiming`。单个窗口的文件预算为 4 MiB。保存前核对全部数据事件的类型和方法签名。缺少启动 Agent、运行时缺少事件、出现同名类歧义或录制与另一采集重叠时，控制台说明状态，订单仍可继续。使用 `CODEPERCH_JFR25_HOME` 指定测试 JDK 25，再用 `-PreviewScenario=watch-window` 执行原生 IDEA 复测。[OpenJDK 方法计数设计](https://openjdk.org/jeps/520) · [JFR 录制时限和文件大小](https://docs.oracle.com/en/java/javase/25/docs/api/jdk.jfr/jdk/jfr/Recording.html)


逐次模式使用自建夹具内的固定源码探针和单独的启动 Agent。执行 `trace`、`call-batch` 和 `stop` 后，在“录制文件”选取 `build/codeperch-fixture/calls-*.jfr`。窗口显示调用与父调用编号、线程、进入和退出的序号、相对窗口起点的单调时钟读数，以及正常返回或异常退出。停止时仍在运行的调用显示“未观察到退出”。到期前从未进入显示空窗口。达到 20 次明细预算后只累计省略的入口数。文件仅记录这些边界元数据。类和加载器编号限于本文件，HotSwap 类代次显示未知。[JFR 自定义事件](https://docs.oracle.com/en/java/javase/25/docs/api/jdk.jfr/jdk/jfr/Event.html) · [JFR 类身份](https://docs.oracle.com/en/java/javase/25/docs/api/jdk.jfr/jdk/jfr/consumer/RecordedClass.html)

导入时按窗口及产生序号配对。相同回执、相同文件和相同序号的相同边界可重送。缺序、相互矛盾的退出、签名或加载器变化会把窗口标为不完整。为核对断开与重连，从该夹具的原生 Run 窗口连接调试器，在 Debug 页签选择 Disconnect 后重新连接仍在运行的夹具。用 `CODEPERCH_JFR25_HOME=/path/to/jdk25 ./gradlew -PideaHome=/path/to/idea -PreviewScenario=method-calls :verification:isolatedIdeTest` 在独立 Linux 沙箱从磁盘安装 ZIP 并复测。

在 Linux 的自建订单项目中，执行 `prepare-link` 后，从原生 Run 窗口为同一个本机 JVM 连接调试器。在“本机 Java 运行”选中这次 Run，点击“复制连接观察命令”，将命令粘贴到原运行控制台。现在可以输入 `hold` 和 `call-batch`，再从 Debug 窗口点击 Disconnect。夹具自动封存绑定的窗口，随后输入 `release` 可以放行原订单。再次连接后可手动申请新窗口。独立开启的 `trace` 和 `start` 由原 Run 管理，可继续采集至手动停止或到期。

连接许可依赖本机支持 POSIX 文件锁的文件系统、IDE 与该夹具共享的私有临时目录，以及可核实的构建、进程和调试会话。缺少任一项，界面会显示许可不可用。打开“录制文件”导入本次 JFR，可以核对窗口、原连接及封存原因。用 `-PreviewScenario=linked-window` 重跑本机验收。[JetBrains 本机文件路由](https://github.com/JetBrains/intellij-community/blob/master/platform/core-nio-fs/src/com/intellij/platform/core/nio/fs/MultiRoutingFileSystemProvider.java) · [Java 文件锁语义](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/nio/channels/FileLock.html)

### 复测目标 JVM 的四组预算

0.1.53 的 `:fixtures:method-experiment:measureOrderCosts` 可单独测量开窗、订单处理、停止、校验保存和关闭各阶段。显式停止计数窗口时保存 JDK 的末次累计值，独立明细窗口满 20 条后分别累计保留与省略数。[热点与逐窗数据](verification/results/method/order-hotspots.md)

在 `analysis` 目录设置 `CODEPERCH_JFR25_HOME` 为测试 JDK 25，执行 `./gradlew -PbudgetProfile=smoke :fixtures:method-experiment:measureOrderBudget`。快速检查依次启动四个独立 JVM，分别是无 Agent、空闲启动 Agent、JDK 方法计数和最多 20 次明细的源码观察。每批按顺序重复调用 `review(0)`、`review(1)`、`review(2)`。第三种输入会递归调用 `review(1)`。每批 144 笔外层订单有 96 笔被接受，产生 192 次方法入口。各组使用同一组类文件和 256 MiB 固定堆。

`-PbudgetProfile=full` 运行三轮，每组预热 120 秒、计量 300 秒。各轮轮换执行顺序。每次 JVM 启动先使用一个预热窗口，再在计量第 30、150 和 240 秒各安排一个 25 秒窗口。空闲组和无 Agent 组在相同时点运行同样的负载。遇到超预算，可用 `-PbudgetProfile=brief` 在相同负载和时长下复验三个 5 秒窗口。

结果保存在 `fixtures/method-experiment/build/reports/order-budget` 的独立目录中。每组都保存预热丢弃批数、启动时间、实际进程限额、分配量、峰值驻留内存、吞吐、每批耗时分布和 p95/p99。整段运行与三个计划窗口各有统计，计划窗口吞吐包含启动和保存录制的耗时。计数和明细组另存真实 JFR，详细组逐窗核对保留和省略的入口总数。快速检查只验证测量流程。 业务线程和全 JVM 的堆分配量采用 JDK 独立估算的累计读数之差。[JDK 分配量读数](https://docs.oracle.com/en/java/javase/25/docs/api/jdk.management/com/sun/management/ThreadMXBean.html)

启动时间从创建目标 JVM 到测试 main 输出 READY，覆盖预置 Agent 的初始化。每个目标进程都有独立的 CPU 和内存限额记录。[四组实测预算、启动时间与延时分布](verification/results/method/order-budget.md)

同一目录下运行 `./gradlew -PbudgetProfile=smoke :fixtures:method-experiment:measureRequestBudget` 可重放请求体并核对 JSON 响应。`-PbudgetProfile=full` 依次完成四轮四模式，使用 `-PrequestCycles=93377` 可重放此次正式测量的相同请求量。报告及实际 JFR 在 `fixtures/method-experiment/build/reports/request-budget`。[单请求与窗口计时口径](verification/results/method/request-budget-057.md)

### 调试器重连期间的方法实验

复测场景为 `reconnect-experiment`。用户在固定订单夹具中确认一次调用，观察超时后断开并重新连接原生调试器。等待期间的重复输入和繁忙请求没有增加方法体计数。手动放行原调用、取消另一个预览后，用户再次确认才执行第二次。两次连接、10 条 JFR 阶段事件、方法体日志和重开结果分别核对。[最低版与较新版验收记录](verification/results/method/experiment-reconnect-ci-a708578.json)

### 与测试覆盖率 Agent 一起运行

复测场景为 `coverage-window`、`coverage-window-duplicate`。Gradle 只为这两个场景解析 JaCoCo 0.8.14 的启动 Agent 和命令行工具。覆盖范围固定为自建的 ReceiptWatch 和 ReceiptPolicy，退出时写本机文件。测试从原生 Run 的实际进程核对启动参数，使用官方 CLI 将覆盖记录与两份 class 文件配对，并单独核对三个 CodePerch 观察窗口及重开记录。CodePerch 仍将录制中无法证明的类代次显示为未知。[JaCoCo 文件模式](https://www.jacoco.org/jacoco/trunk/doc/agent.html) · [两版 IDEA 的实测记录](verification/results/method/coverage-ci-b79d483.json)

固定订单 Debug 中可在控制台输入 `trace-reload`，在已有 30 秒逐次窗口内核对一次协作类重载。录制页仅在同一 JFR 中的 JDK 重定义、类与加载器、调用前后的方法体标记均匹配时显示探针代次。手动重载由 IDEA 完成。旧文件的代次继续显示未知。
