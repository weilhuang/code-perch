"""从隔离回环客户端调用 IDEA 自带的 MCP，客户端仅调用显式允许的 CodePerch 工具。"""
from concurrent.futures import ThreadPoolExecutor
import http.client
import json
import re
import socket
import subprocess
import time
import uuid

from selection_test import click_text, click_command, committed_review

OPERATIONS = {"codeperch_analysis_capabilities", "codeperch_analysis_context", "codeperch_analysis_create",
              "codeperch_analysis_list", "codeperch_analysis_read", "codeperch_analysis_requests",
              "codeperch_analysis_claim", "codeperch_analysis_apply", "codeperch_analysis_await"}


def prepare(config, permitted_tools=None):
    with socket.socket() as sock:
        sock.bind(("127.0.0.1", 0))
        port = sock.getsockname()[1]
    options = config / "options"
    options.mkdir(exist_ok=True)
    (options / "mcpServer.xml").write_text(f'''<application><component name="McpServerSettings">
        <option name="enableMcpServer" value="true"/>
        <option name="mcpServerPort" value="{port}"/>
    </component></application>''')
    prefix = "+org.codeperch.analysis.idea.ReviewTools."
    if permitted_tools is not None and not set(permitted_tools) <= OPERATIONS:
        raise ValueError("Unexpected tool for fixture")
    includes = ",".join(prefix + name for name in sorted(permitted_tools)) if permitted_tools else prefix + "*"
    (options / "mcpToolFilter.xml").write_text(f'''<application><component name="McpToolFilterSettings">
        <option name="toolsFilter" value="-*,{includes}"/>
        <option name="invocationMode" value="DIRECT"/>
    </component></application>''')
    (options / "mcpToolDisallowList.xml").write_text('''<application><component name="McpToolDisallowListSettings">
        <disallowedToolNames><option value="com.intellij.mcpserver.toolsets.general.UniversalToolset.execute_tool"/></disallowedToolNames>
    </component></application>''')
    return port


class Client:
    def __init__(self, port):
        self.port = port
        self.sequence = 0
        self.session = None

    def rpc(self, method, params, notification=False):
        packet = {"jsonrpc": "2.0", "method": method, "params": params}
        if not notification:
            self.sequence += 1
            packet["id"] = self.sequence
        headers = {"Accept": "application/json, text/event-stream", "Content-Type": "application/json",
                   "IJ_MCP_ALLOWED_TOOLS": ",".join(sorted(OPERATIONS))}
        if self.session:
            headers["Mcp-Session-Id"] = self.session
            headers["MCP-Protocol-Version"] = "2025-06-18"
        conn = http.client.HTTPConnection("127.0.0.1", self.port, timeout=35)
        try:
            conn.request("POST", "/stream", json.dumps(packet), headers)
            response = conn.getresponse()
            assert response.status in (200, 202), (method, response.status)
            self.session = response.getheader("Mcp-Session-Id") or self.session
            if notification:
                return
            if "text/event-stream" in response.getheader("Content-Type", ""):
                for _ in range(100):
                    line = response.readline(65536)
                    if not line:
                        break
                    if line.startswith(b"data:"):
                        data = json.loads(line[5:])
                        if data.get("id") == packet["id"]:
                            return data
                raise RuntimeError("No matching MCP response")
            return json.loads(response.read(65536))
        finally:
            conn.close()

    def initialize(self):
        hello = self.rpc("initialize", {"protocolVersion": "2025-06-18", "capabilities": {},
                         "clientInfo": {"name": "CodePerch fixture", "version": "1"}})["result"]
        self.rpc("notifications/initialized", {}, True)
        return hello

    def call(self, name, args):
        assert name in OPERATIONS, name
        return self.rpc("tools/call", {"name": name, "arguments": args})


def payload(reply):
    result = reply["result"]
    assert not result.get("isError"), result
    value = json.loads(result["content"][0]["text"])
    return json.loads(value) if isinstance(value, str) else value


