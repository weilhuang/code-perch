"""用原生 Run 核对固定重载、Spring Bean 和同一个已有实例。"""
import hashlib
import json
import os
from pathlib import Path
import shutil
import subprocess
from xml.etree import ElementTree as ET

from local_run_test import configure_application
from manual_experiment_test import console_text, enable_fixture_receipts
from method_recording_test import import_file
from native_test_caller import open_relations
from recording_test import copied
from selection_test import click_text, open_tool_tab


def prepare(project, config):
    java = project / "src/main/java/demo"
    fixture = Path(__file__).resolve().parents[1] / "fixtures/method-experiment/src/main/java/demo"
    for name in ("ReceiptExperiment.java", "ReceiptRoutes.java", "ReceiptVariants.java"):
        shutil.copyfile(fixture / name, java / name)
    # 测试副本独立记下实际重载、代理入口和引用相等性。
    replacements = {
        "ReceiptVariants.java": [
            ("return rows == 1;", 'RouteWitness.hit("int " + rows, null);'),
            ("return rows == expectedRows;", 'RouteWitness.hit("long " + rows, this);'),
            ("return rows.longValue() == expectedRows;", 'RouteWitness.hit("boxed " + rows, this);')],
        "ReceiptRoutes.java": [
            ("observations.incrementAndGet();", 'RouteWitness.hit("proxy", null);'),
            ("orders.incrementAndGet();", 'RouteWitness.hit("order " + rows, null);')]}
    for name, edits in replacements.items():
        path = java / name
        body = path.read_text()
        for anchor, line in edits:
            assert body.count(anchor) == 1
            body = body.replace(anchor, line + "\n            " + anchor)
        path.write_text(body)
    (java / "RouteWitness.java").write_text('''package demo;
import java.nio.file.*;
final class RouteWitness {
    static Object receiver;
    static synchronized void hit(String step, Object object) {
        if (object != null) {
            if (receiver == null) receiver = object;
            if (receiver != object) throw new IllegalStateException("different fixture receiver");
            step += " receiver-1";
        }
        try {
            Files.writeString(Path.of("route-calls.txt"), ProcessHandle.current().pid() + " " + step + System.lineSeparator(),
                    StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        } catch (java.io.IOException ex) { throw new java.io.UncheckedIOException(ex); }
    }
}
''')
    jars = [Path(x) for x in os.environ["CODEPERCH_EXPERIMENT_CP"].split(os.pathsep)
            if x.endswith(".jar") and not Path(x).name.startswith("order-review-")]
    assert all(j.is_file() for j in jars) and any(j.name == "spring-aop-7.0.11.jar" for j in jars)
    classes = project / "classes"
    classes.mkdir()
    subprocess.run(["javac", "-g", "--release", "21", "-cp", os.pathsep.join(map(str,jars)),
                    "-d", str(classes), *map(str, java.glob("*.java"))], check=True)
    configure_application(project, config, "demo.ReceiptRoutes")
    module = ET.parse(project / "fixture.iml")
    entry = ET.SubElement(module.find("component"), "orderEntry", type="module-library")
    libraries = ET.SubElement(ET.SubElement(entry, "library", name="Fixture Spring"), "CLASSES")
    for jar in jars:
        ET.SubElement(libraries, "root", url=f"jar://{jar.resolve()}!/")
    module.write(project / "fixture.iml")


CASES = [
    ("static 0", "STATIC_INT", "static", False),
    ("bean 1", "BEAN_BOXED", "springbean", True),
    ("long 2", "INSTANCE_LONG", "existinginstance", False),
    ("order 2", "ORDER_ENTRY", "orderentry", True),
    ("direct 2", "INSTANCE_BOXED", "existinginstance", False),
    ("bean 2", "BEAN_BOXED", "springbean", None),
    ("long 1", "INSTANCE_LONG", "existinginstance", None)]
STEPS = ["int 0", "proxy", "boxed 1 receiver-1", "long 2 receiver-1", "order 2",
         "proxy", "boxed 1 receiver-1", "boxed 2 receiver-1", "proxy", "boxed 2 receiver-1"]


