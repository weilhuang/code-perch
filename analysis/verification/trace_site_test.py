"""从单份已核验的订单 OTLP 打开对应的 Java 调用行。"""
import hashlib
import json
from pathlib import Path
import shutil
import subprocess
import time
import xml.etree.ElementTree as ET

from library_follow_test import selection
from local_run_test import open_runs
from recording_test import copied, file_chooser
from selection_test import click_text, open_tool_tab


def prepare(project, config):
    from provenance_test import prepare as prepare_order
    output = prepare_order(project, config)
    # 补齐订单源文件在 IDE 解析时所用的 JDK 模块和 Gradle 生成的编译输入。
    table = config / "options/jdk.table.xml"
    xml = ET.parse(table)
    roots = xml.find(".//classPath/root")
    base = roots.find("root").get("url")
    for module in ("java.sql", "java.logging", "java.transaction.xa", "jdk.jfr"):
        ET.SubElement(roots, "root", type="simple", url=base.replace("!/java.base", "!/" + module))
    xml.write(table, encoding="utf-8")
    generated = Path(__file__).resolve().parents[1] / "fixtures/order-telemetry/build/generated/sources/fixture/demo/FixtureBuild.java"
    shutil.copyfile(generated, project / "src/main/java/demo/FixtureBuild.java")
    return output


def capture(run, name):
    subprocess.run(["import", "-window", "root", str(run / (name + ".png"))], check=True)


def load(path, run, xdo, screen, wait_for):
    wait_for(lambda: click_text(run, xdo, "Import OTLP JSON"), 30, "Import entry missing")
    wait_for(lambda: file_chooser(screen), 30, "File chooser missing")
    xdo("key", "ctrl+a")
    xdo("type", str(path))
    xdo("key", "Return")
    digest = hashlib.sha256(path.read_bytes()).hexdigest()
    wait_for(lambda: digest in copied(xdo, 1130, 322), 35, "File not selected")
    return digest


def verify(project, inputs, run, xdo, screen, wait_for):
    open_runs(run, xdo, wait_for)
    wait_for(lambda: click_text(run, xdo, "Record local Java launches"), 35, "Run consent missing")
    wait_for(lambda: click_text(run, xdo, "Verify file receipts"), 35, "File consent missing")
    xdo("key", "shift+F10")
    store = run / "config/codeperch-analysis/projects"
    wait_for(lambda: len(list(store.glob("*/runs/sources/*/*.json"))) == 4, 90, "Missing receipts")
    launch = json.loads(next(store.glob("*/runs/*.json")).read_text())["launch"]
    capture(run, "01-run")
    open_tool_tab(run, xdo, wait_for, "Recordings")
    digest = load(inputs / "A.json", run, xdo, screen, wait_for)
    source, = store.glob("*/runs/sources/OTLP_JSON-" + digest + "/*.json")
    witness = json.loads(source.read_text())
    assert witness["runId"] == launch["runId"] and witness["pid"] == launch["pid"]
    assert witness["mainClassSha256"] == hashlib.sha256((project / "classes/demo/OrderTelemetry.class").read_bytes()).hexdigest()
    shown = copied(xdo, 1130, 322)
    assert launch["runId"] in shown and "app.order.rows_affected = 1" in shown
    assert not list(store.glob("*/analyses/*/current"))
    assert len(list(store.glob("*/imports/*.json"))) == 1
    xdo("key", "ctrl+Home")
    # 左边的 Project 面板在两版初始布局都已展开。收起后同时核对源码和右侧录制。
    xdo("mousemove", "36", "84", "click", "1")
    time.sleep(.5)
    capture(run, "02-trace")
    result = {"runId": launch["runId"], "file": digest, "opened": []}
    inspect(project, run, xdo, screen, wait_for, result, digest, "markPaid")
    return result


def choose(run, xdo, screen, wait_for, digest, operation):
    path, = (run / "config/codeperch-analysis/projects").glob("*/imports/OTLP_JSON-" + digest + ".json")
    data = json.loads(path.read_bytes())
    assert data["schema"] == 6 and len(data["projectionSha256"]) == 64
    assert "PRIVATE_OTLP_SENTINEL" not in path.read_text()
    spans = sorted(data["spans"], key=lambda span: int(span["startUnixNano"]))
    span, = (s for s in spans if s["operation"] == operation)
    wait_for(lambda: click_text(run, xdo, "Open recorded call"), 30, "Direct call action missing")
    wait_for(lambda: "select a call" in screen().lower(), 20, "Missing trace call picker")
    xdo("key", "--delay", "100", "Home", *(["Down"] * spans.index(span)))
    time.sleep(.35)
    capture(run, "pick-" + operation)
    xdo("key", "Return")
    return span