def observe_wait_limits(port, args, client, wait_for):
    def wait_page(peer, **fields):
        return payload(peer.call("codeperch_analysis_await", {**args, **fields}))

    for bad in (-1, 30001):
        assert wait_page(client, timeoutMs=bad) == {"error": "INVALID_REQUEST"}
    started = time.monotonic()
    assert wait_page(client, timeoutMs=350) == {"items": []}
    elapsed = time.monotonic() - started
    assert 0.32 <= elapsed < 5, elapsed
    peers = [Client(port) for _ in range(4)]
    for peer in peers:
        peer.initialize()
    with ThreadPoolExecutor(max_workers=4) as worker:
        wait_id = str(uuid.uuid4())
        active = worker.submit(wait_page, peers[0], timeoutMs=15000, waitId=wait_id)
        running = [worker.submit(wait_page, peer, timeoutMs=7500) for peer in peers[1:]]
        wait_for(lambda: wait_page(client, timeoutMs=0) == {"error": "BUSY"}, 4, "Four waits did not fill the project limit")
        assert wait_page(client, cancelWaitId=wait_id) == {"cancelled": False}
        assert wait_page(peers[0], cancelWaitId=wait_id) == {"cancelled": True}
        assert active.result(timeout=3) == {"error": "WAIT_CANCELLED"}
        assert wait_page(client, timeoutMs=0) == {"items": []}
        assert all(f.result(timeout=9) == {"items": []} for f in running)
    return {"timeoutObservedMs": round(elapsed * 1000), "maxWaiters": 4, "explicitCancellationReleasedSlot": True,
            "otherSessionCancellationRejected": True}


def share_selection(sdk, project, run, env, xdo, screen, wait_for, allow_question=False):
    source = project / "src/main/java/demo/ReceiptPolicy.java"
    subprocess.run([sdk / "bin/idea", "--line", "4", str(source)], env=env, capture_output=True, timeout=40, check=True)
    wait_for(lambda: "ReceiptPolicy" in screen(), 35, "No fixture editor")
    def select():
        xdo("mousemove", "700", "165", "click", "1")
        time.sleep(0.4)
        xdo("key", "ctrl+shift+KP_Add")
        xdo("key", "--delay", "180", "ctrl+Home", "Down", "Down", "Down", "shift+Down", "shift+End")
        time.sleep(0.3)
        xdo("key", "Menu")
        time.sleep(0.7)
        if click_text(run, xdo, "Share selection location"):
            wait_for(lambda: "two minutes" in screen().lower(), 20, "No grant preview")
            if re.search(r"lines\s+4\s*[-–—]\s*5\b", screen().lower()):
                return True
        xdo("key", "Escape")
        return False
    wait_for(select, 30, "Missing share action")
    wait_for(lambda: "two minutes" in screen().lower(), 30, "No grant preview")
    if allow_question:
        wait_for(lambda: click_text(run, xdo, "Allow one question"), 25, "Write permission missing")
    else:
        xdo("key", "Return")
    return source


