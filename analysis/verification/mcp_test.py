"""从隔离回环客户端调用 IDEA 自带的 MCP，客户端仅调用这两个 CodePerch 工具。"""
import http.client
import json
import socket
import subprocess
import time

from selection_test import click_text

OPERATIONS = {"codeperch_analysis_capabilities", "codeperch_analysis_context"}


def prepare(config):
    with socket.socket() as sock:
        sock.bind(("127.0.0.1", 0))
        port = sock.getsockname()[1]
    options = config / "options"
    options.mkdir(exist_ok=True)
    (options / "mcpServer.xml").write_text(f'''<application><component name="McpServerSettings">
        <option name="enableMcpServer" value="true"/>
        <option name="mcpServerPort" value="{port}"/>
    </component></application>''')
    (options / "mcpToolFilter.xml").write_text('''<application><component name="McpToolFilterSettings">
        <option name="toolsFilter" value="-*,+org.codeperch.analysis.idea.ReviewTools.*"/>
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
        conn = http.client.HTTPConnection("127.0.0.1", self.port, timeout=12)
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
                        if data.get("id") == self.sequence:
                            return data
                raise RuntimeError("No matching MCP response")
            return json.loads(response.read(65536))
        finally:
            conn.close()

    def call(self, name, args):
        assert name in OPERATIONS, name
        return self.rpc("tools/call", {"name": name, "arguments": args})


def payload(reply):
    result = reply["result"]
    assert not result.get("isError"), result
    value = json.loads(result["content"][0]["text"])
    return json.loads(value) if isinstance(value, str) else value


def verify(sdk, project, run, env, xdo, screen, wait_for, port):
    client = Client(port)
    hello = client.rpc("initialize", {"protocolVersion": "2025-06-18", "capabilities": {},
                                      "clientInfo": {"name": "CodePerch fixture", "version": "1"}})["result"]
    client.rpc("notifications/initialized", {}, True)
    tools = client.rpc("tools/list", {})["result"]["tools"]
    names = {item["name"] for item in tools}
    if (sdk / "build.txt").read_text().strip().startswith("IU-263."):
        assert names == OPERATIONS | {"execute_tool"}, names
        args = {"projectPath": str(project)}
        advertised = payload(client.call("codeperch_analysis_capabilities", args))
        assert advertised["operations"] == ["codeperch_analysis_capabilities"]
        assert advertised["missing"] == "RESTRICTED_TOOL_CATALOG_UNVERIFIED"
        assert payload(client.call("codeperch_analysis_context", args)) == {"error": "UNSUPPORTED"}
        return {"selectionSharing": "UNSUPPORTED", "reason": advertised["missing"], "nativeCatalog": sorted(names),
                "grantIssued": False, "actualAIClient": False}
    assert names == OPERATIONS, names
    args = {"projectPath": str(project)}
    capabilities = payload(client.call("codeperch_analysis_capabilities", args))
    assert capabilities["schemaVersion"] == 1 and set(capabilities["operations"]) == OPERATIONS
    context = lambda: payload(client.call("codeperch_analysis_context", args))
    assert context() == {"error": "STALE_SELECTION"}
    source = project / "src/main/java/demo/ReceiptPolicy.java"
    subprocess.run([sdk / "bin/idea", "--line", "4", str(source)], env=env, capture_output=True, timeout=40, check=True)
    wait_for(lambda: "ReceiptPolicy" in screen(), 35, "No fixture editor")
    def select():
        xdo("mousemove", "700", "165", "click", "1")
        xdo("key", "--delay", "120", "ctrl+Home", "Down", "Down", "Down", "shift+Down", "shift+End", "Menu")
        time.sleep(0.7)
        if click_text(run, xdo, "Share selection location"):
            return True
        xdo("key", "Escape")
        return False
    wait_for(select, 30, "Missing share action")
    wait_for(lambda: "two minutes" in screen().lower(), 30, "No grant preview")
    xdo("key", "Return")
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
    xdo("mousemove", "700", "165", "click", "3")
    wait_for(lambda: click_text(run, xdo, "selection access"), 25, "No revoke action")
    wait_for(lambda: context() == {"error": "STALE_SELECTION"}, 15, "Grant survived revoke")
    return {"transport": "loopback Streamable HTTP", "client": "deterministic fixture 1", "actualAIClient": False,
            "mcpVersion": hello["protocolVersion"], "protocolVersion": capabilities["protocolVersion"],
            "tools": sorted(OPERATIONS), "scenarios": ["no grant", "native approval", "versioned projection",
            "missing project", "wrong project", "revoke"], "range": [4, 5]}