def inspect(project, run, xdo, screen, wait_for, result, digest, operation):
    span = choose(run, xdo, screen, wait_for, digest, operation)
    java = project / "src/main/java/demo/OrderTelemetry.java"
    site = span["fixtureSite"]
    assert hashlib.sha256(java.read_bytes()).hexdigest() == site["sha256"]
    expected = java.read_text().splitlines()[site["line"]-1]
    assert 'step("' + operation + '"' in expected
    wait_for(lambda: selection(xdo) == expected, 28, "Wrong editor selection for " + operation)
    capture(run, "source-" + operation)
    result["opened"].append({"operation": operation, "line": site["line"], "source": site["sha256"],
        "span": span["spanId"], "trace": span["traceId"], "file": digest, "copied": expected})


def reopen(project, inputs, run, xdo, screen, wait_for, result):
    open_tool_tab(run, xdo, wait_for, "Recordings")
    wait_for(lambda: result["file"] in copied(xdo, 1130, 322), 35, "File not present")
    assert result["runId"] in copied(xdo, 1130, 322)
    xdo("key", "ctrl+Home")
    # 左边的 Project 面板在两版初始布局都已展开。收起后同时核对源码和右侧录制。
    xdo("mousemove", "36", "84", "click", "1")
    time.sleep(.5)
    capture(run, "03-reopened")
    result["reopened"] = True
    inspect(project, run, xdo, screen, wait_for, result, result["file"], "commit")
    c = load(inputs / "C.json", run, xdo, screen, wait_for)
    inspect(project, run, xdo, screen, wait_for, result, c, "rollback")
    assert len({site["line"] for site in result["opened"]}) == 3
    # 原始内容只多一个换行，不可沿用同一 trace 的旧回执。
    edited = inputs / "edited.json"
    edited.write_bytes((inputs / "C.json").read_bytes() + b"\n")
    assert json.loads(edited.read_bytes()) == json.loads((inputs / "C.json").read_bytes())
    other = load(edited, run, xdo, screen, wait_for)
    independent = copied(xdo, 1130, 322)
    assert other != c and "JVM identity unverified" in independent
    assert "OrderTelemetry.java:" not in independent and "open recorded call" not in screen().lower()
    result["unbound"] = other
    xdo("key", "ctrl+Home")
    capture(run, "04-independent")
    # 仅修改本地录制投影中的行号，点击时须重读。重新提供同一原件可以恢复。
    assert c == load(inputs / "C.json", run, xdo, screen, wait_for)
    store = run / "config/codeperch-analysis/projects"
    projection, = store.glob("*/imports/OTLP_JSON-" + c + ".json")
    original = projection.read_bytes()
    damaged = json.loads(original)
    damaged["spans"][0]["fixtureSite"]["line"] = 1
    projection.write_text(json.dumps(damaged))
    choose(run, xdo, screen, wait_for, c, "applyPayment")
    wait_for(lambda: "could not be verified" in screen().lower(), 25, "Changed recording was not rejected")
    capture(run, "05-changed")
    xdo("key", "Return")
    wait_for(lambda: "CORRUPT_RECORDING" in copied(xdo, 1130, 322), 25, "Recovery prompt missing")
    assert c == load(inputs / "C.json", run, xdo, screen, wait_for)
    assert projection.read_bytes() == original
    inspect(project, run, xdo, screen, wait_for, result, c, "applyPayment")
    result["restored"] = hashlib.sha256(original).hexdigest()
    # 只改沙箱中的 Java 文件，旧版本不应跳到当前工作树。
    java = project / "src/main/java/demo/OrderTelemetry.java"
    before = java.read_bytes()
    try:
        java.write_bytes(b"// fixture changed\n" + before)
        choose(run, xdo, screen, wait_for, c, "rollback")
        wait_for(lambda: "source_drift" in screen().lower(), 25, "Changed source was not rejected")
        capture(run, "06-drift")
        xdo("key", "Return")
        result["sourceDriftRejected"] = True
    finally:
        java.write_bytes(before)
    assert len(list(store.glob("*/imports/*.json"))) == 3
    assert not list(store.glob("*/analyses/*/current"))