def verify(sdk, project, run, env, xdo, screen, wait_for, port, panel_visible):
    client = Client(port)
    hello = client.initialize()
    tools = client.rpc("tools/list", {})["result"]["tools"]
    names = {item["name"] for item in tools}
    if (sdk / "build.txt").read_text().strip().startswith("IU-263."):
        assert names == OPERATIONS | {"execute_tool"}, names
        args = {"projectPath": str(project)}
        advertised = payload(client.call("codeperch_analysis_capabilities", args))
        assert advertised["operations"] == ["codeperch_analysis_capabilities"]
        assert advertised["missing"] == "RESTRICTED_TOOL_CATALOG_UNVERIFIED"
        assert payload(client.call("codeperch_analysis_context", args)) == {"error": "UNSUPPORTED"}
        create_args = {**args, "selectionId": "00000000-0000-0000-0000-000000000000", "question": "fixture?", "clientRequestId": "new"}
        assert payload(client.call("codeperch_analysis_create", create_args)) == {"error": "UNSUPPORTED"}
        assert payload(client.call("codeperch_analysis_list", args)) == {"error": "UNSUPPORTED"}
        assert payload(client.call("codeperch_analysis_read", {**args, "analysisId": "fixture"})) == {"error": "UNSUPPORTED"}
        assert payload(client.call("codeperch_analysis_requests", args)) == {"error": "UNSUPPORTED"}
        assert payload(client.call("codeperch_analysis_await", args)) == {"error": "UNSUPPORTED"}
        scope = {**args, "analysisId": "fixture", "requestId": "fixture"}
        assert payload(client.call("codeperch_analysis_claim", {**scope, "clientId": "fixture"})) == {"error": "UNSUPPORTED"}
        assert payload(client.call("codeperch_analysis_apply", {**scope, "baseRevision": 1, "leaseToken": "none",
                    "proposalId": "p1", "kind": "finding", "evidenceId": "e1", "text": "fixture"})) == {"error": "UNSUPPORTED"}
        return {"selectionSharing": "UNSUPPORTED", "reason": advertised["missing"], "nativeCatalog": sorted(names),
                "grantIssued": False, "actualAIClient": False}
    assert names == OPERATIONS, names
    args = {"projectPath": str(project)}
    capabilities = payload(client.call("codeperch_analysis_capabilities", args))
    assert capabilities["schemaVersion"] == 1 and set(capabilities["operations"]) == OPERATIONS
    context = lambda: payload(client.call("codeperch_analysis_context", args))
    assert context() == {"error": "STALE_SELECTION"}
    source = share_selection(sdk, project, run, env, xdo, screen, wait_for)
    wait_for(lambda: "selectionId" in context(), 15, "Grant unavailable")
    active = context()
    import hashlib
    assert active["path"] == str(source.relative_to(project)) and active["fromLine"] == 4 and active["toLine"] == 5
    assert active["sha256"] == hashlib.sha256(source.read_bytes()).hexdigest()
    assert set(active) == {"selectionId", "expiresAt", "contentBasis", "path", "sha256", "fromLine", "toLine"}
    for invalid in ({}, {"projectPath": str(run / "different-project")}):
        rejected = client.call("codeperch_analysis_context", invalid)
        assert active["selectionId"] not in json.dumps(rejected)
        assert "error" in rejected or rejected["result"].get("isError") or payload(rejected) == {"error": "WRONG_PROJECT"}
    question = "Does the selected policy require one updated row?"
    def create(selection, key, text=question):
        return payload(client.call("codeperch_analysis_create", {**args, "selectionId": selection,
                       "question": text, "clientRequestId": key}))
    assert create(active["selectionId"], "fixture-1") == {"error": "WRITE_NOT_GRANTED"}
    share_selection(sdk, project, run, env, xdo, screen, wait_for, allow_question=True)
    wait_for(lambda: context().get("selectionId") not in (active["selectionId"], None), 15, "Grant was not replaced")
    authorized = context()["selectionId"]
    receipt = create(authorized, "fixture-1")
    assert set(receipt) == {"analysisId", "revision"} and receipt["revision"] == 1, receipt
    assert create(authorized, "fixture-1") == receipt
    assert create(authorized, "fixture-1", "Changed question?") == {"error": "REQUEST_CONFLICT"}
    assert create(authorized, "fixture-2") == {"error": "GRANT_CONSUMED"}
    records = list((run / "config/codeperch-analysis/projects").glob("*/analyses/*/current"))
    assert len(records) == 1
    current = records[0]
    review = committed_review(current)
    assert review["analysisId"] == receipt["analysisId"] and review["questions"][0]["text"] == question
    assert review["anchors"][0]["sha256"] == active["sha256"]
    assert not (current.parent / "selected.txt").read_text()
    wait_for(lambda: "one updated row" in screen().lower(), 25, "Created question absent from the tool window")
    # 后台写入后直接复制；测试此前没有复制过源码，也没有重新点编辑器。
    from pathlib import Path
    helper = Path(__file__).with_name("ReadSelection.java")
    xdo("key", "ctrl+c")
    copied = subprocess.run(["java", str(helper)], text=True, capture_output=True, timeout=20, check=True)
    assert copied.stdout.strip().splitlines() == [
        "public static boolean shouldRecord(int affectedRows) {", "        return affectedRows == 1;"]
    xdo("mousemove", "700", "165", "click", "3")
    wait_for(lambda: click_text(run, xdo, "selection access"), 25, "No revoke action")
    wait_for(lambda: context() == {"error": "STALE_SELECTION"}, 15, "Grant survived revoke")
    assert create(authorized, "fixture-2") == {"error": "STALE_SELECTION"}
    assert create(authorized, "fixture-1") == receipt
    shared_args = {**args, "analysisId": receipt["analysisId"]}
    listing = lambda: payload(client.call("codeperch_analysis_list", args))
    read = lambda **extra: payload(client.call("codeperch_analysis_read", {**shared_args, **extra}))
    requests = lambda **extra: payload(client.call("codeperch_analysis_requests", {**args, **extra}))
    waits = observe_wait_limits(port, args, client, wait_for)
    assert requests() == {"items": []}
    assert listing() == {"items": []}
    assert read() == {"error": "REVIEW_NOT_SHARED"}
    wait_for(lambda: click_command(run, xdo, "Share review with"), 30, "Review sharing action missing")
    wait_for(lambda: "public question" in screen().lower(), 30, "Redacted question prompt missing")
    xdo("key", "ctrl+a")
    xdo("type", "What does this reviewed location establish?")
    xdo("key", "Return")
    wait_for(lambda: "two minutes" in screen().lower(), 25, "Explicit review permission missing")
    assert listing() == {"items": []}
    observer = Client(port)
    observer.initialize()
    with ThreadPoolExecutor(max_workers=1) as worker:
        wake = worker.submit(observer.call, "codeperch_analysis_await", {**shared_args, "timeoutMs": 20000})
        time.sleep(0.15)
        assert not wake.done()
        wait_for(lambda: click_text(run, xdo, "Allow review access"), 12, "Review permission missing")
        items = payload(wake.result(timeout=5))["items"]
        assert len(items) == 1 and items[0]["analysisId"] == receipt["analysisId"]
        waits["wokeOnNativeApproval"] = True
    wait_for(lambda: len(listing()["items"]) == 1, 10, "Review not listed")
    assert listing()["items"][0]["analysisId"] == receipt["analysisId"]
    assert payload(client.call("codeperch_analysis_list", {**args, "cursor": "bad"})) == {"error": "STALE_CURSOR"}
    pending = json.loads(current.read_text())["requests"][0]
    identity = {"analysisId": receipt["analysisId"], "revision": 1, "questionId": "q1", "requestId": pending["requestId"]}
    assert requests() == {"items": [identity]}
    assert items == [identity]
    assert payload(client.call("codeperch_analysis_await", {**args, "cursor": "absent", "timeoutMs": 0})) == {"error": "STALE_CURSOR"}
    claim = lambda rid: payload(client.call("codeperch_analysis_claim", {**shared_args, "requestId": rid, "clientId": "fixture"}))
    assert claim(pending["requestId"]) == {"error": "WRITE_NOT_GRANTED"}
    assert requests(analysisId=receipt["analysisId"]) == {"items": [identity]}
    assert requests(analysisId="different") == {"items": []}
    assert requests(cursor="unrelated") == {"error": "STALE_CURSOR"}
    shared = read()
    assert pending["requestId"] not in json.dumps(shared)
    assert shared["review"]["questions"][0]["text"] == "What does this reviewed location establish?"
    assert shared["review"]["anchors"][0]["sha256"] == active["sha256"]
    assert not shared["truncated"] and question not in json.dumps(shared) and str(run) not in json.dumps(shared)
    scoped = read(questionId="q1")
    assert scoped["question"] == shared["review"]["questions"][0] and scoped["evidence"] == shared["review"]["evidence"]
    assert read(questionId="absent") == {"error": "INVALID_REFERENCE"}
    wait_for(lambda: click_command(run, xdo, "Cancel request"), 25, "Cancel request action missing")
    wait_for(lambda: requests() == {"items": []}, 10, "Cancelled request still exposed")
    wait_for(lambda: click_command(run, xdo, "Queue question"), 25, "Requeue action missing")
    def replacement():
        row = json.loads(current.read_text())["requests"][0]
        return row["requestId"] if row["state"] == "PENDING" and row["requestId"] != pending["requestId"] else None
    wait_for(replacement, 10, "New local request missing")
    assert requests() == {"items": []}
    wait_for(lambda: click_command(run, xdo, "Stop sharing reviews"), 30, "Review revocation missing")
    wait_for(lambda: not listing()["items"], 10, "Review remained listed")
    assert read() == {"error": "REVIEW_NOT_SHARED"}
    new_id = replacement()
    wait_for(lambda: click_command(run, xdo, "Share review with"), 30, "Reply sharing action missing")
    wait_for(lambda: "public question" in screen().lower(), 25, "Public question prompt missing")
    xdo("key", "ctrl+a")
    xdo("type", "Explain the cited source condition.")
    xdo("key", "Return")
    wait_for(lambda: "cited interpretation" in screen().lower(), 25, "One-reply permission missing")
    # 原生对话框初始焦点为取消，前一个按钮才授权一次回复。
    xdo("key", "shift+Tab", "space")
    wait_for(lambda: bool(requests()["items"]), 10, "Approved request missing")
    # 先选择另一行，再让客户端写回。随后从编辑器直接复制，以区分先前剪贴板中的两行。
    xdo("mousemove", "700", "165", "click", "1")
    time.sleep(0.4)
    xdo("key", "--delay", "160", "ctrl+Home", "Down", "Down", "Down", "Down", "Home", "shift+End")
    from threading import Barrier
    peer = Client(port)
    peer.initialize()
    def concurrent(op, first, second):
        gate = Barrier(2, timeout=6)
        def issue(connection, args):
            gate.wait()
            return payload(connection.call(op, args))
        with ThreadPoolExecutor(max_workers=2) as workers:
            a = workers.submit(issue, client, first)
            b = workers.submit(issue, peer, second)
            return a.result(), b.result()
    scope = {**shared_args, "requestId":new_id}
    claims = concurrent("codeperch_analysis_claim", {**scope, "clientId":"fixture-A"}, {**scope, "clientId":"fixture-B"})
    assert sum("leaseToken" in value for value in claims) == 1
    assert sum(value == {"error":"BUSY"} for value in claims) == 1
    lease = next(value for value in claims if "leaseToken" in value)
    assert set(lease) == {"leaseToken", "expiresAt", "baseRevision"} and lease["baseRevision"] == 1
    assert claim(new_id) == {"error": "BUSY"}
    wait_for(lambda: panel_visible("Claimed until"), 20, "Lease not visible")
    write = {**shared_args, "requestId": new_id, "leaseToken": lease["leaseToken"], "baseRevision": 1,
             "proposalId": "proposal-one", "kind": "finding", "evidenceId": "e1", "text": "This version requires exactly one updated row."}
    apply = lambda **extra: payload(client.call("codeperch_analysis_apply", {**write, **extra}))
    assert apply(evidenceId="foreign") == {"error": "INVALID_REFERENCE"}
    responses = concurrent("codeperch_analysis_apply", write, write)
    committed = [value for value in responses if "receiptId" in value]
    assert committed and all(value == committed[0] or value == {"error":"BUSY"} for value in responses)
    ack = committed[0]
    assert payload(peer.call("codeperch_analysis_apply", write)) == ack
    assert set(ack) == {"receiptId", "resultId", "revision"} and ack["revision"] == 2, ack
    wait_for(lambda: panel_visible("Client interpretation"), 25, "Cited interpretation absent")
    xdo("key", "ctrl+c")
    copied = subprocess.run(["java", str(helper)], text=True, capture_output=True, timeout=20, check=True)
    assert copied.stdout.strip() == "return affectedRows == 1;", copied.stdout
    saved = committed_review(current)
    assert saved["revision"] == 2 and saved["findings"][0]["id"] == ack["resultId"] and saved["findings"][0]["evidenceIds"] == ["e1"]
    assert lease["leaseToken"] not in current.read_text()
    assert apply() == ack and apply(text="Different proposal") == {"error": "REQUEST_CONFLICT"}
    wait_for(lambda: click_command(run, xdo, "Stop sharing reviews"), 30, "Reply revocation missing")
    assert apply() == ack
    return {"transport": "loopback Streamable HTTP", "client": "deterministic fixture 1", "actualAIClient": False,
            "mcpVersion": hello["protocolVersion"], "protocolVersion": capabilities["protocolVersion"],
            "tools": sorted(OPERATIONS), "scenarios": ["no grant", "native approval", "versioned projection",
            "missing project", "wrong project", "read-only rejection", "native write approval", "create", "replay",
            "changed payload", "consumed grant", "editor focus retained", "revoke", "receipt after revoke",
            "unshared review hidden", "reviewed projection", "stale cursor", "scoped question", "review access revoked"], "range": [4, 5],
            "await": waits, "created": receipt, "reply": {"receipt": ack, "citedEvidence": "e1", "readOnlyClaimRejected": True,
            "concurrentClaimants":2, "concurrentApplyRequests":2, "uniqueReceiptAfterRetry":True,
            "foreignEvidenceRejected": True, "editorFocusRetained": True, "replayAfterRevoke": True},
            "queue": {"approvedRequest": pending["requestId"], "replacement": new_id,
            "cancelledRequestHidden": True, "replacementNeedsApproval": True}}
