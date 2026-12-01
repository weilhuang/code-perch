"""导入正式 OTLP 导出器和真实 JFR 生成的文件，在 IDEA 窗口复核字段及对照。"""
import hashlib
import json
import os
import subprocess
import time
from pathlib import Path

from selection_test import click_text, open_tool_tab


def prepare(run, config, include_rows=True):
    cp = os.environ['CODEPERCH_TELEMETRY_CP']
    inputs = run / "order-recordings"
    outcome = subprocess.check_output(["java", "-cp", cp, "demo.OrderTelemetry", str(inputs), *([] if include_rows else ["--omit-row-counts"])], text=True, timeout=90)
    assert "attempt=C" in outcome and "otherAfterEnd=PENDING" in outcome
    (config / "disabled_plugins.txt").write_text("com.intellij.mcpServer\nintellij.debuggerMcp\n")
    return inputs


def file_chooser(screen):
    current = screen().lower()
    return "file name" in current or ("look in" in current and "otlp json / jfr" in current)


def copied(xdo, x, y):
    xdo("mousemove", str(x), str(y), "click", "1", "key", "ctrl+a", "ctrl+c")
    r = subprocess.run(["java", str(Path(__file__).with_name("ReadSelection.java"))], text=True, capture_output=True, timeout=20)
    return r.stdout if r.returncode == 0 else ""


def verify(inputs, run, xdo, screen, wait_for, include_rows=True):
    open_tool_tab(run, xdo, wait_for, "Recordings")
    stored = run / 'config/codeperch-analysis/projects'
    artifacts = {}
    for filename in ('A.json', 'B.json', 'C.json', 'orders.jfr', 'B.json'):
        wait_for(lambda: click_text(run, xdo, "Import OTLP JSON"), 35, "Local import action missing")
        wait_for(lambda: file_chooser(screen), 30, "File chooser missing")
        xdo("key", "ctrl+a"); xdo("type", str(inputs/filename)); xdo("key", "Return")
        digest = hashlib.sha256((inputs/filename).read_bytes()).hexdigest()
        wait_for(lambda: digest in copied(xdo, 1130, 322), 35, "The recording was not displayed")
        matches = list(stored.glob("*/imports/*-" + digest + ".json")); assert len(matches) == 1
        data = json.loads(matches[0].read_text())
        assert 'PRIVATE_OTLP_SENTINEL' not in matches[0].read_text() and str(run) not in matches[0].read_text()
        if filename.endswith('.json'):
            assert len({s['traceId'] for s in data['spans']}) == 1
            root = next(s for s in data['spans'] if s['parentSpanId'] is None)
            assert all(s == root or s['parentSpanId'] == root['spanId'] for s in data['spans'])
            rows = next(s['rows'] for s in data['spans'] if s['operation']=='markPaid')
            if include_rows:
                assert rows == (0 if filename == 'B.json' else 1)
            else:
                assert rows is None and "app.order.rows_affected" not in (inputs / filename).read_text()
            display = copied(xdo, 1130, 322)
            if include_rows: assert f'app.order.rows_affected = {rows}' in display
            else: assert 'app.order.rows_affected =' not in display
            if filename == 'C.json': assert 'rollback' in display
            artifacts[filename] = {'sha256':digest,'spans':len(data['spans']),'rows':rows,'traceId':root['traceId']}
        else:
            actual = next(t for t in data['eventTypes'] if t['name']=='demo.CodePerchOrderStep')
            assert actual['observedCount']==10 and not data['spans']
            assert '10' in copied(xdo, 1130, 322)
            artifacts[filename] = {'sha256':digest,'observedSteps':10,'requestAttribution':False}
    assert len(list(stored.glob('*/imports/*.json'))) == 4
    wait_for(lambda: click_text(run, xdo, 'Compare observed traces'), 30, 'Trace comparison missing')
    wait_for(lambda: 'choose the otlp' in screen().lower(), 30, 'Comparison selector missing')
    hashes = sorted(artifacts[n]['sha256'] for n in ('A.json','B.json','C.json'))
    xdo('key', '--delay', '100', 'Home', *(['Down'] * hashes.index(artifacts['A.json']['sha256'])), 'Return')
    if include_rows:
        wait_for(lambda: 'reported update' in screen().lower() or 'pin observed difference' in screen().lower(),
                 45, 'Row-count comparison missing')
    else:
        def path_only():
            text = copied(xdo, 1000, 396)
            return (all(artifacts[n]['sha256'] in text for n in ('A.json', 'B.json')) and
                    'First difference in observed operations' in text and 'Update count evidence is missing' in text and
                    'recordReceipt' in text and 'reported update counts' not in text)
        wait_for(path_only, 45, 'Missing-count comparison was not limited to the observed receipt path')
    assert artifacts['B.json']['traceId'] != artifacts['A.json']['traceId']
    return artifacts


def reopen(run, xdo, screen, wait_for):
    open_tool_tab(run, xdo, wait_for, "Recordings")
    wait_for(lambda: 'JVM identity unverified' in copied(xdo, 1130, 322), 30, 'Unbound recording history missing')
    assert len(list((run/'config/codeperch-analysis/projects').glob('*/imports/*.json'))) == 4


def verify_missing_batch(inputs, run, xdo, screen, wait_for):
    reports = verify(inputs, run, xdo, screen, wait_for)
    xdo("key", "Escape")
    payload = json.loads((inputs / "A.json").read_text())
    batches = payload["resourceSpans"]
    # 自建导出器每个批次一个 span；只删 markPaid 批，保留真实父 span 的声明。
    missing = [batch for batch in batches if batch["scopeSpans"][0]["spans"][0]["name"] == "markPaid"]
    assert len(missing) == 1
    batches.remove(missing[0])
    edited = inputs / "omitted.json"
    edited.write_text(json.dumps(payload))
    digest = hashlib.sha256(edited.read_bytes()).hexdigest()
    wait_for(lambda: click_text(run, xdo, "Import OTLP JSON"), 35, "Import command missing")
    wait_for(lambda: file_chooser(screen), 30, "File chooser missing")
    xdo("key", "ctrl+a")
    xdo("type", str(edited))
    xdo("key", "Return")
    def displayed():
        text = copied(xdo, 1130, 322)
        return digest in text and "Root reported 3 descendants. This trace contains 2 other spans." in text
    wait_for(displayed, 35, "Declared and observed counts missing")
    wait_for(lambda: click_text(run, xdo, "Compare observed traces"), 30, "Compare missing")
    wait_for(lambda: "choose the otlp" in screen().lower(), 30, "Recording selection missing")
    hashes = sorted([reports[name]["sha256"] for name in ("A.json", "B.json", "C.json")] + [digest])
    xdo("key", "--delay", "120", "Home", *(["Down"] * hashes.index(reports["A.json"]["sha256"])), "Return")
    def incomplete():
        detail = copied(xdo, 1090, 430)
        return "First difference unknown." in detail and digest in detail and reports["A.json"]["sha256"] in detail
    wait_for(incomplete, 40, "Missing batch did not yield unknown for both selected files")
    return {"fullFileSha256":reports["A.json"]["sha256"], "partialFileSha256":digest,
            "removedBatch":"markPaid", "reportedDescendants":3, "observedDescendants":2, "comparison":"INCOMPLETE_TRACE"}
