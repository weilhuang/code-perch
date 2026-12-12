"""从标准 Link 比较两端同域采样，再从真实编辑器复制已核验的提交行。"""
import copy
import hashlib
import json
from pathlib import Path
import shutil
import subprocess
import uuid

import async_links_test
from method_recording_test import import_file
from recording_test import copied
from selection_test import click_text, open_tool_tab


def fields(span):
    return {a["key"]: a["value"] for a in span["attributes"]}


def prepare(run, project, config):
    facts = async_links_test.prepare(run, config)
    source = Path(__file__).resolve().parents[1] / "fixtures/order-telemetry/src/main/java/demo/AsyncOrders.java"
    shutil.copyfile(source, project / "src/main/java/demo/AsyncOrders.java")
    series = run / "async-orders"
    full = json.loads((series / "async.json").read_bytes())

    def span(data, span_id):
        return next(s for s in async_links_test.spans(data) if s["spanId"] == span_id)

    worker, queue = fields(span(full, facts["linked"])), fields(span(full, facts["queueSpan"]))
    sha = hashlib.sha256(source.read_bytes()).hexdigest()
    assert all(a["app.fixture.source_sha256"]["stringValue"] == sha for a in (worker, queue))
    assert worker["app.fixture.nano_clock"] == queue["app.fixture.nano_clock"]
    nanos = int(worker["app.fixture.elapsed_ns"]["intValue"]) - int(queue["app.fixture.elapsed_ns"]["intValue"])
    assert nanos >= 0
    lines = source.read_text().splitlines()
    at = int(queue["app.fixture.call_line"]["intValue"])
    assert lines[at - 1].strip() == "var submitted = clock.sample();"
    assert lines[int(worker["app.fixture.call_line"]["intValue"]) - 1].strip() == "var entered = clock.sample();"

    # 两个派生反例各只更改一个已记录字段，完整文件仍来自真实 SDK。
    for name, identity, key, substitute in (
            ("mixed-clock", facts["linked"], "app.fixture.nano_clock", str(uuid.uuid4())),
            ("changed-source", facts["queueSpan"], "app.fixture.source_sha256", "0" * 64)):
        variant = copy.deepcopy(full)
        fields(span(variant, identity))[key]["stringValue"] = substitute
        (series / (name + ".json")).write_text(json.dumps(variant))
    return facts, {"clock": queue["app.fixture.nano_clock"]["stringValue"], "nanos": nanos, "sourceSha256": sha,
                   "submissionLine": at, "sourceText": lines[at - 1]}


def verify(run, xdo, screen, wait_for, prepared):
    facts, sample = prepared
    open_tool_tab(run, xdo, wait_for, "Recordings")
    digests = {}
    for name in ("mixed-clock", "changed-source", "async"):
        file = run / "async-orders" / (name + ".json")
        digest = hashlib.sha256(file.read_bytes()).hexdigest()
        digests[name] = digest
        import_file(file, run, xdo, screen, wait_for)
        wait_for(lambda: digest in copied(xdo, 1130, 322), 35, "The timing recording did not open")
        async_links_test.select_trace(run, xdo, screen, wait_for, facts, facts["workerTrace"], facts["linked"])
        text = copied(xdo, 1130, 322)
        assert "Target in this file · demo.AsyncOrders.enqueue" in text
        duration = "Submission sample to worker entry · " + str(sample["nanos"]) + " ns"
        if name != "async":
            assert "Elapsed time unavailable for these samples" in text and duration not in text
        else:
            assert duration in text
        if name == "mixed-clock":
            continue
        wait_for(lambda: click_text(run, xdo, "Open linked span"), 25, "Queue link unavailable")
        wait_for(lambda: click_text(run, xdo, "Open submission source line"), 25, "Recorded source action unavailable")
        if name == "changed-source":
            wait_for(lambda: "SOURCE_DRIFT" in screen().upper().replace(" ", "_"), 25, "Source drift was not reported")
            xdo("key", "Escape")
        else:
            def selected():
                xdo("key", "ctrl+c")
                result = subprocess.run(["java", str(Path(__file__).with_name("ReadSelection.java"))],
                                        text=True, capture_output=True, timeout=20)
                return result.stdout == sample["sourceText"]
            wait_for(selected, 25, "Recorded submission line was not selected in the Java editor")
    files = list((run / "config/codeperch-analysis/projects").glob("*/imports/OTLP_JSON-*.json"))
    assert len(files) == 3 and all(json.loads(p.read_bytes())["schema"] in (5, 6) for p in files)
    return {**sample, "digests": digests, "worker": facts["linked"], "queue": facts["queueSpan"],
            "checked": ["mixed-clock unknown", "changed-source refused", "compiled submission line selected"]}
