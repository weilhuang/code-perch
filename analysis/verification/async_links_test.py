"""核对真实 Future、复用的工作线程，以及 OTLP 原生 Link 的文件范围。"""
import hashlib
import json
import os
import re
import subprocess
from pathlib import Path

from method_recording_test import import_file
from recording_test import copied
from selection_test import click_text, open_tool_tab


def spans(document):
    return [s for group in document["resourceSpans"] for scope in group["scopeSpans"] for s in scope["spans"]]


def prepare(run, config):
    (config / "disabled_plugins.txt").write_text("com.intellij.mcpServer\nintellij.debuggerMcp\n")
    folder = run / "async-orders"
    log = subprocess.check_output(["java", "-cp", os.environ["CODEPERCH_TELEMETRY_CP"], "demo.AsyncOrders", str(folder)],
                                  timeout=60, text=True)
    threads = re.search(r"submitThread=(\d+) workers=\[(\d+), (\d+)\] values=\[1, 0\]", log)
    assert threads and threads[2] == threads[3] != threads[1]
    full = folder / "async.json"
    raw = json.loads(full.read_bytes())
    observed = spans(raw)
    assert len(observed) == 10
    linked, = [s for s in observed if s.get("links")]
    worker, = [s for s in observed if s["name"] == "execute" and not s.get("links")]
    relation, = linked["links"]
    target, = [s for s in observed if (s["traceId"], s["spanId"]) == (relation["traceId"], relation["spanId"])]
    assert linked["name"] == "execute" and target["name"] == "enqueue" and linked["traceId"] != target["traceId"]
    assert target["traceId"] != worker["traceId"] != linked["traceId"]
    assert "PRIVATE_ASYNC_LINK_SENTINEL" in full.read_text()
    assert max(int(s["endTimeUnixNano"]) for s in observed if s["name"] == "receivedFuture") <= min(
        int(s["startTimeUnixNano"]) for s in observed if s["name"] == "execute")
    for parent in (worker, linked):
        assert any(s["name"] == "completeFuture" and s["traceId"] == parent["traceId"]
                   and s.get("parentSpanId") == parent["spanId"] for s in observed)
    # 删除整个真实导出批次，只在派生文件中产生一个缺失的目标。
    kept = [batch for batch in raw["resourceSpans"] if target not in spans({"resourceSpans": [batch]})]
    cropped = {"resourceSpans": kept}
    assert len(spans(cropped)) == 9
    partial = folder / "missing-queue.json"
    partial.write_text(json.dumps(cropped))
    return {"linked": linked["spanId"], "workerTrace": linked["traceId"], "unlinked": worker["spanId"],
            "unlinkedTrace": worker["traceId"], "queueTrace": target["traceId"], "queueSpan": target["spanId"],
            "traces": sorted({s["traceId"] for s in observed}), "submitThread": int(threads[1]),
            "workerThread": int(threads[2]), "futureValues": [1, 0],
            "files": {path.name: hashlib.sha256(path.read_bytes()).hexdigest() for path in (full, partial)}}


def select_trace(run, xdo, screen, wait_for, facts, trace, span):
    if "demo.AsyncOrders.execute · " + span in copied(xdo, 1130, 322):
        return
    # 录制文件选择框下方是当前文件内的 trace 选择框。
    xdo("mousemove", "1358", "145", "click", "1")
    xdo("key", "--delay", "125", "Home", *(["Down"] * facts["traces"].index(trace)), "Return")
    def selected():
        text = copied(xdo, 1130, 322)
        if "demo.AsyncOrders.execute · " + span in text:
            return True
        screen()
        return False
    wait_for(selected, 25, "Selected worker trace did not open")


def verify(run, xdo, screen, wait_for, facts):
    open_tool_tab(run, xdo, wait_for, "Recordings")
    stored = run / "config/codeperch-analysis/projects"
    for name in ("async.json", "missing-queue.json", "async.json"):
        digest = facts["files"][name]
        import_file(run / "async-orders" / name, run, xdo, screen, wait_for)
        wait_for(lambda: digest in copied(xdo, 1130, 322), 35, "Imported async recording did not open")
        projection, = stored.glob("*/imports/OTLP_JSON-" + digest + ".json")
        raw = projection.read_text()
        saved = json.loads(raw)
        assert saved["schema"] in (4, 5, 6) and "PRIVATE_ASYNC_LINK_SENTINEL" not in raw
        links = [link for s in saved["spans"] for link in s.get("links", [])]
        assert links == [{"traceId": facts["queueTrace"], "spanId": facts["queueSpan"]}]
        select_trace(run, xdo, screen, wait_for, facts, facts["workerTrace"], facts["linked"])
        report = copied(xdo, 1130, 322)
        assert "Recorded span link" in report and facts["queueTrace"] in report and facts["queueSpan"] in report
        expected = "Target absent from this file" if name == "missing-queue.json" else "Target in this file · demo.AsyncOrders.enqueue"
        assert expected in report and "demo.AsyncOrders.completeFuture" in report
        if name == "async.json":
            wait_for(lambda: click_text(run, xdo, "Open linked span"), 25, "In-file target command missing")
            def target_selected():
                xdo("key", "ctrl+c")
                selected = subprocess.run(["java", str(Path(__file__).with_name("ReadSelection.java"))],
                                          capture_output=True, text=True, timeout=20)
                return selected.stdout == "demo.AsyncOrders.enqueue · " + facts["queueSpan"]
            wait_for(target_selected, 25, "Queue target was not selected")
        select_trace(run, xdo, screen, wait_for, facts, facts["unlinkedTrace"], facts["unlinked"])
        unlinked = copied(xdo, 1130, 322)
        assert "No parent or span link recorded" in unlinked and "Recorded span link" not in unlinked
        assert facts["queueSpan"] not in unlinked
    assert len(list(stored.glob("*/imports/OTLP_JSON-*.json"))) == 2
    return {**facts, "distinctImports": 2, "inspected": ["exact queue span selected", "absent target", "worker with no linkage"]}
