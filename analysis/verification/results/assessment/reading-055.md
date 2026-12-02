# 阅读长问题和 Java 选区

在 1040×680 的 IDEA 窗口里，原来的六行按钮占了正文下方约 200 像素。0.1.55 把返回原行、复制原始代码和操作菜单放到正文上方。审查人能在首屏读到问题、来源和 Java 方法的开头，滚动正文时这三个入口保持可见。较新版 IDEA 的更新来源通知仍可能遮住底部几行代码。

## 同一个问题，修改前后

两次都使用 0.1.53 的同一份 CI 安装包记录旧布局，随后修改源码。0.1.55 使用同一份本地候选 ZIP，在相同的两个 IDEA 构建上从磁盘安装。临时自建工程、长中英文问题、Java 文件及第 4–9 行的选区完全相同。点击图片可查看原始尺寸。[旧版 CI](https://github.com/weilhuang/code-perch/actions/runs/46961640044) · [逐次安装、文件与图片 SHA-256](reading-055/verification.json)

| IDEA 与窗口 | 0.1.53 | 0.1.55 |
|---|---|---|
| 261.25134.95，中文浅色，1040×680 | [原布局](reading-055/261-before-light.png) | [新布局](reading-055/261-after-light.png) |
| 263.7307.353，中文浅色，1040×680 | [原布局](reading-055/263-before-light.png) | [新布局及原生通知](reading-055/263-after-light.png) |
| 261.25134.95，英文深色，1400×860 | [原布局](reading-055/261-before-dark.png) | [新布局](reading-055/261-after-dark.png) |
| 263.7307.353，英文深色，1400×860 | [原布局](reading-055/263-before-dark.png) | [新布局](reading-055/263-after-dark.png) |

| 窄窗口中的同一选区 | |
|---|---|
| 修改前 | ![原来六行操作占据正文下方，首屏只读到来源信息](reading-055/261-before-light.png) |
| 修改后 | ![操作收在顶部一行，Java 方法和内层判断进入首屏](reading-055/261-after-light.png) |

## 从选区到原行

- 在英文深色 IDEA 打开自建 `ReceiptPolicy.java`，选中第 4–9 行并提问。审查正文使用所选版本的路径、行号和带缩进的 Java 片段。在工具窗口关闭通知、逐字复制全部正文，核对了问题、六行代码和修订号。
- 在正文按 Shift+Tab、空格打开操作菜单。按 Esc 返回操作入口，再向前一项，用空格复制原始代码。与编辑器最初的选区逐字符相等。换行位置随窗口宽度变化，复制仍保留原来的 5 个换行和每一级缩进。[实际菜单](reading-055/261-actions.png)
- 清空并替换系统剪贴板，再用键盘返回原始行，从源码编辑器重新复制选区。结束整个 IDEA 进程，以中文浅色重开同一工程、缩窄窗口，再重复上述检查。[窄窗口底部的代码与版本信息](reading-055/261-after-code.png)
- Java 关键字采用当前 IDE 配色。正文与背景取自同一套配色，宽窄两种尺寸均使用显示软换行。对两版窗口实际截图内的正文横带取样，至少 0.5% 像素相对底色的对比度在深色分别为 8.89、8.96，浅色分别为 19.15、19.16。该测量只覆盖这四个窗口与测试所用的配色。[IDE 编辑器组件](https://plugins.jetbrains.com/docs/intellij/editor-components.html)

候选 ZIP 为 `c54043bcf538c660c3f36248690cd0150e0280d2e843041d51cefe7b8bc063d4`。每次安装核对了 ZIP 和安装目录内六个 JAR。可在 `analysis` 目录用 Gradle Wrapper 的 `:verification:isolatedIdeTest` 任务，指定 `-PreviewScenario=reading-audit`、`-PtestIdeaHome=<IDE目录>` 及 `-PtestArchive=<插件ZIP>` 重跑。需要 Xvfb、xdotool、ImageMagick、Tesseract、Python Tk 和 JDK 21。测试配置会启动并关闭真实的临时 IDE 实例。
