"""导入正式 OTLP 导出器和真实 JFR 生成的文件，在 IDEA 窗口复核字段及对照。"""
import hashlib
import json
import os
import subprocess
import time
from pathlib import Path

from selection_test import click_text


def prepare(run, config):
    cp = os.environ['CODEPERCH_TELEMETRY_CP']
    inputs = run / "order-recordings"
    outcome = subprocess.check_output(["java", "-cp", cp, "demo.OrderTelemetry", str(inputs)], text=True, timeout=90)
    assert "attempt=C" in outcome and "otherAfterEnd=PENDING" in outcome
    (config / "disabled_plugins.txt").write_text("com.intellij.mcpServer\nintellij.debuggerMcp\n")
    return inputs


def copied(xdo, x, y):
    xdo("mousemove", str(x), str(y), "click", "1", "key", "ctrl+a", "ctrl+c")
    r = subprocess.run(["java", str(Path(__file__).with_name("ReadSelection.java"))], text=True, capture_output=True, timeout=20)
    return r.stdout if r.returncode == 0 else ""


def verify(inputs, run, xdo, screen, wait_for):
    wait_for(lambda: click_text(run, xdo, "Recordings"), 40, "Recordings tab missing")
    stored = run / 'config/codeperch-analysis/projects'
    artifacts = {}
    for filename in ('A.json', 'B.json', 'C.json', 'orders.jfr', 'B.json'):
        wait_for(lambda: click_text(run, xdo, "Import OTLP JSON"), 35, "Local import action missing")
        wait_for(lambda: 'file name' in screen().lower(), 30, "File chooser missing")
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
            assert rows == (0 if filename == 'B.json' else 1)
            display = copied(xdo, 1130, 322)
            assert f'app.order.rows_affected = {rows}' in display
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
    wait_for(lambda: 'reported update' in screen().lower() or 'pin observed difference' in screen().lower(),
             45, 'Row-count comparison missing')
    assert artifacts['B.json']['traceId'] != artifacts['A.json']['traceId']
    return artifacts


def reopen(run, xdo, screen, wait_for):
    wait_for(lambda: click_text(run, xdo, 'Recordings'), 30, 'Recordings tab missing after restart')
    wait_for(lambda: 'JVM identity unverified' in copied(xdo, 1130, 322), 30, 'Unbound recording history missing')
    assert len(list((run/'config/codeperch-analysis/projects').glob('*/imports/*.json'))) == 4
