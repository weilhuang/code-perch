"""真实 LLM CLI + 本地模型。原始授权、模型流和租约均不入报告。"""
import ast
import hashlib
import json
import os
from pathlib import Path
import re
import subprocess
import time

from selection_test import capture_question, click_command, committed_review

HOST_TOOLS = {"codeperch_analysis_" + name for name in ("capabilities", "read", "claim", "apply")}
MODEL_TOOLS = {"CodePerch_read", "CodePerch_claim", "CodePerch_apply"}


def verify(sdk, project, run, env, xdo, screen, wait_for, port, panel_visible):
    if not (sdk / "build.txt").read_text().strip().startswith("IU-261."):
        raise RuntimeError("Host sharing requires a verified IDEA build")
    cli = Path(os.environ["CODEPERCH_LLM_CLI"]).resolve(strict=True)
    model_port = int(os.environ["CODEPERCH_MODEL_PORT"])
    if not 1 <= model_port <= 65535:
        raise ValueError("Invalid local model port")
    host = run / "test-host"
    host.mkdir()
    host_env = {"PATH": "/usr/bin:/bin", "LLM_USER_PATH": str(host), "XDG_CACHE_HOME": str(host),
                "NO_PROXY": "127.0.0.1", "LANG": "C.UTF-8", "NO_COLOR": "1", "TERM": "dumb"}
    (host / "extra-openai-models.yaml").write_text(json.dumps([{"model_id": "fixture-qwen", "model_name": "fixture-qwen",
        "api_base": f"http://127.0.0.1:{model_port}/v1", "supports_tools": True}]))
    pointer = capture_question(sdk, project, run, env, xdo, screen, wait_for, "Review this location. PRIVATE_SENTINEL")
    review = committed_review(pointer)
    request = json.loads(pointer.read_text())["requests"][0]
    params = dict(port=port, project=str(project), analysis=review["analysisId"], question=request["questionId"], request=request["requestId"])
    inspect = subprocess.run([str(cli.with_name("python")), "-c",
        "import json,sys,importlib.metadata as m; from codeperch_llm import CodePerch; "
        "box=CodePerch(**json.loads(sys.argv[1])); print(json.dumps(dict(tools=[t.name for t in box.tools()], "
        "before=box.read(), versions={n:m.version(n) for n in ('llm','codeperch-llm-local','mcp')})))", json.dumps(params)],
        cwd=host, env=host_env, capture_output=True, text=True, check=True, timeout=30)
    checked = json.loads(inspect.stdout)
    assert set(checked["tools"]) == MODEL_TOOLS and checked["before"] == {"error": "REVIEW_NOT_SHARED"}
    toolbox = "CodePerch(" + json.dumps(params) + ")"
    llm = [str(cli), "prompt", "--no-log", "--no-stream", "--td", "--cl", "5", "-m", "fixture-qwen",
           "-T", toolbox, "-o", "temperature", "0"]
    warm = subprocess.run([*llm, "-o", "max_tokens", "16", "Reply with the word ready. No tool call."], cwd=host,
                          env=host_env, stdin=subprocess.DEVNULL, capture_output=True, timeout=90)
    if warm.returncode or b"Tool call:" in warm.stderr:
        raise RuntimeError("Model warm-up failed before authorization")

    def share(writable):
        wait_for(lambda: click_command(run, xdo, "Share review with"), 25, "Host sharing missing")
        wait_for(lambda: "public question" in screen().lower(), 25, "Review preview absent")
        xdo("key", "ctrl+a")
        xdo("type", "Which source range is recorded, and what would require runtime evidence?")
        xdo("key", "Return")
        wait_for(lambda: "cited interpretation" in screen().lower(), 25, "Reply permission missing")
        if writable:
            xdo("key", "shift+Tab", "space")
        else:
            wait_for(lambda: click_command(run, xdo, "Allow review access"), 20, "Read permission missing")

    share(False)
    prompt = ("Read the approved CodePerch question and its evidence. Claim the request, then apply one short "
              "interpretation giving its recorded source line range and an appropriate runtime evidence gap. "
              "Use the evidence ID from read. Stop after the receipt.")
    import pexpect
    terminal = pexpect.spawn(llm[0], [*llm[1:], "--ta", "-o", "max_tokens", "192", prompt],
                             cwd=str(host), env=host_env, encoding="utf-8", echo=False, dimensions=(40, 8192))
    transcript, calls = "", []
    deadline = time.monotonic() + 240
    try:
        while len(calls) <= 5:
            event = terminal.expect([r"Approve tool call\? \[y/N\]:", pexpect.EOF, pexpect.TIMEOUT],
                                    timeout=max(1, deadline - time.monotonic()))
            segment = re.sub(r"\x1b\[[0-9;]*m", "", terminal.before)
            transcript += segment
            if event == 1:
                break
            if event == 2:
                raise RuntimeError(f"Model timed out after {[name for name, _ in calls]}")
            options = re.findall(r"Tool call: (\w+)\((\{[^\n]*\})\)", segment)
            if not options or options[-1][0] not in MODEL_TOOLS:
                raise RuntimeError(f"Unexpected host tool approval; parsed names {[n for n, _ in options]}")
            name, raw = options[-1]
            args = ast.literal_eval(raw)
            assert set(args) == ({"evidenceId", "text"} if name == "CodePerch_apply" else set())
            if name == "CodePerch_claim" and not any(n == name for n, _ in calls):
                share(True)
            calls.append((name, args))
            terminal.sendline("y")
    finally:
        terminal.close(force=True)
    names = [name for name, _ in calls]
    data = committed_review(pointer)
    if terminal.exitstatus != 0 or data["revision"] != 2 or not data["findings"]:
        codes = re.findall(r"(MCP_UNAVAILABLE|INVALID_RESPONSE|CLAIM_REQUIRED|LEASE_EXPIRED|WRITE_NOT_GRANTED|INVALID_REQUEST|INVALID_REFERENCE|BUSY|REVISION_CONFLICT)", transcript)
        raise RuntimeError(f"No committed model reply; exit {terminal.exitstatus}, calls {names}, codes {codes}")
    finding = data["findings"][-1]
    row = json.loads(pointer.read_text())["requests"][0]
    assert row["state"] == "APPLIED" and row["applied"]["resultId"] == finding["id"]
    assert finding["status"] == "INFERRED" and finding["evidenceIds"] == ["e1"]
    assert row["applied"]["receiptId"] in transcript and set(names) == MODEL_TOOLS
    assert any(n == "CodePerch_apply" and a == {"evidenceId": "e1", "text": finding["text"]} for n, a in calls)
    def check_private(data):
        assert b"PRIVATE_SENTINEL" not in data
        ids = re.findall(rb"[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}", data)
        assert all(hashlib.sha256(value).hexdigest() != row["lease"]["tokenDigest"] for value in ids)
    check_private(transcript.encode())
    for folder in (host, run / "log"):
        for path in folder.rglob("*"):
            if path.is_file() and path.stat().st_size <= 16 * 1024 * 1024:
                check_private(path.read_bytes())
    wait_for(lambda: panel_visible("Client interpretation"), 20, "Model finding absent from native window")
    return {"actualAIClient": True, "host": checked["versions"], "modelAlias": "fixture-qwen",
            "transport": "loopback Streamable HTTP", "nativeTools": sorted(HOST_TOOLS), "modelToolCalls": names,
            "modelCallMatchedPersistedReply": True, "logPrivacyCheck": "native and host files up to 16 MiB",
            "revision": 2, "receiptId": row["applied"]["receiptId"], "findingId": finding["id"],
            "citedEvidence": finding["evidenceIds"], "interpretation": finding["text"]}
