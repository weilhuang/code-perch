"""同一 IDE、同一 MCP 会话，区分两个同相对路径的自建项目。"""
import hashlib
import json
import shutil
import subprocess

import mcp_test
from selection_test import click_text


def verify(sdk, project, run, env, xdo, screen, wait_for, port):
    peer = run / "order-peer"
    relative = "src/main/java/demo/ReceiptPolicy.java"
    shutil.copytree(project / "src", peer / "src")
    source = peer / relative
    old = source.read_text()
    assert "affectedRows == 1" in old
    source.write_text(old.replace("affectedRows == 1", "affectedRows == 2"))
    client = mcp_test.Client(port)
    client.initialize()
    names = {t["name"] for t in client.rpc("tools/list", {})["result"]["tools"]}
    assert names == mcp_test.OPERATIONS

    def call(name, target, **fields):
        return mcp_test.payload(client.call("codeperch_analysis_" + name, {"projectPath": str(target), **fields}))

    def windows(name):
        found = subprocess.run(["xdotool", "search", "--onlyvisible", "--name", name], capture_output=True, text=True)
        return found.stdout.split()

    first = windows(project.name)
    assert first, "First project frame missing"
    def grant(target):
        # 仅在项目窗口已确认时操纵编辑器。
        source = mcp_test.share_selection(sdk, target, run, env, xdo, screen, wait_for)
        wait_for(lambda: "selectionId" in call("context", target), 20, "Selection grant unavailable")
        value = call("context", target)
        assert value["path"] == relative and value["fromLine"] == 4 and value["toLine"] == 5
        assert value["sha256"] == hashlib.sha256(source.read_bytes()).hexdigest()
        return value

    a = grant(project)
    other = subprocess.Popen([sdk / "bin/idea", peer], env=env, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
    try:
        def second_window():
            if windows(peer.name): return True
            if "new window" in screen().lower():
                click_text(run, xdo, "New Window")
            return False
        wait_for(second_window, 65, "Second project frame missing")
        assert set(first).isdisjoint(windows(peer.name)) and windows(project.name)
        def loaded():
            try:
                return call("context", project) == a and call("context", peer) == {"error":"STALE_SELECTION"}
            except (KeyError, AssertionError):
                return False
        wait_for(loaded, 45, "Both real projects were not routed")

        assert call("context", peer) == {"error":"STALE_SELECTION"}
        b = grant(peer)
        assert a == call("context", project) and b == call("context", peer)
        assert a["sha256"] != b["sha256"] and a["selectionId"] != b["selectionId"]
        for path, foreign in ((project, b), (peer, a)):
            rejected = call("create", path, selectionId=foreign["selectionId"], clientRequestId="cross-project", question="Fixture?")
            assert rejected == {"error":"STALE_SELECTION"}, rejected
        for args in ({}, {"projectPath": str(run / "unopened")}):
            answer = json.dumps(client.call("codeperch_analysis_context", args))
            assert all(v["selectionId"] not in answer and v["sha256"] not in answer for v in (a, b))
        assert not list((run / "config/codeperch-analysis/projects").glob("*/analyses/*/current"))
        return {"sameNativeSession": True, "visibleProjectFrames": 2, "relativePath":relative,
                "firstSourceSha256":a["sha256"], "secondSourceSha256":b["sha256"],
                "foreignSelectionInBothDirections":"STALE_SELECTION", "crossProjectWrites":0}
    finally:
        if other.poll() is None:
            other.terminate()
            other.wait(timeout=10)
