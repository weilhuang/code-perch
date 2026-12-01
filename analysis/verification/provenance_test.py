"""从 IDEA 启动独立的 SQLite/OTLP/JFR 夹具，从磁盘导入并核实来源回执。"""
import hashlib
import json
import os
from pathlib import Path
import shutil
from xml.sax.saxutils import escape

import local_run_test
import recording_test
from selection_test import click_text, open_tool_tab


def prepare(project, config, destination="reports"):
    local_run_test.prepare(project, config)
    source = Path(__file__).resolve().parents[1] / "fixtures/order-telemetry/src/main/java/demo/OrderTelemetry.java"
    shutil.copyfile(source, project / "src/main/java/demo/OrderTelemetry.java")
    deps = []
    libs = project / "telemetry-libs"
    libs.mkdir()
    for entry in os.environ["CODEPERCH_TELEMETRY_CP"].split(os.pathsep):
        path = Path(entry)
        if path.is_file() and path.suffix == ".jar":
            shutil.copyfile(path, libs / path.name)
            deps.append(f'<root url="jar://$MODULE_DIR$/telemetry-libs/{escape(path.name)}!/"/>')
        elif (path / "demo/OrderTelemetry.class").is_file():
            shutil.copytree(path / "demo", project / "classes/demo", dirs_exist_ok=True)
    assert (project / "classes/demo/OrderTelemetry.class").is_file()
    module = project / "fixture.iml"
    deps = '<orderEntry type="module-library"><library name="telemetry"><CLASSES>' + ''.join(deps) + '</CLASSES></library></orderEntry>'
    module.write_text(module.read_text().replace("</component>", deps + "</component>"))
    launch = project / ".idea/runConfigurations/Fixture.xml"
    launch.write_text(launch.read_text().replace("demo.LocalRunFixture", "demo.OrderTelemetry").replace(
        '<module name="fixture"/>', f'<module name="fixture"/><option name="PROGRAM_PARAMETERS" value="{escape(destination)}"/>'))
    return project / destination


def verify(inputs, run, xdo, screen, wait_for, review_pointer=None, project=None):
    local_run_test.open_runs(run, xdo, wait_for)
    wait_for(lambda: click_text(run, xdo, "Record local Java launches"), 35, "Launch consent missing")
    wait_for(lambda: click_text(run, xdo, "Verify file receipts"), 35, "File receipt consent missing")
    xdo("key", "shift+F10")
    store = run / "config/codeperch-analysis/projects"
    def witnesses(): return list(store.glob("*/runs/sources/*/*.json"))
    wait_for(lambda: len(witnesses()) == 4, 90, "Four verified fixture receipts missing")
    launch = json.loads(next(store.glob("*/runs/*.json")).read_text())["launch"]
    actual_build = hashlib.sha256(((project or inputs.parent) / "classes/demo/OrderTelemetry.class").read_bytes()).hexdigest()
    records = [json.loads(path.read_text()) for path in witnesses()]
    for record in records:
        assert record["runId"] == launch["runId"] and record["pid"] == launch["pid"]
        assert record["mainClassSha256"] == actual_build
    evidence = recording_test.verify(inputs, run, xdo, screen, wait_for)
    assert {r["fileSha256"] for r in records} == {r["sha256"] for r in evidence.values()}
    if review_pointer is None:
        xdo("key", "Escape")
    else:
        from selection_test import committed_review
        wait_for(lambda: "selected question" in screen().lower(), 35, "Comparison target missing")
        # 对话框默认聚焦取消，Shift+Tab 聚焦其左侧的固定按钮。
        xdo("key", "--delay", "180", "shift+Tab", "space")
        wait_for(lambda: committed_review(review_pointer)["revision"] == 2, 35, "Observation did not reach the review")
        review = committed_review(review_pointer)
        assert review["schemaVersion"] == 3 and review["findings"][0]["status"] == "OBSERVED"
        evidence_id = review["findings"][0]["evidenceIds"][0]
        observed = next(e for e in review["evidence"] if e["id"] == evidence_id)
        assert observed["comparison"]["leftRows"] == 0 and observed["comparison"]["rightRows"] == 1
        basis = json.loads((review_pointer.parent / "comparisons" / (evidence_id + ".json")).read_text())
        for side, name in (("left", "B.json"), ("right", "A.json")):
            assert basis[side]["runId"] == launch["runId"] and basis[side]["traceId"] == evidence[name]["traceId"]
            assert basis[side]["importId"].endswith(evidence[name]["sha256"])
    wait_for(lambda: launch["runId"] in recording_test.copied(xdo, 1130, 322), 30, "Bound run missing in trace panel")
    # 相同 traceId、时钟、主体，但字节摘要不同，不能继承运行回执。
    edited = inputs / "edited.json"
    edited.write_bytes((inputs / "A.json").read_bytes() + b"\n")
    wait_for(lambda: click_text(run, xdo, "Import OTLP JSON"), 30, "Import entry missing")
    wait_for(lambda: recording_test.file_chooser(screen), 30, "File chooser missing")
    xdo("key", "ctrl+a"); xdo("type", str(edited)); xdo("key", "Return")
    edited_hash = hashlib.sha256(edited.read_bytes()).hexdigest()
    def independent():
        text = recording_test.copied(xdo, 1130, 322)
        return edited_hash in text and "JVM identity unverified" in text and launch["runId"] not in text
    wait_for(independent, 35, "Modified file inherited a run binding")
    assert len(witnesses()) == 4
    pinned = {} if review_pointer is None else {"analysisId":review["analysisId"],"revision":review["revision"],
            "observed":observed,"privateBasis":basis}
    return {"pinned":pinned, "launch": launch, "sources": records, "imports": evidence, "unboundEditedFile": edited_hash}


def reopen(run, xdo, wait_for, prior):
    open_tool_tab(run, xdo, wait_for, "Recordings")
    wait_for(lambda: prior["launch"]["runId"] in recording_test.copied(xdo, 1130, 322), 35, "Persisted run binding missing")
