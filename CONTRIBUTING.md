# 开发与格式

新增业务逻辑、IntelliJ 插件实现和 JVM 单元测试默认使用 Java。分析插件沿用 JDK 21。既有 Kotlin 模板、必须对接 Kotlin API 的兼容层、构建 DSL 和语言专项测试夹具可沿用各自语言。

仓库包含两个独立的 Gradle 9.5.0 构建。在对应目录下使用 JDK 21 运行 Wrapper。

| 工作目录 | 检查格式 | 本地修复格式 | 测试和检查 |
| --- | --- | --- | --- |
| 仓库根目录（既有模板） | `./gradlew spotlessCheck` | `./gradlew spotlessApply` | `./gradlew check` |
| `analysis/`（分析插件） | `./gradlew spotlessCheck` | `./gradlew spotlessApply` | `./gradlew check` |

两套构建固定使用 Spotless 8.12.0 和 google-java-format 1.28.0 的 AOSP 四空格风格。CI 只检查格式。格式改动与业务改动分开提交。

根构建检查 `src/*/java`，保留现有 Kotlin 实现。分析构建检查核心、插件、夹具的 Java 源集和手写 Java 验证工具。构建输出及第三方依赖不属于这些源码目录。仅排除 `fixtures/order-review` 的 `ReceiptPolicy.java` 和 `fixtures/order-telemetry` 的 `OrderTelemetry.java`，因为回放验收核对其精确行号和源码摘要。两个夹具的测试仍参与检查。

仅用于验证的主分支提交可在提交消息中加 `[skip release draft]`，跳过旧模板的草稿清理与创建。