def verify(sdk, project, run, env, xdo, screen, wait_for):
    enable_fixture_receipts(run, xdo, wait_for)
    copy_line = open_relations(sdk, project / "src/main/java/demo/ReceiptVariants.java", run, env, xdo, screen,
                               wait_for, declaration="public boolean shouldRecord(long rows) {")
    wait_for(lambda: click_text(run, xdo, "Fixture experiment caller"), 45, "The existing long overload caller was missing")
    if "project callers" in screen().lower():
        xdo("key", "Return")
    def reached():
        xdo("key", "Home", "shift+End")
        text = copy_line()
        xdo("key", "Left")
        return "existing.shouldRecord((long) rows)" in text
    wait_for(reached, 30, "The Java caller did not target the long overload")
    audit = project / "route-calls.txt"
    assert not audit.exists()
    if (sdk / "build.txt").read_text().strip().startswith("IU-263."):
        xdo("key", "ctrl+alt+shift+F9")
    xdo("key", "shift+F10")
    wait_for(lambda: click_text(run, xdo, "Choose route and rows", min_y=400), 100, "The route console did not open")
    def send(value):
        xdo("key", "ctrl+End")
        xdo("type", "--delay", "30", value)
        xdo("key", "Return")
    store = run / "config/codeperch-analysis/projects"
    def receipt():
        files = list(store.glob("*/runs/*.json"))
        return json.loads(files[0].read_bytes()) if len(files) == 1 else {}
    wait_for(lambda: receipt().get("launch", {}).get("pid"), 20, "Actual local launch was missing")
    launch = receipt()["launch"]
    pid = launch["pid"]
    for number, (command, mode, visible_mode, returned) in enumerate(CASES, 1):
        before = audit.read_bytes() if audit.exists() else b""
        send(command)
        def preview():
            console = console_text(run)
            recent = "".join(c for c in console.rsplit("preview", 1)[-1] if c.isalnum())
            return (str(pid) in recent and visible_mode in recent and "receiptvariants" in recent
                    and "shouldrecord" in recent and f"run{number}" in recent and f"private{number}" in recent
                    and f"cancel{number}" in recent)
        wait_for(preview, 35, "The native console did not show the actual route for " + mode)
        assert (audit.read_bytes() if audit.exists() else b"") == before
        if number in (2,4):
            shutil.copyfile(run / "window.png", run / f"preview-{mode}.png")
        confirm = "private" if number == 6 else "cancel" if number == 7 else "run"
        send(f"{confirm} {number}")
        # 上一个确认不能在下一次输入提示处重放。
        send(f"run {number}")
        count = (1, 3, 4, 7, 8, 10, 10)[number-1]
        expected = [f"{pid} {step}" for step in STEPS[:count]]
        wait_for(lambda: audit.exists() and audit.read_text().splitlines() == expected, 15,
                 "The independent fixture trace did not match " + mode)
    send("finish")
    wait_for(lambda: receipt().get("exitCode") == 0, 35, "The route fixture did not exit normally")
    calls = audit.read_text().splitlines()
    assert calls == [f"{pid} {step}" for step in STEPS], calls
    path, = (project / "build/codeperch-fixture").glob("manual-*.jfr")
    digest = hashlib.sha256(path.read_bytes()).hexdigest()
    wait_for(lambda: len(list(store.glob("*/runs/sources/JFR-" + digest + "/*.json"))) == 1, 30, "Missing file origin")
    witness, = store.glob("*/runs/sources/JFR-" + digest + "/*.json")
    origin = json.loads(witness.read_bytes())
    assert origin["runId"] == launch["runId"] and origin["pid"] == pid
    events = json.loads(subprocess.check_output([Path(os.environ["JAVA_HOME"]) / "bin/jfr", "print", "--json",
                         "--events", "codeperch.fixture.ReceiptExperiment", path]))["recording"]["events"]
    events = sorted((event["values"] for event in events), key=lambda data:data["startTime"])
    assert len(events) == 19 and all(e["pid"] == pid and e["protocol"] == 3 for e in events)
    for number,(command, mode, _, result) in enumerate(CASES, 1):
        observed = [e for e in events if e["attempt"] == number]
        assert all(e["route"] == mode and e["inputCase"] == int(command[-1]) for e in observed)
        assert [e["phase"] for e in observed] == (["PREVIEW","STARTED","RETURNED"] if number <= 5 else
                                                   ["PREVIEW","STARTED"] if number == 6 else ["PREVIEW","CANCELLED"])
        if result is not None:
            assert observed[-1]["returned"] is result
    open_tool_tab(run, xdo, wait_for, "Recordings")
    import_file(path, run, xdo, screen, wait_for)
    report = {"run":launch["runId"], "pid":pid, "jfrSha256":digest, "methodSteps":calls, "fixtureEvents":len(events)}
    wait_for(lambda: displayed(xdo, report), 45, "The recording pane did not render the actual routes and outcomes")
    xdo("key", "ctrl+Home")
    screen()
    shutil.copyfile(run / "window.png", run / "route-review.png")
    stored, = store.glob("*/imports/JFR-" + digest + ".json")
    document = json.loads(stored.read_bytes())
    facts, = (t["experiments"] for t in document["eventTypes"] if t.get("experiments"))
    assert document["schema"] in (10, 11, 12) and not facts["incomplete"]
    assert [a["route"] for a in facts["attempts"]] == [r[1] for r in CASES]
    report["attempts"] = facts["attempts"]
    return report


def displayed(xdo, report):
    text = copied(xdo, 1130, 322)
    expected = ["Static · demo.ReceiptVariants.shouldRecord(int)", "Spring bean receiptRule · counting advice",
                "Existing fixture instance · demo.ReceiptVariants.shouldRecord(long)", "Order entry → normalize duplicate receipts",
                "Direct calculation on the existing fixture instance", "Attempt 4 · fixture rows 2 · returned true",
                "Attempt 5 · fixture rows 2 · returned false", "Attempt 6 · fixture rows 2 · outcome unknown",
                "Attempt 7 · fixture rows 1 · cancelled before invocation"]
    return report["jfrSha256"] in text and text.count("matched local launch") == 7 and all(x in text for x in expected)


def reopen(project, run, xdo, wait_for, result):
    open_tool_tab(run, xdo, wait_for, "Recordings")
    wait_for(lambda: displayed(xdo, result), 35, "The recorded routes were missing after reopening")
    assert (project / "route-calls.txt").read_text().splitlines() == result["methodSteps"]
    result["reopenedWithoutRerun"] = True
