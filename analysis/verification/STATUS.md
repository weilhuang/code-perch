# 验收记录

下表按用例登记。一次通过只适用于明确列出的入口与反例。构建平台与安装记录见 results/M0；实际导出的 JSON 位于 examples。最低版和较新版的窗口安装分别使用干净的 Linux 配置。

M0 已通过。M1a 的静态审查、M1b 的本地 JVM 和三次运行对照均有实际 IDEA 验收记录。M1a 的 4 vCPU、8 GiB 参考配置仍待复测。M2 已验证自建 SQLite 的独立只读查询和 JDK 25 的文件内方法计数。M3 已验证订单夹具的事务完成、连接池借用、批处理、自动提交、物理备库回放及显式异步链接。已在固定编译的 Java 夹具中核对同行条件和共享指令。自建夹具的固定静态方法、Spring Bean 和已有实例实验已通过双版本实测。固定静态实验还核对了原生线程断点、恢复、文件回执重新授权和原件重送。自建 JDK 25 夹具还核对了固定方法的入口、正常与异常退出、停止时仍未退出的调用，以及同一 JVM 调试器重连后的独立窗口。固定方法实验的超时、重连和显式再确认已在两版 IDEA 复核。固定探针已在两版 IDEA 通过原生 HotSwap 验证。原生数据库行写入者仍待验。

0.1.61 的[源码审查工作区](results/assessment/workspace-061.md)记录了双问题切换、只读修订、键盘返回、加载和失败重试。已用同一 CI 包复核 261 和 263，并在 261 实际从 0.1.60 升级。

0.1.62 增加了[离线修订完整性检查](results/assessment/integrity-062.md)和[固定订单 JVM 三组短测](results/method/idle-062.md)。本次未重新判定活动录制预算。

0.1.63 的[单条追踪与 Java 调用行](results/assessment/trace-site-063.md)补充了 T09/T10。从已核对的单次运行进入更新、提交和回滚行。覆盖本地副本校验、原件恢复和源码漂移，不把调用行解释为事务完成或写入归属。

