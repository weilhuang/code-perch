"""用独立 JDK 25 产生原生方法事件，核对 IDEA 文件导入、旧投影升级和重开。"""
import hashlib
import json
import os
from pathlib import Path
import subprocess

from recording_test import copied, file_chooser
from selection_test import click_text, open_tool_tab


def prepare(run, config):
    jdk = Path(os.environ["CODEPERCH_JFR25_HOME"])
    sources = Path(__file__).resolve().parent
    classes = run / "method-classes"
    classes.mkdir()
    subprocess.run(["javac", "--release", "21", "-d", classes, sources / "ReceiptMethodRecording.java",
                    sources.parent / "fixtures/order-review/src/main/java/demo/ReceiptPolicy.java"], check=True)
    (config / "disabled_plugins.txt").write_text("com.intellij.mcpServer\nintellij.debuggerMcp\n")
    facts = {}
    for mode in ("both", "timing"):
        output = run / (mode + ".jfr")
        truth = subprocess.check_output([jdk / "bin/java", "-cp", classes, "demo.ReceiptMethodRecording", output, mode], text=True, timeout=40)
        assert "target=25" in truth and "inWindow=3 accepted=1 before=1 after=1" in truth
        file = subprocess.check_output([jdk / "bin/jfr", "print", "--json", "--events", "jdk.MethodTrace,jdk.MethodTiming", output], timeout=40)
        events = json.loads(file)["recording"]["events"]
        def target(event):
            m = event["values"]["method"]
            return (m["type"]["name"], m["name"], m["descriptor"]) == ("demo/ReceiptPolicy", "shouldRecord", "(I)Z")
        selected = [e for e in events if target(e)]
        assert any(e["values"]["method"]["name"] == "unselectedFixtureMethod" for e in events)
        traces = sum(e["type"] == "jdk.MethodTrace" for e in selected)
        timings = [e["values"]["invocations"] for e in selected if e["type"] == "jdk.MethodTiming"]
        assert traces == (3 if mode == "both" else 0) and len(timings) >= 2 and timings[-1] == 3
        facts[mode] = {"sha256":hashlib.sha256(output.read_bytes()).hexdigest(), "targetRuntime":truth.split()[0][7:],
                       "traceEvents":traces, "timingSamples":len(timings), "latestCounter":timings[-1],
                       "callsInsideWindow":3, "acceptedByPolicy":1, "otherSymbolPresentInFile":True}
    return facts


def import_file(path, run, xdo, screen, wait_for):
    wait_for(lambda: click_text(run, xdo, "Import OTLP JSON"), 30, "File import action missing")
    wait_for(lambda: file_chooser(screen), 30, "Recording chooser missing")
    xdo("key", "ctrl+a")
    xdo("type", str(path))
    xdo("key", "Return")


def verify(run, xdo, screen, wait_for, facts):
    open_tool_tab(run, xdo, wait_for, "Recordings")
    projects = run / "config/codeperch-analysis/projects"
    for mode in ("both", "timing", "both"):
        f = facts[mode]
        import_file(run / (mode + ".jfr"), run, xdo, screen, wait_for)
        def visible():
            value = copied(xdo, 1130, 322)
            return (f["sha256"] in value and "Latest invocation counter 3" in value
                    and "JVM identity unverified" in value and "demo.ReceiptPolicy.shouldRecord(I)Z" in value
                    and ("Method trace records 3" in value) == (mode == "both") and "unselectedFixtureMethod" not in value)
        wait_for(visible, 35, "Method evidence missing from recording pane")
        projection, = projects.glob("*/imports/JFR-" + f["sha256"] + ".json")
        raw = projection.read_text()
        r = json.loads(raw)
        assert r["schema"] in (2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12) and not r["spans"] and "unselectedFixtureMethod" not in raw
        counts = {t["name"]:t["receiptMethod"] for t in r["eventTypes"] if t.get("receiptMethod")}
        timing, = counts["jdk.MethodTiming"]
        assert timing["records"] == f["timingSamples"] and timing["latestInvocations"] == f["latestCounter"]
        if mode == "both":
            trace, = counts["jdk.MethodTrace"]
            assert trace["records"] == f["traceEvents"] and trace.get("latestInvocations") is None
            assert (trace["classId"], trace["loaderId"]) == (timing["classId"], timing["loaderId"])
        else:
            assert set(counts) == {"jdk.MethodTiming"}
        f["classId"] = timing["classId"]
        f["loaderId"] = timing["loaderId"]
        f["lastTimingAt"] = timing["latestAt"]
    assert len(list(projects.glob("*/imports/JFR-*.json"))) == 2
    return facts


def prepare_legacy(run, facts):
    files = sorted((run / "config/codeperch-analysis/projects").glob("*/imports/JFR-*.json"))
    first = files[0]
    raw = json.loads(first.read_text())
    raw["schema"] = 1
    for event in raw["eventTypes"]:
        event.pop("receiptMethod", None)
        event.pop("moreDefinitions", None)
    first.write_text(json.dumps(raw))
    return next(mode for mode, fact in facts.items() if fact["sha256"] == raw["fileSha256"])


def reopen(run, xdo, screen, wait_for, facts, legacy):
    open_tool_tab(run, xdo, wait_for, "Recordings")
    digest = facts[legacy]["sha256"]
    def previous_projection():
        text = copied(xdo, 1130, 322)
        return digest in text and "jdk.MethodTiming" in text and "Latest invocation counter" not in text
    wait_for(previous_projection, 30, "Legacy file projection did not reopen")
    import_file(run / (legacy + ".jfr"), run, xdo, screen, wait_for)
    wait_for(lambda: "Latest invocation counter 3" in copied(xdo, 1130, 322), 30, "Original recording did not upgrade its projection")
    paths = sorted((run / "config/codeperch-analysis/projects").glob("*/imports/JFR-*.json"))
    actual = json.loads(paths[0].read_text())["schema"]
    assert len(paths) == 2 and actual in (2, 3, 4, 5, 6, 7)
    return {"reopenedSchema":1, "reimportedSchema":actual, "sameFileSha256":digest, "distinctImports":2}
