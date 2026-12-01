# 在 LLM CLI 中审查一个问题

这个可选工具箱把一次会话绑定到 IDEA 中已选的一个问题。LLM 能读用户确认分享的脱敏快照、领取该请求、引用一条证据提交解读。项目路径、目标 ID 和短期租约由客户端填写。插件在每次原生调用中重新核对项目和授权。

1. 在单独的 Python 3.11+ 环境中运行 `python -m pip install ./analysis/clients/llm`。LLM CLI 的模型需支持工具调用。云端验收使用回环地址上的本地模型。
2. 在 IDEA 261 的 MCP 设置中启用本机服务，限定原生工具为 CodePerch 的 capabilities、read、claim、apply。客户端检查协议和服务器列出的工具集合。宿主指向同一台机器的 IPv4 回环端口。
3. 在 CodePerch 窗口选中问题，点“与 AI 分享审查”，编辑公开问题并检查预览。记下 analysisId、questionId 和 requestId。选择只读授权后，宿主可先阅读。在宿主申请领取时，用户可再次打开预览，允许针对当前请求提交一个回复。
4. 将以下占位值换成这次预览中的实际值，并使用已配置的本地模型。LLM 的逐次确认会展示每次操作。

```sh
llm prompt --no-log --ta -m LOCAL_MODEL \
  -T 'CodePerch({"port":64342,"project":"/absolute/fixture","analysis":"ANALYSIS_ID","question":"QUESTION_ID","request":"REQUEST_ID"})' \
  '读取这个问题及其证据，领取后引用证据提交一条简短解读。'
```

原生工具过滤表达式如下。在共享前检查配置，遇到 UNSUPPORTED 时仍可在 IDE 中离线审查。

```text
-*,+org.codeperch.analysis.idea.ReviewTools.codeperch_analysis_capabilities,+org.codeperch.analysis.idea.ReviewTools.codeperch_analysis_read,+org.codeperch.analysis.idea.ReviewTools.codeperch_analysis_claim,+org.codeperch.analysis.idea.ReviewTools.codeperch_analysis_apply
```

相同证据 ID 和文本使用相同的提案键重试。领取和写回之间应保持宿主进程运行。想改换问题时，从新的原生预览启动另一会话。单元检查可在此目录运行 `python -m unittest -v test_codeperch_llm`。

### 重跑真实宿主验收

验收机使用 Linux、IDEA IU-261.25134.95、Python 3.13、LLM 0.38、MCP Python SDK 1.30.0 和 pexpect。模型文件采用作者发布的 Qwen3-4B Q4_K_M，SHA-256 为 `7485fe6f11af29433bc51cab58009521f205840f5b4ae3a32fa7f92e8534fdf5`。推理引擎为 llama.cpp v1.1.0 对应的 b12774。工具白名单、两次 IDE 授权、模型提案和重启检查由 verification/host_test.py 与 window_test.py 驱动。[模型文件](https://huggingface.co/Qwen/Qwen3-4B-GGUF/tree/bc640142c66e1fdd12af0bd68f40445458f3869b) · [推理引擎](https://github.com/ggml-org/llama.cpp/releases/tag/v1.1.0)

在回环地址启动专用的临时模型进程。将下面两个命令中的模型路径、LLM 可执行文件、IDE、发行 ZIP 和临时输出目录替换为本机路径。第二条从 analysis 目录执行。测试完成后结束模型进程。

```sh
llama-server --model /path/to/Qwen3-4B-Q4_K_M.gguf --alias fixture-qwen \
  --host 127.0.0.1 --port 19931 --threads 4 --threads-batch 4 --parallel 1 \
  --ctx-size 8192 --jinja --reasoning off --no-webui --no-ui-mcp-proxy --log-disable

CODEPERCH_LLM_CLI=/path/to/venv/bin/llm CODEPERCH_MODEL_PORT=19931 \
  xvfb-run -a -s '-screen 0 1440x900x24 -nolisten tcp' python3 verification/window_test.py \
  /path/to/idea /path/to/plugin.zip /tmp/codeperch-host-proof host
```