| 用例与需求 | 已核对的结果 | 后续范围 |
|---|---|---|
| T01 · CP-01/02/16 | MCP 关闭时从 Java 选区与重载发起，导航声明、调用、实现并返回。索引中保留选区和焦点，源码变化时拒绝补全。[索引原包](results/navigation/ci-b8a0f37.json) | 已覆盖 M1a 的这些入口 |
| T02 · CP-02/05 | 从历史 Diff 找到正确的 int 调用，进入依赖源码追问、固定、存疑、复查，查看旧修订并返回主问题。[保存版本调用](results/navigation/ci-1be6673.json) | 服务端拒绝错误证据引用及类型另见核心测试 |
| T03 · CP-01/03 | 原生提交区间、分支、两父、根、删除、重命名、双仓同路径、暂存及未保存内容均核对 OID 或快照摘要。缺私有副本时报告缺失。[提交与分支](results/comparison/branch-and-interval-ci-dcbf1e6.json) · [两父与未保存侧](results/comparison/parents-and-document-ci-c23d1d2.json) | 已覆盖 M1a 的比较来源 |
| T04 · CP-02/04 | 不同模块版本、共享 sources JAR 的显式所有者、同目录及 Gradle 缓存恢复、漂移、仅二进制、JDK 源缺失、多版本 JAR 均完成对应实测。[共享库导回](results/library/ci-b46c06f.json) · [多版本 JAR](results/library/mr-ci-3c75a45.json) | 精确行受所选模块与源码摘要约束 |
| T05 · CP-01/06 | 两个原生客户端同时领取或提交，只有一个写入修订。同键异载荷、修订冲突和授权到期有拒绝结果。独立 JVM 验证原子替换前后恢复。[并发实测](results/leases/contention-local-261.json) | 崩溃注入使用独立测试 JVM |
| T06 · CP-07/17 | 两个干净 IDEA 从发行 ZIP 打开窗口。脱敏 JSON、Markdown、换目录绑定源码和库、拒绝无效导入及冲突均有用例。[0.1.32 重开与异目录导入](results/selection/roundtrip-263-ci-6eaf41e.json) · [0.1.32 的两版原包安装](results/runs/ci-6eaf41e.json) | 私有历史 Diff 字节不随导出转移 |
| T07 · CP-08/11 | IDEA 同时运行和调试本机夹具，按启动代次、进程和 JVM 区分。五种目标 JDK 均核对 JDI 与两份同名类定义。重启后按进程与启动时刻隔离旧回执，重复输出不占用四个有效文件名额。同一线程先后在两个加载器的同名方法处暂停，保存了不同的 JDI 类和加载器标识。[原包跨进程重送](results/runs/ci-6eaf41e.json) · [两次暂停的加载器身份](results/frames/two-loaders-ci-6eaf41e.json)。同一个订单 JVM 在两次原生调试连接下保留同一运行 ID。重启 JVM 后产生新代次。[双版本连接与进程回执](results/frames/reconnect-local.json) | M2 探针的类代次及事件归属 |
| T08 · CP-09 | 从原生 Frames 选择 int 和 long 重载，分别核对 13 和 41。变量过滤、无变量表、恢复后失效、历史重开、异常位置及两种暂停上下文有实测。[int 原包](results/frames/ci-4f1ab1c.json) · [261 long 重载](results/frames/long-overload-local-261.json) · [263 原包选帧与重开](results/frames/overload-263-ci-6eaf41e.json) · [异常现场](results/frames/exception-local-261.json) · [源码位置缺项与暂停超时](results/frames/partial-location-local-261.json) · [0.1.33 原包](results/frames/ci-95cbc81.json)。0.1.49 在两版 IDEA 重载方法体，原栈上的旧帧和下次调用的当前帧均已重开核对。[本地构建实测](results/frames/hotswap-local.json) · [双版本从磁盘安装 CI 原包并复验](results/frames/hotswap-ci-2fba1e8.json)。0.1.50 在两次连接中选取同一调用方，分别读到 1、0 行。撤销观察后再启用，原连接的采集被拒绝。重开可按运行和连接回看。[本地构建实测](results/frames/reconnect-local.json) · [两版从磁盘安装 CI 原包并重开核对](results/frames/reconnect-ci-b1d8d23.json) | 其他事件和探针传输需独立证据 |
| T09 · CP-08/10 | 导入真 OTLP/JFR，核对父子、重复导入、身份未知、不同构建、丢失批次和仅有聚合的录制。[不同构建与聚合 JFR](results/recordings/sqlite-and-foreign-ci-1be6673.json) · [JDK 25 方法录制与双版本原包安装](results/recordings/ci-b80c1a8.json) | 缺少完整性计数时，消失的末端 span 可能无从辨认 |
| T10 · CP-05/10/14 | SQLite 的 A/B/C 行数为 1/0/1，C 回滚。界面比较 A/B 的行数与 A/C 的路径，能从已核验的夹具 span 返回编译输入中的调用行。[SQLite 与回滚](results/recordings/sqlite-and-foreign-ci-1be6673.json) · [更新所属源码行](results/recordings/fixture-site-local-261.json) · [重开对照后的提交与回滚行](results/recordings/transaction-sites-ci-6eaf41e.json) | M3 事务及写入者关联 |
| T11 · CP-11 | 自建 JDK 25 夹具的可选启动 Agent 已在最低版 IDEA 原生 Run 验证。手停、30 秒到期、空窗口的实测计数分别为 6、3、0。重开后移除启动 Agent，业务照常执行，未生成录制。[冻结时的构建与实机记录](results/method/watch-local.json)。0.1.51 在自建 `ReceiptWatch.review(I)Z` 的源码边界记录递归、两个线程及正常和异常退出。停止时未观察到退出的旧调用不会归入重连后的新窗口。空窗口到期、前 20 次明细及额外 16 次入口、回执重送和重开均有实测。[发行 ZIP 与原生窗口](results/method/calls-local.json) · [两版 IDEA 从磁盘安装 CI 原包并重开复核](results/method/calls-ci-0a7659c.json)。0.1.52 在原 Run 手动授权与连接绑定的窗口，断开自动封存。独立窗口跨断连继续，一次性旧许可在重连后被拒。见[三窗口与原生连接记录](results/method/linked-local.json) · [两版 IDEA 复验 CI 原包与启动 Agent](results/method/linked-ci-6b1759a.json)。 两版还与文件模式的 JaCoCo 共同运行，较新版预置两次同一 CodePerch Agent。两份覆盖报告核对固定方法的实际命中，三个观察窗口分别保持 5、8、4 次调用。[双 Agent 与重复预置实测](results/method/coverage-ci-b79d483.json)。 | 固定源码探针与系统加载器已核对[一次 HotSwap 前后的调用和旧录制重开](results/method/probe-reload-054.md)。[0.1.55 两版 CI 原包复验](results/method/probe-reload-ci-055.json)。其他方法、加载器及多次重定义的归属待验 |
| T12 · CP-12 | 从 PSI 调用进入识别出的 JUnit 测试，用 IDEA 手动运行 0、1、2 三组输入。0.1.43 按两次启动分别保留运行器计数，重开后仍能读到前次失败。[0.1.42 测试调用点和跨目录导回](results/method/ci-44fa279.json) · [0.1.43 双版本 CI 原包](results/method/ci-b0bb8b9.json)。0.1.44 在同一测试 JVM 确认两个布尔返回，验证只共享开始、取消及确认过期。独立调用计数重开后仍为三次。[0.1.44 原包的固定夹具](results/method/ci-1d7edf9.json)。0.1.45 在本机 JVM 中延迟一次已开始的调用，核对响应超时、拒绝重叠调用、放行后继续执行、实际异常和重开计数。[双版本 CI 原包的两秒观察窗口](results/method/ci-317c094.json)。0.1.46 在两个 IDEA 中从 long 重载进入调用行，原生 Run 确认 int、long、Integer 三个签名。相同输入 2 经订单归并返回 true，直接在同一对象计算返回 false。重开后仍为六次方法体调用。[双版本本地发行包与运行证据](results/method/routes-local.json)。0.1.47 在原生线程断点读取了 `affectedRows=1`，暂停期间超时及重叠请求均未增加调用次数。F9 恢复后，跨两次授权的回执片段保持未绑定，完整重送才绑定原 JFR。重开后仍只执行了一次。[断点与回执重送实测](results/method/pause-local.json)。0.1.52 在同一订单 Run 的两次原生调试连接间保留了超时结果。重连、重复输入、忙时请求和取消后，方法体计数保持 1。用户确认后续一笔后计数为 2，重开后仍一致。[两个 IDEA 的 JFR、方法体计数与重开](results/method/experiment-reconnect-ci-a708578.json) | 实测范围为自建夹具中的固定方法、单个 Run 和本地回执 |
| T13 · CP-13/15/17 | 在 261 从绑定的 SQLite 读取指定租户、主键和允许列。核对无行、权限、锁超时、恢复、禁用 Database Tools；原生窗口选中同一自建数据源。[CI 原包安装与只读查询](results/database/ci-d5ff16a.json) · [CI 原包从已存证据手动查行](results/database/ci-c32e401.json) | 261 从原生 Database 树打开 orders 后显示 Ultimate 订阅页。263 现有沙箱未加载 Database Tools，原生菜单无 Database 入口，CodePerch 显示不可用。两版均未验到原生行选择与写入者反查。[261 数据编辑器](results/database/native-editor-261.json) · [263 现有沙箱与只读夹具](results/database/native-editor-263.json) |
| T14 · CP-13/14/15/18 | Spring/MyBatis 在同一物理连接上运行 A/B/C 三个事务。录制中分别保留三次 Mapper 回读行数、应用内读、独立连接前后读和真实完成回调。省略回调时均显示证据缺失。[Spring 事务与双版本原包安装](results/recordings/ci-bc1e5bf.json) | 两笔同键请求在写前同步，连接池复用以不同借用标识区分。[连接池 CI 原包](results/recordings/ci-024f5b0.json)。[批处理与自动提交 CI 原包](results/recordings/ci-ac47ce4.json)已核对两个批内结果及缺少模式的反例。[PostgreSQL 物理备库 CI 原包](results/recordings/ci-3113b51.json)已核对接收与回放位置；原生行写入者待验 |
| T15 · CP-11/16 | 4 vCPU、16 GiB 云机，10,001 个 Java 文件索引完成，6 次预热及 30 次真实像素测量，0.1.32 原包选区反馈 p95 为 149.79 ms，首屏上下文 p95 为 265.46 ms。实测 cgroup 内存为 16 GiB。[30 次测量与实际限额](results/document/ci-6eaf41e.json)。0.1.52 在最低版实测 10,001 个已索引 Java 文件，6 次预热、30 次采样，选区和首屏 p95 分别为 161.88 ms 和 118.90 ms。测量脚本和真实 IDEA JVM 各为 4 vCPU、16 GiB。[30 次样本及两进程限额](results/method/resources-static-local.json)。另在从磁盘安装的 CI 原包上，IDEA 确认了项目 JDK 21.0.13.1 并扫描 java.base。4.0 vCPU、16 GiB 配置下，选区与首屏 p95 为 180.86 ms、112.24 ms。本次两项在延时目标内。[JDK 扫描与 30 次原包样本](results/method/static-jdk21-ci-335b8af.json)。在同一构建上已完成四组目标 JVM 对照。每组预热 120 秒、计量 300 秒、三轮。25 秒窗口中，整段吞吐下降中位数为计数 39.1%、限额明细 41.2%。缩短为 5 秒后，整段下降分别为 -23.5% 和 -48.1%。[三轮范围、热点窗口与原始样本](results/method/order-budget.md)。 0.1.53 在相同订单与 25 秒窗口完成三轮轮替，开窗吞吐下降中位数为 JDK 计数 94.8%、限额明细 91.2%。[开窗、整段、误差与分阶段证据](results/method/order-hotspots.md)。 [连续 25 秒中的五个 5 秒桶](results/method/count-bins-053.md)复核了编译边界、窗前窗后与计数精度。 0.1.57 的单线程请求基准逐窗核对固定计数及 20 条明细后的省略数。[四轮吞吐、单请求 p95 和边界](results/method/request-budget-057.md)。 | 当前可见 cgroup 为 4 vCPU、16 GiB，8 GiB 静态参考验收仍待实测。5 秒模式超过吞吐或 p95 目标的范围有计数（计划窗口）、限额明细（计划窗口）。 0.1.53 的 25 秒计划窗口仍超预算的组为JDK 计数、限额明细。 |
| T16 · CP-16/17 | 四种中英与明暗组合分别核对已保存的引用。键盘打开原行，1040×680 下到达完整的导出按钮和预览。[CI 原包](results/assessment/ci-2866437.json) · [旧版阅读审查](results/assessment/reading-audit-053.md) · [0.1.55 两版真实安装、修改前后实图与键盘验收](results/assessment/reading-055.md) | 后台保存修订后从编辑器复制了原选区，见[并发写回记录](results/leases/contention-local-261.json) · [0.1.56 回复代码块、源码状态与历史](results/assessment/replies-056.md) · [0.1.57 窄窗焦点复现与修正](results/assessment/focus-057.md) · [0.1.58 插件语言、设置与实拍](results/assessment/language-058.md) · [0.1.60 首次离线审查及问题选择器](results/assessment/review-picker-060.md) |
| T17 · CP-06/07/17 | 261 的九项协议工具、双项目、取消、重试均有确定性客户端记录。本地 Qwen3-4B 真实宿主完成提问、领取、引用、写回和离线重开。[宿主与路由](results/host) | 263 上无法确认调用会话身份的 MCP 操作返回 UNSUPPORTED |
| T18 · CP-18 | 单个工作线程依次完成两个 Future。显式跨 trace 链接能在 IDEA 中选中原排队 span；缺少目标和未传播分别显示。[0.1.37 双版本安装和真实异步录制](results/recordings/ci-f01cab4.json) | [同一单调时钟及双版本 CI 原包](results/recordings/ci-5458267.json)。[同行条件和三组退化用例](results/recordings/ci-99a858f.json)已通过 CI 原包复验。映射范围限于已核对字节码的夹具构建 |

