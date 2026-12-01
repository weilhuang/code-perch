"""从真实订单运行核对 A/C，独立编译另一构建，并导入无请求身份的 JFR 总量。"""
import hashlib
import json
import os
from pathlib import Path
import sqlite3
import subprocess

import provenance_test
from recording_test import copied, file_chooser
from selection_test import click_text


def digest(file):
    return hashlib.sha256(file.read_bytes()).hexdigest()


def prepare(run):
    cp = os.environ["CODEPERCH_TELEMETRY_CP"]
    other = run / "other-build"
    source_dir = other / "src/demo"
    source_dir.mkdir(parents=True)
    original = Path(__file__).resolve().parents[1] / "fixtures/order-telemetry/src/main/java/demo/OrderTelemetry.java"
    source = source_dir / original.name
    # 多出一行，并将新输入摘要编入主类。两个 JVM 后续分别计算实际加载的 class 摘要。
    source.write_bytes(original.read_bytes().replace(b"public final class OrderTelemetry {",
                                                     b"public final class OrderTelemetry {\n    // Other fixture build."))
    fixture_build = source_dir / "FixtureBuild.java"
    fixture_build.write_text('package demo; final class FixtureBuild { static final String SOURCE_SHA256 = "'
                             + digest(source) + '"; }')
    classes = other / "classes"
    classes.mkdir()
    subprocess.run(["javac", "--release", "21", "-g", "-cp", cp, "-d", classes, source, fixture_build], check=True)
    outputs = other / "reports"
    result = subprocess.check_output(["java", "-cp", str(classes) + os.pathsep + cp,
                                      "demo.OrderTelemetry", str(outputs)], text=True, timeout=90)
    foreign = outputs / "A.json"
    build = digest(classes / "demo/OrderTelemetry.class")
    assert any(line.endswith("OTLP_JSON " + build + " " + digest(foreign)) for line in result.splitlines())
    aggregate = other / "totals.jfr"
    subprocess.run(["java", Path(__file__).with_name("AggregateRecording.java"), aggregate], check=True, timeout=60)
    decoded = subprocess.check_output(["jfr", "print", "--json", "--events", "demo.CodePerchAggregate", aggregate], text=True)
    events = json.loads(decoded)["recording"]["events"]
    assert [e["values"]["completed"] for e in events] == [31, 72]
    return foreign, build, aggregate


def verify(inputs, reference, run, xdo, screen, wait_for, review_pointer=None):
    known = provenance_test.verify(inputs, run, xdo, screen, wait_for)
    launch = known["launch"]
    builds = {source["mainClassSha256"] for source in known["sources"]}
    foreign, foreign_build, aggregate = reference
    assert foreign_build not in builds and len(builds) == 1
    store = run / "config/codeperch-analysis/projects"

    def imported(path):
        wait_for(lambda: click_text(run, xdo, "Import OTLP JSON"), 30, "Recording import missing")
        wait_for(lambda: file_chooser(screen), 30, "Recording chooser missing")
        xdo("key", "ctrl+a")
        xdo("type", str(path))
        xdo("key", "Return")
        sha = digest(path)
        wait_for(lambda: sha in copied(xdo, 1130, 322), 40, "Imported recording not displayed")
        record, = store.glob("*/imports/*-" + sha + ".json")
        return json.loads(record.read_text()), copied(xdo, 1130, 322)

    c, display = imported(inputs / "C.json")
    root, = [span for span in c["spans"] if span["parentSpanId"] is None]
    assert root["status"] == 2 and launch["runId"] in display
    assert "rollback" in display and "recordReceipt" not in display
    compare = known["imports"]
    assert compare["C.json"]["rows"] == compare["A.json"]["rows"] == 1
    assert compare["B.json"]["rows"] == 0
    wait_for(lambda: click_text(run, xdo, "Compare observed traces"), 35, "Compare command missing")
    wait_for(lambda: "choose the otlp" in screen().lower(), 30, "Trace selector missing")
    hashes = sorted([compare[n]["sha256"] for n in ("A.json", "B.json", "C.json")] + [known["unboundEditedFile"]])
    xdo("key", "--delay", "150", "Home", *(["Down"] * hashes.index(compare["A.json"]["sha256"])), "Return")
    def actual_paths():
        text = copied(xdo, 1090, 430)
        return ("First difference in observed operations" in text and "A · rollback" in text
                and "B · commit" in text and all(compare[n]["sha256"] in text for n in ("A.json", "C.json")))
    pinned = {}
    if review_pointer is None:
        wait_for(actual_paths, 45, "Actual C/A commit and rollback comparison missing")
        xdo("key", "Escape")
    else:
        wait_for(lambda: "selected question" in screen().lower() or "pin observed" in screen().lower(),
                 35, "Verified comparison is not available for the selected question")
        from comparison_sites_test import pin
        pinned["comparisonSites"] = pin(review_pointer, run, xdo, wait_for, compare)
    with sqlite3.connect((inputs / "orders.sqlite").as_uri() + "?mode=ro", uri=True) as observer:
        states = observer.execute("SELECT tenant,id,state FROM orders ORDER BY tenant,id").fetchall()
    assert states == [("other", 1001, "PENDING"), ("training", 1001, "PAID"), ("training", 1002, "PENDING")]

    other, display = imported(foreign)
    assert "JVM identity unverified" in display and launch["runId"] not in display
    assert any(s["operation"] == "markPaid" for s in other["spans"])
    summary, display = imported(aggregate)
    counts = {e["name"]: e["observedCount"] for e in summary["eventTypes"] if e["observedCount"]}
    assert counts["demo.CodePerchAggregate"] == 2 and summary["spans"] == []
    assert "without request attribution" in display and "JVM identity unverified" in display
    assert "PRIVATE_AGGREGATE_SENTINEL" not in json.dumps(summary) and launch["runId"] not in display
    assert len(list(store.glob("*/runs/sources/*/*.json"))) == 4
    return {**pinned, "localClassSha256": builds.pop(), "localRun": launch["runId"], "foreignClassSha256": foreign_build,
            "foreignImport": other["fileSha256"], "foreignBinding": "UNVERIFIED",
            "aggregateFileSha256": summary["fileSha256"], "aggregateEvents": 2, "attributedRequests": 0,
            "attempts": compare, "cRootStatus": "ERROR", "cComparedToA": ["rollback", "commit"],
            "readOnlyStatesAfterEnd": states}