realIDE 使用独立 IDEA/JBR 实例。actualAIClient 已在最低版本完成本地模型闭环；realJVM 已在最低版获选中帧，realDatabase 的 H2 独立真值已由夹具断言。0.1.30 已实测 nativeDatabaseTools 的绑定数据源节点，见 T13。起初 Git CLI 的 HTTPS 认证失败。随后通过官方连接器将同一组已测文件树快进到 main。0.1.2 的远端提交为 f1b7201103d5c913fde6c64926a5a89fc31bcffd，文件树为 e16963b5bc73a216ef31298dad1d2deb4f5a2650。[构建、测试与工件上传](https://github.com/weilhuang/code-perch/actions/runs/46604538249)均已通过。

首个纵切面已在 261.25134.95 实际通过。一次测试先在 Java 编辑器选取第 4–5 行，输入问题、固定作者解读、审阅 JSON 并导出；随后结束整个 IDE 进程并重启，点击“返回原始行”。最后再启动一份不同路径的项目，确认绑定项目根后导入，再次导航。两次均从实际编辑器复制选区，对比夹具中的方法声明与返回语句，逐行相同。导出前注入的私有哨兵及沙箱绝对路径均未出现在 JSON 中。重跑命令为 ./gradlew :verification:isolatedIdeTest -PreviewScenario=review。对应版本、ZIP 摘要、选区和源摘要见 results/selection。

0.1.1 的原生 Diff 测试入口为 -PreviewScenario=diff。两侧都在项目范围内时才保存受限的私有文本快照；分享保留侧、项目相对路径、版本摘要和能从 IDE 核验的提交 OID。跨机若缺少对应快照，历史比较报告 MISSING_DIFF_VERSION。本次 T03 未验证缺少快照后的 Git 对象恢复。

0.1.2 的窗口测试可用 -PreviewScenario=branch 重跑。它先导出根问题，在原项目继续追问、固定与存疑，再重启及跨项目导入此前导出的版本，两个版本独立保存。旧版记录仍能打开；旧文件缺少提交父指针时，历史列表在该处终止。每份记录最多展示最近 20 个已链接的修订。

0.1.3 的开发环境为 JDK 21、Gradle 9.5.0，MCP 适配使用 Kotlin Gradle 插件 2.4.10 和 API 2.3。最低版的确定性客户端通过 IDEA 原生 Streamable HTTP 完成 initialize、tools/list、tools/call。配置及客户端均限制工具集合；用例还验证未授权、错误项目、遗漏项目、原生预览确认及撤销。8 个核心测试和 3 个订单夹具测试通过，包括 120 秒到期边界和不同项目的授权隔离。没有实际 AI 模型参与。证据见 results/mcp。

IU-263.7307.353 的原生服务器在设置工具过滤和请求白名单后仍额外列出 execute_tool。该版本的 CodePerch 报告 RESTRICTED_TOOL_CATALOG_UNVERIFIED；选区分享入口禁用，context 返回 UNSUPPORTED。测试只调用两个具名 CodePerch 工具。其他宿主自带工具的配置由操作者掌握。0.1.3 的受测发行 ZIP SHA-256 为 88473013ff2876958b83b4cd6b3d862c42cbcec62a7ccde2f7864b4697128593。

同一份 0.1.3 ZIP 的离线回归在 261.25134.95 和 263.7307.353 均通过。真实编辑器从第 4–5 行发起，分支存疑得到第 5 版。重启后返回原行；另一项目导入已脱敏的第 2 版后也返回原行。两次实际复制的选择内容都与夹具一致。263 的测试通过 IDE 原生关闭通知操作清除遮挡按钮的首次启动气泡。对应报告为 results/mcp/offline-261.json 与 offline-263.json。

0.1.4 使用项目内的 clientRequestId 标识一次创建。授权界面默认只读，写入需要另选“允许保存一个问题”。问题、选区位置及私有回执在同一 current 指针提交时可见。已提交请求可以重取首次回执，即使本机后来添加固定发现，回执仍为创建时的 revision。选区正文、私有笔记、客户端键及短期授权均不随回执返回。PointerExitTest 以两个单独的子进程测试临时指针落盘后、原子替换前后退出；范围是进程退出，尚无整机掉电或 apply 队列的验证。

0.1.4 的本地构建 ZIP SHA-256 为 9a1afe322b27192d3c22435f6927f12cc21d7de7a46ec4b49f4078f5ee130f4c。JDK 21、Gradle 9.5.0 下通过 14 个核心用例、3 个 ReceiptPolicy 夹具用例及插件结构校验。在 261.25134.95 的独立 IDE 中，确定性客户端创建问题后直接复制原编辑器选区验证焦点；关闭并重启 IDE 后，从已保存问题回到同两行。263.7307.353 实测能力诊断以及 context、create 的受限响应。该轮未接入真实 AI。报告见 results/create。

同一份 0.1.4 ZIP 的附加回归见 results/create/diff-261.json、offline-263.json。最低版从右侧第 5 行保存 Git 原生 Diff，换分支改写当前条件后，历史窗口仍复制到原条件。较新版完成两次重启、不同路径导入及真实选区复核，离线分支审查达到第 5 版。

0.1.5 的本地 ZIP SHA-256 为 f6e4be1b8140757a5d7b332ed7d4b2d1f48e6f19846c8f642264d33564b9ae38。17 个核心用例、3 个夹具用例及结构校验通过。261.25134.95 的窗口先确认新建的问题对 list/read 不可见，再填写用户批准的公开问题并检查完整预览。确定性客户端在同一原生 MCP 会话读到脱敏记录及 q1 的引用；错误游标、未知问题、收回授权后重读均按预期处理。263.7307.353 的两个读取工具均返回 UNSUPPORTED。五项分页、跨项目拒绝、120 秒到期、数量及字节预算另有核心测试；实际 AI、长轮询、领取和 apply 尚待验证。证据见 results/shared。

0.1.6 本地 ZIP SHA-256 为 ca5de9f06ceab387d13a020b81d070a5be5d819b39fe5e6b3b997da67ec2a6c6。22 个核心用例及 3 个夹具用例通过。源码、追问和队列状态共享 current 提交点。独立 JVM 在创建和取消的原子替换前后退出，重开得到对应的完整状态。261.25134.95 的原生 MCP 会话从空目录开始，获批后读到待处理 ID；从窗口取消后该 ID 消失，再次排队时产生新 ID，旧授权不会暴露它。重启 IDE 后新请求仍在本机，原授权已失效。263.7307.353 的 requests 返回 UNSUPPORTED，离线分支审查与跨项目导入通过。证据见 results/queue。

0.1.7 使用 JDK 21 和 Gradle 9.5.0，29 个核心用例及 3 个夹具用例通过。夹具在领取和应用的跨实例文件锁上分别验证冲突；子 JVM 在应用提交点前后退出，旧修订与未消费请求、新修订与原回执分别成对恢复。在 261.25134.95 的原生窗口，本地确定性客户端先验证只读授权不能领取，再经单独批准领取，引用 e1 提交一条客户端推断。错误引用、两次相同提交、同键不同文本、撤销后重放和重启恢复均有断言。写回后从原编辑器复制的仍是此前选中的返回语句。263.7307.353 拒绝领取和写回；禁用 MCP 的最低版完成离线往返。受测本地 ZIP SHA-256 为 d225530143838d25873d0203d114e64a89d13e706054067890a72b020d8613e2。此轮未使用实际 AI，证据见 results/leases。

0.1.8 的最低版真实 IDE 测试以四个独立客户端占满等待名额，第五个收到 BUSY。另一会话取消返回 false，原会话显式取消后收到 WAIT_CANCELLED，新等待立即获得名额。在原问题仍在本机队列时，通过预览允许共享，挂起调用被唤醒并返回原请求 ID。263 仅报告诊断。原生通知取消未能在四秒内释放名额；本轮实测覆盖命名等待的取消。详见 results/await。
最低版另一次启动禁用了 MCP，仍可固定发现、脱敏导出、重启回原行及跨项目重新导入。三次验收使用同一 ZIP，SHA-256 为 8166e079718f4e17bd2b25f8d5d77229db4b908da4a456c08d2db5f5b133f3c8。

0.1.9 在 261.25134.95、263.7307.353 中使用相同 ZIP，从没有选区的 shouldRecord(long) 方法体提问，检查输入框的重载类型，核对持久化范围与待处理请求。重启真实 IDE 后复制的三行与 long 方法一致。两次均关闭 MCP，结果见 results/method。
同包最低版的选区回归还完成脱敏导出、重启与跨项目导入。首次操作未在打开的文件名输入框中写入文件，随后按实际标签定位输入框并复验通过。本地 ZIP SHA-256 为 218b731c6667fcf348a5b6e221cda403b65883b8f0111db7d535c083661b7aa8。

T17 实际宿主使用 LLM CLI 0.38、CodePerch 工具箱 0.1.0、MCP SDK 1.30.0 与本地 Qwen3-4B。261 沙箱安装 CI 的 0.1.9 ZIP，先输入本机私有问题，再单独核对公开问题和授权。模型主动读取、领取并提交引用 e1 的解读，指出第 4–5 行及静态证据的运行时缺口。宿主的实际参数与持久化发现逐项一致；禁用 MCP、结束并重启 IDE 后，仍能复制回原行并找回同一回执。已检查模型交互与 16 MiB 以内的宿主／IDE 日志文件中没有私有哨兵或原租约。另保留通用宿主连接器的拒绝反例，错误项目与分析 ID 的提案未获批准。该验收仅覆盖受测本地模型、宿主和单个项目。

0.1.9 安装包和验证环境见 [磁盘安装及导航记录](results/install/ci-455916e.json)。包来自提交 455916e 的 CI，大小 2,306,291 字节。两次从空用户插件目录开始，经设置选择内层 ZIP，确认 CodePerch 第三方插件提示，打开窗口；已安装的每个 JAR 均与 ZIP 条目逐字节相同。在 Debian GNU/Linux 13 x86_64 的 IU-261.25134.95 和 IU-263.7307.353 上均完成，macOS 尚未实测。可分别用 `-PreviewScenario=disk` 和 `-PreviewScenario=relations` 重跑原生入口。

0.1.10 的最低版沙箱从选区提问并追问，标记存疑后再复查引用版本，生成第 5、6 版。在历史窗口实际复制第 5 版的文本，含首次存疑理由，尚无第 6 版的复查理由。重启和跨项目导入仍能回到原行；263 禁用 MCP 后也完成离线导出、重开及导回。核心用例检查空理由、错误状态及分享投影。证据见 [261 历史复查](results/assessment/history-261.json)和 [263 离线回归](results/assessment/offline-263.json)。

0.1.10 的[原包验收记录](results/assessment/ci-eb4645b.json)关联构建 SHA、CI 和两个原生“从磁盘安装”结果。两版在禁用 MCP 后均能从菜单打开窗口。最低版另从四次真实窗口复制中英空状态文本，并对比 Islands 明暗背景；本地 Qwen 又在同一 CI 原包上完成领取、引用 e1、写回及离线重开。


0.1.11 在最低版的本地发行包中走通了跨来源追问。真实 Git Diff 的右侧第 5 行记录了原条件。切分支并改写该行后，历史比较仍显示保存时的条件；从当前调用的 Java 声明进入 client1 所附的 1.0 版 sources JAR，在 int 重载第 4 行追问。第 3 版的固定发现只引用库选区。重开后切换到子问题，复制得到原行；将同一坐标的附源码替换成 2.0 的内容，再重开点击引用，得到 SOURCE_DRIFT。实际导出的 Markdown 包含两处来源、父子问题和公开发现，私有问题、笔记与沙箱路径未出现在文件中。30 个核心测试、3 个夹具测试通过。该用例未观测历史运行所加载的依赖，未测试跨机器恢复。重跑入口为 `-PreviewScenario=library-follow`。


0.1.11 的原始 CI 内层 ZIP、两版“从磁盘安装”、从 Diff 到库源码的完整往返，以及实际 Qwen 引用并写回的结果见 `results/library/ci-0d0946b.json`。全部使用同一份 2,323,989 字节的插件 ZIP。

0.1.12 的未保存文档夹具先在真实编辑器把条件改为 7，确认磁盘仍为 1，再从第 5 行提问。退出 IDEA、把工作树改为 > 99 后，重启从问题导航，实际复制到条件 7；尝试编辑快照后全文未改变。完整原文停留在项目私有版本库。静态性能在另一份干净 261 上实测，4 vCPU 配额、16 GiB 容器上限、IDE 最大堆 1.5 GiB。生成 10,000 个 Java 文件，IDE 报告索引了 10,001 个 Java 条目。预热 6 次，计量 30 次，全部用实际像素识别及已保存行号交叉核对。该次本地构建中选区反馈 p95 为 140.00 ms，首屏上下文 p95 为 103.39 ms。数据见 `results/document/static-performance.json`，仅适用于所列发行包与机器。

0.1.13 的 T07 启动部分用同一 Java Application 配置先 Run、再 Debug，两份进程信号文件与 IDE 记录逐一匹配。两个进程并存；两份回执均收到各自的退出码 0。重开 IDEA 后读取历史，再次启用记录并启动第三个 JVM，代次增至 3。设备为云端 Linux，目标 JDK 21。未连接运行事件 Provider，也未采集暂停帧、类加载或方法命中。复测入口为 `-PreviewScenario=local-run`。

0.1.14 在最低版的真实 Debug 会话中先选顶帧，再选调用方。顶帧缺失局部变量表，调用方第 11 行读到了明确允许的整数 affectedRows=13。两条回执使用相同 runId、pauseId 与线程标识，并分别保存帧序号、类对象标识及字节码位置。恢复运行后采集入口不可用，重开 IDEA 后仍能读取两条记录。此结果来自本地构建，详见 [T08 原生验收记录](results/frames/local-261.json)。尚未覆盖多 JDK 和同名类的多个类加载器。

0.1.15 的 [T09/T10 本地构建记录](results/recordings/local-261.json)来自最低版原生窗口。用户选择导入 A/B/C 和 JFR 后再次导入 B，重启时仍为四份。真实 OTLP 导出器记录的更新行数依次为 1/0/1，A 和 B 的 UI 对照定位到更新行数；C 的 trace 显示 rollback。独立 H2 连接验证 C 回滚后仍为 PENDING。JFR 的 10 个订单事件只按整份录制展示。移除行数的夹具在核心测试中只发现回执路径分歧；本阶段文件保持独立身份，尚未把它们绑定至已登记 JVM 或版本化源码。入口为 `-PreviewScenario=recordings :verification:isolatedIdeTest`。

0.1.16 在 IDEA 261 使用目标 JDK 8、11、17、21、25 分别运行同一夹具。每次先加载两份同名类，再从选中帧按精确类名查询已加载定义。五个 JVM 都返回两个类对象和两个加载器，所选顶帧能匹配其中一对；调用者仅有一个定义。恢复后原帧失效，重开后仍能核对历史。五次测试分属两套本地 ZIP，其 SHA、实际目标运行时与 JDI 回执逐项列在 [目标 JDK 矩阵](results/frames/jdk-matrix-local.json)。这些结果只覆盖 IDEA 管理的本机 Debug 和暂停时刻的查询。

0.1.17 的[真实运行绑定用例](results/recordings/bound-local-261.json)从 IDEA 原生 Run 启动订单夹具，再用运行记录窗口导入 A/B/C 与 JFR。四条回执匹配同一次启动、实际 PID、模块主类 SHA-256 和各自的文件摘要。重开仍能核对来源。把 A 的原文件末尾增加一个换行后再次导入，traceId、时钟和业务内容相同，界面正确显示“JVM 身份未验证”。独立核心测试另排除了错 PID、错进程时刻、错主类摘要及其他项目的回执。复测入口为 `-PreviewScenario=provenance`；此适配器的范围仅为自建订单夹具。

0.1.16 的[同包目标 JDK 矩阵](results/frames/jdk-matrix-ci-38fde6c.json)在五个 JVM 核对了类对象、选中帧与恢复后的可用性。0.1.17 的[发行包验收](results/recordings/ci-71ef4a3.json)包含两版从磁盘安装、自建夹具四份文件的原生运行回执、修改文件后未绑定及重启复验。

0.1.18 在最低版[真实窗口](results/recordings/pinned-local-261.json)中，先从第 4–5 行选区创建问题，再由 IDEA 启动订单夹具。用户将 B 与 A 的行数分歧（0 和 1）固定到对应问题，修订由 1 增至 2。重启后，在源码审查窗口从固定的发现重新打开原运行，逐项核对两侧 span 与 runId。公开格式版本 3 仅包含允许的观测字段；私有运行身份保存在项目配置中。复测入口为 `-PreviewScenario=runtime-review`。

0.1.19 的同一本地包在最低版 IDEA 从两种原生 Diff 入口分别核对了版本。一次从[嵌套 Git 根的左侧提交](results/comparison/qualified-left-local-261.json)记录第 5 行；另一次从[已暂存的右侧](results/comparison/qualified-index-local-261.json)记录第 5 行。后者在提交、索引、磁盘上分别为 >= 0、== 1、> 42，三个取值可区分。两个用例随后切分支、改为 > 99 并提交，再从窗口返回，实际复制到所选版本。重跑入口为 `diff-left` 与 `diff-index`。

0.1.18 的[发行包验收](results/recordings/ci-885b154.json)覆盖两版安装和重开后的原始 span。0.1.19 的[发行包验收](results/comparison/ci-0eb42b3.json)包括两版从磁盘安装、原生暂存区右侧、嵌套仓库提交左侧，以及最低版上 LLM CLI 0.38 与本机 Qwen3-4B 的领取、引用及离线重开。

0.1.20 的[原生二进制导航](results/library/binary-local-261.json)在最低版使用两个模块。client1 实际打开自建库的 `shouldRecord(int)`，client2 打开无附加源码的本地 JDK 的 `Integer.compare(int,int)`。返回前从原生反编译编辑器的高亮行复制方法签名，然后用 Back 回到各自调用方。记录中的签名用于方法定位，原始源码行保持未知。复测场景为 `binary`；`binary-symbols` 仅核对候选。反编译测试在独立夹具沙箱显示 JetBrains 自身的许可确认。

0.1.21 从实际 SDK 导出的 A 记录移除 markPaid 批次。自建夹具报告有 3 个后代 span，比较器只找到 2 个。原生窗口展示两份文件的 SHA-256，并将首个差异标为未知。缺少计数的外部文件无法据此辨认丢失的叶节点。复测入口为 `missing-batch`，见[最低版实测](results/recordings/missing-batch-local-261.json)。

0.1.22 的[最低版验收](results/library/recovery-local-261.json)先在原生 Git Diff 中提问，从模块附加的 sources JAR 创建子问题。移除附件后，分别用同目录副本和 Gradle 缓存布局恢复已保存的源码行。把文件换成另一版本后，同一入口报告 SOURCE_DRIFT。插件同时核对磁盘条目与 IDEA 虚拟文件缓存的 SHA-256。此回退仅从当前模块的已解析二进制根寻找已有源码，复测入口为 `library-recovery`。

0.1.20 的[原包二进制导航](results/library/binary-ci-11cf6e6.json)核对两种目标方法和各自的调用方。[0.1.20 构建](https://github.com/weilhuang/code-perch/actions/runs/46669471808)与[0.1.21 构建](https://github.com/weilhuang/code-perch/actions/runs/46670736116)均通过。

T17 的[双项目路由](results/host/routing-ci-fd2ff73.json)在一个 IDEA 同时打开两个项目。两者 Java 文件的相对路径、选区行号相同，内容摘要不同。同一原生 MCP 会话中，授权 A 后读取 B 仍提示选区失效；分别授权后，两个摘要均匹配各自文件。交换选区 ID 的两次写入均返回 STALE_SELECTION，磁盘没有生成分析记录。使用 0.1.22 原包，复测场景为 `routing`。

T03 的[双仓库用例](results/comparison/multiroot-ci-fd2ff73.json)包含两个独立 Git 根，两边都有 main/java/demo/ReceiptPolicy.java。选中左侧提交的第 5 行后切分支，再从保存的 Diff 直接复制光标行并核对原条件。关闭 IDE，仅移除夹具私有版本副本后再重开，原生窗口报告 MISSING_DIFF_VERSION。复测场景为 `diff-multiroot`。

0.1.23 在[最低版真实窗口](results/recordings/fixture-site-local-261.json)从选区创建问题，再从 IDEA Run 运行订单夹具，导入三份 OTLP 和 JFR，固定 A/B 行数分歧。重启后查看原 span，选择 A 的夹具调用行，实际复制到 OrderTelemetry.java 第 66 行的 markPaid 调用。改写该文件后再启动，选择 B 的同一调用位置得到 SOURCE_DRIFT。复测入口为 `runtime-site`。已登记主类与编译输入摘要的关联只用于自建夹具。

T05 在[原生 MCP 双客户端测试](results/leases/contention-local-261.json)中同时领取同一请求，取得一份租约，另一客户端收到 BUSY。两客户端同时提交相同提案，重试后取得同一回执。问题从第 1 版变为第 2 版，撤销后重放仍为原回执。重开后仍可读历史，实际令牌未纳入证据文件。

T08 的[异常断点记录](results/frames/exception-local-261.json)来自 IDEA 管理的两个本地 JDK 21 Debug 会话。顶帧为 NoLocals.pause 第 4 行，用户选中的调用方为 LocalRunFixture.review 第 11 行，两个快照保留同一异常事件位置和各自的帧位置。原生 JDI 事件策略在两次均为 EVENT_THREAD；IDEA 的暂停上下文分别是 EVENT_THREAD、ALL。独立夹具工作线程只在第一种暂停期间应答，恢复后两次业务返回均为 2。重开仍可查看历史。复测入口为 `exception-thread` 和 `exception-all`。事件位置的定义见 [JDI ExceptionEvent](https://docs.oracle.com/en/java/javase/21/docs/api/jdk.jdi/com/sun/jdi/event/ExceptionEvent.html)。

T10 的[无行数用例](results/recordings/no-counts-ci-fd2ff73.json)让正式 OTLP 导出器用 `--omit-row-counts` 再跑同一订单夹具。三个原文件都没有更新行数。0.1.22 的原始 ZIP 在真实窗口中对照 A 和 B，结果指出 recordReceipt 路径的差异与缺失的计数依据。复测场景为 `missing-counts`。

T03 在 IDEA 的 Git Log 选择提交，再从 Changed Files 打开 Show Diff。根提交只保存右侧，删除只保存左侧。重命名保留旧路径 ReceiptPolicy.java 和新路径 ArchivedPolicy.java。三次均在原生编辑器复制第 5 行，再核对所选侧、各侧 Git OID 及源码字节摘要。复测场景为 `git-history`、`git-delete`、`git-rename`。[原包与三次结果](results/comparison/log-ci-2c5909b.json)

T04 的 `multi-release` 场景给两个模块分别配置 JDK 8 和 21，链接同一个多版本依赖并从相同调用进入源码。两台目标 JVM 对输入 1 分别返回 true 和 false；两个编辑器缓冲区的全文分别与对应源码一致。运行前将 `CODEPERCH_MR_JDK8` 指向自建夹具使用的 JDK 8，`JAVA_HOME` 指向 JDK 21。[原包与两种源码摘要](results/library/mr-ci-3c75a45.json)

T03 的 `merge-parents` 在同一个临时仓库制造两父冲突并显式解决。从 Git Log 的 Show Changes to Parents 分别打开两个父分组，实际复制的左侧条件为 `== 2`、`== 3`，右侧同为 `== 4`。对比合并提交的有序父 OID、两个原生请求与各侧完整文本摘要。`diff-unsaved` 在 Commit 的 Unstaged 分组核对 index 和工作文件的全文，直接修改 Diff 右侧后建立问题：暂存条件为 `== 1`，采集时磁盘仍为 `> 42`，冻结的未保存版本为 `> 73`。[CI 原包的两个实机用例](results/comparison/parents-and-document-ci-c23d1d2.json)

0.1.25 的[索引与焦点验收](results/navigation/selection-index-local-261.json)使用 IDEA 自带的索引测试动作控制恢复时点，MCP 已关闭。两个沙箱都从第 5 行留下原问题。原文未变时显示所属的 int 重载；在等待期间将文件改为 `== 7` 并从编辑器复制确认后，旧问题不显示新声明。两次恢复后仅用键盘就能复制第 4 行声明，记录保持修订 1。此测试只控制索引时点，耗时另见性能记录。

同一 [0.1.24 CI ZIP](https://github.com/weilhuang/code-perch/actions/runs/46689498130/artifacts/15509663078) 在 261 的 Git 日志中打开了两种[提交比较](results/comparison/branch-and-interval-ci-dcbf1e6.json)。选中分支 main、other 后用 Show Files Diff；另选非相邻提交后用 Compare Versions。每次从原生比较器复制第 5 行、保存问题，逐侧核对完整 Git OID、项目相对路径与文本摘要。

0.1.25 的[原始 CI 包验收](results/navigation/ci-b8a0f37.json)覆盖 261.25134.95 和 263.7307.353 的 Settings → Plugins → Install Plugin from Disk 安装及原生窗口入口，另在 261 重跑索引恢复与文件变化两例。ZIP SHA-256 为 `2b91853509113b550c4c092beabe16bf70dbe6ceb9e4fd27471e91a2a3898753`。

0.1.26 在最低版的[保存版本调用验收](results/navigation/reviewed-calls-local-261.json)中，把当前分支改成显式 long 调用后，从保存的 Diff 第 5 行直接解析出 int 重载。候选窗口标注当前模块 client1，进入的 1.0 sources JAR 第 4 行与独立夹具摘要一致。分支问题固定发现、记录存疑理由、复查，旧修订仍可复制出原理由，再切回主问题复制原始调用行。解析使用当前项目的模块依赖，历史构建的类路径另须证据。

0.1.26 的[CI 原包记录](results/navigation/ci-1be6673.json)收录两个干净版本从磁盘安装、打开窗口，及最低版从历史调用回到同一侧的全过程。

0.1.27 在两个模块挂载同一 sources JAR 时先取消选择，核对原修订未变，再选择 client2。移动夹具归档后重新打开，源码第 4 行保持一致。原生窗口导出审阅后的 Markdown 和 JSON，再在另一份检出中导入：私有 Diff 返回 MISSING_DIFF_VERSION；依赖锚点按所选模块、坐标与条目摘要重新绑定，实际编辑器复制到原声明。复测场景为 `shared-rebind`。[最低版测试](results/library/shared-source-rebind-local-261.json)

[SQLite 与导入范围验收](results/recordings/sqlite-and-foreign-ci-1be6673.json)使用 0.1.26 原始 CI ZIP，在 261 从 IDEA 启动真实订单进程。A/B/C 更新行数依次为 1、0、1；C 在业务调用抛出测试异常后回滚，根 span 上报 ERROR。原生对照显示 C 的 rollback 对 A 的 commit。独立只读连接核对 training/1001、training/1002 和 other/1001 的最终状态，JVM 测试另确认写入返回 SQLITE_READONLY。独立编译的第二个 JVM 导出文件后，在同一窗口导入保持来源未绑定。另一份 JFR 含两次批次总数事件，只显示文件范围的计数。Database Tools 的原生入口由 T13 单独验收。

0.1.27 的[CI 原包验收](results/library/ci-b46c06f.json)在最低版和较新版各从磁盘安装，并于 261 复测共享库迁移、不同检出导回。

0.1.28 的[真实键盘与主题测试](results/assessment/cited-presentation-local-261.json)从订单策略第 4–5 行建问题并固定发现。使用空格收起、展开，再用 Tab 和空格打开引用，编辑器复制到两行原文。在 1040×680 项目窗口，Tab 将完整的导出动作滚入视野，打开预览并复制公开问题与摘要。重开四次，核对中英 × 明暗四个组合里的依据 ID、原摘要和记录时间。复测场景为 `cited-presentation`。

0.1.28 的 [CI 原包记录](results/assessment/ci-2866437.json)包含两个 IDEA 的安装方式及 261 四套语言主题、窄窗和键盘引用的复测。

0.1.29 的[原生帧菜单验收](results/frames/native-entry-local-261.json)分别核对栈顶和选中的调用者。调用者从 Debug → Frames 的右键菜单采集，描述符为 (I)I，唯一允许的整数为 affectedRows=13。恢复后拒绝再次采集，重开仍可核对旧帧。拆分视图与后端会话须具有同一 ID。IDE 平台来源见[帧列表](https://github.com/JetBrains/intellij-community/blob/master/platform/xdebugger-impl/ui/src/com/intellij/xdebugger/impl/frame/XDebuggerFramesList.java)及[调试会话代理](https://github.com/JetBrains/intellij-community/blob/master/platform/xdebugger-impl/shared/src/com/intellij/platform/debugger/impl/shared/proxy/XDebugSessionProxy.kt)。

0.1.30 的[有、无 Database Tools 沙箱记录](results/database/fixture-source-local-261.json)分别覆盖低权限 SQLite 单行观察与缺插件提示。1001 为 PAID，1002 为 PENDING，1003 无行；选择 id 列只返回 1001。持有排他锁时限时返回；撤去文件读取权限后报告只读连接被拒，恢复后可重新读取。原生按钮选中自建数据源，额外的私有哨兵列未进入面板或日志。驱动为 Xerial SQLite JDBC 3.54.1.0，夹具以 SQLite URI 的 mode=ro 打开。[SQLite URI 语义](https://www.sqlite.org/uri.html)

0.1.33 在 IDEA 261 以真实异常断点验证三种自建 class 文件。仅有 SourceFile 时显示文件名和缺失的行号，仅有 LineNumberTable 时显示第 4 行，两者都缺时仍保留方法、字节码位置和调用者的行数值。独立测试进程向应用内工作线程发出一次带标识的文件请求。只暂停事件线程时收到应答，全线程暂停时 3 秒截止后返回超时。恢复后收到原请求应答，三次业务结果均为 2。复测入口为 `exception-file-only`、`exception-line-only`、`exception-no-location`。[三次真实暂停及重开](results/frames/partial-location-local-261.json)

0.1.34 在两次独立的 JDK 25.0.5.1 测试进程内分别生成含逐次跟踪和计时、仅有计时的 JFR。夹具在录制前后各调用一次，在窗口内以 0/1/2 调用三次。正式 JFR CLI 与最低版 IDEA 对照了记录。第一份有三条目标方法跟踪，第二份只有计时，最后一次计数都为 3。文件里的另一个方法未进入面板摘要。旧版文件投影可离线重开，重新提供原件后补读方法字段，两份文件仍各只有一个导入 ID。这里的计数按文件和记录中的类定义展示。[本机实测](results/recordings/method-events-local-261.json)

0.1.35 在 IDEA 261 导入两份 Spring/MyBatis 录制。完整文件有 15 个事件，A、B 回调为提交，C 回调为回滚。第二份有 12 个事件，三笔事务的底层结果相同，面板逐笔显示缺少完成回调。两份原件移离原路径后，IDE 从本机投影重开；重导同文件仍保留两条文件记录。使用自建目录和只读连接另行核对了两租户的最终数据。[应用、数据库、JFR 和面板的核对记录](results/recordings/spring-transactions-local-261.json)

0.1.36 在最低版 IDEA 用两笔同时处于活动状态的 Spring 事务更新同一业务键。共观测两个物理连接、三个借用标识和三个事务标识。两个同键事务分别更新 1 行和 0 行并提交，另一个租户同号订单更新 1 行后回滚。独立 SQLite 只读事务在提交后仍读到旧快照 PENDING，结束该读事务后新观察为 PAID。这是本机 WAL 快照实测。0.1.35 对新版本夹具的 18 条事件全部显示为未支持的字段；0.1.36 从同类型真实录制读回全部 18 条。[新旧包在 IDEA 的结果](results/recordings/pooled-transactions-local-261.json)

0.1.37 在最低版 IDEA 读取 OpenTelemetry SDK 的真实异步导出。主线程拿到两个尚未完成的 Future，之后同一工作线程依次返回 1 和 0。10 个 span 分属 4 条 trace。第一个工作记录显式链接到排队记录；点击操作后，从选中文本核对了目标方法和 span ID。移除排队批次后，即使本机已有完整文件，也显示当前文件缺少目标。第二个工作记录没有传播关系。两次重导完整文件仍只保留两份导入。[原生录制面板实测](results/recordings/async-links-local-261.json)

0.1.38 的 MyBatis 批处理在一次 flush 前排入两次同键更新，驱动依序返回 1、0。应用连接在 flush 前读到 PENDING，flush 后读到 PAID；另一个连接在 Spring 完成前后依次读到 PENDING、PAID。独立的 JDBC 自动提交语句影响 1 行。省略模式事件后，相同的 JDBC 返回和数据库终值仍只得到“完成证据缺失或不唯一”。两份原件分别包含 13 和 12 个夹具事件，两个不同租户的同号订单按预期隔离。[最低版原生录制面板](results/recordings/boundary-orders-local-261.json)

0.1.39 用 PostgreSQL 17.12 初始化仅使用私有 Unix 套接字的主库和物理热备。暂停备库回放后，主库更新 1 行并成功提交；备库已接收相应 WAL，仍读到 PENDING。恢复回放后的新查询读到 PAID。两端另一个租户的同号订单保持 PENDING。最低版 IDEA 在完整 JFR 展示两个观察点；省略主库采样的另一份 JFR 保留相同读值，进度均显示证据缺失。[实机读副本对照](results/recordings/standby-orders-local-261.json)

0.1.40 在最低版 IDEA 导入了一份真实异步导出和两份各改一个字段的反例。完整文件按标准 Link 比较提交与工作入口的同域单调采样，窗口显示的纳秒差与原件两端计数相同。通过链接打开排队 span 后，IDE 选中了编译输入中的提交采样行。更换时钟标识后用时显示未知；改动来源摘要后报告 SOURCE_DRIFT。[原生导航与反例](results/recordings/async-samples-local-261.json)

相同 0.1.40 本地 ZIP 在较新版 IDEA 复验了原有选区记录、重启及异目录导回，复用源码校验后仍能返回原行。[263 编辑器往返](results/selection/roundtrip-local-040-263.json)

0.1.41 在最低版 IDEA 导入四份 JDK 21 实录。原构建中，第 5 行的三个调用点分别记录 BCI 5、16、23，第二个调用点可从位置列表直接选中编辑器中的 `rows == 0`。第 9 行两条不同路径均产生 BCI 17，只能定位方法。无行号表、编译输入改变、未开启类重定义监测三份录制中的 15 次命中也只定位到方法。[JFR 原件摘要、栈位置和实际选区](results/recordings/branch-positions-local-261.json)

0.1.42 在最低版 IDEA 区分了直接调用同一方法的 JUnit 测试和测试源目录中的普通辅助方法。选择测试调用点回到实际 Java 调用行，此时尚无测试结果。使用原生 Run 上下文动作后，JUnit Jupiter 5.12.2 报告三个测试通过，独立夹具在各组断言通过后分别写下 false、true、false。现有 long 重载的调用、实现和原生回退均已回归。[本机实测](results/method/test-caller-local-261.json)

0.1.42 的 CI 工件 SHA-256 为 `d49738d856a7121fde1214ce864944023a4ce5ec7e8ddb249a6fea773df1ae87`。在 261.25134.95 和 263.7307.353 的干净配置中通过 Settings → Plugins → Install Plugin from Disk 安装，两个沙箱各 6 个 JAR 均与 ZIP 中的文件一致。最低版通过 JUnit 原生入口，较新版完成选区保存、固定发现、脱敏导出、重开、原行回跳和异目录导回。[CI 构建](https://github.com/weilhuang/code-perch/actions/runs/46757744712) · [安装、测试及离线回归记录](results/method/ci-ed6bb2d.json)

验收归档提交 44fa279 在另一个 Linux 内核上重建了 0.1.42。逐项核对后，包内唯一的内容差异为插件清单的 Build-OS 字段。该 ZIP 的 SHA-256 为 `cc3e3208ca0b23a0502f72ae89b9dedab4b1af7dcbb46133a9764fa68a5933b8`。它也通过了两版真实磁盘安装、最低版 JUnit 三组输入与较新版离线重开。最低版首次读取沙箱剪贴板时退出，调整验收脚本等待有效选区后用相同 ZIP 在新沙箱重跑通过。[重建包的实装与回归](results/method/ci-44fa279.json)

0.1.46 和 0.1.47 已分别在远端提交 978db2f 和 00aa880 上通过 CI。两份原包均在两版 IDEA 从磁盘安装。最低版复测 0.1.46 的订单入口与 Spring 代理，较新版复测 0.1.47 的原生断点、回执重送和项目重开。[两个提交的 CI 及原包验收](results/method/ci-046-047.json)
